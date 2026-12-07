package com.jarvis.assistant.autopilot

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import com.jarvis.assistant.JarvisAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class IncomingChatNotification(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val senderName: String,
    val messageText: String,
    val timestampMs: Long,
    val hasDirectRemoteReply: Boolean,
    val autoReplied: Boolean = false,
    val generatedReply: String = "",
    val status: String = "received", // "received" | "queued_draft" | "auto_sent" | "approved_sent" | "skipped" | "failed"
    val intent: String = "",
    val urgency: String = "normal", // "low" | "normal" | "urgent"
    val relationship: String = "unknown", // "friend" | "family" | "work" | "unknown"
    val language: String = "hinglish", // "hinglish" | "benglish" | "english"
    val skipReason: String = ""
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("key", key)
            put("packageName", packageName)
            put("appLabel", appLabel)
            put("senderName", senderName)
            put("messageText", messageText)
            put("timestampMs", timestampMs)
            put("hasDirectRemoteReply", hasDirectRemoteReply)
            put("autoReplied", autoReplied)
            put("generatedReply", generatedReply)
            put("status", status)
            put("intent", intent)
            put("urgency", urgency)
            put("relationship", relationship)
            put("language", language)
            put("skipReason", skipReason)
        }
    }
}

class JarvisNotificationListenerService : NotificationListenerService() {

    private data class CachedRemoteReplyAction(
        val actionIntent: PendingIntent?,
        val remoteInputs: Array<RemoteInput>?,
        val contentIntent: PendingIntent?,
        val senderName: String,
        val packageName: String,
        val capturedAtMs: Long
    )

    private data class PendingConversationBurst(
        val convKey: String,
        val packageName: String,
        val appLabel: String,
        val senderName: String,
        var latestSbnKey: String,
        var latestTimestampMs: Long,
        var hasDirectRemoteReply: Boolean,
        val messages: MutableList<String> = mutableListOf(),
        var historyLines: List<String> = emptyList(),
        var isGroupConversation: Boolean = false,
        var job: Job? = null
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) {
            instance = null
        }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notificationSbn = sbn ?: return
        val pkg = notificationSbn.packageName ?: return
        if (pkg == packageName) return

        val notification = notificationSbn.notification ?: return

        // 1) Observe native Phone/Dialer call notifications
        if (isNativeCallNotification(pkg, notification)) {
            observeNativePhoneCallNotification(pkg, notification)
            return
        }

        val configRepo = UserConfigRepository.getInstance(applicationContext)
        val cfg = configRepo.currentConfig
        if (!cfg.whitelistedPackages.contains(pkg)) return

        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extracted = extractMessagingStyleOrFallback(notification, cfg) ?: return
        val senderName = extracted.senderName
        val messageText = extracted.latestMessage
        val historyLines = extracted.historyLines

        if (senderName.isEmpty() || messageText.isEmpty()) return
        if (isIgnoredSystemOrOngoingBanner(senderName, messageText)) return

        // Smart skip groups, promos, bots, OTPs, and pure story/status likes or message emoji reactions
        // BEFORE thread history, inbox feed, or AI invocation (preserves real text replies to stories/statuses)
        if (extracted.isGroupConversation ||
            notification.category == Notification.CATEGORY_PROMO ||
            isAutomatedBotOrOtpNotification(senderName, messageText) ||
            isStoryLikeOrMessageReactionNotification(
                sender = senderName,
                message = messageText,
                subText = extracted.subText,
                summaryText = extracted.summaryText
            )
        ) {
            return
        }

        // Ignore echo notifications triggered by our own auto-reply within 16 seconds
        val now = System.currentTimeMillis()
        val convKey = "$pkg|$senderName"
        val lastSent = recentAutoSentReplies[convKey]
        if (lastSent != null && now - lastSent.second < 16_000L) {
            if (messageText.equals(lastSent.first, ignoreCase = true) ||
                messageText.contains(lastSent.first, ignoreCase = true)
            ) {
                return
            }
        }

        // Dedup identical notification bursts within 6 seconds
        val signature = "$pkg|$senderName|$messageText"
        val prevTime = recentSignatures[signature] ?: 0L
        if (now - prevTime < 6_000L) return
        recentSignatures[signature] = now
        if (recentSignatures.size > 240) {
            val cutoff = now - 60_000L
            recentSignatures.entries.removeIf { it.value < cutoff }
        }

        val sbnKey = notificationSbn.key ?: return
        val replyAction = findRemoteInputAction(notification)
        val remoteInputs = replyAction?.remoteInputs
        val actionIntent = replyAction?.actionIntent
        val hasDirectReply = remoteInputs != null && remoteInputs.isNotEmpty() && actionIntent != null

        cachedReplyActions[sbnKey] = CachedRemoteReplyAction(
            actionIntent = if (hasDirectReply) actionIntent else null,
            remoteInputs = if (hasDirectReply) remoteInputs else null,
            contentIntent = notification.contentIntent,
            senderName = senderName,
            packageName = pkg,
            capturedAtMs = now
        )
        if (cachedReplyActions.size > 80) {
            val actionCutoff = now - 30 * 60_000L
            cachedReplyActions.entries.removeIf { it.value.capturedAtMs < actionCutoff }
        }

        val appLabel = mapAppLabel(pkg)

        // Append incoming message to rolling per-contact thread memory
        appendContactHistoryLine(convKey, "$senderName: $messageText")

        // Coalesce rapid message bursts from the same sender (~1.6s) before analyzing & replying
        val burst = synchronized(pendingBursts) {
            val existing = pendingBursts[convKey]
            val target = existing ?: PendingConversationBurst(
                convKey = convKey,
                packageName = pkg,
                appLabel = appLabel,
                senderName = senderName,
                latestSbnKey = sbnKey,
                latestTimestampMs = now,
                hasDirectRemoteReply = hasDirectReply
            ).also { pendingBursts[convKey] = it }

            target.latestSbnKey = sbnKey
            target.latestTimestampMs = now
            target.hasDirectRemoteReply = target.hasDirectRemoteReply || hasDirectReply
            if (target.messages.lastOrNull() != messageText) {
                target.messages.add(messageText)
            }
            if (historyLines.isNotEmpty()) {
                target.historyLines = historyLines
            }
            target.isGroupConversation = target.isGroupConversation || extracted.isGroupConversation
            target.job?.cancel()
            target.job = scope.launch {
                delay(1_600L)
                val snapshot = synchronized(pendingBursts) {
                    val cur = pendingBursts[convKey]
                    if (cur === target) {
                        pendingBursts.remove(convKey)
                        cur
                    } else {
                        null
                    }
                } ?: return@launch
                processCoalescedConversationBurst(snapshot)
            }
            target
        }
        // Keep compiler happy about burst reference
        if (burst.messages.isEmpty()) return
    }

    private suspend fun processCoalescedConversationBurst(burst: PendingConversationBurst) {
        val cfg = UserConfigRepository.getInstance(applicationContext).currentConfig
        val mergedIncoming = burst.messages.joinToString("\n").trim()
        if (mergedIncoming.isEmpty()) return

        val baseEvent = IncomingChatNotification(
            key = burst.latestSbnKey,
            packageName = burst.packageName,
            appLabel = burst.appLabel,
            senderName = burst.senderName,
            messageText = mergedIncoming,
            timestampMs = burst.latestTimestampMs,
            hasDirectRemoteReply = burst.hasDirectRemoteReply,
            status = "received"
        )
        upsertRecentMessage(baseEvent)
        emitIncomingEvent(baseEvent)

        if (!cfg.effectiveAutoPilotActive) {
            return
        }
        if (JarvisCallManager.isCallActiveOrRingingStatic()) {
            return
        }

        // Merge notification history + rolling per-contact thread memory + optional foreground open-screen context
        val combinedHistory = LinkedHashSet<String>()
        getContactHistoryLines(burst.convKey).forEach { combinedHistory.add(it) }
        burst.historyLines.forEach { combinedHistory.add(it) }

        val screenContextLines = mutableListOf<String>()
        try {
            val acc = JarvisAccessibilityService.getInstance()
            val fgPkg = acc?.foregroundPackageName ?: ""
            if (acc != null && fgPkg == burst.packageName && !JarvisCallManager.isCallActiveOrRingingStatic()) {
                val screenSnap = ChatScrollReader.readDeepChatHistory(acc, 0)
                if (screenSnap.messages.isNotEmpty()) {
                    screenSnap.messages.takeLast(10).forEach { turn ->
                        screenContextLines.add("${turn.senderLabel}: ${turn.text}")
                    }
                }
            }
        } catch (_: Exception) {
        }

        val previousReplies = getRecentRepliesForContact(burst.convKey)

        val analysis = CallerIntelligencePipeline.analyzeAndGenerateSmartChatReply(
            config = cfg,
            appPackage = burst.packageName,
            appLabel = burst.appLabel,
            senderName = burst.senderName,
            incomingMessage = mergedIncoming,
            conversationHistory = combinedHistory.toList(),
            previousJarvisReplies = previousReplies,
            screenContext = screenContextLines,
            isGroupConversation = burst.isGroupConversation,
            context = applicationContext
        )

        if (analysis.shouldSkip || analysis.replyText.isBlank()) {
            val skippedEvent = baseEvent.copy(
                status = "skipped",
                intent = analysis.intent,
                urgency = analysis.urgency,
                relationship = analysis.relationship,
                language = analysis.detectedLanguage,
                skipReason = analysis.skipReason.ifEmpty { "Skipped automatically" }
            )
            upsertRecentMessage(skippedEvent)
            emitIncomingEvent(skippedEvent)
            return
        }

        val mode = cfg.effectiveMessagingMode
        if (mode == MessagingAutoPilotMode.ASK_BEFORE_REPLYING) {
            val draftEvent = baseEvent.copy(
                autoReplied = false,
                generatedReply = analysis.replyText,
                status = "queued_draft",
                intent = analysis.intent,
                urgency = analysis.urgency,
                relationship = analysis.relationship,
                language = analysis.detectedLanguage
            )
            upsertRecentMessage(draftEvent)
            emitIncomingEvent(draftEvent)
            return
        }

        // FULL_AUTONOMOUS: Dispatch reply via silent RemoteInput first, then Accessibility fallback
        var sent = false
        if (burst.hasDirectRemoteReply) {
            sent = sendDirectRemoteReply(burst.latestSbnKey, analysis.replyText)
        }
        if (!sent) {
            sent = tryAccessibilityReplyFallback(burst.latestSbnKey, analysis.replyText)
        }

        if (sent) {
            recordSentReply(burst.convKey, cfg.assistantName, analysis.replyText)
            val sentEvent = baseEvent.copy(
                autoReplied = true,
                generatedReply = analysis.replyText,
                status = "auto_sent",
                intent = analysis.intent,
                urgency = analysis.urgency,
                relationship = analysis.relationship,
                language = analysis.detectedLanguage
            )
            upsertRecentMessage(sentEvent)
            emitIncomingEvent(sentEvent)
        } else {
            // Surface as draft so user can tap Send Reply manually if app blocked background dispatch
            val fallbackDraft = baseEvent.copy(
                autoReplied = false,
                generatedReply = analysis.replyText,
                status = "queued_draft",
                intent = analysis.intent,
                urgency = analysis.urgency,
                relationship = analysis.relationship,
                language = analysis.detectedLanguage,
                skipReason = "Background reply unavailable; ready for one-tap send"
            )
            upsertRecentMessage(fallbackDraft)
            emitIncomingEvent(fallbackDraft)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val notificationSbn = sbn ?: return
        val pkg = notificationSbn.packageName ?: return
        if (pkg == packageName) return
        val notification = notificationSbn.notification ?: return
        if (isNativeCallNotification(pkg, notification)) {
            cachedIncomingAnswerAction = null
            cachedCallEndAction = null
            JarvisCallManager.getInstance(applicationContext).onNativeCallNotificationRemoved(pkg)
        }
    }

    private fun isNativeCallNotification(pkg: String, notification: Notification): Boolean {
        if (notification.category == Notification.CATEGORY_CALL) return true
        val lowerPkg = pkg.lowercase(Locale.ROOT)
        return NATIVE_DIALER_PACKAGES.any { lowerPkg == it || lowerPkg.contains("incallui") || lowerPkg.contains("dialer") }
    }

    private fun extractPendingIntentExtra(extras: Bundle, key: String): PendingIntent? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelable(key, PendingIntent::class.java)
            } else {
                @Suppress("DEPRECATION")
                extras.getParcelable(key) as? PendingIntent
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractCallPersonName(extras: Bundle): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return ""
        return try {
            val person: android.app.Person? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelable("android.callPerson", android.app.Person::class.java)
            } else {
                @Suppress("DEPRECATION")
                extras.getParcelable("android.callPerson") as? android.app.Person
            }
            person?.name?.toString()?.trim() ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun observeNativePhoneCallNotification(pkg: String, notification: Notification) {
        try {
            val extras = notification.extras ?: return
            val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
            val personName = extractCallPersonName(extras)
            val title = if (rawTitle.isEmpty() ||
                rawTitle.equals("Incoming call", ignoreCase = true) ||
                rawTitle.equals("Incoming voice call", ignoreCase = true) ||
                rawTitle.equals("Phone", ignoreCase = true)
            ) {
                personName.ifEmpty { rawTitle }
            } else {
                rawTitle
            }
            val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim() ?: ""
            val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim() ?: ""
            val combinedRaw = "$title $text $subText".lowercase(Locale.ROOT)
            val combinedNoCarrier = combinedRaw
                .replace(CARRIER_CALLING_BADGE_REGEX, " ")
                .replace(Regex("\\s+"), " ")
                .trim()

            val showChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
            val hasIncomingOrMissedText = combinedNoCarrier.contains("incoming call") ||
                combinedNoCarrier.contains("incoming voice call") ||
                combinedNoCarrier.contains("missed call")
            val isExplicitDialingOrRinging = combinedNoCarrier.contains("dialing") ||
                combinedNoCarrier.contains("dialling") ||
                combinedNoCarrier.contains("ringing") ||
                combinedNoCarrier.contains("connecting") ||
                hasIncomingOrMissedText

            val hasTimerPattern = CALL_TIMER_REGEX.containsMatchIn("$text $subText")
            val isOngoingCall = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0
            val now = System.currentTimeMillis()

            // Support Android 12+ Notification.CallStyle PendingIntents directly
            val styleAnswerIntent = extractPendingIntentExtra(extras, "android.answerIntent")
            val styleDeclineIntent = extractPendingIntentExtra(extras, "android.declineIntent")
            val styleHangUpIntent = extractPendingIntentExtra(extras, "android.hangUpIntent")

            var detectedAnswerAction: PendingIntent? = styleAnswerIntent
            var detectedEndAction: PendingIntent? = styleHangUpIntent ?: styleDeclineIntent

            val actions = notification.actions
            if (actions != null) {
                for (action in actions) {
                    val intent = action.actionIntent ?: continue
                    val label = action.title?.toString()?.trim()?.lowercase(Locale.ROOT) ?: ""
                    if (label.isEmpty()) continue
                    val isAudioControl = label.contains("mute") || label.contains("speaker") ||
                        label.contains("bluetooth") || label.contains("hold") || label.contains("keypad")
                    if (isAudioControl) continue

                    val isEndOrReject = label.contains("hang") || label.contains("end") ||
                        label.contains("decline") || label.contains("reject") ||
                        label.contains("dismiss") || label.contains("disconnect") ||
                        label.contains("कॉल काट") || label.contains("কল কাট")
                    val isAnswer = label.contains("answer") || label.contains("accept") ||
                        label.contains("pick up") || label.contains("receive") ||
                        label.contains("उत्तर") || label.contains("उठा") ||
                        label.contains("রিসিভ") || label == "ok"

                    if (isEndOrReject) {
                        detectedEndAction = intent
                    }
                    if (!isEndOrReject && isAnswer && detectedAnswerAction == null) {
                        detectedAnswerAction = intent
                    }
                }
            }

            if (detectedEndAction != null) {
                cachedCallEndAction = detectedEndAction to now
            }

            val hasAnswerControl = detectedAnswerAction != null
            val hasRunningChronometer = (showChronometer && notification.`when` > 0L) || hasTimerPattern
            val chronometerActive = isOngoingCall &&
                !isExplicitDialingOrRinging &&
                !hasAnswerControl &&
                hasRunningChronometer
            val isDialingOrRingingText = isExplicitDialingOrRinging ||
                (!chronometerActive && combinedNoCarrier.contains("calling"))

            if (chronometerActive) {
                lastCallConnectedSignalAtMs = now
                cachedIncomingAnswerAction = null
            } else if (detectedAnswerAction != null) {
                cachedIncomingAnswerAction = detectedAnswerAction to now
            }

            JarvisCallManager.getInstance(applicationContext).onNativeCallNotificationObserved(
                packageName = pkg,
                title = title,
                text = text,
                isConnectedChronometer = chronometerActive,
                isDialingOrRinging = isDialingOrRingingText,
                hasAnswerAction = !chronometerActive && (hasAnswerControl || combinedNoCarrier.contains("incoming call") || combinedNoCarrier.contains("incoming voice call"))
            )
        } catch (_: Exception) {
        }
    }

    private data class ExtractedChatPayload(
        val senderName: String,
        val latestMessage: String,
        val historyLines: List<String>,
        val isGroupConversation: Boolean,
        val subText: String = "",
        val summaryText: String = ""
    )

    private fun extractMessagingStyleOrFallback(
        notification: Notification,
        cfg: UserPersonalizationConfig
    ): ExtractedChatPayload? {
        val extras = notification.extras ?: return null
        val userSelfLower = cfg.userName.trim().lowercase(Locale.ROOT)
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim() ?: ""
        val summaryText = extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()?.trim() ?: ""

        try {
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
            if (style != null && style.messages.isNotEmpty()) {
                val convTitle = style.conversationTitle?.toString()?.trim() ?: ""
                val isGroupConv = style.isGroupConversation ||
                    (convTitle.isNotEmpty() && style.messages.lastOrNull()?.person?.name?.toString()?.trim()?.let {
                        it.isNotEmpty() && !it.equals(convTitle, ignoreCase = true)
                    } == true)

                val validMsgs = style.messages.filter { msg ->
                    val txt = msg.text?.toString()?.trim() ?: ""
                    txt.isNotEmpty()
                }
                if (validMsgs.isNotEmpty()) {
                    val lastMsg = validMsgs.last()
                    val lastSender = lastMsg.person?.name?.toString()?.trim() ?: ""
                    val lastSenderLower = lastSender.lowercase(Locale.ROOT)

                    if (lastSenderLower == "you" ||
                        lastSenderLower == "me" ||
                        (userSelfLower.isNotEmpty() && lastSenderLower == userSelfLower)
                    ) {
                        return null
                    }

                    val effectiveSender = when {
                        lastSender.isNotEmpty() -> lastSender
                        convTitle.isNotEmpty() -> convTitle
                        else -> extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
                    }
                    val cleanedSender = cleanSenderTitle(effectiveSender)
                    val history = validMsgs.takeLast(10).mapNotNull { m ->
                        val t = m.text?.toString()?.trim() ?: ""
                        if (t.isEmpty()) {
                            null
                        } else {
                            val who = m.person?.name?.toString()?.trim()?.ifEmpty { cleanedSender } ?: cleanedSender
                            if (isSingleLineStoryLikeOrMessageReaction(who, t)) {
                                null
                            } else {
                                "$who: $t"
                            }
                        }
                    }
                    return ExtractedChatPayload(
                        senderName = cleanedSender,
                        latestMessage = lastMsg.text?.toString()?.trim() ?: "",
                        historyLines = history,
                        isGroupConversation = isGroupConv,
                        subText = subText,
                        summaryText = summaryText
                    )
                }
            }
        } catch (_: Exception) {
        }

        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim() ?: ""

        if (rawTitle.isEmpty() || text.isEmpty()) return null
        val isGroupTitle = rawTitle.contains(":") && rawTitle.contains("@").not() && !rawTitle.startsWith("+")
        val cleanedSender = cleanSenderTitle(rawTitle)
        return ExtractedChatPayload(
            senderName = cleanedSender,
            latestMessage = text,
            historyLines = listOf("$cleanedSender: $text"),
            isGroupConversation = isGroupTitle,
            subText = subText,
            summaryText = summaryText
        )
    }

    private fun cleanSenderTitle(raw: String): String {
        return raw.replace(Regex("\\s*\\(\\d+\\s+(?:new\\s+)?messages?\\)$", RegexOption.IGNORE_CASE), "").trim()
    }

    private fun isIgnoredSystemOrOngoingBanner(title: String, text: String): Boolean {
        val lowerTitle = title.lowercase(Locale.ROOT)
        val lowerText = text.lowercase(Locale.ROOT)
        return lowerText.contains("checking for new messages") ||
            lowerText.contains("whatsapp web is currently active") ||
            lowerText.contains("backup in progress") ||
            lowerText.contains("backing up messages") ||
            lowerText.contains("typing…") ||
            lowerText.contains("typing...") ||
            lowerText.contains("is typing") ||
            lowerText.contains("sending ") ||
            lowerText.contains("uploading ") ||
            lowerText.contains("chat heads active") ||
            lowerText.contains("bubbles active") ||
            (lowerTitle == "whatsapp" && lowerText.contains("new messages")) ||
            (lowerTitle == "telegram" && lowerText.contains("new messages")) ||
            (lowerTitle == "instagram" && lowerText.contains("new messages")) ||
            (lowerTitle == "messenger" && lowerText.contains("new messages")) ||
            (lowerTitle == "messages" && lowerText.contains("new messages"))
    }

    private fun isAutomatedBotOrOtpNotification(sender: String, message: String): Boolean {
        val sTrim = sender.trim()
        val sLower = sTrim.lowercase(Locale.ROOT)
        val mLower = message.trim().lowercase(Locale.ROOT)
        val combined = "$sLower $mLower"

        if (Regex("^[a-z]{2}-[a-z0-9]+$", RegexOption.IGNORE_CASE).matches(sTrim)) {
            return true
        }
        if (sLower.contains("noreply") ||
            sLower.contains("no-reply") ||
            sLower.contains("donotreply") ||
            sLower.contains("do-not-reply")
        ) {
            return true
        }
        val hasOtpCode = Regex("\\b\\d{4,8}\\b").containsMatchIn(mLower)
        val hasOtpKeyword = Regex("\\b(otp|one[\\s-]*time[\\s-]*password|verification code|security code|passcode|login code|auth code|cvv)\\b")
            .containsMatchIn(mLower) || mLower.contains("do not share")
        if (hasOtpCode && hasOtpKeyword) {
            return true
        }
        return Regex("\\b(debited|credited|upi ref|utr|available bal|avbl bal|emi due|bill generated|unsubscribe|flat \\d+%|coupon|cashback|recharge now|plan expired|track your order|out for delivery|booking confirmed)\\b")
            .containsMatchIn(combined)
    }

    private fun findRemoteInputAction(notification: Notification): Notification.Action? {
        val actions = notification.actions ?: emptyArray()
        for (action in actions) {
            val inputs = action.remoteInputs ?: continue
            if (inputs.isNotEmpty() && action.actionIntent != null) {
                return action
            }
        }
        try {
            val wearable = Notification.WearableExtender(notification)
            for (action in wearable.actions) {
                val inputs = action.remoteInputs ?: continue
                if (inputs.isNotEmpty() && action.actionIntent != null) {
                    return action
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    companion object {
        private val CALL_TIMER_REGEX = Regex("\\b\\d{1,2}:\\d{2}\\b")
        private val CARRIER_CALLING_BADGE_REGEX = Regex(
            "(video|voice|audio|wi-?fi|hd|volte|vo-?lte|4g|5g|clear|rtt)\\s+calling|calling\\s+via\\s+[^\\n,;]+",
            RegexOption.IGNORE_CASE
        )
        private val NATIVE_DIALER_PACKAGES = setOf(
            "com.google.android.dialer",
            "com.samsung.android.incallui",
            "com.samsung.android.dialer",
            "com.android.incallui",
            "com.android.dialer",
            "com.android.server.telecom",
            "com.oplus.incallui",
            "com.miui.incallui",
            "com.vivo.incallui",
            "com.oneplus.dialer",
            "com.motorola.dialer"
        )

        @Volatile
        private var instance: JarvisNotificationListenerService? = null

        @JvmStatic
        @JvmOverloads
        fun isStoryLikeOrMessageReactionNotification(
            sender: String,
            message: String,
            subText: String = "",
            summaryText: String = ""
        ): Boolean {
            val metaNorm = normalizeReactionText("$subText $summaryText")
            if (metaNorm.isNotEmpty()) {
                val metaIndicatesReactionOnly = Regex(
                    "(liked|loved|hearted|reacted\\s+to)\\s+(your|a|the)\\s+(story|status|message)"
                ).containsMatchIn(metaNorm)
                if (metaIndicatesReactionOnly && !hasMeaningfulWordText(message)) {
                    return true
                }
                val metaIndicatesStoryOrStatusReply = Regex(
                    "replied\\s+to\\s+(your|a|the)\\s+(story|status(?:\\s+update)?)"
                ).containsMatchIn(metaNorm)
                if (metaIndicatesStoryOrStatusReply && !hasMeaningfulWordText(message)) {
                    return true
                }
            }

            val lines = message.split('\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (lines.isEmpty()) return false
            return lines.all { line -> isSingleLineStoryLikeOrMessageReaction(sender, line) }
        }

        private fun isSingleLineStoryLikeOrMessageReaction(sender: String, line: String): Boolean {
            val normalized = normalizeReactionText(line)
            if (normalized.isEmpty()) return false

            val cleanSender = normalizeReactionText(sender)
            val candidates = ArrayList<String>(2)
            candidates.add(normalized)
            if (cleanSender.isNotEmpty() &&
                normalized.startsWith("$cleanSender ") &&
                normalized.length > cleanSender.length + 1
            ) {
                candidates.add(normalized.substring(cleanSender.length).trim())
            }

            for (rawCandidate in candidates) {
                val withoutLeadingSymbols = rawCandidate.replace(Regex("^[^\\p{L}\\p{N}\"']+"), "").trim()
                val variants = if (withoutLeadingSymbols.isNotEmpty() && withoutLeadingSymbols != rawCandidate) {
                    listOf(rawCandidate, withoutLeadingSymbols)
                } else {
                    listOf(rawCandidate)
                }

                for (text in variants) {
                    val startsWithConversationalPronoun =
                        Regex("^(?:i|we|they|he|she|me|my|our)\\s+").containsMatchIn(text)

                    // 1) "Replied to your story/status: ..." -> allow real text replies, drop ONLY pure emoji/empty reactions
                    val storyReplyMatch = Regex(
                        "^(?:.{1,50}?\\s+)?replied\\s+to\\s+(?:your|the|a)\\s+(?:story|status(?:\\s+update)?)(?:\\s*[:\\-–—]\\s*(.*))?$"
                    ).find(text)
                    if (storyReplyMatch != null && !startsWithConversationalPronoun) {
                        val replyTail = storyReplyMatch.groupValues.getOrNull(1)?.trim() ?: ""
                        return !hasMeaningfulWordText(replyTail)
                    }

                    // 2) Story / Status likes and pure reactions across IG, FB, Messenger, WhatsApp, Snapchat, Telegram
                    if (!startsWithConversationalPronoun && Regex(
                            "^(?:.{1,55}?\\s+)?(?:liked|loved|hearted|cared\\s+for|laughed\\s+at|reacted\\s+to)\\s+(?:your|the|a)\\s+(?:story|status(?:\\s+update)?)(?:\\s+with\\s+[^\\p{L}\\p{N}]{1,16})?\\s*[.!]*$"
                        ).matches(text)
                    ) {
                        return true
                    }
                    if (!startsWithConversationalPronoun && Regex(
                            "^(?:.{1,55}?\\s+)?reacted\\s+(?:with\\s+)?(?:[^\\p{L}\\p{N}]{1,16}|like|love|heart|haha|laugh|wow|sad|angry|care)\\s+to\\s+(?:your|the|a)\\s+(?:story|status(?:\\s+update)?)(?:\\s*[:\"'].*)?\\s*[.!]*$"
                        ).matches(text)
                    ) {
                        return true
                    }
                    if (!startsWithConversationalPronoun && Regex(
                            "^(?:.{1,55}?\\s+)?(?:aapki|apki|tumhari|teri|aapke|apke|apnar|tomar|tor)\\s+(?:story|status)\\s+(?:ko\\s+)?(?:like|pasand|love|heart|pochondo|react)\\s+(?:kiya|ki|kiya\\s+hai|kia|koreche|korechen|korlo)\\s*[.!]*$"
                        ).matches(text)
                    ) {
                        return true
                    }

                    // 3) Message emoji reactions across WhatsApp, IG, Messenger, FB, Telegram, Signal, LinkedIn, SMS/RCS
                    if (!startsWithConversationalPronoun && Regex(
                            "^(?:.{1,55}?\\s+)?reacted\\s+(?:with\\s+)?(?:[^\\p{L}\\p{N}]{1,16}|like|love|heart|haha|laugh|wow|sad|angry|care|thumbs\\s*up)\\s+to\\s+(?:(?:your|their|his|her|this|that|a|an|the)(?:\\s+earlier)?\\s+(?:message|last\\s+message|photo|video|image|audio|voice\\s*(?:message|note)|sticker|gif|document|file|media|reel|post|poll|location|contact)|[\"'].*[\"']|:.*)\\s*[.!]*$"
                        ).matches(text)
                    ) {
                        return true
                    }
                    if (!startsWithConversationalPronoun && Regex(
                            "^(?:.{1,55}?\\s+)?reacted\\s+to\\s+(?:(?:your|the|a)(?:\\s+earlier)?\\s+(?:message|last\\s+message|photo|video|audio|voice\\s*(?:message|note)|sticker|gif)|[\"'][^\"']{1,300}[\"'])(?:\\s+with\\s+[^\\p{L}\\p{N}]{1,16})?\\s*[.!]*$"
                        ).matches(text)
                    ) {
                        return true
                    }
                    // Telegram / group style "<Name> reacted 👍"
                    if (!startsWithConversationalPronoun && Regex(
                            "^(?:.{1,55}?\\s+)?reacted\\s+(?:with\\s+)?[^\\p{L}\\p{N}]{1,16}\\s*$"
                        ).matches(text)
                    ) {
                        return true
                    }
                    // Instagram / Messenger / SMS-RCS tapbacks ("Liked a message", "Loved \"ok\"", "Laughed at \"haha\"", etc.)
                    if (!startsWithConversationalPronoun && Regex(
                            "^(?:.{1,55}?\\s+)?(?:liked|loved|hearted|laughed\\s+at|emphasized|disliked|questioned|wowed|saddened|angered)\\s+(?:(?:your|the|a)\\s+(?:(?:earlier|voice)\\s+)?(?:message|last\\s+message)|[\"'][^\"']{1,300}[\"'])\\s*[.!]*$"
                        ).matches(text)
                    ) {
                        return true
                    }
                    // Removed / unliked reaction alerts & summary reaction counts ("2 reactions", "Removed ❤️ from \"Ok\"")
                    if (!startsWithConversationalPronoun && Regex(
                            "^(?:.{1,55}?\\s+)?(?:removed\\s+(?:a\\s+|their\\s+)?reaction|removed\\s+[^\\p{L}\\p{N}]{1,12}\\s+from\\s+(?:[\"'].*[\"']|(?:a|the|your)\\s+message)|unliked\\s+(?:a|your)\\s+message)\\s*[.!]*$"
                        ).matches(text)
                    ) {
                        return true
                    }
                    if (Regex(
                            "^(?:[^\\p{L}\\p{N}]+\\s*)?\\d+\\s+(?:new\\s+)?reactions?(?:\\s+to\\s+your\\s+(?:message|story|status))?\\s*[.!]*$"
                        ).matches(text)
                    ) {
                        return true
                    }
                    if (!startsWithConversationalPronoun && Regex(
                            "^(?:.{1,55}?\\s+)?(?:aapke|apke|tumhare|tere|apnar|tomar)\\s+(?:message|msg)\\s+(?:par|pe|te|e|ko|ke)\\s+.*(?:react|like|pochondo).*[.!]*$"
                        ).matches(text)
                    ) {
                        return true
                    }
                }
            }
            return false
        }

        private fun normalizeReactionText(raw: String): String {
            if (raw.isEmpty()) return ""
            return raw
                .replace(Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFE0E\\uFE0F\\uFEFF]"), "")
                .replace('“', '"')
                .replace('”', '"')
                .replace('„', '"')
                .replace('‘', '\'')
                .replace('’', '\'')
                .replace(Regex("\\s+"), " ")
                .trim()
                .lowercase(Locale.ROOT)
        }

        private fun hasMeaningfulWordText(raw: String): Boolean {
            val cleaned = raw
                .replace(Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFE0E\\uFE0F\\uFEFF\\u20E3]"), "")
                .trim()
            if (cleaned.isEmpty()) return false
            return cleaned.any { ch -> Character.isLetter(ch) || Character.isDigit(ch) }
        }

        @Volatile
        private var cachedIncomingAnswerAction: Pair<PendingIntent, Long>? = null

        @Volatile
        private var cachedCallEndAction: Pair<PendingIntent, Long>? = null

        @Volatile
        var lastCallConnectedSignalAtMs: Long = 0L
            private set

        private val cachedReplyActions = ConcurrentHashMap<String, CachedRemoteReplyAction>()
        private val recentSignatures = ConcurrentHashMap<String, Long>()
        private val recentAutoSentReplies = ConcurrentHashMap<String, Pair<String, Long>>()
        private val perContactHistory = ConcurrentHashMap<String, MutableList<String>>()
        private val perContactJarvisReplies = ConcurrentHashMap<String, MutableList<String>>()
        private val pendingBursts = HashMap<String, PendingConversationBurst>()
        private val recentMessages = java.util.Collections.synchronizedList(mutableListOf<IncomingChatNotification>())

        private val _incomingFlow = MutableSharedFlow<IncomingChatNotification>(extraBufferCapacity = 48)
        val incomingFlow: SharedFlow<IncomingChatNotification> = _incomingFlow.asSharedFlow()

        @Volatile
        private var incomingChatListener: ((IncomingChatNotification) -> Unit)? = null

        @JvmStatic
        fun setIncomingChatListener(listener: ((IncomingChatNotification) -> Unit)?) {
            incomingChatListener = listener
        }

        private suspend fun emitIncomingEvent(event: IncomingChatNotification) {
            _incomingFlow.emit(event)
            try {
                incomingChatListener?.invoke(event)
            } catch (_: Exception) {
            }
        }

        @JvmStatic
        fun mapAppLabel(pkg: String): String {
            return when (pkg) {
                "com.whatsapp" -> "WhatsApp"
                "com.whatsapp.w4b" -> "WhatsApp Business"
                "com.instagram.android" -> "Instagram"
                "com.instagram.lite" -> "Instagram Lite"
                "com.facebook.katana" -> "Facebook"
                "com.facebook.orca" -> "Messenger"
                "com.facebook.mlite" -> "Messenger Lite"
                "com.facebook.lite" -> "Facebook Lite"
                "org.telegram.messenger" -> "Telegram"
                "org.thunderdog.challegram" -> "Telegram X"
                "org.telegram.plus" -> "Plus Messenger"
                "org.telegram.messenger.web" -> "Telegram Web"
                "com.google.android.apps.messaging" -> "Google Messages"
                "com.samsung.android.messaging" -> "Samsung Messages"
                "org.thoughtcrime.securesms" -> "Signal"
                "com.snapchat.android" -> "Snapchat"
                "com.linkedin.android" -> "LinkedIn"
                else -> pkg.substringAfterLast('.').replaceFirstChar { it.uppercase(Locale.ROOT) }
            }
        }

        private fun appendContactHistoryLine(convKey: String, line: String) {
            val list = perContactHistory.getOrPut(convKey) { mutableListOf() }
            synchronized(list) {
                if (list.lastOrNull() != line) {
                    list.add(line)
                    while (list.size > 14) {
                        list.removeAt(0)
                    }
                }
            }
        }

        private fun getContactHistoryLines(convKey: String): List<String> {
            val list = perContactHistory[convKey] ?: return emptyList()
            return synchronized(list) { ArrayList(list) }
        }

        private fun getRecentRepliesForContact(convKey: String): List<String> {
            val list = perContactJarvisReplies[convKey] ?: return emptyList()
            return synchronized(list) { ArrayList(list) }
        }

        private fun recordSentReply(convKey: String, assistantName: String, replyText: String) {
            recentAutoSentReplies[convKey] = replyText to System.currentTimeMillis()
            appendContactHistoryLine(convKey, "$assistantName: $replyText")
            val rList = perContactJarvisReplies.getOrPut(convKey) { mutableListOf() }
            synchronized(rList) {
                rList.add(replyText)
                while (rList.size > 6) {
                    rList.removeAt(0)
                }
            }
        }

        private fun upsertRecentMessage(item: IncomingChatNotification) {
            synchronized(recentMessages) {
                val idx = recentMessages.indexOfFirst { it.key == item.key && it.timestampMs == item.timestampMs }
                if (idx >= 0) {
                    recentMessages[idx] = item
                } else {
                    recentMessages.removeAll { it.key == item.key && it.messageText == item.messageText }
                    recentMessages.add(0, item)
                }
                while (recentMessages.size > 40) {
                    recentMessages.removeAt(recentMessages.lastIndex)
                }
            }
        }

        @JvmStatic
        fun isConnected(): Boolean = instance != null

        @JvmStatic
        fun triggerIncomingCallAnswerAction(): Boolean {
            val svc = instance ?: return false
            val cached = cachedIncomingAnswerAction ?: return false
            if (System.currentTimeMillis() - cached.second > 45_000L) {
                cachedIncomingAnswerAction = null
                return false
            }
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val opts = ActivityOptions.makeBasic()
                    opts.setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                    cached.first.send(
                        svc.applicationContext,
                        0,
                        null,
                        null,
                        null,
                        null,
                        opts.toBundle()
                    )
                } else {
                    cached.first.send()
                }
                cachedIncomingAnswerAction = null
                true
            } catch (_: Exception) {
                try {
                    cached.first.send()
                    cachedIncomingAnswerAction = null
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }

        @JvmStatic
        fun triggerIncomingOrOngoingCallEndAction(): Boolean {
            val svc = instance ?: return false
            val cached = cachedCallEndAction ?: return false
            if (System.currentTimeMillis() - cached.second > 60 * 60_000L) {
                cachedCallEndAction = null
                return false
            }
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val opts = ActivityOptions.makeBasic()
                    opts.setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                    cached.first.send(
                        svc.applicationContext,
                        0,
                        null,
                        null,
                        null,
                        null,
                        opts.toBundle()
                    )
                } else {
                    cached.first.send()
                }
                cachedCallEndAction = null
                true
            } catch (_: Exception) {
                try {
                    cached.first.send()
                    cachedCallEndAction = null
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }

        @JvmStatic
        fun resetCallConnectedSignal() {
            lastCallConnectedSignalAtMs = 0L
        }

        @JvmStatic
        fun hasRecentCallConnectedSignal(sinceMs: Long): Boolean {
            return lastCallConnectedSignalAtMs >= sinceMs && lastCallConnectedSignalAtMs > 0L
        }

        @JvmStatic
        fun getRecentNotifications(): List<IncomingChatNotification> =
            synchronized(recentMessages) { ArrayList(recentMessages) }

        @JvmStatic
        fun sendDirectRemoteReply(notificationKey: String, replyText: String): Boolean {
            val svc = instance ?: return false
            val cached = cachedReplyActions[notificationKey] ?: return false
            val actionIntent = cached.actionIntent ?: return false
            val remoteInputs = cached.remoteInputs ?: return false
            if (remoteInputs.isEmpty()) return false
            return try {
                val fillIntent = Intent()
                val bundle = Bundle()
                for (input in remoteInputs) {
                    bundle.putCharSequence(input.resultKey, replyText)
                }
                RemoteInput.addResultsToIntent(remoteInputs, fillIntent, bundle)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val opts = ActivityOptions.makeBasic()
                    opts.setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                    actionIntent.send(
                        svc.applicationContext,
                        0,
                        fillIntent,
                        null,
                        null,
                        null,
                        opts.toBundle()
                    )
                } else {
                    actionIntent.send(svc.applicationContext, 0, fillIntent)
                }
                true
            } catch (_: Exception) {
                try {
                    val fillIntent = Intent()
                    val bundle = Bundle()
                    for (input in remoteInputs) {
                        bundle.putCharSequence(input.resultKey, replyText)
                    }
                    RemoteInput.addResultsToIntent(remoteInputs, fillIntent, bundle)
                    actionIntent.send(svc.applicationContext, 0, fillIntent)
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }

        @JvmStatic
        fun tryAccessibilityReplyFallback(notificationKey: String, replyText: String): Boolean {
            val svc = instance ?: return false
            val acc = JarvisAccessibilityService.getInstance() ?: return false
            val cached = cachedReplyActions[notificationKey] ?: return false
            return try {
                val fgBefore = acc.foregroundPackageName ?: ""
                if (fgBefore != cached.packageName && cached.contentIntent != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        val opts = ActivityOptions.makeBasic()
                        opts.setPendingIntentBackgroundActivityStartMode(
                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                        )
                        cached.contentIntent.send(svc.applicationContext, 0, null, null, null, null, opts.toBundle())
                    } else {
                        cached.contentIntent.send()
                    }
                    Thread.sleep(900L)
                }
                val currentFg = acc.foregroundPackageName ?: ""
                if (currentFg != cached.packageName) {
                    return false
                }
                val outcome = acc.typeTextDetailed(replyText, true, null)
                outcome.success
            } catch (_: Exception) {
                false
            }
        }

        @JvmStatic
        fun approveAndSendDraft(notificationKey: String, customReply: String? = null): Boolean {
            val cleanCustom = customReply?.trim() ?: ""
            val existing = synchronized(recentMessages) {
                recentMessages.firstOrNull { it.key == notificationKey }
            } ?: return false

            val finalReply = if (cleanCustom.isNotEmpty()) cleanCustom else existing.generatedReply.trim()
            if (finalReply.isEmpty()) return false

            var sent = sendDirectRemoteReply(notificationKey, finalReply)
            if (!sent) {
                sent = tryAccessibilityReplyFallback(notificationKey, finalReply)
            }
            if (sent) {
                val ctx = instance?.applicationContext
                val assistantName = if (ctx != null) {
                    UserConfigRepository.getInstance(ctx).currentConfig.assistantName
                } else {
                    "JARVIS"
                }
                recordSentReply("${existing.packageName}|${existing.senderName}", assistantName, finalReply)
                val updated = existing.copy(
                    autoReplied = true,
                    generatedReply = finalReply,
                    status = "approved_sent",
                    skipReason = ""
                )
                upsertRecentMessage(updated)
                instance?.scope?.launch {
                    emitIncomingEvent(updated)
                }
            }
            return sent
        }

        @JvmStatic
        fun dismissDraft(notificationKey: String): Boolean {
            val existing = synchronized(recentMessages) {
                recentMessages.firstOrNull { it.key == notificationKey }
            } ?: return false
            val updated = existing.copy(
                status = "skipped",
                skipReason = "Dismissed by user"
            )
            upsertRecentMessage(updated)
            instance?.scope?.launch {
                emitIncomingEvent(updated)
            }
            return true
        }
    }
}
