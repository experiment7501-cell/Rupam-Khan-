package com.jarvis.assistant.autoreply

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.jarvis.assistant.MainActivity
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Persistent Android 10–16+ Foreground Service for JARVIS Message Auto-Reply Engine.
 * Keeps background message monitoring and NotificationListenerService resilience active
 * using FOREGROUND_SERVICE_TYPE_SPECIAL_USE without telephony/phone-call service types.
 */
class JarvisAutoReplyService : Service() {

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
            "JarvisAutoReplyService",
            "Isolated coroutine error in AutoReply service",
            throwable
        )
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val promoted = promoteToForeground(buildStatusNotification())
        if (!promoted) {
            isRunning = false
            stopSelf()
            return
        }
        isRunning = true

        val configRepo = UserConfigRepository.getInstance(applicationContext)
        scope.launch {
            configRepo.configFlow.collectLatest {
                updateForegroundNotification()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val promoted = promoteToForeground(buildStatusNotification())
        if (!promoted) {
            isRunning = false
            stopSelf()
            return START_NOT_STICKY
        }
        isRunning = true
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int) {
        stopFromTimeout()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopFromTimeout()
    }

    private fun stopFromTimeout() {
        isRunning = false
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
        isRunning = false
        scope.cancel()
        super.onDestroy()
    }

    private fun promoteToForeground(notification: Notification): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return try {
                startForeground(NOTIFICATION_ID, notification)
                true
            } catch (e: Exception) {
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "JarvisAutoReplyService",
                    "Legacy startForeground failed",
                    e
                )
                false
            }
        }

        return try {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
            true
        } catch (e: SecurityException) {
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                "JarvisAutoReplyService",
                "SPECIAL_USE startForeground SecurityException",
                e
            )
            false
        } catch (e: IllegalStateException) {
            val reason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e.javaClass.name == "android.app.ForegroundServiceStartNotAllowedException"
            ) {
                "ForegroundServiceStartNotAllowedException"
            } else {
                "IllegalStateException"
            }
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                "JarvisAutoReplyService",
                "SPECIAL_USE startForeground blocked ($reason)",
                e
            )
            false
        } catch (e: Exception) {
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                "JarvisAutoReplyService",
                "SPECIAL_USE startForeground error",
                e
            )
            false
        }
    }

    private fun updateForegroundNotification() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.notify(NOTIFICATION_ID, buildStatusNotification())
        } catch (_: Exception) {
        }
    }

    private fun buildStatusNotification(): Notification {
        val cfg = UserConfigRepository.getInstance(applicationContext).currentConfig
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPending = PendingIntent.getActivity(
            this,
            101,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val settingsIntent = Intent(this, AutoReplySettingsActivity::class.java)
        val settingsPending = PendingIntent.getActivity(
            this,
            102,
            settingsIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val badgePrefix = if (cfg.voiceOverrideActive) {
            "[VOICE OVERRIDE ACTIVE] "
        } else {
            ""
        }
        val title = "${badgePrefix}${cfg.assistantName} Message Auto-Reply (${cfg.formattedUserTitle})"
        val body = buildString {
            append("Messages: ")
            append(if (cfg.effectiveAutoReplyActive) "ON (${cfg.effectiveMessagingMode.wireValue})" else "Standby")
            append(" • Apps: ")
            append(cfg.whitelistedPackages.size)
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentPending)
            .addAction(
                android.R.drawable.ic_menu_preferences,
                "Auto-Reply Settings",
                settingsPending
            )
        return com.jarvis.assistant.ui.JarvisNotificationBranding.apply(this, builder).build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "JARVIS Message Auto-Reply Engine",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Monitors incoming chat notifications for JARVIS Message Auto-Reply"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        private const val CHANNEL_ID = "jarvis_autonomous_engine_channel"
        private const val NOTIFICATION_ID = 4401

        @Volatile
        var isRunning: Boolean = false
            private set

        @JvmStatic
        fun ensureRunning(context: Context) {
            try {
                val appCtx = context.applicationContext
                val intent = Intent(appCtx, JarvisAutoReplyService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
            } catch (_: Exception) {
            }
        }
    }
}
