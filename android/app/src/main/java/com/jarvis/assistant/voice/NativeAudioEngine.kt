package com.jarvis.assistant.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Ultra-low-latency native full-duplex PCM audio engine for Gemini Live:
 * - Capture: 16kHz 16-bit PCM mono (`VOICE_COMMUNICATION` with hardware AEC/NS/AGC)
 * - Playback: 24kHz 16-bit PCM mono (`PERFORMANCE_MODE_LOW_LATENCY`, dedicated writer thread)
 * - Instant `<40ms` barge-in (`interruptPlayback()`)
 * - Lock-free normalized RMS `audioLevelFlow` (0f..1f) feeding the 120Hz `SculptedClayOrb`
 */
class NativeAudioEngine(private val appContext: Context) {

    private val running = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val aiSpeaking = AtomicBoolean(false)

    private val _audioLevelFlow = MutableStateFlow(0f)
    val audioLevelFlow: StateFlow<Float> = _audioLevelFlow.asStateFlow()

    private val playbackQueue = LinkedBlockingQueue<ByteArray>(160)
    private val queuedPlaybackBytes = java.util.concurrent.atomic.AtomicInteger(0)
    private val needsUtterancePreRoll = AtomicBoolean(true)

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null

    private var captureThread: Thread? = null
    private var playbackThread: Thread? = null
    private val focusController by lazy { AssistantAudioFocusController.getInstance(appContext) }

    @Volatile
    private var pcmCaptureCallback: ((ByteArray) -> Unit)? = null

    fun setMuted(isMuted: Boolean) {
        muted.set(isMuted)
        if (running.get()) {
            if (isMuted) {
                focusController.release(FOCUS_TAG_LIVE_LISTENING)
            } else {
                focusController.acquire(FOCUS_TAG_LIVE_LISTENING)
            }
        }
        if (isMuted && !aiSpeaking.get()) {
            _audioLevelFlow.value = 0f
        }
    }

    fun isMuted(): Boolean = muted.get()

    fun isRunning(): Boolean = running.get()

    @SuppressLint("MissingPermission")
    fun start(onPcmChunkCaptured: (ByteArray) -> Unit): Boolean {
        if (running.getAndSet(true)) {
            pcmCaptureCallback = onPcmChunkCaptured
            return true
        }
        pcmCaptureCallback = onPcmChunkCaptured
        playbackQueue.clear()
        queuedPlaybackBytes.set(0)
        needsUtterancePreRoll.set(true)
        if (!muted.get()) {
            focusController.acquire(FOCUS_TAG_LIVE_LISTENING)
        }

        val minRecBuf = AudioRecord.getMinBufferSize(
            CAPTURE_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)

        val record = tryCreateAudioRecord(minRecBuf * 2)

        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            record?.release()
            running.set(false)
            abandonAudioFocus()
            return false
        }

        audioRecord = record
        attachHardwareEffects(record.audioSessionId)

        val minPlayBuf = AudioTrack.getMinBufferSize(
            PLAYBACK_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4800)

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(PLAYBACK_SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()

        // Use a jitter-resistant 4x hardware buffer (~400ms cushion at 24kHz) without
        // fragile FAST_TRACK underrun starvation when network WebSocket frames arrive in bursts.
        val playbackBufferBytes = (minPlayBuf * 4).coerceAtLeast(19_200)
        val trackBuilder = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(playbackBufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            trackBuilder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
        }

        val track = try {
            trackBuilder.build()
        } catch (_: Exception) {
            null
        }
        if (track == null || track.state != AudioTrack.STATE_INITIALIZED) {
            track?.release()
            stop()
            return false
        }
        audioTrack = track
        track.play()

        captureThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val chunkBytes = ByteArray(CAPTURE_CHUNK_BYTES)
            var lastAcousticSampleMs = 0L
            try {
                record.startRecording()
                while (running.get()) {
                    val read = record.read(chunkBytes, 0, chunkBytes.size)
                    if (read > 0) {
                        if (!muted.get()) {
                            val slice = chunkBytes.copyOf(read)
                            if (!aiSpeaking.get()) {
                                val rms = computeNormalizedRms(slice)
                                _audioLevelFlow.value = (_audioLevelFlow.value * 0.55f + rms * 0.45f).coerceIn(0f, 1f)
                                val now = System.currentTimeMillis()
                                if (now - lastAcousticSampleMs >= 100L) {
                                    lastAcousticSampleMs = now
                                    com.jarvis.assistant.hyperawareness.LocalAcousticMoodSensor.onRmsFrame(
                                        rawRms = rms,
                                        nowMillis = now
                                    )
                                }
                            }
                            pcmCaptureCallback?.invoke(slice)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }, "JarvisPcmCapture").apply {
            isDaemon = true
            start()
        }

        playbackThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            var emptyElapsedMs = 0L
            var isFirstChunkOfUtterance = true
            try {
                while (running.get()) {
                    if (needsUtterancePreRoll.get() && playbackQueue.isNotEmpty()) {
                        // Adaptive pre-roll jitter buffer (~160ms of 24kHz 16-bit PCM = 7680 bytes, max wait 130ms)
                        // Prevents micro-stutters when the first WebSocket audio chunk arrives slightly ahead of subsequent chunks.
                        val waitStart = System.currentTimeMillis()
                        while (running.get() &&
                            needsUtterancePreRoll.get() &&
                            queuedPlaybackBytes.get() < PRE_ROLL_TARGET_BYTES &&
                            (System.currentTimeMillis() - waitStart) < PRE_ROLL_MAX_WAIT_MS
                        ) {
                            Thread.sleep(12L)
                        }
                        needsUtterancePreRoll.set(false)
                        isFirstChunkOfUtterance = true
                    }

                    val pcm = playbackQueue.poll(60L, TimeUnit.MILLISECONDS)
                    if (pcm == null) {
                        emptyElapsedMs += 60L
                        // Hold speaking state & audio focus across brief inter-packet jitter up to 380ms
                        // so Android audio ducking and AEC never pump mid-sentence.
                        if (aiSpeaking.get() && playbackQueue.isEmpty() && emptyElapsedMs >= SPEAKING_RELEASE_HYSTERESIS_MS) {
                            aiSpeaking.set(false)
                            needsUtterancePreRoll.set(true)
                            isFirstChunkOfUtterance = true
                            queuedPlaybackBytes.set(0)
                            focusController.release(FOCUS_TAG_LIVE_SPEAKING)
                        }
                        continue
                    }

                    emptyElapsedMs = 0L
                    queuedPlaybackBytes.addAndGet(-pcm.size)
                    if (queuedPlaybackBytes.get() < 0) queuedPlaybackBytes.set(0)

                    val activeTrack = audioTrack ?: break
                    if (!aiSpeaking.getAndSet(true)) {
                        focusController.acquire(FOCUS_TAG_LIVE_SPEAKING)
                    }

                    val processedPcm = if (isFirstChunkOfUtterance) {
                        isFirstChunkOfUtterance = false
                        applyMicroFadeIn(pcm)
                    } else {
                        pcm
                    }

                    val rms = computeNormalizedRms(processedPcm)
                    _audioLevelFlow.value = (_audioLevelFlow.value * 0.45f + rms * 0.55f).coerceIn(0f, 1f)
                    if (activeTrack.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        runCatching { activeTrack.play() }
                    }
                    activeTrack.write(processedPcm, 0, processedPcm.size)
                }
            } catch (_: Exception) {
            } finally {
                aiSpeaking.set(false)
                queuedPlaybackBytes.set(0)
                needsUtterancePreRoll.set(true)
                focusController.release(FOCUS_TAG_LIVE_SPEAKING)
            }
        }, "JarvisPcmPlayback").apply {
            isDaemon = true
            start()
        }

        return true
    }

    fun enqueuePlaybackPcm(pcm24kMono: ByteArray) {
        if (!running.get() || pcm24kMono.isEmpty()) return
        focusController.acquire(FOCUS_TAG_LIVE_SPEAKING)
        if (!playbackQueue.offer(pcm24kMono)) {
            val dropped = playbackQueue.poll()
            if (dropped != null) {
                queuedPlaybackBytes.addAndGet(-dropped.size)
            }
            if (playbackQueue.offer(pcm24kMono)) {
                queuedPlaybackBytes.addAndGet(pcm24kMono.size)
            }
        } else {
            queuedPlaybackBytes.addAndGet(pcm24kMono.size)
        }
    }

    /**
     * Instant barge-in flush (<40ms) when the user interrupts JARVIS mid-sentence.
     */
    fun interruptPlayback() {
        playbackQueue.clear()
        queuedPlaybackBytes.set(0)
        needsUtterancePreRoll.set(true)
        aiSpeaking.set(false)
        focusController.release(FOCUS_TAG_LIVE_SPEAKING)
        val track = audioTrack ?: return
        try {
            track.pause()
            track.flush()
            track.play()
        } catch (_: Exception) {
        }
    }

    fun stop() {
        running.set(false)
        aiSpeaking.set(false)
        pcmCaptureCallback = null
        playbackQueue.clear()
        _audioLevelFlow.value = 0f

        try {
            captureThread?.interrupt()
            playbackThread?.interrupt()
        } catch (_: Exception) {
        }
        captureThread = null
        playbackThread = null

        releaseHardwareEffects()

        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null

        try {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Exception) {
        }
        audioTrack = null

        abandonAudioFocus()
    }

    private fun attachHardwareEffects(sessionId: Int) {
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {
        }
        try {
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {
        }
        try {
            if (AutomaticGainControl.isAvailable()) {
                agc = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseHardwareEffects() {
        runCatching { aec?.release() }
        runCatching { ns?.release() }
        runCatching { agc?.release() }
        aec = null
        ns = null
        agc = null
    }

    @SuppressLint("MissingPermission")
    private fun tryCreateAudioRecord(bufferSizeBytes: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            val candidate = try {
                AudioRecord(
                    source,
                    CAPTURE_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSizeBytes
                )
            } catch (_: Exception) {
                null
            }
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            candidate?.release()
        }
        return null
    }

    private fun abandonAudioFocus() {
        focusController.release(FOCUS_TAG_LIVE_SPEAKING)
        focusController.release(FOCUS_TAG_LIVE_LISTENING)
    }

    companion object {
        const val CAPTURE_SAMPLE_RATE = 16_000
        const val PLAYBACK_SAMPLE_RATE = 24_000
        // ~40ms frame at 16kHz 16-bit mono = 1280 bytes
        const val CAPTURE_CHUNK_BYTES = 1280
        // ~160ms of 24kHz 16-bit mono = 7680 bytes pre-roll cushion before utterance start
        private const val PRE_ROLL_TARGET_BYTES = 7_680
        private const val PRE_ROLL_MAX_WAIT_MS = 130L
        // Hold speaking state/audio focus across brief inter-packet network jitter up to 380ms
        private const val SPEAKING_RELEASE_HYSTERESIS_MS = 380L
        private const val FOCUS_TAG_LIVE_LISTENING = "live_listening"
        private const val FOCUS_TAG_LIVE_SPEAKING = "live_speaking"

        /**
         * Applies a smooth 6ms (~144 samples at 24kHz) linear fade-in ramp on the first chunk
         * of a speaking turn to eliminate onset clicks/pops.
         */
        fun applyMicroFadeIn(pcm16Le: ByteArray): ByteArray {
            if (pcm16Le.size < 8) return pcm16Le
            val out = pcm16Le.copyOf()
            val rampSamples = minOf(144, out.size / 2)
            for (s in 0 until rampSamples) {
                val byteIdx = s * 2
                val lo = out[byteIdx].toInt() and 0xFF
                val hi = out[byteIdx + 1].toInt() shl 8
                val sample = (hi or lo).toShort().toInt()
                val gain = (s + 1).toFloat() / rampSamples.toFloat()
                val scaled = (sample * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out[byteIdx] = (scaled and 0xFF).toByte()
                out[byteIdx + 1] = ((scaled shr 8) and 0xFF).toByte()
            }
            return out
        }

        fun computeNormalizedRms(pcm16Le: ByteArray): Float {
            if (pcm16Le.size < 2) return 0f
            var sumSq = 0.0
            var samples = 0
            var i = 0
            while (i + 1 < pcm16Le.size) {
                val lo = pcm16Le[i].toInt() and 0xFF
                val hi = pcm16Le[i + 1].toInt() shl 8
                val sample = (hi or lo).toShort().toDouble() / 32768.0
                sumSq += sample * sample
                samples++
                i += 2
            }
            if (samples == 0) return 0f
            val rms = sqrt(sumSq / samples)
            return (rms * 3.8).toFloat().coerceIn(0f, 1f)
        }
    }
}
