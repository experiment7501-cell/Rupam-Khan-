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
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.R
import com.jarvis.assistant.autoreply.CallerIntelligencePipeline
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.voice.OnlineConnectivityMonitor
import kotlinx.coroutines.CoroutineExceptionHandler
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
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * JARVIS V7 — Voice-First Smart Phone Guards Foreground Service.
 *
 * Strictly scoped to 3 smart phone guards with zero PIN/biometric lockouts or loud sirens:
 * 1. Charger Guard: monitors charging target % (`80`, `85`, `90`, `95` — default `85%`) and
 *    unexpected disconnect (3s grace), speaking calmly via online Gemini voice.
 * 2. Table Lift Guard: requires >= 2000ms stationary baseline, rejects < 150ms bumps, speaks
 *    ONCE calmly via online Gemini voice on sustained lift (> 300ms), then auto-disarms Table Guard
 *    until re-armed.
 * 3. Local Intruder Selfie: triggered by `SmartGuardDeviceAdminReceiver` after 2 consecutive wrong
 *    lock-screen attempts; saved silently with AES-256-GCM `.jenc` in `.nomedia` private storage.
 */
class SentinelGuardService : Service(), SensorEventListener {

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
            "SentinelGuardService",
            "Isolated coroutine error in Sentinel service",
            throwable
        )
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + exceptionHandler)
    private var powerAndBatteryReceiver: BroadcastReceiver? = null
    private var chargerDisconnectGraceJob: Job? = null
    private var sensorManager: SensorManager? = null
    private var sensorsRegistered: Boolean = false

    @Volatile
    private var latestIsCharging: Boolean = false

    @Volatile
    private var latestTiltDeg: Float = 0f

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        registerSafeSystemReceivers()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action.orEmpty()
        if (!startForegroundSafely()) {
            unregisterMotionSensors()
            stopSelf()
            return START_NOT_STICKY
        }

        when (action) {
            ACTION_ARM_SENTINEL -> {
                val modes = SentinelSecurityStore.getEnabledGuardModes(this)
                armSentinel(this, modes)
                syncMotionSensorsWithState()
            }
            ACTION_DISARM_SENTINEL,
            ACTION_STOP_ALL_IF_IDLE -> {
                attemptDisarm(this)
                unregisterMotionSensors()
                stopSelf()
            }
        }
        refreshNotification()
        return START_STICKY
    }

    override fun onTimeout(startId: Int) {
        stopFromTimeout()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopFromTimeout()
    }

    private fun stopFromTimeout() {
        chargerDisconnectGraceJob?.cancel()
        unregisterMotionSensors()
        unregisterSafeSystemReceivers()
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
        chargerDisconnectGraceJob?.cancel()
        unregisterMotionSensors()
        unregisterSafeSystemReceivers()
        scope.cancel()
        super.onDestroy()
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        val snap = _snapshot.value
        if (snap.lifecycleState != SentinelLifecycleState.ARMED ||
            SentinelGuardMode.TABLE_MOTION_GUARD !in snap.enabledModes ||
            snap.tableGuardAutoDisarmed
        ) {
            unregisterMotionSensors()
            return
        }

        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                val ax = event.values.getOrNull(0) ?: 0f
                val ay = event.values.getOrNull(1) ?: 0f
                val az = event.values.getOrNull(2) ?: 9.81f
                val horiz = sqrt((ax * ax + ay * ay).toDouble()).toFloat()
                latestTiltDeg = Math.toDegrees(atan2(horiz.toDouble(), abs(az).toDouble())).toFloat()
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                val lx = event.values.getOrNull(0) ?: 0f
                val ly = event.values.getOrNull(1) ?: 0f
                val lz = event.values.getOrNull(2) ?: 0f
                val mag = sqrt((lx * lx + ly * ly + lz * lz).toDouble()).toFloat()
                val triggered = onTableLiftSample(
                    context = this,
                    sample = SensorFusionSample(
                        timestampMs = System.currentTimeMillis(),
                        linearAccelMagnitude = mag,
                        tiltDegrees = latestTiltDeg,
                        isCharging = latestIsCharging
                    )
                )
                if (triggered) {
                    syncMotionSensorsWithState()
                    refreshNotification()
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun syncMotionSensorsWithState() {
        val snap = _snapshot.value
        val shouldListen = snap.lifecycleState == SentinelLifecycleState.ARMED &&
            SentinelGuardMode.TABLE_MOTION_GUARD in snap.enabledModes &&
            !snap.tableGuardAutoDisarmed
        if (shouldListen) {
            registerMotionSensors()
        } else {
            unregisterMotionSensors()
        }
    }

    private fun registerMotionSensors() {
        if (sensorsRegistered) return
        runCatching {
            val mgr = sensorManager ?: getSystemService(SensorManager::class.java)?.also { sensorManager = it }
                ?: return
            val linear = mgr.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
            val accel = mgr.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            if (linear != null) {
                mgr.registerListener(this, linear, SensorManager.SENSOR_DELAY_NORMAL)
            }
            if (accel != null) {
                mgr.registerListener(this, accel, SensorManager.SENSOR_DELAY_NORMAL)
            }
            sensorsRegistered = linear != null || accel != null
        }
    }

    private fun unregisterMotionSensors() {
        if (!sensorsRegistered) return
        runCatching { sensorManager?.unregisterListener(this) }
        sensorsRegistered = false
    }

    private fun startForegroundSafely(): Boolean {
        val notification = buildForegroundNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            var fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            return try {
                startForeground(NOTIFICATION_ID, notification, fgsType)
                true
            } catch (e: SecurityException) {
                // Background camera FGS disallowed on Android 14+; retry with SPECIAL_USE only.
                runCatching {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                }.onFailure { fallbackErr ->
                    com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                        "SentinelGuardService",
                        "SPECIAL_USE FGS fallback failed",
                        fallbackErr
                    )
                }.isSuccess
            } catch (e: IllegalStateException) {
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "SentinelGuardService",
                    "startForeground blocked by background restriction",
                    e
                )
                false
            } catch (e: Exception) {
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "SentinelGuardService",
                    "startForeground failed",
                    e
                )
                runCatching {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                }.isSuccess
            }
        } else {
            return runCatching {
                startForeground(NOTIFICATION_ID, notification)
            }.onFailure { e ->
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "SentinelGuardService",
                    "Legacy startForeground failed",
                    e
                )
            }.isSuccess
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "JARVIS Smart Phone Guards",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Charger guard, table lift guard & local intruder selfie protection"
                setShowBadge(false)
            }
            mgr.createNotificationChannel(channel)
        }
    }

    private fun refreshNotification() {
        runCatching {
            val mgr = getSystemService(NotificationManager::class.java)
            mgr?.notify(NOTIFICATION_ID, buildForegroundNotification())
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
        val contentText = when {
            snap.lifecycleState == SentinelLifecycleState.ALERTED ->
                snap.lastEventMessage.ifBlank { "Smart Guard alert" }
            snap.lifecycleState == SentinelLifecycleState.ARMED ->
                "Smart Guards armed (${snap.enabledModes.size} active · target ${snap.chargerTargetPercent}%)"
            else -> "Smart Phone Guards standing by"
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("JARVIS Smart Guards")
            .setContentText(contentText)
            .setOngoing(snap.lifecycleState == SentinelLifecycleState.ARMED)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pi)
        return com.jarvis.assistant.ui.JarvisNotificationBranding.apply(this, builder).build()
    }

    private fun registerSafeSystemReceivers() {
        if (powerAndBatteryReceiver != null) return
        val rx = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent == null) return
                when (intent.action) {
                    Intent.ACTION_POWER_CONNECTED -> {
                        latestIsCharging = true
                        chargerDisconnectGraceJob?.cancel()
                    }
                    Intent.ACTION_POWER_DISCONNECTED -> {
                        latestIsCharging = false
                        handleChargerDisconnectWithGrace()
                    }
                    Intent.ACTION_BATTERY_CHANGED -> {
                        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                        val pct = if (level >= 0) (level * 100) / scale else -1
                        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
                        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                            status == BatteryManager.BATTERY_STATUS_FULL ||
                            plugged != 0
                        latestIsCharging = charging
                        evaluateBatteryUpdate(this@SentinelGuardService, isCharging = charging, batteryPercent = pct)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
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

    private fun handleChargerDisconnectWithGrace() {
        val cur = _snapshot.value
        if (cur.lifecycleState != SentinelLifecycleState.ARMED) return
        if (SentinelGuardMode.CHARGER_GUARD !in cur.enabledModes) return

        chargerDisconnectGraceJob?.cancel()
        chargerDisconnectGraceJob = scope.launch {
            delay(SentinelSensorFusionEngine.DEFAULT_CHARGER_GRACE_MS)
            if (!isActive) return@launch
            val snap = _snapshot.value
            if (snap.lifecycleState == SentinelLifecycleState.ARMED &&
                SentinelGuardMode.CHARGER_GUARD in snap.enabledModes &&
                !latestIsCharging
            ) {
                triggerChargerDisconnectedAlert(this@SentinelGuardService)
                refreshNotification()
            }
        }
    }

    companion object {
        const val CHANNEL_ID = "jarvis_v65_sentinel_guard_channel"
        const val NOTIFICATION_ID = 65001

        const val ACTION_ARM_SENTINEL = "com.jarvis.assistant.sentinel.ACTION_ARM"
        const val ACTION_DISARM_SENTINEL = "com.jarvis.assistant.sentinel.ACTION_DISARM"
        const val ACTION_STOP_ALL_IF_IDLE = "com.jarvis.assistant.sentinel.ACTION_STOP_ALL_IF_IDLE"

        const val EXTRA_OPEN_SECURITY_SHEET = "extra_open_security_sheet"

        private val voiceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val sharedFusionEngine = SentinelSensorFusionEngine()

        private val _snapshot = MutableStateFlow(SentinelRuntimeSnapshot())
        val snapshot: StateFlow<SentinelRuntimeSnapshot> = _snapshot.asStateFlow()

        @Volatile
        var voiceAlertDispatcherOverrideForTesting: ((Context, String, String) -> Boolean)? = null

        fun syncFromStore(context: Context) {
            val appCtx = context.applicationContext
            val modes = SentinelSecurityStore.getEnabledGuardModes(appCtx)
            val target = SentinelSecurityStore.getChargerTargetPercent(appCtx)
            val failedAttempts = SentinelSecurityStore.getFailedUnlockAttempts(appCtx)
            val evidenceCount = SentinelSecurityStore.getIntruderEvidenceRecords(appCtx).size
            _snapshot.value = _snapshot.value.copy(
                enabledModes = modes,
                chargerTargetPercent = target,
                failedUnlockAttempts = failedAttempts,
                evidenceCount = evidenceCount
            )
        }

        fun armSentinel(
            context: Context,
            modes: Set<SentinelGuardMode> = SentinelSecurityStore.getEnabledGuardModes(context)
        ) {
            val appCtx = context.applicationContext
            val safeModes = modes.ifEmpty { setOf(SentinelGuardMode.CHARGER_GUARD) }
            SentinelSecurityStore.setEnabledGuardModes(appCtx, safeModes)
            sharedFusionEngine.reset()
            val target = SentinelSecurityStore.getChargerTargetPercent(appCtx)
            val failedAttempts = SentinelSecurityStore.getFailedUnlockAttempts(appCtx)
            val evidenceCount = SentinelSecurityStore.getIntruderEvidenceRecords(appCtx).size
            _snapshot.value = _snapshot.value.copy(
                lifecycleState = SentinelLifecycleState.ARMED,
                enabledModes = safeModes,
                activeTriggerMode = null,
                chargerTargetPercent = target,
                failedUnlockAttempts = failedAttempts,
                tableGuardAutoDisarmed = false,
                chargerTargetNotifiedThisCycle = false,
                evidenceCount = evidenceCount,
                lastEventMessage = "Smart Guards armed (${safeModes.joinToString { it.displayLabel }})"
            )
        }

        fun updateChargerTargetPercent(context: Context, targetPercent: Int): Int {
            val appCtx = context.applicationContext
            val snapped = SentinelSecurityStore.setChargerTargetPercent(appCtx, targetPercent)
            _snapshot.value = _snapshot.value.copy(
                chargerTargetPercent = snapped,
                chargerTargetNotifiedThisCycle = false,
                lastEventMessage = "Charger target set to $snapped%"
            )
            return snapped
        }

        fun evaluateBatteryUpdate(
            context: Context,
            isCharging: Boolean,
            batteryPercent: Int
        ): Boolean {
            val appCtx = context.applicationContext
            val cur = _snapshot.value
            if (!isCharging && cur.chargerTargetNotifiedThisCycle) {
                _snapshot.value = cur.copy(chargerTargetNotifiedThisCycle = false)
                return false
            }
            if (cur.lifecycleState != SentinelLifecycleState.ARMED) return false
            if (SentinelGuardMode.CHARGER_GUARD !in cur.enabledModes) return false

            val reached = sharedFusionEngine.evaluateChargerTargetReached(
                isCharging = isCharging,
                batteryPercent = batteryPercent,
                targetPercent = cur.chargerTargetPercent,
                alreadyNotifiedThisCycle = cur.chargerTargetNotifiedThisCycle
            )
            if (!reached) return false

            val lang = readLanguageSafely(appCtx)
            val voiceText = buildChargerTargetVoicePrompt(lang, batteryPercent, cur.chargerTargetPercent)
            _snapshot.value = cur.copy(
                chargerTargetNotifiedThisCycle = true,
                activeTriggerMode = SentinelGuardMode.CHARGER_GUARD,
                lastVoiceAlertText = voiceText,
                lastEventMessage = "Battery reached $batteryPercent% (target ${cur.chargerTargetPercent}%)"
            )
            dispatchCalmVoiceAlertAsync(appCtx, voiceText, lang)
            return true
        }

        fun triggerChargerDisconnectedAlert(context: Context) {
            val appCtx = context.applicationContext
            val cur = _snapshot.value
            val lang = readLanguageSafely(appCtx)
            val voiceText = buildChargerDisconnectedVoicePrompt(lang)
            _snapshot.value = cur.copy(
                lifecycleState = SentinelLifecycleState.ALERTED,
                activeTriggerMode = SentinelGuardMode.CHARGER_GUARD,
                lastVoiceAlertText = voiceText,
                lastEventMessage = "Charger disconnected while Charger Guard was armed"
            )
            dispatchCalmVoiceAlertAsync(appCtx, voiceText, lang)
        }

        fun onTableLiftSample(context: Context, sample: SensorFusionSample): Boolean {
            val appCtx = context.applicationContext
            val cur = _snapshot.value
            if (cur.lifecycleState != SentinelLifecycleState.ARMED) return false
            if (SentinelGuardMode.TABLE_MOTION_GUARD !in cur.enabledModes) return false
            if (cur.tableGuardAutoDisarmed) return false

            val verdict = sharedFusionEngine.evaluateSample(
                sample = sample,
                enabledModes = setOf(SentinelGuardMode.TABLE_MOTION_GUARD)
            )
            if (!verdict.triggered || verdict.mode != SentinelGuardMode.TABLE_MOTION_GUARD) {
                return false
            }

            // Speak ONCE calmly via online Gemini voice, then auto-disarm Table Guard until re-armed.
            val lang = readLanguageSafely(appCtx)
            val voiceText = buildTableLiftVoicePrompt(lang)
            val onlyTableGuardEnabled = (cur.enabledModes - SentinelGuardMode.TABLE_MOTION_GUARD).isEmpty()
            val nextLifecycle = if (onlyTableGuardEnabled) {
                SentinelLifecycleState.DISARMED
            } else {
                SentinelLifecycleState.ARMED
            }
            _snapshot.value = cur.copy(
                lifecycleState = nextLifecycle,
                activeTriggerMode = SentinelGuardMode.TABLE_MOTION_GUARD,
                tableGuardAutoDisarmed = true,
                lastVoiceAlertText = voiceText,
                lastEventMessage = "Table Lift Guard spoke once and disarmed until re-armed"
            )
            dispatchCalmVoiceAlertAsync(appCtx, voiceText, lang)
            return true
        }

        fun updateFailedUnlockAttempts(context: Context, failedAttempts: Int) {
            val appCtx = context.applicationContext
            val cur = _snapshot.value
            _snapshot.value = cur.copy(
                failedUnlockAttempts = failedAttempts.coerceAtLeast(0),
                evidenceCount = SentinelSecurityStore.getIntruderEvidenceRecords(appCtx).size
            )
        }

        fun onIntruderEvidenceCaptured(context: Context, failedAttempts: Int) {
            val appCtx = context.applicationContext
            val cur = _snapshot.value
            _snapshot.value = cur.copy(
                activeTriggerMode = SentinelGuardMode.INTRUDER_SELFIE,
                failedUnlockAttempts = failedAttempts,
                evidenceCount = SentinelSecurityStore.getIntruderEvidenceRecords(appCtx).size,
                lastEventMessage = "Local Intruder Selfie encrypted after $failedAttempts failed unlock attempts"
            )
        }

        fun attemptDisarm(context: Context): SmartGuardDisarmResult {
            val appCtx = context.applicationContext
            val cur = _snapshot.value
            sharedFusionEngine.reset()
            val evidenceCount = SentinelSecurityStore.getIntruderEvidenceRecords(appCtx).size
            _snapshot.value = cur.copy(
                lifecycleState = SentinelLifecycleState.DISARMED,
                activeTriggerMode = null,
                tableGuardAutoDisarmed = false,
                chargerTargetNotifiedThisCycle = false,
                evidenceCount = evidenceCount,
                lastEventMessage = "Smart Phone Guards disarmed"
            )
            return SmartGuardDisarmResult(
                allowed = true,
                message = "Smart Phone Guards disarmed."
            )
        }

        fun dispatchCalmVoiceAlertAsync(
            context: Context,
            text: String,
            languageCode: String = readLanguageSafely(context)
        ) {
            val appCtx = context.applicationContext
            val testOverride = voiceAlertDispatcherOverrideForTesting
            if (testOverride != null) {
                runCatching { testOverride.invoke(appCtx, text, languageCode) }
                return
            }
            voiceScope.launch {
                val isOnline = OnlineConnectivityMonitor.isNetworkOnline(appCtx)
                if (!isOnline) return@launch
                runCatching {
                    CallerIntelligencePipeline.getInstance(appCtx)
                        .speakAndAwaitCompletion(
                            text = text,
                            languageCode = languageCode,
                            forInAppAssistant = true
                        )
                }
            }
        }

        private fun readLanguageSafely(context: Context): String = runCatching {
            JarvisSettingsStore.getInstance(context.applicationContext).current.language.wireValue
        }.getOrDefault("english")

        private fun buildChargerTargetVoicePrompt(lang: String, batteryPercent: Int, targetPercent: Int): String =
            when (lang.lowercase()) {
                "hinglish" -> "Battery $batteryPercent percent ho gayi hai, aapke $targetPercent percent target par pahunch gayi. Ab charger nikal sakte ho."
                "banglish" -> "Battery $batteryPercent percent hoye geche, tomar $targetPercent percent target complete. Ekhon charger khule felte paro."
                else -> "Battery is at $batteryPercent percent, reaching your $targetPercent percent target. You can unplug the charger now."
            }

        private fun buildChargerDisconnectedVoicePrompt(lang: String): String =
            when (lang.lowercase()) {
                "hinglish" -> "Phone charger se nikal diya gaya hai jabki Charger Guard on tha."
                "banglish" -> "Charger Guard on thaka obosthay phone charger theke khola hoyeche."
                else -> "Heads up, your phone was unplugged while Charger Guard was armed."
            }

        private fun buildTableLiftVoicePrompt(lang: String): String =
            when (lang.lowercase()) {
                "hinglish" -> "Phone abhi table se uthaya gaya hai. Main Table Guard abhi off kar raha hoon."
                "banglish" -> "Phone table theke tola hoyeche. Ami ekhon Table Guard off kore dichi."
                else -> "Your phone was just picked up from the table. I've disarmed Table Guard for now."
            }

        fun startServiceAction(context: Context, action: String) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, SentinelGuardService::class.java).apply {
                this.action = action
            }
            if (action == ACTION_DISARM_SENTINEL || action == ACTION_STOP_ALL_IF_IDLE) {
                runCatching { appCtx.stopService(intent) }
                return
            }
            runCatching {
                ContextCompat.startForegroundService(appCtx, intent)
            }
        }

        fun resetForTesting() {
            sharedFusionEngine.reset()
            voiceAlertDispatcherOverrideForTesting = null
            _snapshot.value = SentinelRuntimeSnapshot()
        }
    }
}
