package com.jarvis.assistant.sentinel

import androidx.annotation.Keep

@Keep
enum class SentinelGuardMode(val wireValue: String, val displayLabel: String) {
    CHARGER_GUARD("CHARGER_GUARD", "Charger Guard"),
    POCKET_GUARD("POCKET_GUARD", "Pocket Guard"),
    TABLE_MOTION_GUARD("TABLE_MOTION_GUARD", "Table / Motion Guard")
}

@Keep
enum class SentinelLifecycleState(val wireValue: String) {
    DISARMED("DISARMED"),
    ARMED("ARMED"),
    GRACE_COUNTDOWN("GRACE_COUNTDOWN"),
    ALARM_TRIGGERED("ALARM_TRIGGERED")
}

@Keep
data class SensorFusionSample(
    val timestampMs: Long,
    val proximityNear: Boolean,
    val lightLux: Float,
    val linearAccelMagnitude: Float,
    val tiltDegrees: Float = 0f,
    val isCharging: Boolean = false
)

@Keep
data class SensorFusionVerdict(
    val triggered: Boolean,
    val mode: SentinelGuardMode?,
    val graceWindowMs: Long = 0L,
    val reason: String = ""
)

@Keep
data class IntruderFrameCandidate(
    val jpegBytes: ByteArray,
    val lumaPixels: ByteArray,
    val width: Int,
    val height: Int,
    val faceDetected: Boolean = false
)

@Keep
data class IntruderEvidenceRecord(
    val id: String,
    val encryptedFilePath: String,
    val capturedAtUtcMs: Long,
    val capturedAtUtcIso: String,
    val capturedAtIstIso: String,
    val triggerMode: String,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val locationAccuracyMeters: Float? = null,
    val batteryPercent: Int = -1,
    val sharpnessVariance: Double = 0.0,
    val faceDetected: Boolean = false,
    val zeroLeakPrivateVault: Boolean = true
)

@Keep
enum class DisarmAuthStatus {
    DISARMED_PRE_TRIGGER,
    DISARMED_BIOMETRIC_STRONG,
    DISARMED_MASTER_PIN,
    REJECTED_WEAK_BIOMETRIC,
    REJECTED_INVALID_PIN,
    BIOMETRIC_OR_MASTER_PIN_REQUIRED
}

@Keep
data class DisarmAuthResult(
    val allowed: Boolean,
    val status: DisarmAuthStatus,
    val message: String
)

@Keep
data class TrustedEmergencyContact(
    val id: String,
    val name: String,
    val phoneNumber: String
)

@Keep
data class SentinelRuntimeSnapshot(
    val lifecycleState: SentinelLifecycleState = SentinelLifecycleState.DISARMED,
    val enabledModes: Set<SentinelGuardMode> = setOf(
        SentinelGuardMode.CHARGER_GUARD,
        SentinelGuardMode.POCKET_GUARD,
        SentinelGuardMode.TABLE_MOTION_GUARD
    ),
    val activeTriggerMode: SentinelGuardMode? = null,
    val graceRemainingMs: Long = 0L,
    val alarmActive: Boolean = false,
    val sirenVolumeWatchdogCount: Int = 0,
    val lastGaspSent: Boolean = false,
    val evidenceCount: Int = 0,
    val pcAlertDispatched: Boolean = false,
    val lastEventMessage: String = "Sentinel standing by"
)
