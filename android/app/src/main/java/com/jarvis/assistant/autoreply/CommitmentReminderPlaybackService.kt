package com.jarvis.assistant.autoreply

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.jarvis.assistant.hyperawareness.ArbitratorPriorityTier
import com.jarvis.assistant.hyperawareness.JarvisGlobalArbitrator
import com.jarvis.assistant.reminders.JarvisPrimaryVoiceEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Short-lived Android 14-17 compliant `mediaPlayback` Foreground Service for speaking proactive
 * commitment reminders and 5-Second Voice Tests in JARVIS's original neural voice.
 *
 * Hard Guarantees:
 * - Coordinates P3 `JarvisGlobalArbitrator` lease (`P1` call/emergency always preempts/defers).
 * - Uses [JarvisPrimaryVoiceEngine] (original neural voice WAV first, 9s timeout + 1 retry)
 *   and falls back to local `TextToSpeech` strictly as last resort with diagnostic logging.
 * - Strictly bounded 20-second `PARTIAL_WAKE_LOCK`, ALWAYS released in `finally`.
 * - Enters foreground with exact `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK` and posts a clickable
 *   notification fallback if blocked by OS `ForegroundServiceStartNotAllowedException`.
 */
class CommitmentReminderPlaybackService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activePlaybackJob: Job? = null

    @Volatile
    private var activeFollowUpId: String? = null

    @Volatile
    private var activeVoiceHandle: JarvisPrimaryVoiceEngine.PlaybackHandle? = null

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
        if (!enterForegroundSafely("Preparing follow-up reminder...")) {
            val followUpId = intent?.getStringExtra(CommitmentReminderScheduler.EXTRA_FOLLOW_UP_ID)?.trim().orEmpty()
            if (followUpId.isNotEmpty()) {
                postFallbackNotificationForSingle(applicationContext, followUpId)
            }
            stopSelf()
            return START_NOT_STICKY
        }

        when (action) {
            ACTION_PLAY_CATCH_UP -> {
                val ids = intent?.getStringArrayListExtra(CommitmentReminderScheduler.EXTRA_CATCH_UP_IDS)
                    ?.filter { it.isNotBlank() }
                    .orEmpty()
                if (ids.isEmpty()) {
                    stopPlaybackAndSelf()
                    return START_NOT_STICKY
                }
                activeVoiceHandle?.cancel()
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
                activeVoiceHandle?.cancel()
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

    private fun enterForegroundSafely(subtitle: String): Boolean {
        val notif = CommitmentReminderNotificationHelper.buildFgsNotification(this, subtitle)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    CommitmentReminderNotificationHelper.FGS_NOTIFICATION_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(CommitmentReminderNotificationHelper.FGS_NOTIFICATION_ID, notif)
            }
            true
        } catch (ex: Exception) {
            Log.w(TAG, "startForeground(mediaPlayback) denied on current OS state: ${ex.message}")
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runCatching {
                    startForeground(CommitmentReminderNotificationHelper.FGS_NOTIFICATION_ID, notif)
                }.isSuccess
            } else {
                false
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
                val arb = JarvisGlobalArbitrator.requestExecutionSync(
                    tier = ArbitratorPriorityTier.P3_TIMED_VOICE_REMINDER,
                    ownerTag = "commitment_playback",
                    detail = followUp.id
                )
                if (!arb.granted && arb.blockedByTier == ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL) {
                    CommitmentReminderNotificationHelper.postCommitmentNotification(
                        context = applicationContext,
                        followUp = followUp,
                        statusNote = "Voice deferred (active call/emergency) · Retrying in 5m",
                        redactLockscreen = true,
                        silent = true
                    )
                    CommitmentReminderScheduler.scheduleDeferredRetry(
                        context = applicationContext,
                        followUpId = followUp.id,
                        delayMs = CommitmentReminderScheduler.DEFERRED_RETRY_MS,
                        nowMs = nowMs
                    )
                    return
                }
                try {
                    CommitmentReminderNotificationHelper.postCommitmentNotification(
                        context = applicationContext,
                        followUp = followUp,
                        statusNote = "Privacy-safe lockscreen alert",
                        redactLockscreen = true,
                        silent = false
                    )
                    speakWithBoundedResources(decision.spokenText)
                    db.updateCommitmentStatus(followUp.id, CommitmentReminderStatus.SPOKEN)
                } finally {
                    if (arb.granted) {
                        JarvisGlobalArbitrator.release(
                            ArbitratorPriorityTier.P3_TIMED_VOICE_REMINDER,
                            "commitment_playback"
                        )
                    }
                }
            }

            is SpeechArbiterDecision.SpeakFull -> {
                val arb = JarvisGlobalArbitrator.requestExecutionSync(
                    tier = ArbitratorPriorityTier.P3_TIMED_VOICE_REMINDER,
                    ownerTag = "commitment_playback",
                    detail = followUp.id
                )
                if (!arb.granted && arb.blockedByTier == ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL) {
                    CommitmentReminderNotificationHelper.postCommitmentNotification(
                        context = applicationContext,
                        followUp = followUp,
                        statusNote = "Voice deferred (active call/emergency) · Retrying in 5m",
                        redactLockscreen = decision.redactNotification,
                        silent = true
                    )
                    CommitmentReminderScheduler.scheduleDeferredRetry(
                        context = applicationContext,
                        followUpId = followUp.id,
                        delayMs = CommitmentReminderScheduler.DEFERRED_RETRY_MS,
                        nowMs = nowMs
                    )
                    return
                }
                try {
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
                } finally {
                    if (arb.granted) {
                        JarvisGlobalArbitrator.release(
                            ArbitratorPriorityTier.P3_TIMED_VOICE_REMINDER,
                            "commitment_playback"
                        )
                    }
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
                        val arb = JarvisGlobalArbitrator.requestExecutionSync(
                            tier = ArbitratorPriorityTier.P3_TIMED_VOICE_REMINDER,
                            ownerTag = "commitment_playback",
                            detail = "catchup_${action.items.size}"
                        )
                        if (!arb.granted && arb.blockedByTier == ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL) {
                            CommitmentReminderNotificationHelper.postConsolidatedCatchUpNotification(
                                context = applicationContext,
                                items = action.items,
                                redactLockscreen = redactForPrivacy,
                                silent = true
                            )
                            for (item in action.items) {
                                CommitmentReminderScheduler.scheduleDeferredRetry(
                                    context = applicationContext,
                                    followUpId = item.id,
                                    delayMs = CommitmentReminderScheduler.DEFERRED_RETRY_MS,
                                    nowMs = nowMs
                                )
                            }
                            return
                        }
                        try {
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
                        } finally {
                            if (arb.granted) {
                                JarvisGlobalArbitrator.release(
                                    ArbitratorPriorityTier.P3_TIMED_VOICE_REMINDER,
                                    "commitment_playback"
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Speaks [spokenText] via [JarvisPrimaryVoiceEngine] (JARVIS Original Neural Voice first,
     * falling back strictly to last-resort local TTS only if offline/synthesis fails) under a
     * strictly bounded 20s `PARTIAL_WAKE_LOCK` released unconditionally in `finally`.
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

        val handle = JarvisPrimaryVoiceEngine.PlaybackHandle()
        activeVoiceHandle = handle

        try {
            val result = JarvisPrimaryVoiceEngine.speakScript(
                context = applicationContext,
                script = cleanText,
                useAlarmStream = false,
                liftVolumeForUrgent = false,
                sessionOwnerTag = "commitment_reminder_tts",
                timeoutMs = JarvisPrimaryVoiceEngine.SYNTHESIS_TIMEOUT_MS,
                handle = handle
            )
            if (result.path == JarvisPrimaryVoiceEngine.VoicePlaybackPath.LAST_RESORT_LOCAL_TTS) {
                Log.w(TAG, "Commitment reminder used last-resort local TTS (${result.diagnosticReason})")
            } else if (!result.spoken && result.path == JarvisPrimaryVoiceEngine.VoicePlaybackPath.FAILED) {
                Log.w(TAG, "Commitment reminder voice playback failed (${result.diagnosticReason})")
            }
        } catch (ex: Exception) {
            Log.w(TAG, "Error during commitment spoken playback: ${com.jarvis.assistant.privacy.SecretLogRedactor.redact(ex.message)}")
        } finally {
            if (activeVoiceHandle === handle) {
                activeVoiceHandle = null
            }
            handle.cancel()
            val wl = wakeLock
            if (wl != null && wl.isHeld) {
                runCatching { wl.release() }
            }
        }
    }

    private fun stopPlaybackAndSelf() {
        activeVoiceHandle?.cancel()
        activeVoiceHandle = null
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

    override fun onTimeout(startId: Int) {
        stopPlaybackAndSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopPlaybackAndSelf()
    }

    override fun onDestroy() {
        activeVoiceHandle?.cancel()
        activeVoiceHandle = null
        activePlaybackJob?.cancel()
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
