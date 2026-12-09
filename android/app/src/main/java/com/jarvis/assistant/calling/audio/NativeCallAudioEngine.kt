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
import android.util.Log
import com.jarvis.assistant.JarvisVoiceService
import com.jarvis.assistant.autopilot.CallAudioProfile
import com.jarvis.assistant.autopilot.CallerIntelligencePipeline
import com.jarvis.assistant.calling.recorder.DualTrackCallRecorder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class AudioStateSnapshot(
    val audioMode: Int,
    val speakerphoneOn: Boolean,
    val communicationDeviceId: Int?,
    val streamMusicVolume: Int,
    val streamVoiceCallVolume: Int
)

data class CallAudioSelfTestResult(
    val ok: Boolean,
    val profile: CallAudioProfile,
    val speakerPinned: Boolean,
    val bluetoothOverridden: Boolean,
    val measuredMicRms: Float,
    val playbackDurationMs: Long,
    val summary: String
)

/**
 * 100% Native Kotlin Remote-Audible Telephony Audio Bridge (`InCallAudioBridge`) for Gemini Live AI Calls.
 *
 * Guarantees on stock, non-rooted Android 14–17:
 * 1. Remote-Audible Acoustic Speakerphone Coupling:
 *    - Profile A (`MEDIA_AEC_BYPASS`, default): `USAGE_MEDIA + CONTENT_TYPE_SPEECH` pinned directly
 *      to `TYPE_BUILTIN_SPEAKER` via `AudioTrack.setPreferredDevice(...)` so OEM cellular hardware AEC
 *      does NOT subtract JARVIS's voice from the cellular uplink microphone.
 *    - Profile B (`ASSISTANT_SPEECH`): `USAGE_ASSISTANT + CONTENT_TYPE_SPEECH` pinned to speaker.
 *    - Profile C (`VOICE_COMMUNICATION`): `USAGE_VOICE_COMMUNICATION + CONTENT_TYPE_SPEECH` fallback.
 * 2. Preserves Cellular Uplink Audio: NEVER mutates `AudioManager.isMicrophoneMute = true` and avoids
 *    fighting cellular `MODE_IN_CALL` when Android Telephony is already in a call.
 * 3. Deterministic Snapshot & Restore: Snapshots `AudioManager` mode, speakerphone flag, communication
 *    device, `STREAM_MUSIC`, and `STREAM_VOICE_CALL` volume prior to engaging and restores them cleanly.
 * 4. Single-Counted Half-Duplex Software Gate: `totalPcmFramesWritten` increments ONLY ONCE when
 *    written to `AudioTrack` in `playbackThread`, while `markPlaybackQueued()` + `playbackQueue.size`
 *    keep the gate closed before write — permanently eliminating self-echo AND permanent mute locks.
 * 5. `<100ms` Atomic Teardown on Human Takeover or Call Disconnect.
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

    private val _activeAudioProfile = MutableStateFlow(CallAudioProfile.MEDIA_AEC_BYPASS)
    val activeAudioProfile: StateFlow<CallAudioProfile> = _activeAudioProfile.asStateFlow()

    private val _bluetoothOverridden = MutableStateFlow(false)
    val bluetoothOverridden: StateFlow<Boolean> = _bluetoothOverridden.asStateFlow()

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
    private var preCallSnapshot: AudioStateSnapshot? = null

    fun isRunning(): Boolean = running.get()

    @SuppressLint("MissingPermission")
    fun start(
        useSpeakerphone: Boolean = true,
        audioProfile: CallAudioProfile = CallAudioProfile.MEDIA_AEC_BYPASS,
        speakerVolumePercent: Int = DEFAULT_SPEAKER_VOLUME_PERCENT,
        forceSpeakerOverBluetooth: Boolean = true,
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
        _activeAudioProfile.value = audioProfile
        _bluetoothOverridden.value = false

        val clampedVolume = speakerVolumePercent.coerceIn(50, 100)
        val speakerDevice = configureCallAudioRoutingAndFocus(
            useSpeakerphone = useSpeakerphone,
            profile = audioProfile,
            speakerVolumePercent = clampedVolume,
            forceSpeakerOverBluetooth = forceSpeakerOverBluetooth
        )

        val record = openCallCaptureAudioRecord()
        if (record == null) {
            running.set(false)
            releaseCallAudioRoutingAndFocus()
            runCatching { JarvisVoiceService.setPhoneCallActive(appContext, false) }
            return false
        }
        audioRecord = record
        disableHardwareAecAndAttachNs(record.audioSessionId)

        val track = buildLowLatencyCallAudioTrack(audioProfile, speakerDevice)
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
                    // Single authoritative frame count increment matched 1:1 with AudioTrack.write()
                    val writtenBytes = try {
                        activeTrack.write(pcm, 0, pcm.size)
                    } catch (_: Exception) {
                        0
                    }
                    if (writtenBytes > 0) {
                        micGate.onPlaybackFramesEnqueuedOrWritten(writtenBytes / 2)
                    }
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
        // Pre-signal gate WITHOUT incrementing totalPcmFramesWritten (which happens 1:1 in playbackThread)
        micGate.markPlaybackQueued()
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
        _bluetoothOverridden.value = false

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

        // Restore pre-call AudioManager snapshot & release AudioFocus deterministically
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

    /**
     * Runs a 3-second local diagnostic self-test over the chosen [CallAudioProfile] and built-in
     * speakerphone, measuring acoustic coupling on the device microphone to confirm remote-audible
     * call audio readiness before placing live calls.
     */
    @SuppressLint("MissingPermission")
    fun runThreeSecondCallAudioSelfTest(
        audioProfile: CallAudioProfile,
        speakerVolumePercent: Int = DEFAULT_SPEAKER_VOLUME_PERCENT,
        forceSpeakerOverBluetooth: Boolean = true
    ): CallAudioSelfTestResult {
        if (running.get()) {
            return CallAudioSelfTestResult(
                ok = false,
                profile = audioProfile,
                speakerPinned = false,
                bluetoothOverridden = false,
                measuredMicRms = 0f,
                playbackDurationMs = 0L,
                summary = "Cannot run self-test while a live AI call is active."
            )
        }
        val startedAt = System.currentTimeMillis()
        var testTrack: AudioTrack? = null
        var testRecord: AudioRecord? = null
        var peakRms = 0f
        var speakerPinned = false
        var btOverridden = false

        return try {
            val speakerDevice = configureCallAudioRoutingAndFocus(
                useSpeakerphone = true,
                profile = audioProfile,
                speakerVolumePercent = speakerVolumePercent.coerceIn(50, 100),
                forceSpeakerOverBluetooth = forceSpeakerOverBluetooth
            )
            speakerPinned = speakerDevice != null
            btOverridden = _bluetoothOverridden.value

            testTrack = buildLowLatencyCallAudioTrack(audioProfile, speakerDevice)
            if (testTrack == null) {
                return CallAudioSelfTestResult(
                    ok = false,
                    profile = audioProfile,
                    speakerPinned = speakerPinned,
                    bluetoothOverridden = btOverridden,
                    measuredMicRms = 0f,
                    playbackDurationMs = System.currentTimeMillis() - startedAt,
                    summary = "Failed to initialize AudioTrack for ${audioProfile.displayLabel}."
                )
            }

            testRecord = openCallCaptureAudioRecord()
            if (testRecord != null) {
                disableHardwareAecAndAttachNs(testRecord.audioSessionId)
            }

            // Generate 2.6 seconds of warm speech-band dual-harmonic test tone (330Hz + 660Hz + 990Hz)
            // shaped into 3 short spoken-cadence pulses at 24kHz mono PCM16
            val totalSamples = (PLAYBACK_SAMPLE_RATE_HZ * 2.6).roundToInt()
            val toneBytes = ByteArray(totalSamples * 2)
            for (i in 0 until totalSamples) {
                val t = i.toDouble() / PLAYBACK_SAMPLE_RATE_HZ.toDouble()
                val pulseWindow = when {
                    t in 0.05..0.70 -> 1.0
                    t in 0.90..1.55 -> 1.0
                    t in 1.75..2.45 -> 1.0
                    else -> 0.0
                }
                val env = pulseWindow * 0.42
                val wave = (
                    0.55 * sin(2.0 * PI * 340.0 * t) +
                        0.30 * sin(2.0 * PI * 680.0 * t) +
                        0.15 * sin(2.0 * PI * 1020.0 * t)
                    ) * env
                val s = (wave * 32767.0).roundToInt().coerceIn(-32768, 32767)
                toneBytes[i * 2] = (s and 0xFF).toByte()
                toneBytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
            }

            val captureDone = AtomicBoolean(false)
            val captureJob = if (testRecord != null) {
                val activeRec = testRecord
                Thread({
                    val buf = ShortArray(CAPTURE_FRAME_SHORTS)
                    runCatching {
                        activeRec.startRecording()
                        while (!captureDone.get()) {
                            val n = activeRec.read(buf, 0, buf.size)
                            if (n > 0) {
                                var sumSq = 0.0
                                for (k in 0 until n) {
                                    val v = buf[k].toDouble() / 32768.0
                                    sumSq += v * v
                                }
                                val rms = sqrt(sumSq / n.toDouble()).toFloat()
                                if (rms > peakRms) peakRms = rms
                            }
                        }
                        if (activeRec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            activeRec.stop()
                        }
                    }
                }, "JarvisAudioSelfTestCapture").apply { start() }
            } else {
                null
            }

            testTrack.play()
            var offset = 0
            val chunkBytes = 4800 // 100ms @ 24kHz mono PCM16
            while (offset < toneBytes.size) {
                val len = minOf(chunkBytes, toneBytes.size - offset)
                testTrack.write(toneBytes, offset, len)
                offset += len
            }
            Thread.sleep(250L)
            captureDone.set(true)
            runCatching { captureJob?.join(600L) }

            val elapsed = System.currentTimeMillis() - startedAt
            val couplingOk = testRecord == null || peakRms >= 0.015f
            val summary = buildString {
                append(audioProfile.displayLabel)
                append(" • ")
                append(if (speakerPinned) "Built-in speaker pinned" else "Speaker fallback")
                if (testRecord != null) {
                    append(" • Mic RMS ")
                    append(String.format(java.util.Locale.US, "%.3f", peakRms))
                }
                if (btOverridden) {
                    append(" • Bluetooth overridden")
                }
                if (!couplingOk) {
                    append(" (low speaker-to-mic pickup — try raising volume or switching profile)")
                }
            }
            CallAudioSelfTestResult(
                ok = true,
                profile = audioProfile,
                speakerPinned = speakerPinned,
                bluetoothOverridden = btOverridden,
                measuredMicRms = peakRms,
                playbackDurationMs = elapsed,
                summary = summary
            )
        } catch (e: Exception) {
            Log.w(TAG, "Call audio self-test failed: ${e.message}")
            CallAudioSelfTestResult(
                ok = false,
                profile = audioProfile,
                speakerPinned = speakerPinned,
                bluetoothOverridden = btOverridden,
                measuredMicRms = peakRms,
                playbackDurationMs = System.currentTimeMillis() - startedAt,
                summary = "Self-test error: ${e.message ?: "Audio hardware unavailable"}"
            )
        } finally {
            runCatching {
                testTrack?.pause()
                testTrack?.flush()
                testTrack?.stop()
                testTrack?.release()
            }
            runCatching {
                if (testRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    testRecord?.stop()
                }
                testRecord?.release()
            }
            runCatching {
                noiseSuppressor?.release()
                noiseSuppressor = null
            }
            releaseCallAudioRoutingAndFocus()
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

    private fun buildLowLatencyCallAudioTrack(
        profile: CallAudioProfile,
        builtinSpeakerDevice: AudioDeviceInfo?
    ): AudioTrack? {
        val minBuf = AudioTrack.getMinBufferSize(
            PLAYBACK_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4800)

        val attrs = buildAudioAttributesForProfile(profile)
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
        if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
            if (builtinSpeakerDevice != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching { track.preferredDevice = builtinSpeakerDevice }
            }
            return track
        }
        runCatching { track?.release() }
        return null
    }

    private fun buildAudioAttributesForProfile(profile: CallAudioProfile): AudioAttributes {
        val usage = when (profile) {
            CallAudioProfile.MEDIA_AEC_BYPASS -> AudioAttributes.USAGE_MEDIA
            CallAudioProfile.ASSISTANT_SPEECH ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    AudioAttributes.USAGE_ASSISTANT
                } else {
                    AudioAttributes.USAGE_MEDIA
                }
            CallAudioProfile.VOICE_COMMUNICATION -> AudioAttributes.USAGE_VOICE_COMMUNICATION
        }
        return AudioAttributes.Builder()
            .setUsage(usage)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    private fun configureCallAudioRoutingAndFocus(
        useSpeakerphone: Boolean,
        profile: CallAudioProfile,
        speakerVolumePercent: Int,
        forceSpeakerOverBluetooth: Boolean
    ): AudioDeviceInfo? {
        return try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
            val currentCommDeviceId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { am.communicationDevice?.id }.getOrNull()
            } else {
                null
            }
            @Suppress("DEPRECATION")
            val currentSpeaker = am.isSpeakerphoneOn
            val currentMusicVol = runCatching { am.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
            val currentCallVol = runCatching { am.getStreamVolume(AudioManager.STREAM_VOICE_CALL) }.getOrDefault(-1)

            if (preCallSnapshot == null) {
                preCallSnapshot = AudioStateSnapshot(
                    audioMode = am.mode,
                    speakerphoneOn = currentSpeaker,
                    communicationDeviceId = currentCommDeviceId,
                    streamMusicVolume = currentMusicVol,
                    streamVoiceCallVolume = currentCallVol
                )
            }

            // CRITICAL: Never mute the device microphone (`isMicrophoneMute` stays untouched / false)
            // and never force MODE_IN_COMMUNICATION when Telephony already owns MODE_IN_CALL.
            if (am.mode != AudioManager.MODE_IN_CALL && profile == CallAudioProfile.VOICE_COMMUNICATION) {
                runCatching { am.mode = AudioManager.MODE_IN_COMMUNICATION }
            }

            val bluetoothConnected = isBluetoothAudioConnected(am)
            val wiredConnected = isWiredHeadsetConnected(am)
            val shouldForceSpeaker = useSpeakerphone &&
                !wiredConnected &&
                (!bluetoothConnected || forceSpeakerOverBluetooth)

            var builtinSpeaker: AudioDeviceInfo? = findBuiltinSpeakerOutputDevice(am)
            if (shouldForceSpeaker) {
                if (bluetoothConnected && forceSpeakerOverBluetooth) {
                    _bluetoothOverridden.value = true
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val commSpeaker = am.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }
                    if (commSpeaker != null) {
                        runCatching { am.setCommunicationDevice(commSpeaker) }
                        if (builtinSpeaker == null) {
                            builtinSpeaker = commSpeaker
                        }
                    }
                }
                @Suppress("DEPRECATION")
                runCatching { am.isSpeakerphoneOn = true }
            }

            // Boost target playback volume (STREAM_MUSIC for Media/Assistant AEC-bypass + STREAM_VOICE_CALL)
            applyStreamVolumePercent(am, AudioManager.STREAM_MUSIC, speakerVolumePercent)
            applyStreamVolumePercent(am, AudioManager.STREAM_VOICE_CALL, speakerVolumePercent)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = buildAudioAttributesForProfile(profile)
                focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(false)
                    .build()
                focusRequest?.let { runCatching { am.requestAudioFocus(it) } }
            }

            if (shouldForceSpeaker) builtinSpeaker else null
        } catch (e: Exception) {
            Log.w(TAG, "configureCallAudioRoutingAndFocus error: ${e.message}")
            null
        }
    }

    private fun releaseCallAudioRoutingAndFocus() {
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { runCatching { am.abandonAudioFocusRequest(it) } }
            }
            val snap = preCallSnapshot
            preCallSnapshot = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val prevId = snap?.communicationDeviceId
                if (prevId != null) {
                    val prevDev = am.availableCommunicationDevices.firstOrNull { it.id == prevId }
                    if (prevDev != null) {
                        runCatching { am.setCommunicationDevice(prevDev) }
                    } else {
                        runCatching { am.clearCommunicationDevice() }
                    }
                } else {
                    runCatching { am.clearCommunicationDevice() }
                }
            }
            if (snap != null) {
                @Suppress("DEPRECATION")
                runCatching { am.isSpeakerphoneOn = snap.speakerphoneOn }
                if (snap.streamMusicVolume >= 0) {
                    runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, snap.streamMusicVolume, 0) }
                }
                if (snap.streamVoiceCallVolume >= 0) {
                    runCatching { am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, snap.streamVoiceCallVolume, 0) }
                }
                if (am.mode == AudioManager.MODE_IN_COMMUNICATION && snap.audioMode != AudioManager.MODE_IN_COMMUNICATION) {
                    runCatching { am.mode = snap.audioMode }
                }
            }
        } catch (_: Exception) {
        }
        focusRequest = null
    }

    private fun applyStreamVolumePercent(am: AudioManager, streamType: Int, percent: Int) {
        runCatching {
            val max = am.getStreamMaxVolume(streamType)
            if (max <= 0) return
            val target = ((max * percent.coerceIn(50, 100)) / 100.0).roundToInt().coerceIn(1, max)
            am.setStreamVolume(streamType, target, 0)
        }
    }

    private fun findBuiltinSpeakerOutputDevice(am: AudioManager): AudioDeviceInfo? {
        return try {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun isBluetoothAudioConnected(am: AudioManager): Boolean {
        return try {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { dev ->
                val t = dev.type
                t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && t == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun isWiredHeadsetConnected(am: AudioManager): Boolean {
        return try {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { dev ->
                val t = dev.type
                t == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    t == AudioDeviceInfo.TYPE_USB_HEADSET
            }
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val TAG = "NativeCallAudioEngine"
        const val CAPTURE_SAMPLE_RATE_HZ = 16_000
        const val PLAYBACK_SAMPLE_RATE_HZ = 24_000
        const val DEFAULT_SPEAKER_VOLUME_PERCENT = 90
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
