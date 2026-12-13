package com.jarvis.assistant.reminders

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.content.ContextCompat
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.hyperawareness.ArbitratorPriorityTier
import com.jarvis.assistant.hyperawareness.JarvisGlobalArbitrator
import com.jarvis.assistant.hyperawareness.VoiceHardwareResilienceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Dedicated short-lived Android Foreground Service (`foregroundServiceType="mediaPlayback"`)
 * that speaks due reminders using JARVIS Original Voice even when the app is closed,
 * swiped from Recents, or the screen is locked.
 *
 * Guarantees:
 * - Immediate `startForeground()` promotion inside `onStartCommand()` (Android 12–16 compliant).
 * - Timed partial WakeLock (`max 30s` per batch) with guaranteed `finally` release.
 * - FIFO queue with `450ms` inter-clip spacing for simultaneous reminders.
 * - Transient AudioFocus (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`) + clean abandon in `finally`.
 * - Urgent DND override temporary volume lift with guaranteed original volume restoration.
 * - Automatic `stopForeground(STOP_FOREGROUND_REMOVE)` + `stopSelf()` once queue drains.
 */
class ReminderPlaybackService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = ConcurrentLinkedQueue<ReminderItem>()
    private val isDraining = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val reminderId = intent?.getStringExtra(ReminderAlarmScheduler.EXTRA_REMINDER_ID)?.trim().orEmpty()
        val vault = JarvisVaultDatabase.getInstance(applicationContext)
        val reminder = if (reminderId.isNotEmpty()) vault.getReminderById(reminderId) else null

        val notification = ReminderNotificationHelper.buildPlaybackForegroundNotification(
            context = applicationContext,
            reminderTitle = reminder?.title ?: "Scheduled reminder"
        )
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    ReminderNotificationHelper.PLAYBACK_FGS_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(
                    ReminderNotificationHelper.PLAYBACK_FGS_NOTIFICATION_ID,
                    notification
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enter foreground for reminder playback: ${e.message}")
            if (reminder != null) {
                ReminderNotificationHelper.postMainReminderNotification(
                    context = applicationContext,
                    reminder = reminder,
                    subtitleOverride = "Tap to hear JARVIS announce this reminder",
                    includeTapToHearAction = true
                )
            }
            stopSelf()
            return START_NOT_STICKY
        }

        if (reminder != null) {
            queue.offer(reminder)
            drainQueueIfIdle()
        } else if (queue.isEmpty() && !isDraining.get()) {
            stopSelfSafely()
        }

        return START_NOT_STICKY
    }

    private fun drainQueueIfIdle() {
        if (!isDraining.compareAndSet(false, true)) return
        serviceScope.launch {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            val wakeLock = runCatching {
                pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:reminder_playback")?.apply {
                    setReferenceCounted(false)
                    acquire(MAX_WAKELOCK_MS)
                }
            }.getOrNull()

            try {
                val vault = JarvisVaultDatabase.getInstance(applicationContext)
                val player = AndroidReminderAudioPlayer(applicationContext)
                var spokePrevious = false

                while (true) {
                    val next = queue.poll() ?: break
                    if (spokePrevious) {
                        delay(ReminderPlaybackEngine.INTER_CLIP_PAUSE_MS)
                    }
                    // Refresh notification title for current item in FIFO queue
                    runCatching {
                        val notif = ReminderNotificationHelper.buildPlaybackForegroundNotification(
                            applicationContext,
                            next.title
                        )
                        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
                        nm?.notify(ReminderNotificationHelper.PLAYBACK_FGS_NOTIFICATION_ID, notif)
                    }

                    val arb = JarvisGlobalArbitrator.requestExecutionSync(
                        tier = ArbitratorPriorityTier.P3_TIMED_VOICE_REMINDER,
                        ownerTag = "reminder_playback",
                        detail = next.id
                    )
                    if (!arb.granted && arb.blockedByTier == ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL) {
                        ReminderNotificationHelper.postMainReminderNotification(
                            context = applicationContext,
                            reminder = next,
                            subtitleOverride = ReminderPlaybackEngine.DEFERRED_IN_CALL_REASON,
                            includeTapToHearAction = true
                        )
                        continue
                    }

                    val outcome = try {
                        VoiceHardwareResilienceManager.onTtsStarted(next.title)
                        ReminderPlaybackEngine.playSingleReminder(
                            context = applicationContext,
                            reminder = next,
                            audioSnapshot = AndroidDeviceAudioInspector.inspect(applicationContext),
                            player = player,
                            onRecordFallbackReason = { id, reason ->
                                runCatching { vault.recordReminderAudioFallbackReason(id, reason) }
                            }
                        )
                    } finally {
                        VoiceHardwareResilienceManager.onTtsFinished()
                        if (arb.granted) {
                            JarvisGlobalArbitrator.release(
                                ArbitratorPriorityTier.P3_TIMED_VOICE_REMINDER,
                                "reminder_playback"
                            )
                        }
                    }

                    if (outcome is ReminderPlaybackOutcome.DeferredInCall) {
                        ReminderNotificationHelper.postMainReminderNotification(
                            context = applicationContext,
                            reminder = next,
                            subtitleOverride = ReminderPlaybackEngine.DEFERRED_IN_CALL_REASON,
                            includeTapToHearAction = true
                        )
                    }

                    spokePrevious = outcome is ReminderPlaybackOutcome.PlayedTier1Cache ||
                        outcome is ReminderPlaybackOutcome.PlayedTier2Live ||
                        outcome is ReminderPlaybackOutcome.PlayedTier3EmergencyTts
                }
            } finally {
                runCatching {
                    if (wakeLock != null && wakeLock.isHeld) {
                        wakeLock.release()
                    }
                }
                isDraining.set(false)
                if (queue.isNotEmpty()) {
                    drainQueueIfIdle()
                } else {
                    stopSelfSafely()
                }
            }
        }
    }

    private fun stopSelfSafely() {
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
        serviceScope.cancel()
        super.onDestroy()
    }

    /**
     * Real Android AudioFocus + MediaPlayer (WAV) + emergency TextToSpeech backend.
     */
    private class AndroidReminderAudioPlayer(private val appContext: Context) : ReminderAudioPlayer {

        private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

        override suspend fun playWavFile(
            file: File,
            useAlarmStream: Boolean,
            liftVolumeForUrgent: Boolean
        ): Boolean {
            if (!ReminderVoiceCacheManager.isValidCachedWav(file)) return false
            val attrs = buildAudioAttributes(useAlarmStream)
            val streamType = if (useAlarmStream) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
            var savedVolume: Int? = null
            var focusRequest: AudioFocusRequest? = null

            val am = audioManager
            return try {
                focusRequest = requestTransientFocus(attrs)
                if (liftVolumeForUrgent && am != null) {
                    savedVolume = temporarilyLiftVolume(am, streamType)
                }

                val completed = withTimeoutOrNull(22_000L) {
                    suspendCancellableCoroutine { cont ->
                        val mp = MediaPlayer()
                        cont.invokeOnCancellation {
                            runCatching { mp.stop() }
                            runCatching { mp.release() }
                        }
                        try {
                            mp.setAudioAttributes(attrs)
                            mp.setDataSource(file.absolutePath)
                            mp.setOnCompletionListener { player ->
                                runCatching { player.release() }
                                if (cont.isActive) cont.resume(true)
                            }
                            mp.setOnErrorListener { player, what, extra ->
                                Log.w(TAG, "MediaPlayer error ($what/$extra) on ${file.name}")
                                runCatching { player.release() }
                                if (cont.isActive) cont.resume(false)
                                true
                            }
                            mp.prepare()
                            mp.start()
                        } catch (e: Exception) {
                            Log.w(TAG, "MediaPlayer setup failed: ${e.message}")
                            runCatching { mp.release() }
                            if (cont.isActive) cont.resume(false)
                        }
                    }
                } ?: false
                completed
            } finally {
                val restoreVol = savedVolume
                if (restoreVol != null && am != null) {
                    runCatching { am.setStreamVolume(streamType, restoreVol, 0) }
                }
                abandonTransientFocus(focusRequest)
            }
        }

        override suspend fun speakEmergencyLocalTts(
            script: String,
            languageBcp47: String,
            useAlarmStream: Boolean
        ): Boolean {
            if (script.isBlank()) return false
            val attrs = buildAudioAttributes(useAlarmStream)
            val focusRequest = requestTransientFocus(attrs)

            return try {
                withTimeoutOrNull(18_000L) {
                    suspendCancellableCoroutine { cont ->
                        var ttsRef: TextToSpeech? = null
                        val utteranceId = "jarvis_rem_${UUID.randomUUID().toString().take(8)}"

                        cont.invokeOnCancellation {
                            runCatching { ttsRef?.stop() }
                            runCatching { ttsRef?.shutdown() }
                        }

                        ttsRef = TextToSpeech(appContext) { status ->
                            val engine = ttsRef
                            if (status != TextToSpeech.SUCCESS || engine == null) {
                                runCatching { engine?.shutdown() }
                                if (cont.isActive) cont.resume(false)
                                return@TextToSpeech
                            }
                            runCatching {
                                engine.setAudioAttributes(attrs)
                                engine.language = Locale.forLanguageTag(languageBcp47)
                                engine.setSpeechRate(0.98f)
                                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                    override fun onStart(id: String?) = Unit
                                    override fun onDone(id: String?) {
                                        runCatching { engine.shutdown() }
                                        if (cont.isActive) cont.resume(true)
                                    }
                                    @Deprecated("Deprecated in Java")
                                    override fun onError(id: String?) {
                                        runCatching { engine.shutdown() }
                                        if (cont.isActive) cont.resume(false)
                                    }
                                    override fun onError(id: String?, errorCode: Int) {
                                        runCatching { engine.shutdown() }
                                        if (cont.isActive) cont.resume(false)
                                    }
                                })
                                val res = engine.speak(script, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                                if (res != TextToSpeech.SUCCESS) {
                                    runCatching { engine.shutdown() }
                                    if (cont.isActive) cont.resume(false)
                                }
                            }.onFailure {
                                runCatching { engine.shutdown() }
                                if (cont.isActive) cont.resume(false)
                            }
                        }
                    }
                } ?: false
            } finally {
                abandonTransientFocus(focusRequest)
            }
        }

        private fun buildAudioAttributes(useAlarmStream: Boolean): AudioAttributes {
            return AudioAttributes.Builder()
                .setUsage(
                    if (useAlarmStream) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_ASSISTANT
                )
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        }

        private fun requestTransientFocus(attrs: AudioAttributes): AudioFocusRequest? {
            val am = audioManager ?: return null
            return runCatching {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .setWillPauseWhenDucked(false)
                    .build()
                am.requestAudioFocus(req)
                req
            }.getOrNull()
        }

        private fun abandonTransientFocus(req: AudioFocusRequest?) {
            val am = audioManager ?: return
            if (req != null) {
                runCatching { am.abandonAudioFocusRequest(req) }
            }
        }

        private fun temporarilyLiftVolume(am: AudioManager, streamType: Int): Int? {
            return runCatching {
                val current = am.getStreamVolume(streamType)
                val max = am.getStreamMaxVolume(streamType).coerceAtLeast(1)
                val targetMin = (max * 0.65f).toInt().coerceAtLeast(1)
                if (current < targetMin) {
                    am.setStreamVolume(streamType, targetMin, 0)
                    current
                } else {
                    null
                }
            }.getOrNull()
        }
    }

    companion object {
        private const val TAG = "ReminderPlaybackService"
        private const val MAX_WAKELOCK_MS = 30_000L

        /**
         * Starts [ReminderPlaybackService] safely on Android 12–16.
         * Returns `true` if started, or `false` if blocked by Android OS background FGS restrictions
         * (caller should then display the `"Tap to hear JARVIS"` notification fallback).
         */
        fun startForReminder(context: Context, reminderId: String): Boolean {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, ReminderPlaybackService::class.java).apply {
                putExtra(ReminderAlarmScheduler.EXTRA_REMINDER_ID, reminderId)
            }
            return try {
                ContextCompat.startForegroundService(appCtx, intent)
                true
            } catch (se: SecurityException) {
                Log.w(TAG, "FGS SecurityException for reminder $reminderId: ${se.message}")
                false
            } catch (e: Exception) {
                // Covers ForegroundServiceStartNotAllowedException on API 31+ without hard API guard
                Log.w(TAG, "FGS start not allowed for reminder $reminderId: ${e.message}")
                false
            }
        }
    }
}
