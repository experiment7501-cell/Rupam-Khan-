package com.jarvis.assistant.autoreply

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.context.JarvisContextEngine
import com.jarvis.assistant.macro.MacroExecutionLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import android.app.NotificationChannel
import android.app.NotificationManager
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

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
    val language: String = "hinglish", // "bangla" | "benglish" | "hinglish" | "english"
    val skipReason: String = "",
    val decision: String = "AUTO_SEND", // "IGNORE" | "DRAFT_ONLY" | "AUTO_SEND"
    val confidence: Float = 0.85f,
    val riskFlags: List<String> = emptyList(),
    val triageReason: String = "",
    val id: String = UUID.randomUUID().toString(),
    val messageFingerprint: String = "",
    val replySource: String = "", // "gemini" | "cloud" | "local_fallback" | ""
    val fallbackReason: String = "",
    val senderKey: String = JarvisAutonomousDatabase.normalizeContactRuleKey(senderName),
    val decisionStatus: String = "",
    val matchedStatus: String = "",
    val activePersonaStatus: String = "",
    val situationalTag: String = ""
) {
    val resolvedDecisionStatus: AutoReplyDecisionStatus
        get() = AutoReplyDecisionStatus.fromWireOrLegacy(
            decisionStatus = decisionStatus.ifBlank { null },
            legacyStatus = status,
            legacyDecision = decision,
            autoReplied = autoReplied
        )

    val auditReason: String
        get() = skipReason.trim()
            .ifEmpty { triageReason.trim() }
            .ifEmpty { fallbackReason.trim() }

    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("id", id)
            put("messageFingerprint", messageFingerprint)
            put("key", key)
            put("packageName", packageName)
            put("appLabel", appLabel)
            put("senderName", senderName)
            put("senderKey", senderKey.ifBlank { JarvisAutonomousDatabase.normalizeContactRuleKey(senderName) })
            put("messageText", messageText)
            put("timestampMs", timestampMs)
            put("hasDirectRemoteReply", hasDirectRemoteReply)
            put("autoReplied", autoReplied)
            put("generatedReply", generatedReply)
            put("status", status)
            put("decisionStatus", resolvedDecisionStatus.wireValue)
            put("matchedStatus", matchedStatus.ifBlank { status })
            put("activePersonaStatus", activePersonaStatus)
            put("situationalTag", situationalTag)
            put("intent", intent)
            put("urgency", urgency)
            put("relationship", relationship)
            put("language", language)
            put("skipReason", skipReason)
            put("decision", decision)
            put("confidence", confidence.toDouble())
            put("riskFlags", JSONArray(riskFlags))
            put("triageReason", triageReason)
            put("replySource", replySource)
            put("fallbackReason", fallbackReason)
        }
    }
}

data class ActiveNotificationEntry(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val senderName: String,
    val conversationTitle: String = "",
    val messageText: String,
    val timestampMs: Long,
    val hasDirectRemoteReply: Boolean,
    val isActive: Boolean = true,
    val category: String = "",
    val subText: String = ""
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("key", key)
            put("packageName", packageName)
            put("appLabel", appLabel)
            put("senderName", senderName)
            put("conversationTitle", conversationTitle)
            put("messageText", messageText)
            put("timestampMs", timestampMs)
            put("hasDirectRemoteReply", hasDirectRemoteReply)
            put("isActive", isActive)
            put("category", category)
            put("subText", subText)
        }
    }
}

data class NotificationListenerHealth(
    val permissionGranted: Boolean,
    val listenerConnected: Boolean,
    val redactionBypassReady: Boolean,
    val activeCount: Int,
    val replyableActiveCount: Int
)

data class DirectReplyOutcome(
    val success: Boolean,
    val appLabel: String = "",
    val senderName: String = "",
    val message: String = "",
    val fallbackReason: String = ""
)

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
        val seenMessageHashes: MutableSet<String> = LinkedHashSet(),
        var historyLines: List<String> = emptyList(),
        var isGroupConversation: Boolean = false,
        var subText: String = "",
        var job: Job? = null
    )

    internal data class SentReplyEchoEntry(
        val normalizedText: String,
        val sentAtMs: Long,
        val token: String
    )

    internal data class PostReplyCooldownRecord(
        val sentAtMs: Long,
        val packageName: String,
        val repliedToSenderNormalized: String,
        val repliedToMessageNormalized: String,
        val lastSentReplyNormalized: String,
        val token: String
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val macroLockReleaseListener: () -> Unit = {
        scope.launch {
            flushDeferredAccessibilityReplies()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        boundState = true
        _isBoundFlow.value = true
        MacroExecutionLock.registerOnReleasedListener(macroLockReleaseListener)
        scope.launch {
            loadPersistedNotifications(applicationContext)
            AutoReplyGuardrailEngine.hydrateState(applicationContext)
            hydrateThreadWatermarks(applicationContext)
            syncActiveNotificationsFromBinder()
        }
    }

    override fun onListenerDisconnected() {
        MacroExecutionLock.unregisterOnReleasedListener(macroLockReleaseListener)
        if (instance === this) {
            instance = null
            boundState = false
            _isBoundFlow.value = false
        }
        val appCtx = runCatching { applicationContext }.getOrNull()
        if (appCtx != null && isPermissionGranted(appCtx)) {
            requestRebindIfPermitted(appCtx)
        }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        MacroExecutionLock.unregisterOnReleasedListener(macroLockReleaseListener)
        if (instance === this) {
            instance = null
            boundState = false
            _isBoundFlow.value = false
        }
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notificationSbn = sbn ?: return
        val pkg = notificationSbn.packageName ?: return
        // CRITICAL INFINITE-LOOP GUARD: Reject JARVIS's own summary/draft notifications immediately before any parsing
        if (pkg == packageName || pkg == applicationContext.packageName) return

        val notification = notificationSbn.notification ?: return
        val sbnKey = notificationSbn.key ?: return

        // FAST BINDER-THREAD PRE-FILTER: Drop ongoing/foreground alerts and bare group summaries
        // (FLAG_GROUP_SUMMARY without a valid RemoteInput reply action). Replyable grouped summaries
        // pass into the off-Binder canonical convKey + monotonic timestamp + ref-counted Mutex dedup path.
        if (isOngoingOrProgressSystemNotification(notification)) return

        val now = System.currentTimeMillis()
        // NON-BLOCKING BINDER HANDOFF: Never run DB, ContextEngine, or MessagingStyle parsing on Binder thread.
        val job = scope.launch {
            handleNotificationPostedOffBinder(notificationSbn, pkg, notification, sbnKey, now)
        }
        pendingNotificationJobs.add(job)
        job.invokeOnCompletion { pendingNotificationJobs.remove(job) }
    }

    private suspend fun handleNotificationPostedOffBinder(
        notificationSbn: StatusBarNotification,
        pkg: String,
        notification: Notification,
        sbnKey: String,
        now: Long
    ) {
        val configRepo = UserConfigRepository.getInstance(applicationContext)
        val cfg = configRepo.currentConfig

        // STRICT BUCKET ISOLATION: Only whitelisted messaging/communication apps enter registry or auto-reply.
        if (!cfg.whitelistedPackages.contains(pkg)) return
        indexSbnIntoRegistryIfEligible(notificationSbn, cfg, now)

        val extras = notification.extras
        val remoteInputHistory = extractRemoteInputHistory(extras)

        val replyAction = findRemoteInputActionCompat(notification)
        val remoteInputs = replyAction?.remoteInputs
        val actionIntent = replyAction?.actionIntent
        val hasDirectReply = remoteInputs != null && remoteInputs.isNotEmpty() && actionIntent != null

        // SAFEGUARD 2: Strict MessagingStyle & fallback self-sender extraction (returns null on self-sent messages)
        val extracted = extractMessagingStyleOrFallback(notification, cfg)
        if (extracted == null) {
            handlePotentialSelfReplyTurnReset(
                notification = notification,
                sbnKey = sbnKey,
                pkg = pkg,
                remoteInputHistory = remoteInputHistory,
                cfg = cfg,
                nowMs = now
            )
            return
        }
        val senderName = extracted.senderName
        val messageText = extracted.latestMessage
        val historyLines = extracted.historyLines

        if (senderName.isEmpty() || messageText.isEmpty()) return
        if (isIgnoredSystemOrOngoingBanner(senderName, messageText)) return
        // Check ongoing/upload progress banners without discarding missing-RemoteInput messages silently
        if (isBlockedSystemOrProgressNotification(notification, senderName, messageText, hasDirectReply = true)) return

        val convKey = buildCanonicalConversationKey(
            packageName = pkg,
            senderName = senderName,
            conversationTitle = extracted.conversationTitle,
            isGroupConversation = extracted.isGroupConversation
        )

        // Stale MessagingStyle epoch watermark: drop re-posted history arrays older than the last processed message
        if (extracted.latestMessageEpochMs > 0L && isStaleThreadWatermark(convKey, extracted.latestMessageEpochMs)) {
            return
        }

        // SAFEGUARD 1: Ignore RemoteInput Echoes (Notification.EXTRA_REMOTE_INPUT_HISTORY)
        if (isRemoteInputEchoUpdate(
                remoteInputHistory = remoteInputHistory,
                latestMessage = messageText,
                senderName = senderName,
                rawText = extracted.rawText,
                rawBigText = extracted.rawBigText,
                sbnKey = sbnKey,
                convKey = convKey,
                packageName = pkg,
                nowMs = now
            )
        ) {
            return
        }

        // SAFEGUARD 3: Recently Sent Reply Cache (2-minute TTL Echo Filter across sbn.key, convKey, and package)
        if (isRecentlySentReplyEcho(
                sbnKey = sbnKey,
                convKey = convKey,
                packageName = pkg,
                senderName = senderName,
                incomingText = messageText,
                nowMs = now
            )
        ) {
            return
        }

        // SAFEGUARD 4: 5-Second Post-Reply Echo Guard per sbn.key (ignores immediate Android RemoteInput re-post echo;
        // NO timed per-sender cooldown — follow-up messages from the same contact are always handled normally)
        if (shouldDropDueToPostReplyCooldown(
                sbnKey = sbnKey,
                senderName = senderName,
                messageText = messageText,
                nowMs = now
            )
        ) {
            return
        }

        // Persistent anti-requeue fingerprint gate: never re-queue an already dismissed or already sent message
        val msgFingerprint = computeMessageFingerprint(pkg, senderName, messageText)
        if (isFingerprintHandled(msgFingerprint, applicationContext)) {
            return
        }

        // Dedup identical notification bursts within 6 seconds (prevents duplicate Skipped or Burst entries)
        val signature = "$convKey|${normalizeEchoText(messageText)}"
        val prevTime = recentSignatures[signature] ?: 0L
        if (now - prevTime < 6_000L) return
        recentSignatures[signature] = now
        if (recentSignatures.size > 240) {
            val cutoff = now - 60_000L
            recentSignatures.entries.removeIf { it.value < cutoff }
        }
        if (extracted.latestMessageEpochMs > 0L) {
            recordThreadWatermark(convKey, extracted.latestMessageEpochMs, applicationContext)
        }

        val appLabel = mapAppLabel(pkg)

        // MANDATORY AUDIT LOGGING FOR ALL SKIP/DROP PATHS:
        // Never silently return after extracting a genuine incoming peer message from a monitored app.
        if (!cfg.effectiveAutoReplyActive) {
            recordSkippedIncomingAudit(
                context = applicationContext,
                sbnKey = sbnKey,
                packageName = pkg,
                appLabel = appLabel,
                senderName = senderName,
                messageText = messageText,
                timestampMs = now,
                hasDirectRemoteReply = hasDirectReply,
                cfg = cfg,
                skipReason = "Skipped: Auto-Reply paused",
                messageFingerprint = msgFingerprint
            )
            return
        }

        if (!cfg.voiceOverrideActive && cfg.availabilityStatus == AvailabilityStatus.AVAILABLE) {
            recordSkippedIncomingAudit(
                context = applicationContext,
                sbnKey = sbnKey,
                packageName = pkg,
                appLabel = appLabel,
                senderName = senderName,
                messageText = messageText,
                timestampMs = now,
                hasDirectRemoteReply = hasDirectReply,
                cfg = cfg,
                skipReason = "Skipped: Status AVAILABLE",
                messageFingerprint = msgFingerprint
            )
            return
        }

        val immediateContactRule = runCatching {
            JarvisAutonomousDatabase.getInstance(applicationContext).getRuleForSender(senderName)
        }.getOrNull()
        if (immediateContactRule?.ruleMode == ContactAutoReplyRuleMode.BLOCK) {
            recordSkippedIncomingAudit(
                context = applicationContext,
                sbnKey = sbnKey,
                packageName = pkg,
                appLabel = appLabel,
                senderName = senderName,
                messageText = messageText,
                timestampMs = now,
                hasDirectRemoteReply = hasDirectReply,
                cfg = cfg,
                skipReason = "Skipped: Blocked contact (${immediateContactRule.displayName})",
                messageFingerprint = msgFingerprint
            )
            return
        }

        val activeChatNow = runCatching {
            JarvisContextEngine.getInstance(applicationContext).shouldSkipAutoReplyForActiveChat(
                incomingPackage = pkg,
                incomingSenderName = senderName
            )
        }.getOrDefault(false)
        if (activeChatNow) {
            recordSkippedIncomingAudit(
                context = applicationContext,
                sbnKey = sbnKey,
                packageName = pkg,
                appLabel = appLabel,
                senderName = senderName,
                messageText = messageText,
                timestampMs = now,
                hasDirectRemoteReply = hasDirectReply,
                cfg = cfg,
                skipReason = "Skipped: Active-Chat Guard",
                messageFingerprint = msgFingerprint
            )
            return
        }

        val incomingMediaKind = AutoReplyGuardrailEngine.classifyMediaOrReelShare(
            message = messageText,
            subText = extracted.subText,
            appPackage = pkg
        )

        val immediateDropReason: String? = when {
            notification.category == Notification.CATEGORY_PROMO ->
                "Skipped: Promotional notification"
            AutoReplyHyperContextEngine.isBotOrOfficialSystemAccount(senderName) ||
                isAutomatedBotOrOtpNotification(senderName, messageText) ->
                "Skipped: Automated bot or OTP"
            isStoryLikeOrMessageReactionNotification(
                sender = senderName,
                message = messageText,
                subText = extracted.subText,
                summaryText = extracted.summaryText
            ) ->
                "Skipped: Story/reaction notification"
            !hasDirectReply ->
                "Skipped: Missing RemoteInput"
            extracted.isGroupConversation && !AutoReplyHyperContextEngine.isGroupMessageAddressingUser(messageText, cfg) ->
                "Skipped: Group chat (not mentioned)"
            AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply(messageText) ->
                "Skipped: Emoji-only message"
            AutoReplyHyperContextEngine.isShortLowSignalAcknowledgement(messageText) ->
                "Skipped: Short/ack-only message"
            incomingMediaKind == MediaShareKind.EPHEMERAL_PLACEHOLDER ->
                "Skipped: Ephemeral/media placeholder"
            else -> null
        }
        if (immediateDropReason != null) {
            recordSkippedIncomingAudit(
                context = applicationContext,
                sbnKey = sbnKey,
                packageName = pkg,
                appLabel = appLabel,
                senderName = senderName,
                messageText = messageText,
                timestampMs = now,
                hasDirectRemoteReply = hasDirectReply,
                cfg = cfg,
                skipReason = immediateDropReason,
                messageFingerprint = msgFingerprint
            )
            return
        }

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

        // Append incoming message to rolling per-contact thread memory & durable SQLite thread turns
        appendContactHistoryLine(convKey, "$senderName: $messageText")
        runCatching {
            JarvisAutonomousDatabase.getInstance(applicationContext).appendThreadTurn(
                threadKey = convKey,
                senderRole = "sender",
                senderName = senderName,
                messageText = messageText,
                timestampMs = now
            )
        }

        val debounceWindowMs = (cfg.burstDebounceSeconds.coerceIn(2, 12) * 1_000L)
        val dedupHash = "${normalizeEchoText(messageText)}|${now / 4_000L}"

        // Coalesce rapid message bursts from the same sender using adaptive debounce window before analyzing & replying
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
            if (target.seenMessageHashes.add(dedupHash) && target.messages.lastOrNull() != messageText) {
                target.messages.add(messageText)
            }
            if (historyLines.isNotEmpty()) {
                target.historyLines = historyLines
            }
            target.isGroupConversation = target.isGroupConversation || extracted.isGroupConversation
            if (extracted.subText.isNotBlank()) {
                target.subText = extracted.subText
            }
            target.job?.cancel()
            target.job = scope.launch {
                delay(debounceWindowMs)
                val snapshot = synchronized(pendingBursts) {
                    val cur = pendingBursts[convKey]
                    if (cur === target) {
                        pendingBursts.remove(convKey)
                        cur
                    } else {
                        null
                    }
                } ?: return@launch
                processCoalescedConversationBurstWithWakeLock(snapshot)
            }
            target
        }
        // Keep compiler happy about burst reference
        if (burst.messages.isEmpty()) return
    }

    private suspend fun processCoalescedConversationBurstWithWakeLock(burst: PendingConversationBurst) {
        val wakeLock = runCatching {
            val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Jarvis:AutoReplyBurst")?.apply {
                setReferenceCounted(false)
                acquire(25_000L)
            }
        }.getOrNull()
        val entry = acquireConversationLockRef(burst.convKey)
        var locked = false
        try {
            locked = withTimeoutOrNull(CONVERSATION_LOCK_TIMEOUT_MS) {
                entry.mutex.lock()
                true
            } ?: false
            if (!locked) {
                Log.w("JarvisNLS", "Timed out waiting for conversation mutex on ${burst.convKey}; skipping duplicate burst")
                return
            }
            processCoalescedConversationBurst(burst)
        } finally {
            if (locked) {
                runCatching { entry.mutex.unlock() }
            }
            releaseConversationLockRef(burst.convKey, entry)
            runCatching {
                if (wakeLock != null && wakeLock.isHeld) {
                    wakeLock.release()
                }
            }
        }
    }

    private fun persistAndScheduleCommitments(
        burst: PendingConversationBurst,
        cfg: UserPersonalizationConfig,
        mergedIncoming: String,
        jarvisReplyText: String,
        urgencyLevel: MessageUrgencyLevel,
        sourceMessageId: String,
        nowMs: Long
    ) {
        val extracted = CommitmentExtractor.extractFromConversationTurn(
            senderName = burst.senderName,
            incomingMessage = mergedIncoming,
            jarvisReplyText = jarvisReplyText,
            urgencyLevel = urgencyLevel
        ) ?: return
        runCatching {
            val db = JarvisAutonomousDatabase.getInstance(applicationContext)
            val mutation = db.applyExtractedCommitment(
                senderName = burst.senderName,
                appPackage = burst.packageName,
                appLabel = burst.appLabel,
                commitment = extracted,
                createdAtMs = nowMs,
                sourceMessageId = sourceMessageId
            )
            for (cancelledId in mutation.cancelledIds) {
                CommitmentReminderScheduler.cancelFollowUp(applicationContext, cancelledId)
            }
            val activeFollowUp = mutation.followUp
            if (activeFollowUp != null &&
                activeFollowUp.timingType == CommitmentTimingType.TIMED &&
                activeFollowUp.triggerAtMillis != null
            ) {
                CommitmentReminderScheduler.scheduleFollowUp(
                    context = applicationContext,
                    followUp = activeFollowUp,
                    config = cfg,
                    nowMs = nowMs
                )
            }
        }
    }

    private suspend fun processCoalescedConversationBurst(burst: PendingConversationBurst) {
        val cfg = UserConfigRepository.getInstance(applicationContext).currentConfig
        val filteredLines = coalesceMeaningfulBurstLines(burst.messages)
        val rawMediaFallbackLines = if (filteredLines.isEmpty()) {
            burst.messages.map { it.trim() }.filter { line ->
                line.isNotEmpty() &&
                    AutoReplyGuardrailEngine.classifyMediaOrReelShare(
                        message = line,
                        subText = burst.subText,
                        appPackage = burst.packageName
                    ).let {
                        it == MediaShareKind.INSTAGRAM_REEL_OR_POST || it == MediaShareKind.GENERAL_MEDIA_SHARE
                    }
            }
        } else {
            emptyList()
        }
        val effectiveLines = if (filteredLines.isNotEmpty()) filteredLines else rawMediaFallbackLines
        val mergedIncoming = effectiveLines.joinToString("\n").trim()
        val now = System.currentTimeMillis()
        if (mergedIncoming.isEmpty()) {
            val rawJoined = burst.messages.joinToString("\n").trim()
            if (rawJoined.isNotEmpty()) {
                recordSkippedIncomingAudit(
                    context = applicationContext,
                    sbnKey = burst.latestSbnKey,
                    packageName = burst.packageName,
                    appLabel = burst.appLabel,
                    senderName = burst.senderName,
                    messageText = rawJoined,
                    timestampMs = burst.latestTimestampMs,
                    hasDirectRemoteReply = burst.hasDirectRemoteReply,
                    cfg = cfg,
                    skipReason = "Skipped: Short/ack-only message"
                )
            }
            return
        }

        val burstFingerprint = computeMessageFingerprint(burst.packageName, burst.senderName, mergedIncoming)
        val preMediaKind = AutoReplyGuardrailEngine.classifyMediaOrReelShare(
            message = mergedIncoming,
            subText = burst.subText,
            appPackage = burst.packageName
        )

        // Silent echo & duplicate defense-in-depth guards
        if (isFingerprintHandled(burstFingerprint, applicationContext) ||
            isSelfSender(
                senderName = burst.senderName,
                senderKey = null,
                styleUserKey = null,
                extraSelfDisplayName = null,
                styleUserName = null,
                cfg = cfg
            ) || isRecentlySentReplyEcho(
                sbnKey = burst.latestSbnKey,
                convKey = burst.convKey,
                packageName = burst.packageName,
                senderName = burst.senderName,
                incomingText = mergedIncoming,
                nowMs = now
            )
        ) {
            return
        }

        // Content filter re-check -> always log to Skipped ledger rather than dropping silently
        val burstPreSkipReason: String? = when {
            AutoReplyHyperContextEngine.isBotOrOfficialSystemAccount(burst.senderName) ->
                "Skipped: Automated bot or OTP"
            AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply(mergedIncoming) ->
                "Skipped: Emoji-only message"
            AutoReplyHyperContextEngine.isShortLowSignalAcknowledgement(mergedIncoming) ->
                "Skipped: Short/ack-only message"
            preMediaKind == MediaShareKind.EPHEMERAL_PLACEHOLDER ->
                "Skipped: Ephemeral/media placeholder"
            burst.isGroupConversation && !AutoReplyHyperContextEngine.isGroupMessageAddressingUser(mergedIncoming, cfg) ->
                "Skipped: Group chat (not mentioned)"
            else -> null
        }
        if (burstPreSkipReason != null) {
            recordSkippedIncomingAudit(
                context = applicationContext,
                sbnKey = burst.latestSbnKey,
                packageName = burst.packageName,
                appLabel = burst.appLabel,
                senderName = burst.senderName,
                messageText = mergedIncoming,
                timestampMs = burst.latestTimestampMs,
                hasDirectRemoteReply = burst.hasDirectRemoteReply,
                cfg = cfg,
                skipReason = burstPreSkipReason,
                messageFingerprint = burstFingerprint
            )
            return
        }

        // On-demand ~360ms sensor-fusion burst (never continuous polling); empty tag when toggle is off
        val sensorSnapshot = DeviceSensorContextSampler.sampleOnDemand(
            context = applicationContext,
            enabled = cfg.sensorFusedAwarenessEnabled,
            nowMs = now
        )

        val baseEvent = IncomingChatNotification(
            key = burst.latestSbnKey,
            packageName = burst.packageName,
            appLabel = burst.appLabel,
            senderName = burst.senderName,
            messageText = mergedIncoming,
            timestampMs = burst.latestTimestampMs,
            hasDirectRemoteReply = burst.hasDirectRemoteReply,
            status = "received",
            id = UUID.randomUUID().toString(),
            messageFingerprint = burstFingerprint,
            senderKey = JarvisAutonomousDatabase.normalizeContactRuleKey(burst.senderName),
            activePersonaStatus = cfg.availabilityStatus.displayLabel,
            situationalTag = sensorSnapshot.situationalTag
        )
        upsertRecentMessage(baseEvent, applicationContext)
        emitIncomingEvent(baseEvent)

        if (!cfg.effectiveAutoReplyActive) {
            val pausedSkipped = baseEvent.copy(
                status = "skipped",
                decision = "IGNORE",
                decisionStatus = AutoReplyDecisionStatus.SKIPPED.wireValue,
                confidence = 1.0f,
                triageReason = "Skipped: Auto-Reply paused",
                skipReason = "Skipped: Auto-Reply paused"
            )
            upsertRecentMessage(pausedSkipped, applicationContext)
            emitIncomingEvent(pausedSkipped)
            return
        }

        if (!cfg.voiceOverrideActive && cfg.availabilityStatus == AvailabilityStatus.AVAILABLE) {
            val availableSkipped = baseEvent.copy(
                status = "skipped",
                decision = "IGNORE",
                decisionStatus = AutoReplyDecisionStatus.SKIPPED.wireValue,
                confidence = 1.0f,
                triageReason = "Skipped: Status AVAILABLE",
                skipReason = "Skipped: Status AVAILABLE"
            )
            upsertRecentMessage(availableSkipped, applicationContext)
            emitIncomingEvent(availableSkipped)
            return
        }

        // Check per-contact Auto-Reply rule (BLOCK vs ALWAYS_ALLOW) strictly BEFORE escalation or reply
        val contactRule = runCatching {
            JarvisAutonomousDatabase.getInstance(applicationContext).getRuleForSender(burst.senderName)
        }.getOrNull()
        if (contactRule?.ruleMode == ContactAutoReplyRuleMode.BLOCK) {
            val blockedSkipped = baseEvent.copy(
                status = "skipped",
                decision = "IGNORE",
                decisionStatus = AutoReplyDecisionStatus.SKIPPED.wireValue,
                confidence = 1.0f,
                triageReason = "Skipped: Blocked contact (${contactRule.displayName})",
                skipReason = "Skipped: Blocked contact (${contactRule.displayName})"
            )
            upsertRecentMessage(blockedSkipped, applicationContext)
            emitIncomingEvent(blockedSkipped)
            return
        }

        // Media / Instagram Reels filter BEFORE LLM/turn-cap/urgency
        if ((preMediaKind == MediaShareKind.INSTAGRAM_REEL_OR_POST || preMediaKind == MediaShareKind.GENERAL_MEDIA_SHARE) &&
            (cfg.mediaReelsHandlingMode == MediaReelsHandlingMode.IGNORE || cfg.availabilityStatus == AvailabilityStatus.AVAILABLE)
        ) {
            val mediaSkipReason = if (preMediaKind == MediaShareKind.INSTAGRAM_REEL_OR_POST) {
                "Skipped: Instagram Reel/Media filter"
            } else {
                "Skipped: Media share filter"
            }
            val mediaSkipped = baseEvent.copy(
                status = "skipped",
                decision = "IGNORE",
                confidence = 1.0f,
                riskFlags = listOf("MEDIA_ONLY"),
                triageReason = mediaSkipReason,
                skipReason = mediaSkipReason
            )
            upsertRecentMessage(mediaSkipped, applicationContext)
            emitIncomingEvent(mediaSkipped)
            return
        }

        // Deterministic Prompt-Injection & AI-Probing Firewall BEFORE LLM / emergency bypass
        // Decision 2: Send one brief polite boundary reply per sender per 15m window, then silently skip.
        when (val probingDecision = AutoReplyGuardrailEngine.evaluatePromptInjectionOrProbing(
            packageName = burst.packageName,
            senderName = burst.senderName,
            rawMessage = mergedIncoming,
            config = cfg,
            nowMs = now,
            isGroupConversation = burst.isGroupConversation
        )) {
            is ProbingBoundaryDecision.SendBoundaryReplyOnce -> {
                val boundaryReply = probingDecision.boundaryReply
                var boundarySent = false
                if (cfg.effectiveAutoReplyActive &&
                    cfg.effectiveMessagingMode != MessagingAutoReplyMode.ASK_BEFORE_REPLYING &&
                    CallerIntelligencePipeline.isSafeOutgoingReplyText(boundaryReply)
                ) {
                    val bToken = preRegisterOutgoingReplyEchoGuard(
                        sbnKey = burst.latestSbnKey,
                        convKey = burst.convKey,
                        packageName = burst.packageName,
                        senderName = burst.senderName,
                        repliedToMessage = mergedIncoming,
                        replyText = boundaryReply
                    )
                    if (cachedReplyActions[burst.latestSbnKey]?.actionIntent == null) {
                        runCatching { syncActiveNotificationsFromBinder() }
                    }
                    val canDirect = burst.hasDirectRemoteReply ||
                        (cachedReplyActions[burst.latestSbnKey]?.actionIntent != null &&
                            !cachedReplyActions[burst.latestSbnKey]?.remoteInputs.isNullOrEmpty())
                    if (canDirect) {
                        boundarySent = sendDirectRemoteReply(burst.latestSbnKey, boundaryReply)
                    }
                    if (!boundarySent) {
                        rollbackPreRegisteredReplyEchoGuard(
                            sbnKey = burst.latestSbnKey,
                            convKey = burst.convKey,
                            packageName = burst.packageName,
                            token = bToken
                        )
                    }
                }
                val boundaryEvent = if (boundarySent) {
                    recordSentReplyHistory(burst.convKey, cfg.assistantName, boundaryReply, applicationContext)
                    recordSentFingerprint(burstFingerprint, applicationContext, now)
                    baseEvent.copy(
                        autoReplied = true,
                        generatedReply = boundaryReply,
                        status = "auto_sent",
                        decision = "AUTO_SEND",
                        confidence = 1.0f,
                        riskFlags = listOf("PROMPT_INJECTION_BOUNDARY"),
                        triageReason = probingDecision.reason,
                        replySource = "deterministic_boundary"
                    )
                } else {
                    baseEvent.copy(
                        status = "skipped",
                        decision = "IGNORE",
                        confidence = 1.0f,
                        riskFlags = listOf("PROMPT_INJECTION"),
                        triageReason = probingDecision.reason,
                        skipReason = probingDecision.reason
                    )
                }
                upsertRecentMessage(boundaryEvent, applicationContext)
                emitIncomingEvent(boundaryEvent)
                return
            }

            is ProbingBoundaryDecision.SilentSkip -> {
                val injectionSkipped = baseEvent.copy(
                    status = "skipped",
                    decision = "IGNORE",
                    confidence = 1.0f,
                    riskFlags = listOf("PROMPT_INJECTION"),
                    triageReason = probingDecision.reason,
                    skipReason = probingDecision.reason
                )
                upsertRecentMessage(injectionSkipped, applicationContext)
                emitIncomingEvent(injectionSkipped)
                return
            }

            ProbingBoundaryDecision.Allow -> Unit
        }

        // Multi-lingual urgency & emergency classification + incoming commitment extraction & scheduling
        val urgencyAssessment = UrgencyClassifier.classify(
            packageName = burst.packageName,
            senderName = burst.senderName,
            messageText = mergedIncoming,
            nowMs = now
        )
        persistAndScheduleCommitments(
            burst = burst,
            cfg = cfg,
            mergedIncoming = mergedIncoming,
            jarvisReplyText = "",
            urgencyLevel = urgencyAssessment.level,
            sourceMessageId = baseEvent.id,
            nowMs = now
        )

        if (urgencyAssessment.shouldTriggerEmergencyAlert) {
            UrgencyClassifier.triggerEmergencyEscalation(
                context = applicationContext,
                senderName = burst.senderName,
                appLabel = burst.appLabel,
                messageText = mergedIncoming,
                isOnCall = sensorSnapshot.deviceAudioState == SensorDeviceAudioState.ON_VOICE_OR_VOIP_CALL
            )
            // Decision 3: Instant calm Emergency Ack for any non-blocked sender — bypasses typing delay, Quiet Hours & turn cap
            if (urgencyAssessment.level == MessageUrgencyLevel.EMERGENCY &&
                cfg.effectiveAutoReplyActive &&
                cfg.effectiveMessagingMode != MessagingAutoReplyMode.ASK_BEFORE_REPLYING
            ) {
                val emergencyAck = UrgencyClassifier.buildEmergencyInstantAck(
                    userTitle = cfg.formattedUserTitle,
                    incomingText = mergedIncoming
                )
                val emToken = preRegisterOutgoingReplyEchoGuard(
                    sbnKey = burst.latestSbnKey,
                    convKey = burst.convKey,
                    packageName = burst.packageName,
                    senderName = burst.senderName,
                    repliedToMessage = mergedIncoming,
                    replyText = emergencyAck
                )
                if (cachedReplyActions[burst.latestSbnKey]?.actionIntent == null) {
                    runCatching { syncActiveNotificationsFromBinder() }
                }
                val canDirect = burst.hasDirectRemoteReply ||
                    (cachedReplyActions[burst.latestSbnKey]?.actionIntent != null &&
                        !cachedReplyActions[burst.latestSbnKey]?.remoteInputs.isNullOrEmpty())
                val emergencySent = if (canDirect) {
                    sendDirectRemoteReply(burst.latestSbnKey, emergencyAck)
                } else {
                    false
                }
                if (emergencySent) {
                    recordSentReplyHistory(burst.convKey, cfg.assistantName, emergencyAck, applicationContext)
                    recordSentFingerprint(burstFingerprint, applicationContext, now)
                    val emergencySentEvent = baseEvent.copy(
                        autoReplied = true,
                        generatedReply = emergencyAck,
                        status = "auto_sent",
                        intent = "emergency",
                        urgency = MessageUrgencyLevel.EMERGENCY.wireValue,
                        decision = "AUTO_SEND",
                        confidence = 1.0f,
                        riskFlags = listOf("EMERGENCY_INSTANT_ACK"),
                        triageReason = "Emergency Instant Ack (bypassed typing delay & turn cap)",
                        replySource = "deterministic_emergency_ack"
                    )
                    upsertRecentMessage(emergencySentEvent, applicationContext)
                    emitIncomingEvent(emergencySentEvent)
                    AutoReplyBriefingCoordinator.recordConfirmedAutoSent(
                        context = applicationContext,
                        id = emergencySentEvent.id,
                        appPackage = emergencySentEvent.packageName,
                        appLabel = emergencySentEvent.appLabel,
                        senderName = emergencySentEvent.senderName,
                        threadKey = burst.convKey,
                        incomingSnippet = mergedIncoming,
                        sentReplyText = emergencyAck,
                        timestampMs = emergencySentEvent.timestampMs
                    )
                    persistAndScheduleCommitments(
                        burst = burst,
                        cfg = cfg,
                        mergedIncoming = mergedIncoming,
                        jarvisReplyText = emergencyAck,
                        urgencyLevel = urgencyAssessment.level,
                        sourceMessageId = emergencySentEvent.id,
                        nowMs = now
                    )
                    return
                } else {
                    rollbackPreRegisteredReplyEchoGuard(
                        sbnKey = burst.latestSbnKey,
                        convKey = burst.convKey,
                        packageName = burst.packageName,
                        token = emToken
                    )
                }
            }
        }

        if (cfg.isWithinQuietHours(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) &&
            contactRule?.ruleMode != ContactAutoReplyRuleMode.ALWAYS_ALLOW &&
            !urgencyAssessment.shouldBypassQuietHours
        ) {
            val quietSkipped = baseEvent.copy(
                status = "skipped",
                decision = "IGNORE",
                decisionStatus = AutoReplyDecisionStatus.SKIPPED.wireValue,
                urgency = urgencyAssessment.level.wireValue,
                triageReason = "Skipped: Quiet Hours active",
                skipReason = "Skipped: Quiet Hours active"
            )
            upsertRecentMessage(quietSkipped, applicationContext)
            emitIncomingEvent(quietSkipped)
            return
        }

        // Phase 1 Active-Chat Auto-Reply Guard: skip replying if user already has this exact chat open
        // (covers ACTIVELY_TYPING_IN_CHAT, ACTIVELY_USING_PHONE, and PASSIVE_VIEWING while unlocked).
        val userActivelyInChat = runCatching {
            JarvisContextEngine.getInstance(applicationContext).shouldSkipAutoReplyForActiveChat(
                incomingPackage = burst.packageName,
                incomingSenderName = burst.senderName
            )
        }.getOrDefault(false)
        if (userActivelyInChat) {
            val activeChatSkipped = baseEvent.copy(
                status = "skipped",
                decision = "IGNORE",
                decisionStatus = AutoReplyDecisionStatus.SKIPPED.wireValue,
                confidence = 1.0f,
                urgency = urgencyAssessment.level.wireValue,
                triageReason = "Skipped: Active-Chat Guard",
                skipReason = "Skipped: Active-Chat Guard"
            )
            upsertRecentMessage(activeChatSkipped, applicationContext)
            emitIncomingEvent(activeChatSkipped)
            return
        }

        // Uniform Anti-Chatbot Per-Sender Turn Cap (applies to ALL contacts including VIP Always-Reply)
        val turnCapCheck = AutoReplyGuardrailEngine.canAutoReplyNow(
            packageName = burst.packageName,
            senderName = burst.senderName,
            config = cfg,
            nowMs = now,
            isGroupConversation = burst.isGroupConversation
        )
        if (!turnCapCheck.allowed) {
            val turnCapSkipped = baseEvent.copy(
                status = "skipped",
                decision = "IGNORE",
                confidence = 1.0f,
                urgency = urgencyAssessment.level.wireValue,
                triageReason = turnCapCheck.skipReason,
                skipReason = turnCapCheck.skipReason
            )
            upsertRecentMessage(turnCapSkipped, applicationContext)
            emitIncomingEvent(turnCapSkipped)
            return
        }

        // Merge persisted multi-turn SQLite history (up to 20 turns) + notification history + rolling per-contact thread memory + optional foreground open-screen context
        val persistedTurns = runCatching {
            JarvisAutonomousDatabase.getInstance(applicationContext)
                .getRecentThreadTurns(burst.convKey, limit = 20)
        }.getOrDefault(emptyList())
        val combinedHistory = LinkedHashSet<String>()
        persistedTurns.forEach { turn -> combinedHistory.add(turn.toFormattedTurn()) }
        getContactHistoryLines(burst.convKey).forEach { combinedHistory.add(it) }
        burst.historyLines.forEach { combinedHistory.add(it) }

        val screenContextLines = mutableListOf<String>()
        try {
            val acc = JarvisAccessibilityService.getInstance()
            val fgPkg = acc?.foregroundPackageName ?: ""
            if (acc != null && fgPkg == burst.packageName) {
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
        val alreadySentAwayIntro = hasRecentFullAwayIntro(burst.convKey, now)

        val rawAnalysis = CallerIntelligencePipeline.analyzeAndGenerateSmartChatReply(
            config = cfg,
            appPackage = burst.packageName,
            appLabel = burst.appLabel,
            senderName = burst.senderName,
            incomingMessage = mergedIncoming,
            conversationHistory = combinedHistory.toList(),
            previousJarvisReplies = previousReplies,
            screenContext = screenContextLines,
            isGroupConversation = burst.isGroupConversation,
            context = applicationContext,
            threadTurns = persistedTurns,
            sensorContext = sensorSnapshot,
            urgencyAssessment = urgencyAssessment
        )
        val analysis = if (alreadySentAwayIntro &&
            !rawAnalysis.shouldSkip &&
            rawAnalysis.replyText.isNotBlank() &&
            looksLikeFullAwayIntroReply(rawAnalysis.replyText)
        ) {
            val briefAck = when (rawAnalysis.detectedLanguage) {
                "bangla" -> "নোট করে রাখলাম, ফ্রি হলেই দেখে নেবেন।"
                "benglish" -> "Note kore rakhlam, free holei dekhe deben."
                "english" -> "Noted — I'll pass this along."
                else -> "Note kar liya hai, free hote hi dekh lenge."
            }
            rawAnalysis.copy(replyText = briefAck)
        } else {
            rawAnalysis
        }

        if (analysis.shouldSkip || analysis.decision == "IGNORE" || analysis.replyText.isBlank()) {
            val skippedEvent = baseEvent.copy(
                status = "skipped",
                intent = analysis.intent,
                urgency = analysis.urgency,
                relationship = analysis.relationship,
                language = analysis.detectedLanguage,
                skipReason = analysis.skipReason.ifEmpty { analysis.triageReason.ifEmpty { "Skipped automatically" } },
                decision = "IGNORE",
                confidence = analysis.confidence,
                riskFlags = analysis.riskFlags,
                triageReason = analysis.triageReason,
                replySource = analysis.replySource,
                fallbackReason = analysis.fallbackReason
            )
            upsertRecentMessage(skippedEvent, applicationContext)
            emitIncomingEvent(skippedEvent)
            return
        }

        // ZERO-LEAK ERROR GUARD: Never send any reply that fails safety or sensitive-data validation
        if (!CallerIntelligencePipeline.isSafeOutgoingReplyText(analysis.replyText) ||
            AutoReplyGuardrailEngine.containsSensitiveLeak(
                candidateReply = analysis.replyText,
                activeScreenSummary = screenContextLines.joinToString(" ")
            )
        ) {
            val unsafeSkipped = baseEvent.copy(
                status = "skipped",
                intent = analysis.intent,
                urgency = analysis.urgency,
                relationship = analysis.relationship,
                language = analysis.detectedLanguage,
                skipReason = "Zero-Leak guard blocked invalid reply payload",
                decision = "IGNORE",
                confidence = 0.0f,
                riskFlags = analysis.riskFlags,
                triageReason = "Zero-Leak guard blocked invalid reply payload",
                replySource = analysis.replySource,
                fallbackReason = analysis.fallbackReason
            )
            upsertRecentMessage(unsafeSkipped, applicationContext)
            emitIncomingEvent(unsafeSkipped)
            return
        }

        val mode = cfg.effectiveMessagingMode
        val hasFinancialHold = analysis.riskFlags.contains("MONEY_UPI")
        val shouldQueueAsDraft = mode == MessagingAutoReplyMode.ASK_BEFORE_REPLYING || hasFinancialHold

        if (shouldQueueAsDraft) {
            val draftReason = when {
                mode == MessagingAutoReplyMode.ASK_BEFORE_REPLYING -> "Ask Before Replying mode active"
                hasFinancialHold -> "Financial / UPI request held for approval"
                else -> analysis.triageReason.ifBlank { "Queued for approval" }
            }
            val draftEvent = baseEvent.copy(
                autoReplied = false,
                generatedReply = analysis.replyText,
                status = "queued_draft",
                intent = analysis.intent,
                urgency = analysis.urgency,
                relationship = analysis.relationship,
                language = analysis.detectedLanguage,
                skipReason = draftReason,
                decision = "DRAFT_ONLY",
                confidence = analysis.confidence,
                riskFlags = analysis.riskFlags,
                triageReason = draftReason,
                replySource = analysis.replySource,
                fallbackReason = analysis.fallbackReason
            )
            upsertRecentMessage(draftEvent, applicationContext)
            emitIncomingEvent(draftEvent)
            AutoReplyBriefingCoordinator.recordPersistedDraftPending(
                context = applicationContext,
                id = draftEvent.id,
                appPackage = draftEvent.packageName,
                appLabel = draftEvent.appLabel,
                senderName = draftEvent.senderName,
                threadKey = burst.convKey,
                incomingSnippet = mergedIncoming,
                proposedReplyText = analysis.replyText,
                timestampMs = draftEvent.timestampMs
            )
            postActionableDraftNotification(applicationContext, draftEvent)
            return
        }

        // Optional human-paced natural typing delay (1.5s - 4.0s) with mid-delay user intervention watch
        if (cfg.naturalDelayEnabled) {
            val typingDelayMs = (1_500L + (analysis.replyText.length * 18L)).coerceIn(1_500L, 4_000L)
            val watchResult = MidDelayInterventionMonitor.awaitDelayWithInterventionWatch(
                context = applicationContext,
                packageName = burst.packageName,
                senderName = burst.senderName,
                delayMs = typingDelayMs,
                hasNewerBurst = {
                    synchronized(pendingBursts) {
                        pendingBursts.containsKey(burst.convKey)
                    }
                },
                isNotificationStillActive = {
                    val active = runCatching { activeNotifications }.getOrNull() ?: return@awaitDelayWithInterventionWatch true
                    active.any { it.key == burst.latestSbnKey }
                }
            )
            if (watchResult.aborted) {
                if (watchResult.reason != TypingDelayAbortReason.SUPERSEDED_BY_NEW_BURST) {
                    val reasonText = watchResult.auditSkipReason.ifBlank {
                        MidDelayInterventionMonitor.AUDIT_SKIP_USER_INTERVENED
                    }
                    val intervenedSkipped = baseEvent.copy(
                        status = "skipped",
                        intent = analysis.intent,
                        urgency = analysis.urgency,
                        relationship = analysis.relationship,
                        language = analysis.detectedLanguage,
                        skipReason = reasonText,
                        decision = "IGNORE",
                        confidence = 1.0f,
                        riskFlags = analysis.riskFlags,
                        triageReason = reasonText,
                        replySource = analysis.replySource,
                        fallbackReason = analysis.fallbackReason
                    )
                    upsertRecentMessage(intervenedSkipped, applicationContext)
                    emitIncomingEvent(intervenedSkipped)
                }
                return
            }
        }

        // CRITICAL RACE-CONDITION GUARD:
        // Pre-register the reply in the 2-minute echo cache AND activate the 5-second sbn.key cooldown
        // BEFORE dispatching RemoteInput, because Android/Instagram/WhatsApp can re-post the echo
        // notification on another binder thread before PendingIntent.send() even returns.
        val dispatchToken = preRegisterOutgoingReplyEchoGuard(
            sbnKey = burst.latestSbnKey,
            convKey = burst.convKey,
            packageName = burst.packageName,
            senderName = burst.senderName,
            repliedToMessage = mergedIncoming,
            replyText = analysis.replyText
        )

        // FULL_AUTONOMOUS: Dispatch reply via silent RemoteInput first (refreshing binder cache if needed), then Accessibility fallback
        if (cachedReplyActions[burst.latestSbnKey]?.actionIntent == null) {
            runCatching { syncActiveNotificationsFromBinder() }
        }
        val canDirectReply = burst.hasDirectRemoteReply ||
            (cachedReplyActions[burst.latestSbnKey]?.actionIntent != null &&
                !cachedReplyActions[burst.latestSbnKey]?.remoteInputs.isNullOrEmpty())
        var sent = false
        if (canDirectReply) {
            sent = sendDirectRemoteReply(burst.latestSbnKey, analysis.replyText)
        }
        if (!sent) {
            sent = tryAccessibilityReplyFallback(burst.latestSbnKey, analysis.replyText)
        }

        if (sent) {
            AutoReplyGuardrailEngine.recordAutoReplySent(
                packageName = burst.packageName,
                senderName = burst.senderName,
                nowMs = System.currentTimeMillis(),
                isGroupConversation = burst.isGroupConversation
            )
            AutoReplyGuardrailEngine.persistState(applicationContext)
            recordSentReplyHistory(burst.convKey, cfg.assistantName, analysis.replyText, applicationContext)
            recordFullAwayIntroSent(burst.convKey, analysis.replyText, System.currentTimeMillis())
            recordSentFingerprint(burstFingerprint, applicationContext, now)
            prunePendingDraftsForSentMessage(
                fingerprint = burstFingerprint,
                sbnKey = burst.latestSbnKey,
                context = applicationContext
            )
            val sentEvent = baseEvent.copy(
                autoReplied = true,
                generatedReply = analysis.replyText,
                status = "auto_sent",
                intent = analysis.intent,
                urgency = analysis.urgency,
                relationship = analysis.relationship,
                language = analysis.detectedLanguage,
                decision = "AUTO_SEND",
                confidence = analysis.confidence,
                riskFlags = analysis.riskFlags,
                triageReason = analysis.triageReason,
                replySource = analysis.replySource,
                fallbackReason = analysis.fallbackReason
            )
            upsertRecentMessage(sentEvent, applicationContext)
            emitIncomingEvent(sentEvent)
            AutoReplyBriefingCoordinator.recordConfirmedAutoSent(
                context = applicationContext,
                id = sentEvent.id,
                appPackage = sentEvent.packageName,
                appLabel = sentEvent.appLabel,
                senderName = sentEvent.senderName,
                threadKey = burst.convKey,
                incomingSnippet = mergedIncoming,
                sentReplyText = analysis.replyText,
                timestampMs = sentEvent.timestampMs
            )
            // Decisions 4 & 5: Dual-source commitment merge (incoming + JARVIS outgoing reply) + Alarm scheduling
            persistAndScheduleCommitments(
                burst = burst,
                cfg = cfg,
                mergedIncoming = mergedIncoming,
                jarvisReplyText = analysis.replyText,
                urgencyLevel = urgencyAssessment.level,
                sourceMessageId = sentEvent.id,
                nowMs = System.currentTimeMillis()
            )
        } else {
            rollbackPreRegisteredReplyEchoGuard(
                sbnKey = burst.latestSbnKey,
                convKey = burst.convKey,
                packageName = burst.packageName,
                token = dispatchToken
            )
            // Surface as draft so user can tap Send Reply manually if app blocked background dispatch
            val fallbackDraft = baseEvent.copy(
                autoReplied = false,
                generatedReply = analysis.replyText,
                status = "queued_draft",
                intent = analysis.intent,
                urgency = analysis.urgency,
                relationship = analysis.relationship,
                language = analysis.detectedLanguage,
                skipReason = "Background reply unavailable; ready for one-tap send",
                decision = "DRAFT_ONLY",
                confidence = analysis.confidence,
                riskFlags = analysis.riskFlags,
                triageReason = "Background reply unavailable; ready for one-tap send",
                replySource = analysis.replySource,
                fallbackReason = analysis.fallbackReason
            )
            upsertRecentMessage(fallbackDraft, applicationContext)
            emitIncomingEvent(fallbackDraft)
            AutoReplyBriefingCoordinator.recordPersistedDraftPending(
                context = applicationContext,
                id = fallbackDraft.id,
                appPackage = fallbackDraft.packageName,
                appLabel = fallbackDraft.appLabel,
                senderName = fallbackDraft.senderName,
                threadKey = burst.convKey,
                incomingSnippet = mergedIncoming,
                proposedReplyText = analysis.replyText,
                timestampMs = fallbackDraft.timestampMs
            )
            postActionableDraftNotification(applicationContext, fallbackDraft)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val sbnKey = sbn?.key ?: return
        markNotificationRemoved(sbnKey)
        cachedReplyActions.remove(sbnKey)
    }

    private fun syncActiveNotificationsFromBinder() {
        val activeList = runCatching { activeNotifications }.getOrNull() ?: return
        val cfg = UserConfigRepository.getInstance(applicationContext).currentConfig
        val now = System.currentTimeMillis()
        val liveKeys = HashSet<String>(activeList.size)
        for (sbn in activeList) {
            val key = sbn?.key ?: continue
            liveKeys.add(key)
            val n = sbn.notification ?: continue
            // Skip ongoing/foreground alerts and bare group summaries (no RemoteInput); replyable
            // grouped summaries pass through Wave 5A canonical convKey + timestamp + Mutex dedup.
            if (isOngoingOrProgressSystemNotification(n)) continue
            indexSbnIntoRegistryIfEligible(sbn, cfg, now)
        }
        for ((key, entry) in activeNotificationRegistry.entries) {
            if (entry.isActive && !liveKeys.contains(key)) {
                activeNotificationRegistry[key] = entry.copy(
                    isActive = false,
                    hasDirectRemoteReply = false
                )
                cachedReplyActions.remove(key)
            }
        }
    }

    private fun indexSbnIntoRegistryIfEligible(
        sbn: StatusBarNotification,
        cfg: UserPersonalizationConfig,
        nowMs: Long
    ) {
        val pkg = sbn.packageName ?: return
        val sbnKey = sbn.key ?: return
        val notification = sbn.notification ?: return
        if (pkg == packageName || pkg == applicationContext.packageName) return
        // STRICT BUCKET ISOLATION: Only whitelisted messaging/communication apps may populate notification/message buckets.
        if (!cfg.whitelistedPackages.contains(pkg)) return
        if (isOngoingOrProgressSystemNotification(notification)) return
        if (notification.category == Notification.CATEGORY_PROMO ||
            notification.category == Notification.CATEGORY_TRANSPORT ||
            notification.category == Notification.CATEGORY_RECOMMENDATION
        ) {
            return
        }
        if (isSystemOrServiceNotification(applicationContext, pkg, notification)) return

        val extras = notification.extras
        val remoteInputHistory = extractRemoteInputHistory(extras)
        val appLabel = resolveAppLabel(applicationContext, pkg)

        val chatExtracted = extractMessagingStyleOrFallback(notification, cfg)
        val senderName: String
        val messageText: String
        val conversationTitle: String
        val subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

        if (chatExtracted != null) {
            senderName = chatExtracted.senderName
            messageText = chatExtracted.latestMessage
            conversationTitle = chatExtracted.conversationTitle
            val convKey = buildCanonicalConversationKey(
                packageName = pkg,
                senderName = senderName,
                conversationTitle = conversationTitle,
                isGroupConversation = chatExtracted.isGroupConversation
            )
            if (isRemoteInputEchoUpdate(
                    remoteInputHistory = remoteInputHistory,
                    latestMessage = messageText,
                    senderName = senderName,
                    rawText = chatExtracted.rawText,
                    rawBigText = chatExtracted.rawBigText,
                    sbnKey = sbnKey,
                    convKey = convKey,
                    packageName = pkg,
                    nowMs = nowMs
                ) || isRecentlySentReplyEcho(
                    sbnKey = sbnKey,
                    convKey = convKey,
                    packageName = pkg,
                    senderName = senderName,
                    incomingText = messageText,
                    nowMs = nowMs
                )
            ) {
                return
            }
        } else {
            val rawTitle = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val rawText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            val rawBigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
            val inboxLines = runCatching {
                extras?.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                    ?.mapNotNull { it?.toString()?.trim()?.takeIf { line -> line.isNotEmpty() } }
                    ?.joinToString("\n")
            }.getOrNull().orEmpty()
            val body = rawBigText.ifBlank { rawText.ifBlank { inboxLines } }.trim()
            if (body.isEmpty()) return
            val cleanTitle = cleanSenderTitle(rawTitle).ifBlank { appLabel }
            if (isSelfSender(
                    senderName = cleanTitle,
                    senderKey = null,
                    styleUserKey = null,
                    extraSelfDisplayName = extras?.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME)?.toString()?.trim(),
                    styleUserName = null,
                    cfg = cfg
                )
            ) {
                return
            }
            senderName = cleanTitle
            messageText = body
            conversationTitle = rawTitle
        }

        if (senderName.isEmpty() || messageText.isEmpty()) return
        if (isIgnoredSystemOrOngoingBanner(senderName, messageText)) return

        val replyAction = findRemoteInputActionCompat(notification)
        val remoteInputs = replyAction?.remoteInputs
        val actionIntent = replyAction?.actionIntent
        val hasDirectReply = remoteInputs != null && remoteInputs.isNotEmpty() && actionIntent != null

        if (hasDirectReply || notification.contentIntent != null) {
            cachedReplyActions[sbnKey] = CachedRemoteReplyAction(
                actionIntent = if (hasDirectReply) actionIntent else null,
                remoteInputs = if (hasDirectReply) remoteInputs else null,
                contentIntent = notification.contentIntent,
                senderName = senderName,
                packageName = pkg,
                capturedAtMs = nowMs
            )
            if (cachedReplyActions.size > 100) {
                val actionCutoff = nowMs - 30 * 60_000L
                cachedReplyActions.entries.removeIf { it.value.capturedAtMs < actionCutoff }
            }
        }

        val entryTimestamp = if (sbn.postTime > 0L) sbn.postTime else nowMs
        indexNotificationForRegistry(
            ActiveNotificationEntry(
                key = sbnKey,
                packageName = pkg,
                appLabel = appLabel,
                senderName = senderName,
                conversationTitle = conversationTitle,
                messageText = messageText,
                timestampMs = entryTimestamp,
                hasDirectRemoteReply = hasDirectReply,
                isActive = true,
                category = notification.category.orEmpty(),
                subText = subText
            )
        )
    }

    private data class ExtractedChatPayload(
        val senderName: String,
        val latestMessage: String,
        val historyLines: List<String>,
        val isGroupConversation: Boolean,
        val conversationTitle: String = "",
        val subText: String = "",
        val summaryText: String = "",
        val rawText: String = "",
        val rawBigText: String = "",
        val latestMessageEpochMs: Long = 0L
    )

    private fun extractMessagingStyleOrFallback(
        notification: Notification,
        cfg: UserPersonalizationConfig
    ): ExtractedChatPayload? {
        val extras = notification.extras ?: return null
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim() ?: ""
        val summaryText = extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()?.trim() ?: ""
        val extraSelfDisplayName = extras.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME)?.toString()?.trim() ?: ""
        val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim() ?: ""
        val rawBigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim() ?: ""

        try {
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
            if (style != null && style.messages.isNotEmpty()) {
                val convTitle = style.conversationTitle?.toString()?.trim() ?: ""
                val styleUserName = style.user.name?.toString()?.trim() ?: ""
                val styleUserKey = style.user.key?.trim() ?: ""

                val validMsgs = style.messages.filter { msg ->
                    val txt = msg.text?.toString()?.trim() ?: ""
                    txt.isNotEmpty()
                }
                if (validMsgs.isNotEmpty()) {
                    val lastMsg = validMsgs.last()
                    val lastPerson = lastMsg.person
                    val lastSender = lastPerson?.name?.toString()?.trim() ?: ""
                    val lastSenderKey = lastPerson?.key?.trim() ?: ""

                    // SAFEGUARD 2 (Strict MessagingStyle Self-Sender Check):
                    // Per Android MessagingStyle contract, person == null (or blank name) explicitly denotes the
                    // local user's own message. Also drop if sender matches "You", EXTRA_SELF_DISPLAY_NAME,
                    // MessagingStyle.user, configured userName, assistantName, or user's Self Aliases.
                    if (lastPerson == null ||
                        lastSender.isEmpty() ||
                        isSelfSender(
                            senderName = lastSender,
                            senderKey = lastSenderKey,
                            styleUserKey = styleUserKey,
                            extraSelfDisplayName = extraSelfDisplayName,
                            styleUserName = styleUserName,
                            cfg = cfg
                        )
                    ) {
                        return null
                    }

                    val rawLastText = lastMsg.text?.toString()?.trim() ?: ""
                    // Strip WhatsApp quoted-reply header lines (e.g. "You: Kal call karu?\nhaan")
                    // BEFORE self-prefix guard so valid quoted replies from peers are never dropped.
                    val lastText = cleanQuotedReplyMessageBody(
                        rawText = rawLastText,
                        extraSelfDisplayName = extraSelfDisplayName,
                        styleUserName = styleUserName,
                        cfg = cfg
                    )
                    if (lastText.isEmpty() || hasSelfPrefixedMessageBody(lastText, extraSelfDisplayName, styleUserName, cfg)) {
                        return null
                    }

                    val isGroupConv = style.isGroupConversation ||
                        (convTitle.isNotEmpty() && !lastSender.equals(convTitle, ignoreCase = true))

                    val cleanedSender = cleanSenderTitle(lastSender)
                    val history = validMsgs.takeLast(10).mapNotNull { m ->
                        val t = m.text?.toString()?.trim() ?: ""
                        if (t.isEmpty()) {
                            null
                        } else {
                            val mPerson = m.person
                            val mSenderRaw = mPerson?.name?.toString()?.trim() ?: ""
                            val mIsSelf = mPerson == null || mSenderRaw.isEmpty() || isSelfSender(
                                senderName = mSenderRaw,
                                senderKey = mPerson.key?.trim(),
                                styleUserKey = styleUserKey,
                                extraSelfDisplayName = extraSelfDisplayName,
                                styleUserName = styleUserName,
                                cfg = cfg
                            )
                            val who = if (mIsSelf) cfg.assistantName else mSenderRaw
                            val cleanedTurn = if (mIsSelf) t else cleanQuotedReplyMessageBody(
                                rawText = t,
                                extraSelfDisplayName = extraSelfDisplayName,
                                styleUserName = styleUserName,
                                cfg = cfg
                            )
                            if (!mIsSelf && isSingleLineStoryLikeOrMessageReaction(who, cleanedTurn)) {
                                null
                            } else {
                                "$who: $cleanedTurn"
                            }
                        }
                    }
                    return ExtractedChatPayload(
                        senderName = cleanedSender,
                        latestMessage = lastText,
                        historyLines = history,
                        isGroupConversation = isGroupConv,
                        conversationTitle = convTitle.ifBlank { cleanedSender },
                        subText = subText,
                        summaryText = summaryText,
                        rawText = rawText,
                        rawBigText = rawBigText,
                        latestMessageEpochMs = lastMsg.timestamp
                    )
                }
            }
        } catch (_: Exception) {
        }

        // Fallback extraction for BigText / InboxStyle / standard notifications
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()?.trim()
            ?: ""
        val convTitleFallback = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim() ?: ""
        val textLines = runCatching {
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                ?.mapNotNull { it?.toString()?.trim()?.takeIf { line -> line.isNotEmpty() } }
                ?: emptyList()
        }.getOrDefault(emptyList())

        var rawBody = rawBigText.ifEmpty { rawText }.ifEmpty { textLines.lastOrNull().orEmpty() }
        if (rawBody.isEmpty()) return null

        var candidateTitle = cleanSenderTitle(rawTitle)
        // Unwrap generic app-level titles (e.g. title="WhatsApp", text="Rahul: haan" or InboxStyle lines)
        if ((candidateTitle.isEmpty() || isGenericMessagingAppTitle(candidateTitle))) {
            val inlineLine = textLines.lastOrNull() ?: rawBody
            val colonIdx = inlineLine.indexOf(':')
            if (colonIdx in 1..48) {
                val parsedSender = cleanSenderTitle(inlineLine.substring(0, colonIdx))
                val parsedBody = inlineLine.substring(colonIdx + 1).trim()
                if (parsedSender.isNotEmpty() && parsedBody.isNotEmpty() &&
                    !isSelfSender(parsedSender, null, null, extraSelfDisplayName, null, cfg)
                ) {
                    candidateTitle = parsedSender
                    rawBody = parsedBody
                }
            } else if (convTitleFallback.isNotEmpty()) {
                candidateTitle = cleanSenderTitle(convTitleFallback)
            }
        }

        if (candidateTitle.isEmpty()) return null

        val cleanedText = cleanQuotedReplyMessageBody(
            rawText = rawBody,
            extraSelfDisplayName = extraSelfDisplayName,
            styleUserName = null,
            cfg = cfg
        )
        if (cleanedText.isEmpty()) return null

        // Apply strict self-sender check to fallback notification title AND single-line "<Self>: <msg>" body prefix
        if (isSelfSender(
                senderName = candidateTitle,
                senderKey = null,
                styleUserKey = null,
                extraSelfDisplayName = extraSelfDisplayName,
                styleUserName = null,
                cfg = cfg
            ) || hasSelfPrefixedMessageBody(cleanedText, extraSelfDisplayName, null, cfg)
        ) {
            return null
        }

        val isGroupTitle = (rawTitle.contains(":") && !rawTitle.contains("@") && !rawTitle.startsWith("+")) ||
            (convTitleFallback.isNotEmpty() && !convTitleFallback.equals(candidateTitle, ignoreCase = true))
        val fallbackHistory = if (textLines.isNotEmpty()) textLines.takeLast(10) else listOf("$candidateTitle: $cleanedText")
        return ExtractedChatPayload(
            senderName = candidateTitle,
            latestMessage = cleanedText,
            historyLines = fallbackHistory,
            isGroupConversation = isGroupTitle,
            conversationTitle = convTitleFallback.ifBlank { candidateTitle },
            subText = subText,
            summaryText = summaryText,
            rawText = rawText,
            rawBigText = rawBigText
        )
    }

    private fun isGenericMessagingAppTitle(title: String): Boolean {
        return when (title.trim().lowercase(Locale.ROOT)) {
            "whatsapp", "whatsapp business", "instagram", "telegram", "messenger", "messages", "signal" -> true
            else -> false
        }
    }

    private fun cleanSenderTitle(raw: String): String {
        return raw.replace(Regex("\\s*\\(\\d+\\s+(?:new\\s+)?messages?\\)$", RegexOption.IGNORE_CASE), "").trim()
    }

    /**
     * Detects when the human user manually replied in a monitored messaging app notification
     * (MessagingStyle person == null/self or "You: ..." prefix) without matching JARVIS's own
     * recently sent auto-reply echoes, and resets the sender's anti-chatbot turn cap.
     */
    private fun handlePotentialSelfReplyTurnReset(
        notification: Notification,
        sbnKey: String,
        pkg: String,
        remoteInputHistory: List<String>,
        cfg: UserPersonalizationConfig,
        nowMs: Long
    ) {
        val extras = notification.extras ?: return
        val extraSelfDisplayName = extras.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME)?.toString()?.trim() ?: ""
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim() ?: ""
        val rawBigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim() ?: ""

        var peerName = ""
        var selfText = ""

        runCatching {
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
            if (style != null && style.messages.isNotEmpty()) {
                val styleUserName = style.user.name?.toString()?.trim() ?: ""
                val styleUserKey = style.user.key?.trim() ?: ""
                val validMsgs = style.messages.filter { !(it.text?.toString()?.trim().isNullOrEmpty()) }
                if (validMsgs.isNotEmpty()) {
                    val lastMsg = validMsgs.last()
                    val lastPerson = lastMsg.person
                    val lastSender = lastPerson?.name?.toString()?.trim() ?: ""
                    val lastSenderKey = lastPerson?.key?.trim() ?: ""
                    val lastText = lastMsg.text?.toString()?.trim() ?: ""
                    val isLastSelf = lastPerson == null ||
                        lastSender.isEmpty() ||
                        isSelfSender(
                            senderName = lastSender,
                            senderKey = lastSenderKey,
                            styleUserKey = styleUserKey,
                            extraSelfDisplayName = extraSelfDisplayName,
                            styleUserName = styleUserName,
                            cfg = cfg
                        ) ||
                        hasSelfPrefixedMessageBody(lastText, extraSelfDisplayName, styleUserName, cfg)

                    if (isLastSelf) {
                        selfText = lastText
                        val convTitle = style.conversationTitle?.toString()?.trim() ?: ""
                        val candidateFromConv = cleanSenderTitle(convTitle)
                        val candidateFromPeerMsg = validMsgs.lastOrNull { msg ->
                            val p = msg.person ?: return@lastOrNull false
                            val name = p.name?.toString()?.trim() ?: ""
                            name.isNotEmpty() && !isSelfSender(
                                senderName = name,
                                senderKey = p.key?.trim(),
                                styleUserKey = styleUserKey,
                                extraSelfDisplayName = extraSelfDisplayName,
                                styleUserName = styleUserName,
                                cfg = cfg
                            )
                        }?.person?.name?.toString()?.trim()?.let(::cleanSenderTitle).orEmpty()
                        val candidateFromTitle = cleanSenderTitle(rawTitle)

                        peerName = listOf(candidateFromPeerMsg, candidateFromConv, candidateFromTitle)
                            .firstOrNull { cand ->
                                cand.isNotEmpty() && !isSelfSender(
                                    senderName = cand,
                                    senderKey = null,
                                    styleUserKey = styleUserKey,
                                    extraSelfDisplayName = extraSelfDisplayName,
                                    styleUserName = styleUserName,
                                    cfg = cfg
                                )
                            }.orEmpty()
                    }
                }
            }
        }

        if (peerName.isEmpty() && rawTitle.isNotEmpty()) {
            val fallbackBody = rawBigText.ifEmpty { rawText }
            val cleanTitle = cleanSenderTitle(rawTitle)
            if (fallbackBody.isNotEmpty() &&
                hasSelfPrefixedMessageBody(fallbackBody, extraSelfDisplayName, null, cfg) &&
                !isSelfSender(cleanTitle, null, null, extraSelfDisplayName, null, cfg)
            ) {
                peerName = cleanTitle
                selfText = fallbackBody
            }
        }

        if (peerName.isEmpty() || selfText.isEmpty()) return
        val convKey = buildCanonicalConversationKey(
            packageName = pkg,
            senderName = peerName,
            conversationTitle = "",
            isGroupConversation = false
        )
        if (isRemoteInputEchoUpdate(
                remoteInputHistory = remoteInputHistory,
                latestMessage = selfText,
                senderName = peerName,
                rawText = rawText,
                rawBigText = rawBigText,
                sbnKey = sbnKey,
                convKey = convKey,
                packageName = pkg,
                nowMs = nowMs
            ) || isRecentlySentReplyEcho(
                sbnKey = sbnKey,
                convKey = convKey,
                packageName = pkg,
                senderName = peerName,
                incomingText = selfText,
                nowMs = nowMs
            )
        ) {
            return
        }

        AutoReplyGuardrailEngine.resetTurnCapForSender(pkg, peerName)
    }

    private fun isIgnoredSystemOrOngoingBanner(title: String, text: String): Boolean {
        val lowerTitle = title.lowercase(Locale.ROOT)
        val lowerText = text.lowercase(Locale.ROOT)
        val combined = "$lowerTitle $lowerText"
        if (Regex("^\\d+\\s+(?:new\\s+)?messages?\\s+from\\s+\\d+\\s+(?:chats?|conversations?)$")
                .matches(lowerText.trim()) ||
            Regex("^\\d+\\s+(?:new\\s+)?messages?$").matches(lowerText.trim())
        ) {
            return true
        }
        if (Regex("\\b(?:story|reel|video|photo|media|file)?\\s*(?:uploading|downloading|posting|processing|preparing\\s+upload|finishing\\s+up)\\b")
                .containsMatchIn(combined)
        ) {
            return true
        }
        if (Regex("^\\s*\\d{1,3}\\s*%(\\s*\\.{1,3}\\s*\\d{1,3}\\s*%)?\\s*$").matches(text.trim()) ||
            (Regex("\\b\\d{1,3}\\s*%").containsMatchIn(combined) &&
                Regex("\\b(upload|download|post|process|send|load|sync|backup|story|reel|video|photo|media|progress)\\b")
                    .containsMatchIn(combined))
        ) {
            return true
        }
        return lowerText.contains("checking for new messages") ||
            lowerText.contains("whatsapp web is currently active") ||
            lowerText.contains("backup in progress") ||
            lowerText.contains("backing up messages") ||
            lowerText.contains("typing…") ||
            lowerText.contains("typing...") ||
            lowerText.contains("is typing") ||
            lowerText.contains("sending ") ||
            lowerText.contains("uploading") ||
            lowerText.contains("downloading") ||
            lowerText.contains("chat heads active") ||
            lowerText.contains("bubbles active") ||
            (lowerTitle == "whatsapp" && lowerText.contains("new messages")) ||
            (lowerTitle == "telegram" && lowerText.contains("new messages")) ||
            (lowerTitle == "instagram" && lowerText.contains("new messages")) ||
            (lowerTitle == "messenger" && lowerText.contains("new messages")) ||
            (lowerTitle == "messages" && lowerText.contains("new messages"))
    }

    private fun isAutomatedBotOrOtpNotification(sender: String, message: String): Boolean =
        isAutomatedOrTransactionalNotification(sender = sender, message = message)

    data class ResolvedRemoteReplyAction(
        val actionIntent: PendingIntent,
        val remoteInputs: Array<RemoteInput>,
        val title: String = "",
        val source: String = "notification_actions"
    )

    companion object {
        const val SENT_REPLY_ECHO_TTL_MS: Long = 120_000L // 2 minutes
        const val POST_REPLY_COOLDOWN_MS: Long = 5_000L   // 5 seconds per sbn.key
        const val AWAY_INTRO_COOLDOWN_MS: Long = 20L * 60_000L // 20 minutes per sender away-intro window
        const val CONVERSATION_LOCK_TIMEOUT_MS: Long = 30_000L

        private val pendingNotificationJobs = java.util.concurrent.ConcurrentHashMap.newKeySet<Job>()

        @JvmStatic
        @androidx.annotation.VisibleForTesting
        fun drainPendingNotificationWorkForTest(timeoutMs: Long = 5_000L) {
            val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(100L)
            while (System.currentTimeMillis() < deadline) {
                val active = pendingNotificationJobs.toList().filter { it.isActive }
                if (active.isEmpty()) return
                kotlinx.coroutines.runBlocking {
                    kotlinx.coroutines.withTimeoutOrNull(500L) {
                        active.forEach { it.join() }
                    }
                }
            }
        }

        private val SMS_SHORTCODE_SENDER_REGEX = Regex("^[A-Za-z]{2}-[A-Za-z0-9]{2,12}(?:-[A-Za-z])?$")
        private val NO_REPLY_SENDER_REGEX = Regex("(?:no[\\s._-]*reply|do[\\s._-]*not[\\s._-]*reply)", RegexOption.IGNORE_CASE)
        private val OTP_CODE_REGEX = Regex("\\b\\d{4,8}\\b")
        private val OTP_KEYWORD_REGEX = Regex(
            "\\b(?:otp|one[\\s-]*time[\\s-]*password|verification code|security code|passcode|login code|auth code|cvv)\\b",
            RegexOption.IGNORE_CASE
        )
        private val STRICT_AUTOMATED_TEMPLATE_REGEX = Regex(
            "(?:\\b(?:upi\\s*ref|utr\\s*(?:no)?|avbl?\\s*bal(?:ance)?|available\\s*bal(?:ance)?|emi\\s*due|bill\\s*generated|unsubscribe|flat\\s*\\d+%|recharge\\s*now|plan\\s*expired|your\\s+order\\s+is\\s+out\\s+for\\s+delivery|booking\\s+confirmed|a/c\\s*(?:no\\.?\\s*)?[x*]{2,}\\d+|acct\\s*[x*]{2,}\\d+|credited\\s+to\\s+your\\s+a/c|debited\\s+from\\s+your\\s+a/c|track\\s+your\\s+order\\s+at|click\\s+here\\s+to\\s+track)\\b)",
            RegexOption.IGNORE_CASE
        )

        /**
         * General automated/transactional notification guard:
         * - Blocks SMS shortcodes (`AD-HDFCBK`, `VM-IRCTC`), `noreply` senders, OTP messages,
         *   and unmistakable automated banking/delivery/promo templates.
         * - Preserves normal 1-on-1 human chats mentioning `"₹500"`, `"Flipkart link"`, or casual spending.
         */
        @JvmStatic
        fun isAutomatedOrTransactionalNotification(
            sender: String,
            message: String
        ): Boolean {
            val sTrim = sender.trim()
            if (AutoReplyHyperContextEngine.isBotOrOfficialSystemAccount(sTrim)) {
                return true
            }
            if (SMS_SHORTCODE_SENDER_REGEX.matches(sTrim) || NO_REPLY_SENDER_REGEX.containsMatchIn(sTrim)) {
                return true
            }
            val mLower = message.trim().lowercase(Locale.ROOT)
            val hasOtpCode = OTP_CODE_REGEX.containsMatchIn(mLower)
            val hasOtpKeyword = OTP_KEYWORD_REGEX.containsMatchIn(mLower) || mLower.contains("do not share")
            if (hasOtpCode && hasOtpKeyword) {
                return true
            }
            return STRICT_AUTOMATED_TEMPLATE_REGEX.containsMatchIn(mLower)
        }

        internal class RefCountedConversationLock(
            val mutex: Mutex = Mutex(),
            val refCount: AtomicInteger = AtomicInteger(0)
        )

        private val conversationLocks = ConcurrentHashMap<String, RefCountedConversationLock>()
        private val lastFullAwayIntroSentAtByConvKey = ConcurrentHashMap<String, Long>()
        private val UNREAD_BADGE_SUFFIX_REGEX = Regex("\\s*\\(\\d+\\s+(?:new\\s+)?messages?\\)$", RegexOption.IGNORE_CASE)

        @JvmStatic
        fun buildCanonicalConversationKey(
            packageName: String,
            senderName: String,
            conversationTitle: String = "",
            isGroupConversation: Boolean = false
        ): String {
            val cleanPkg = packageName.trim().lowercase(Locale.ROOT)
            val rawTarget = if (isGroupConversation) {
                conversationTitle.ifBlank { senderName }
            } else {
                senderName
            }
            val cleanTarget = rawTarget
                .replace(UNREAD_BADGE_SUFFIX_REGEX, "")
                .replace(Regex("\\s+"), " ")
                .trim()
                .lowercase(Locale.ROOT)
            return if (isGroupConversation) "$cleanPkg|g|$cleanTarget" else "$cleanPkg|$cleanTarget"
        }

        internal fun acquireConversationLockRef(convKey: String): RefCountedConversationLock {
            while (true) {
                val entry = conversationLocks.computeIfAbsent(convKey) { RefCountedConversationLock() }
                val prev = entry.refCount.get()
                if (prev >= 0 && entry.refCount.compareAndSet(prev, prev + 1)) {
                    // Verify entry wasn't evicted between computeIfAbsent and CAS
                    if (conversationLocks[convKey] === entry) {
                        return entry
                    }
                    entry.refCount.decrementAndGet()
                }
            }
        }

        internal fun releaseConversationLockRef(convKey: String, entry: RefCountedConversationLock) {
            entry.refCount.decrementAndGet()
            // SAFE EVICTION: ONLY evict atomically inside computeIfPresent when refCount == 0 && !mutex.isLocked
            conversationLocks.computeIfPresent(convKey) { _, cur ->
                if (cur === entry && cur.refCount.get() == 0 && !cur.mutex.isLocked) null else cur
            }
        }

        @JvmStatic
        internal fun conversationLockCountForTesting(): Int = conversationLocks.size

        @JvmStatic
        fun hasRecentFullAwayIntro(convKey: String, nowMs: Long = System.currentTimeMillis()): Boolean {
            val sentAt = lastFullAwayIntroSentAtByConvKey[convKey] ?: return false
            val elapsed = nowMs - sentAt
            return elapsed in 0L until AWAY_INTRO_COOLDOWN_MS
        }

        @JvmStatic
        fun looksLikeFullAwayIntroReply(replyText: String): Boolean {
            val lower = replyText.lowercase(Locale.ROOT)
            return lower.contains("bolchi") ||
                lower.contains("bol raha hoon") ||
                lower.contains("this is jarvis") ||
                lower.contains("বলছি") ||
                lower.contains("phone theke") ||
                lower.contains("phone se") ||
                lower.contains("away from the phone")
        }

        @JvmStatic
        fun recordFullAwayIntroSent(convKey: String, replyText: String, nowMs: Long = System.currentTimeMillis()) {
            if (looksLikeFullAwayIntroReply(replyText)) {
                lastFullAwayIntroSentAtByConvKey[convKey] = nowMs
                if (lastFullAwayIntroSentAtByConvKey.size > 200) {
                    val cutoff = nowMs - AWAY_INTRO_COOLDOWN_MS
                    lastFullAwayIntroSentAtByConvKey.entries.removeIf { it.value < cutoff }
                }
            }
        }

        private val BUILTIN_SELF_LABELS: Set<String> = setOf(
            "you",
            "me",
            "self",
            "myself",
            "आप",
            "मैं",
            "আপনি",
            "আমি"
        )

        private val COMMON_HANDLE_PREFIXES: Set<String> = setOf(
            "mr",
            "mrs",
            "ms",
            "miss",
            "dr",
            "er",
            "prof",
            "its",
            "iam",
            "im",
            "the",
            "real",
            "official",
            "king",
            "queen",
            "bhai",
            "sir"
        )

        @Volatile
        private var instance: JarvisNotificationListenerService? = null

        @Volatile
        private var boundState: Boolean = false

        private val _isBoundFlow = MutableStateFlow(false)
        @JvmStatic
        val isBoundFlow: StateFlow<Boolean> = _isBoundFlow.asStateFlow()

        @JvmStatic
        internal var rebindInvokerForTesting: ((ComponentName) -> Unit)? = null

        @Volatile
        internal var rebindRequestCountForTesting: Int = 0
            private set

        private val cachedReplyActions = ConcurrentHashMap<String, CachedRemoteReplyAction>()
        private val activeNotificationRegistry = ConcurrentHashMap<String, ActiveNotificationEntry>()
        private val recentSignatures = ConcurrentHashMap<String, Long>()
        private val dismissedFingerprints = ConcurrentHashMap<String, Long>()
        private val sentFingerprints = ConcurrentHashMap<String, Long>()
        private val sentReplyEchoCache = ConcurrentHashMap<String, CopyOnWriteArrayList<SentReplyEchoEntry>>()
        private val postReplyCooldownBySbnKey = ConcurrentHashMap<String, PostReplyCooldownRecord>()
        private val perContactHistory = ConcurrentHashMap<String, MutableList<String>>()
        private val perContactJarvisReplies = ConcurrentHashMap<String, MutableList<String>>()
        private val pendingBursts = HashMap<String, PendingConversationBurst>()
        private val recentMessages = java.util.Collections.synchronizedList(mutableListOf<IncomingChatNotification>())

        /**
         * Searches both platform Notification.actions, NotificationCompat actions,
         * android.app.Notification.WearableExtender, and NotificationCompat.WearableExtender
         * for a valid RemoteInput reply action (WhatsApp / WhatsApp Business / Instagram / etc.).
         */
        @JvmStatic
        fun findRemoteInputActionCompat(notification: Notification): ResolvedRemoteReplyAction? {
            val candidates = ArrayList<ResolvedRemoteReplyAction>(4)

            // 1) Platform Notification.actions
            val actions = notification.actions ?: emptyArray()
            for (action in actions) {
                val pi = action.actionIntent ?: continue
                val inputs = action.remoteInputs?.filter { !it.resultKey.isNullOrBlank() }?.toTypedArray()
                if (!inputs.isNullOrEmpty()) {
                    candidates.add(
                        ResolvedRemoteReplyAction(
                            actionIntent = pi,
                            remoteInputs = inputs,
                            title = action.title?.toString()?.trim().orEmpty(),
                            source = "notification_actions"
                        )
                    )
                }
            }

            // 2) NotificationCompat.getAction (legacy compat extras)
            runCatching {
                val compatCount = NotificationCompat.getActionCount(notification)
                for (idx in 0 until compatCount) {
                    val compatAction = NotificationCompat.getAction(notification, idx) ?: continue
                    val pi = compatAction.actionIntent ?: continue
                    val converted = convertCompatRemoteInputs(compatAction.remoteInputs)
                    if (converted.isNotEmpty()) {
                        candidates.add(
                            ResolvedRemoteReplyAction(
                                actionIntent = pi,
                                remoteInputs = converted,
                                title = compatAction.title?.toString()?.trim().orEmpty(),
                                source = "compat_actions"
                            )
                        )
                    }
                }
            }

            // 3) Platform android.app.Notification.WearableExtender
            runCatching {
                val wearable = Notification.WearableExtender(notification)
                for (action in wearable.actions) {
                    val pi = action.actionIntent ?: continue
                    val inputs = action.remoteInputs?.filter { !it.resultKey.isNullOrBlank() }?.toTypedArray()
                    if (!inputs.isNullOrEmpty()) {
                        candidates.add(
                            ResolvedRemoteReplyAction(
                                actionIntent = pi,
                                remoteInputs = inputs,
                                title = action.title?.toString()?.trim().orEmpty(),
                                source = "platform_wearable_extender"
                            )
                        )
                    }
                }
            }

            // 4) AndroidX NotificationCompat.WearableExtender
            runCatching {
                val compatWearable = NotificationCompat.WearableExtender(notification)
                for (compatAction in compatWearable.actions) {
                    val pi = compatAction.actionIntent ?: continue
                    val converted = convertCompatRemoteInputs(compatAction.remoteInputs)
                    if (converted.isNotEmpty()) {
                        candidates.add(
                            ResolvedRemoteReplyAction(
                                actionIntent = pi,
                                remoteInputs = converted,
                                title = compatAction.title?.toString()?.trim().orEmpty(),
                                source = "compat_wearable_extender"
                            )
                        )
                    }
                }
            }

            if (candidates.isEmpty()) return null
            return candidates.maxByOrNull { cand ->
                var score = 0
                if (cand.remoteInputs.any { it.allowFreeFormInput }) score += 100
                val lowerTitle = cand.title.lowercase(Locale.ROOT)
                if (lowerTitle.contains("reply") || lowerTitle.contains("respond") || lowerTitle.contains("jawab")) {
                    score += 50
                }
                if (cand.source == "notification_actions") score += 10
                score
            }
        }

        private fun convertCompatRemoteInputs(
            compatInputs: Array<androidx.core.app.RemoteInput>?
        ): Array<RemoteInput> {
            if (compatInputs.isNullOrEmpty()) return emptyArray()
            val out = ArrayList<RemoteInput>(compatInputs.size)
            for (ci in compatInputs) {
                val key = ci.resultKey
                if (key.isNullOrBlank()) continue
                val builder = RemoteInput.Builder(key)
                    .setLabel(ci.label)
                    .setAllowFreeFormInput(ci.allowFreeFormInput)
                ci.choices?.let { builder.setChoices(it) }
                ci.extras?.let { builder.addExtras(it) }
                out.add(builder.build())
            }
            return out.toTypedArray()
        }

        @JvmStatic
        fun hasRemoteInputReplyAction(notification: Notification): Boolean {
            return findRemoteInputActionCompat(notification) != null
        }

        /**
         * Cleans multi-line WhatsApp / Messenger quoted-reply headers (e.g. `"You: Kal call karu?\nhaan"`,
         * `"Replying to You: ...\nhaan"`, `"> ...\nhaan"`) so peer messages replying to the user are
         * preserved cleanly instead of being discarded as self-sent.
         */
        @JvmStatic
        internal fun cleanQuotedReplyMessageBody(
            rawText: String,
            extraSelfDisplayName: String? = null,
            styleUserName: String? = null,
            cfg: UserPersonalizationConfig = UserPersonalizationConfig()
        ): String {
            val normalizedNewlines = rawText.replace("\r\n", "\n").trim()
            if (normalizedNewlines.isEmpty()) return ""
            val lines = normalizedNewlines.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size < 2) return normalizedNewlines

            var startIdx = 0
            while (startIdx < lines.size - 1) {
                val line = lines[startIdx]
                val strippedArrow = line
                    .removePrefix("↩️")
                    .removePrefix("↩")
                    .removePrefix("↳")
                    .removePrefix("❝")
                    .removePrefix(">")
                    .trim()
                val isExplicitQuoteMarker = line.startsWith(">") ||
                    line.startsWith("↩") ||
                    line.startsWith("↳") ||
                    line.startsWith("❝") ||
                    strippedArrow.startsWith("Replying to ", ignoreCase = true) ||
                    strippedArrow.startsWith("Replied to ", ignoreCase = true)
                val normBare = normalizeIdentityToken(strippedArrow)
                val isExactSelfHeader = normBare == "you" || normBare == "me" ||
                    isSelfSender(
                        senderName = strippedArrow,
                        senderKey = null,
                        styleUserKey = null,
                        extraSelfDisplayName = extraSelfDisplayName,
                        styleUserName = styleUserName,
                        cfg = cfg
                    )
                val hasSelfColonHeader = hasSelfPrefixedMessageBody(
                    messageText = strippedArrow,
                    extraSelfDisplayName = extraSelfDisplayName,
                    styleUserName = styleUserName,
                    cfg = cfg
                )
                if (isExplicitQuoteMarker || isExactSelfHeader || hasSelfColonHeader) {
                    startIdx++
                } else {
                    break
                }
            }
            return lines.subList(startIdx, lines.size).joinToString("\n").trim()
        }

        @JvmStatic
        internal fun extractIncomingPayloadForTesting(
            notification: Notification,
            cfg: UserPersonalizationConfig = UserPersonalizationConfig()
        ): Triple<String, String, Boolean>? {
            val svc = JarvisNotificationListenerService()
            val extracted = svc.extractMessagingStyleOrFallback(notification, cfg) ?: return null
            return Triple(extracted.senderName, extracted.latestMessage, extracted.isGroupConversation)
        }

        /**
         * Stable SHA-256 message fingerprint (package + normalized sender + normalized text)
         * used to prevent dismissed or already-sent messages from ever re-queuing as pending drafts.
         */
        @JvmStatic
        fun computeMessageFingerprint(packageName: String, senderName: String, messageText: String): String {
            val normPkg = packageName.trim().lowercase(Locale.ROOT)
            val normSender = normalizeIdentityToken(senderName)
            val normMsg = normalizeEchoText(messageText)
            val canonical = "$normPkg|$normSender|$normMsg"
            return try {
                val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
                val sb = StringBuilder(digest.size * 2)
                for (b in digest) {
                    sb.append(String.format(Locale.US, "%02x", b))
                }
                sb.toString()
            } catch (_: Exception) {
                canonical.hashCode().toString(16)
            }
        }

        /**
         * Strict hard filter for ongoing, foreground-service, true summary placeholders
         * (`FLAG_GROUP_SUMMARY` WITHOUT `RemoteInput`), and system progress notifications.
         * Grouped WhatsApp chat notifications that DO carry a valid `RemoteInput` are NOT blocked.
         */
        @JvmStatic
        fun isOngoingOrProgressSystemNotification(notification: Notification): Boolean {
            val blockedAlwaysFlags = Notification.FLAG_ONGOING_EVENT or
                Notification.FLAG_FOREGROUND_SERVICE
            if ((notification.flags and blockedAlwaysFlags) != 0) {
                return true
            }
            if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0 &&
                !hasRemoteInputReplyAction(notification)
            ) {
                return true
            }
            val category = notification.category
            if (category == Notification.CATEGORY_PROGRESS ||
                category == Notification.CATEGORY_STATUS ||
                category == Notification.CATEGORY_SERVICE
            ) {
                return true
            }
            val extras = notification.extras
            if (extras != null) {
                if (extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0) return true
                if (extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)) return true
            }
            return false
        }

        /**
         * Full chat-notification eligibility gate: rejects ongoing/progress/status/service alerts,
         * upload/download/% progress banners, and notifications lacking a RemoteInput reply action.
         */
        @JvmStatic
        @JvmOverloads
        fun isBlockedSystemOrProgressNotification(
            notification: Notification,
            title: String = "",
            text: String = "",
            hasDirectReply: Boolean = true
        ): Boolean {
            if (isOngoingOrProgressSystemNotification(notification)) return true
            if (!hasDirectReply) return true

            val trimmedText = text.trim()
            val combined = "${title.trim()} $trimmedText".lowercase(Locale.ROOT)
            if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0 &&
                (Regex("\\b\\d+\\s+(?:new\\s+)?messages?\\s+from\\s+\\d+\\s+(?:chats?|conversations?)\\b").containsMatchIn(combined) ||
                    Regex("^\\s*\\d+\\s+(?:new\\s+)?messages?\\s*$").matches(trimmedText.lowercase(Locale.ROOT)))
            ) {
                return true
            }
            if (Regex("\\b(uploading|downloading|posting\\s+story|posting\\s+reel|processing\\s+video|preparing\\s+upload|sending\\s+(?:photo|video|media|file)|finishing\\s+up|backup\\s+in\\s+progress|backing\\s+up)\\b")
                    .containsMatchIn(combined)
            ) {
                return true
            }
            if (Regex("^\\s*\\d{1,3}\\s*%(\\s*\\.{1,3}\\s*\\d{1,3}\\s*%)?\\s*$").matches(trimmedText)) {
                return true
            }
            if (Regex("\\b\\d{1,3}\\s*%").containsMatchIn(combined) &&
                Regex("\\b(upload|download|post|process|send|load|sync|backup|story|reel|video|photo|media|progress)\\b")
                    .containsMatchIn(combined)
            ) {
                return true
            }
            return false
        }

        /**
         * Coalesces rapid back-to-back burst lines while stripping trailing pure-emoji, media-only,
         * or low-signal short-ack noise lines so JARVIS sends ONE crisp contextual reply.
         */
        @JvmStatic
        fun coalesceMeaningfulBurstLines(rawLines: List<String>): List<String> {
            val cleaned = rawLines.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (cleaned.isEmpty()) return emptyList()
            return cleaned.filter { line ->
                !AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply(line) &&
                    !AutoReplyHyperContextEngine.isShortLowSignalAcknowledgement(line) &&
                    !AutoReplyHyperContextEngine.isMediaStickerOrCallPlaceholder(line)
            }
        }

        @JvmStatic
        @JvmOverloads
        fun isFingerprintHandled(fingerprint: String, context: Context? = null): Boolean {
            val cleanFp = fingerprint.trim()
            if (cleanFp.isEmpty()) return false
            if (dismissedFingerprints.containsKey(cleanFp) || sentFingerprints.containsKey(cleanFp)) {
                return true
            }
            val ctx = context?.applicationContext ?: instance?.applicationContext ?: return false
            val dbState = runCatching {
                JarvisAutonomousDatabase.getInstance(ctx).getMessageFingerprintState(cleanFp)
            }.getOrNull() ?: return false
            val now = System.currentTimeMillis()
            if (dbState == "DISMISSED") {
                dismissedFingerprints[cleanFp] = now
                return true
            }
            if (dbState == "SENT") {
                sentFingerprints[cleanFp] = now
                return true
            }
            return false
        }

        @JvmStatic
        @JvmOverloads
        fun recordDismissedFingerprint(
            fingerprint: String,
            context: Context? = null,
            nowMs: Long = System.currentTimeMillis()
        ) {
            val cleanFp = fingerprint.trim()
            if (cleanFp.isEmpty()) return
            dismissedFingerprints[cleanFp] = nowMs
            val ctx = context?.applicationContext ?: instance?.applicationContext ?: return
            runCatching {
                JarvisAutonomousDatabase.getInstance(ctx).markMessageFingerprintState(cleanFp, "DISMISSED", nowMs)
            }
        }

        @JvmStatic
        @JvmOverloads
        fun recordSentFingerprint(
            fingerprint: String,
            context: Context? = null,
            nowMs: Long = System.currentTimeMillis()
        ) {
            val cleanFp = fingerprint.trim()
            if (cleanFp.isEmpty()) return
            sentFingerprints[cleanFp] = nowMs
            val ctx = context?.applicationContext ?: instance?.applicationContext ?: return
            runCatching {
                JarvisAutonomousDatabase.getInstance(ctx).markMessageFingerprintState(cleanFp, "SENT", nowMs)
            }
        }

        @JvmStatic
        @JvmOverloads
        fun prunePendingDraftsForSentMessage(
            fingerprint: String,
            sbnKey: String = "",
            context: Context? = null
        ): Int {
            val cleanFp = fingerprint.trim()
            val cleanSbn = sbnKey.trim()
            var removedCount = 0
            val ctx = context?.applicationContext ?: instance?.applicationContext
            synchronized(recentMessages) {
                for (i in recentMessages.indices) {
                    val item = recentMessages[i]
                    if (item.status != "queued_draft") continue
                    val itemFp = item.messageFingerprint.ifBlank {
                        computeMessageFingerprint(item.packageName, item.senderName, item.messageText)
                    }
                    val fpMatch = cleanFp.isNotEmpty() && itemFp == cleanFp
                    val keyMatch = cleanSbn.isNotEmpty() && item.key == cleanSbn
                    if (fpMatch || keyMatch) {
                        recentMessages[i] = item.copy(
                            status = "skipped",
                            skipReason = "Auto-cleared after reply sent"
                        )
                        cancelActionableDraftNotification(ctx, item.id)
                        cancelActionableDraftNotification(ctx, item.key)
                        removedCount++
                    }
                }
            }
            if (ctx != null) {
                runCatching {
                    JarvisAutonomousDatabase.getInstance(ctx).removePendingDraftsMatchingSent(
                        fingerprint = cleanFp,
                        sbnKey = cleanSbn
                    )
                }
            }
            return removedCount
        }

        private val SYSTEM_NOISE_PACKAGES: Set<String> = setOf(
            "android",
            "com.android.systemui",
            "com.android.bluetooth",
            "com.android.nfc",
            "com.android.providers.downloads",
            "com.android.settings",
            "com.android.shell",
            "com.android.vending"
        )

        private val _incomingFlow = MutableSharedFlow<IncomingChatNotification>(extraBufferCapacity = 48)
        val incomingFlow: SharedFlow<IncomingChatNotification> = _incomingFlow.asSharedFlow()

        @Volatile
        private var incomingChatListener: ((IncomingChatNotification) -> Unit)? = null

        // =====================================================================
        // SCREEN-SHARE REDACTION-BYPASS NOTIFICATION REGISTRY & DIRECT REPLY
        // =====================================================================

        @JvmStatic
        fun isPermissionGranted(context: Context): Boolean {
            if (instance != null) return true
            val pkg = context.packageName
            val compatGranted = runCatching {
                NotificationManagerCompat.getEnabledListenerPackages(context).contains(pkg)
            }.getOrDefault(false)
            if (compatGranted) return true

            val flat = runCatching {
                Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            }.getOrNull().orEmpty()
            if (flat.isBlank()) return false
            val expectedClass = JarvisNotificationListenerService::class.java.name
            return flat.split(':').any { raw ->
                val cn = ComponentName.unflattenFromString(raw)
                cn != null && cn.packageName == pkg &&
                    (cn.className == expectedClass || cn.className.endsWith(".JarvisNotificationListenerService"))
            }
        }

        @JvmStatic
        fun getHealthSnapshot(context: Context): NotificationListenerHealth {
            val permGranted = isPermissionGranted(context)
            val connected = isConnected()
            if (connected && Looper.myLooper() != Looper.getMainLooper()) {
                runCatching { instance?.syncActiveNotificationsFromBinder() }
            }
            val activeEntries = activeNotificationRegistry.values.filter { it.isActive }
            return NotificationListenerHealth(
                permissionGranted = permGranted,
                listenerConnected = connected,
                redactionBypassReady = permGranted && connected,
                activeCount = activeEntries.size,
                replyableActiveCount = activeEntries.count { it.hasDirectRemoteReply }
            )
        }

        @JvmStatic
        fun indexNotificationForRegistry(entry: ActiveNotificationEntry) {
            if (entry.key.isBlank()) return
            activeNotificationRegistry[entry.key] = entry
            if (activeNotificationRegistry.size > 140) {
                val toEvict = activeNotificationRegistry.values
                    .sortedWith(compareBy<ActiveNotificationEntry> { it.isActive }.thenBy { it.timestampMs })
                    .take(activeNotificationRegistry.size - 120)
                for (old in toEvict) {
                    activeNotificationRegistry.remove(old.key)
                }
            }
        }

        @JvmStatic
        fun markNotificationRemoved(sbnKey: String) {
            if (sbnKey.isBlank()) return
            val existing = activeNotificationRegistry[sbnKey] ?: return
            activeNotificationRegistry[sbnKey] = existing.copy(
                isActive = false,
                hasDirectRemoteReply = false
            )
        }

        @JvmStatic
        @JvmOverloads
        fun getNotificationsSnapshot(
            context: Context? = null,
            query: String? = null,
            platformOrApp: String? = null,
            activeOnly: Boolean = true,
            limit: Int = 15
        ): List<ActiveNotificationEntry> {
            val svc = instance
            if (svc != null && Looper.myLooper() != Looper.getMainLooper()) {
                runCatching { svc.syncActiveNotificationsFromBinder() }
            }
            val cleanQuery = query?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val cleanPlatform = platformOrApp?.trim().orEmpty()
            val maxItems = limit.coerceIn(1, 50)

            return activeNotificationRegistry.values
                .asSequence()
                .filter { if (activeOnly) it.isActive else true }
                .filter { entry ->
                    if (cleanPlatform.isBlank()) true
                    else matchesPlatformFilter(entry, cleanPlatform)
                }
                .filter { entry ->
                    if (cleanQuery.isBlank()) {
                        true
                    } else {
                        val haystack = buildString {
                            append(entry.senderName).append(' ')
                            append(entry.conversationTitle).append(' ')
                            append(entry.messageText).append(' ')
                            append(entry.appLabel).append(' ')
                            append(entry.subText)
                        }.lowercase(Locale.ROOT)
                        haystack.contains(cleanQuery) ||
                            cleanQuery.split(Regex("\\s+")).filter { it.isNotEmpty() }.all { haystack.contains(it) }
                    }
                }
                .sortedByDescending { it.timestampMs }
                .take(maxItems)
                .toList()
        }

        @JvmStatic
        @JvmOverloads
        fun findBestReplyCandidate(
            recipientQuery: String,
            platformOrApp: String? = null,
            alternateNames: List<String> = emptyList()
        ): ActiveNotificationEntry? {
            val svc = instance
            if (svc != null && Looper.myLooper() != Looper.getMainLooper()) {
                runCatching { svc.syncActiveNotificationsFromBinder() }
            }
            val cleanPlatform = platformOrApp?.trim().orEmpty()
            val pool = activeNotificationRegistry.values
                .filter { it.isActive && it.hasDirectRemoteReply }
                .filter { entry ->
                    if (cleanPlatform.isBlank()) true
                    else matchesPlatformFilter(entry, cleanPlatform)
                }
            if (pool.isEmpty()) return null

            val queries = (listOf(recipientQuery) + alternateNames)
                .map { normalizeIdentityToken(it) }
                .filter { it.isNotBlank() }
                .distinct()

            if (queries.isEmpty()) {
                return pool.maxByOrNull { it.timestampMs }
            }

            var bestEntry: ActiveNotificationEntry? = null
            var bestScore = 0
            for (entry in pool) {
                val normSender = normalizeIdentityToken(entry.senderName)
                val normConv = normalizeIdentityToken(entry.conversationTitle)
                val compactSender = compactIdentityToken(entry.senderName)
                val compactConv = compactIdentityToken(entry.conversationTitle)
                val senderTokens = normSender.split(Regex("[\\s._-]+")).filter { it.isNotBlank() }
                val convTokens = normConv.split(Regex("[\\s._-]+")).filter { it.isNotBlank() }

                var entryScore = 0
                for (q in queries) {
                    val compactQ = compactIdentityToken(q)
                    val score = when {
                        normSender == q || (normConv.isNotEmpty() && normConv == q) -> 1000
                        normSender.startsWith(q) || (normConv.isNotEmpty() && normConv.startsWith(q)) -> 750
                        senderTokens.any { it == q } || convTokens.any { it == q } -> 650
                        (normSender.isNotEmpty() && (normSender.contains(q) || q.contains(normSender))) ||
                            (normConv.isNotEmpty() && (normConv.contains(q) || q.contains(normConv))) -> 450
                        compactQ.length >= 2 &&
                            ((compactSender.isNotEmpty() && (compactSender.contains(compactQ) || compactQ.contains(compactSender))) ||
                                (compactConv.isNotEmpty() && (compactConv.contains(compactQ) || compactQ.contains(compactConv)))) -> 300
                        else -> 0
                    }
                    if (score > entryScore) {
                        entryScore = score
                    }
                }
                if (entryScore > 0) {
                    val curBest = bestEntry
                    if (entryScore > bestScore || (entryScore == bestScore && curBest != null && entry.timestampMs > curBest.timestampMs)) {
                        bestScore = entryScore
                        bestEntry = entry
                    }
                }
            }
            return bestEntry
        }

        @JvmStatic
        @JvmOverloads
        fun replyToActiveNotification(
            context: Context,
            recipientQuery: String,
            message: String,
            platformOrApp: String? = null,
            alternateNames: List<String> = emptyList()
        ): DirectReplyOutcome {
            val cleanMessage = message.trim()
            if (cleanMessage.isEmpty()) {
                return DirectReplyOutcome(
                    success = false,
                    fallbackReason = "Reply message cannot be empty."
                )
            }

            val health = getHealthSnapshot(context)
            if (!health.permissionGranted) {
                return DirectReplyOutcome(
                    success = false,
                    fallbackReason = "Notification Access permission is disabled."
                )
            }
            if (!health.listenerConnected) {
                return DirectReplyOutcome(
                    success = false,
                    fallbackReason = "Notification Listener is not bound yet."
                )
            }

            val candidate = findBestReplyCandidate(
                recipientQuery = recipientQuery,
                platformOrApp = platformOrApp,
                alternateNames = alternateNames
            ) ?: return DirectReplyOutcome(
                success = false,
                fallbackReason = "No active replyable notification matched '${recipientQuery.ifBlank { platformOrApp.orEmpty() }}'."
            )

            if (cachedReplyActions[candidate.key]?.actionIntent == null) {
                instance?.syncActiveNotificationsFromBinder()
            }

            val cached = cachedReplyActions[candidate.key]
            if (cached?.actionIntent == null || cached.remoteInputs.isNullOrEmpty()) {
                return DirectReplyOutcome(
                    success = false,
                    appLabel = candidate.appLabel,
                    senderName = candidate.senderName,
                    fallbackReason = "Notification from ${candidate.senderName} on ${candidate.appLabel} has no active RemoteInput reply action."
                )
            }

            val convKey = "${candidate.packageName}|${candidate.senderName}"
            val dispatchToken = preRegisterOutgoingReplyEchoGuard(
                sbnKey = candidate.key,
                convKey = convKey,
                packageName = candidate.packageName,
                senderName = candidate.senderName,
                repliedToMessage = candidate.messageText,
                replyText = cleanMessage
            )

            val sent = sendDirectRemoteReply(candidate.key, cleanMessage)
            if (sent) {
                val assistantName = runCatching {
                    UserConfigRepository.getInstance(context.applicationContext).currentConfig.assistantName
                }.getOrDefault("JARVIS")
                recordSentReplyHistory(convKey, assistantName, cleanMessage)
                return DirectReplyOutcome(
                    success = true,
                    appLabel = candidate.appLabel,
                    senderName = candidate.senderName,
                    message = "Sent silent notification reply to ${candidate.senderName} on ${candidate.appLabel}."
                )
            }

            rollbackPreRegisteredReplyEchoGuard(
                sbnKey = candidate.key,
                convKey = convKey,
                packageName = candidate.packageName,
                token = dispatchToken
            )
            return DirectReplyOutcome(
                success = false,
                appLabel = candidate.appLabel,
                senderName = candidate.senderName,
                fallbackReason = "Silent RemoteInput dispatch failed for ${candidate.senderName} on ${candidate.appLabel}."
            )
        }

        private fun getApplicationInfoCompat(pm: PackageManager, pkg: String): ApplicationInfo? {
            return runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getApplicationInfo(pkg, 0)
                }
            }.getOrNull()
        }

        private fun isSystemOrServiceNotification(
            context: Context,
            pkg: String,
            notification: Notification
        ): Boolean {
            if (SYSTEM_NOISE_PACKAGES.contains(pkg)) return true
            if (pkg.startsWith("com.android.internal.")) return true
            if ((notification.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0) return true
            val cat = notification.category.orEmpty()
            if (cat == Notification.CATEGORY_SYSTEM ||
                cat == Notification.CATEGORY_SERVICE ||
                cat == Notification.CATEGORY_PROGRESS
            ) {
                return true
            }
            val pm = context.packageManager
            val appInfo = getApplicationInfoCompat(pm, pkg) ?: return false
            val isSystemPkg = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            if (isSystemPkg && pm.getLaunchIntentForPackage(pkg) == null) {
                return true
            }
            return false
        }

        private fun resolveAppLabel(context: Context?, pkg: String): String {
            val known = mapAppLabel(pkg)
            if (known != pkg.substringAfterLast('.').replaceFirstChar { it.uppercase(Locale.ROOT) }) {
                return known
            }
            if (context != null) {
                val resolved = runCatching {
                    val pm = context.packageManager
                    val info = getApplicationInfoCompat(pm, pkg) ?: return@runCatching null
                    pm.getApplicationLabel(info)?.toString()?.trim()
                }.getOrNull()
                if (!resolved.isNullOrEmpty()) return resolved
            }
            return known
        }

        private fun matchesPlatformFilter(entry: ActiveNotificationEntry, platformOrApp: String): Boolean {
            val raw = platformOrApp.trim().lowercase(Locale.ROOT)
            if (raw.isEmpty()) return true
            val appLower = entry.appLabel.lowercase(Locale.ROOT)
            val pkgLower = entry.packageName.lowercase(Locale.ROOT)
            if (appLower.contains(raw) || pkgLower.contains(raw)) return true

            val expanded = when (raw) {
                "wa", "whatsapp" -> listOf("whatsapp", "com.whatsapp")
                "ig", "insta", "instagram" -> listOf("instagram", "com.instagram")
                "tg", "telegram" -> listOf("telegram", "challegram")
                "fb", "facebook", "messenger" -> listOf("facebook", "messenger", "katana", "orca", "mlite")
                "sms", "text", "messages" -> listOf("messages", "messaging", "sms", "mms")
                else -> listOf(raw)
            }
            return expanded.any { token -> appLower.contains(token) || pkgLower.contains(token) }
        }

        // =====================================================================
        // SAFEGUARD 1: RemoteInput History Echo Detection
        // =====================================================================

        @JvmStatic
        fun extractRemoteInputHistory(extras: Bundle?): List<String> {
            if (extras == null) return emptyList()
            return try {
                val rawArr = extras.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY)
                    ?: return emptyList()
                rawArr.mapNotNull { cs ->
                    cs?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

        @JvmStatic
        @JvmOverloads
        fun isRemoteInputEchoUpdate(
            remoteInputHistory: List<String>,
            latestMessage: String,
            senderName: String,
            rawText: String = "",
            rawBigText: String = "",
            sbnKey: String = "",
            convKey: String = "",
            packageName: String = "",
            nowMs: Long = System.currentTimeMillis()
        ): Boolean {
            if (remoteInputHistory.isEmpty()) return false

            val normalizedHistory = remoteInputHistory.map { normalizeEchoText(it) }.filter { it.isNotEmpty() }
            if (normalizedHistory.isEmpty()) return false

            val messageCandidates = buildNormalizedEchoCandidates(latestMessage, senderName) +
                if (latestMessage.isBlank()) {
                    buildNormalizedEchoCandidates(rawText, senderName) +
                        buildNormalizedEchoCandidates(rawBigText, senderName)
                } else {
                    emptyList()
                }

            // 1) If the notification's latest text directly reflects any RemoteInput history entry, drop it.
            for (cand in messageCandidates) {
                if (normalizedHistory.any { hist -> echoTextsMatch(cand, hist) }) {
                    return true
                }
            }

            // 2) On WhatsApp/Instagram, after RemoteInput is dispatched, Android immediately re-posts the
            //    notification with EXTRA_REMOTE_INPUT_HISTORY populated while keeping the previous incoming
            //    message as the visible latest message. If the latest RemoteInput entry is one we recently
            //    sent (or we are in cooldown for this sbnKey) and the message text is NOT a brand new message
            //    (matches the message we just replied to), drop this echo update.
            val cooldown = if (sbnKey.isNotEmpty()) postReplyCooldownBySbnKey[sbnKey] else null
            val latestMsgNorm = normalizeEchoText(latestMessage)
            if (cooldown != null && latestMsgNorm.isNotEmpty() && latestMsgNorm == cooldown.repliedToMessageNormalized) {
                return true
            }

            val historyMatchesOurRecentReply = normalizedHistory.any { hist ->
                isRecentlySentReplyEcho(
                    sbnKey = sbnKey,
                    convKey = convKey,
                    packageName = packageName,
                    senderName = senderName,
                    incomingText = hist,
                    nowMs = nowMs
                )
            }
            if (historyMatchesOurRecentReply && cooldown != null && nowMs - cooldown.sentAtMs < SENT_REPLY_ECHO_TTL_MS) {
                if (latestMsgNorm.isEmpty() || latestMsgNorm == cooldown.repliedToMessageNormalized) {
                    return true
                }
            }
            return false
        }

        // =====================================================================
        // SAFEGUARD 2: Strict MessagingStyle & Profile Self-Sender Matching
        // =====================================================================

        @JvmStatic
        fun isSelfSender(
            senderName: String?,
            senderKey: String?,
            styleUserKey: String?,
            extraSelfDisplayName: String?,
            styleUserName: String?,
            cfg: UserPersonalizationConfig
        ): Boolean {
            if (!senderKey.isNullOrBlank() &&
                !styleUserKey.isNullOrBlank() &&
                senderKey.trim().equals(styleUserKey.trim(), ignoreCase = true)
            ) {
                return true
            }

            val rawSender = senderName?.trim() ?: ""
            if (rawSender.isEmpty()) return true

            val senderNorm = normalizeIdentityToken(rawSender)
            val senderCompact = compactIdentityToken(rawSender)
            if (senderNorm.isEmpty()) return true

            if (BUILTIN_SELF_LABELS.contains(senderNorm)) {
                return true
            }

            val knownSelfNames = LinkedHashSet<String>()
            if (!extraSelfDisplayName.isNullOrBlank()) knownSelfNames.add(extraSelfDisplayName)
            if (!styleUserName.isNullOrBlank()) knownSelfNames.add(styleUserName)
            if (cfg.userName.isNotBlank()) knownSelfNames.add(cfg.userName)
            if (cfg.formattedUserTitle.isNotBlank()) knownSelfNames.add(cfg.formattedUserTitle)
            if (cfg.assistantName.isNotBlank()) knownSelfNames.add(cfg.assistantName)
            cfg.selfAliases.forEach { alias ->
                if (alias.isNotBlank()) knownSelfNames.add(alias)
            }

            for (known in knownSelfNames) {
                val knownNorm = normalizeIdentityToken(known)
                val knownCompact = compactIdentityToken(known)
                if (knownNorm.isNotEmpty() && senderNorm == knownNorm) {
                    return true
                }
                if (knownCompact.length >= 3 && senderCompact == knownCompact) {
                    return true
                }
            }

            // Automatic title-prefixed handle matching (e.g., "MR.ALEX", "Mr Alex", "@official_alex")
            // even before the user manually enters the alias in Profile, while avoiding false positives
            // on unrelated contacts who share a first name (e.g., "Alex Sharma").
            val userBaseNorm = normalizeIdentityToken(cfg.userName)
            if (userBaseNorm.length >= 3) {
                val senderParts = senderNorm
                    .split(Regex("[.\\s_\\-]+"))
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                if (senderParts.size == 2) {
                    val first = senderParts[0]
                    val second = senderParts[1]
                    if ((COMMON_HANDLE_PREFIXES.contains(first) && second == userBaseNorm) ||
                        (first == userBaseNorm && COMMON_HANDLE_PREFIXES.contains(second))
                    ) {
                        return true
                    }
                }
            }

            return false
        }

        private fun hasSelfPrefixedMessageBody(
            messageText: String,
            extraSelfDisplayName: String?,
            styleUserName: String?,
            cfg: UserPersonalizationConfig
        ): Boolean {
            val colonIdx = messageText.indexOf(':')
            if (colonIdx <= 0 || colonIdx > 48) return false
            val prefix = messageText.substring(0, colonIdx).trim()
            if (prefix.isEmpty()) return false
            return isSelfSender(
                senderName = prefix,
                senderKey = null,
                styleUserKey = null,
                extraSelfDisplayName = extraSelfDisplayName,
                styleUserName = styleUserName,
                cfg = cfg
            )
        }

        // =====================================================================
        // SAFEGUARD 3: Recently Sent Reply Cache (2-Minute TTL Echo Filter)
        // =====================================================================

        @JvmStatic
        @JvmOverloads
        fun preRegisterOutgoingReplyEchoGuard(
            sbnKey: String,
            convKey: String,
            packageName: String,
            senderName: String,
            repliedToMessage: String,
            replyText: String,
            nowMs: Long = System.currentTimeMillis()
        ): String {
            val token = UUID.randomUUID().toString()
            val normReply = normalizeEchoText(replyText)
            val normRepliedMsg = normalizeEchoText(repliedToMessage)
            val normSender = normalizeIdentityToken(senderName)

            if (normReply.isNotEmpty()) {
                val entry = SentReplyEchoEntry(
                    normalizedText = normReply,
                    sentAtMs = nowMs,
                    token = token
                )
                val cacheKeys = buildEchoCacheKeys(sbnKey, convKey, packageName)
                for (key in cacheKeys) {
                    val list = sentReplyEchoCache.getOrPut(key) { CopyOnWriteArrayList() }
                    pruneExpiredEchoEntries(list, nowMs)
                    list.add(entry)
                    while (list.size > 24) {
                        list.removeAt(0)
                    }
                }
                if (sentReplyEchoCache.size > 180) {
                    sentReplyEchoCache.entries.removeIf { (_, entries) ->
                        pruneExpiredEchoEntries(entries, nowMs)
                        entries.isEmpty()
                    }
                }
            }

            if (sbnKey.isNotEmpty()) {
                postReplyCooldownBySbnKey[sbnKey] = PostReplyCooldownRecord(
                    sentAtMs = nowMs,
                    packageName = packageName,
                    repliedToSenderNormalized = normSender,
                    repliedToMessageNormalized = normRepliedMsg,
                    lastSentReplyNormalized = normReply,
                    token = token
                )
                if (postReplyCooldownBySbnKey.size > 160) {
                    val cutoff = nowMs - SENT_REPLY_ECHO_TTL_MS
                    postReplyCooldownBySbnKey.entries.removeIf { it.value.sentAtMs < cutoff }
                }
            }

            // Cancel any stale queued burst for this conversation/key so it cannot re-fire after dispatch
            synchronized(pendingBursts) {
                pendingBursts.remove(convKey)?.job?.cancel()
                if (sbnKey.isNotEmpty()) {
                    val iter = pendingBursts.entries.iterator()
                    while (iter.hasNext()) {
                        val e = iter.next()
                        if (e.value.latestSbnKey == sbnKey) {
                            e.value.job?.cancel()
                            iter.remove()
                        }
                    }
                }
            }

            return token
        }

        @JvmStatic
        fun rollbackPreRegisteredReplyEchoGuard(
            sbnKey: String,
            convKey: String,
            packageName: String,
            token: String
        ) {
            if (token.isEmpty()) return
            for (key in buildEchoCacheKeys(sbnKey, convKey, packageName)) {
                val list = sentReplyEchoCache[key] ?: continue
                list.removeIf { it.token == token }
            }
            if (sbnKey.isNotEmpty()) {
                val cur = postReplyCooldownBySbnKey[sbnKey]
                if (cur != null && cur.token == token) {
                    postReplyCooldownBySbnKey.remove(sbnKey, cur)
                }
            }
        }

        @JvmStatic
        @JvmOverloads
        fun isRecentlySentReplyEcho(
            sbnKey: String,
            convKey: String,
            packageName: String,
            senderName: String,
            incomingText: String,
            nowMs: Long = System.currentTimeMillis()
        ): Boolean {
            val candidates = buildNormalizedEchoCandidates(incomingText, senderName)
            if (candidates.isEmpty()) return false

            val cacheKeys = buildEchoCacheKeys(sbnKey, convKey, packageName)
            for (key in cacheKeys) {
                val entries = sentReplyEchoCache[key] ?: continue
                pruneExpiredEchoEntries(entries, nowMs)
                for (entry in entries) {
                    if (nowMs - entry.sentAtMs >= SENT_REPLY_ECHO_TTL_MS) continue
                    for (cand in candidates) {
                        if (echoTextsMatch(cand, entry.normalizedText)) {
                            return true
                        }
                    }
                }
            }
            return false
        }

        // =====================================================================
        // SAFEGUARD 4: 5-Second Post-Reply Cooldown per sbn.key
        // =====================================================================

        @JvmStatic
        @JvmOverloads
        fun shouldDropDueToPostReplyCooldown(
            sbnKey: String,
            senderName: String,
            messageText: String,
            nowMs: Long = System.currentTimeMillis()
        ): Boolean {
            if (sbnKey.isEmpty()) return false
            val record = postReplyCooldownBySbnKey[sbnKey] ?: return false
            val elapsed = nowMs - record.sentAtMs
            if (elapsed < 0L || elapsed >= POST_REPLY_COOLDOWN_MS) {
                return false
            }

            val incomingSenderNorm = normalizeIdentityToken(senderName)
            val incomingMsgNorm = normalizeEchoText(messageText)

            // Always drop if the re-posted notification repeats either our sent reply or the message we just replied to
            if (incomingMsgNorm.isEmpty() ||
                (record.lastSentReplyNormalized.isNotEmpty() && echoTextsMatch(incomingMsgNorm, record.lastSentReplyNormalized)) ||
                (record.repliedToMessageNormalized.isNotEmpty() && echoTextsMatch(incomingMsgNorm, record.repliedToMessageNormalized))
            ) {
                return true
            }

            // Allow through during the 5-second cooldown ONLY if a genuinely new message arrives from a DIFFERENT sender
            val isDifferentSender = incomingSenderNorm.isNotEmpty() &&
                record.repliedToSenderNormalized.isNotEmpty() &&
                incomingSenderNorm != record.repliedToSenderNormalized
            if (isDifferentSender) {
                return false
            }

            // Same sbn.key and same sender within the 5-second post-reply cooldown -> drop duplicate update
            return true
        }

        @JvmStatic
        internal fun clearEchoGuardsForTesting() {
            sentReplyEchoCache.clear()
            postReplyCooldownBySbnKey.clear()
            recentSignatures.clear()
            lastFullAwayIntroSentAtByConvKey.clear()
            synchronized(pendingBursts) {
                pendingBursts.values.forEach { it.job?.cancel() }
                pendingBursts.clear()
            }
        }

        private fun buildEchoCacheKeys(sbnKey: String, convKey: String, packageName: String): List<String> {
            val keys = ArrayList<String>(3)
            if (sbnKey.isNotEmpty()) keys.add("sbn:$sbnKey")
            if (convKey.isNotEmpty()) keys.add("conv:$convKey")
            if (packageName.isNotEmpty()) keys.add("pkg:$packageName")
            return keys
        }

        private fun pruneExpiredEchoEntries(list: CopyOnWriteArrayList<SentReplyEchoEntry>, nowMs: Long) {
            list.removeIf { nowMs - it.sentAtMs >= SENT_REPLY_ECHO_TTL_MS }
        }

        private fun buildNormalizedEchoCandidates(rawText: String, senderName: String): List<String> {
            val full = normalizeEchoText(rawText)
            if (full.isEmpty()) return emptyList()
            val out = LinkedHashSet<String>()
            out.add(full)

            val colonIdx = rawText.indexOf(':')
            if (colonIdx in 1..48) {
                val afterColon = normalizeEchoText(rawText.substring(colonIdx + 1))
                if (afterColon.isNotEmpty()) out.add(afterColon)
            }

            val cleanSender = normalizeEchoText(senderName)
            if (cleanSender.isNotEmpty() && full.startsWith("$cleanSender ")) {
                val tail = full.substring(cleanSender.length).trim()
                if (tail.isNotEmpty()) out.add(tail)
            }
            return out.toList()
        }

        private fun echoTextsMatch(incomingNorm: String, sentNorm: String): Boolean {
            if (incomingNorm.isEmpty() || sentNorm.isEmpty()) return false
            if (incomingNorm == sentNorm) return true

            // Handle truncated notification previews ending with "..." or "…"
            val trimmedIncoming = incomingNorm.removeSuffix("...").removeSuffix("…").trim()
            if (trimmedIncoming.length >= 8 &&
                (incomingNorm.endsWith("...") || incomingNorm.endsWith("…")) &&
                sentNorm.startsWith(trimmedIncoming)
            ) {
                return true
            }
            if (sentNorm.length >= 8 && incomingNorm.contains(sentNorm)) {
                return true
            }
            return false
        }

        @JvmStatic
        fun normalizeEchoText(raw: String): String {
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

        private fun normalizeIdentityToken(raw: String): String {
            return normalizeEchoText(raw)
                .removePrefix("@")
                .trim()
        }

        private fun compactIdentityToken(raw: String): String {
            return normalizeIdentityToken(raw)
                .replace(Regex("[^\\p{L}\\p{N}]"), "")
        }

        // =====================================================================
        // Existing Story / Status Like & Message Emoji Reaction Filter
        // =====================================================================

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

        private fun normalizeReactionText(raw: String): String = normalizeEchoText(raw)

        private fun hasMeaningfulWordText(raw: String): Boolean {
            val cleaned = raw
                .replace(Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFE0E\\uFE0F\\uFEFF\\u20E3]"), "")
                .trim()
            if (cleaned.isEmpty()) return false
            return cleaned.any { ch -> Character.isLetter(ch) || Character.isDigit(ch) }
        }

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
                "com.android.mms" -> "Messages"
                "com.motorola.messaging" -> "Moto Messages"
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
                    while (list.size > 20) {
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

        private fun recordSentReplyHistory(
            convKey: String,
            assistantName: String,
            replyText: String,
            context: Context? = null
        ) {
            appendContactHistoryLine(convKey, "$assistantName: $replyText")
            val rList = perContactJarvisReplies.getOrPut(convKey) { mutableListOf() }
            synchronized(rList) {
                rList.add(replyText)
                while (rList.size > 8) {
                    rList.removeAt(0)
                }
            }
            val persistCtx = context ?: instance?.applicationContext
            if (persistCtx != null) {
                runCatching {
                    JarvisAutonomousDatabase.getInstance(persistCtx).appendThreadTurn(
                        threadKey = convKey,
                        senderRole = "jarvis",
                        senderName = assistantName,
                        messageText = replyText
                    )
                }
            }
        }

        @JvmStatic
        fun seedRecentNotificationForTesting(item: IncomingChatNotification, context: Context? = null) {
            upsertRecentMessage(item, context)
        }

        private const val LOG_TAG = "JarvisNotifListener"
        private const val IN_MEMORY_RECENT_CAP = JarvisAutonomousDatabase.DEFAULT_HISTORY_PAGE_SIZE

        @JvmStatic
        internal fun recordSkippedIncomingAudit(
            context: Context,
            sbnKey: String,
            packageName: String,
            appLabel: String,
            senderName: String,
            messageText: String,
            timestampMs: Long,
            hasDirectRemoteReply: Boolean,
            cfg: UserPersonalizationConfig,
            skipReason: String,
            riskFlags: List<String> = emptyList(),
            intent: String = "",
            urgency: String = "normal",
            relationship: String = "unknown",
            language: String = "hinglish",
            situationalTag: String = "",
            messageFingerprint: String = computeMessageFingerprint(packageName, senderName, messageText)
        ): IncomingChatNotification {
            val trimmedReason = skipReason.trim()
            val cleanReason = when {
                trimmedReason.isEmpty() -> "Skipped automatically"
                trimmedReason.startsWith("Skipped:", ignoreCase = true) ||
                    trimmedReason.startsWith("Blocked", ignoreCase = true) -> trimmedReason
                else -> "Skipped: $trimmedReason"
            }
            val skippedEvent = IncomingChatNotification(
                key = sbnKey,
                packageName = packageName,
                appLabel = appLabel.ifBlank { mapAppLabel(packageName) },
                senderName = senderName,
                messageText = messageText,
                timestampMs = timestampMs,
                hasDirectRemoteReply = hasDirectRemoteReply,
                autoReplied = false,
                generatedReply = "",
                status = "skipped",
                intent = intent,
                urgency = urgency,
                relationship = relationship,
                language = language,
                skipReason = cleanReason,
                decision = "IGNORE",
                confidence = 1.0f,
                riskFlags = riskFlags,
                triageReason = cleanReason,
                id = UUID.randomUUID().toString(),
                messageFingerprint = messageFingerprint,
                senderKey = JarvisAutonomousDatabase.normalizeContactRuleKey(senderName),
                decisionStatus = AutoReplyDecisionStatus.SKIPPED.wireValue,
                matchedStatus = "skipped",
                activePersonaStatus = cfg.availabilityStatus.displayLabel,
                situationalTag = situationalTag
            )
            upsertRecentMessage(skippedEvent, context.applicationContext)
            _incomingFlow.tryEmit(skippedEvent)
            runCatching { incomingChatListener?.invoke(skippedEvent) }
            return skippedEvent
        }

        private fun upsertRecentMessage(item: IncomingChatNotification, context: Context? = null) {
            val persistCtx = context?.applicationContext ?: instance?.applicationContext
            val statusBasedDecision = when (item.status.trim().lowercase(Locale.ROOT)) {
                "auto_sent", "approved_sent", "sent" -> AutoReplyDecisionStatus.SENT
                "queued_draft", "draft", "held_draft" -> AutoReplyDecisionStatus.HELD_DRAFT
                "skipped", "failed" -> AutoReplyDecisionStatus.SKIPPED
                else -> null
            }
            val resolvedDecision = (statusBasedDecision ?: item.resolvedDecisionStatus).wireValue
            val resolvedPersona = item.activePersonaStatus.trim().ifEmpty {
                persistCtx?.let { ctx ->
                    runCatching {
                        UserConfigRepository.getInstance(ctx).currentConfig.availabilityStatus.displayLabel
                    }.getOrDefault("")
                }.orEmpty()
            }
            val normalizedItem = item.copy(
                messageFingerprint = item.messageFingerprint.ifBlank {
                    computeMessageFingerprint(
                        item.packageName,
                        item.senderName,
                        item.messageText
                    )
                },
                senderKey = item.senderKey.ifBlank {
                    JarvisAutonomousDatabase.normalizeContactRuleKey(item.senderName)
                },
                decisionStatus = resolvedDecision,
                matchedStatus = item.status,
                activePersonaStatus = resolvedPersona
            )
            synchronized(recentMessages) {
                val idx = recentMessages.indexOfFirst {
                    it.id == normalizedItem.id ||
                        (it.key == normalizedItem.key && it.timestampMs == normalizedItem.timestampMs)
                }
                if (idx >= 0) {
                    recentMessages[idx] = normalizedItem
                } else {
                    recentMessages.removeAll {
                        it.key == normalizedItem.key &&
                            it.messageText == normalizedItem.messageText &&
                            it.status == normalizedItem.status
                    }
                    recentMessages.add(0, normalizedItem)
                }
                while (recentMessages.size > IN_MEMORY_RECENT_CAP) {
                    recentMessages.removeAt(recentMessages.lastIndex)
                }
            }
            if (persistCtx != null && normalizedItem.status != "received") {
                try {
                    JarvisAutonomousDatabase.getInstance(persistCtx).upsertAutoReplyHistory(normalizedItem)
                } catch (err: Throwable) {
                    Log.e(
                        LOG_TAG,
                        "Failed to persist auto-reply history row (status=${normalizedItem.status}, decision=${normalizedItem.decisionStatus}): ${err.javaClass.simpleName}: ${err.message}",
                        err
                    )
                }
            }
        }

        @JvmStatic
        fun loadPersistedNotifications(context: Context): List<IncomingChatNotification> {
            val appCtx = context.applicationContext
            val db = JarvisAutonomousDatabase.getInstance(appCtx)
            // Hydrate persistent DISMISSED & SENT fingerprints so restarts never re-queue handled drafts
            val persistedFingerprints = try {
                db.getAllHandledFingerprints()
            } catch (err: Throwable) {
                Log.e(LOG_TAG, "Failed to hydrate handled message fingerprints: ${err.javaClass.simpleName}: ${err.message}", err)
                emptyMap()
            }
            val now = System.currentTimeMillis()
            for ((fp, st) in persistedFingerprints) {
                if (st == "DISMISSED") dismissedFingerprints[fp] = now
                else if (st == "SENT") sentFingerprints[fp] = now
            }

            val fromDb = try {
                db.getRecentAutoReplyHistory(IN_MEMORY_RECENT_CAP)
            } catch (err: Throwable) {
                Log.e(LOG_TAG, "Failed to load persisted auto-reply history: ${err.javaClass.simpleName}: ${err.message}", err)
                emptyList()
            }
            // Hydrate per-thread language continuity cache from persisted history (oldest -> newest so latest turn wins)
            for (item in fromDb.asReversed()) {
                if (item.language.isNotBlank() && item.status != "received") {
                    AutoReplyHyperContextEngine.rememberThreadLanguage(
                        threadKey = "${item.packageName}|${item.senderName}",
                        language = item.language
                    )
                }
            }
            synchronized(recentMessages) {
                if (recentMessages.isEmpty() && fromDb.isNotEmpty()) {
                    recentMessages.addAll(fromDb)
                } else if (fromDb.isNotEmpty()) {
                    val existingIds = recentMessages.map { it.id }.toHashSet()
                    for (item in fromDb) {
                        if (existingIds.add(item.id)) {
                            recentMessages.add(item)
                        }
                    }
                    recentMessages.sortByDescending { it.timestampMs }
                    while (recentMessages.size > IN_MEMORY_RECENT_CAP) {
                        recentMessages.removeAt(recentMessages.lastIndex)
                    }
                }
                return recentMessages.toList()
            }
        }

        @JvmStatic
        @JvmOverloads
        fun loadAutoReplyHistoryPage(
            context: Context,
            limit: Int = JarvisAutonomousDatabase.DEFAULT_HISTORY_PAGE_SIZE,
            offset: Int = 0,
            filter: AutoReplyHistoryFilter = AutoReplyHistoryFilter.ALL
        ): AutoReplyHistoryPage {
            val appCtx = context.applicationContext
            val db = JarvisAutonomousDatabase.getInstance(appCtx)
            if (offset == 0) {
                try {
                    val persistedFingerprints = db.getAllHandledFingerprints()
                    val now = System.currentTimeMillis()
                    for ((fp, st) in persistedFingerprints) {
                        if (st == "DISMISSED") dismissedFingerprints[fp] = now
                        else if (st == "SENT") sentFingerprints[fp] = now
                    }
                } catch (err: Throwable) {
                    Log.e(LOG_TAG, "Fingerprint hydration failed during history page load: ${err.javaClass.simpleName}", err)
                }
            }

            val page = try {
                db.getAutoReplyHistoryPage(
                    limit = limit,
                    offset = offset,
                    filter = filter,
                    allowSilentRepair = true
                )
            } catch (err: Throwable) {
                Log.e(
                    LOG_TAG,
                    "Auto-reply history page load failed (filter=${filter.name}, offset=$offset, limit=$limit): ${err.javaClass.simpleName}: ${err.message}",
                    err
                )
                throw err
            }

            if (offset == 0 && filter == AutoReplyHistoryFilter.ALL) {
                for (item in page.items.asReversed()) {
                    if (item.language.isNotBlank() && item.status != "received") {
                        AutoReplyHyperContextEngine.rememberThreadLanguage(
                            threadKey = "${item.packageName}|${item.senderName}",
                            language = item.language
                        )
                    }
                }
                synchronized(recentMessages) {
                    recentMessages.clear()
                    recentMessages.addAll(page.items.take(IN_MEMORY_RECENT_CAP))
                }
            }
            return page
        }

        @JvmStatic
        fun rebuildAutoReplyHistoryIndex(context: Context): AutoReplyIndexRecoveryResult {
            val appCtx = context.applicationContext
            val db = JarvisAutonomousDatabase.getInstance(appCtx)
            val result = db.rebuildHistoryIndexOnly()
            if (result.success) {
                runCatching {
                    val refreshed = db.getRecentAutoReplyHistory(IN_MEMORY_RECENT_CAP)
                    synchronized(recentMessages) {
                        recentMessages.clear()
                        recentMessages.addAll(refreshed)
                    }
                }.onFailure { err ->
                    Log.e(LOG_TAG, "Post-rebuild history refresh failed: ${err.javaClass.simpleName}: ${err.message}", err)
                }
            } else {
                Log.e(LOG_TAG, "Auto-reply history index rebuild failed: ${result.errorDiagnostic}")
            }
            return result
        }

        @JvmStatic
        fun clearAutoReplyHistory(context: Context) {
            synchronized(recentMessages) {
                recentMessages.clear()
            }
            runCatching {
                JarvisAutonomousDatabase.getInstance(context.applicationContext).clearAutoReplyHistory()
            }
            AutoReplyBriefingCoordinator.onHistoryCleared(context.applicationContext)
        }

        @JvmStatic
        fun isNotificationListenerBound(): Boolean = _isBoundFlow.value || boundState || instance != null

        @JvmStatic
        fun isConnected(): Boolean = isNotificationListenerBound()

        @JvmStatic
        fun requestRebindIfPermitted(context: Context): Boolean {
            val appCtx = context.applicationContext
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val um = runCatching {
                    appCtx.getSystemService(Context.USER_SERVICE) as? android.os.UserManager
                }.getOrNull()
                if (um != null && !um.isUserUnlocked) return false
            }
            if (!isPermissionGranted(appCtx)) return false
            if (isNotificationListenerBound()) return false
            val componentName = ComponentName(appCtx, JarvisNotificationListenerService::class.java)
            rebindRequestCountForTesting++
            rebindInvokerForTesting?.let { invoker ->
                return runCatching {
                    invoker(componentName)
                    true
                }.getOrDefault(false)
            }
            return runCatching {
                NotificationListenerService.requestRebind(componentName)
                true
            }.getOrDefault(false)
        }

        @JvmStatic
        internal fun setBoundStateForTesting(bound: Boolean) {
            boundState = bound
            _isBoundFlow.value = bound
        }

        @JvmStatic
        fun getRecentNotifications(): List<IncomingChatNotification> =
            synchronized(recentMessages) { recentMessages.toList() }

        @JvmStatic
        fun sendDirectRemoteReply(notificationKey: String, replyText: String): Boolean {
            if (!CallerIntelligencePipeline.isSafeOutgoingReplyText(replyText)) {
                return false
            }
            val sanitizedReply = AutoReplyGuardrailEngine.sanitizeOutboundMessageText(replyText)
            if (sanitizedReply.isEmpty() || !CallerIntelligencePipeline.isSafeOutgoingReplyText(sanitizedReply)) {
                Log.w(LOG_TAG, "Blocked outbound RemoteInput reply after Zero-Leak sanitization.")
                return false
            }
            val svc = instance ?: return false
            if (cachedReplyActions[notificationKey]?.actionIntent == null &&
                Looper.myLooper() != Looper.getMainLooper()
            ) {
                runCatching { svc.syncActiveNotificationsFromBinder() }
            }
            val cached = cachedReplyActions[notificationKey] ?: return false
            val actionIntent = cached.actionIntent ?: return false
            val remoteInputs = cached.remoteInputs ?: return false
            if (remoteInputs.isEmpty()) return false
            return try {
                val fillIntent = Intent()
                val bundle = Bundle()
                for (input in remoteInputs) {
                    bundle.putCharSequence(input.resultKey, sanitizedReply)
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
            } catch (canceled: PendingIntent.CanceledException) {
                Log.w(LOG_TAG, "RemoteInput PendingIntent canceled for key=$notificationKey: ${com.jarvis.assistant.privacy.SecretLogRedactor.redact(canceled.message)}")
                cachedReplyActions.remove(notificationKey)
                false
            } catch (sec: SecurityException) {
                Log.w(LOG_TAG, "RemoteInput PendingIntent background launch blocked for key=$notificationKey: ${com.jarvis.assistant.privacy.SecretLogRedactor.redact(sec.message)}")
                false
            } catch (_: Exception) {
                try {
                    val fillIntent = Intent()
                    val bundle = Bundle()
                    for (input in remoteInputs) {
                        bundle.putCharSequence(input.resultKey, sanitizedReply)
                    }
                    RemoteInput.addResultsToIntent(remoteInputs, fillIntent, bundle)
                    actionIntent.send(svc.applicationContext, 0, fillIntent)
                    true
                } catch (_: PendingIntent.CanceledException) {
                    cachedReplyActions.remove(notificationKey)
                    false
                } catch (_: SecurityException) {
                    false
                } catch (_: Exception) {
                    false
                }
            }
        }

        private const val WATERMARK_PREFS_NAME = "jarvis_nls_watermarks_v1"
        private const val KEY_WATERMARKS_JSON = "thread_watermarks"
        private val threadEpochWatermarks = ConcurrentHashMap<String, Long>()

        @JvmStatic
        fun isStaleThreadWatermark(convKey: String, messageEpochMs: Long): Boolean {
            if (convKey.isBlank() || messageEpochMs <= 0L) return false
            val lastSeen = threadEpochWatermarks[convKey] ?: return false
            return messageEpochMs < lastSeen
        }

        @JvmStatic
        @JvmOverloads
        fun recordThreadWatermark(convKey: String, messageEpochMs: Long, context: Context? = null) {
            if (convKey.isBlank() || messageEpochMs <= 0L) return
            val prev = threadEpochWatermarks[convKey] ?: 0L
            if (messageEpochMs <= prev) return
            threadEpochWatermarks[convKey] = messageEpochMs
            if (threadEpochWatermarks.size > 300) {
                val oldest = threadEpochWatermarks.entries.minByOrNull { it.value }?.key
                if (oldest != null) threadEpochWatermarks.remove(oldest)
            }
            if (context != null) {
                runCatching {
                    val obj = JSONObject()
                    threadEpochWatermarks.forEach { (k, v) -> obj.put(k, v) }
                    context.applicationContext.getSharedPreferences(WATERMARK_PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(KEY_WATERMARKS_JSON, obj.toString())
                        .apply()
                }
            }
        }

        @JvmStatic
        fun hydrateThreadWatermarks(context: Context) {
            runCatching {
                val raw = context.applicationContext.getSharedPreferences(WATERMARK_PREFS_NAME, Context.MODE_PRIVATE)
                    .getString(KEY_WATERMARKS_JSON, null) ?: return
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optLong(k, 0L)
                    if (v > 0L) {
                        val existing = threadEpochWatermarks[k] ?: 0L
                        if (v > existing) threadEpochWatermarks[k] = v
                    }
                }
            }
        }

        @JvmStatic
        fun clearThreadWatermarksForTesting() {
            threadEpochWatermarks.clear()
        }

        private data class DeferredAccessibilityReply(
            val notificationKey: String,
            val replyText: String,
            val enqueuedAtMs: Long
        )

        private const val MAX_DEFERRED_ACCESSIBILITY_REPLIES = 20
        private const val DEFERRED_ACCESSIBILITY_TTL_MS = 180_000L
        private val deferredAccessibilityLock = Any()
        private val deferredAccessibilityQueue = ArrayDeque<DeferredAccessibilityReply>()

        internal fun enqueueDeferredAccessibilityReply(
            notificationKey: String,
            replyText: String,
            nowMs: Long = System.currentTimeMillis()
        ) {
            if (notificationKey.isBlank() || replyText.isBlank()) return
            synchronized(deferredAccessibilityLock) {
                deferredAccessibilityQueue.removeAll { it.notificationKey == notificationKey }
                while (deferredAccessibilityQueue.size >= MAX_DEFERRED_ACCESSIBILITY_REPLIES) {
                    deferredAccessibilityQueue.removeFirst()
                }
                deferredAccessibilityQueue.addLast(
                    DeferredAccessibilityReply(
                        notificationKey = notificationKey,
                        replyText = replyText,
                        enqueuedAtMs = nowMs
                    )
                )
            }
        }

        @JvmStatic
        fun pendingDeferredAccessibilityReplyCount(): Int = synchronized(deferredAccessibilityLock) {
            deferredAccessibilityQueue.size
        }

        @JvmStatic
        fun clearDeferredAccessibilityRepliesForTesting() {
            synchronized(deferredAccessibilityLock) {
                deferredAccessibilityQueue.clear()
            }
        }

        /**
         * Drains Accessibility-based Auto-Reply fallbacks that were deferred while
         * `MacroExecutionLock.isMacroExecutionActive` was `true`.
         * Never runs while a macro still holds the lock, and drops stale entries beyond TTL.
         */
        @JvmStatic
        @JvmOverloads
        fun flushDeferredAccessibilityReplies(
            nowMs: Long = System.currentTimeMillis(),
            dispatchOverride: ((notificationKey: String, replyText: String) -> Boolean)? = null
        ): Int {
            if (MacroExecutionLock.isActiveNow()) return 0
            val snapshot = synchronized(deferredAccessibilityLock) {
                val eligible = deferredAccessibilityQueue.filter {
                    (nowMs - it.enqueuedAtMs) in 0L..DEFERRED_ACCESSIBILITY_TTL_MS
                }
                deferredAccessibilityQueue.clear()
                eligible
            }
            if (snapshot.isEmpty()) return 0
            var sentCount = 0
            for (item in snapshot) {
                if (MacroExecutionLock.isActiveNow()) {
                    enqueueDeferredAccessibilityReply(item.notificationKey, item.replyText, item.enqueuedAtMs)
                    break
                }
                val dispatched = runCatching {
                    if (dispatchOverride != null) {
                        dispatchOverride(item.notificationKey, item.replyText)
                    } else {
                        tryAccessibilityReplyFallback(item.notificationKey, item.replyText)
                    }
                }.getOrDefault(false)
                if (dispatched) sentCount++
            }
            return sentCount
        }

        @JvmStatic
        fun tryAccessibilityReplyFallback(notificationKey: String, replyText: String): Boolean {
            if (!CallerIntelligencePipeline.isSafeOutgoingReplyText(replyText)) {
                return false
            }
            // Atomic Execution Lock isolation: while a Macro Agent step owns Accessibility UI focus,
            // defer Accessibility-based Auto-Reply fallbacks instead of hijacking the screen.
            // Silent Direct RemoteInput replies (`sendDirectRemoteReply`) remain 100% unblocked.
            if (MacroExecutionLock.isActiveNow()) {
                enqueueDeferredAccessibilityReply(notificationKey, replyText)
                return false
            }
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

        private const val DRAFT_ALERT_CHANNEL_ID = "jarvis_autoreply_draft_alerts"

        private fun draftNotificationIdForKey(notificationKey: String): Int {
            return 42_000 + (notificationKey.hashCode() and 0x7FFF)
        }

        private fun postActionableDraftNotification(context: Context, draft: IncomingChatNotification) {
            runCatching {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val channel = NotificationChannel(
                        DRAFT_ALERT_CHANNEL_ID,
                        "Auto-Reply Reply Drafts",
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        description = "Actionable approval alerts for queued JARVIS message drafts"
                    }
                    nm.createNotificationChannel(channel)
                }

                val notifId = draftNotificationIdForKey(draft.id)
                val approveIntent = Intent(context, JarvisInternalActionReceiver::class.java).apply {
                    action = JarvisWatchdogReceiver.ACTION_APPROVE_AUTOREPLY_DRAFT
                    putExtra(JarvisWatchdogReceiver.EXTRA_NOTIFICATION_KEY, draft.id)
                    putExtra(JarvisWatchdogReceiver.EXTRA_CUSTOM_REPLY, draft.generatedReply)
                    putExtra(JarvisWatchdogReceiver.EXTRA_NOTIFICATION_ID, notifId)
                }
                val approvePi = PendingIntent.getBroadcast(
                    context,
                    notifId,
                    approveIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )

                val dismissIntent = Intent(context, JarvisInternalActionReceiver::class.java).apply {
                    action = JarvisWatchdogReceiver.ACTION_DISMISS_AUTOREPLY_DRAFT
                    putExtra(JarvisWatchdogReceiver.EXTRA_NOTIFICATION_KEY, draft.id)
                    putExtra(JarvisWatchdogReceiver.EXTRA_NOTIFICATION_ID, notifId)
                }
                val dismissPi = PendingIntent.getBroadcast(
                    context,
                    notifId + 1,
                    dismissIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )

                val riskBadge = if (draft.riskFlags.isNotEmpty()) {
                    " [${draft.riskFlags.joinToString(", ")}]"
                } else {
                    ""
                }
                val bodyText = "\"${draft.messageText.take(90)}\"\nDraft: ${draft.generatedReply}"

                val builder = NotificationCompat.Builder(context, DRAFT_ALERT_CHANNEL_ID)
                    .setContentTitle("Approve Reply · ${draft.appLabel} (${draft.senderName})$riskBadge")
                    .setContentText(draft.generatedReply)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true)
                    .addAction(android.R.drawable.ic_menu_send, "Approve & Send", approvePi)
                    .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Dismiss", dismissPi)

                nm.notify(
                    notifId,
                    com.jarvis.assistant.ui.JarvisNotificationBranding.apply(context, builder).build()
                )
            }
        }

        private fun cancelActionableDraftNotification(context: Context?, notificationKey: String) {
            val ctx = context?.applicationContext ?: instance?.applicationContext ?: return
            if (notificationKey.isBlank()) return
            runCatching {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                nm.cancel(draftNotificationIdForKey(notificationKey))
            }
        }

        @JvmStatic
        @JvmOverloads
        fun approveAndSendDraft(
            draftIdOrKey: String,
            customReply: String? = null,
            context: Context? = null
        ): Boolean {
            val ctx = context?.applicationContext ?: instance?.applicationContext
            val cleanCustom = customReply?.trim() ?: ""
            var existing = synchronized(recentMessages) {
                recentMessages.firstOrNull { it.id == draftIdOrKey }
                    ?: recentMessages.firstOrNull { it.key == draftIdOrKey && it.status == "queued_draft" }
                    ?: recentMessages.firstOrNull { it.key == draftIdOrKey }
            }
            if (existing == null && ctx != null) {
                loadPersistedNotifications(ctx)
                existing = synchronized(recentMessages) {
                    recentMessages.firstOrNull { it.id == draftIdOrKey }
                        ?: recentMessages.firstOrNull { it.key == draftIdOrKey && it.status == "queued_draft" }
                        ?: recentMessages.firstOrNull { it.key == draftIdOrKey }
                }
            }
            val target = existing ?: return false

            val finalReply = if (cleanCustom.isNotEmpty()) cleanCustom else target.generatedReply.trim()
            if (finalReply.isEmpty() || !CallerIntelligencePipeline.isSafeOutgoingReplyText(finalReply)) {
                return false
            }

            val sbnKey = target.key
            val convKey = "${target.packageName}|${target.senderName}"
            val fp = target.messageFingerprint.ifBlank {
                computeMessageFingerprint(target.packageName, target.senderName, target.messageText)
            }
            val dispatchToken = preRegisterOutgoingReplyEchoGuard(
                sbnKey = sbnKey,
                convKey = convKey,
                packageName = target.packageName,
                senderName = target.senderName,
                repliedToMessage = target.messageText,
                replyText = finalReply
            )

            var sent = sendDirectRemoteReply(sbnKey, finalReply)
            if (!sent) {
                sent = tryAccessibilityReplyFallback(sbnKey, finalReply)
            }
            if (sent) {
                val assistantName = if (ctx != null) {
                    UserConfigRepository.getInstance(ctx).currentConfig.assistantName
                } else {
                    "JARVIS"
                }
                AutoReplyGuardrailEngine.resetTurnCapForSender(target.packageName, target.senderName)
                recordSentReplyHistory(convKey, assistantName, finalReply, ctx)
                recordSentFingerprint(fp, ctx)
                prunePendingDraftsForSentMessage(fp, sbnKey, ctx)
                cancelActionableDraftNotification(ctx, target.id)
                cancelActionableDraftNotification(ctx, target.key)
                val updated = target.copy(
                    autoReplied = true,
                    generatedReply = finalReply,
                    status = "approved_sent",
                    decisionStatus = AutoReplyDecisionStatus.SENT.wireValue,
                    matchedStatus = "approved_sent",
                    skipReason = "",
                    messageFingerprint = fp
                )
                upsertRecentMessage(updated, ctx)
                if (ctx != null) {
                    AutoReplyBriefingCoordinator.onDraftApprovedOrDismissed(
                        context = ctx,
                        idOrThreadKey = target.id,
                        approvedReply = finalReply
                    )
                }
                instance?.scope?.launch {
                    emitIncomingEvent(updated)
                }
            } else {
                rollbackPreRegisteredReplyEchoGuard(
                    sbnKey = sbnKey,
                    convKey = convKey,
                    packageName = target.packageName,
                    token = dispatchToken
                )
            }
            return sent
        }

        @JvmStatic
        @JvmOverloads
        fun dismissDraft(draftIdOrKey: String, context: Context? = null): Boolean {
            val cleanLookup = draftIdOrKey.trim()
            if (cleanLookup.isEmpty()) return false
            val ctx = context?.applicationContext ?: instance?.applicationContext

            var target = synchronized(recentMessages) {
                recentMessages.firstOrNull { it.id == cleanLookup }
                    ?: recentMessages.firstOrNull { it.key == cleanLookup && it.status == "queued_draft" }
                    ?: recentMessages.firstOrNull { it.key == cleanLookup }
            }
            if (target == null && ctx != null) {
                loadPersistedNotifications(ctx)
                target = synchronized(recentMessages) {
                    recentMessages.firstOrNull { it.id == cleanLookup }
                        ?: recentMessages.firstOrNull { it.key == cleanLookup && it.status == "queued_draft" }
                        ?: recentMessages.firstOrNull { it.key == cleanLookup }
                }
            }

            if (target == null) {
                if (ctx != null) {
                    val dbRows = runCatching {
                        JarvisAutonomousDatabase.getInstance(ctx).markDraftDismissed(cleanLookup)
                    }.getOrDefault(0)
                    return dbRows > 0
                }
                return false
            }

            val fp = target.messageFingerprint.ifBlank {
                computeMessageFingerprint(target.packageName, target.senderName, target.messageText)
            }
            recordDismissedFingerprint(fp, ctx)
            cancelActionableDraftNotification(ctx, target.id)
            cancelActionableDraftNotification(ctx, target.key)

            val updated = target.copy(
                status = "skipped",
                decisionStatus = AutoReplyDecisionStatus.SKIPPED.wireValue,
                matchedStatus = "skipped",
                skipReason = "Dismissed by user",
                messageFingerprint = fp
            )

            // Update this draft AND any duplicate pending draft sharing the exact same fingerprint in memory
            synchronized(recentMessages) {
                for (i in recentMessages.indices) {
                    val item = recentMessages[i]
                    val itemFp = item.messageFingerprint.ifBlank {
                        computeMessageFingerprint(item.packageName, item.senderName, item.messageText)
                    }
                    if (item.id == target.id || (item.status == "queued_draft" && itemFp == fp)) {
                        recentMessages[i] = item.copy(
                            status = "skipped",
                            decisionStatus = AutoReplyDecisionStatus.SKIPPED.wireValue,
                            matchedStatus = "skipped",
                            skipReason = "Dismissed by user",
                            messageFingerprint = itemFp
                        )
                    }
                }
            }

            if (ctx != null) {
                runCatching {
                    val db = JarvisAutonomousDatabase.getInstance(ctx)
                    db.markDraftDismissed(target.id, fp)
                    db.upsertAutoReplyHistory(updated)
                }
                AutoReplyBriefingCoordinator.onDraftApprovedOrDismissed(
                    context = ctx,
                    idOrThreadKey = target.id,
                    approvedReply = null
                )
            }
            instance?.scope?.launch {
                emitIncomingEvent(updated)
            }
            return true
        }

        @JvmStatic
        @JvmOverloads
        fun dismissAllPendingDrafts(context: Context? = null): Int {
            val ctx = context?.applicationContext ?: instance?.applicationContext
            if (ctx != null && recentMessages.isEmpty()) {
                loadPersistedNotifications(ctx)
            }

            val dismissedNow = mutableListOf<IncomingChatNotification>()
            synchronized(recentMessages) {
                for (i in recentMessages.indices) {
                    val item = recentMessages[i]
                    if (item.status == "queued_draft") {
                        val fp = item.messageFingerprint.ifBlank {
                            computeMessageFingerprint(item.packageName, item.senderName, item.messageText)
                        }
                        val updated = item.copy(
                            status = "skipped",
                            decisionStatus = AutoReplyDecisionStatus.SKIPPED.wireValue,
                            matchedStatus = "skipped",
                            skipReason = "Dismissed by user",
                            messageFingerprint = fp
                        )
                        recentMessages[i] = updated
                        dismissedNow.add(updated)
                    }
                }
            }

            for (draft in dismissedNow) {
                recordDismissedFingerprint(draft.messageFingerprint, ctx)
                cancelActionableDraftNotification(ctx, draft.id)
                cancelActionableDraftNotification(ctx, draft.key)
                if (ctx != null) {
                    AutoReplyBriefingCoordinator.onDraftApprovedOrDismissed(
                        context = ctx,
                        idOrThreadKey = draft.id,
                        approvedReply = null
                    )
                }
            }

            var dbCount = 0
            if (ctx != null) {
                val dbDismissed = runCatching {
                    JarvisAutonomousDatabase.getInstance(ctx).markAllPendingDraftsDismissed()
                }.getOrDefault(emptyList())
                dbCount = dbDismissed.size
                for (d in dbDismissed) {
                    val fp = d.messageFingerprint.ifBlank {
                        computeMessageFingerprint(d.packageName, d.senderName, d.messageText)
                    }
                    dismissedFingerprints[fp] = System.currentTimeMillis()
                    cancelActionableDraftNotification(ctx, d.id)
                    cancelActionableDraftNotification(ctx, d.key)
                }
            }

            return maxOf(dismissedNow.size, dbCount)
        }

        @JvmStatic
        fun clearAllCaches() {
            cachedReplyActions.clear()
            activeNotificationRegistry.clear()
            recentSignatures.clear()
            dismissedFingerprints.clear()
            sentFingerprints.clear()
            sentReplyEchoCache.clear()
            postReplyCooldownBySbnKey.clear()
            perContactHistory.clear()
            perContactJarvisReplies.clear()
            rebindInvokerForTesting = null
            rebindRequestCountForTesting = 0
            val active = instance != null
            boundState = active
            _isBoundFlow.value = active
            synchronized(pendingBursts) {
                pendingBursts.clear()
            }
            synchronized(recentMessages) {
                recentMessages.clear()
            }
            AutoReplyHyperContextEngine.clearThreadLanguageCache()
        }
    }
}
