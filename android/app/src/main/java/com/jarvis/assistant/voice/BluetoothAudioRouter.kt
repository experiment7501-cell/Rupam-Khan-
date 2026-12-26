package com.jarvis.assistant.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import androidx.annotation.Keep
import androidx.core.content.ContextCompat

@Keep
data class AudioDeviceCandidate(
    val id: Int,
    val type: Int,
    val productName: String = "",
    val address: String = ""
)

@Keep
data class LiveAudioRouteSnapshot(
    val bluetoothPermissionGranted: Boolean,
    val connectedHeadsets: List<String>,
    val activeCommunicationDevice: String,
    val micRoutedDevice: String,
    val aecMode: String, // HW | SW | UNKNOWN
    val audioMode: String
)

@Keep
enum class AudioFocusYieldAction {
    YIELD_AND_KEEP_FGS_ALIVE, // transient phone call / focus loss < 10 min
    STOP_SESSION_PERMANENT,   // permanent AUDIOFOCUS_LOSS
    RESUME_AUDIO              // AUDIOFOCUS_GAIN
}

@Keep
data class BtColdStartDecision(
    val shouldFallbackToSpeaker: Boolean,
    val shouldPromoteLateBluetooth: Boolean,
    val reason: String
)

/**
 * Pure-Kotlin, JVM-testable API 31+ / legacy Bluetooth LE Audio & SCO routing policy,
 * silence-primer builder, cold-start grace tracker, incoming-call yield policy, and
 * truthful live audio route snapshot reporter.
 *
 * Strictly enforces:
 * - Priority: `TYPE_BLE_HEADSET` > `TYPE_BLUETOOTH_SCO` > `TYPE_USB_HEADSET` / `TYPE_WIRED_HEADSET` > `TYPE_BUILTIN_SPEAKER`.
 * - Unified `MODE_IN_COMMUNICATION` + `USAGE_VOICE_COMMUNICATION` + `VOICE_COMMUNICATION` when Hardware Call-AEC is ON.
 * - Zero redundant `setCommunicationDevice()` calls when `currentDeviceId == selected.id`.
 * - Single `clearCommunicationDevice()` + retry on error; ZERO `startBluetoothSco()` on API 31+.
 * - `8_000ms` cold-start grace before single fallback to built-in speaker, keeping listener ready for late promotion.
 * - Immediate `clearCommunicationDevice()` yield on incoming phone call / `AUDIOFOCUS_LOSS_TRANSIENT`.
 */
object BluetoothAudioRouter {

    const val BT_COLD_START_GRACE_MS = 8_000L
    const val BT_ROUTE_SETTLE_MS = 400L
    const val SPEAKER_CONFIRM_TIMEOUT_MS = 300L
    const val MAX_EARPIECE_REVERT_RETRIES = 3
    const val SILENCE_PRIMER_DURATION_MS = 60
    const val TRANSIENT_CALL_FGS_HOLD_MAX_MS = 10L * 60_000L

    /**
     * Device priority ranking (lower number = higher priority):
     * 1. TYPE_BLE_HEADSET (LE Audio)
     * 2. TYPE_BLUETOOTH_SCO (HFP Bluetooth)
     * 3. TYPE_USB_HEADSET / TYPE_WIRED_HEADSET
     * 4. TYPE_BUILTIN_SPEAKER
     *
     * Note: TYPE_BUILTIN_EARPIECE is permanently excluded (returns 99) so audio
     * NEVER quietly leaks into the tiny top calling earpiece.
     */
    fun devicePriority(type: Int): Int = when (type) {
        AudioDeviceInfo.TYPE_BLE_HEADSET -> 1
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> 2
        AudioDeviceInfo.TYPE_USB_HEADSET -> 3
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> 4
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> 5
        else -> 99
    }

    fun selectBestCommunicationDevice(
        available: List<AudioDeviceCandidate>,
        hasBluetoothConnectPermission: Boolean
    ): AudioDeviceCandidate? {
        val eligible = available.filter { dev ->
            val isBt = dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            if (isBt && !hasBluetoothConnectPermission) return@filter false
            devicePriority(dev.type) < 99
        }
        return eligible.minByOrNull { devicePriority(it.type) }
    }

    fun shouldCallSetCommunicationDevice(
        currentDeviceId: Int?,
        selectedTarget: AudioDeviceCandidate?
    ): Boolean {
        if (selectedTarget == null) return false
        return currentDeviceId != selectedTarget.id
    }

    fun isBluetoothCommType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO

    fun isEarpieceType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE

    /**
     * Permanent earpiece-revert guard: returns `true` when Android asynchronously switched
     * communication output to `TYPE_BUILTIN_EARPIECE` while no headset is connected and
     * retries remain within [MAX_EARPIECE_REVERT_RETRIES].
     */
    fun shouldReapplySpeakerOnEarpieceRevert(
        newDeviceType: Int,
        hasHeadsetConnected: Boolean,
        hardwareCallAecEnabled: Boolean,
        retryCount: Int
    ): Boolean = hardwareCallAecEnabled &&
        !hasHeadsetConnected &&
        isEarpieceType(newDeviceType) &&
        retryCount < MAX_EARPIECE_REVERT_RETRIES

    /**
     * Matches an `AudioRecord` input device matching the selected Bluetooth output device
     * by type and address (falling back to type match if address is empty).
     */
    fun findMatchingBluetoothInput(
        outputTarget: AudioDeviceCandidate?,
        availableInputs: List<AudioDeviceCandidate>
    ): AudioDeviceCandidate? {
        if (outputTarget == null || !isBluetoothCommType(outputTarget.type)) return null
        if (outputTarget.address.isNotBlank()) {
            availableInputs.firstOrNull {
                it.type == outputTarget.type &&
                    it.address.equals(outputTarget.address, ignoreCase = true)
            }?.let { return it }
        }
        return availableInputs.firstOrNull { it.type == outputTarget.type }
    }

    /**
     * Unified bidirectional voice route profile used by `NativeAudioEngine` at runtime:
     * When Hardware Call-AEC is ON (default `true`), BOTH earbuds AND speaker align on
     * `MODE_IN_COMMUNICATION` + `USAGE_VOICE_COMMUNICATION` + `VOICE_COMMUNICATION`
     * so Android HAL enables real Bluetooth LE Audio / SCO routing and hardware AEC.
     */
    fun resolveUnifiedCommProfile(
        isHeadsetConnected: Boolean,
        hardwareAecAttached: Boolean,
        hardwareCallAecMode: Boolean
    ): NativeAudioRouteProfile {
        return if (hardwareCallAecMode) {
            val suffix = if (hardwareAecAttached) "HW" else "SW"
            NativeAudioRouteProfile(
                isHeadsetOrEarbudsConnected = isHeadsetConnected,
                playbackUsage = AudioAttributes.USAGE_VOICE_COMMUNICATION,
                playbackContentType = AudioAttributes.CONTENT_TYPE_SPEECH,
                routeLabel = if (isHeadsetConnected) "BT_OR_HEADSET_CALL_AEC_${suffix}_24K" else "SPEAKER_CALL_AEC_${suffix}_24K",
                postSpeechEchoLockoutMs = if (isHeadsetConnected) 0L else if (hardwareAecAttached) NativeAudioEngine.HARDWARE_AEC_ECHO_LOCKOUT_MS else NativeAudioEngine.POST_SPEECH_ECHO_LOCKOUT_MS,
                desiredAudioMode = AudioManager.MODE_IN_COMMUNICATION,
                preferredCaptureSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION
            )
        } else {
            NativeAudioEngine.resolvePlaybackRouteProfile(
                isHeadsetConnected = isHeadsetConnected,
                hardwareAecAttached = hardwareAecAttached,
                hardwareCallAecMode = false
            )
        }
    }

    /**
     * Evaluates cold-start grace for Bluetooth SCO/LE Audio mic bring-up:
     * - Waits up to `8_000ms` for non-zero frames before doing ONE clean fallback to built-in speaker.
     * - If late BT confirmation arrives after fallback, promotes cleanly back to Bluetooth!
     */
    fun evaluateBtColdStart(
        elapsedSinceRequestMs: Long,
        receivedNonZeroFrame: Boolean,
        alreadyFellBack: Boolean,
        lateBtConfirmed: Boolean
    ): BtColdStartDecision {
        if (lateBtConfirmed && alreadyFellBack) {
            return BtColdStartDecision(
                shouldFallbackToSpeaker = false,
                shouldPromoteLateBluetooth = true,
                reason = "late_bt_confirmed_promote"
            )
        }
        if (receivedNonZeroFrame) {
            return BtColdStartDecision(
                shouldFallbackToSpeaker = false,
                shouldPromoteLateBluetooth = false,
                reason = "bt_frames_active"
            )
        }
        if (!alreadyFellBack && elapsedSinceRequestMs >= BT_COLD_START_GRACE_MS) {
            return BtColdStartDecision(
                shouldFallbackToSpeaker = true,
                shouldPromoteLateBluetooth = false,
                reason = "bt_cold_start_grace_expired"
            )
        }
        return BtColdStartDecision(
            shouldFallbackToSpeaker = false,
            shouldPromoteLateBluetooth = false,
            reason = "waiting_bt_grace"
        )
    }

    /**
     * Builds a short 24kHz mono 16-bit PCM silence primer written right after
     * `audioRecord.startRecording()` so Bluetooth SCO/LE Audio HALs bring up the mic path cleanly.
     */
    fun buildSilencePrimerPcm(
        sampleRateHz: Int = NativeAudioEngine.PLAYBACK_SAMPLE_RATE,
        durationMs: Int = SILENCE_PRIMER_DURATION_MS
    ): ByteArray {
        val samples = ((sampleRateHz * durationMs.coerceIn(20, 150)) / 1000).coerceAtLeast(480)
        return ByteArray(samples * 2) // Zero-filled PCM16 silence
    }

    /**
     * Incoming phone call / AudioFocus yield policy:
     * - Transient loss (incoming call) yields routing immediately while keeping WIU FGS alive.
     * - Permanent loss stops session cleanly.
     */
    fun classifyFocusYield(focusChange: Int): AudioFocusYieldAction = when (focusChange) {
        AudioManager.AUDIOFOCUS_LOSS -> AudioFocusYieldAction.STOP_SESSION_PERMANENT
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> AudioFocusYieldAction.YIELD_AND_KEEP_FGS_ALIVE
        AudioManager.AUDIOFOCUS_GAIN -> AudioFocusYieldAction.RESUME_AUDIO
        else -> AudioFocusYieldAction.YIELD_AND_KEEP_FGS_ALIVE
    }

    /**
     * Natural speech pauses MUST NOT spam `audioStreamEnd`!
     * Dispatch ONLY when mic is genuinely muted/paused/closed or intentional long silence >= 1200ms.
     */
    fun shouldDispatchAudioStreamEndForPause(
        micMutedOrPausedOrClosed: Boolean,
        silenceDurationMs: Long,
        intentionalPauseThresholdMs: Long = 1_200L
    ): Boolean = micMutedOrPausedOrClosed || silenceDurationMs >= intentionalPauseThresholdMs

    /**
     * Reports live OS Bluetooth/audio routing telemetry (never claims "Bluetooth status check nahi kar sakta").
     */
    fun captureLiveAudioRouteSnapshot(
        context: Context,
        aecMode: String = "UNKNOWN",
        micRoutedOverride: String = "UNKNOWN"
    ): LiveAudioRouteSnapshot {
        val hasBtPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return LiveAudioRouteSnapshot(
                bluetoothPermissionGranted = hasBtPerm,
                connectedHeadsets = emptyList(),
                activeCommunicationDevice = "UNKNOWN",
                micRoutedDevice = micRoutedOverride,
                aecMode = aecMode,
                audioMode = "UNKNOWN"
            )

        val connected = mutableListOf<String>()
        runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).forEach { d ->
                val label = deviceTypeLabel(d.type)
                if (label != null) {
                    val name = d.productName?.toString()?.trim().orEmpty()
                    connected.add(if (name.isNotBlank()) "$label:$name" else label)
                }
            }
        }
        val activeComm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                am.communicationDevice?.let { d ->
                    val name = d.productName?.toString()?.trim().orEmpty()
                    val t = deviceTypeLabel(d.type) ?: "TYPE_${d.type}"
                    if (name.isNotBlank()) "$t:$name" else t
                } ?: "NONE"
            }.getOrDefault("UNKNOWN")
        } else {
            @Suppress("DEPRECATION")
            when {
                am.isBluetoothScoOn -> "BLUETOOTH_SCO"
                am.isSpeakerphoneOn -> "SPEAKER"
                else -> "DEFAULT"
            }
        }
        val modeLabel = when (runCatching { am.mode }.getOrDefault(AudioManager.MODE_NORMAL)) {
            AudioManager.MODE_IN_COMMUNICATION -> "MODE_IN_COMMUNICATION"
            AudioManager.MODE_IN_CALL -> "MODE_IN_CALL"
            AudioManager.MODE_RINGTONE -> "MODE_RINGTONE"
            else -> "MODE_NORMAL"
        }
        return LiveAudioRouteSnapshot(
            bluetoothPermissionGranted = hasBtPerm,
            connectedHeadsets = connected.distinct(),
            activeCommunicationDevice = activeComm,
            micRoutedDevice = micRoutedOverride,
            aecMode = aecMode,
            audioMode = modeLabel
        )
    }

    fun deviceTypeLabel(type: Int): String? = when (type) {
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE_HEADSET"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BLUETOOTH_SCO"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BLUETOOTH_A2DP"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB_HEADSET"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "WIRED_HEADPHONES"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "SPEAKER"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "EARPIECE"
        else -> null
    }
}
