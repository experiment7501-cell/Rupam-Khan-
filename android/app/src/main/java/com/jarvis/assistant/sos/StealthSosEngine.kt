package com.jarvis.assistant.sos

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import androidx.biometric.BiometricManager
import androidx.core.content.ContextCompat
import com.jarvis.assistant.sentinel.IntruderSelfieCaptureEngine
import com.jarvis.assistant.sentinel.SentinelSecurityStore
import com.jarvis.assistant.sentinel.TrustedEmergencyContact
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * JARVIS V6.5 Pillar 2 — Stealth Emergency SOS + Dead-Man Safety Check-In + Duress Engine.
 *
 * Strictly enforces:
 * - Zero OS button collisions (no Power x5 hijack): triggers ONLY via
 *   (1) Stealth Voice Duress Codeword (Hinglish/Banglish/English hashed match, ALWAYS silent),
 *   (2) 1-Tap SOS Quick Settings Tile (3s haptic cancel window, configurable Silent default),
 *   (3) Dead-Man Safety Check-In missed timer (configurable Silent default).
 * - True 5-minute (`300_000L` ms) live location pings via active SOS Foreground Service ticker
 *   + self-chaining `OneTimeWorkRequest` (NEVER WorkManager `PeriodicWorkRequest` 15-min clamp).
 * - Secondary Duress / Fake-Cancel PIN: presents a convincing `"SOS Cancelled — All Safe"` UI
 *   and silences audible siren while covertly keeping 5-minute GPS pings & evidence active!
 * - Encrypted 15-second ambient audio saved strictly in private `.nomedia` storage (AES-256-GCM).
 * - Zero-Leak Law: NEVER uploads SOS audio/locations/PINs to Gemini or UnifiedTimelineRepository.
 */
object StealthSosEngine {

    const val LIVE_LOCATION_PING_INTERVAL_MS: Long = 5L * 60L * 1000L
    const val LOW_BATTERY_LAST_GASP_THRESHOLD_PERCENT: Int = 5
    const val TILE_HAPTIC_CANCEL_WINDOW_MS: Long = 3_000L
    const val AMBIENT_AUDIO_CLIP_DURATION_MS: Long = 15_000L
    const val CHECK_IN_PRE_ALERT_OFFSET_MS: Long = 60_000L

    private val istZone = ZoneId.of("Asia/Kolkata")
    private val isoFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME
    private val lock = Any()

    private val _state = MutableStateFlow(SosRuntimeSnapshot())
    val state: StateFlow<SosRuntimeSnapshot> = _state.asStateFlow()

    private val _pingHistory = MutableStateFlow<List<SosPingDispatchRecord>>(emptyList())
    val pingHistory: StateFlow<List<SosPingDispatchRecord>> = _pingHistory.asStateFlow()

    /**
     * Optional test hook to intercept offline SMS dispatch in Robolectric unit tests
     * without requiring cellular radio hardware.
     */
    @Volatile
    var smsDispatcherOverrideForTesting: ((phoneNumber: String, message: String) -> Boolean)? = null

    fun resolveDefaultAlertMode(context: Context, source: SosTriggerSource): SosAlertMode {
        return when (source) {
            SosTriggerSource.VOICE_DURESS_CODEWORD -> SosAlertMode.SILENT_STEALTH
            SosTriggerSource.QUICK_SETTINGS_TILE ->
                if (SentinelSecurityStore.isSosTileSilentDefault(context)) SosAlertMode.SILENT_STEALTH else SosAlertMode.LOUD_PANIC
            SosTriggerSource.DEAD_MAN_CHECK_IN ->
                if (SentinelSecurityStore.isSosDeadManSilentDefault(context)) SosAlertMode.SILENT_STEALTH else SosAlertMode.LOUD_PANIC
            SosTriggerSource.MANUAL_SETTINGS_PANEL ->
                if (SentinelSecurityStore.isSosTileSilentDefault(context)) SosAlertMode.SILENT_STEALTH else SosAlertMode.LOUD_PANIC
        }
    }

    /**
     * Checks whether a spoken/typed utterance contains the user's hashed Stealth Voice Duress
     * Codeword (Hinglish / Banglish / English) and silently activates SOS if matched.
     */
    fun checkStealthVoiceCodewordAndTrigger(
        context: Context,
        utterance: String,
        latitude: Double? = null,
        longitude: Double? = null,
        batteryPercent: Int = -1,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!SentinelSecurityStore.matchesStealthVoiceCodeword(context, utterance)) {
            return false
        }
        triggerSos(
            context = context,
            source = SosTriggerSource.VOICE_DURESS_CODEWORD,
            explicitMode = SosAlertMode.SILENT_STEALTH,
            latitude = latitude,
            longitude = longitude,
            batteryPercent = batteryPercent,
            nowMs = nowMs
        )
        return true
    }

    fun triggerSos(
        context: Context,
        source: SosTriggerSource,
        explicitMode: SosAlertMode? = null,
        latitude: Double? = null,
        longitude: Double? = null,
        batteryPercent: Int = -1,
        nowMs: Long = System.currentTimeMillis()
    ): SosRuntimeSnapshot = synchronized(lock) {
        val mode = if (source == SosTriggerSource.VOICE_DURESS_CODEWORD) {
            SosAlertMode.SILENT_STEALTH
        } else {
            explicitMode ?: resolveDefaultAlertMode(context, source)
        }

        val initialPing = dispatchLocationPingLocked(
            context = context,
            latitude = latitude,
            longitude = longitude,
            batteryPercent = batteryPercent,
            isLastGasp = batteryPercent in 0..LOW_BATTERY_LAST_GASP_THRESHOLD_PERCENT,
            nowMs = nowMs
        )

        val next = _state.value.copy(
            active = true,
            covertDuressMode = false,
            uiMaskedAsSafe = false,
            triggerSource = source,
            alertMode = mode,
            startedAtUtcMs = nowMs,
            pingIntervalMs = LIVE_LOCATION_PING_INTERVAL_MS,
            totalPingsSent = initialPing.sequenceNumber,
            lastPingAtUtcMs = nowMs,
            lastGaspSent = initialPing.isLastGasp,
            uiStatusBanner = if (mode == SosAlertMode.SILENT_STEALTH) {
                "Silent SOS active · 5-min live pings running"
            } else {
                "Emergency SOS active · siren + 5-min live pings"
            }
        )
        _state.value = next

        // Schedule self-chaining 5-minute OneTimeWorkRequest backup ping (never 15-min PeriodicWorkRequest)
        runCatching { SafetyCheckInWorker.scheduleNextFiveMinuteSosPing(context) }

        // Dispatch encrypted PC Sentinel alert (#120) if PC tunnel is linked
        dispatchPcEmergencyAlert(
            context = context,
            eventType = "SOS_${source.wireValue}",
            alertMode = mode.wireValue,
            latitude = latitude,
            longitude = longitude,
            batteryPercent = batteryPercent,
            nowMs = nowMs
        )

        next
    }

    fun dispatchPeriodicFiveMinutePing(
        context: Context,
        latitude: Double? = null,
        longitude: Double? = null,
        batteryPercent: Int = -1,
        nowMs: Long = System.currentTimeMillis()
    ): SosPingDispatchRecord? = synchronized(lock) {
        val cur = _state.value
        if (!cur.active) return@synchronized null
        val isLastGasp = batteryPercent in 0..LOW_BATTERY_LAST_GASP_THRESHOLD_PERCENT
        val rec = dispatchLocationPingLocked(
            context = context,
            latitude = latitude,
            longitude = longitude,
            batteryPercent = batteryPercent,
            isLastGasp = isLastGasp,
            nowMs = nowMs
        )
        _state.value = cur.copy(
            totalPingsSent = rec.sequenceNumber,
            lastPingAtUtcMs = nowMs,
            lastGaspSent = cur.lastGaspSent || isLastGasp
        )
        rec
    }

    fun onLowBatteryLastGasp(
        context: Context,
        batteryPercent: Int,
        latitude: Double? = null,
        longitude: Double? = null,
        nowMs: Long = System.currentTimeMillis()
    ): SosPingDispatchRecord? = synchronized(lock) {
        val cur = _state.value
        if (!cur.active || cur.lastGaspSent || batteryPercent > LOW_BATTERY_LAST_GASP_THRESHOLD_PERCENT) {
            return@synchronized null
        }
        val rec = dispatchLocationPingLocked(
            context = context,
            latitude = latitude,
            longitude = longitude,
            batteryPercent = batteryPercent,
            isLastGasp = true,
            nowMs = nowMs
        )
        _state.value = cur.copy(
            totalPingsSent = rec.sequenceNumber,
            lastPingAtUtcMs = nowMs,
            lastGaspSent = true
        )
        rec
    }

    /**
     * Encrypts 15-second ambient audio bytes with AES-256-GCM inside private `.nomedia` storage.
     * NEVER indexed by MediaStore and NEVER uploaded to Gemini.
     */
    fun saveEncryptedAmbientAudioClip(
        context: Context,
        audioBytes: ByteArray,
        nowMs: Long = System.currentTimeMillis()
    ): File? = synchronized(lock) {
        if (audioBytes.isEmpty()) return@synchronized null
        val dir = IntruderSelfieCaptureEngine.ensurePrivateVaultDirectory(context)
        val clipId = "sos_audio_${nowMs}_${UUID.randomUUID().toString().take(8)}"
        val file = File(dir, "$clipId.jenc")
        val encrypted = IntruderSelfieCaptureEngine.encryptBytesAes256Gcm(
            context = context,
            plaintext = audioBytes,
            aad = clipId.toByteArray(Charsets.UTF_8)
        )
        file.writeBytes(encrypted)
        SentinelSecurityStore.recordSosAudioClipPath(context, file.absolutePath)
        _state.value = _state.value.copy(encryptedAudioClipPath = file.absolutePath)
        file
    }

    /**
     * Evaluates a cancel attempt:
     * - Master Security PIN or BIOMETRIC_STRONG -> genuinely stops SOS, alarms, and 5-min pings.
     * - Duress PIN -> silences audible siren & shows convincing "SOS Cancelled — All Safe" UI
     *   while covertly keeping `active = true`, `covertDuressMode = true`, and 5-min silent GPS pings!
     */
    fun attemptCancelSos(
        context: Context,
        pinInput: String? = null,
        biometricClassUsed: Int? = null
    ): SosCancelOutcome = synchronized(lock) {
        if (biometricClassUsed == BiometricManager.Authenticators.BIOMETRIC_STRONG) {
            stopSosCompletelyLocked(context)
            return@synchronized SosCancelOutcome(
                uiShowsCancelled = true,
                trulyStopped = true,
                status = SosCancelResultStatus.CANCELLED_GENUINE_BIOMETRIC,
                uiDisplayMessage = "SOS Cancelled — All Safe"
            )
        }

        val cleanPin = pinInput?.trim().orEmpty()
        if (cleanPin.isNotEmpty() && SentinelSecurityStore.verifyMasterPin(context, cleanPin)) {
            stopSosCompletelyLocked(context)
            return@synchronized SosCancelOutcome(
                uiShowsCancelled = true,
                trulyStopped = true,
                status = SosCancelResultStatus.CANCELLED_GENUINE_MASTER_PIN,
                uiDisplayMessage = "SOS Cancelled — All Safe"
            )
        }

        if (cleanPin.isNotEmpty() && SentinelSecurityStore.verifyDuressPin(context, cleanPin)) {
            // Covert Duress Mode: UI convincingly says "SOS Cancelled — All Safe", audible mode muted,
            // but background silent 5-minute GPS pings and evidence collection remain ACTIVE.
            _state.value = _state.value.copy(
                active = true,
                covertDuressMode = true,
                uiMaskedAsSafe = true,
                alertMode = SosAlertMode.SILENT_STEALTH,
                uiStatusBanner = "SOS Cancelled — All Safe"
            )
            return@synchronized SosCancelOutcome(
                uiShowsCancelled = true,
                trulyStopped = false,
                status = SosCancelResultStatus.COVERT_DURESS_FAKE_CANCEL,
                uiDisplayMessage = "SOS Cancelled — All Safe"
            )
        }

        SosCancelOutcome(
            uiShowsCancelled = false,
            trulyStopped = false,
            status = SosCancelResultStatus.REJECTED_INVALID_PIN,
            uiDisplayMessage = "Incorrect PIN"
        )
    }

    fun startSafetyCheckIn(
        context: Context,
        durationMinutes: Int,
        label: String = "Safety Check-In",
        nowMs: Long = System.currentTimeMillis()
    ): SafetyCheckInState = synchronized(lock) {
        val safeMins = durationMinutes.coerceIn(1, 240)
        val deadline = nowMs + safeMins * 60_000L
        val promptAt = (deadline - CHECK_IN_PRE_ALERT_OFFSET_MS).coerceAtLeast(nowMs)
        val checkIn = SafetyCheckInState(
            active = true,
            checkInId = "checkin_${nowMs}_${UUID.randomUUID().toString().take(6)}",
            label = label.trim().ifBlank { "Safety Check-In" },
            deadlineUtcMs = deadline,
            promptAtUtcMs = promptAt,
            durationMinutes = safeMins
        )
        _state.value = _state.value.copy(checkIn = checkIn)
        runCatching { SafetyCheckInWorker.scheduleDeadManCheckIn(context, checkIn) }
        checkIn
    }

    fun confirmImSafe(context: Context): Boolean = synchronized(lock) {
        if (!_state.value.checkIn.active) return@synchronized false
        _state.value = _state.value.copy(checkIn = SafetyCheckInState())
        runCatching { SafetyCheckInWorker.cancelDeadManCheckIn(context) }
        true
    }

    fun onDeadManCheckInMissed(
        context: Context,
        checkInId: String,
        latitude: Double? = null,
        longitude: Double? = null,
        batteryPercent: Int = -1,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = synchronized(lock) {
        val activeCheckIn = _state.value.checkIn
        if (!activeCheckIn.active || (checkInId.isNotBlank() && activeCheckIn.checkInId != checkInId)) {
            return@synchronized false
        }
        _state.value = _state.value.copy(checkIn = SafetyCheckInState())
        triggerSos(
            context = context,
            source = SosTriggerSource.DEAD_MAN_CHECK_IN,
            latitude = latitude,
            longitude = longitude,
            batteryPercent = batteryPercent,
            nowMs = nowMs
        )
        true
    }

    fun formatOfflineEmergencySms(
        latitude: Double?,
        longitude: Double?,
        batteryPercent: Int,
        nowMs: Long,
        isLastGasp: Boolean,
        sequenceNumber: Int
    ): String {
        val instant = Instant.ofEpochMilli(nowMs)
        val utcStr = isoFormatter.format(instant.atOffset(ZoneOffset.UTC))
        val istStr = isoFormatter.format(instant.atZone(istZone))
        val mapsLink = if (latitude != null && longitude != null) {
            String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", latitude, longitude)
        } else {
            "Location unavailable (GPS searching)"
        }
        val header = if (isLastGasp) {
            "JARVIS LAST-GASP SOS (BATTERY CRITICAL)"
        } else {
            "JARVIS EMERGENCY SOS (#$sequenceNumber)"
        }
        val battLabel = if (batteryPercent >= 0) "$batteryPercent%" else "Unknown"
        return "$header\nMap: $mapsLink\nBattery: $battLabel\nIST: $istStr\nUTC: $utcStr"
    }

    private fun dispatchLocationPingLocked(
        context: Context,
        latitude: Double?,
        longitude: Double?,
        batteryPercent: Int,
        isLastGasp: Boolean,
        nowMs: Long
    ): SosPingDispatchRecord {
        val nextSeq = _pingHistory.value.size + 1
        val contacts = SentinelSecurityStore.getTrustedContacts(context)
        val body = formatOfflineEmergencySms(
            latitude = latitude,
            longitude = longitude,
            batteryPercent = batteryPercent,
            nowMs = nowMs,
            isLastGasp = isLastGasp,
            sequenceNumber = nextSeq
        )
        var sentCount = 0
        contacts.forEach { contact ->
            if (sendOfflineSms(context, contact, body)) {
                sentCount++
            }
        }
        val record = SosPingDispatchRecord(
            sequenceNumber = nextSeq,
            timestampUtcMs = nowMs,
            latitude = latitude,
            longitude = longitude,
            batteryPercent = batteryPercent,
            smsRecipientsCount = sentCount,
            messageBody = body,
            isLastGasp = isLastGasp
        )
        _pingHistory.value = _pingHistory.value + record
        return record
    }

    private fun sendOfflineSms(
        context: Context,
        contact: TrustedEmergencyContact,
        message: String
    ): Boolean {
        val override = smsDispatcherOverrideForTesting
        if (override != null) {
            return runCatching { override(contact.phoneNumber, message) }.getOrDefault(false)
        }
        val hasPerm = ContextCompat.checkSelfPermission(
            context.applicationContext,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return false

        return runCatching {
            val smsManager: SmsManager? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.applicationContext.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            if (smsManager == null) return@runCatching false
            val parts = smsManager.divideMessage(message)
            if (parts.size > 1) {
                smsManager.sendMultipartTextMessage(contact.phoneNumber, null, parts, null, null)
            } else {
                smsManager.sendTextMessage(contact.phoneNumber, null, message, null, null)
            }
            true
        }.getOrDefault(false)
    }

    private fun dispatchPcEmergencyAlert(
        context: Context,
        eventType: String,
        alertMode: String,
        latitude: Double?,
        longitude: Double?,
        batteryPercent: Int,
        nowMs: Long
    ) {
        runCatching {
            val args = JSONObject()
                .put("event_type", eventType)
                .put("alert_mode", alertMode)
                .put("battery_percent", batteryPercent)
                .put("timestamp_utc_ms", nowMs)
            if (latitude != null && longitude != null) {
                args.put("latitude", latitude).put("longitude", longitude)
            }
            com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel.getInstance(context.applicationContext)
                .enqueueOrSendPriorityAction(
                    action = "sentinel_pc_alert",
                    args = args
                )
        }
    }

    private fun stopSosCompletelyLocked(context: Context) {
        _state.value = _state.value.copy(
            active = false,
            covertDuressMode = false,
            uiMaskedAsSafe = false,
            uiStatusBanner = "SOS Cancelled — All Safe"
        )
        runCatching { SafetyCheckInWorker.cancelFiveMinuteSosPings(context) }
    }

    fun resetForTesting(context: Context? = null) = synchronized(lock) {
        smsDispatcherOverrideForTesting = null
        _state.value = SosRuntimeSnapshot()
        _pingHistory.value = emptyList()
        if (context != null) {
            runCatching { SafetyCheckInWorker.cancelDeadManCheckIn(context) }
            runCatching { SafetyCheckInWorker.cancelFiveMinuteSosPings(context) }
        }
    }
}
