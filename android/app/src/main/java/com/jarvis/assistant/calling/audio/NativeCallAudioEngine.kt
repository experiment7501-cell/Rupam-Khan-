package com.jarvis.assistant.calling.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Process
import com.jarvis.assistant.JarvisVoiceService
import com.jarvis.assistant.autopilot.CallerIntelligencePipeline
import com.jarvis.assistant.calling.recorder.DualTrackCallRecorder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * 100% Native Kotlin Real-Time Telephony Audio Engine for Gemini Live AI Calls.
 *
 * Guarantees:
 * 1. Single Voice Source Lock: halts ambient TTS / voice services on start so opening
 *    greeting and replies originate exclusively from Gemini Live on a single AudioTrack.
 * 2. Hardware-Accurate Half-Duplex Software Gate (`HalfDuplexMicGate`): uses live
 *    `AudioTrack.getPlaybackHeadPosition()` vs `totalPcmFramesWritten` + 450ms cooldown,
 *    streaming clean zeroed PCM frames to Gemini Live while speaking/cooling.
 * 3. Hardware AEC Disabled: opens `VOICE_RECOGNITION` (fallback `MIC`) with hardware AEC
 *    explicitly disabled so far-end speakerphone callers are never suppressed, enhanced with
 *    DC-offset high-pass + 2.2x pre-amp + `tanh` soft-clipping limiter.
 * 4. Single-Pipeline Dual-Track Feeding: shares captured caller frames & 24kHz Gemini Live
 *    playback frames directly with `DualTrackCallRecorder` (zero duplicate `AudioRecord`).
 * 5. `<100ms` Atomic Human Takeover: instantly halts playback, flushes buffers, releases
 *    hardware handles & AudioFocus without stalling the caller thread.
 */
class NativeCallAudioEngine(
    private val appContext: Context,
    private val recorder: DualTrackCallRecorder
) {
    val micGate = HalfDuplexMicGate()

    private val running = AtomicBoolean(false)
    private val _gateState = MutableStateFlow(MicGateState.LISTENING)
    val gateState: StateFlow<MicGateState> = _gateState.asStateFlow()

    private val _audioLevelFlow = MutableStateFlow(0f)
    val audioLevelFlow: StateFlow<Float> = _audioLevelFlow.asStateFlow()

    private val playbackQueue = LinkedBlockingQueue<ByteArray>(128)

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    @Volatile
    private var noiseSuppressor: NoiseSuppressor? = null

    @Volatile
    private var captureThread: Thread? = null

    @Volatile
    private var playbackThread: Thread? = null

    @Volatile
    private var focusRequest: AudioFocusRequest? = null

    @Volatile
    private var onUplinkPcm16k: ((ByteArray) -> Unit)? = null

    @Volatile
    private var onCallerSpeechActivity: (() -> Unit)? = null

    @Volatile
    private var prevAudioMode: Int = AudioManager.MODE_NORMAL

    @Volatile
    private var prevSpeakerOn: Boolean = false

    fun isRunning(): Boolean = running.get()

    @SuppressLint("MissingPermission")
    fun start(
        useSpeakerphone: Boolean = true,
        onUplinkChunk: (ByteArray) -> Unit,
        onCallerActivity: (() -> Unit)? = null
    ): Boolean {
        if (running.getAndSet(true)) {
            onUplinkPcm16k = onUplinkChunk
            onCallerSpeechActivity = onCallerActivity
            return true
        }

        // 1. Single Voice Source Lock — stop any competing TTS/voice service before opening call track
        runCatching { CallerIntelligencePipeline.getInstance(appContext).stopSpeaking() }
        runCatching { JarvisVoiceService.setPhoneCallActive(appContext, true) }

        micGate.reset()
        playbackQueue.clear()
        onUplinkPcm16k = onUplinkChunk
        onCallerSpeechActivity = onCallerActivity
        _gateState.value = MicGateState.LISTENING
        _audioLevelFlow.value = 0f

        configureCallAudioRoutingAndFocus(useSpeakerphone)

        val record = openCallCaptureAudioRecord()
        if (record == null) {
            running.set(false)
            releaseCallAudioRoutingAndFocus()
            runCatching { JarvisVoiceService.setPhoneCallActive(appContext, false) }
            return false
        }
        audioRecord = record
        disableHardwareAecAndAttachNs(record.audioSessionId)

        val track = buildLowLatencyCallAudioTrack()
        if (track == null) {
            runCatching { record.release() }
            audioRecord = null
            running.set(false)
            releaseCallAudioRoutingAndFocus()
            runCatching { JarvisVoiceService.setPhoneCallActive(appContext, false) }
            return false
        }
        audioTrack = track
        runCatching { track.play() }

        captureThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val shortBuf = ShortArray(CAPTURE_FRAME_SHORTS)
            val rawScratch = ShortArray(CAPTURE_FRAME_SHORTS)
            try {
                record.startRecording()
                while (running.get()) {
                    val readShorts = try {
                        record.read(shortBuf, 0, shortBuf.size)
                    } catch (_: Exception) {
                        -1
                    }
                    if (!running.get()) break
                    if (readShorts <= 0) continue

                    val headPos = try {
                        audioTrack?.playbackHeadPosition ?: 0
                    } catch (_: Exception) {
                        0
                    }
                    val queued = playbackQueue.size
                    val res = micGate.processCaptureFrame(
                        rawInputShorts = shortBuf,
                        sampleCount = readShorts,
                        playbackHeadPositionRaw = headPos,
                        queuedChunksPending = queued
                    )
                    _gateState.value = res.gateState

                    if (res.gateState == MicGateState.LISTENING) {
                        _audioLevelFlow.value = (_audioLevelFlow.value * 0.45f + res.normalizedRms * 0.55f).coerceIn(0f, 1f)
                        if (res.callerSpeechDetected) {
                            onCallerSpeechActivity?.invoke()
                        }
                        recorder.writeMixedFrame(
                            callerShorts = res.processedCallerShorts,
                            sampleCount = readShorts,
                            isAiPlaybackWindow = false
                        )
                    } else {
                        System.arraycopy(shortBuf, 0, rawScratch, 0, readShorts)
                        recorder.writeMixedFrame(
                            callerShorts = rawScratch,
                            sampleCount = readShorts,
                            isAiPlaybackWindow = true
                        )
                    }

                    // Always stream 16kHz PCM frame (zeroed during ECHO_SUPPRESSED, DSP-boosted during LISTENING)
                    onUplinkPcm16k?.invoke(res.uplinkPcm16Le)
                }
            } catch (_: Exception) {
            }
        }, "JarvisNativeCallCapture").apply {
            isDaemon = true
            start()
        }

        playbackThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            try {
                while (running.get()) {
                    val pcm = playbackQueue.poll(40L, TimeUnit.MILLISECONDS) ?: continue
                    val activeTrack = audioTrack ?: break
                    if (!running.get()) break

                    val frameCount = pcm.size / 2
                    if (frameCount <= 0) continue

                    val outRms = computePcmNormalizedRms(pcm)
                    _audioLevelFlow.value = (_audioLevelFlow.value * 0.40f + outRms * 0.60f).coerceIn(0f, 1f)

                    if (activeTrack.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        runCatching { activeTrack.play() }
                    }
                    micGate.onPlaybackFramesEnqueuedOrWritten(frameCount)
                    activeTrack.write(pcm, 0, pcm.size)
                }
            } catch (_: Exception) {
            }
        }, "JarvisNativeCallPlayback").apply {
            isDaemon = true
            start()
        }

        return true
    }

    fun enqueueAssistantPcm24k(pcm24kMono: ByteArray) {
        if (!running.get() || pcm24kMono.size < 2) return
        // Pre-signal mic gate BEFORE playback thread drains queue so echo never leaks
        micGate.onPlaybackFramesEnqueuedOrWritten(pcm24kMono.size / 2)
        // Tee Track B into dual-track recorder right at playback enqueue time
        recorder.enqueueAssistantPcm24k(pcm24kMono)
        if (!playbackQueue.offer(pcm24kMono)) {
            playbackQueue.poll()
            playbackQueue.offer(pcm24kMono)
        }
    }

    fun interruptPlayback() {
        playbackQueue.clear()
        recorder.clearAssistantQueue()
        val track = audioTrack
        if (track != null) {
            runCatching {
                track.pause()
                track.flush()
                track.play()
            }
        }
        micGate.onPlaybackFlushed()
    }

    /**
     * `<100ms` atomic teardown on Human Takeover or Call Disconnect.
     * Flushes speaker audio and stops capture immediately without blocking caller UI thread.
     */
    fun takeoverStopImmediate() {
        val wasRunning = running.getAndSet(false)
        onUplinkPcm16k = null
        onCallerSpeechActivity = null
        playbackQueue.clear()
        recorder.clearAssistantQueue()
        _audioLevelFlow.value = 0f
        _gateState.value = MicGateState.LISTENING

        val trackToStop = audioTrack
        val recordToStop = audioRecord
        val nsToRelease = noiseSuppressor
        audioTrack = null
        audioRecord = null
        noiseSuppressor = null

        // Immediate <20ms inline flush of Track so Gemini voice cuts instantaneously
        if (trackToStop != null) {
            runCatching {
                trackToStop.pause()
                trackToStop.flush()
                trackToStop.stop()
            }
        }
        if (recordToStop != null) {
            runCatching {
                if (recordToStop.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    recordToStop.stop()
                }
            }
        }

        runCatching { captureThread?.interrupt() }
        runCatching { playbackThread?.interrupt() }
        captureThread = null
        playbackThread = null

        // Release hardware buffers & focus right away; finalize native release asynchronously if needed
        releaseCallAudioRoutingAndFocus()
        runCatching { JarvisVoiceService.setPhoneCallActive(appContext, false) }

        if (wasRunning || trackToStop != null || recordToStop != null) {
            Thread({
                runCatching { nsToRelease?.release() }
                runCatching { recordToStop?.release() }
                runCatching { trackToStop?.release() }
            }, "JarvisCallAudioCleanup").start()
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCallCaptureAudioRecord(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            CAPTURE_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)

        val preferredSources = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (src in preferredSources) {
            val rec = try {
                AudioRecord(
                    src,
                    CAPTURE_SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            } catch (_: Exception) {
                null
            }
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                return rec
            }
            runCatching { rec?.release() }
        }
        return null
    }

    private fun disableHardwareAecAndAttachNs(sessionId: Int) {
        // Explicitly disable hardware AEC so far-end speakerphone callers are NOT attenuated
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                val sysAec = AcousticEchoCanceler.create(sessionId)
                sysAec?.enabled = false
                sysAec?.release()
            }
        }
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
        }
    }

    private fun buildLowLatencyCallAudioTrack(): AudioTrack? {
        val minBuf = AudioTrack.getMinBufferSize(
            PLAYBACK_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4800)

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(PLAYBACK_SAMPLE_RATE_HZ)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()
        val builder = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }
        val track = runCatching { builder.build() }.getOrNull()
        return if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
            track
        } else {
            runCatching { track?.release() }
            null
        }
    }

    private fun configureCallAudioRoutingAndFocus(useSpeakerphone: Boolean) {
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            prevAudioMode = am.mode
            @Suppress("DEPRECATION")
            prevSpeakerOn = am.isSpeakerphoneOn

            am.mode = AudioManager.MODE_IN_COMMUNICATION
            val externalHeadset = isExternalAudioHeadsetConnected(am)
            if (useSpeakerphone && !externalHeadset) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val speaker = am.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }
                    if (speaker != null) {
                        am.setCommunicationDevice(speaker)
                    }
                }
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = true
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(false)
                    .build()
                focusRequest?.let { am.requestAudioFocus(it) }
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseCallAudioRoutingAndFocus() {
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching { am.clearCommunicationDevice() }
                }
            }
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = prevSpeakerOn
            if (am.mode == AudioManager.MODE_IN_COMMUNICATION) {
                am.mode = AudioManager.MODE_IN_CALL
            }
        } catch (_: Exception) {
        }
        focusRequest = null
    }

    private fun isExternalAudioHeadsetConnected(am: AudioManager): Boolean {
        return try {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { dev ->
                val t = dev.type
                t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    t == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    t == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && t == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        const val CAPTURE_SAMPLE_RATE_HZ = 16_000
        const val PLAYBACK_SAMPLE_RATE_HZ = 24_000
        // 40ms frame at 16kHz mono
        const val CAPTURE_FRAME_SHORTS = 640

        private fun computePcmNormalizedRms(pcm16Le: ByteArray): Float {
            if (pcm16Le.size < 2) return 0f
            var sumSq = 0.0
            var count = 0
            var i = 0
            while (i + 1 < pcm16Le.size) {
                val lo = pcm16Le[i].toInt() and 0xFF
                val hi = pcm16Le[i + 1].toInt() shl 8
                val s = (hi or lo).toShort().toDouble() / 32768.0
                sumSq += s * s
                count++
                i += 2
            }
            if (count == 0) return 0f
            return (sqrt(sumSq / count) * 3.6).toFloat().coerceIn(0f, 1f)
        }
    }
}
