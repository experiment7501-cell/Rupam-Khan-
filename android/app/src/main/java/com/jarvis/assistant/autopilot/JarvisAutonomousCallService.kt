package com.jarvis.assistant.autopilot

import android.Manifest
import android.annotation.SuppressLint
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
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.assistant.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Persistent Android 10–16+ Foreground Service for JARVIS Autonomous Call & Auto-Pilot Engine.
 * Dynamically computes Android 14/15/16 ForegroundServiceType flags based on currently granted
 * runtime permissions (SPECIAL_USE + MICROPHONE / PHONE_CALL when granted) to prevent
 * SecurityException crashes before onboarding completes.
 */
class JarvisAutonomousCallService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var telephonyManager: TelephonyManager? = null
    private var modernCallback: Any? = null
    @Suppress("DEPRECATION")
    private var legacyListener: PhoneStateListener? = null

    @Volatile
    private var telephonyMonitorRegistered: Boolean = false

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
        promoteToForeground(buildStatusNotification())
        registerTelephonyStateMonitor()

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
        if (!telephonyMonitorRegistered) {
            registerTelephonyStateMonitor()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        unregisterTelephonyStateMonitor()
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

        val candidateTypes = mutableListOf<Int>()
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
                description = "Monitors incoming calls and messages for JARVIS Auto-Pilot"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerTelephonyStateMonitor() {
        if (telephonyMonitorRegistered) return
        val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
        telephonyManager = tm
        val callManager = JarvisCallManager.getInstance(applicationContext)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) {
                        callManager.onCallStateChanged(state, null)
                    }
                }
                tm.registerTelephonyCallback(mainExecutor, cb)
                modernCallback = cb
                telephonyMonitorRegistered = true
            } else {
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                        callManager.onCallStateChanged(state, phoneNumber)
                    }
                }
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
                legacyListener = listener
                telephonyMonitorRegistered = true
            }
        } catch (_: Exception) {
            telephonyMonitorRegistered = false
        }
    }

    private fun unregisterTelephonyStateMonitor() {
        val tm = telephonyManager
        telephonyMonitorRegistered = false
        if (tm == null) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cb = modernCallback as? TelephonyCallback
                if (cb != null) {
                    tm.unregisterTelephonyCallback(cb)
                }
                modernCallback = null
            } else {
                @Suppress("DEPRECATION")
                val listener = legacyListener
                if (listener != null) {
                    @Suppress("DEPRECATION")
                    tm.listen(listener, PhoneStateListener.LISTEN_NONE)
                }
                legacyListener = null
            }
        } catch (_: Exception) {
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
