package com.jarvis.assistant.sentinel

import androidx.annotation.Keep

@Keep
enum class SentinelGuardMode(val wireValue: String, val displayLabel: String) {
    CHARGER_GUARD("CHARGER_GUARD", "Charger Guard"),
    TABLE_MOTION_GUARD("TABLE_MOTION_GUARD", "Table Lift Guard"),
    INTRUDER_SELFIE("INTRUDER_SELFIE", "Local Intruder Selfie")
}

@Keep
enum class SentinelLifecycleState(val wireValue: String) {
    DISARMED("DISARMED"),
    ARMED("ARMED"),
    ALERTED("ALERTED")
}

@Keep
data class SensorFusionSample(
    val timestampMs: Long,
    val linearAccelMagnitude: Float,
    val tiltDegrees: Float = 0f,
    val isCharging: Boolean = false,
    val batteryPercent: Int = -1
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
    val faceDetected: Boolean = false,
    val rotationDegrees: Int = 0
)

@Keep
data class IntruderEvidenceRecord(
    val id: String,
    val encryptedFilePath: String,
    val capturedAtUtcMs: Long,
    val capturedAtUtcIso: String,
    val capturedAtIstIso: String,
    val triggerMode: String,
    val batteryPercent: Int = -1,
    val sharpnessVariance: Double = 0.0,
    val faceDetected: Boolean = false,
    val zeroLeakPrivateVault: Boolean = true
)

@Keep
data class SmartGuardDisarmResult(
    val allowed: Boolean = true,
    val message: String = "Smart Phone Guards disarmed"
)

@Keep
data class SentinelRuntimeSnapshot(
    val lifecycleState: SentinelLifecycleState = SentinelLifecycleState.DISARMED,
    val enabledModes: Set<SentinelGuardMode> = setOf(
        SentinelGuardMode.CHARGER_GUARD,
        SentinelGuardMode.TABLE_MOTION_GUARD,
        SentinelGuardMode.INTRUDER_SELFIE
    ),
    val activeTriggerMode: SentinelGuardMode? = null,
    val chargerTargetPercent: Int = 85,
    val failedUnlockAttempts: Int = 0,
    val tableGuardAutoDisarmed: Boolean = false,
    val chargerTargetNotifiedThisCycle: Boolean = false,
    val evidenceCount: Int = 0,
    val lastVoiceAlertText: String = "",
    val lastEventMessage: String = "Smart Phone Guards standing by"
)
