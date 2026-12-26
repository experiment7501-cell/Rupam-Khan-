package com.jarvis.assistant.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.assistant.MainActivity

/**
 * Android 14/15/16 compliant Foreground Service keeping JARVIS Pure Native Gemini Live voice
 * and optional camera vision alive across Back navigation, app switching, and screen-off.
 */
class JarvisLiveForegroundService : Service() {

    private var liveWakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        com.jarvis.assistant.diagnostics.JovinFlightRecorder.ensureInitialized(applicationContext)
        ensureChannel()
    }

    private fun acquireBoundedWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val existing = liveWakeLock
            if (existing != null && existing.isHeld) return
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:live_voice_wakelock").apply {
                setReferenceCounted(false)
            }
            wl.acquire(MAX_WAKELOCK_TIMEOUT_MS)
            liveWakeLock = wl
        } catch (_: Exception) {
        }
    }

    private fun releaseBoundedWakeLock() {
        val wl = liveWakeLock
        liveWakeLock = null
        try {
            if (wl != null && wl.isHeld) {
                wl.release()
            }
        } catch (_: Exception) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                val intentToken = intent.getLongExtra(EXTRA_SESSION_TOKEN, -1L)
                val forceStop = intent.getBooleanExtra(EXTRA_FORCE_STOP, false)
                if (shouldIgnoreStopIntent(intentToken, forceStop)) {
                    return if (running) START_STICKY else START_NOT_STICKY
                }
                minValidSessionToken = sessionTokenCounter.incrementAndGet()
                onControlAction?.invoke(ACTION_STOP)
                if (com.jarvis.assistant.JarvisScreenShareService.isRunning()) {
                    val stopScreenIntent = Intent(this, com.jarvis.assistant.JarvisScreenShareService::class.java).apply {
                        action = com.jarvis.assistant.JarvisScreenShareService.ACTION_STOP
                    }
                    runCatching { startService(stopScreenIntent) }
                }
                runCatching {
                    com.jarvis.assistant.JarvisAccessibilityService.getInstance()?.stopAccessibilityScreenStream()
                }
                runCatching {
                    com.jarvis.assistant.vision.ScreenVisionGate.setScreenVisionStreamActive(false)
                    com.jarvis.assistant.vision.ScreenVisionGate.forceReset()
                }
                stopSelfSafe()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_MUTE -> {
                val nextMuted = !currentMuted
                currentMuted = nextMuted
                onControlAction?.invoke(ACTION_TOGGLE_MUTE)
                updateNotification(currentStatusText, nextMuted)
                return START_STICKY
            }
            else -> {
                val status = intent?.getStringExtra(EXTRA_STATUS_TEXT) ?: "Listening live..."
                val withCamera = intent?.getBooleanExtra(EXTRA_WITH_CAMERA, false) ?: false
                val withScreenProjection = intent?.getBooleanExtra(EXTRA_WITH_SCREEN_PROJECTION, false) ?: false
                val playbackOnly = intent?.getBooleanExtra(EXTRA_PLAYBACK_ONLY, false) ?: false
                liveVoiceSessionActive = !playbackOnly
                currentStatusText = status
                running = true
                com.jarvis.assistant.diagnostics.MainThreadWatchdog.setSessionActive(!playbackOnly)
                com.jarvis.assistant.diagnostics.OwnProcessLogcatCollector.setSessionActive(!playbackOnly)
                com.jarvis.assistant.diagnostics.OwnProcessLogcatCollector.setScreenInteractive(true)
                if (!playbackOnly) {
                    acquireBoundedWakeLock()
                } else {
                    releaseBoundedWakeLock()
                }
                startForegroundSafely(
                    buildNotification(status, currentMuted),
                    withCamera = withCamera && !playbackOnly,
                    withScreenProjection = withScreenProjection && !playbackOnly,
                    playbackOnly = playbackOnly
                )
                return START_STICKY
            }
        }
    }

    private fun startForegroundSafely(
        notification: Notification,
        withCamera: Boolean,
        withScreenProjection: Boolean,
        playbackOnly: Boolean = false
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var typeMask = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            if (!playbackOnly &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                typeMask = typeMask or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            if (!playbackOnly &&
                withCamera &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                typeMask = typeMask or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            if (!playbackOnly &&
                withScreenProjection &&
                (com.jarvis.assistant.JarvisScreenShareService.isRunning() ||
                    com.jarvis.assistant.vision.ScreenVisionGate.isScreenVisionStreamActive())
            ) {
                typeMask = typeMask or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            try {
                startForeground(NOTIFICATION_ID, notification, typeMask)
                lastStartFailureReason = ""
                micForegroundConfirmed = !playbackOnly &&
                    ((typeMask and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0)
            } catch (e: SecurityException) {
                // Android 15-17 Background Mic FGS Crash Guard: fall back cleanly to playback-only
                lastStartFailureReason = "fgs_security_exception"
                micForegroundConfirmed = false
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "JarvisLiveForegroundService",
                    "startForeground SecurityException; falling back to playback-only",
                    e
                )
                runCatching {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                    liveVoiceSessionActive = false
                }.onFailure { fallbackErr ->
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                        "JarvisLiveForegroundService",
                        "Playback-only FGS fallback failed",
                        fallbackErr
                    )
                    stopSelfSafe()
                }
            } catch (e: IllegalStateException) {
                // Covers API 31+ ForegroundServiceStartNotAllowedException
                micForegroundConfirmed = false
                lastStartFailureReason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e.javaClass.name == "android.app.ForegroundServiceStartNotAllowedException"
                ) {
                    "fgs_start_not_allowed"
                } else {
                    "fgs_illegal_state"
                }
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "JarvisLiveForegroundService",
                    "startForeground blocked ($lastStartFailureReason); transitioning to recoverable paused state",
                    e
                )
                stopSelfSafe()
            } catch (e: Exception) {
                micForegroundConfirmed = false
                lastStartFailureReason = "fgs_start_error"
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "JarvisLiveForegroundService",
                    "Unexpected startForeground failure; falling back to playback-only",
                    e
                )
                runCatching {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                    liveVoiceSessionActive = false
                }.onFailure {
                    stopSelfSafe()
                }
            }
        } else {
            runCatching {
                startForeground(NOTIFICATION_ID, notification)
                lastStartFailureReason = ""
                micForegroundConfirmed = !playbackOnly
            }.onFailure { e ->
                micForegroundConfirmed = false
                lastStartFailureReason = "fgs_legacy_start_error"
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "JarvisLiveForegroundService",
                    "Legacy startForeground failed",
                    e
                )
                stopSelfSafe()
            }
        }
    }

    private fun updateNotification(statusText: String, muted: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(statusText, muted))
    }

    private fun buildNotification(statusText: String, muted: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val immutableFlag = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPending = PendingIntent.getActivity(this, 100, openIntent, immutableFlag)

        val muteIntent = Intent(this, JarvisLiveForegroundService::class.java).apply {
            action = ACTION_TOGGLE_MUTE
        }
        val mutePending = PendingIntent.getService(this, 101, muteIntent, immutableFlag)

        val stopIntent = Intent(this, JarvisLiveForegroundService::class.java).apply {
            action = ACTION_STOP
            putExtra(EXTRA_FORCE_STOP, true)
        }
        val stopPending = PendingIntent.getService(this, 102, stopIntent, immutableFlag)

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Jovin Live Voice Active")
            .setContentText(if (muted) "Microphone muted · Tap to resume" else statusText)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(openPending)
            .addAction(
                android.R.drawable.ic_lock_silent_mode,
                if (muted) "Unmute" else "Mute",
                mutePending
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "End Live",
                stopPending
            )
        return com.jarvis.assistant.ui.JarvisNotificationBranding.apply(this, builder).build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Jovin Live Voice & Vision",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps Jovin real-time Live voice and vision active"
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun stopSelfSafe() {
        running = false
        liveVoiceSessionActive = false
        mediaCoexistListening = false
        micForegroundConfirmed = false
        currentMuted = false
        com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateState(
            isLiveActive = false,
            statusLabel = ""
        )
        releaseBoundedWakeLock()
        com.jarvis.assistant.diagnostics.MainThreadWatchdog.setSessionActive(false)
        com.jarvis.assistant.diagnostics.OwnProcessLogcatCollector.setSessionActive(false)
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
        onControlAction?.invoke(ACTION_STOP)
        stopSelfSafe()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        onControlAction?.invoke(ACTION_STOP)
        stopSelfSafe()
    }

    override fun onDestroy() {
        running = false
        liveVoiceSessionActive = false
        mediaCoexistListening = false
        micForegroundConfirmed = false
        com.jarvis.assistant.diagnostics.MainThreadWatchdog.setSessionActive(false)
        com.jarvis.assistant.diagnostics.OwnProcessLogcatCollector.setSessionActive(false)
        com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateState(
            isLiveActive = false,
            statusLabel = ""
        )
        releaseBoundedWakeLock()
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        com.jarvis.assistant.diagnostics.MemoryTrimCoordinator.onTrimMemory("live_fgs", level)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "jarvis_live_voice_channel_v2"
        const val NOTIFICATION_ID = 2042
        const val ACTION_START = "com.jarvis.assistant.ACTION_START_LIVE_VOICE"
        const val ACTION_STOP = "com.jarvis.assistant.ACTION_STOP_LIVE_VOICE"
        const val ACTION_TOGGLE_MUTE = "com.jarvis.assistant.ACTION_TOGGLE_MUTE_LIVE"
        const val EXTRA_STATUS_TEXT = "statusText"
        const val EXTRA_WITH_CAMERA = "withCamera"
        const val EXTRA_WITH_SCREEN_PROJECTION = "withScreenProjection"
        const val EXTRA_PLAYBACK_ONLY = "playbackOnly"
        const val EXTRA_SESSION_TOKEN = "liveSessionToken"
        const val EXTRA_FORCE_STOP = "forceStop"
        const val MAX_WAKELOCK_TIMEOUT_MS = 20L * 60L * 1000L

        private val sessionTokenCounter = java.util.concurrent.atomic.AtomicLong(0L)

        @Volatile
        private var minValidSessionToken: Long = 0L

        @JvmStatic
        fun currentSessionToken(): Long = sessionTokenCounter.get()

        @JvmStatic
        fun beginSessionToken(): Long {
            val token = sessionTokenCounter.incrementAndGet()
            minValidSessionToken = token
            return token
        }

        @JvmStatic
        fun shouldIgnoreStopIntent(intentSessionToken: Long, forceStop: Boolean): Boolean {
            if (forceStop) return false
            return intentSessionToken > 0L && intentSessionToken < minValidSessionToken
        }

        @JvmStatic
        fun resetSessionTokensForTesting() {
            sessionTokenCounter.set(0L)
            minValidSessionToken = 0L
        }

        @Volatile
        var running: Boolean = false
            private set

        @Volatile
        var micForegroundConfirmed: Boolean = false
            private set

        @JvmStatic
        fun isMicForegroundConfirmed(): Boolean = running && micForegroundConfirmed

        @Volatile
        var liveVoiceSessionActive: Boolean = false

        @Volatile
        var mediaCoexistListening: Boolean = false

        @Volatile
        var currentMuted: Boolean = false

        @Volatile
        var currentStatusText: String = "Listening live..."

        @Volatile
        var lastStartFailureReason: String = ""

        @Volatile
        var onControlAction: ((String) -> Unit)? = null

        fun start(
            context: Context,
            statusText: String = "Listening live...",
            withCamera: Boolean = false,
            withScreenProjection: Boolean = false,
            playbackOnly: Boolean = false
        ): Boolean {
            val token = beginSessionToken()
            val intent = Intent(context.applicationContext, JarvisLiveForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_STATUS_TEXT, statusText)
                putExtra(EXTRA_WITH_CAMERA, withCamera && !playbackOnly)
                putExtra(EXTRA_WITH_SCREEN_PROJECTION, withScreenProjection && !playbackOnly)
                putExtra(EXTRA_PLAYBACK_ONLY, playbackOnly)
                putExtra(EXTRA_SESSION_TOKEN, token)
            }
            return try {
                ContextCompat.startForegroundService(context.applicationContext, intent)
                lastStartFailureReason = ""
                true
            } catch (e: IllegalStateException) {
                // Covers Android 12+ ForegroundServiceStartNotAllowedException (subclass of IllegalStateException)
                lastStartFailureReason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e.javaClass.name == "android.app.ForegroundServiceStartNotAllowedException"
                ) {
                    "fgs_start_not_allowed"
                } else {
                    "fgs_illegal_state"
                }
                false
            } catch (_: SecurityException) {
                lastStartFailureReason = "fgs_security_exception"
                false
            } catch (_: Exception) {
                lastStartFailureReason = "fgs_start_error"
                false
            }
        }

        fun updateStatus(context: Context, statusText: String, withCamera: Boolean = false) {
            if (!running) return
            start(context, statusText = statusText, withCamera = withCamera, withScreenProjection = false)
        }

        fun stop(context: Context, forceStop: Boolean = true, sessionToken: Long = currentSessionToken()) {
            liveVoiceSessionActive = false
            mediaCoexistListening = false
            if (!running) return
            val intent = Intent(context.applicationContext, JarvisLiveForegroundService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_FORCE_STOP, forceStop)
                if (sessionToken > 0L) {
                    putExtra(EXTRA_SESSION_TOKEN, sessionToken)
                }
            }
            runCatching { context.applicationContext.startService(intent) }
        }
    }
}
