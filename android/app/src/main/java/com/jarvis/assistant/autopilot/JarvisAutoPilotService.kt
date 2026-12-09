package com.jarvis.assistant.autopilot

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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Persistent Android 10–16+ Foreground Service for JARVIS Message Auto-Pilot Engine.
 * Keeps background message monitoring and NotificationListenerService resilience active
 * using FOREGROUND_SERVICE_TYPE_SPECIAL_USE without telephony/phone-call service types.
 */
class JarvisAutoPilotService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
        promoteToForeground(buildStatusNotification())

        val configRepo = UserConfigRepository.getInstance(applicationContext)
        scope.launch {
            configRepo.configFlow.collectLatest {
                updateForegroundNotification()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        isRunning = true
        promoteToForeground(buildStatusNotification())
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        scope.cancel()
        super.onDestroy()
    }

    private fun promoteToForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                startForeground(NOTIFICATION_ID, notification)
            } catch (_: Exception) {
            }
            return
        }

        try {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } catch (_: Exception) {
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

        val settingsIntent = Intent(this, AutoPilotSettingsActivity::class.java)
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
        val title = "${badgePrefix}${cfg.assistantName} Message Auto-Pilot (${cfg.formattedUserTitle})"
        val body = buildString {
            append("Messages: ")
            append(if (cfg.effectiveAutoPilotActive) "ON (${cfg.effectiveMessagingMode.wireValue})" else "Standby")
            append(" • Apps: ")
            append(cfg.whitelistedPackages.size)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentPending)
            .addAction(
                android.R.drawable.ic_menu_preferences,
                "Auto-Pilot Settings",
                settingsPending
            )
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "JARVIS Message Auto-Pilot Engine",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Monitors incoming chat notifications for JARVIS Message Auto-Pilot"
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
                val intent = Intent(appCtx, JarvisAutoPilotService::class.java)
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
