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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Dual-path playback & capture route profile resolved by [NativeAudioEngine]:
 * - Earbuds/headsets: Wideband `USAGE_MEDIA` (`CONTENT_TYPE_SPEECH`), `AudioManager.MODE_NORMAL`,
 *   non-SCO `AudioSource.VOICE_RECOGNITION` (fallback `MIC`), `0ms` echo lockout — never drops into muffled mono HFP/SCO.
 * - Phone speaker: `USAGE_VOICE_COMMUNICATION` (`CONTENT_TYPE_SPEECH`), `AudioManager.MODE_IN_COMMUNICATION`,
 *   `AudioSource.VOICE_COMMUNICATION` + HW `AcousticEchoCanceler` (`120ms` HW lockout / `<= 180ms` SW cap).
 */
data class NativeAudioRouteProfile(
    val isHeadsetOrEarbudsConnected: Boolean,
    val playbackUsage: Int,
    val playbackContentType: Int,
    val routeLabel: String,
    val postSpeechEchoLockoutMs: Long,
    val desiredAudioMode: Int = if (isHeadsetOrEarbudsConnected) AudioManager.MODE_NORMAL else AudioManager.MODE_IN_COMMUNICATION,
    val preferredCaptureSource: Int = if (isHeadsetOrEarbudsConnected) MediaRecorder.AudioSource.VOICE_RECOGNITION else MediaRecorder.AudioSource.VOICE_COMMUNICATION
)

/**
 * Studio-grade full-duplex PCM audio engine for Gemini Live & Proactive Voice (Wave 2):
 * - Off-callback bounded `512 KB` circular [PcmRingBuffer] with strict 2-byte PCM alignment
 * - Urgent-priority playback thread with `90ms` (or `turnComplete` short-reply) pre-roll, `180ms+` HW buffer,
 *   `4ms` fade-in, `6ms` fade-out, live `underrunCount` sampling, and monotonic `playbackHeadPosition` drain
 * - Live `AudioDeviceCallback` hot-plug switching between Earbuds (`MODE_NORMAL` + `USAGE_MEDIA` + non-SCO capture)
 *   and Speaker (`MODE_IN_COMMUNICATION` + `USAGE_VOICE_COMMUNICATION` + HW AEC)
 * - 16kHz 16-bit mono `20ms` (`640`-byte) capture chunks feeding [AdaptiveBargeInDetector] (`<120ms` flush)
 */
class NativeAudioEngine(private val appContext: Context) {

    private val running = AtomicBoolean(false)
    private val micReleasedForHold = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val aiSpeaking = AtomicBoolean(false)
    private val lastPlaybackEndedAtMs = AtomicLong(0L)
    private val hardwareAecAttached = AtomicBoolean(false)
    private val audioSwapLock = Any()

    private val _audioLevelFlow = MutableStateFlow(0f)
    val audioLevelFlow: StateFlow<Float> = _audioLevelFlow.asStateFlow()

    private val _isAiSpeakingFlow = MutableStateFlow(false)
    val isAiSpeakingFlow: StateFlow<Boolean> = _isAiSpeakingFlow.asStateFlow()

    private val _underrunCountFlow = MutableStateFlow(0)
    val underrunCountFlow: StateFlow<Int> = _underrunCountFlow.asStateFlow()

    private val ringBuffer = PcmRingBuffer(RING_BUFFER_CAPACITY_BYTES)
    private val drainTracker = MonotonicFrameDrainTracker(
        sampleRateHz = PLAYBACK_SAMPLE_RATE,
        bytesPerFrame = 2,
        drainCeilingMarginMs = DRAIN_CEILING_MARGIN_MS
    )
    val bargeInDetector = AdaptiveBargeInDetector()

    private val needsUtterancePreRoll = AtomicBoolean(true)
    private val playbackResetPending = AtomicBoolean(false)
    private val sampledUnderrunCount = AtomicInteger(0)

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    @Volatile
    private var activeRouteProfile: NativeAudioRouteProfile = resolvePlaybackRouteProfile(isHeadsetConnected = false)

    @Volatile
    private var lastPlaybackTailSample: Short = 0

    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null

    private var captureThread: Thread? = null
    private var playbackThread: Thread? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private val focusController by lazy { AssistantAudioFocusController.getInstance(appContext) }

    @Volatile
    private var pcmCaptureCallback: ((ByteArray) -> Unit)? = null

    @Volatile
    var onLocalBargeInCallback: ((latencyMs: Long, playedFraction: Float) -> Unit)? = null

    @Volatile
    var onPlaybackDrainedCallback: ((postSpeechEchoLockoutMs: Long) -> Unit)? = null

    @Volatile
    var onAdaptiveSpeechActivityCallback: ((rms: Float, spectralFlatness: Float, speechDurationMs: Long) -> Unit)? = null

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

    fun isMicReleasedForHold(): Boolean = micReleasedForHold.get()

    fun isAiSpeaking(): Boolean = aiSpeaking.get()

    fun isHardwareAecAttached(): Boolean = hardwareAecAttached.get()

    fun currentUnderrunCount(): Int = sampledUnderrunCount.get()

    fun getCurrentRouteProfile(): NativeAudioRouteProfile = activeRouteProfile

    @SuppressLint("MissingPermission")
    fun start(onPcmChunkCaptured: (ByteArray) -> Unit): Boolean {
        if (running.getAndSet(true)) {
            pcmCaptureCallback = onPcmChunkCaptured
            if (micReleasedForHold.get()) {
                resumeMicFromSilentHold()
            }
            return true
        }
        pcmCaptureCallback = onPcmChunkCaptured
        micReleasedForHold.set(false)
        ringBuffer.reopen()
        bargeInDetector.resetUtterance()
        needsUtterancePreRoll.set(true)
        playbackResetPending.set(false)
        lastPlaybackEndedAtMs.set(0L)
        sampledUnderrunCount.set(0)
        _underrunCountFlow.value = 0
        lastPlaybackTailSample = 0

        if (!muted.get()) {
            focusController.acquire(FOCUS_TAG_LIVE_LISTENING)
        }

        val initialHeadset = isExternalHeadsetOrEarbudsConnected(appContext)
        applyAudioManagerMode(if (initialHeadset) AudioManager.MODE_NORMAL else AudioManager.MODE_IN_COMMUNICATION)

        val record = createConfiguredAudioRecord(isHeadset = initialHeadset)
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            record?.release()
            running.set(false)
            restoreAudioManagerMode()
            abandonAudioFocus()
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioRecord initialization failed")
            return false
        }

        synchronized(audioSwapLock) {
            audioRecord = record
            if (!initialHeadset) {
                attachHardwareEffects(record.audioSessionId)
            } else {
                releaseHardwareEffects()
            }
            val routeProfile = resolvePlaybackRouteProfile(
                isHeadsetConnected = initialHeadset,
                hardwareAecAttached = hardwareAecAttached.get()
            )
            activeRouteProfile = routeProfile

            val track = createConfiguredAudioTrack(routeProfile)
            if (track == null || track.state != AudioTrack.STATE_INITIALIZED) {
                track?.release()
                stop()
                JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioTrack not initialized")
                return false
            }
            audioTrack = track
            drainTracker.resetForNewUtterance(safeReadPlaybackHeadPosition(track))
            JarvisPipelineDiagnostics.recordAudioRouteStatus(
                outputRoute = routeProfile.routeLabel,
                hardwareAecAttached = hardwareAecAttached.get(),
                postSpeechEchoLockoutMs = routeProfile.postSpeechEchoLockoutMs,
                underrunCount = 0
            )
        }

        registerBluetoothHotSwapCallback()
        startCaptureLoopThread()
        startPlaybackLoopThread()
        return true
    }

    /**
     * Enqueues 24kHz PCM bytes strictly from producer (WebSocket callback) into the lock-free/bounded
     * ring buffer without touching `AudioTrack` on the callback thread.
     */
    fun enqueuePlaybackPcm(pcm24kMono: ByteArray) {
        if (!running.get() || pcm24kMono.isEmpty()) return
        focusController.acquire(FOCUS_TAG_LIVE_SPEAKING)
        ringBuffer.write(pcm24kMono)
    }

    /**
     * Signals Gemini Live `turnComplete` so:
     * 1. Short 1-word replies (<90ms) bypass pre-roll immediately without stalling.
     * 2. Monotonic frame drain watcher knows no further bytes remain for the current utterance.
     */
    fun markPlaybackTurnComplete() {
        ringBuffer.markTurnComplete()
    }

    /**
     * Stops and releases `AudioRecord` completely for zero-uplink verbal Silent Hold (`0` TX bytes).
     * Playback/standby engine teardown safety (`MODE_NORMAL`) is preserved.
     */
    fun stopAndReleaseMicForSilentHold() {
        micReleasedForHold.set(true)
        synchronized(audioSwapLock) {
            releaseHardwareEffects()
            try {
                audioRecord?.stop()
                audioRecord?.release()
            } catch (e: Exception) {
                JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "SilentHold mic release warning", e)
            }
            audioRecord = null
        }
        _audioLevelFlow.value = 0f
        restoreAudioManagerMode()
        focusController.release(FOCUS_TAG_LIVE_LISTENING)
    }

    /**
     * Re-acquires `AudioRecord` under the active route profile after user taps the quiet pill or calls `"Jarvis"`.
     */
    @SuppressLint("MissingPermission")
    fun resumeMicFromSilentHold(): Boolean {
        if (!running.get()) return false
        val isHeadset = isExternalHeadsetOrEarbudsConnected(appContext)
        applyAudioManagerMode(if (isHeadset) AudioManager.MODE_NORMAL else AudioManager.MODE_IN_COMMUNICATION)
        val record = createConfiguredAudioRecord(isHeadset = isHeadset) ?: return false
        synchronized(audioSwapLock) {
            audioRecord?.let { prev ->
                runCatching { prev.stop() }
                runCatching { prev.release() }
            }
            audioRecord = record
            if (!isHeadset) {
                attachHardwareEffects(record.audioSessionId)
            } else {
                releaseHardwareEffects()
            }
            activeRouteProfile = resolvePlaybackRouteProfile(
                isHeadsetConnected = isHeadset,
                hardwareAecAttached = hardwareAecAttached.get()
            )
            micReleasedForHold.set(false)
            runCatching { record.startRecording() }
        }
        if (!muted.get()) {
            focusController.acquire(FOCUS_TAG_LIVE_LISTENING)
        }
        return true
    }

    /**
     * Instant `<120ms` barge-in / stop flush:
     * Captures exact spoken fraction via monotonic playback head, injects a `6ms` fade-out de-click tail,
     * clears ring buffer, pauses & flushes `AudioTrack`, and releases speaking focus.
     */
    fun interruptPlayback(): Float {
        val playedFraction: Float
        val track = synchronized(audioSwapLock) { audioTrack }
        playedFraction = if (track != null) {
            drainTracker.currentPlayedFraction(safeReadPlaybackHeadPosition(track))
        } else {
            0f
        }

        ringBuffer.clear()
        playbackResetPending.set(true)
        needsUtterancePreRoll.set(true)
        val wasSpeaking = aiSpeaking.getAndSet(false)
        _isAiSpeakingFlow.value = false
        lastPlaybackEndedAtMs.set(System.currentTimeMillis())
        bargeInDetector.resetUtterance()
        focusController.release(FOCUS_TAG_LIVE_SPEAKING)

        if (track != null) {
            try {
                if (wasSpeaking && track.playState == AudioTrack.PLAYSTATE_PLAYING && lastPlaybackTailSample != 0.toShort()) {
                    val tailRamp = buildScalarFadeOutTail(lastPlaybackTailSample, durationMs = FADE_OUT_MS)
                    runCatching {
                        track.write(tailRamp, 0, tailRamp.size, AudioTrack.WRITE_NON_BLOCKING)
                    }
                }
                lastPlaybackTailSample = 0
                track.pause()
                track.flush()
                drainTracker.resetForNewUtterance(safeReadPlaybackHeadPosition(track))
                sampleAndRecordUnderruns(track)
            } catch (e: Exception) {
                JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Playback interrupt flush error", e)
            }
        }
        return playedFraction
    }

    fun stop() {
        running.set(false)
        micReleasedForHold.set(false)
        aiSpeaking.set(false)
        _isAiSpeakingFlow.value = false
        pcmCaptureCallback = null
        ringBuffer.close()
        _audioLevelFlow.value = 0f

        try {
            captureThread?.interrupt()
            playbackThread?.interrupt()
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Thread interrupt warning", e)
        }
        captureThread = null
        playbackThread = null
        unregisterBluetoothHotSwapCallback()

        synchronized(audioSwapLock) {
            releaseHardwareEffects()
            try {
                audioRecord?.stop()
                audioRecord?.release()
            } catch (e: Exception) {
                JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioRecord release warning", e)
            }
            audioRecord = null

            try {
                audioTrack?.let { tr ->
                    if (tr.playState == AudioTrack.PLAYSTATE_PLAYING && lastPlaybackTailSample != 0.toShort()) {
                        val tailRamp = buildScalarFadeOutTail(lastPlaybackTailSample, durationMs = FADE_OUT_MS)
                        runCatching { tr.write(tailRamp, 0, tailRamp.size, AudioTrack.WRITE_NON_BLOCKING) }
                    }
                    tr.pause()
                    tr.flush()
                    tr.stop()
                    tr.release()
                }
            } catch (e: Exception) {
                JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioTrack release warning", e)
            }
            audioTrack = null
        }

        lastPlaybackTailSample = 0
        restoreAudioManagerMode()
        abandonAudioFocus()
        JarvisPipelineDiagnostics.recordAudioRouteStatus(
            outputRoute = "IDLE",
            hardwareAecAttached = false,
            postSpeechEchoLockoutMs = HARDWARE_AEC_ECHO_LOCKOUT_MS,
            underrunCount = sampledUnderrunCount.get()
        )
    }

    private fun startCaptureLoopThread() {
        captureThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val chunkBytes = ByteArray(CAPTURE_CHUNK_BYTES)
            var lastAcousticSampleMs = 0L
            var activeFollowUpSpeechMs = 0L

            try {
                synchronized(audioSwapLock) {
                    audioRecord?.let { rec ->
                        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                            rec.startRecording()
                        }
                    }
                }
                while (running.get()) {
                    if (micReleasedForHold.get()) {
                        // Safe sleep while mic hardware is completely released during Silent Hold
                        try {
                            Thread.sleep(45L)
                        } catch (_: InterruptedException) {
                            break
                        }
                        continue
                    }

                    val rec = synchronized(audioSwapLock) { audioRecord }
                    if (rec == null || rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                        try {
                            Thread.sleep(20L)
                        } catch (_: InterruptedException) {
                            break
                        }
                        continue
                    }

                    val read = rec.read(chunkBytes, 0, chunkBytes.size)
                    if (read > 0 && !muted.get() && !micReleasedForHold.get()) {
                        val slice = if (read == chunkBytes.size) chunkBytes.copyOf() else chunkBytes.copyOf(read)
                        val now = System.currentTimeMillis()
                        val rms = computeNormalizedRms(slice)
                        val spectralFlatness = computeSpectralFlatnessApprox(slice)
                        val isHeadset = activeRouteProfile.isHeadsetOrEarbudsConnected
                        val inPostSpeechEchoLockout = isPostSpeechEchoLockoutActive(
                            nowMs = now,
                            lastPlaybackEndedMs = lastPlaybackEndedAtMs.get(),
                            isHeadsetConnected = isHeadset,
                            lockoutMs = activeRouteProfile.postSpeechEchoLockoutMs
                        )

                        val eval = bargeInDetector.onCaptureFrame(
                            rms = rms,
                            spectralFlatness = spectralFlatness,
                            frameDurationMs = CAPTURE_FRAME_MS,
                            aiSpeaking = aiSpeaking.get(),
                            isHeadsetConnected = isHeadset,
                            inPostSpeechEchoLockout = inPostSpeechEchoLockout,
                            nowMs = now
                        )

                        if (eval.action == AdaptiveBargeInAction.TRIGGER_BARGE_IN) {
                            val bargeStartNs = System.nanoTime()
                            val playedFraction = interruptPlayback()
                            val flushLatencyMs = ((System.nanoTime() - bargeStartNs) / 1_000_000L).coerceAtLeast(1L)
                            JarvisPipelineDiagnostics.recordBargeInEvent(flushLatencyMs)
                            onLocalBargeInCallback?.invoke(flushLatencyMs, playedFraction)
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
                            if (rms >= max(bargeInDetector.currentNoiseFloorRms() * 1.45f, 0.045f) &&
                                spectralFlatness <= 0.72f
                            ) {
                                activeFollowUpSpeechMs += CAPTURE_FRAME_MS
                            } else {
                                activeFollowUpSpeechMs = 0L
                            }
                            onAdaptiveSpeechActivityCallback?.invoke(rms, spectralFlatness, activeFollowUpSpeechMs)
                        } else {
                            activeFollowUpSpeechMs = 0L
                        }

                        // During brief speaker echo tail, suppress pure reverb before forwarding upstream
                        if (inPostSpeechEchoLockout && rms < SPEAKER_ECHO_TAIL_BARGE_THRESHOLD) {
                            continue
                        }
                        pcmCaptureCallback?.invoke(slice)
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
    }

    private fun startPlaybackLoopThread() {
        playbackThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val ioScratch = ByteArray(PLAYBACK_WRITE_CHUNK_BYTES)
            var isFirstChunkOfUtterance = true

            try {
                while (running.get()) {
                    if (needsUtterancePreRoll.get()) {
                        val ready = ringBuffer.awaitPreRollReady(PRE_ROLL_TARGET_BYTES, PRE_ROLL_MAX_WAIT_MS)
                        if (!running.get()) break
                        if (ready) {
                            needsUtterancePreRoll.set(false)
                            isFirstChunkOfUtterance = true
                            val activeTrack = synchronized(audioSwapLock) { audioTrack }
                            if (activeTrack != null) {
                                drainTracker.resetForNewUtterance(safeReadPlaybackHeadPosition(activeTrack))
                                if (activeTrack.playState != AudioTrack.PLAYSTATE_PLAYING) {
                                    runCatching { activeTrack.play() }
                                }
                            }
                        } else if (!aiSpeaking.get()) {
                            continue
                        }
                    }

                    val readBytes = ringBuffer.readBlocking(
                        dest = ioScratch,
                        offset = 0,
                        maxBytes = ioScratch.size,
                        waitTimeoutMs = 30L
                    )

                    if (!running.get()) break

                    if (readBytes > 0) {
                        playbackResetPending.set(false)
                        val activeTrack = synchronized(audioSwapLock) { audioTrack } ?: continue
                        if (!aiSpeaking.getAndSet(true)) {
                            _isAiSpeakingFlow.value = true
                            focusController.acquire(FOCUS_TAG_LIVE_SPEAKING)
                        }

                        val rawSlice = if (readBytes == ioScratch.size) ioScratch else ioScratch.copyOf(readBytes)
                        val processedPcm = if (isFirstChunkOfUtterance) {
                            isFirstChunkOfUtterance = false
                            applyMicroFadeIn(rawSlice, FADE_IN_MS)
                        } else {
                            rawSlice
                        }

                        if (processedPcm.size >= 2) {
                            val lastIdx = processedPcm.size - 2
                            lastPlaybackTailSample = (((processedPcm[lastIdx + 1].toInt() shl 8) or
                                (processedPcm[lastIdx].toInt() and 0xFF))).toShort()
                        }

                        val rms = computeNormalizedRms(processedPcm)
                        _audioLevelFlow.value = (_audioLevelFlow.value * 0.45f + rms * 0.55f).coerceIn(0f, 1f)
                        if (activeTrack.playState != AudioTrack.PLAYSTATE_PLAYING) {
                            runCatching { activeTrack.play() }
                        }

                        var offset = 0
                        while (offset < processedPcm.size && running.get() && !playbackResetPending.get()) {
                            val written = activeTrack.write(
                                processedPcm,
                                offset,
                                processedPcm.size - offset,
                                AudioTrack.WRITE_BLOCKING
                            )
                            if (written <= 0) break
                            drainTracker.onFramesWritten(written)
                            offset += written
                        }
                        sampleAndRecordUnderruns(activeTrack)
                    } else if (aiSpeaking.get()) {
                        val activeTrack = synchronized(audioSwapLock) { audioTrack }
                        val rawHead = if (activeTrack != null) safeReadPlaybackHeadPosition(activeTrack) else 0
                        if (drainTracker.isDrainComplete(
                                ringBufferedBytes = ringBuffer.bufferedBytes,
                                turnComplete = ringBuffer.isTurnComplete,
                                rawHeadPosition = rawHead
                            )
                        ) {
                            completeUtteranceDrain(activeTrack)
                            isFirstChunkOfUtterance = true
                        }
                    }
                }
            } catch (e: Exception) {
                if (running.get()) {
                    JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Playback loop error", e)
                }
            } finally {
                aiSpeaking.set(false)
                _isAiSpeakingFlow.value = false
                lastPlaybackEndedAtMs.set(System.currentTimeMillis())
                needsUtterancePreRoll.set(true)
                focusController.release(FOCUS_TAG_LIVE_SPEAKING)
            }
        }, "JarvisPcmPlayback").apply {
            isDaemon = true
            start()
        }
    }

    private fun completeUtteranceDrain(activeTrack: AudioTrack?) {
        aiSpeaking.set(false)
        _isAiSpeakingFlow.value = false
        lastPlaybackEndedAtMs.set(System.currentTimeMillis())
        lastPlaybackTailSample = 0
        needsUtterancePreRoll.set(true)
        bargeInDetector.resetUtterance()
        focusController.release(FOCUS_TAG_LIVE_SPEAKING)
        if (activeTrack != null) {
            sampleAndRecordUnderruns(activeTrack)
            drainTracker.resetForNewUtterance(safeReadPlaybackHeadPosition(activeTrack))
        }
        onPlaybackDrainedCallback?.invoke(activeRouteProfile.postSpeechEchoLockoutMs)
    }

    private fun sampleAndRecordUnderruns(track: AudioTrack) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val count = runCatching { track.underrunCount }.getOrDefault(0).coerceAtLeast(0)
            if (sampledUnderrunCount.getAndSet(count) != count) {
                _underrunCountFlow.value = count
                JarvisPipelineDiagnostics.recordAudioUnderrunCount(count)
            }
        }
    }

    private fun safeReadPlaybackHeadPosition(track: AudioTrack): Int {
        return runCatching { track.playbackHeadPosition }.getOrDefault(0)
    }

    @SuppressLint("MissingPermission")
    private fun createConfiguredAudioRecord(isHeadset: Boolean): AudioRecord? {
        val minRecBuf = AudioRecord.getMinBufferSize(
            CAPTURE_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(CAPTURE_CHUNK_BYTES * 4)
        val bufferSizeBytes = max(minRecBuf * 2, CAPTURE_CHUNK_BYTES * 6)
        // Lock 1: Earbuds MUST NOT use VOICE_COMMUNICATION (prevents forced mono BT HFP/SCO);
        // Phone speaker uses VOICE_COMMUNICATION so HW AEC engages cleanly.
        val sources = if (isHeadset) {
            intArrayOf(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
            )
        } else {
            intArrayOf(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
            )
        }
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

    private fun createConfiguredAudioTrack(routeProfile: NativeAudioRouteProfile): AudioTrack? {
        val minPlayBuf = AudioTrack.getMinBufferSize(
            PLAYBACK_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4800)

        val playbackBufferBytes = maxOf(minPlayBuf * 3, HARDWARE_BUFFER_MIN_BYTES)
        val attrs = AudioAttributes.Builder()
            .setUsage(routeProfile.playbackUsage)
            .setContentType(routeProfile.playbackContentType)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(PLAYBACK_SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()

        val trackBuilder = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(playbackBufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            trackBuilder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
        }

        return try {
            trackBuilder.build().also { track ->
                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    track.play()
                }
            }
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioTrack build failed", e)
            null
        }
    }

    private fun applyAudioManagerMode(mode: Int) {
        runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (am.mode != mode) {
                am.mode = mode
            }
        }
    }

    private fun restoreAudioManagerMode() {
        runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (am.mode != AudioManager.MODE_NORMAL) {
                am.mode = AudioManager.MODE_NORMAL
            }
        }
    }

    private fun attachHardwareEffects(sessionId: Int) {
        releaseHardwareEffects()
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

    /**
     * Dynamically hot-swaps playback & capture profiles on headset connect/disconnect:
     * - Earbuds connected -> `MODE_NORMAL` + `VOICE_RECOGNITION` + `USAGE_MEDIA` (`0ms` lockout)
     * - Speakerphone -> `MODE_IN_COMMUNICATION` + `VOICE_COMMUNICATION` + `USAGE_VOICE_COMMUNICATION` + HW AEC
     */
    @SuppressLint("MissingPermission")
    internal fun refreshHotSwapRoute() {
        val isHeadset = isExternalHeadsetOrEarbudsConnected(appContext)
        val prevIsHeadset = activeRouteProfile.isHeadsetOrEarbudsConnected
        applyAudioManagerMode(if (isHeadset) AudioManager.MODE_NORMAL else AudioManager.MODE_IN_COMMUNICATION)

        if (running.get() && isHeadset != prevIsHeadset) {
            synchronized(audioSwapLock) {
                if (!micReleasedForHold.get()) {
                    val oldRec = audioRecord
                    releaseHardwareEffects()
                    runCatching { oldRec?.stop() }
                    runCatching { oldRec?.release() }
                    val newRec = createConfiguredAudioRecord(isHeadset = isHeadset)
                    audioRecord = newRec
                    if (newRec != null && !isHeadset) {
                        attachHardwareEffects(newRec.audioSessionId)
                    }
                    runCatching { newRec?.startRecording() }
                }

                val nextProfile = resolvePlaybackRouteProfile(
                    isHeadsetConnected = isHeadset,
                    hardwareAecAttached = hardwareAecAttached.get()
                )
                activeRouteProfile = nextProfile

                val oldTrack = audioTrack
                val newTrack = createConfiguredAudioTrack(nextProfile)
                if (newTrack != null && newTrack.state == AudioTrack.STATE_INITIALIZED) {
                    audioTrack = newTrack
                    drainTracker.resetForNewUtterance(safeReadPlaybackHeadPosition(newTrack))
                    runCatching {
                        oldTrack?.pause()
                        oldTrack?.flush()
                        oldTrack?.stop()
                        oldTrack?.release()
                    }
                }
            }
        } else {
            activeRouteProfile = resolvePlaybackRouteProfile(
                isHeadsetConnected = isHeadset,
                hardwareAecAttached = hardwareAecAttached.get()
            )
        }

        JarvisPipelineDiagnostics.recordAudioRouteStatus(
            outputRoute = activeRouteProfile.routeLabel,
            hardwareAecAttached = hardwareAecAttached.get(),
            postSpeechEchoLockoutMs = activeRouteProfile.postSpeechEchoLockoutMs,
            underrunCount = sampledUnderrunCount.get()
        )
    }

    private fun abandonAudioFocus() {
        focusController.release(FOCUS_TAG_LIVE_SPEAKING)
        focusController.release(FOCUS_TAG_LIVE_LISTENING)
    }

    companion object {
        const val CAPTURE_SAMPLE_RATE = 16_000
        const val PLAYBACK_SAMPLE_RATE = 24_000
        const val CAPTURE_FRAME_MS = 20L
        /** Strictly 20ms @ 16kHz 16-bit mono PCM (640 bytes). */
        const val CAPTURE_CHUNK_BYTES = 640
        /** >= 512 KB bounded circular ring buffer (~10.9s @ 24kHz 16-bit mono). */
        const val RING_BUFFER_CAPACITY_BYTES = PcmRingBuffer.DEFAULT_CAPACITY_BYTES
        /** 90ms @ 24kHz 16-bit mono jitter pre-roll cushion (4320 bytes). */
        const val PRE_ROLL_TARGET_BYTES = 4_320
        private const val PRE_ROLL_MAX_WAIT_MS = 110L
        /** Minimum 180ms hardware AudioTrack buffer @ 24kHz 16-bit mono (8640 bytes). */
        const val HARDWARE_BUFFER_MIN_BYTES = 24_000 * 2 * 180 / 1000
        private const val PLAYBACK_WRITE_CHUNK_BYTES = 1_920 // 40ms @ 24kHz mono
        const val DRAIN_CEILING_MARGIN_MS = MonotonicFrameDrainTracker.DEFAULT_DRAIN_CEILING_MARGIN_MS

        /** Hardware AEC echo tail lockout (`120ms`, within 110–150ms range). */
        const val HARDWARE_AEC_ECHO_LOCKOUT_MS = 120L
        /** Software fallback echo tail cap (`<= 180ms`). */
        const val POST_SPEECH_ECHO_LOCKOUT_MS = 180L
        const val SPEAKER_ECHO_TAIL_BARGE_THRESHOLD = 0.22f

        const val FADE_IN_MS = 4
        const val FADE_OUT_MS = 6
        const val FADE_RAMP_MS = FADE_OUT_MS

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
                    postSpeechEchoLockoutMs = 0L,
                    desiredAudioMode = AudioManager.MODE_NORMAL,
                    preferredCaptureSource = MediaRecorder.AudioSource.VOICE_RECOGNITION
                )
            } else {
                NativeAudioRouteProfile(
                    isHeadsetOrEarbudsConnected = false,
                    playbackUsage = AudioAttributes.USAGE_VOICE_COMMUNICATION,
                    playbackContentType = AudioAttributes.CONTENT_TYPE_SPEECH,
                    routeLabel = if (hardwareAecAttached) "SPEAKER_AEC_HW_24K" else "SPEAKER_AEC_SW_24K",
                    postSpeechEchoLockoutMs = if (hardwareAecAttached) HARDWARE_AEC_ECHO_LOCKOUT_MS else POST_SPEECH_ECHO_LOCKOUT_MS,
                    desiredAudioMode = AudioManager.MODE_IN_COMMUNICATION,
                    preferredCaptureSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION
                )
            }
        }

        fun isPostSpeechEchoLockoutActive(
            nowMs: Long,
            lastPlaybackEndedMs: Long,
            isHeadsetConnected: Boolean,
            lockoutMs: Long = HARDWARE_AEC_ECHO_LOCKOUT_MS
        ): Boolean {
            if (isHeadsetConnected || lastPlaybackEndedMs <= 0L || lockoutMs <= 0L) return false
            val elapsed = nowMs - lastPlaybackEndedMs
            return elapsed in 0L until lockoutMs
        }

        /**
         * Applies a smooth linear fade-in ramp (default `4ms`, ~96 samples at 24kHz) on the first chunk
         * of a speaking turn to eliminate onset clicks while keeping 24kHz breath unfiltered.
         */
        fun applyMicroFadeIn(pcm16Le: ByteArray, durationMs: Int = FADE_IN_MS): ByteArray {
            if (pcm16Le.size < 8) return pcm16Le
            val out = pcm16Le.copyOf()
            val rampSamples = minOf((PLAYBACK_SAMPLE_RATE * durationMs.coerceAtLeast(1)) / 1000, out.size / 2)
            for (s in 0 until rampSamples) {
                val byteIdx = s * 2
                val lo = out[byteIdx].toInt() and 0xFF
                val hi = out[byteIdx + 1].toInt() shl 8
                val sample = (hi or lo).toShort().toInt()
                val gain = s.toFloat() / rampSamples.toFloat()
                val scaled = (sample * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out[byteIdx] = (scaled and 0xFF).toByte()
                out[byteIdx + 1] = ((scaled shr 8) and 0xFF).toByte()
            }
            return out
        }

        /**
         * Applies a smooth `6ms` linear fade-out ramp on the tail of a speaking turn or barge-in flush.
         */
        fun applyMicroFadeOut(pcm16Le: ByteArray, durationMs: Int = FADE_OUT_MS): ByteArray {
            if (pcm16Le.size < 8) return pcm16Le
            val out = pcm16Le.copyOf()
            val totalSamples = out.size / 2
            val rampSamples = minOf((PLAYBACK_SAMPLE_RATE * durationMs.coerceAtLeast(1)) / 1000, totalSamples)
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

        internal fun buildScalarFadeOutTail(startSample: Short, durationMs: Int = FADE_OUT_MS): ByteArray {
            val rampSamples = ((PLAYBACK_SAMPLE_RATE * durationMs.coerceAtLeast(1)) / 1000).coerceIn(24, 240)
            val out = ByteArray(rampSamples * 2)
            val base = startSample.toInt()
            for (s in 0 until rampSamples) {
                val gain = (rampSamples - s - 1).toFloat() / rampSamples.toFloat()
                val scaled = (base * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                val idx = s * 2
                out[idx] = (scaled and 0xFF).toByte()
                out[idx + 1] = ((scaled shr 8) and 0xFF).toByte()
            }
            return out
        }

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
