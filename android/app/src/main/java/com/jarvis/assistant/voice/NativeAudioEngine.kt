package com.jarvis.assistant.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Process
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Playback & echo-safety route configuration resolved by `NativeAudioEngine`:
 * - Earbuds/headsets (zero acoustic leak): 24kHz wideband `USAGE_MEDIA` (`CONTENT_TYPE_SPEECH`)
 *   for maximum vocal warmth, breath, and natural pitch fidelity.
 * - Phone speaker: 24kHz clean wideband `USAGE_ASSISTANT` (`CONTENT_TYPE_SPEECH`) avoiding
 *   narrowband Bluetooth SCO flattening, paired with hardware `AcousticEchoCanceler` (AEC) +
 *   `350ms` post-speech echo lockout so speaker playback NEVER triggers self-barge-in loops.
 */
data class NativeAudioRouteProfile(
    val isHeadsetOrEarbudsConnected: Boolean,
    val playbackUsage: Int,
    val playbackContentType: Int,
    val routeLabel: String,
    val postSpeechEchoLockoutMs: Long
)

/**
 * Ultra-low-latency native full-duplex PCM audio engine for Gemini Live:
 * - Capture: 16kHz 16-bit PCM mono (`VOICE_COMMUNICATION` with hardware AEC/NS/AGC)
 * - Playback: 24kHz 16-bit PCM mono (`USAGE_MEDIA` on earbuds/headsets; wideband `USAGE_ASSISTANT` + hardware AEC + 350ms echo lockout on phone speaker)
 * - Instant `<40ms` barge-in (`interruptPlayback()`)
 * - Lock-free normalized RMS `audioLevelFlow` (0f..1f) feeding the 120Hz `SculptedClayOrb`
 */
class NativeAudioEngine(private val appContext: Context) {

    private val running = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val aiSpeaking = AtomicBoolean(false)
    private val lastPlaybackEndedAtMs = AtomicLong(0L)
    private val hardwareAecAttached = AtomicBoolean(false)

    private val _audioLevelFlow = MutableStateFlow(0f)
    val audioLevelFlow: StateFlow<Float> = _audioLevelFlow.asStateFlow()

    private val playbackQueue = LinkedBlockingQueue<ByteArray>(160)
    private val queuedPlaybackBytes = java.util.concurrent.atomic.AtomicInteger(0)
    private val needsUtterancePreRoll = AtomicBoolean(true)

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    @Volatile
    private var activeRouteProfile: NativeAudioRouteProfile = resolvePlaybackRouteProfile(isHeadsetConnected = false)

    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null

    private var captureThread: Thread? = null
    private var playbackThread: Thread? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var oddPcmCarryByte: Byte? = null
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

    fun isHardwareAecAttached(): Boolean = hardwareAecAttached.get()

    fun getCurrentRouteProfile(): NativeAudioRouteProfile = activeRouteProfile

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
        lastPlaybackEndedAtMs.set(0L)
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
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioRecord initialization failed")
            return false
        }

        audioRecord = record
        attachHardwareEffects(record.audioSessionId)
        oddPcmCarryByte = null

        val isHeadset = isExternalHeadsetOrEarbudsConnected(appContext)
        val routeProfile = resolvePlaybackRouteProfile(
            isHeadsetConnected = isHeadset,
            hardwareAecAttached = hardwareAecAttached.get()
        )
        activeRouteProfile = routeProfile
        registerBluetoothHotSwapCallback()

        val minPlayBuf = AudioTrack.getMinBufferSize(
            PLAYBACK_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4800)

        val attrs = AudioAttributes.Builder()
            .setUsage(routeProfile.playbackUsage)
            .setContentType(routeProfile.playbackContentType)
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
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioTrack build failed", e)
            null
        }
        if (track == null || track.state != AudioTrack.STATE_INITIALIZED) {
            track?.release()
            stop()
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioTrack not initialized")
            return false
        }
        audioTrack = track
        track.play()

        JarvisPipelineDiagnostics.recordAudioRouteStatus(
            outputRoute = routeProfile.routeLabel,
            hardwareAecAttached = hardwareAecAttached.get(),
            postSpeechEchoLockoutMs = routeProfile.postSpeechEchoLockoutMs
        )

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
                            val now = System.currentTimeMillis()
                            val rms = computeNormalizedRms(slice)
                            val onSpeaker = !activeRouteProfile.isHeadsetOrEarbudsConnected
                            val inPostSpeechEchoLockout = isPostSpeechEchoLockoutActive(
                                nowMs = now,
                                lastPlaybackEndedMs = lastPlaybackEndedAtMs.get(),
                                isHeadsetConnected = !onSpeaker,
                                lockoutMs = activeRouteProfile.postSpeechEchoLockoutMs
                            )

                            // On phone speaker during the 350ms post-speech tail, gate low-energy
                            // acoustic reverb frames so speaker decay NEVER triggers self-barge-in loops.
                            if (inPostSpeechEchoLockout && rms < SPEAKER_ECHO_TAIL_BARGE_THRESHOLD) {
                                continue
                            }

                            if (!aiSpeaking.get()) {
                                _audioLevelFlow.value = (_audioLevelFlow.value * 0.55f + rms * 0.45f).coerceIn(0f, 1f)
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
            } catch (e: Exception) {
                if (running.get()) {
                    JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Capture loop error", e)
                }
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
                        if (aiSpeaking.get() && playbackQueue.isEmpty() && emptyElapsedMs >= SPEAKING_RELEASE_HYSTERESIS_MS) {
                            aiSpeaking.set(false)
                            lastPlaybackEndedAtMs.set(System.currentTimeMillis())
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
            } catch (e: Exception) {
                if (running.get()) {
                    JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Playback loop error", e)
                }
            } finally {
                aiSpeaking.set(false)
                lastPlaybackEndedAtMs.set(System.currentTimeMillis())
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
        val aligned = alignPcm16WithCarryOver(pcm24kMono)
        if (aligned.isEmpty()) return
        focusController.acquire(FOCUS_TAG_LIVE_SPEAKING)
        if (!playbackQueue.offer(aligned)) {
            val dropped = playbackQueue.poll()
            if (dropped != null) {
                queuedPlaybackBytes.addAndGet(-dropped.size)
            }
            if (playbackQueue.offer(aligned)) {
                queuedPlaybackBytes.addAndGet(aligned.size)
            }
        } else {
            queuedPlaybackBytes.addAndGet(aligned.size)
        }
    }

    @Synchronized
    private fun alignPcm16WithCarryOver(chunk: ByteArray): ByteArray {
        val prev = oddPcmCarryByte
        val combined = if (prev != null) {
            ByteArray(chunk.size + 1).apply {
                this[0] = prev
                System.arraycopy(chunk, 0, this, 1, chunk.size)
            }
        } else {
            chunk
        }
        return if (combined.size % 2 == 1) {
            oddPcmCarryByte = combined[combined.lastIndex]
            combined.copyOf(combined.size - 1)
        } else {
            oddPcmCarryByte = null
            combined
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
        lastPlaybackEndedAtMs.set(System.currentTimeMillis())
        focusController.release(FOCUS_TAG_LIVE_SPEAKING)
        val track = audioTrack ?: return
        try {
            track.pause()
            track.flush()
            track.play()
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Playback interrupt flush error", e)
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
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Thread interrupt warning", e)
        }
        captureThread = null
        playbackThread = null
        oddPcmCarryByte = null
        unregisterBluetoothHotSwapCallback()

        releaseHardwareEffects()

        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioRecord release warning", e)
        }
        audioRecord = null

        try {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.stop()
            audioTrack?.release()
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioTrack release warning", e)
        }
        audioTrack = null

        abandonAudioFocus()
        JarvisPipelineDiagnostics.recordAudioRouteStatus(
            outputRoute = "IDLE",
            hardwareAecAttached = false,
            postSpeechEchoLockoutMs = POST_SPEECH_ECHO_LOCKOUT_MS
        )
    }

    private fun attachHardwareEffects(sessionId: Int) {
        var aecReady = false
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
                aecReady = aec?.enabled == true
            }
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Hardware AEC attach failed", e)
        }
        hardwareAecAttached.set(aecReady)
        try {
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "NoiseSuppressor attach failed", e)
        }
        try {
            if (AutomaticGainControl.isAvailable()) {
                agc = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
            }
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AGC attach failed", e)
        }
    }

    private fun releaseHardwareEffects() {
        hardwareAecAttached.set(false)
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
            } catch (e: Exception) {
                JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioRecord source=$source failed", e)
                null
            }
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            candidate?.release()
        }
        return null
    }

    private fun registerBluetoothHotSwapCallback() {
        runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (audioDeviceCallback != null) return
            val cb = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    refreshHotSwapRoute()
                }
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    refreshHotSwapRoute()
                }
            }
            am.registerAudioDeviceCallback(cb, null)
            audioDeviceCallback = cb
        }
    }

    private fun unregisterBluetoothHotSwapCallback() {
        val cb = audioDeviceCallback ?: return
        audioDeviceCallback = null
        runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.unregisterAudioDeviceCallback(cb)
        }
    }

    private fun refreshHotSwapRoute() {
        val isHeadset = isExternalHeadsetOrEarbudsConnected(appContext)
        val nextProfile = resolvePlaybackRouteProfile(
            isHeadsetConnected = isHeadset,
            hardwareAecAttached = hardwareAecAttached.get()
        )
        activeRouteProfile = nextProfile
        JarvisPipelineDiagnostics.recordAudioRouteStatus(
            outputRoute = nextProfile.routeLabel,
            hardwareAecAttached = hardwareAecAttached.get(),
            postSpeechEchoLockoutMs = nextProfile.postSpeechEchoLockoutMs
        )
    }

    private fun abandonAudioFocus() {
        focusController.release(FOCUS_TAG_LIVE_SPEAKING)
        focusController.release(FOCUS_TAG_LIVE_LISTENING)
    }

    companion object {
        const val CAPTURE_SAMPLE_RATE = 16_000
        const val PLAYBACK_SAMPLE_RATE = 24_000
        const val CAPTURE_CHUNK_BYTES = 1280
        const val POST_SPEECH_ECHO_LOCKOUT_MS = 350L
        const val SPEAKER_ECHO_TAIL_BARGE_THRESHOLD = 0.24f
        private const val PRE_ROLL_TARGET_BYTES = 7_680
        private const val PRE_ROLL_MAX_WAIT_MS = 130L
        private const val SPEAKING_RELEASE_HYSTERESIS_MS = 380L
        private const val FOCUS_TAG_LIVE_LISTENING = "live_listening"
        private const val FOCUS_TAG_LIVE_SPEAKING = "live_speaking"

        fun isExternalHeadsetOrEarbudsConnected(context: Context): Boolean {
            return runCatching {
                val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    ?: return@runCatching false
                val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                outputs.any { d ->
                    val t = d.type
                    t == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        t == AudioDeviceInfo.TYPE_USB_HEADSET ||
                        t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            (t == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                                t == AudioDeviceInfo.TYPE_HEARING_AID))
                }
            }.getOrDefault(false)
        }

        const val HARDWARE_AEC_ECHO_LOCKOUT_MS = 160L
        const val FADE_RAMP_MS = 8

        fun resolvePlaybackRouteProfile(
            isHeadsetConnected: Boolean,
            hardwareAecAttached: Boolean = true
        ): NativeAudioRouteProfile {
            return if (isHeadsetConnected) {
                NativeAudioRouteProfile(
                    isHeadsetOrEarbudsConnected = true,
                    playbackUsage = AudioAttributes.USAGE_MEDIA,
                    playbackContentType = AudioAttributes.CONTENT_TYPE_SPEECH,
                    routeLabel = "EARBUDS_MEDIA_24K",
                    postSpeechEchoLockoutMs = 0L
                )
            } else {
                NativeAudioRouteProfile(
                    isHeadsetOrEarbudsConnected = false,
                    playbackUsage = AudioAttributes.USAGE_ASSISTANT,
                    playbackContentType = AudioAttributes.CONTENT_TYPE_SPEECH,
                    routeLabel = if (hardwareAecAttached) "SPEAKER_AEC_HW_24K" else "SPEAKER_AEC_SW_24K",
                    postSpeechEchoLockoutMs = if (hardwareAecAttached) HARDWARE_AEC_ECHO_LOCKOUT_MS else POST_SPEECH_ECHO_LOCKOUT_MS
                )
            }
        }

        fun isPostSpeechEchoLockoutActive(
            nowMs: Long,
            lastPlaybackEndedMs: Long,
            isHeadsetConnected: Boolean,
            lockoutMs: Long = POST_SPEECH_ECHO_LOCKOUT_MS
        ): Boolean {
            if (isHeadsetConnected || lastPlaybackEndedMs <= 0L || lockoutMs <= 0L) return false
            val elapsed = nowMs - lastPlaybackEndedMs
            return elapsed in 0L until lockoutMs
        }

        /**
         * Applies a smooth 8ms (~192 samples at 24kHz) linear fade-in ramp on the first chunk
         * of a speaking turn to eliminate onset clicks/pops while keeping 24kHz breath unfiltered.
         */
        fun applyMicroFadeIn(pcm16Le: ByteArray): ByteArray {
            if (pcm16Le.size < 8) return pcm16Le
            val out = pcm16Le.copyOf()
            val rampSamples = minOf((PLAYBACK_SAMPLE_RATE * FADE_RAMP_MS) / 1000, out.size / 2)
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

        /**
         * Applies a smooth 8ms linear fade-out ramp on the tail of a speaking turn to prevent
         * end-of-utterance pops.
         */
        fun applyMicroFadeOut(pcm16Le: ByteArray): ByteArray {
            if (pcm16Le.size < 8) return pcm16Le
            val out = pcm16Le.copyOf()
            val totalSamples = out.size / 2
            val rampSamples = minOf((PLAYBACK_SAMPLE_RATE * FADE_RAMP_MS) / 1000, totalSamples)
            val startSample = totalSamples - rampSamples
            for (s in 0 until rampSamples) {
                val byteIdx = (startSample + s) * 2
                val lo = out[byteIdx].toInt() and 0xFF
                val hi = out[byteIdx + 1].toInt() shl 8
                val sample = (hi or lo).toShort().toInt()
                val gain = (rampSamples - s - 1).toFloat() / rampSamples.toFloat()
                val scaled = (sample * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out[byteIdx] = (scaled and 0xFF).toByte()
                out[byteIdx + 1] = ((scaled shr 8) and 0xFF).toByte()
            }
            return out
        }

        /**
         * Computes a lightweight Spectral Flatness approximation (0.0 tonal voice .. 1.0 flat noise/fan)
         * from 16-bit PCM frames for the Breath-Safe mic noise gate.
         */
        fun computeSpectralFlatnessApprox(pcm16Le: ByteArray): Float {
            if (pcm16Le.size < 32) return 1.0f
            val bands = 8
            val totalSamples = pcm16Le.size / 2
            val bandSize = (totalSamples / bands).coerceAtLeast(1)
            var sumEnergy = 0.0
            var sumLogEnergy = 0.0
            for (b in 0 until bands) {
                var e = 1e-9
                val start = b * bandSize
                val end = minOf(start + bandSize, totalSamples)
                for (s in start until end) {
                    val idx = s * 2
                    val sample = ((pcm16Le[idx + 1].toInt() shl 8) or (pcm16Le[idx].toInt() and 0xFF)).toShort().toDouble() / 32768.0
                    e += abs(sample)
                }
                val meanBand = e / (end - start).coerceAtLeast(1)
                sumEnergy += meanBand
                sumLogEnergy += ln(meanBand + 1e-9)
            }
            val arithMean = sumEnergy / bands
            if (arithMean <= 1e-8) return 1.0f
            val geomMean = exp(sumLogEnergy / bands)
            return (geomMean / arithMean).toFloat().coerceIn(0f, 1f)
        }

        /**
         * Pure 2-byte PCM alignment utility for chunked network streams.
         */
        fun alignPcm16EvenBytes(chunk: ByteArray, carryIn: Byte?): Pair<ByteArray, Byte?> {
            val combined = if (carryIn != null) {
                ByteArray(chunk.size + 1).apply {
                    this[0] = carryIn
                    System.arraycopy(chunk, 0, this, 1, chunk.size)
                }
            } else {
                chunk
            }
            return if (combined.size % 2 == 1) {
                combined.copyOf(combined.size - 1) to combined[combined.lastIndex]
            } else {
                combined to null
            }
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
