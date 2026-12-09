package com.jarvis.assistant.calling.audio

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tanh

enum class MicGateState {
    LISTENING,
    ECHO_SUPPRESSED
}

data class MicFrameProcessResult(
    val gateState: MicGateState,
    val uplinkPcm16Le: ByteArray,
    val processedCallerShorts: ShortArray,
    val normalizedRms: Float,
    val callerSpeechDetected: Boolean
)

/**
 * Hardware-Accurate Half-Duplex Software Mic Gate & Caller Voice DSP Engine.
 *
 * Prevents self-echo loops without relying on OEM hardware AcousticEchoCanceler:
 * 1. Compares total outgoing PCM frames written to `AudioTrack` against hardware
 *    `AudioTrack.getPlaybackHeadPosition()` (unsigned 32-bit wrap-safe).
 * 2. Keeps uplink audio clean-zeroed while hardware buffer is draining AND for an
 *    acoustic tail cooldown (`450ms` default) afterward.
 * 3. During `LISTENING`, strips DC offset via a first-order high-pass filter, boosts
 *    caller voice (`2.2x`), and shapes peaks smoothly with a `tanh` soft-clipping limiter.
 */
class HalfDuplexMicGate(
    private val tailCooldownMs: Long = DEFAULT_TAIL_COOLDOWN_MS,
    private val preAmpGain: Float = DEFAULT_CALLER_PREAMP_GAIN,
    private val timeProviderMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()

    private var totalPcmFramesWritten: Long = 0L
    private var lastPlaybackActiveAtMs: Long = 0L
    private var playbackPendingOrDraining: Boolean = false

    // First-order DC-blocking high-pass filter state: y[n] = x[n] - x[n-1] + R * y[n-1]
    private var prevInputSample: Float = 0f
    private var prevOutputSample: Float = 0f

    fun reset() {
        synchronized(lock) {
            totalPcmFramesWritten = 0L
            lastPlaybackActiveAtMs = 0L
            playbackPendingOrDraining = false
            prevInputSample = 0f
            prevOutputSample = 0f
        }
    }

    /**
     * Marks that an audio chunk has been queued for playback without incrementing
     * `totalPcmFramesWritten`, preventing double-counting when the playback thread
     * writes the actual frames to `AudioTrack`.
     */
    fun markPlaybackQueued(nowMs: Long = timeProviderMs()) {
        synchronized(lock) {
            playbackPendingOrDraining = true
            lastPlaybackActiveAtMs = nowMs
        }
    }

    fun onPlaybackFramesEnqueuedOrWritten(
        frameCount: Int,
        nowMs: Long = timeProviderMs()
    ) {
        if (frameCount <= 0) return
        synchronized(lock) {
            totalPcmFramesWritten += frameCount.toLong()
            playbackPendingOrDraining = true
            lastPlaybackActiveAtMs = nowMs
        }
    }

    fun getTotalPcmFramesWritten(): Long = synchronized(lock) { totalPcmFramesWritten }

    fun onPlaybackFlushed(nowMs: Long = timeProviderMs()) {
        synchronized(lock) {
            totalPcmFramesWritten = 0L
            playbackPendingOrDraining = false
            lastPlaybackActiveAtMs = nowMs - tailCooldownMs
        }
    }

    /**
     * Evaluates whether hardware `AudioTrack` playback or the 450ms acoustic tail cooldown
     * is active right now.
     */
    fun currentGateState(
        playbackHeadPositionRaw: Int,
        queuedChunksPending: Int = 0,
        nowMs: Long = timeProviderMs()
    ): MicGateState {
        synchronized(lock) {
            val unsignedHead = playbackHeadPositionRaw.toLong() and 0xFFFFFFFFL
            val hardwarePlaying = queuedChunksPending > 0 || totalPcmFramesWritten > unsignedHead
            if (hardwarePlaying) {
                playbackPendingOrDraining = true
                lastPlaybackActiveAtMs = nowMs
                return MicGateState.ECHO_SUPPRESSED
            }
            playbackPendingOrDraining = false
            val elapsedSincePlaybackMs = (nowMs - lastPlaybackActiveAtMs).coerceAtLeast(0L)
            return if (lastPlaybackActiveAtMs > 0L && elapsedSincePlaybackMs < tailCooldownMs) {
                MicGateState.ECHO_SUPPRESSED
            } else {
                MicGateState.LISTENING
            }
        }
    }

    /**
     * Processes one mono 16kHz 16-bit PCM frame through the Half-Duplex gate and caller DSP chain.
     */
    fun processCaptureFrame(
        rawInputShorts: ShortArray,
        sampleCount: Int,
        playbackHeadPositionRaw: Int,
        queuedChunksPending: Int = 0,
        nowMs: Long = timeProviderMs()
    ): MicFrameProcessResult {
        val count = sampleCount.coerceIn(0, rawInputShorts.size)
        val state = currentGateState(playbackHeadPositionRaw, queuedChunksPending, nowMs)
        val outShorts = ShortArray(count)
        val outBytes = ByteArray(count * 2)

        if (state == MicGateState.ECHO_SUPPRESSED || count == 0) {
            // Reset filter state cleanly across echo mute gap so re-entry has zero click
            synchronized(lock) {
                prevInputSample = 0f
                prevOutputSample = 0f
            }
            return MicFrameProcessResult(
                gateState = MicGateState.ECHO_SUPPRESSED,
                uplinkPcm16Le = outBytes, // Zeroed clean PCM frame
                processedCallerShorts = outShorts,
                normalizedRms = 0f,
                callerSpeechDetected = false
            )
        }

        var sumSq = 0.0
        var localPrevX: Float
        var localPrevY: Float
        synchronized(lock) {
            localPrevX = prevInputSample
            localPrevY = prevOutputSample
        }

        for (i in 0 until count) {
            val x = rawInputShorts[i].toFloat()
            val hp = (x - localPrevX) + DC_HIGHPASS_R * localPrevY
            localPrevX = x
            localPrevY = hp

            // Adaptive 2.2x caller pre-amp with smooth tanh soft-clipping limiter
            val boosted = hp * preAmpGain
            val limitedFloat = tanh((boosted / 32768.0)) * 32767.0
            val sample = limitedFloat.toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            outShorts[i] = sample

            val pos = i * 2
            outBytes[pos] = (sample.toInt() and 0xFF).toByte()
            outBytes[pos + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()

            val norm = sample.toDouble() / 32768.0
            sumSq += norm * norm
        }

        synchronized(lock) {
            prevInputSample = localPrevX
            prevOutputSample = localPrevY
        }

        val rms = sqrt(sumSq / count.toDouble()).toFloat()
        val normalizedRms = (rms * 3.5f).coerceIn(0f, 1f)
        val speechDetected = (rms * 32768.0) >= CALLER_SPEECH_RMS_THRESHOLD

        return MicFrameProcessResult(
            gateState = MicGateState.LISTENING,
            uplinkPcm16Le = outBytes,
            processedCallerShorts = outShorts,
            normalizedRms = normalizedRms,
            callerSpeechDetected = speechDetected
        )
    }

    companion object {
        const val DEFAULT_TAIL_COOLDOWN_MS = 400L
        const val DEFAULT_CALLER_PREAMP_GAIN = 2.2f
        private const val DC_HIGHPASS_R = 0.992f
        private const val CALLER_SPEECH_RMS_THRESHOLD = 360.0
    }
}
