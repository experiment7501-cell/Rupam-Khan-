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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
    val senderName: String,
    val messageText: String,
    val timestampMs: Long,
    val hasDirectRemoteReply: Boolean,
    val autoReplied: Boolean = false,
    val generatedReply: String = ""
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("key", key)
            put("packageName", packageName)
            put("senderName", senderName)
            put("messageText", messageText)
            put("timestampMs", timestampMs)
            put("hasDirectRemoteReply", hasDirectRemoteReply)
            put("autoReplied", autoReplied)
            put("generatedReply", generatedReply)
        }
    }
}

class JarvisNotificationListenerService : NotificationListenerService() {

    private data class CachedRemoteReplyAction(
        val actionIntent: PendingIntent,
        val remoteInputs: Array<RemoteInput>,
        val senderName: String,
        val packageName: String,
        val capturedAtMs: Long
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
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notificationSbn = sbn ?: return
        val pkg = notificationSbn.packageName ?: return
        if (pkg == packageName) return

        val notification = notificationSbn.notification ?: return

        // 1) Observe native Phone/Dialer call notifications for:
        //    (a) Incoming caller name/number resolution on Android 12+ (where TelephonyCallback omits number)
        //    (b) True outgoing call-connected chronometer detection WITHOUT needing Default Phone App!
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

        // Ignore echo notifications triggered by our own auto-reply within 12 seconds
        val now = System.currentTimeMillis()
        val lastSent = recentAutoSentReplies["$pkg|$senderName"]
        if (lastSent != null && now - lastSent.second < 12_000L) {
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
        if (recentSignatures.size > 200) {
            val cutoff = now - 60_000L
            recentSignatures.entries.removeIf { it.value < cutoff }
        }

        val sbnKey = notificationSbn.key ?: return
        val replyAction = findRemoteInputAction(notification)
        if (replyAction != null) {
            val remoteInputs = replyAction.remoteInputs
            val actionIntent = replyAction.actionIntent
            if (remoteInputs != null && remoteInputs.isNotEmpty() && actionIntent != null) {
                cachedReplyActions[sbnKey] = CachedRemoteReplyAction(
                    actionIntent = actionIntent,
                    remoteInputs = remoteInputs,
                    senderName = senderName,
                    packageName = pkg,
                    capturedAtMs = now
                )
                if (cachedReplyActions.size > 64) {
                    val actionCutoff = now - 30 * 60_000L
                    cachedReplyActions.entries.removeIf { it.value.capturedAtMs < actionCutoff }
                }
            }
        }

        val event = IncomingChatNotification(
            key = sbnKey,
            packageName = pkg,
            senderName = senderName,
            messageText = messageText,
            timestampMs = now,
            hasDirectRemoteReply = replyAction != null
        )
        synchronized(recentMessages) {
            recentMessages.add(0, event)
            while (recentMessages.size > 30) {
                recentMessages.removeAt(recentMessages.lastIndex)
            }
        }

        scope.launch {
            _incomingFlow.emit(event)
            if (JarvisCallManager.isCallActiveOrRingingStatic()) {
                return@launch
            }
            if (cfg.effectiveAutoPilotActive &&
                cfg.effectiveMessagingMode == MessagingAutoPilotMode.FULL_AUTONOMOUS &&
                replyAction != null
            ) {
                val replyText = CallerIntelligencePipeline.generateStyleMatchedChatReply(
                    config = cfg,
                    appPackage = pkg,
                    senderName = senderName,
                    incomingMessage = messageText,
                    conversationHistory = historyLines,
                    context = applicationContext
                )
                if (replyText.isNotBlank()) {
                    val sent = sendDirectRemoteReply(sbnKey, replyText)
                    if (sent) {
                        recentAutoSentReplies["$pkg|$senderName"] = replyText to System.currentTimeMillis()
                        val updated = event.copy(autoReplied = true, generatedReply = replyText)
                        synchronized(recentMessages) {
                            val idx = recentMessages.indexOfFirst { it.key == sbnKey && it.timestampMs == now }
                            if (idx >= 0) {
                                recentMessages[idx] = updated
                            }
                        }
                        _incomingFlow.emit(updated)
                    }
                }
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val notificationSbn = sbn ?: return
        val pkg = notificationSbn.packageName ?: return
        if (pkg == packageName) return
        val notification = notificationSbn.notification ?: return
        if (isNativeCallNotification(pkg, notification)) {
            cachedIncomingAnswerAction = null
            JarvisCallManager.getInstance(applicationContext).onNativeCallNotificationRemoved(pkg)
        }
    }

    private fun isNativeCallNotification(pkg: String, notification: Notification): Boolean {
        if (notification.category == Notification.CATEGORY_CALL) return true
        val lowerPkg = pkg.lowercase(Locale.ROOT)
        return NATIVE_DIALER_PACKAGES.any { lowerPkg == it || lowerPkg.contains("incallui") || lowerPkg.contains("dialer") }
    }

    private fun observeNativePhoneCallNotification(pkg: String, notification: Notification) {
        try {
            val extras = notification.extras ?: return
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim() ?: ""
            val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim() ?: ""
            val combined = "$title $text $subText".lowercase(Locale.ROOT)

            val showChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
            val isDialingOrRingingText = combined.contains("dialing") ||
                combined.contains("dialling") ||
                combined.contains("calling") ||
                combined.contains("ringing") ||
                combined.contains("connecting") ||
                combined.contains("incoming call") ||
                combined.contains("missed call")

            val hasTimerPattern = CALL_TIMER_REGEX.containsMatchIn("$text $subText")
            val isOngoingCall = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0
            val chronometerActive = isOngoingCall &&
                !isDialingOrRingingText &&
                ((showChronometer && notification.`when` > 0L) || hasTimerPattern)

            if (chronometerActive) {
                lastCallConnectedSignalAtMs = System.currentTimeMillis()
                cachedIncomingAnswerAction = null
            } else {
                // Capture native dialer Answer PendingIntent so auto-answer works even when TelecomManager is restricted
                val actions = notification.actions
                if (actions != null) {
                    for (action in actions) {
                        val intent = action.actionIntent ?: continue
                        val label = action.title?.toString()?.trim()?.lowercase(Locale.ROOT) ?: ""
                        if (label.isEmpty()) continue
                        val isReject = label.contains("reject") || label.contains("decline") ||
                            label.contains("dismiss") || label.contains("end") ||
                            label.contains("hang") || label.contains("mute") || label.contains("speaker")
                        val isAnswer = label.contains("answer") || label.contains("accept") ||
                            label.contains("pick up") || label.contains("receive") ||
                            label.contains("उत्तर") || label == "ok"
                        if (!isReject && isAnswer) {
                            cachedIncomingAnswerAction = intent to System.currentTimeMillis()
                            break
                        }
                    }
                }
            }

            JarvisCallManager.getInstance(applicationContext).onNativeCallNotificationObserved(
                packageName = pkg,
                title = title,
                text = text,
                isConnectedChronometer = chronometerActive,
                isDialingOrRinging = isDialingOrRingingText
            )
        } catch (_: Exception) {
        }
    }

    private data class ExtractedChatPayload(
        val senderName: String,
        val latestMessage: String,
        val historyLines: List<String>
    )

    private fun extractMessagingStyleOrFallback(
        notification: Notification,
        cfg: UserPersonalizationConfig
    ): ExtractedChatPayload? {
        val extras = notification.extras ?: return null
        val userSelfLower = cfg.userName.trim().lowercase(Locale.ROOT)

        try {
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
            if (style != null && style.messages.isNotEmpty()) {
                val convTitle = style.conversationTitle?.toString()?.trim() ?: ""
                val validMsgs = style.messages.filter { msg ->
                    val txt = msg.text?.toString()?.trim() ?: ""
                    txt.isNotEmpty()
                }
                if (validMsgs.isNotEmpty()) {
                    val lastMsg = validMsgs.last()
                    val lastSender = lastMsg.person?.name?.toString()?.trim() ?: ""
                    val lastSenderLower = lastSender.lowercase(Locale.ROOT)

                    // Skip if the latest message in the notification was sent by the user / JARVIS itself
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
                    val history = validMsgs.takeLast(8).mapNotNull { m ->
                        val t = m.text?.toString()?.trim() ?: ""
                        if (t.isEmpty()) null else {
                            val who = m.person?.name?.toString()?.trim()?.ifEmpty { effectiveSender } ?: effectiveSender
                            "$who: $t"
                        }
                    }
                    return ExtractedChatPayload(
                        senderName = cleanSenderTitle(effectiveSender),
                        latestMessage = lastMsg.text?.toString()?.trim() ?: "",
                        historyLines = history
                    )
                }
            }
        } catch (_: Exception) {
        }

        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim() ?: ""

        if (rawTitle.isEmpty() || text.isEmpty()) return null
        return ExtractedChatPayload(
            senderName = cleanSenderTitle(rawTitle),
            latestMessage = text,
            historyLines = listOf("${cleanSenderTitle(rawTitle)}: $text")
        )
    }

    private fun cleanSenderTitle(raw: String): String {
        // Strip unread count badges like "Rahul (3 messages)" -> "Rahul"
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
            (lowerTitle == "whatsapp" && lowerText.contains("new messages")) ||
            (lowerTitle == "telegram" && lowerText.contains("new messages")) ||
            (lowerTitle == "instagram" && lowerText.contains("new messages"))
    }

    private fun findRemoteInputAction(notification: Notification): Notification.Action? {
        val actions = notification.actions ?: return null
        for (action in actions) {
            val inputs = action.remoteInputs ?: continue
            if (inputs.isNotEmpty() && action.actionIntent != null) {
                return action
            }
        }
        // Check Android WearableExtender actions (used by some messaging apps like Telegram/Instagram/Messenger)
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

        @Volatile
        private var cachedIncomingAnswerAction: Pair<PendingIntent, Long>? = null

        @Volatile
        var lastCallConnectedSignalAtMs: Long = 0L
            private set

        private val cachedReplyActions = ConcurrentHashMap<String, CachedRemoteReplyAction>()
        private val recentSignatures = ConcurrentHashMap<String, Long>()
        private val recentAutoSentReplies = ConcurrentHashMap<String, Pair<String, Long>>()
        private val recentMessages = java.util.Collections.synchronizedList(mutableListOf<IncomingChatNotification>())

        private val _incomingFlow = MutableSharedFlow<IncomingChatNotification>(extraBufferCapacity = 32)
        val incomingFlow: SharedFlow<IncomingChatNotification> = _incomingFlow.asSharedFlow()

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
            return try {
                val fillIntent = Intent()
                val bundle = Bundle()
                for (input in cached.remoteInputs) {
                    bundle.putCharSequence(input.resultKey, replyText)
                }
                RemoteInput.addResultsToIntent(cached.remoteInputs, fillIntent, bundle)

                // Android 14/15/16 Background Activity Launch (BAL) safe PendingIntent dispatch
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val opts = ActivityOptions.makeBasic()
                    opts.setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                    cached.actionIntent.send(
                        svc.applicationContext,
                        0,
                        fillIntent,
                        null,
                        null,
                        null,
                        opts.toBundle()
                    )
                } else {
                    cached.actionIntent.send(svc.applicationContext, 0, fillIntent)
                }
                true
            } catch (_: Exception) {
                try {
                    val fillIntent = Intent()
                    val bundle = Bundle()
                    for (input in cached.remoteInputs) {
                        bundle.putCharSequence(input.resultKey, replyText)
                    }
                    RemoteInput.addResultsToIntent(cached.remoteInputs, fillIntent, bundle)
                    cached.actionIntent.send(svc.applicationContext, 0, fillIntent)
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }
    }
}
