package com.jarvis.assistant.hyperawareness

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.SpeechRecognizer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class AcousticHardwareStatus(
    val aecAvailable: Boolean = false,
    val hardwareAecAttached: Boolean = false,
    val nsAvailable: Boolean = false,
    val agcAvailable: Boolean = false,
    val isHeadsetOrBluetoothRouted: Boolean = false,
    val isBluetoothScoActive: Boolean = false,
    val isInCallOrCommunication: Boolean = false,
    val adaptiveNoiseFloorRms: Float = 0.04f,
    val lastSpeechErrorBackoffMs: Long = 0L,
    val consecutiveRecognizerErrors: Int = 0
)

data class EchoShieldVerdict(
    val isSelfEchoBlocked: Boolean,
    val reason: String,
    val similarityScore: Float = 0f
)

data class LocalVadVerdict(
    val shouldProcessSpeech: Boolean,
    val reason: String,
    val noiseFloorRms: Float
)

data class RecognizerBackoffDirective(
    val shouldRestart: Boolean,
    val delayMs: Long,
    val requiresDestroyAndRecreate: Boolean,
    val reason: String
)

/**
 * Single-owner Mutex coordinator preventing microphone / AudioTrack / SpeechRecognizer / TTS
 * contention across Gemini Live, Offline STT, Decision 5 Timed Reminders, and Companion Check-Ins.
 */
object AudioSessionCoordinator {

    private val mutex = Mutex()

    @Volatile
    private var currentOwner: String? = null

    val activeOwner: String?
        get() = currentOwner

    suspend fun <T> withAudioSession(ownerTag: String, block: suspend () -> T): T {
        return mutex.withLock {
            val prev = currentOwner
            currentOwner = ownerTag
            try {
                block()
            } finally {
                currentOwner = prev
            }
        }
    }

    /**
     * Refinement 2: Bluetooth A2DP->SCO Route-Settle Guard.
     * Waits 350ms after proactive TTS finishes when Bluetooth/headset is routed and emits a
     * subtle `EFFECT_TICK` cue so Android profile switching never clips the user's first word.
     */
    suspend fun settleRouteBeforeGentleListen(
        context: Context,
        isBluetoothOrHeadsetRouted: Boolean,
        emitTickHaptic: Boolean = true
    ) {
        if (isBluetoothOrHeadsetRouted) {
            delay(VoiceHardwareResilienceManager.BT_A2DP_TO_SCO_SETTLE_MS)
        }
        if (emitTickHaptic) {
            VoiceHardwareResilienceManager.emitSubtleTickHaptic(context)
        }
    }
}

/**
 * Real-Life Android API 35-37 Audio, Hardware, Recognizer & Network Bug Shield (Part B).
 *
 * Covers:
 * 1. Dual-layer Anti-Self-Echo Lockout (`isTtsSpeaking` + 350ms post-TTS tail + token/Levenshtein filter).
 * 2. Adaptive Noise Floor & Zero-Token-Burn Local VAD (drops fan/traffic/clicks <350ms locally).
 * 3. `SpeechRecognizer` Error-Loop Prevention (jittered exponential backoff + destroy/recreate).
 * 4. Smart Thinking-Pause Endpointing (`1200ms` -> `2600ms` on Hinglish/Bengali/English fillers).
 * 5. Bluetooth A2DP->SCO 350ms Route-Settle Guard & GSM/VoIP Call Safety.
 * 6. Bounded Network Timeouts (`8s` Live LLM, `10s` Proactive generation).
 */
object VoiceHardwareResilienceManager {

    const val POST_TTS_ECHO_TAIL_MS = 350L
    const val BT_A2DP_TO_SCO_SETTLE_MS = 450L
    const val MIN_VALID_SPEECH_DURATION_MS = 350L
    const val BASE_ENDPOINT_SILENCE_MS = 1_200L
    const val EXTENDED_THINKING_PAUSE_MS = 2_600L
    const val LIVE_LLM_TIMEOUT_MS = 8_000L
    const val PROACTIVE_LLM_TIMEOUT_MS = 10_000L

    private const val MAX_NOISE_FLOOR_SAMPLES = 24
    private const val MAX_BACKOFF_MS = 6_400L

    private val THINKING_FILLER_TAIL_REGEX = Regex(
        "(?:\\b(aur|matlab|umm+|uh+|lekin|actually|toh|ek\\s+minute|ek\\s+second|mane|ar|ki\\s+bolbo|kya\\s+bol\\s+raha\\s+tha|wait|so|and|but|because)\\s*[.…,]*)$",
        RegexOption.IGNORE_CASE
    )

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val lock = Any()
    private val quietRmsWindow = ArrayDeque<Float>(MAX_NOISE_FLOOR_SAMPLES)

    @Volatile
    private var ttsSpeakingActive: Boolean = false

    @Volatile
    private var ttsEndedAtMs: Long = 0L

    @Volatile
    private var lastSpokenUtterance: String = ""

    @Volatile
    private var consecutiveErrorCount: Int = 0

    private val _hardwareStatus = MutableStateFlow(AcousticHardwareStatus())
    val hardwareStatus: StateFlow<AcousticHardwareStatus> = _hardwareStatus.asStateFlow()

    fun refreshHardwareCapabilities(context: Context): AcousticHardwareStatus {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val mode = runCatching { am?.mode ?: AudioManager.MODE_NORMAL }.getOrDefault(AudioManager.MODE_NORMAL)
        val inCall = mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
        val headset = detectBluetoothOrWiredHeadset(am)
        val btSco = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am?.communicationDevice?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    am?.communicationDevice?.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            } else {
                @Suppress("DEPRECATION")
                am?.isBluetoothScoOn == true
            }
        }.getOrDefault(false)

        val liveAecAttached = runCatching {
            JarvisPipelineDiagnostics.lastTurnSnapshot.value.hardwareAecAttached
        }.getOrDefault(false)
        val status = synchronized(lock) {
            _hardwareStatus.value.copy(
                aecAvailable = runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false),
                hardwareAecAttached = liveAecAttached,
                nsAvailable = runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false),
                agcAvailable = runCatching { AutomaticGainControl.isAvailable() }.getOrDefault(false),
                isHeadsetOrBluetoothRouted = headset,
                isBluetoothScoActive = btSco,
                isInCallOrCommunication = inCall
            ).also { _hardwareStatus.value = it }
        }
        return status
    }

    fun detectBluetoothOrWiredHeadset(audioManager: AudioManager?): Boolean {
        if (audioManager == null) return false
        return runCatching {
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            outputs.any { device ->
                when (device.type) {
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
                    else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        (device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                            device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
                }
            }
        }.getOrDefault(false)
    }

    fun onTtsStarted(spokenUtterance: String) {
        synchronized(lock) {
            ttsSpeakingActive = true
            if (spokenUtterance.isNotBlank()) {
                lastSpokenUtterance = spokenUtterance.trim()
            }
        }
    }

    fun onTtsFinished() {
        synchronized(lock) {
            ttsSpeakingActive = false
            ttsEndedAtMs = nowMs()
        }
    }

    fun isWithinTtsOrEchoTail(
        currentMs: Long = nowMs(),
        isBluetoothSco: Boolean = _hardwareStatus.value.isBluetoothScoActive
    ): Boolean {
        synchronized(lock) {
            if (ttsSpeakingActive) return true
            val tailWindowMs = if (isBluetoothSco) BT_A2DP_TO_SCO_SETTLE_MS else POST_TTS_ECHO_TAIL_MS
            return ttsEndedAtMs > 0L && (currentMs - ttsEndedAtMs) in 0L..tailWindowMs
        }
    }

    /**
     * Dual-layer Anti-Self-Echo Lockout check.
     * During TTS playback, permits barge-in ONLY when a headset is routed OR input RMS cleanly
     * exceeds the speaker echo floor AND matches an explicit stop/wake keyword.
     */
    fun evaluateEchoShield(
        candidateTranscript: String,
        inputRms: Float,
        isHeadsetRouted: Boolean,
        shieldEnabled: Boolean = true,
        currentMs: Long = nowMs()
    ): EchoShieldVerdict {
        if (!shieldEnabled) {
            return EchoShieldVerdict(isSelfEchoBlocked = false, reason = "shield_disabled")
        }
        val clean = candidateTranscript.trim()
        val isStopOrWake = DirectedSpeechGate.isHoldOrSilenceCue(clean) ||
            DirectedSpeechGate.isWakeOrResumeCue(clean)

        val speakingNow: Boolean
        val withinTail: Boolean
        val lastUtterance: String
        val noiseFloor: Float
        synchronized(lock) {
            speakingNow = ttsSpeakingActive
            withinTail = ttsEndedAtMs > 0L && (currentMs - ttsEndedAtMs) in 0L..POST_TTS_ECHO_TAIL_MS
            lastUtterance = lastSpokenUtterance
            noiseFloor = _hardwareStatus.value.adaptiveNoiseFloorRms
        }

        val speakerEchoFloor = max(0.32f, noiseFloor * 3.0f)

        if (speakingNow) {
            val allowedBargeIn = isHeadsetRouted || (inputRms > speakerEchoFloor && isStopOrWake)
            if (!allowedBargeIn) {
                return EchoShieldVerdict(
                    isSelfEchoBlocked = true,
                    reason = "blocked_during_tts_playback_no_headset_barge"
                )
            }
        }

        if (withinTail && !isStopOrWake && !isHeadsetRouted) {
            return EchoShieldVerdict(
                isSelfEchoBlocked = true,
                reason = "blocked_within_350ms_post_tts_echo_tail"
            )
        }

        // Token overlap + Levenshtein similarity filter against last JARVIS spoken utterance
        if (clean.isNotBlank() && lastUtterance.isNotBlank() && !isStopOrWake) {
            val recentWindow = speakingNow || (ttsEndedAtMs > 0L && (currentMs - ttsEndedAtMs) <= 4_500L)
            if (recentWindow) {
                val overlap = computeTokenOverlap(clean, lastUtterance)
                val levSim = computeNormalizedLevenshteinSimilarity(clean, lastUtterance)
                val score = max(overlap, levSim)
                if (overlap >= 0.65f || levSim >= 0.62f) {
                    return EchoShieldVerdict(
                        isSelfEchoBlocked = true,
                        reason = "blocked_echo_similarity_match",
                        similarityScore = score
                    )
                }
            }
        }

        return EchoShieldVerdict(isSelfEchoBlocked = false, reason = "clear")
    }

    /**
     * Rolling quiet-frame RMS adaptive noise floor & zero-token-burn local VAD.
     * Drops pure background fan/traffic noise, coughs, sighs, or `<350ms` transient clicks locally.
     */
    fun recordQuietFrameRms(rms: Float): Float {
        val clamped = rms.coerceIn(0.005f, 0.85f)
        synchronized(lock) {
            if (quietRmsWindow.size >= MAX_NOISE_FLOOR_SAMPLES) {
                quietRmsWindow.removeFirst()
            }
            quietRmsWindow.addLast(clamped)
            val sorted = quietRmsWindow.sorted()
            val p60Index = ((sorted.size - 1) * 0.60f).toInt().coerceIn(0, sorted.lastIndex)
            val floor = sorted[p60Index].coerceIn(0.015f, 0.55f)
            _hardwareStatus.value = _hardwareStatus.value.copy(adaptiveNoiseFloorRms = floor)
            return floor
        }
    }

    fun evaluateLocalVad(
        speechRms: Float,
        speechDurationMs: Long
    ): LocalVadVerdict {
        val floor = synchronized(lock) { _hardwareStatus.value.adaptiveNoiseFloorRms }
        if (speechDurationMs < MIN_VALID_SPEECH_DURATION_MS) {
            return LocalVadVerdict(
                shouldProcessSpeech = false,
                reason = "dropped_short_click_under_350ms",
                noiseFloorRms = floor
            )
        }
        val minSpeechThreshold = max(floor * 1.65f, floor + 0.045f)
        if (speechRms < minSpeechThreshold) {
            return LocalVadVerdict(
                shouldProcessSpeech = false,
                reason = "dropped_below_adaptive_noise_floor",
                noiseFloorRms = floor
            )
        }
        return LocalVadVerdict(
            shouldProcessSpeech = true,
            reason = "valid_speech_above_noise_floor",
            noiseFloorRms = floor
        )
    }

    /**
     * Smart Thinking-Pause Endpointing:
     * Dynamically extends silence timeout from `1200ms` to `2600ms` on trailing Hinglish/Bengali/English
     * thinking fillers (`"aur"`, `"matlab"`, `"umm"`, `"lekin"`, `"actually"`, `"toh"`, `"ek minute"`, `"mane"`, `"ar"`).
     */
    fun computeEndpointSilenceTimeoutMs(
        partialTranscript: String,
        thinkingPauseExtensionEnabled: Boolean = true
    ): Long {
        if (!thinkingPauseExtensionEnabled) return BASE_ENDPOINT_SILENCE_MS
        val clean = partialTranscript.trim()
        if (clean.isEmpty()) return BASE_ENDPOINT_SILENCE_MS
        return if (THINKING_FILLER_TAIL_REGEX.containsMatchIn(clean)) {
            EXTENDED_THINKING_PAUSE_MS
        } else {
            BASE_ENDPOINT_SILENCE_MS
        }
    }

    /**
     * `SpeechRecognizer` stability & loop prevention for Stock Android / Motorola.
     * Returns jittered exponential backoff and explicit destroy/recreate flag for ERROR_BUSY/ERROR_AUDIO.
     */
    fun onRecognizerError(errorCode: Int, deterministicJitterMs: Long? = null): RecognizerBackoffDirective {
        val count = synchronized(lock) {
            consecutiveErrorCount = (consecutiveErrorCount + 1).coerceAtMost(8)
            consecutiveErrorCount
        }
        val baseDelay = when (errorCode) {
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 600L
            SpeechRecognizer.ERROR_AUDIO -> 700L
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 400L
            else -> 500L
        }
        val expFactor = 1L shl (count - 1).coerceAtMost(4)
        val jitter = deterministicJitterMs ?: ((count * 73L) % 180L)
        val totalDelay = (baseDelay * expFactor + jitter).coerceAtMost(MAX_BACKOFF_MS)
        val mustRecreate = errorCode == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
            errorCode == SpeechRecognizer.ERROR_AUDIO ||
            count >= 3

        synchronized(lock) {
            _hardwareStatus.value = _hardwareStatus.value.copy(
                lastSpeechErrorBackoffMs = totalDelay,
                consecutiveRecognizerErrors = count
            )
        }
        return RecognizerBackoffDirective(
            shouldRestart = true,
            delayMs = totalDelay,
            requiresDestroyAndRecreate = mustRecreate,
            reason = "recognizer_error_${errorCode}_attempt_$count"
        )
    }

    fun onRecognizerSuccess() {
        synchronized(lock) {
            consecutiveErrorCount = 0
            _hardwareStatus.value = _hardwareStatus.value.copy(
                lastSpeechErrorBackoffMs = 0L,
                consecutiveRecognizerErrors = 0
            )
        }
    }

    fun emitSubtleTickHaptic(context: Context) {
        runCatching {
            val appCtx = context.applicationContext
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (appCtx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appCtx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(18L, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
    }

    internal fun computeTokenOverlap(candidate: String, reference: String): Float {
        val cTokens = tokenizeForEcho(candidate)
        val rTokens = tokenizeForEcho(reference)
        if (cTokens.isEmpty() || rTokens.isEmpty()) return 0f
        val overlap = cTokens.count { it in rTokens }
        return overlap.toFloat() / cTokens.size.toFloat()
    }

    internal fun computeNormalizedLevenshteinSimilarity(a: String, b: String): Float {
        val s1 = normalizeForEcho(a)
        val s2 = normalizeForEcho(b)
        if (s1.isEmpty() || s2.isEmpty()) return 0f
        if (s1 == s2) return 1f
        if (s2.contains(s1) && s1.length >= 6) return 0.9f
        val maxLen = max(s1.length, s2.length)
        val dist = levenshteinDistance(s1.take(120), s2.take(120))
        return (1f - (dist.toFloat() / maxLen.toFloat())).coerceIn(0f, 1f)
    }

    private fun tokenizeForEcho(raw: String): Set<String> {
        return normalizeForEcho(raw)
            .split(' ')
            .filter { it.length >= 2 }
            .toSet()
    }

    private fun normalizeForEcho(raw: String): String {
        return raw.trim()
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}\\s]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun levenshteinDistance(s1: String, s2: String): Int {
        val m = s1.length
        val n = s2.length
        var prev = IntArray(n + 1) { it }
        var curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            for (j in 1..n) {
                val cost = if (s1[i - 1] == s2[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[n]
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
        synchronized(lock) {
            quietRmsWindow.clear()
            ttsSpeakingActive = false
            ttsEndedAtMs = 0L
            lastSpokenUtterance = ""
            consecutiveErrorCount = 0
            _hardwareStatus.value = AcousticHardwareStatus()
        }
    }
}
