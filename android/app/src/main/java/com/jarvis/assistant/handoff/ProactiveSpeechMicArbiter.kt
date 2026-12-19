package com.jarvis.assistant.handoff

import android.content.Context
import android.media.AudioManager
import com.jarvis.assistant.hyperawareness.AdaptiveHabitAndTasteEngine
import com.jarvis.assistant.hyperawareness.EmotionalArcDirector
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.hyperawareness.Layer7ShieldContext
import com.jarvis.assistant.hyperawareness.ZeroCreepinessSanitizer
import com.jarvis.assistant.voice.ProactiveFollowUpMicController
import com.jarvis.assistant.voice.SilentHoldMuteController
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicReference

/**
 * Shield-gated Priority Proactive Speech & 10.0s Auto-Mic Arbiter for Wave 5.
 *
 * Priority order: `ACTIVE_LIVE_VOICE > TIER_C_APPROVAL > TASK_WATCHER > PATTERN_PROPOSAL`
 * - Queue bounded at `MAX_QUEUED = 3` with `60s` TTL.
 * - Full Layer 7 safety shields checked before speaking (`Quiet Hours`, `SilentHoldMute`,
 *   `Wingman`, `MODE_IN_CALL`, `MODE_IN_COMMUNICATION`, sadness empathy, `ZeroCreepinessSanitizer`).
 * - When a Live Voice session is already open, narrates in-session via [ContextBudgetOrchestrator]
 *   instead of starting a colliding TTS/mic pipeline.
 * - Outside Live Voice, speaks via callback and opens the `10.0s` follow-up mic via
 *   [ProactiveFollowUpMicController], falling back to a `FLAG_IMMUTABLE` actionable notification
 *   on `SecurityException` or `500ms` all-zero silent PCM.
 */
class ProactiveSpeechMicArbiter(
    private val context: Context,
    private val shieldProvider: () -> Layer7ShieldContext = { Layer7ShieldContext() },
    private val isLiveVoiceActiveProvider: () -> Boolean = { false },
    private val isAppForegroundProvider: () -> Boolean = { true },
    private val isDeviceLockedProvider: () -> Boolean = { false },
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val MAX_QUEUED = 3
        const val ITEM_TTL_MS = 60_000L
        const val DEFAULT_FOLLOWUP_WINDOW_MS = 10_000L
    }

    private val lock = Any()
    private val queue = PriorityQueue<ProactiveAnnouncement>(
        compareByDescending<ProactiveAnnouncement> { it.priority.rank }
            .thenBy { it.createdAtMs }
    )

    private val inSessionNarrationCb = AtomicReference<((ProactiveAnnouncement) -> Unit)?>(null)
    private val speakTtsCb = AtomicReference<((String, () -> Unit) -> Unit)?>(null)
    private val openMicCb = AtomicReference<(() -> Unit)?>(null)
    private val onUtteranceCb = AtomicReference<((String) -> Unit)?>(null)

    fun setHandlers(
        onInSessionNarration: ((ProactiveAnnouncement) -> Unit)? = null,
        onSpeakTts: ((text: String, onFinished: () -> Unit) -> Unit)? = null,
        onOpenFollowUpMic: (() -> Unit)? = null,
        onCapturedUtterance: ((String) -> Unit)? = null
    ) {
        onInSessionNarration?.let { inSessionNarrationCb.set(it) }
        onSpeakTts?.let { speakTtsCb.set(it) }
        onOpenFollowUpMic?.let { openMicCb.set(it) }
        onCapturedUtterance?.let { onUtteranceCb.set(it) }
    }

    fun queueSize(): Int = synchronized(lock) { pruneExpiredLocked(clockMs()); queue.size }

    fun submit(item: ProactiveAnnouncement): Boolean {
        val cleanText = ZeroCreepinessSanitizer.sanitize(item.spokenText, fallbackIfUnsafe = "").trim()
        if (cleanText.isEmpty()) {
            JarvisPipelineDiagnostics.updateLastTurn {
                it.copy(taskWatcherShieldBlocks = it.taskWatcherShieldBlocks + 1L)
            }
            return false
        }
        val sanitized = item.copy(spokenText = cleanText)

        // Active Live Voice session gets immediate in-session narration without colliding mic/TTS
        if (isLiveVoiceActiveProvider()) {
            val narrationHook = inSessionNarrationCb.get()
            if (narrationHook != null) {
                narrationHook(sanitized)
                return true
            }
            runCatching {
                EmotionalArcDirector.ingestInternalEmotionSignal(
                    userEmotion = null,
                    modelEmotion = "helpful",
                    nowMs = clockMs()
                )
            }
        }

        synchronized(lock) {
            pruneExpiredLocked(clockMs())
            if (queue.size >= MAX_QUEUED) {
                // Evict lowest-priority item if the incoming event outranks it
                val lowest = queue.minByOrNull { it.priority.rank }
                if (lowest == null || sanitized.priority.rank <= lowest.priority.rank) {
                    return false
                }
                queue.remove(lowest)
            }
            queue.add(sanitized)
        }
        drainNext()
        return true
    }

    /**
     * Checks all Layer 7 + Android call-mode shields. Returns block reason or `null` if clear.
     */
    fun checkShields(): String? {
        if (SilentHoldMuteController.shouldBlockAudioUplink()) return "SILENT_HOLD_ACTIVE"
        val base = shieldProvider()
        val audioModeCall = runCatching {
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.mode == AudioManager.MODE_IN_CALL || am?.mode == AudioManager.MODE_IN_COMMUNICATION
        }.getOrDefault(false)
        val merged = if (audioModeCall) base.copy(inPhoneCall = true, callActive = true) else base
        return AdaptiveHabitAndTasteEngine.evaluateSafetyShields(merged)
    }

    /**
     * Drains the highest-priority valid announcement respecting shields.
     * Returns `true` if spoken (or notified via fallback), `false` if blocked/empty.
     */
    fun drainNext(): Boolean {
        val next = synchronized(lock) {
            pruneExpiredLocked(clockMs())
            queue.peek()
        } ?: return false

        val blockReason = checkShields()
        if (blockReason != null) {
            JarvisPipelineDiagnostics.updateLastTurn {
                it.copy(taskWatcherShieldBlocks = it.taskWatcherShieldBlocks + 1L)
            }
            // Fall back to quiet notification for urgent Tier-C approvals & Task Watchers instead of losing them
            if (next.priority == ProactiveEventPriority.TIER_C_APPROVAL ||
                next.priority == ProactiveEventPriority.TASK_WATCHER
            ) {
                synchronized(lock) { queue.remove(next) }
                ProactiveFollowUpMicController.postReplyToJarvisNotification(context, next.spokenText)
                return true
            }
            return false
        }

        synchronized(lock) { queue.remove(next) }
        if (next.priority == ProactiveEventPriority.TASK_WATCHER) {
            JarvisPipelineDiagnostics.updateLastTurn {
                it.copy(taskWatcherAnnouncements = it.taskWatcherAnnouncements + 1L)
            }
        }

        val speakFn = speakTtsCb.get()
        if (speakFn != null) {
            ProactiveFollowUpMicController.onProactiveSpeechStarted()
            speakFn(next.spokenText) {
                if (next.openFollowUpMic) {
                    openLegalFollowUpMic(next.spokenText)
                }
            }
        } else if (next.openFollowUpMic) {
            ProactiveFollowUpMicController.onProactiveSpeechStarted()
            openLegalFollowUpMic(next.spokenText)
        } else {
            ProactiveFollowUpMicController.postReplyToJarvisNotification(context, next.spokenText)
        }
        return true
    }

    private fun openLegalFollowUpMic(spokenText: String) {
        try {
            val snap = ProactiveFollowUpMicController.handleProactiveCheckInCompleted(
                context = context,
                spokenText = spokenText,
                isAppInForeground = isAppForegroundProvider(),
                isDeviceLocked = isDeviceLockedProvider(),
                windowMs = DEFAULT_FOLLOWUP_WINDOW_MS,
                openMicSession = {
                    val custom = openMicCb.get()
                    if (custom != null) {
                        try {
                            custom()
                        } catch (_: SecurityException) {
                            ProactiveFollowUpMicController.handleMicCaptureFailureFallback(context, spokenText, "security_exception")
                        }
                    }
                },
                onCapturedUtterance = { utterance ->
                    onUtteranceCb.get()?.invoke(utterance)
                }
            )
            if (snap.activePath?.name == "PATH_A_ARMED_STANDBY") {
                JarvisPipelineDiagnostics.updateLastTurn {
                    it.copy(proactiveAutoMicOpens = it.proactiveAutoMicOpens + 1L)
                }
            }
        } catch (_: SecurityException) {
            ProactiveFollowUpMicController.handleMicCaptureFailureFallback(context, spokenText, "security_exception")
        }
    }

    /**
     * Routes a captured utterance from the 10s proactive follow-up mic to the unified consumer.
     */
    fun deliverCapturedUtterance(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        onUtteranceCb.get()?.invoke(clean)
    }

    private fun pruneExpiredLocked(now: Long) {
        val iter = queue.iterator()
        while (iter.hasNext()) {
            if (now >= iter.next().expiresAtMs) iter.remove()
        }
    }

    fun clearForTesting() {
        synchronized(lock) { queue.clear() }
    }
}
