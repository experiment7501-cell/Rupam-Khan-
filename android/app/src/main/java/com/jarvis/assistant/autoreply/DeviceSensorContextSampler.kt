package com.jarvis.assistant.autoreply

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import androidx.compose.runtime.Immutable
import com.jarvis.assistant.context.JarvisContextEngine
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.sqrt

enum class SensorEnvironmentState(val wireValue: String, val displayLabel: String) {
    IN_POCKET_OR_FACEDOWN("in_pocket_or_facedown", "In pocket / face-down"),
    DARK_RESTING_ENVIRONMENT("dark_resting", "Dark resting environment"),
    VISIBLE_OPEN_ENVIRONMENT("visible_open", "Visible / open")
}

enum class SensorMotionState(val wireValue: String, val displayLabel: String) {
    STATIONARY_FLAT_ON_DESK("stationary_flat_on_desk", "Flat on desk"),
    HANDHELD_ACTIVE("handheld_active", "Handheld / active"),
    WALKING_OR_MOVING("walking_or_moving", "Walking / moving"),
    VEHICLE_MOTION_HINT("vehicle_motion_hint", "In transit hint")
}

enum class SensorDeviceAudioState(val wireValue: String, val displayLabel: String) {
    ON_VOICE_OR_VOIP_CALL("on_voice_or_voip_call", "On call"),
    BT_AUDIO_CONNECTED("bt_audio_connected", "Bluetooth audio"),
    SCREEN_OFF_LOCKED("screen_off_locked", "Screen off / locked"),
    FULLSCREEN_GAMING_OR_MEDIA("fullscreen_gaming_or_media", "Gaming / video"),
    ACTIVE_INTERACTIVE("active_interactive", "Screen active")
}

@Immutable
data class SensorCapabilityStatus(
    val hasAccelerometer: Boolean = false,
    val hasLinearAcceleration: Boolean = false,
    val hasProximity: Boolean = false,
    val hasLight: Boolean = false,
    val hasStepDetector: Boolean = false
) {
    val activeSensorCount: Int
        get() = listOf(hasAccelerometer, hasLinearAcceleration, hasProximity, hasLight, hasStepDetector).count { it }

    val hardwareSummary: String
        get() = buildList {
            if (hasAccelerometer) add("Accelerometer")
            if (hasProximity) add("Proximity")
            if (hasLight) add("Ambient Light")
            if (hasLinearAcceleration) add("Linear Accel")
            if (hasStepDetector) add("Step Detector")
        }.joinToString(" · ").ifEmpty { "Basic OS Telemetry" }
}

@Immutable
data class SensorContextSnapshot(
    val enabled: Boolean = true,
    val environmentState: SensorEnvironmentState = SensorEnvironmentState.VISIBLE_OPEN_ENVIRONMENT,
    val motionState: SensorMotionState = SensorMotionState.STATIONARY_FLAT_ON_DESK,
    val deviceAudioState: SensorDeviceAudioState = SensorDeviceAudioState.ACTIVE_INTERACTIVE,
    val proximityNear: Boolean = false,
    val proximityState: ProximityReadState = ProximityReadState.UNKNOWN,
    val proximityValue: Float = -1f,
    val proximityMaxRange: Float = -1f,
    val ambientLux: Float = -1f,
    val accelVariance: Float = 0f,
    val zAxisGravityFraction: Float = 0f,
    val batteryPercent: Int = -1,
    val isCharging: Boolean = false,
    val isScreenOn: Boolean = true,
    val isLocked: Boolean = false,
    val activeAppCategory: String = "idle",
    val situationalTag: String = "",
    val sampledAtMs: Long = 0L
) {
    fun formatProximityDiagnostic(): String {
        val raw = if (proximityValue >= 0f && proximityMaxRange > 0f) {
            " (${String.format(java.util.Locale.US, "%.1f/%.1f", proximityValue, proximityMaxRange)})"
        } else ""
        return "Prox=${proximityState.name}$raw"
    }
    fun toSoftPromptHint(): String {
        if (!enabled) return ""
        val hints = mutableListOf<String>()
        when (deviceAudioState) {
            SensorDeviceAudioState.ON_VOICE_OR_VOIP_CALL -> hints.add("Phone/VoIP call audio active")
            SensorDeviceAudioState.BT_AUDIO_CONNECTED -> hints.add("Bluetooth audio headset/car audio connected")
            SensorDeviceAudioState.FULLSCREEN_GAMING_OR_MEDIA -> hints.add("Foreground gaming or video playback active")
            SensorDeviceAudioState.SCREEN_OFF_LOCKED -> hints.add("Device screen off / locked")
            SensorDeviceAudioState.ACTIVE_INTERACTIVE -> Unit
        }
        when (environmentState) {
            SensorEnvironmentState.IN_POCKET_OR_FACEDOWN -> {
                if (zAxisGravityFraction <= -0.78f && isFaceDownStrong()) {
                    hints.add("Proximity covered and phone likely face-down")
                } else {
                    hints.add("Proximity covered (likely in pocket or face-down)")
                }
            }
            SensorEnvironmentState.DARK_RESTING_ENVIRONMENT -> {
                hints.add("Low ambient light and phone stationary")
            }
            SensorEnvironmentState.VISIBLE_OPEN_ENVIRONMENT -> Unit
        }
        when (motionState) {
            SensorMotionState.WALKING_OR_MOVING -> hints.add("Light walking/movement vibration detected")
            SensorMotionState.VEHICLE_MOTION_HINT -> hints.add("Transit/navigation motion cue")
            SensorMotionState.STATIONARY_FLAT_ON_DESK -> hints.add("Phone resting flat on surface")
            SensorMotionState.HANDHELD_ACTIVE -> Unit
        }
        if (batteryPercent in 1..15 && !isCharging) {
            hints.add("Battery low ($batteryPercent%)")
        }
        if (hints.isEmpty()) return ""
        return "Soft hardware telemetry (unconfirmed hint only; NEVER overrides configured AvailabilityStatus): " +
            hints.joinToString("; ")
    }

    private fun isFaceDownStrong(): Boolean = zAxisGravityFraction <= -0.78f
}

/**
 * Zero-battery-drain event-driven hardware sensor & OS context sampler.
 * Strictly NEVER runs continuous background polling; registers transient sensor listeners
 * ONLY for ~300–400ms on incoming notification bursts when enabled, and immediately unregisters
 * them in `finally`.
 */
enum class ProximityReadState {
    NEAR,
    FAR,
    UNKNOWN
}

object DeviceSensorContextSampler {

    internal const val SAMPLE_BURST_TIMEOUT_MS = 650L
    private const val MIN_ACCEL_SAMPLES_BEFORE_EARLY_FINISH = 5

    @Volatile
    internal var samplerOverrideForTesting: ((context: Context, enabled: Boolean, nowMs: Long) -> SensorContextSnapshot)? = null

    fun clearForTesting() {
        samplerOverrideForTesting = null
    }

    @JvmStatic
    fun inspectHardwareCapabilities(context: Context): SensorCapabilityStatus {
        val sm = runCatching {
            context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        }.getOrNull() ?: return SensorCapabilityStatus()

        return SensorCapabilityStatus(
            hasAccelerometer = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null,
            hasLinearAcceleration = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) != null,
            hasProximity = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY) != null,
            hasLight = sm.getDefaultSensor(Sensor.TYPE_LIGHT) != null,
            hasStepDetector = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null
        )
    }

    suspend fun sampleOnDemand(
        context: Context,
        enabled: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): SensorContextSnapshot {
        samplerOverrideForTesting?.let { override ->
            return override(context, enabled, nowMs)
        }
        val appCtx = context.applicationContext
        val osSignals = readOsTelemetry(appCtx)

        if (!enabled) {
            return SensorContextSnapshot(
                enabled = false,
                environmentState = SensorEnvironmentState.VISIBLE_OPEN_ENVIRONMENT,
                motionState = SensorMotionState.STATIONARY_FLAT_ON_DESK,
                deviceAudioState = if (osSignals.isInVoiceOrVoipCall) {
                    SensorDeviceAudioState.ON_VOICE_OR_VOIP_CALL
                } else if (!osSignals.isScreenOn || osSignals.isLocked) {
                    SensorDeviceAudioState.SCREEN_OFF_LOCKED
                } else {
                    SensorDeviceAudioState.ACTIVE_INTERACTIVE
                },
                batteryPercent = osSignals.batteryPercent,
                isCharging = osSignals.isCharging,
                isScreenOn = osSignals.isScreenOn,
                isLocked = osSignals.isLocked,
                activeAppCategory = osSignals.activeAppCategory,
                situationalTag = "",
                sampledAtMs = nowMs
            )
        }

        val hardwareReadings = sampleHardwareSensorsBurst(appCtx)
        return classifySnapshot(
            enabled = true,
            proximityNear = hardwareReadings.proximityNear,
            proximityState = hardwareReadings.proximityState,
            proximityValue = hardwareReadings.proximityValue,
            proximityMaxRange = hardwareReadings.proximityMaxRange,
            ambientLux = hardwareReadings.ambientLux,
            accelVariance = hardwareReadings.accelVariance,
            linearVariance = hardwareReadings.linearVariance,
            stepDetected = hardwareReadings.stepDetected,
            zAxisGravityFraction = hardwareReadings.zAxisGravityFraction,
            isScreenOn = osSignals.isScreenOn,
            isLocked = osSignals.isLocked,
            isInVoiceOrVoipCall = osSignals.isInVoiceOrVoipCall,
            isBluetoothAudioConnected = osSignals.isBluetoothAudioConnected,
            activeAppCategory = osSignals.activeAppCategory,
            batteryPercent = osSignals.batteryPercent,
            isCharging = osSignals.isCharging,
            sampledAtMs = nowMs
        )
    }

    @JvmStatic
    fun classifySnapshot(
        enabled: Boolean = true,
        proximityNear: Boolean,
        ambientLux: Float,
        accelVariance: Float,
        linearVariance: Float = 0f,
        stepDetected: Boolean = false,
        zAxisGravityFraction: Float = 0f,
        isScreenOn: Boolean,
        isLocked: Boolean,
        isInVoiceOrVoipCall: Boolean,
        isBluetoothAudioConnected: Boolean,
        activeAppCategory: String,
        batteryPercent: Int = -1,
        isCharging: Boolean = false,
        sampledAtMs: Long = System.currentTimeMillis(),
        proximityState: ProximityReadState = if (proximityNear) ProximityReadState.NEAR else ProximityReadState.UNKNOWN,
        proximityValue: Float = -1f,
        proximityMaxRange: Float = -1f
    ): SensorContextSnapshot {
        if (!enabled) {
            return SensorContextSnapshot(
                enabled = false,
                batteryPercent = batteryPercent,
                isCharging = isCharging,
                isScreenOn = isScreenOn,
                isLocked = isLocked,
                activeAppCategory = activeAppCategory,
                situationalTag = "",
                sampledAtMs = sampledAtMs
            )
        }

        val combinedMotionVariance = maxOf(accelVariance, linearVariance)
        val isFlatOnDesk = abs(zAxisGravityFraction) >= 0.85f && combinedMotionVariance < 0.08f
        val isFaceDown = proximityNear && zAxisGravityFraction <= -0.78f && combinedMotionVariance < 0.12f
        val multiSensorPocket = (proximityNear && (ambientLux < 0f || ambientLux <= 15f)) ||
            (ambientLux in 0f..3.0f && (!isScreenOn || isLocked) && combinedMotionVariance >= 0.15f)

        val environmentState = when {
            multiSensorPocket || isFaceDown -> SensorEnvironmentState.IN_POCKET_OR_FACEDOWN
            ambientLux in 0f..5.0f && combinedMotionVariance < 0.10f && (!isScreenOn || isLocked) ->
                SensorEnvironmentState.DARK_RESTING_ENVIRONMENT
            else -> SensorEnvironmentState.VISIBLE_OPEN_ENVIRONMENT
        }

        val motionState = when {
            activeAppCategory == "driving_navigation" -> SensorMotionState.VEHICLE_MOTION_HINT
            stepDetected || combinedMotionVariance >= 0.45f -> SensorMotionState.WALKING_OR_MOVING
            isFlatOnDesk || combinedMotionVariance < 0.06f -> SensorMotionState.STATIONARY_FLAT_ON_DESK
            else -> SensorMotionState.HANDHELD_ACTIVE
        }

        val deviceAudioState = when {
            isInVoiceOrVoipCall -> SensorDeviceAudioState.ON_VOICE_OR_VOIP_CALL
            isBluetoothAudioConnected -> SensorDeviceAudioState.BT_AUDIO_CONNECTED
            activeAppCategory == "gaming" || activeAppCategory == "video_streaming" ->
                SensorDeviceAudioState.FULLSCREEN_GAMING_OR_MEDIA
            !isScreenOn || isLocked -> SensorDeviceAudioState.SCREEN_OFF_LOCKED
            else -> SensorDeviceAudioState.ACTIVE_INTERACTIVE
        }

        val situationalTag = buildSituationalTag(
            environmentState = environmentState,
            motionState = motionState,
            deviceAudioState = deviceAudioState,
            isFaceDown = isFaceDown
        )

        return SensorContextSnapshot(
            enabled = true,
            environmentState = environmentState,
            motionState = motionState,
            deviceAudioState = deviceAudioState,
            proximityNear = proximityNear,
            proximityState = proximityState,
            proximityValue = proximityValue,
            proximityMaxRange = proximityMaxRange,
            ambientLux = ambientLux,
            accelVariance = combinedMotionVariance,
            zAxisGravityFraction = zAxisGravityFraction,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            isScreenOn = isScreenOn,
            isLocked = isLocked,
            activeAppCategory = activeAppCategory,
            situationalTag = situationalTag,
            sampledAtMs = sampledAtMs
        )
    }

    @JvmStatic
    fun buildSituationalTag(
        environmentState: SensorEnvironmentState,
        motionState: SensorMotionState,
        deviceAudioState: SensorDeviceAudioState,
        isFaceDown: Boolean = false
    ): String {
        return when {
            deviceAudioState == SensorDeviceAudioState.ON_VOICE_OR_VOIP_CALL -> "On a call"
            deviceAudioState == SensorDeviceAudioState.FULLSCREEN_GAMING_OR_MEDIA -> "Gaming / Video"
            deviceAudioState == SensorDeviceAudioState.BT_AUDIO_CONNECTED -> "BT audio"
            motionState == SensorMotionState.VEHICLE_MOTION_HINT -> "In transit"
            environmentState == SensorEnvironmentState.IN_POCKET_OR_FACEDOWN -> {
                if (isFaceDown) "Phone face-down" else "In pocket"
            }
            motionState == SensorMotionState.WALKING_OR_MOVING -> "Walking"
            environmentState == SensorEnvironmentState.DARK_RESTING_ENVIRONMENT -> "Dark · Resting"
            motionState == SensorMotionState.STATIONARY_FLAT_ON_DESK &&
                deviceAudioState == SensorDeviceAudioState.SCREEN_OFF_LOCKED -> "Flat on desk"
            deviceAudioState == SensorDeviceAudioState.SCREEN_OFF_LOCKED -> "Screen locked"
            else -> ""
        }
    }

    private data class OsTelemetrySignals(
        val isScreenOn: Boolean,
        val isLocked: Boolean,
        val isInVoiceOrVoipCall: Boolean,
        val isBluetoothAudioConnected: Boolean,
        val activeAppCategory: String,
        val batteryPercent: Int,
        val isCharging: Boolean
    )

    private data class HardwareSensorReadings(
        val proximityNear: Boolean = false,
        val proximityState: ProximityReadState = ProximityReadState.UNKNOWN,
        val proximityValue: Float = -1f,
        val proximityMaxRange: Float = -1f,
        val ambientLux: Float = -1f,
        val accelVariance: Float = 0f,
        val linearVariance: Float = 0f,
        val stepDetected: Boolean = false,
        val zAxisGravityFraction: Float = 0f
    )

    private fun readOsTelemetry(context: Context): OsTelemetrySignals {
        val isScreenOn = runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isInteractive ?: false
        }.getOrDefault(false)

        val isLocked = runCatching {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.isKeyguardLocked ?: !isScreenOn
        }.getOrDefault(!isScreenOn)

        val audioManager = runCatching {
            context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }.getOrNull()

        val audioMode = runCatching { audioManager?.mode ?: AudioManager.MODE_NORMAL }.getOrDefault(AudioManager.MODE_NORMAL)
        val isInCall = audioMode == AudioManager.MODE_IN_CALL ||
            audioMode == AudioManager.MODE_IN_COMMUNICATION ||
            audioMode == AudioManager.MODE_RINGTONE

        val isBtAudio = runCatching {
            if (audioManager == null) {
                false
            } else {
                val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                outputs.any { device ->
                    device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            (device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                                device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
                }
            }
        }.getOrDefault(false)

        var batteryPct = -1
        var isCharging = false
        runCatching {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            if (pct in 0..100) batteryPct = pct
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (intent != null) {
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
                if (batteryPct < 0) {
                    val lvl = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    if (lvl >= 0 && scale > 0) {
                        batteryPct = ((lvl * 100f) / scale).toInt().coerceIn(0, 100)
                    }
                }
            }
        }

        val phase1Snap = runCatching { JarvisContextEngine.getInstanceOrNull()?.contextSnapshot?.value }.getOrNull()
        val fgPkg = phase1Snap?.activeAppPackage.orEmpty().trim()
        val activeCategory = classifyForegroundPackage(fgPkg, isScreenOn, isLocked)

        return OsTelemetrySignals(
            isScreenOn = isScreenOn,
            isLocked = isLocked,
            isInVoiceOrVoipCall = isInCall,
            isBluetoothAudioConnected = isBtAudio,
            activeAppCategory = activeCategory,
            batteryPercent = batteryPct,
            isCharging = isCharging
        )
    }

    private fun classifyForegroundPackage(fgPkg: String, isScreenOn: Boolean, isLocked: Boolean): String {
        if (!isScreenOn || isLocked || fgPkg.isBlank()) return "idle"
        val lower = fgPkg.lowercase()
        return when {
            lower in setOf("com.google.android.apps.maps", "com.waze", "com.ubercab.driver", "com.olacabs.oladriver") ->
                "driving_navigation"
            lower in setOf(
                "com.google.android.youtube", "com.netflix.mediaclient", "com.amazon.avod.thirdpartyclient",
                "in.startv.hotstar", "com.jio.media.ondemand", "tv.twitch.android.app", "org.videolan.vlc"
            ) -> "video_streaming"
            listOf("pubg", "bgmi", "freefire", "codm", "callofduty", "minecraft", "roblox", "genshin", "valorant")
                .any { lower.contains(it) } -> "gaming"
            else -> "active_other"
        }
    }

    private suspend fun sampleHardwareSensorsBurst(context: Context): HardwareSensorReadings {
        val sm = runCatching {
            context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        }.getOrNull() ?: return HardwareSensorReadings()

        val accelSensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val linearSensor = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        val proximitySensor = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        val lightSensor = sm.getDefaultSensor(Sensor.TYPE_LIGHT)
        val stepSensor = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)

        if (accelSensor == null && linearSensor == null && proximitySensor == null && lightSensor == null && stepSensor == null) {
            return HardwareSensorReadings()
        }

        val lock = Any()
        var proximityNear = false
        var proximityState = ProximityReadState.UNKNOWN
        var proximityValue = -1f
        var proximityMaxRange = proximitySensor?.maximumRange ?: -1f
        var proximityRead = proximitySensor == null
        var ambientLux = -1f
        var lightRead = lightSensor == null
        var stepDetected = false
        val accelMagnitudes = mutableListOf<Float>()
        val zFractions = mutableListOf<Float>()
        val linearMagnitudes = mutableListOf<Float>()

        var handlerThread: HandlerThread? = null
        var listener: SensorEventListener? = null

        try {
            val ht = HandlerThread("JarvisSensorBurst").apply { start() }
            handlerThread = ht
            val handler = Handler(ht.looper)

            withTimeoutOrNull(SAMPLE_BURST_TIMEOUT_MS) {
                suspendCancellableCoroutine<Unit> { cont ->
                    val finished = AtomicBoolean(false)

                    fun finishNow() {
                        if (finished.compareAndSet(false, true) && cont.isActive) {
                            cont.resume(Unit)
                        }
                    }

                    val l = object : SensorEventListener {
                        override fun onSensorChanged(event: SensorEvent?) {
                            if (event == null || finished.get()) return
                            var readyToComplete = false
                            synchronized(lock) {
                                when (event.sensor.type) {
                                    Sensor.TYPE_PROXIMITY -> {
                                        val dist = event.values.firstOrNull() ?: Float.NaN
                                        val maxRange = event.sensor.maximumRange.coerceAtLeast(0.5f)
                                        proximityMaxRange = maxRange
                                        if (!dist.isNaN() && dist >= 0f) {
                                            proximityValue = dist
                                            proximityNear = dist < minOf(5.0f, maxRange)
                                            proximityState = if (proximityNear) ProximityReadState.NEAR else ProximityReadState.FAR
                                            proximityRead = true
                                        }
                                    }
                                    Sensor.TYPE_LIGHT -> {
                                        ambientLux = event.values.firstOrNull() ?: -1f
                                        lightRead = true
                                    }
                                    Sensor.TYPE_STEP_DETECTOR -> {
                                        stepDetected = true
                                    }
                                    Sensor.TYPE_ACCELEROMETER -> {
                                        if (event.values.size >= 3) {
                                            val x = event.values[0]
                                            val y = event.values[1]
                                            val z = event.values[2]
                                            val mag = sqrt(x * x + y * y + z * z)
                                            accelMagnitudes.add(mag)
                                            if (mag > 0.5f) {
                                                zFractions.add((z / mag).coerceIn(-1f, 1f))
                                            }
                                        }
                                    }
                                    Sensor.TYPE_LINEAR_ACCELERATION -> {
                                        if (event.values.size >= 3) {
                                            val x = event.values[0]
                                            val y = event.values[1]
                                            val z = event.values[2]
                                            linearMagnitudes.add(sqrt(x * x + y * y + z * z))
                                        }
                                    }
                                }
                                val enoughAccel = accelSensor == null || accelMagnitudes.size >= MIN_ACCEL_SAMPLES_BEFORE_EARLY_FINISH
                                readyToComplete = proximityRead && lightRead && enoughAccel
                            }
                            if (readyToComplete) {
                                finishNow()
                            }
                        }

                        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                    }
                    listener = l

                    accelSensor?.let { sm.registerListener(l, it, SensorManager.SENSOR_DELAY_GAME, handler) }
                    linearSensor?.let { sm.registerListener(l, it, SensorManager.SENSOR_DELAY_GAME, handler) }
                    proximitySensor?.let { sm.registerListener(l, it, SensorManager.SENSOR_DELAY_FASTEST, handler) }
                    lightSensor?.let { sm.registerListener(l, it, SensorManager.SENSOR_DELAY_FASTEST, handler) }
                    stepSensor?.let { sm.registerListener(l, it, SensorManager.SENSOR_DELAY_FASTEST, handler) }

                    cont.invokeOnCancellation {
                        runCatching { sm.unregisterListener(l) }
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            listener?.let { l ->
                runCatching { sm.unregisterListener(l) }
            }
            runCatching { handlerThread?.quitSafely() }
        }

        return synchronized(lock) {
            HardwareSensorReadings(
                proximityNear = proximityNear,
                proximityState = proximityState,
                proximityValue = proximityValue,
                proximityMaxRange = proximityMaxRange,
                ambientLux = ambientLux,
                accelVariance = computeVariance(accelMagnitudes),
                linearVariance = computeVariance(linearMagnitudes),
                stepDetected = stepDetected,
                zAxisGravityFraction = if (zFractions.isEmpty()) 0f else zFractions.average().toFloat()
            )
        }
    }

    private fun computeVariance(values: List<Float>): Float {
        if (values.size < 2) return 0f
        val mean = values.average()
        var sumSq = 0.0
        for (v in values) {
            val d = v - mean
            sumSq += d * d
        }
        return (sumSq / values.size).toFloat()
    }
}
