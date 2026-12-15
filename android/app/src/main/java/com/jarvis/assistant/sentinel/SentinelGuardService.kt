package com.jarvis.assistant.sentinel

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.R
import com.jarvis.assistant.sos.SosAlertMode
import com.jarvis.assistant.sos.StealthSosEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * JARVIS V6.5 Pillar 1 & 2 — Android 15–17 Compliant Anti-Theft Sentinel & SOS Foreground Service.
 *
 * Enforces:
 * - User-initiated FGS with dynamic `foregroundServiceType` (`SPECIAL_USE`, plus `LOCATION` /
 *   `CAMERA` only when runtime permissions are granted so Android 14–17 never throws SecurityException).
 * - Mute-proof `USAGE_ALARM` / `STREAM_ALARM` 100% siren with a `500ms` volume watchdog that
 *   re-asserts max volume if someone presses Volume Down.
 * - `ContextCompat.registerReceiver(..., ContextCompat.RECEIVER_NOT_EXPORTED)` for charger &
 *   battery receivers with guaranteed unregister in `onDestroy()`.
 * - `<= 5%` Low-Battery Last-Gasp SMS & PC alert dispatch.
 * - Deterministic 5-minute SOS Live Location Ping coroutine ticker (zero 15-min WorkManager clamp).
 */
class SentinelGuardService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fusionEngine = SentinelSensorFusionEngine()
    private var volumeWatchdogJob: Job? = null
    private var sosFiveMinTickerJob: Job? = null
    private var graceCountdownJob: Job? = null
    private var activeSirenRingtone: Ringtone? = null
    private var powerAndBatteryReceiver: BroadcastReceiver? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        registerSafeSystemReceivers()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action.orEmpty()
        startForegroundSafely()

        when (action) {
            ACTION_ARM_SENTINEL -> {
                val modes = SentinelSecurityStore.getEnabledGuardModes(this)
                armSentinel(this, modes)
            }
            ACTION_DISARM_SENTINEL -> {
                val pin = intent?.getStringExtra(EXTRA_MASTER_PIN)
                val bioClass = if (intent?.hasExtra(EXTRA_BIOMETRIC_CLASS) == true) {
                    intent.getIntExtra(EXTRA_BIOMETRIC_CLASS, 0)
                } else {
                    null
                }
                val result = attemptDisarm(this, biometricClassUsed = bioClass, masterPinInput = pin)
                if (result.allowed && !StealthSosEngine.state.value.active) {
                    stopSirenAndWatchdog()
                    stopSelf()
                }
            }
            ACTION_START_SOS_TICKER -> {
                startDeterministicFiveMinuteSosTicker()
                if (StealthSosEngine.state.value.alertMode == SosAlertMode.LOUD_PANIC &&
                    !StealthSosEngine.state.value.covertDuressMode
                ) {
                    startMuteProofSirenAndWatchdog()
                }
            }
            ACTION_SILENCE_SIREN_ONLY -> {
                stopSirenAndWatchdog()
            }
            ACTION_STOP_ALL_IF_IDLE -> {
                if (_snapshot.value.lifecycleState == SentinelLifecycleState.DISARMED &&
                    !StealthSosEngine.state.value.active
                ) {
                    stopSirenAndWatchdog()
                    stopSelf()
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopSirenAndWatchdog()
        graceCountdownJob?.cancel()
        sosFiveMinTickerJob?.cancel()
        unregisterSafeSystemReceivers()
        scope.cancel()
        super.onDestroy()
    }

    private fun startForegroundSafely() {
        val notification = buildForegroundNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            var fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            ) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            runCatching {
                startForeground(NOTIFICATION_ID, notification, fgsType)
            }.onFailure {
                startForeground(NOTIFICATION_ID, notification)
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "JARVIS Sentinel & Safety Guard",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active anti-theft protection and emergency safety guard"
                setShowBadge(false)
            }
            mgr.createNotificationChannel(channel)
        }
    }

    private fun buildForegroundNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN_SECURITY_SHEET, true)
        }
        val pi = PendingIntent.getActivity(
            this,
            6501,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val snap = _snapshot.value
        val sos = StealthSosEngine.state.value
        val contentText = when {
            snap.alarmActive -> "Anti-theft alarm active — authenticate to disarm"
            sos.active && !sos.uiMaskedAsSafe -> "Emergency Safety Guard active"
            snap.lifecycleState == SentinelLifecycleState.ARMED ->
                "Sentinel armed (${snap.enabledModes.size} guards active)"
            else -> "JARVIS Security Guard ready"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("JARVIS Sentinel")
            .setContentText(contentText)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pi)
            .build()
    }

    private fun registerSafeSystemReceivers() {
        if (powerAndBatteryReceiver != null) return
        val rx = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent == null) return
                when (intent.action) {
                    Intent.ACTION_POWER_DISCONNECTED -> {
                        handleChargerDisconnect()
                    }
                    Intent.ACTION_BATTERY_CHANGED -> {
                        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                        val pct = if (level >= 0) (level * 100) / scale else -1
                        if (pct in 0..StealthSosEngine.LOW_BATTERY_LAST_GASP_THRESHOLD_PERCENT) {
                            handleLowBatteryLastGasp(pct)
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                rx,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            powerAndBatteryReceiver = rx
        }
    }

    private fun unregisterSafeSystemReceivers() {
        val rx = powerAndBatteryReceiver ?: return
        runCatching { unregisterReceiver(rx) }
        powerAndBatteryReceiver = null
    }

    private fun handleChargerDisconnect() {
        val cur = _snapshot.value
        if (cur.lifecycleState != SentinelLifecycleState.ARMED) return
        if (SentinelGuardMode.CHARGER_GUARD !in cur.enabledModes) return
        beginGraceThenTriggerAlarm(SentinelGuardMode.CHARGER_GUARD, SentinelSensorFusionEngine.DEFAULT_CHARGER_GRACE_MS)
    }

    private fun beginGraceThenTriggerAlarm(mode: SentinelGuardMode, graceMs: Long) {
        graceCountdownJob?.cancel()
        _snapshot.value = _snapshot.value.copy(
            lifecycleState = SentinelLifecycleState.GRACE_COUNTDOWN,
            activeTriggerMode = mode,
            graceRemainingMs = graceMs,
            lastEventMessage = "${mode.displayLabel} triggered — disarm within ${graceMs / 1000}s"
        )
        graceCountdownJob = scope.launch {
            var remaining = graceMs
            while (isActive && remaining > 0L && _snapshot.value.lifecycleState == SentinelLifecycleState.GRACE_COUNTDOWN) {
                delay(250L)
                remaining = (remaining - 250L).coerceAtLeast(0L)
                _snapshot.value = _snapshot.value.copy(graceRemainingMs = remaining)
            }
            if (_snapshot.value.lifecycleState == SentinelLifecycleState.GRACE_COUNTDOWN) {
                triggerAlarmNow(this@SentinelGuardService, mode)
                startMuteProofSirenAndWatchdog()
            }
        }
    }

    private fun startMuteProofSirenAndWatchdog() {
        volumeWatchdogJob?.cancel()
        runCatching {
            val audioManager = getSystemService(AudioManager::class.java)
            if (audioManager != null) {
                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                audioManager.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)
            }
            val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            if (alarmUri != null) {
                val ringtone = RingtoneManager.getRingtone(applicationContext, alarmUri)
                if (ringtone != null) {
                    ringtone.audioAttributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        ringtone.isLooping = true
                    }
                    ringtone.play()
                    activeSirenRingtone = ringtone
                }
            }
        }

        // 500ms mute-proof volume watchdog — re-asserts 100% STREAM_ALARM if Volume Down is pressed
        volumeWatchdogJob = scope.launch {
            val audioManager = getSystemService(AudioManager::class.java)
            while (isActive && (_snapshot.value.alarmActive || (StealthSosEngine.state.value.active && StealthSosEngine.state.value.alertMode == SosAlertMode.LOUD_PANIC && !StealthSosEngine.state.value.covertDuressMode))) {
                runCatching {
                    if (audioManager != null) {
                        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                        if (audioManager.getStreamVolume(AudioManager.STREAM_ALARM) < maxVol) {
                            audioManager.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)
                            _snapshot.value = _snapshot.value.copy(
                                sirenVolumeWatchdogCount = _snapshot.value.sirenVolumeWatchdogCount + 1
                            )
                        }
                    }
                }
                delay(VOLUME_WATCHDOG_INTERVAL_MS)
            }
        }
    }

    private fun stopSirenAndWatchdog() {
        volumeWatchdogJob?.cancel()
        volumeWatchdogJob = null
        runCatching { activeSirenRingtone?.stop() }
        activeSirenRingtone = null
    }

    private fun startDeterministicFiveMinuteSosTicker() {
        if (sosFiveMinTickerJob?.isActive == true) return
        sosFiveMinTickerJob = scope.launch {
            while (isActive && StealthSosEngine.state.value.active) {
                delay(StealthSosEngine.LIVE_LOCATION_PING_INTERVAL_MS)
                if (StealthSosEngine.state.value.active) {
                    StealthSosEngine.dispatchPeriodicFiveMinutePing(applicationContext)
                }
            }
        }
    }

    private fun handleLowBatteryLastGasp(batteryPercent: Int) {
        if (StealthSosEngine.state.value.active) {
            StealthSosEngine.onLowBatteryLastGasp(this, batteryPercent)
        }
        val snap = _snapshot.value
        if (snap.alarmActive && !snap.lastGaspSent) {
            _snapshot.value = snap.copy(
                lastGaspSent = true,
                lastEventMessage = "Low-battery ($batteryPercent%) Last-Gasp beacon dispatched"
            )
            StealthSosEngine.triggerSos(
                context = this,
                source = com.jarvis.assistant.sos.SosTriggerSource.MANUAL_SETTINGS_PANEL,
                explicitMode = SosAlertMode.SILENT_STEALTH,
                batteryPercent = batteryPercent
            )
        }
    }

    companion object {
        const val CHANNEL_ID = "jarvis_v65_sentinel_guard_channel"
        const val NOTIFICATION_ID = 65001
        const val VOLUME_WATCHDOG_INTERVAL_MS = 500L

        const val ACTION_ARM_SENTINEL = "com.jarvis.assistant.sentinel.ACTION_ARM"
        const val ACTION_DISARM_SENTINEL = "com.jarvis.assistant.sentinel.ACTION_DISARM"
        const val ACTION_START_SOS_TICKER = "com.jarvis.assistant.sentinel.ACTION_START_SOS_TICKER"
        const val ACTION_SILENCE_SIREN_ONLY = "com.jarvis.assistant.sentinel.ACTION_SILENCE_SIREN_ONLY"
        const val ACTION_STOP_ALL_IF_IDLE = "com.jarvis.assistant.sentinel.ACTION_STOP_ALL_IF_IDLE"

        const val EXTRA_MASTER_PIN = "extra_master_pin"
        const val EXTRA_BIOMETRIC_CLASS = "extra_biometric_class"
        const val EXTRA_OPEN_SECURITY_SHEET = "extra_open_security_sheet"

        private val _snapshot = MutableStateFlow(SentinelRuntimeSnapshot())
        val snapshot: StateFlow<SentinelRuntimeSnapshot> = _snapshot.asStateFlow()

        fun armSentinel(context: Context, modes: Set<SentinelGuardMode> = SentinelSecurityStore.getEnabledGuardModes(context)) {
            val safeModes = modes.ifEmpty { setOf(SentinelGuardMode.CHARGER_GUARD) }
            SentinelSecurityStore.setEnabledGuardModes(context, safeModes)
            _snapshot.value = _snapshot.value.copy(
                lifecycleState = SentinelLifecycleState.ARMED,
                enabledModes = safeModes,
                activeTriggerMode = null,
                graceRemainingMs = 0L,
                alarmActive = false,
                evidenceCount = SentinelSecurityStore.getIntruderEvidenceRecords(context).size,
                lastEventMessage = "Sentinel armed (${safeModes.joinToString { it.displayLabel }})"
            )
        }

        fun triggerAlarmNow(
            context: Context,
            mode: SentinelGuardMode,
            latitude: Double? = null,
            longitude: Double? = null,
            batteryPercent: Int = -1
        ) {
            val pcDispatched = runCatching {
                val args = JSONObject()
                    .put("event_type", "SENTINEL_${mode.wireValue}")
                    .put("alert_mode", "LOUD_ALARM")
                    .put("battery_percent", batteryPercent)
                    .put("timestamp_utc_ms", System.currentTimeMillis())
                if (latitude != null && longitude != null) {
                    args.put("latitude", latitude).put("longitude", longitude)
                }
                com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel.getInstance(context.applicationContext)
                    .enqueueOrSendPriorityAction("sentinel_pc_alert", args)
                true
            }.getOrDefault(false)

            _snapshot.value = _snapshot.value.copy(
                lifecycleState = SentinelLifecycleState.ALARM_TRIGGERED,
                activeTriggerMode = mode,
                graceRemainingMs = 0L,
                alarmActive = true,
                pcAlertDispatched = pcDispatched,
                evidenceCount = SentinelSecurityStore.getIntruderEvidenceRecords(context).size,
                lastEventMessage = "${mode.displayLabel} ALARM TRIGGERED — strong biometric or Master PIN required"
            )
        }

        fun attemptDisarm(
            context: Context,
            biometricClassUsed: Int? = null,
            masterPinInput: String? = null
        ): DisarmAuthResult {
            val cur = _snapshot.value
            val result = SentinelDisarmAuthenticator.evaluateDisarmAttempt(
                context = context,
                lifecycleState = cur.lifecycleState,
                biometricClassUsed = biometricClassUsed,
                masterPinInput = masterPinInput
            )
            if (result.allowed) {
                _snapshot.value = cur.copy(
                    lifecycleState = SentinelLifecycleState.DISARMED,
                    activeTriggerMode = null,
                    graceRemainingMs = 0L,
                    alarmActive = false,
                    lastEventMessage = result.message
                )
            } else {
                _snapshot.value = cur.copy(lastEventMessage = result.message)
            }
            return result
        }

        fun enforceMuteProofAlarmVolume(audioManager: AudioManager): Boolean {
            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val curVol = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
            if (curVol < maxVol) {
                audioManager.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)
                _snapshot.value = _snapshot.value.copy(
                    sirenVolumeWatchdogCount = _snapshot.value.sirenVolumeWatchdogCount + 1
                )
                return true
            }
            return false
        }

        fun startServiceAction(context: Context, action: String) {
            val intent = Intent(context.applicationContext, SentinelGuardService::class.java).apply {
                this.action = action
            }
            runCatching {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            }
        }

        fun resetForTesting() {
            _snapshot.value = SentinelRuntimeSnapshot()
        }
    }
}
