package com.jarvis.assistant.sos

import androidx.annotation.Keep

@Keep
enum class SosTriggerSource(val wireValue: String, val displayLabel: String) {
    VOICE_DURESS_CODEWORD("VOICE_DURESS_CODEWORD", "Voice Codeword"),
    QUICK_SETTINGS_TILE("QUICK_SETTINGS_TILE", "Quick Settings SOS"),
    DEAD_MAN_CHECK_IN("DEAD_MAN_CHECK_IN", "Missed Safety Check-In"),
    MANUAL_SETTINGS_PANEL("MANUAL_SETTINGS_PANEL", "Security Sheet")
}

@Keep
enum class SosAlertMode(val wireValue: String, val displayLabel: String) {
    SILENT_STEALTH("SILENT_STEALTH", "Silent Stealth"),
    LOUD_PANIC("LOUD_PANIC", "Loud Panic")
}

@Keep
enum class SosCancelResultStatus {
    CANCELLED_GENUINE_MASTER_PIN,
    CANCELLED_GENUINE_BIOMETRIC,
    COVERT_DURESS_FAKE_CANCEL,
    REJECTED_INVALID_PIN
}

@Keep
data class SosCancelOutcome(
    val uiShowsCancelled: Boolean,
    val trulyStopped: Boolean,
    val status: SosCancelResultStatus,
    val uiDisplayMessage: String
)

@Keep
data class SosPingDispatchRecord(
    val sequenceNumber: Int,
    val timestampUtcMs: Long,
    val latitude: Double?,
    val longitude: Double?,
    val batteryPercent: Int,
    val smsRecipientsCount: Int,
    val messageBody: String,
    val isLastGasp: Boolean = false
)

@Keep
data class SafetyCheckInState(
    val active: Boolean = false,
    val checkInId: String = "",
    val label: String = "",
    val deadlineUtcMs: Long = 0L,
    val promptAtUtcMs: Long = 0L,
    val durationMinutes: Int = 0
)

@Keep
data class SosRuntimeSnapshot(
    val active: Boolean = false,
    val covertDuressMode: Boolean = false,
    val uiMaskedAsSafe: Boolean = false,
    val triggerSource: SosTriggerSource? = null,
    val alertMode: SosAlertMode = SosAlertMode.SILENT_STEALTH,
    val startedAtUtcMs: Long = 0L,
    val pingIntervalMs: Long = 5L * 60L * 1000L,
    val totalPingsSent: Int = 0,
    val lastPingAtUtcMs: Long = 0L,
    val encryptedAudioClipPath: String? = null,
    val lastGaspSent: Boolean = false,
    val checkIn: SafetyCheckInState = SafetyCheckInState(),
    val uiStatusBanner: String = "Standby"
)
