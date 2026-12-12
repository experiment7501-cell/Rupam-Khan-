package com.jarvis.assistant.autoreply

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID

/**
 * Short-lived Android 14-16 compliant `mediaPlayback` Foreground Service for speaking proactive
 * commitment reminders cleanly in the background/screen-off.
 *
 * Hard Guarantees:
 * - Strictly bounded 20-second `PARTIAL_WAKE_LOCK`, ALWAYS released in `finally`.
 * - `AudioFocusRequest` (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`, `USAGE_ASSISTANT`, `CONTENT_TYPE_SPEECH`)
 *   ALWAYS abandoned in `finally`.
 * - `TextToSpeech` ALWAYS stopped & shut down in `finally`.
 * - Explicit `ForegroundServiceStartNotAllowedException` fallback in `startForCommitment` / `startCatchUp`
 *   that posts an actionable notification instead of crashing.
 */
class CommitmentReminderPlaybackService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activePlaybackJob: Job? = null

    @Volatile
    private var activeFollowUpId: String? = null

    @Volatile
    private var activeTts: TextToSpeech? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_PLAY_SINGLE
        if (action == ACTION_STOP) {
            val stopTargetId = intent?.getStringExtra(CommitmentReminderScheduler.EXTRA_FOLLOW_UP_ID)
            if (stopTargetId.isNullOrBlank() || stopTargetId == activeFollowUpId) {
                stopPlaybackAndSelf()
            }
            return START_NOT_STICKY
        }

        // Immediately enter foreground with mediaPlayback type so API 35-37 FGS start SLA never times out
        enterForegroundSafely("Preparing follow-up reminder...")

        when (action) {
            ACTION_PLAY_CATCH_UP -> {
                val ids = intent?.getStringArrayListExtra(CommitmentReminderScheduler.EXTRA_CATCH_UP_IDS)
                    ?.filter { it.isNotBlank() }
                    .orEmpty()
                if (ids.isEmpty()) {
                    stopPlaybackAndSelf()
                    return START_NOT_STICKY
                }
                activePlaybackJob?.cancel()
                activePlaybackJob = serviceScope.launch {
                    try {
                        executeCatchUpPlayback(ids)
                    } finally {
                        stopPlaybackAndSelf()
                    }
                }
            }

            else -> {
                val followUpId = intent?.getStringExtra(CommitmentReminderScheduler.EXTRA_FOLLOW_UP_ID)
                    ?.trim()
                    .orEmpty()
                val isTestReminder = intent?.getBooleanExtra(CommitmentReminderScheduler.EXTRA_IS_TEST_REMINDER, false)
                    ?: false
                if (followUpId.isEmpty()) {
                    stopPlaybackAndSelf()
                    return START_NOT_STICKY
                }
                activeFollowUpId = followUpId
                activePlaybackJob?.cancel()
                activePlaybackJob = serviceScope.launch {
                    try {
                        executeSinglePlayback(followUpId, isTestReminder)
                    } finally {
                        stopPlaybackAndSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun enterForegroundSafely(subtitle: String) {
        val notif = CommitmentReminderNotificationHelper.buildFgsNotification(this, subtitle)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                startForeground(
                    CommitmentReminderNotificationHelper.FGS_NOTIFICATION_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            }.onFailure {
                runCatching {
                    startForeground(CommitmentReminderNotificationHelper.FGS_NOTIFICATION_ID, notif)
                }
            }
        } else {
            runCatching {
                startForeground(CommitmentReminderNotificationHelper.FGS_NOTIFICATION_ID, notif)
            }
        }
    }

    private suspend fun executeSinglePlayback(followUpId: String, isTestReminder: Boolean) {
        val db = JarvisAutonomousDatabase.getInstance(applicationContext)
        val followUp = db.getPendingFollowUpById(followUpId) ?: return
        if (!followUp.isActive) return

        val nowMs = System.currentTimeMillis()
        val triggerAt = followUp.triggerAtMillis
        // Stale (>2h) reminders never fire audibly — silently hand off as OVERDUE to Phase 4
        if (!isTestReminder && triggerAt != null &&
            nowMs - triggerAt > CommitmentReminderScheduler.STALE_OVERDUE_THRESHOLD_MS
        ) {
            db.updateCommitmentStatus(followUp.id, CommitmentReminderStatus.OVERDUE)
            return
        }

        val config = UserConfigRepository.getInstance(applicationContext).currentConfig
        if (!isTestReminder && !config.proactiveVoiceRemindersEnabled) {
            return
        }

        val env = CommitmentSpeechArbiter.captureEnvironment(applicationContext, config, nowMs)
        val decision = CommitmentSpeechArbiter.evaluateSingleReminder(
            followUp = followUp,
            env = env,
            userTitle = config.formattedUserTitle,
            context = applicationContext,
            isTestReminder = isTestReminder
        )

        when (decision) {
            is SpeechArbiterDecision.Defer -> {
                CommitmentReminderNotificationHelper.postCommitmentNotification(
                    context = applicationContext,
                    followUp = followUp,
                    statusNote = "Voice deferred (${decision.reason.replace('_', ' ')}) · Retrying in 5m",
                    redactLockscreen = decision.redactNotification,
                    silent = true
                )
                CommitmentReminderScheduler.scheduleDeferredRetry(
                    context = applicationContext,
                    followUpId = followUp.id,
                    delayMs = decision.retryAfterMs,
                    nowMs = nowMs
                )
            }

            is SpeechArbiterDecision.SilentNotificationOnly -> {
                CommitmentReminderNotificationHelper.postCommitmentNotification(
                    context = applicationContext,
                    followUp = followUp,
                    statusNote = "Silent delivery (${decision.reason.replace('_', ' ')})",
                    redactLockscreen = decision.redactNotification,
                    silent = true
                )
                db.updateCommitmentStatus(followUp.id, CommitmentReminderStatus.SPOKEN)
            }

            is SpeechArbiterDecision.SpeakPrivacySafe -> {
                CommitmentReminderNotificationHelper.postCommitmentNotification(
                    context = applicationContext,
                    followUp = followUp,
                    statusNote = "Privacy-safe lockscreen alert",
                    redactLockscreen = true,
                    silent = false
                )
                speakWithBoundedResources(decision.spokenText)
                db.updateCommitmentStatus(followUp.id, CommitmentReminderStatus.SPOKEN)
            }

            is SpeechArbiterDecision.SpeakFull -> {
                CommitmentReminderNotificationHelper.postCommitmentNotification(
                    context = applicationContext,
                    followUp = followUp,
                    statusNote = if (isTestReminder) "5-Second Test Voice Reminder" else "",
                    redactLockscreen = decision.redactNotification,
                    silent = false
                )
                speakWithBoundedResources(decision.spokenText)
                if (isTestReminder) {
                    db.resolveCommitment(followUp.id)
                } else {
                    db.updateCommitmentStatus(followUp.id, CommitmentReminderStatus.SPOKEN)
                }
            }
        }
    }

    private suspend fun executeCatchUpPlayback(followUpIds: List<String>) {
        val db = JarvisAutonomousDatabase.getInstance(applicationContext)
        val nowMs = System.currentTimeMillis()
        val config = UserConfigRepository.getInstance(applicationContext).currentConfig
        val items = followUpIds.mapNotNull { db.getPendingFollowUpById(it) }.filter { it.isActive }
        if (items.isEmpty()) return

        val env = CommitmentSpeechArbiter.captureEnvironment(applicationContext, config, nowMs)
        val redactForPrivacy = env.hideReplyTextOnLockscreen && env.isDeviceLocked && !env.isPrivateHeadsetConnected
        val evaluation = CommitmentSpeechArbiter.evaluateCatchUp(
            items = items,
            nowMs = nowMs,
            userTitle = config.formattedUserTitle,
            redactForPrivacy = redactForPrivacy,
            context = applicationContext
        )

        for (stale in evaluation.staleToMarkOverdue) {
            db.updateCommitmentStatus(stale.id, CommitmentReminderStatus.OVERDUE)
        }

        when (val action = evaluation.action) {
            CatchUpAction.None -> return
            is CatchUpAction.SpeakSingle -> {
                executeSinglePlayback(action.item.id, isTestReminder = false)
            }
            is CatchUpAction.SpeakConsolidatedSummary -> {
                val sampleDecision = CommitmentSpeechArbiter.evaluateSingleReminder(
                    followUp = action.items.first(),
                    env = env,
                    userTitle = config.formattedUserTitle,
                    context = applicationContext
                )
                when (sampleDecision) {
                    is SpeechArbiterDecision.Defer -> {
                        CommitmentReminderNotificationHelper.postConsolidatedCatchUpNotification(
                            context = applicationContext,
                            items = action.items,
                            redactLockscreen = sampleDecision.redactNotification,
                            silent = true
                        )
                        for (item in action.items) {
                            CommitmentReminderScheduler.scheduleDeferredRetry(
                                context = applicationContext,
                                followUpId = item.id,
                                delayMs = sampleDecision.retryAfterMs,
                                nowMs = nowMs
                            )
                        }
                    }

                    is SpeechArbiterDecision.SilentNotificationOnly -> {
                        CommitmentReminderNotificationHelper.postConsolidatedCatchUpNotification(
                            context = applicationContext,
                            items = action.items,
                            redactLockscreen = sampleDecision.redactNotification,
                            silent = true
                        )
                        for (item in action.items) {
                            db.updateCommitmentStatus(item.id, CommitmentReminderStatus.SPOKEN)
                        }
                    }

                    is SpeechArbiterDecision.SpeakPrivacySafe,
                    is SpeechArbiterDecision.SpeakFull -> {
                        CommitmentReminderNotificationHelper.postConsolidatedCatchUpNotification(
                            context = applicationContext,
                            items = action.items,
                            redactLockscreen = redactForPrivacy,
                            silent = false
                        )
                        speakWithBoundedResources(action.spokenSummary)
                        for (item in action.items) {
                            db.updateCommitmentStatus(item.id, CommitmentReminderStatus.SPOKEN)
                        }
                    }
                }
            }
        }
    }

    /**
     * Speaks [spokenText] under a strictly bounded 20s `PARTIAL_WAKE_LOCK` and transient ducking
     * `AudioFocusRequest` (`USAGE_ASSISTANT`, `CONTENT_TYPE_SPEECH`).
     * Every single hardware resource is unconditionally released in `finally`.
     */
    private suspend fun speakWithBoundedResources(spokenText: String) {
        val cleanText = spokenText.trim()
        if (cleanText.isEmpty()) return

        val powerManager = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = runCatching {
            powerManager?.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "jarvis:commitment_voice_reminder"
            )?.apply {
                setReferenceCounted(false)
                acquire(MAX_WAKELOCK_MS)
            }
        }.getOrNull()

        val audioManager = applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        var focusRequest: AudioFocusRequest? = null
        var ttsInstance: TextToSpeech? = null
        try {
            if (audioManager != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(audioAttributes)
                        .setAcceptsDelayedFocusGain(false)
                        .setOnAudioFocusChangeListener { }
                        .build()
                    focusRequest = req
                    runCatching { audioManager.requestAudioFocus(req) }
                } else {
                    @Suppress("DEPRECATION")
                    runCatching {
                        audioManager.requestAudioFocus(
                            null,
                            AudioManager.STREAM_MUSIC,
                            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                        )
                    }
                }
            }

            val initDeferred = CompletableDeferred<Boolean>()
            val tts = TextToSpeech(applicationContext) { status ->
                initDeferred.complete(status == TextToSpeech.SUCCESS)
            }
            ttsInstance = tts
            activeTts = tts

            val initialized = withTimeoutOrNull(4_000L) { initDeferred.await() } == true
            if (!initialized) {
                Log.w(TAG, "TTS initialization failed or timed out for commitment reminder.")
                return
            }

            runCatching { tts.setAudioAttributes(audioAttributes) }
            runCatching {
                val indianEn = Locale("en", "IN")
                val res = tts.setLanguage(indianEn)
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(Locale.US)
                }
            }

            val utteranceId = "jarvis_commit_${UUID.randomUUID()}"
            val speakDone = CompletableDeferred<Boolean>()
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) {
                    if (id == utteranceId) speakDone.complete(true)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id == utteranceId) speakDone.complete(false)
                }

                override fun onError(id: String?, errorCode: Int) {
                    if (id == utteranceId) speakDone.complete(false)
                }
            })

            val speakCode = tts.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (speakCode == TextToSpeech.SUCCESS) {
                withTimeoutOrNull(MAX_SPEAK_TIMEOUT_MS) { speakDone.await() }
            }
        } catch (ex: Exception) {
            Log.w(TAG, "Error during commitment spoken playback: ${ex.message}")
        } finally {
            // 1. Always stop & shut down TTS
            runCatching {
                ttsInstance?.stop()
                ttsInstance?.shutdown()
            }
            if (activeTts === ttsInstance) {
                activeTts = null
            }
            // 2. Always abandon AudioFocus
            val am = audioManager
            val req = focusRequest
            if (am != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && req != null) {
                    runCatching { am.abandonAudioFocusRequest(req) }
                } else {
                    @Suppress("DEPRECATION")
                    runCatching { am.abandonAudioFocus(null) }
                }
            }
            // 3. Always release PARTIAL_WAKE_LOCK
            val wl = wakeLock
            if (wl != null && wl.isHeld) {
                runCatching { wl.release() }
            }
        }
    }

    private fun stopPlaybackAndSelf() {
        runCatching { activeTts?.stop() }
        activeFollowUpId = null
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
        stopSelf()
    }

    override fun onDestroy() {
        activePlaybackJob?.cancel()
        runCatching {
            activeTts?.stop()
            activeTts?.shutdown()
        }
        activeTts = null
        activeFollowUpId = null
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CommitPlaybackSvc"
        private const val ACTION_PLAY_SINGLE = "com.jarvis.assistant.autoreply.ACTION_PLAY_COMMITMENT_SINGLE"
        private const val ACTION_PLAY_CATCH_UP = "com.jarvis.assistant.autoreply.ACTION_PLAY_COMMITMENT_CATCH_UP"
        private const val ACTION_STOP = "com.jarvis.assistant.autoreply.ACTION_STOP_COMMITMENT_PLAYBACK"
        private const val MAX_WAKELOCK_MS = 20_000L
        private const val MAX_SPEAK_TIMEOUT_MS = 14_000L

        fun startForCommitment(
            context: Context,
            followUpId: String,
            isTestReminder: Boolean = false
        ) {
            val cleanId = followUpId.trim()
            if (cleanId.isEmpty()) return
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, CommitmentReminderPlaybackService::class.java).apply {
                action = ACTION_PLAY_SINGLE
                putExtra(CommitmentReminderScheduler.EXTRA_FOLLOW_UP_ID, cleanId)
                putExtra(CommitmentReminderScheduler.EXTRA_IS_TEST_REMINDER, isTestReminder)
            }
            try {
                ContextCompat.startForegroundService(appCtx, intent)
            } catch (ex: Exception) {
                val isFgsBlocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    ex is ForegroundServiceStartNotAllowedException
                Log.w(
                    TAG,
                    "Unable to start commitment playback FGS (fgsBlocked=$isFgsBlocked): ${ex.message}; posting notification fallback."
                )
                postFallbackNotificationForSingle(appCtx, cleanId)
            }
        }

        fun startCatchUp(context: Context, followUpIds: List<String>) {
            val cleanIds = followUpIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (cleanIds.isEmpty()) return
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, CommitmentReminderPlaybackService::class.java).apply {
                action = ACTION_PLAY_CATCH_UP
                putStringArrayListExtra(CommitmentReminderScheduler.EXTRA_CATCH_UP_IDS, ArrayList(cleanIds))
            }
            try {
                ContextCompat.startForegroundService(appCtx, intent)
            } catch (ex: Exception) {
                Log.w(TAG, "Unable to start catch-up playback FGS (${ex.message}); posting consolidated notification fallback.")
                val db = JarvisAutonomousDatabase.getInstance(appCtx)
                val cfg = UserConfigRepository.getInstance(appCtx).currentConfig
                val items = cleanIds.mapNotNull { db.getPendingFollowUpById(it) }.filter { it.isActive }
                CommitmentReminderNotificationHelper.postConsolidatedCatchUpNotification(
                    context = appCtx,
                    items = items,
                    redactLockscreen = cfg.hideReplyTextOnLockscreen,
                    silent = false
                )
            }
        }

        fun stopIfPlaying(context: Context, followUpId: String) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, CommitmentReminderPlaybackService::class.java).apply {
                action = ACTION_STOP
                putExtra(CommitmentReminderScheduler.EXTRA_FOLLOW_UP_ID, followUpId)
            }
            runCatching { appCtx.startService(intent) }
        }

        private fun postFallbackNotificationForSingle(context: Context, followUpId: String) {
            runCatching {
                val db = JarvisAutonomousDatabase.getInstance(context)
                val cfg = UserConfigRepository.getInstance(context).currentConfig
                val item = db.getPendingFollowUpById(followUpId) ?: return
                if (!item.isActive) return
                CommitmentReminderNotificationHelper.postCommitmentNotification(
                    context = context,
                    followUp = item,
                    statusNote = "Tap Open Msgs or Snooze",
                    redactLockscreen = cfg.hideReplyTextOnLockscreen,
                    silent = false
                )
            }
        }
    }
}
