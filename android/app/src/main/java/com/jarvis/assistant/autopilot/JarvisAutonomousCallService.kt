package com.jarvis.assistant.autopilot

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
import com.jarvis.assistant.bridge.JarvisPhoneBridgeClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Persistent Android 10–16+ Foreground Service for JARVIS Autonomous Call & Auto-Pilot Engine.
 * Maintains the Two-Way AIDL Bridge to JARVIS Phone (`com.rupam.jarvis.phone`) and dynamically computes
 * ForegroundServiceType flags based on currently granted runtime permissions.
 */
class JarvisAutonomousCallService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
        promoteToForeground(buildStatusNotification())
        JarvisPhoneBridgeClient.getInstance(applicationContext).ensureBound()
        com.jarvis.assistant.calling.telephony.NativeTelephonyMonitor.getInstance(applicationContext).register()
        com.jarvis.assistant.calling.bridge.CallSessionCoordinator.getInstance(applicationContext)
            .reconcileWithOsCallState("service_create")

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
        JarvisPhoneBridgeClient.getInstance(applicationContext).ensureBound()
        com.jarvis.assistant.calling.telephony.NativeTelephonyMonitor.getInstance(applicationContext).register()
        com.jarvis.assistant.calling.bridge.CallSessionCoordinator.getInstance(applicationContext)
            .reconcileWithOsCallState("service_start")
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        com.jarvis.assistant.calling.telephony.NativeTelephonyMonitor.getInstance(applicationContext).unregister()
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

        val hasMicPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val hasPhoneCallCap = ContextCompat.checkSelfPermission(this, Manifest.permission.MANAGE_OWN_CALLS) ==
            PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) ==
            PackageManager.PERMISSION_GRANTED
        val callCurrentlyActive = JarvisCallManager.isCallActiveOrRingingStatic()

        val candidateTypes = mutableListOf<Int>()
        if (callCurrentlyActive) {
            if (hasPhoneCallCap && hasMicPerm) {
                candidateTypes.add(
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            }
            if (hasMicPerm) {
                candidateTypes.add(
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            }
            candidateTypes.add(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            // Android 14–15 background wake-ups (boot/broadcast/watchdog) allow SPECIAL_USE from
            // background while rejecting MICROPHONE/PHONE_CALL unless promoted during active call.
            candidateTypes.add(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            if (hasMicPerm) {
                candidateTypes.add(
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            }
        }

        for (fgsType in candidateTypes) {
            try {
                startForeground(NOTIFICATION_ID, notification, fgsType)
                return
            } catch (_: Exception) {
            }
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
        val bridgeConnected = JarvisPhoneBridgeClient.getInstance(applicationContext).isConnected()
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
        val title = "${badgePrefix}${cfg.assistantName} Autonomous Engine (${cfg.formattedUserTitle})"
        val body = buildString {
            append("Messages: ")
            append(if (cfg.effectiveAutoPilotActive) "ON (${cfg.effectiveMessagingMode.wireValue})" else "Standby")
            append(" • Calls: ")
            append(if (cfg.effectiveCallAssistantActive) "ON (${cfg.pickupDelaySeconds}s delay)" else "Standby")
            append(" • Bridge: ")
            append(if (bridgeConnected) "Connected" else "Standby")
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_call)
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
                "JARVIS Autonomous Communication Engine",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Monitors incoming calls via JARVIS Phone Bridge and messages for JARVIS Auto-Pilot"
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
                val intent = Intent(appCtx, JarvisAutonomousCallService::class.java)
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
