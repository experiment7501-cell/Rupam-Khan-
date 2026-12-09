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
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.assistant.MainActivity

/**
 * Android 14/15/16 compliant Foreground Service keeping JARVIS Pure Native Gemini Live voice
 * and optional camera vision alive across Back navigation, app switching, and screen-off.
 */
class JarvisLiveForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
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
            ACTION_CALL_TAKEOVER -> {
                val handler = onCallAction
                if (handler != null) {
                    handler.invoke(ACTION_CALL_TAKEOVER)
                } else {
                    com.jarvis.assistant.autopilot.JarvisCallManager.getInstance(applicationContext).takeOverActiveCall()
                }
                if (!liveVoiceSessionActive) {
                    stopSelfSafe()
                    return START_NOT_STICKY
                }
                inPhoneCallHud = false
                updateNotification(currentStatusText, currentMuted)
                return START_STICKY
            }
            ACTION_CALL_END -> {
                val handler = onCallAction
                if (handler != null) {
                    handler.invoke(ACTION_CALL_END)
                } else {
                    com.jarvis.assistant.autopilot.JarvisCallManager.getInstance(applicationContext).endActiveCall()
                }
                inPhoneCallHud = false
                if (!liveVoiceSessionActive) {
                    stopSelfSafe()
                    return START_NOT_STICKY
                }
                updateNotification(currentStatusText, currentMuted)
                return START_STICKY
            }
            ACTION_START_CALL_HUD, ACTION_UPDATE_CALL_HUD -> {
                val caller = intent.getStringExtra(EXTRA_CALLER_LABEL).orEmpty().ifBlank { "Active Call" }
                val status = intent.getStringExtra(EXTRA_STATUS_TEXT) ?: "AI Call Active"
                currentCallerLabel = caller
                currentStatusText = status
                inPhoneCallHud = true
                running = true
                startForegroundSafely(
                    buildNotification(status, currentMuted),
                    withCamera = false,
                    withScreenProjection = false,
                    withPhoneCall = true
                )
                return START_STICKY
            }
            ACTION_STOP_CALL_HUD -> {
                inPhoneCallHud = false
                if (!liveVoiceSessionActive) {
                    stopSelfSafe()
                    return START_NOT_STICKY
                }
                updateNotification(currentStatusText, currentMuted)
                return START_STICKY
            }
            else -> {
                val status = intent?.getStringExtra(EXTRA_STATUS_TEXT) ?: "Listening live..."
                val withCamera = intent?.getBooleanExtra(EXTRA_WITH_CAMERA, false) ?: false
                val withScreenProjection = intent?.getBooleanExtra(EXTRA_WITH_SCREEN_PROJECTION, false) ?: false
                liveVoiceSessionActive = true
                currentStatusText = status
                running = true
                startForegroundSafely(
                    buildNotification(status, currentMuted),
                    withCamera = withCamera,
                    withScreenProjection = withScreenProjection,
                    withPhoneCall = inPhoneCallHud
                )
                return START_STICKY
            }
        }
    }

    private fun startForegroundSafely(
        notification: Notification,
        withCamera: Boolean,
        withScreenProjection: Boolean,
        withPhoneCall: Boolean = false
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var typeMask = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                typeMask = typeMask or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            if (withPhoneCall &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.MANAGE_OWN_CALLS) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                typeMask = typeMask or ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
            }
            if (withCamera &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                typeMask = typeMask or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            if (withScreenProjection) {
                typeMask = typeMask or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            try {
                startForeground(NOTIFICATION_ID, notification, typeMask)
            } catch (_: Exception) {
                val safeMask = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                ) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                }
                runCatching { startForeground(NOTIFICATION_ID, notification, safeMask) }
                    .onFailure { runCatching { startForeground(NOTIFICATION_ID, notification) } }
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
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

        if (inPhoneCallHud) {
            val takeoverIntent = Intent(this, JarvisLiveForegroundService::class.java).apply {
                action = ACTION_CALL_TAKEOVER
            }
            val takeoverPending = PendingIntent.getService(this, 103, takeoverIntent, immutableFlag)

            val endCallIntent = Intent(this, JarvisLiveForegroundService::class.java).apply {
                action = ACTION_CALL_END
            }
            val endCallPending = PendingIntent.getService(this, 104, endCallIntent, immutableFlag)

            return NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("J.A.R.V.I.S. AI Call · $currentCallerLabel")
                .setContentText(statusText)
                .setSmallIcon(android.R.drawable.ic_menu_call)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setContentIntent(openPending)
                .addAction(
                    android.R.drawable.ic_menu_revert,
                    "Take Over",
                    takeoverPending
                )
                .addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    "End Call",
                    endCallPending
                )
                .build()
        }

        val muteIntent = Intent(this, JarvisLiveForegroundService::class.java).apply {
            action = ACTION_TOGGLE_MUTE
        }
        val mutePending = PendingIntent.getService(this, 101, muteIntent, immutableFlag)

        val stopIntent = Intent(this, JarvisLiveForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(this, 102, stopIntent, immutableFlag)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("J.A.R.V.I.S. Live Voice Active")
            .setContentText(if (muted) "Microphone muted · Tap to resume" else statusText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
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
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "JARVIS Live Voice & AI Calls",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps JARVIS real-time voice, vision, and active AI calls active"
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun stopSelfSafe() {
        running = false
        liveVoiceSessionActive = false
        inPhoneCallHud = false
        currentMuted = false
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
        running = false
        liveVoiceSessionActive = false
        inPhoneCallHud = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "jarvis_live_voice_channel_v2"
        const val NOTIFICATION_ID = 2042
        const val ACTION_START = "com.jarvis.assistant.ACTION_START_LIVE_VOICE"
        const val ACTION_STOP = "com.jarvis.assistant.ACTION_STOP_LIVE_VOICE"
        const val ACTION_TOGGLE_MUTE = "com.jarvis.assistant.ACTION_TOGGLE_MUTE_LIVE"
        const val ACTION_START_CALL_HUD = "com.jarvis.assistant.ACTION_START_CALL_HUD"
        const val ACTION_UPDATE_CALL_HUD = "com.jarvis.assistant.ACTION_UPDATE_CALL_HUD"
        const val ACTION_STOP_CALL_HUD = "com.jarvis.assistant.ACTION_STOP_CALL_HUD"
        const val ACTION_CALL_TAKEOVER = "com.jarvis.assistant.ACTION_CALL_TAKEOVER"
        const val ACTION_CALL_END = "com.jarvis.assistant.ACTION_CALL_END"
        const val EXTRA_STATUS_TEXT = "statusText"
        const val EXTRA_CALLER_LABEL = "callerLabel"
        const val EXTRA_WITH_CAMERA = "withCamera"
        const val EXTRA_WITH_SCREEN_PROJECTION = "withScreenProjection"

        @Volatile
        var running: Boolean = false
            private set

        @Volatile
        var liveVoiceSessionActive: Boolean = false

        @Volatile
        var inPhoneCallHud: Boolean = false

        @Volatile
        var currentMuted: Boolean = false

        @Volatile
        var currentStatusText: String = "Listening live..."

        @Volatile
        var currentCallerLabel: String = "Active Call"

        @Volatile
        var onControlAction: ((String) -> Unit)? = null

        @Volatile
        var onCallAction: ((String) -> Unit)? = null

        fun start(
            context: Context,
            statusText: String = "Listening live...",
            withCamera: Boolean = false,
            withScreenProjection: Boolean = false
        ) {
            val intent = Intent(context.applicationContext, JarvisLiveForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_STATUS_TEXT, statusText)
                putExtra(EXTRA_WITH_CAMERA, withCamera)
                putExtra(EXTRA_WITH_SCREEN_PROJECTION, withScreenProjection)
            }
            runCatching {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            }
        }

        fun startCallHud(context: Context, callerLabel: String, statusText: String) {
            val intent = Intent(context.applicationContext, JarvisLiveForegroundService::class.java).apply {
                action = ACTION_START_CALL_HUD
                putExtra(EXTRA_CALLER_LABEL, callerLabel)
                putExtra(EXTRA_STATUS_TEXT, statusText)
            }
            runCatching {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            }
        }

        fun updateCallHud(context: Context, callerLabel: String, statusText: String) {
            if (!running) return
            val intent = Intent(context.applicationContext, JarvisLiveForegroundService::class.java).apply {
                action = ACTION_UPDATE_CALL_HUD
                putExtra(EXTRA_CALLER_LABEL, callerLabel)
                putExtra(EXTRA_STATUS_TEXT, statusText)
            }
            runCatching { context.applicationContext.startService(intent) }
        }

        fun stopCallHud(context: Context) {
            if (!running) return
            val intent = Intent(context.applicationContext, JarvisLiveForegroundService::class.java).apply {
                action = ACTION_STOP_CALL_HUD
            }
            runCatching { context.applicationContext.startService(intent) }
        }

        fun updateStatus(context: Context, statusText: String, withCamera: Boolean = false) {
            if (!running) return
            start(context, statusText = statusText, withCamera = withCamera, withScreenProjection = false)
        }

        fun stop(context: Context) {
            liveVoiceSessionActive = false
            if (!running) return
            val intent = Intent(context.applicationContext, JarvisLiveForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.applicationContext.startService(intent) }
        }
    }
}
