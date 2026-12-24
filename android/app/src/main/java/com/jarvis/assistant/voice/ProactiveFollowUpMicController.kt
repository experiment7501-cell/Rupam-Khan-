package com.jarvis.assistant.voice

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Clock
import java.util.concurrent.atomic.AtomicBoolean

enum class ProactiveFollowUpState {
    STANDBY,
    PROACTIVE_SPEAKING,
    PROACTIVE_FOLLOWUP_LISTENING,
    ACTIVE_CONVERSATION
}

enum class ProactiveMicLaunchPath {
    PATH_A_ARMED_STANDBY,
    PATH_B_FLOATING_OVERLAY,
    PATH_C_NOTIFICATION_TAP
}

data class ProactiveFollowUpSnapshot(
    val state: ProactiveFollowUpState = ProactiveFollowUpState.STANDBY,
    val activePath: ProactiveMicLaunchPath? = null,
    val remainingSeconds: Int = 0,
    val windowEndsAtMs: Long = 0L,
    val lastStopReason: String = "",
    val overlayShown: Boolean = false,
    val notificationPosted: Boolean = false
)

/**
 * Android 15–17 Legal 3-Path 10-Second Proactive Auto-Mic Controller (Wave 2):
 *
 * - **Path A (Armed Standby / Foreground / Active Live FGS):** After proactive TTS drains + `120ms`
 *   HW echo tail (`0ms` on earbuds), opens the 10-second listening window automatically. If user
 *   interrupts during `PROACTIVE_SPEAKING`, `<120ms` adaptive barge-in jumps straight to
 *   `ACTIVE_CONVERSATION`.
 * - **Path B (Floating Overlay `SYSTEM_ALERT_WINDOW`):** Shows Warm Cotton & Terracotta floating
 *   pulse ring with 1-tap `Continue` (opens active live listening mic) and `Stop`.
 * - **Path C (Cold Background Notification Fallback):** ZERO illegal background
 *   `startForeground(MICROPHONE)` calls. Posts `"Reply to JARVIS"` notification launching
 *   [MainActivity] directly into the live listening microphone.
 * - **Acoustic Noise Shield:** Steady room/fan noise (`spectralFlatness >= 0.65f`) NEVER refreshes
 *   or promotes the 10-second window; expires cleanly at `10.0s` (`audioStreamEnd` + mic release).
 */
object ProactiveFollowUpMicController {

    const val PROACTIVE_WINDOW_MS = 10_000L
    const val MAX_EXTENDED_WINDOW_MS = 30_000L
    const val ECHO_SETTLE_TAIL_MS = 250L
    const val CHANNEL_ID = "jarvis_proactive_reply_v2"
    const val NOTIFICATION_ID = 4720
    const val EXTRA_OPEN_DIRECT_LIVE_MIC = "jarvis_open_direct_live_mic_v7"
    const val EXTRA_PROACTIVE_OPENER_CONTEXT = "jarvis_proactive_opener_context_v7"

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()

    private val _snapshot = MutableStateFlow(ProactiveFollowUpSnapshot())
    val snapshot: StateFlow<ProactiveFollowUpSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var preemptionMonitor: CallAndFocusPreemptionMonitor? = null

    @Volatile
    private var watchdogJob: Job? = null

    @Volatile
    private var onExpireOrCancelCallback: ((reason: String) -> Unit)? = null

    @Volatile
    private var onPromoteToActiveCallback: (() -> Unit)? = null

    @Volatile
    private var onCapturedUtteranceCallback: ((utterance: String) -> Unit)? = null

    @Volatile
    private var onReleaseWakeWordCallback: (() -> Unit)? = null

    @Volatile
    private var onReleaseWakeWordAsyncCallback: ((onReleased: () -> Unit) -> Unit)? = null

    @Volatile
    private var onRearmWakeWordCallback: (() -> Unit)? = null

    @Volatile
    private var pendingRearmJob: Job? = null

    private val wakeWordReleasedForProactive = AtomicBoolean(false)

    const val WAKE_WORD_HANDOFF_TIMEOUT_MS = 1_500L
    const val WAKE_WORD_MIC_SETTLE_DELAY_MS = 200L
    const val WAKE_WORD_REARM_GRACE_MS = 1_800L

    fun setWakeWordArbiterHooks(
        onReleaseWakeWord: (() -> Unit)?,
        onRearmWakeWord: (() -> Unit)?
    ) {
        onReleaseWakeWordCallback = onReleaseWakeWord
        onReleaseWakeWordAsyncCallback = null
        onRearmWakeWordCallback = onRearmWakeWord
    }

    /**
     * Installs non-blocking wake-word arbiter hooks where [onReleaseWakeWordAsync] signals
     * completion once the wake-word worker exits and releases its `AudioRecord`.
     */
    fun setWakeWordArbiterHooks(
        onReleaseWakeWord: (() -> Unit)?,
        onRearmWakeWord: (() -> Unit)?,
        onReleaseWakeWordAsync: ((onReleased: () -> Unit) -> Unit)?
    ) {
        onReleaseWakeWordCallback = onReleaseWakeWord
        onReleaseWakeWordAsyncCallback = onReleaseWakeWordAsync
        onRearmWakeWordCallback = onRearmWakeWord
    }

    /**
     * Releases wake-word mic using a **fresh per-handoff CompletableDeferred** off the main thread
     * with a bounded timeout (default `1500ms`), followed by a `200ms` hardware settle delay.
     * Never reuses a previously completed deferred across subsequent sessions.
     */
    suspend fun releaseWakeWordAndAwait(
        timeoutMs: Long = WAKE_WORD_HANDOFF_TIMEOUT_MS,
        settleDelayMs: Long = WAKE_WORD_MIC_SETTLE_DELAY_MS
    ): Boolean = kotlinx.coroutines.withContext(Dispatchers.IO) {
        pendingRearmJob?.cancel()
        pendingRearmJob = null
        val asyncHook = onReleaseWakeWordAsyncCallback
        val syncHook = onReleaseWakeWordCallback
        if (asyncHook == null && syncHook == null) {
            return@withContext true
        }
        val handoffDeferred = kotlinx.coroutines.CompletableDeferred<Unit>()
        wakeWordReleasedForProactive.set(true)
        val completed = kotlinx.coroutines.withTimeoutOrNull(timeoutMs.coerceAtLeast(100L)) {
            if (asyncHook != null) {
                runCatching {
                    asyncHook.invoke {
                        if (!handoffDeferred.isCompleted) {
                            handoffDeferred.complete(Unit)
                        }
                    }
                }.onFailure {
                    if (!handoffDeferred.isCompleted) {
                        handoffDeferred.complete(Unit)
                    }
                }
            } else {
                runCatching { syncHook?.invoke() }
                if (!handoffDeferred.isCompleted) {
                    handoffDeferred.complete(Unit)
                }
            }
            handoffDeferred.await()
            true
        } ?: false
        if (settleDelayMs > 0L) {
            delay(settleDelayMs)
        }
        completed
    }

    /**
     * Re-arms wake-word standby after a post-playback grace window (`1500–2000ms`, default `1800ms`)
     * so speaker tail echo cannot self-retrigger the wake-word.
     */
    fun scheduleWakeWordRearmAfterPlayback(delayMs: Long = WAKE_WORD_REARM_GRACE_MS) {
        pendingRearmJob?.cancel()
        pendingRearmJob = scope.launch {
            delay(delayMs.coerceIn(1_500L, 2_000L))
            rearmWakeWordIfReleased()
        }
    }

    private fun rearmWakeWordIfReleased() {
        if (wakeWordReleasedForProactive.compareAndSet(true, false)) {
            runCatching { onRearmWakeWordCallback?.invoke() }
        }
    }

    @Volatile
    private var windowOpenedAtMs: Long = 0L

    @Volatile
    private var windowDurationMs: Long = PROACTIVE_WINDOW_MS

    private var sustainedFollowUpSpeechMs: Long = 0L
    private val speechPromoted = AtomicBoolean(false)

    /**
     * Marks entry into `PROACTIVE_SPEAKING` as JARVIS starts speaking a proactive check-in.
     */
    fun onProactiveSpeechStarted() {
        synchronized(lock) {
            watchdogJob?.cancel()
            watchdogJob = null
            speechPromoted.set(false)
            sustainedFollowUpSpeechMs = 0L
            _snapshot.value = ProactiveFollowUpSnapshot(
                state = ProactiveFollowUpState.PROACTIVE_SPEAKING,
                activePath = null,
                remainingSeconds = 0,
                windowEndsAtMs = 0L,
                lastStopReason = ""
            )
        }
    }

    /**
     * If user interrupts while JARVIS is speaking in `PROACTIVE_SPEAKING`, jumps immediately
     * to `ACTIVE_CONVERSATION` (`<120ms` barge-in handoff) without waiting for the 10s window.
     */
    fun onBargeInDuringProactiveSpeaking(
        onPromotedToActive: (() -> Unit)? = null
    ): Boolean {
        synchronized(lock) {
            if (_snapshot.value.state != ProactiveFollowUpState.PROACTIVE_SPEAKING) {
                return false
            }
            watchdogJob?.cancel()
            watchdogJob = null
            speechPromoted.set(true)
            ProactivePulseOverlayManager.dismiss()
            _snapshot.value = _snapshot.value.copy(
                state = ProactiveFollowUpState.ACTIVE_CONVERSATION,
                remainingSeconds = 0,
                windowEndsAtMs = 0L,
                overlayShown = false,
                lastStopReason = "proactive_barge_in_promoted"
            )
        }
        onPromotedToActive?.invoke()
        onPromoteToActiveCallback?.invoke()
        return true
    }

    /**
     * Executes Android 15–17 legal 3-Path routing after proactive audio has drained and settled
     * (`120ms` HW echo tail on speaker / `0ms` on earbuds).
     */
    fun handleProactiveCheckInCompleted(
        context: Context,
        spokenText: String,
        isAppInForeground: Boolean,
        isDeviceLocked: Boolean,
        isLiveFgsAlreadyRunning: Boolean = JarvisLiveForegroundService.liveVoiceSessionActive,
        canDrawOverlaysOverride: Boolean? = null,
        windowMs: Long = PROACTIVE_WINDOW_MS,
        openMicSession: (() -> Unit)? = null,
        onPromoteToActive: (() -> Unit)? = null,
        onExpireOrCancel: ((reason: String) -> Unit)? = null,
        onCapturedUtterance: ((utterance: String) -> Unit)? = null,
        hasRecordAudioPermissionOverride: Boolean? = null
    ): ProactiveFollowUpSnapshot {
        onCapturedUtterance?.let { onCapturedUtteranceCallback = it }
        val appCtx = context.applicationContext
        val canOverlay = canDrawOverlaysOverride ?: ProactivePulseOverlayManager.canShowOverlay(appCtx)
        val preemption = ensurePreemptionMonitor(appCtx)

        if (preemption.isPreemptedNow()) {
            cancelAndReturnToStandby(appCtx, reason = "preempted_by_active_call_or_focus")
            return _snapshot.value
        }

        // If user already barged in while PROACTIVE_SPEAKING was running, stay in ACTIVE_CONVERSATION
        synchronized(lock) {
            if (_snapshot.value.state == ProactiveFollowUpState.ACTIVE_CONVERSATION) {
                return _snapshot.value
            }
        }

        val micPermGranted = hasRecordAudioPermissionOverride ?: true
        val canAutoOpenLegalMic = micPermGranted && (
            BackgroundSurvivalLocks.shouldAutoOpenBackgroundMic(
                isAppInForeground = isAppInForeground,
                isDeviceLocked = isDeviceLocked
            ) || (isLiveFgsAlreadyRunning && !isDeviceLocked)
        )

        return when {
            canAutoOpenLegalMic -> {
                // Path A: App foreground & unlocked OR active Live FGS -> release wake word, legal auto-open + 10s watchdog
                start10sListeningWindowInternal(
                    appCtx = appCtx,
                    path = ProactiveMicLaunchPath.PATH_A_ARMED_STANDBY,
                    spokenText = spokenText,
                    showOverlay = canOverlay && !isAppInForeground,
                    canDrawOverlaysOverride = canDrawOverlaysOverride,
                    postReplyNotification = false,
                    windowMs = windowMs,
                    openMicSession = openMicSession,
                    onPromoteToActive = onPromoteToActive,
                    onExpireOrCancel = onExpireOrCancel
                )
            }
            canOverlay && !isDeviceLocked -> {
                // Path B: Backgrounded with SYSTEM_ALERT_WINDOW -> subtle Warm Cotton/Terracotta pulse ring
                // with Continue (launches MainActivity directly into active mic) + Stop. Zero illegal BG FGS!
                val notifPosted = postReplyToJarvisNotification(appCtx, spokenText)
                start10sListeningWindowInternal(
                    appCtx = appCtx,
                    path = ProactiveMicLaunchPath.PATH_B_FLOATING_OVERLAY,
                    spokenText = spokenText,
                    showOverlay = true,
                    canDrawOverlaysOverride = canDrawOverlaysOverride,
                    postReplyNotification = notifPosted,
                    windowMs = windowMs,
                    openMicSession = null,
                    onPromoteToActive = onPromoteToActive,
                    onExpireOrCancel = onExpireOrCancel
                )
            }
            else -> {
                // Path C: Android stopped BG service & no overlay -> ZERO illegal startForeground(MICROPHONE);
                // post high-priority "Reply to JARVIS" notification launching MainActivity directly into live mic.
                val posted = postReplyToJarvisNotification(appCtx, spokenText)
                ProactivePulseOverlayManager.dismiss()
                synchronized(lock) {
                    watchdogJob?.cancel()
                    watchdogJob = null
                    val next = ProactiveFollowUpSnapshot(
                        state = ProactiveFollowUpState.STANDBY,
                        activePath = ProactiveMicLaunchPath.PATH_C_NOTIFICATION_TAP,
                        remainingSeconds = 0,
                        windowEndsAtMs = 0L,
                        lastStopReason = "DEFERRED_OS_BG_LIMIT",
                        overlayShown = false,
                        notificationPosted = posted
                    )
                    _snapshot.value = next
                    next
                }
            }
        }
    }

    fun currentAutoMicDiagnosticState(): String {
        val snap = _snapshot.value
        return when {
            snap.state == ProactiveFollowUpState.PROACTIVE_FOLLOWUP_LISTENING -> "AutoMic=LISTENING (${snap.remainingSeconds}s)"
            snap.lastStopReason == "DEFERRED_OS_BG_LIMIT" -> "AutoMic=DEFERRED_OS_BG_LIMIT"
            else -> "AutoMic=IDLE"
        }
    }

    private fun start10sListeningWindowInternal(
        appCtx: Context,
        path: ProactiveMicLaunchPath,
        spokenText: String,
        showOverlay: Boolean,
        canDrawOverlaysOverride: Boolean?,
        postReplyNotification: Boolean,
        windowMs: Long,
        openMicSession: (() -> Unit)?,
        onPromoteToActive: (() -> Unit)?,
        onExpireOrCancel: ((reason: String) -> Unit)?
    ): ProactiveFollowUpSnapshot {
        val now = nowMs()
        val safeWindow = windowMs.coerceIn(1_000L, 15_000L)
        windowOpenedAtMs = now
        windowDurationMs = safeWindow
        speechPromoted.set(false)
        sustainedFollowUpSpeechMs = 0L
        onPromoteToActiveCallback = onPromoteToActive
        onExpireOrCancelCallback = onExpireOrCancel

        val preemption = ensurePreemptionMonitor(appCtx)
        preemption.start(
            onPreempted = { reason ->
                cancelAndReturnToStandby(appCtx, reason = "preempted:$reason")
            }
        )

        val overlayVisible = if (showOverlay) {
            ProactivePulseOverlayManager.show(
                context = appCtx,
                remainingSeconds = ((safeWindow + 999L) / 1000L).toInt().coerceIn(1, 10),
                permissionOverride = canDrawOverlaysOverride,
                onContinue = {
                    promoteToActiveConversation(appCtx, spokenText = spokenText)
                },
                onStop = {
                    cancelAndReturnToStandby(appCtx, reason = "overlay_stop_tapped")
                }
            )
        } else {
            ProactivePulseOverlayManager.dismiss()
            false
        }

        val next = ProactiveFollowUpSnapshot(
            state = ProactiveFollowUpState.PROACTIVE_FOLLOWUP_LISTENING,
            activePath = path,
            remainingSeconds = ((safeWindow + 999L) / 1000L).toInt().coerceIn(1, 10),
            windowEndsAtMs = now + safeWindow,
            lastStopReason = "",
            overlayShown = overlayVisible,
            notificationPosted = postReplyNotification
        )
        _snapshot.value = next

        if (openMicSession != null) {
            if (wakeWordReleasedForProactive.compareAndSet(false, true)) {
                runCatching { onReleaseWakeWordCallback?.invoke() }
            }
            try {
                openMicSession.invoke()
            } catch (ex: SecurityException) {
                rearmWakeWordIfReleased()
                handleMicCaptureFailureFallback(appCtx, spokenText, reason = "security_exception:${ex.javaClass.simpleName}")
                return _snapshot.value
            } catch (ex: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    ex is android.app.ForegroundServiceStartNotAllowedException
                ) {
                    rearmWakeWordIfReleased()
                    handleMicCaptureFailureFallback(appCtx, spokenText, reason = "fgs_start_not_allowed")
                    return _snapshot.value
                }
                rearmWakeWordIfReleased()
                handleMicCaptureFailureFallback(appCtx, spokenText, reason = "mic_open_error:${ex.javaClass.simpleName}")
                return _snapshot.value
            }
        }
        startWatchdogJob(appCtx, safeWindow)
        return next
    }

    private fun startWatchdogJob(appCtx: Context, totalWindowMs: Long) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            while (isActive) {
                val curState = _snapshot.value.state
                if (curState != ProactiveFollowUpState.PROACTIVE_FOLLOWUP_LISTENING || speechPromoted.get()) {
                    return@launch
                }
                val elapsed = nowMs() - windowOpenedAtMs
                val remainingMs = totalWindowMs - elapsed
                if (remainingMs <= 0L) {
                    expireFollowUpWindowInternal(appCtx, reason = "proactive_10s_silence_timeout")
                    return@launch
                }
                val remSec = ((remainingMs + 999L) / 1000L).toInt().coerceIn(1, 10)
                if (_snapshot.value.remainingSeconds != remSec) {
                    _snapshot.value = _snapshot.value.copy(remainingSeconds = remSec)
                    if (_snapshot.value.overlayShown) {
                        ProactivePulseOverlayManager.updateCountdown(remSec)
                    }
                }
                delay(minOf(250L, remainingMs.coerceAtLeast(25L)))
            }
        }
    }

    /**
     * Acoustic Noise Shield evaluated per 20ms frame during [ProactiveFollowUpState.PROACTIVE_FOLLOWUP_LISTENING]:
     * - Steady fan / ambient room noise (`spectralFlatness >= 0.65f` or weak RMS) NEVER refreshes or
     *   promotes the 10s window.
     * - Sustained real tonal human speech (`>= 130ms`) promotes straight to `ACTIVE_CONVERSATION`.
     */
    fun evaluateFollowUpSpeechFrame(
        rms: Float,
        spectralFlatness: Float,
        adaptiveNoiseFloorRms: Float,
        frameDurationMs: Long = 20L
    ): Boolean {
        val current = _snapshot.value
        if (current.state != ProactiveFollowUpState.PROACTIVE_FOLLOWUP_LISTENING) {
            return false
        }
        val speechConfidence = (1f - spectralFlatness.coerceIn(0f, 1f)).coerceIn(0f, 1f)
        val threshold = maxOf(adaptiveNoiseFloorRms * 1.55f, adaptiveNoiseFloorRms + 0.045f)
        val isRealVoice = speechConfidence >= AdaptiveBargeInDetector.MIN_TONAL_SPEECH_CONFIDENCE &&
            rms >= threshold

        synchronized(lock) {
            if (isRealVoice) {
                sustainedFollowUpSpeechMs += frameDurationMs.coerceAtLeast(10L)
                if (sustainedFollowUpSpeechMs >= AdaptiveBargeInDetector.BARGE_IN_MIN_SUSTAINED_SPEECH_MS &&
                    speechPromoted.compareAndSet(false, true)
                ) {
                    watchdogJob?.cancel()
                    watchdogJob = null
                    ProactivePulseOverlayManager.dismiss()
                    _snapshot.value = _snapshot.value.copy(
                        state = ProactiveFollowUpState.ACTIVE_CONVERSATION,
                        remainingSeconds = 0,
                        windowEndsAtMs = 0L,
                        overlayShown = false,
                        lastStopReason = "user_speech_promoted"
                    )
                    onPromoteToActiveCallback?.invoke()
                    return true
                }
            } else {
                // Steady fan/traffic/noise MUST NOT extend or promote the 10s window
                sustainedFollowUpSpeechMs = 0L
            }
        }
        return false
    }

    /**
     * Deterministic clock/watchdog tick check usable both in production and in Robolectric tests.
     */
    fun checkWatchdogTick(context: Context): Boolean {
        val snap = _snapshot.value
        if (snap.state != ProactiveFollowUpState.PROACTIVE_FOLLOWUP_LISTENING || speechPromoted.get()) {
            return false
        }
        if ((nowMs() - windowOpenedAtMs) >= windowDurationMs) {
            expireFollowUpWindowInternal(context.applicationContext, reason = "proactive_10s_silence_timeout")
            return true
        }
        return false
    }

    fun promoteToActiveConversation(context: Context, spokenText: String = "") {
        val appCtx = context.applicationContext
        val pathBefore = _snapshot.value.activePath
        synchronized(lock) {
            watchdogJob?.cancel()
            watchdogJob = null
            speechPromoted.set(true)
            ProactivePulseOverlayManager.dismiss()
            clearReplyNotification(appCtx)
            _snapshot.value = _snapshot.value.copy(
                state = ProactiveFollowUpState.ACTIVE_CONVERSATION,
                remainingSeconds = 0,
                windowEndsAtMs = 0L,
                overlayShown = false,
                notificationPosted = false,
                lastStopReason = "user_continued_conversation"
            )
        }
        if (pathBefore == ProactiveMicLaunchPath.PATH_B_FLOATING_OVERLAY ||
            pathBefore == ProactiveMicLaunchPath.PATH_C_NOTIFICATION_TAP
        ) {
            val intent = buildDirectMicLaunchIntent(appCtx, spokenText)
            runCatching { appCtx.startActivity(intent) }
        }
        onPromoteToActiveCallback?.invoke()
    }

    fun cancelAndReturnToStandby(context: Context? = null, reason: String = "manual_stop") {
        val appCtx = context?.applicationContext
        val expiryCb = onExpireOrCancelCallback
        synchronized(lock) {
            watchdogJob?.cancel()
            watchdogJob = null
            speechPromoted.set(false)
            sustainedFollowUpSpeechMs = 0L
            ProactivePulseOverlayManager.dismiss()
            preemptionMonitor?.stop()
            if (appCtx != null) {
                clearReplyNotification(appCtx)
            }
            _snapshot.value = ProactiveFollowUpSnapshot(
                state = ProactiveFollowUpState.STANDBY,
                activePath = null,
                remainingSeconds = 0,
                windowEndsAtMs = 0L,
                lastStopReason = reason,
                overlayShown = false,
                notificationPosted = false
            )
        }
        expiryCb?.invoke(reason)
        rearmWakeWordIfReleased()
    }

    private fun expireFollowUpWindowInternal(appCtx: Context, reason: String) {
        val expiryCb: ((String) -> Unit)?
        synchronized(lock) {
            if (_snapshot.value.state != ProactiveFollowUpState.PROACTIVE_FOLLOWUP_LISTENING) return
            watchdogJob?.cancel()
            watchdogJob = null
            speechPromoted.set(false)
            sustainedFollowUpSpeechMs = 0L
            ProactivePulseOverlayManager.dismiss()
            preemptionMonitor?.stop()
            _snapshot.value = ProactiveFollowUpSnapshot(
                state = ProactiveFollowUpState.STANDBY,
                activePath = null,
                remainingSeconds = 0,
                windowEndsAtMs = 0L,
                lastStopReason = reason,
                overlayShown = false,
                notificationPosted = false
            )
            expiryCb = onExpireOrCancelCallback
        }
        expiryCb?.invoke(reason)
        rearmWakeWordIfReleased()
    }

    fun buildDirectMicLaunchIntent(context: Context, spokenText: String = ""): Intent {
        return Intent(context.applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_DIRECT_LIVE_MIC, true)
            if (spokenText.isNotBlank()) {
                putExtra(EXTRA_PROACTIVE_OPENER_CONTEXT, spokenText.take(240))
            }
        }
    }

    fun postReplyToJarvisNotification(context: Context, spokenText: String): Boolean {
        val appCtx = context.applicationContext
        val nm = runCatching {
            appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        }.getOrNull() ?: return false

        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "JARVIS Proactive Reply",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Tap Reply to JARVIS to open the live listening microphone"
                }
                nm.createNotificationChannel(channel)
            }
            val launchIntent = buildDirectMicLaunchIntent(appCtx, spokenText)
            val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pending = PendingIntent.getActivity(appCtx, NOTIFICATION_ID, launchIntent, pendingFlags)

            val preview = spokenText.trim().ifBlank { "Tap to speak with JARVIS" }.take(140)
            val builder = NotificationCompat.Builder(appCtx, CHANNEL_ID)
                .setContentTitle("J.A.R.V.I.S.")
                .setContentText(preview)
                .setStyle(NotificationCompat.BigTextStyle().bigText(preview))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setContentIntent(pending)
                .addAction(
                    android.R.drawable.ic_btn_speak_now,
                    "Reply to JARVIS",
                    pending
                )
            val notification = com.jarvis.assistant.ui.JarvisNotificationBranding.apply(appCtx, builder).build()

            nm.notify(NOTIFICATION_ID, notification)
            true
        }.onFailure { err ->
            JarvisPipelineDiagnostics.recordError("ProactiveFollowUpMic", "Notification post failed", err)
        }.getOrDefault(false)
    }

    fun clearReplyNotification(context: Context) {
        runCatching {
            val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(NOTIFICATION_ID)
        }
    }

    fun simulateCallPreemptionForTesting(context: Context, reason: String = "incoming_call") {
        ensurePreemptionMonitor(context.applicationContext).simulatePreemptionForTesting(reason)
    }

    private fun ensurePreemptionMonitor(appCtx: Context): CallAndFocusPreemptionMonitor {
        val existing = preemptionMonitor
        if (existing != null) return existing
        return synchronized(lock) {
            preemptionMonitor ?: CallAndFocusPreemptionMonitor(appCtx).also { preemptionMonitor = it }
        }
    }

    /**
     * Extends the active proactive follow-up listening window when the user starts speaking
     * near the `10.0s` deadline, capped strictly at [MAX_EXTENDED_WINDOW_MS] (`30.0s`).
     */
    fun extendListeningWindowForSpeech(extraMs: Long = 5_000L): Boolean {
        synchronized(lock) {
            if (_snapshot.value.state != ProactiveFollowUpState.PROACTIVE_FOLLOWUP_LISTENING) {
                return false
            }
            val nextDur = (windowDurationMs + extraMs.coerceAtLeast(1_000L)).coerceAtMost(MAX_EXTENDED_WINDOW_MS)
            if (nextDur == windowDurationMs) return false
            windowDurationMs = nextDur
            val newEnd = windowOpenedAtMs + windowDurationMs
            val remSec = (((newEnd - nowMs()).coerceAtLeast(0L) + 999L) / 1000L).toInt().coerceIn(1, 30)
            _snapshot.value = _snapshot.value.copy(
                remainingSeconds = remSec,
                windowEndsAtMs = newEnd
            )
        }
        JarvisPipelineDiagnostics.updateLastTurn {
            it.copy(proactiveAutoMicSpeechExtensions = it.proactiveAutoMicSpeechExtensions + 1L)
        }
        return true
    }

    /**
     * Delivers a captured user utterance from the `10.0s` proactive mic directly to the
     * unified confirmation arbiter / command router end-to-end.
     */
    fun deliverCapturedUtterance(utterance: String) {
        val clean = utterance.trim()
        if (clean.isEmpty()) return
        onCapturedUtteranceCallback?.invoke(clean)
    }

    /**
     * Fails gracefully to a `FLAG_IMMUTABLE` actionable notification if the OS throws
     * `SecurityException` or yields `500ms` of all-zero silent PCM during background capture.
     */
    fun handleMicCaptureFailureFallback(
        context: Context,
        spokenText: String,
        reason: String = "silent_pcm_or_security_exception"
    ): Boolean {
        val posted = postReplyToJarvisNotification(context.applicationContext, spokenText)
        synchronized(lock) {
            watchdogJob?.cancel()
            watchdogJob = null
            _snapshot.value = ProactiveFollowUpSnapshot(
                state = ProactiveFollowUpState.STANDBY,
                activePath = ProactiveMicLaunchPath.PATH_C_NOTIFICATION_TAP,
                remainingSeconds = 0,
                windowEndsAtMs = 0L,
                lastStopReason = "fallback:$reason",
                overlayShown = false,
                notificationPosted = posted
            )
        }
        return posted
    }

    fun clearForTesting(context: Context? = null) {
        clockOverrideForTesting = null
        watchdogJob?.cancel()
        watchdogJob = null
        pendingRearmJob?.cancel()
        pendingRearmJob = null
        onReleaseWakeWordCallback = null
        onReleaseWakeWordAsyncCallback = null
        onRearmWakeWordCallback = null
        wakeWordReleasedForProactive.set(false)
        onExpireOrCancelCallback = null
        onPromoteToActiveCallback = null
        onCapturedUtteranceCallback = null
        speechPromoted.set(false)
        sustainedFollowUpSpeechMs = 0L
        windowOpenedAtMs = 0L
        windowDurationMs = PROACTIVE_WINDOW_MS
        preemptionMonitor?.stop()
        ProactivePulseOverlayManager.clearForTesting()
        context?.let { clearReplyNotification(it) }
        _snapshot.value = ProactiveFollowUpSnapshot()
    }
}
