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
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.NoiseSuppressor
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import androidx.core.content.ContextCompat
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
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
 * - Phone speaker: Wideband `USAGE_MEDIA` (`CONTENT_TYPE_SPEECH`), `AudioManager.MODE_NORMAL`
 *   (with capped `LoudnessEnhancer` +750mB), `AudioSource.VOICE_RECOGNITION` (fallback `MIC`),
 *   optional HW `AcousticEchoCanceler` + speaker-envelope echo guard (`120ms` HW / `<= 180ms` SW cap).
 */
data class NativeAudioRouteProfile(
    val isHeadsetOrEarbudsConnected: Boolean,
    val playbackUsage: Int,
    val playbackContentType: Int,
    val routeLabel: String,
    val postSpeechEchoLockoutMs: Long,
    val desiredAudioMode: Int = AudioManager.MODE_NORMAL,
    val preferredCaptureSource: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION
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
    private val micSilencedByOs = AtomicBoolean(false)
    private val audioFocusTransientLost = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val aiSpeaking = AtomicBoolean(false)
    private val lastPlaybackEndedAtMs = AtomicLong(0L)
    private val hardwareAecAttached = AtomicBoolean(false)
    private val audioSwapLock = Any()
    private val audioTrackFlushLock = Any()
    private val playbackEpochGuard = PlaybackEpochGuard()
    private val activeServerTurnEpoch = AtomicLong(0L)
    private val suppressedServerEpoch = AtomicLong(0L)
    private val uplinkSpeechActive = AtomicBoolean(false)
    private val speakingFocusGeneration = AtomicLong(0L)

    @Volatile
    private var playbackRmsEnvelope: Float = 0f

    @Volatile
    private var pendingFocusReleaseFuture: ScheduledFuture<*>? = null

    private val focusReleaseScheduler by lazy {
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "JarvisFocusRelease").apply { isDaemon = true }
        }
    }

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
        drainCeilingMarginMs = DRAIN_CEILING_MARGIN_MS,
        channelCount = 1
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
    private var recordingConfigCallback: Any? = null

    @Volatile
    private var activeRouteProfile: NativeAudioRouteProfile = resolvePlaybackRouteProfile(isHeadsetConnected = false)

    @Volatile
    private var lastPlaybackTailSample: Short = 0

    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null

    private var captureThread: Thread? = null
    private var playbackThread: Thread? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var deviceCallbackThread: HandlerThread? = null
    private var deviceCallbackHandler: Handler? = null
    private val pendingRouteRefreshRunnable = Runnable { refreshHotSwapRoute() }
    @Volatile
    private var commDeviceChangedListener: Any? = null
    @Volatile
    private var pendingBtFallbackFuture: ScheduledFuture<*>? = null
    @Volatile
    private var activeBtRouteRequestedAtMs: Long = 0L
    @Volatile
    private var btDeviceConfirmedAtMs: Long = 0L
    private val earpieceRevertRetryCount = AtomicInteger(0)
    private val commDeviceCallbackExecutor by lazy {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "JarvisCommDeviceCb").apply { isDaemon = true }
        }
    }
    private val focusController by lazy { AssistantAudioFocusController.getInstance(appContext) }

    // Wave B: delay-compensated 200ms sliding peak-hold playback reference envelope (10 x 20ms buckets)
    private val playbackRefRing = FloatArray(10)
    private var playbackRefWriteIdx = 0
    private val playbackRefLock = Any()

    // Wave B: monotonic frame-seq pre-roll tracking (prevents duplicate "kya-kya" or echo flush)
    private val captureFrameSeq = AtomicLong(0L)
    private val lastSentFrameSeq = AtomicLong(-1L)
    private var gateWasClosed = true
    private var speechHangoverRemainingMs = 0L

    private data class TaggedPreRollFrame(
        val pcm16k: ByteArray,
        val frameSeq: Long,
        val duringSpeakerPlayback: Boolean
    )

    private val taggedPreRollDeque = ArrayDeque<TaggedPreRollFrame>(12)

    // Post-Wave-D: binder-safe ~200ms cached isMusicActive sampler for MEDIA_COEXIST_LISTENING
    @Volatile
    private var cachedExternalMusicActive = false
    private var lastMusicActiveSampleAtMs = 0L
    private val musicCheckAudioManager by lazy {
        runCatching { appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()
    }

    @Volatile
    private var pcmCaptureCallback: ((ByteArray) -> Unit)? = null

    @Volatile
    var onLocalBargeInCallback: ((latencyMs: Long, playedFraction: Float) -> Unit)? = null

    @Volatile
    var onPlaybackDrainedCallback: ((postSpeechEchoLockoutMs: Long) -> Unit)? = null

    @Volatile
    var onAdaptiveSpeechActivityCallback: ((rms: Float, spectralFlatness: Float, speechDurationMs: Long) -> Unit)? = null

    @Volatile
    var onAudioStreamEndNeededCallback: ((reason: String) -> Unit)? = null

    @Volatile
    var currentPartialUserTranscriptProvider: (() -> String)? = null

    /** Optional hook invoked on turn boundaries, speech end, assistant speech start, and session stop. */
    @Volatile
    var onTurnBoundaryResetCallback: (() -> Unit)? = null

    @Volatile
    var onAudioFocusPermanentLossCallback: (() -> Unit)? = null

    fun setMuted(isMuted: Boolean) {
        val wasMuted = muted.getAndSet(isMuted)
        if (isMuted) {
            uplinkSpeechActive.set(false)
            if (!aiSpeaking.get()) {
                _audioLevelFlow.value = 0f
            }
            if (!wasMuted) {
                onAudioStreamEndNeededCallback?.invoke("mic_muted")
            }
        }
    }

    fun isMuted(): Boolean = muted.get()

    fun isOutboundMicSuppressed(): Boolean =
        muted.get() || micReleasedForHold.get() || micSilencedByOs.get() || audioFocusTransientLost.get()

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
        micSilencedByOs.set(false)
        audioFocusTransientLost.set(false)
        ringBuffer.reopen()
        bargeInDetector.resetUtterance()
        needsUtterancePreRoll.set(true)
        playbackResetPending.set(false)
        lastPlaybackEndedAtMs.set(0L)
        sampledUnderrunCount.set(0)
        _underrunCountFlow.value = 0
        lastPlaybackTailSample = 0
        playbackRmsEnvelope = 0f
        activeServerTurnEpoch.set(0L)
        suppressedServerEpoch.set(0L)
        uplinkSpeechActive.set(false)
        btDeviceConfirmedAtMs = 0L
        earpieceRevertRetryCount.set(0)
        cancelPendingSpeakingFocusRelease()

        // Active Phone-Call Collision Guard: never hijack routing or crash AudioRecord during an incoming/active call.
        if (isExternalPhoneCallActive(appContext)) {
            running.set(false)
            JarvisPipelineDiagnostics.recordError(
                "NativeAudioEngine",
                "Deferred audio engine start: external phone call active or ringing"
            )
            return false
        }

        val initialHeadset = isExternalHeadsetOrEarbudsConnected(appContext)
        val devCallAecMode = isHardwareCallAecModeEnabled(appContext)
        if (devCallAecMode) {
            enterHardwareCallAecMode(initialHeadset)
        } else {
            applyAudioManagerMode(AudioManager.MODE_NORMAL)
        }

        val record = createConfiguredAudioRecord(isHeadset = initialHeadset, useHardwareCallAec = devCallAecMode)
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            record?.release()
            running.set(false)
            restoreAudioManagerMode()
            abandonAudioFocus()
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioRecord initialization failed")
            return false
        }
        registerAudioRecordingCallbackApi29(record)

        synchronized(audioSwapLock) {
            audioRecord = record
            if (!initialHeadset || devCallAecMode) {
                attachHardwareEffects(record.audioSessionId, record.audioSource)
            } else {
                releaseHardwareEffects()
            }
            val routeProfile = BluetoothAudioRouter.resolveUnifiedCommProfile(
                isHeadsetConnected = initialHeadset,
                hardwareAecAttached = hardwareAecAttached.get(),
                hardwareCallAecMode = devCallAecMode
            )
            activeRouteProfile = routeProfile
            if (initialHeadset && devCallAecMode) {
                bindPreferredBluetoothInputDevice(record)
            }

            val track = createConfiguredAudioTrack(routeProfile)
            if (track == null || track.state != AudioTrack.STATE_INITIALIZED) {
                track?.release()
                stop()
                JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioTrack not initialized")
                return false
            }
            audioTrack = track
            attachSpeakerLoudnessEnhancer(
                sessionId = track.audioSessionId,
                isHeadset = initialHeadset,
                hardwareCallAecActive = devCallAecMode
            )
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
     * Advances the active server audio turn epoch so any delayed packets from superseded/interrupted
     * turns can be deterministically rejected before touching the ring buffer.
     */
    fun onNewAssistantTurnStarted(turnEpoch: Long) {
        if (turnEpoch <= 0L) return
        var advanced = false
        while (true) {
            val cur = activeServerTurnEpoch.get()
            if (turnEpoch <= cur) {
                break
            }
            if (activeServerTurnEpoch.compareAndSet(cur, turnEpoch)) {
                advanced = true
                break
            }
        }
        if (advanced) {
            bargeInDetector.clearActivePartialTranscript()
            onTurnBoundaryResetCallback?.invoke()
        }
    }

    /**
     * Enqueues 24kHz PCM bytes strictly from producer (WebSocket callback) into the bounded
     * ring buffer without touching `AudioTrack` on the callback thread.
     * Drops any late PCM chunks whose [turnEpoch] was already interrupted/superseded.
     */
    fun enqueuePlaybackPcm(pcm24kMono: ByteArray, turnEpoch: Long = 0L) {
        if (!running.get() || pcm24kMono.isEmpty()) return
        if (turnEpoch > 0L) {
            if (turnEpoch <= suppressedServerEpoch.get()) {
                JarvisPipelineDiagnostics.recordStalePcmDropped()
                return
            }
            onNewAssistantTurnStarted(turnEpoch)
        }
        cancelPendingSpeakingFocusRelease()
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
            val rec = audioRecord
            unregisterAudioRecordingCallbackApi29(rec)
            try {
                rec?.stop()
                rec?.release()
            } catch (e: Exception) {
                JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "SilentHold mic release warning", e)
            }
            audioRecord = null
        }
        _audioLevelFlow.value = 0f
        uplinkSpeechActive.set(false)
        restoreAudioManagerMode()
    }

    /**
     * Re-acquires `AudioRecord` under the active route profile after user taps the quiet pill or calls `"Jovin"`.
     */
    @SuppressLint("MissingPermission")
    fun resumeMicFromSilentHold(): Boolean {
        if (!running.get()) return false
        val isHeadset = isExternalHeadsetOrEarbudsConnected(appContext)
        val devCallAecMode = isHardwareCallAecModeEnabled(appContext)
        if (devCallAecMode) {
            enterHardwareCallAecMode(isHeadset)
        } else {
            applyAudioManagerMode(AudioManager.MODE_NORMAL)
        }
        val record = createConfiguredAudioRecord(isHeadset = isHeadset, useHardwareCallAec = devCallAecMode) ?: return false
        synchronized(audioSwapLock) {
            audioRecord?.let { prev ->
                unregisterAudioRecordingCallbackApi29(prev)
                runCatching { prev.stop() }
                runCatching { prev.release() }
            }
            registerAudioRecordingCallbackApi29(record)
            audioRecord = record
            if (!isHeadset || devCallAecMode) {
                attachHardwareEffects(record.audioSessionId, record.audioSource)
            } else {
                releaseHardwareEffects()
            }
            activeRouteProfile = BluetoothAudioRouter.resolveUnifiedCommProfile(
                isHeadsetConnected = isHeadset,
                hardwareAecAttached = hardwareAecAttached.get(),
                hardwareCallAecMode = devCallAecMode
            )
            if (isHeadset && devCallAecMode) {
                bindPreferredBluetoothInputDevice(record)
            }
            micReleasedForHold.set(false)
            runCatching { record.startRecording() }
        }
        return true
    }

    /**
     * Instant `<120ms` barge-in / stop flush:
     * Captures exact spoken fraction via monotonic playback head, injects a `6ms` fade-out de-click tail,
     * clears ring buffer, marks active turn epoch suppressed, pauses & flushes `AudioTrack` under
     * [audioTrackFlushLock] (never waiting on a blocking write mutex), and releases speaking ducking focus at `0ms`.
     */
    fun interruptPlayback(): Float {
        val flushStartNs = System.nanoTime()
        playbackEpochGuard.advanceOnInterrupt()
        val currentEpoch = activeServerTurnEpoch.get()
        if (currentEpoch > 0L) {
            while (true) {
                val curSup = suppressedServerEpoch.get()
                if (currentEpoch <= curSup || suppressedServerEpoch.compareAndSet(curSup, currentEpoch)) {
                    break
                }
            }
        }
        val track = synchronized(audioSwapLock) { audioTrack }
        val playedFraction = if (track != null) {
            drainTracker.currentPlayedFraction(safeReadPlaybackHeadPosition(track))
        } else {
            0f
        }

        ringBuffer.clear()
        playbackResetPending.set(true)
        needsUtterancePreRoll.set(true)
        val wasSpeaking = aiSpeaking.getAndSet(false)
        _isAiSpeakingFlow.value = false
        playbackRmsEnvelope = 0f
        lastPlaybackEndedAtMs.set(System.currentTimeMillis())
        bargeInDetector.resetUtterance()
        onTurnBoundaryResetCallback?.invoke()
        releaseSpeakingFocusImmediately()

        if (track != null) {
            try {
                // Deadlock-free flush: NEVER waits on a mutex held across blocking AudioTrack.write()
                synchronized(audioTrackFlushLock) {
                    if (wasSpeaking && track.playState == AudioTrack.PLAYSTATE_PLAYING && lastPlaybackTailSample != 0.toShort()) {
                        val tailRamp = buildScalarFadeOutTail(lastPlaybackTailSample, durationMs = FADE_OUT_MS)
                        runCatching {
                            track.write(tailRamp, 0, tailRamp.size, AudioTrack.WRITE_NON_BLOCKING)
                        }
                    }
                    lastPlaybackTailSample = 0
                    // Critical order: pause() BEFORE flush() so AudioTrack stops consuming immediately
                    track.pause()
                    track.flush()
                    drainTracker.resetForNewUtterance(safeReadPlaybackHeadPosition(track))
                    sampleAndRecordUnderruns(track)
                }
            } catch (e: Exception) {
                JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Playback interrupt flush error", e)
            }
        }
        val flushLatencyMs = ((System.nanoTime() - flushStartNs) / 1_000_000L).coerceAtLeast(1L)
        JarvisPipelineDiagnostics.recordBargeInLocalFlushMs(flushLatencyMs)
        JarvisPipelineDiagnostics.recordPlaybackQueueDepthMs(0f)
        if (wasSpeaking || currentEpoch > 0L) {
            JarvisPipelineDiagnostics.recordTurnEpochFlush(flushLatencyMs)
        }
        return playedFraction
    }

    // Wave B: Bounded 200ms (10 x 20ms frames = 6,400 bytes @ 16kHz mono PCM16) tagged pre-roll ring
    private val preRollLock = Any()
    private val preRollBuffer = ByteArray(PREROLL_16K_200MS_BYTES)
    private var preRollWritePos = 0
    private var preRollFilled = 0

    fun pushCapturePreRoll16k(pcm16k: ByteArray) {
        if (pcm16k.isEmpty()) return
        synchronized(preRollLock) {
            val len = minOf(pcm16k.size, preRollBuffer.size)
            val start = pcm16k.size - len
            for (i in 0 until len) {
                preRollBuffer[preRollWritePos] = pcm16k[start + i]
                preRollWritePos = (preRollWritePos + 1) % preRollBuffer.size
            }
            preRollFilled = (preRollFilled + len).coerceAtMost(preRollBuffer.size)
        }
    }

    fun drainCapturePreRoll16k(): ByteArray {
        synchronized(preRollLock) {
            if (preRollFilled <= 0) return ByteArray(0)
            val out = ByteArray(preRollFilled)
            val readStart = (preRollWritePos - preRollFilled + preRollBuffer.size) % preRollBuffer.size
            for (i in 0 until preRollFilled) {
                out[i] = preRollBuffer[(readStart + i) % preRollBuffer.size]
            }
            preRollFilled = 0
            preRollWritePos = 0
            return out
        }
    }

    private fun pushTaggedPreRollFrame(pcm16k: ByteArray, frameSeq: Long, duringSpeakerPlayback: Boolean) {
        synchronized(preRollLock) {
            taggedPreRollDeque.addLast(TaggedPreRollFrame(pcm16k, frameSeq, duringSpeakerPlayback))
            while (taggedPreRollDeque.size > PREROLL_200MS_MAX_FRAMES) {
                taggedPreRollDeque.removeFirst()
            }
        }
    }

    private fun drainEligibleTaggedPreRollFrames(lastSentSeq: Long): List<TaggedPreRollFrame> {
        synchronized(preRollLock) {
            if (taggedPreRollDeque.isEmpty()) return emptyList()
            val eligible = taggedPreRollDeque.filter { !it.duringSpeakerPlayback && it.frameSeq > lastSentSeq }
            taggedPreRollDeque.clear()
            return eligible
        }
    }

    private fun clearTaggedPreRoll() {
        synchronized(preRollLock) {
            taggedPreRollDeque.clear()
            preRollFilled = 0
            preRollWritePos = 0
        }
    }

    private fun recordPlaybackReferenceRms(rms: Float) {
        synchronized(playbackRefLock) {
            playbackRefRing[playbackRefWriteIdx] = rms.coerceIn(0f, 1f)
            playbackRefWriteIdx = (playbackRefWriteIdx + 1) % playbackRefRing.size
        }
    }

    private fun getDelayCompensatedPlaybackPeakRms(): Float {
        synchronized(playbackRefLock) {
            var peak = playbackRmsEnvelope
            for (v in playbackRefRing) {
                if (v > peak) peak = v
            }
            return peak
        }
    }

    fun stop() {
        running.set(false)
        micReleasedForHold.set(false)
        micSilencedByOs.set(false)
        audioFocusTransientLost.set(false)
        playbackEpochGuard.advanceOnInterrupt()
        aiSpeaking.set(false)
        _isAiSpeakingFlow.value = false
        playbackRmsEnvelope = 0f
        uplinkSpeechActive.set(false)
        bargeInDetector.resetUtterance()
        onTurnBoundaryResetCallback?.invoke()
        cancelPendingBtFallback()
        pcmCaptureCallback = null
        ringBuffer.close()
        _audioLevelFlow.value = 0f
        releaseSpeakingFocusImmediately()

        val capThread = captureThread
        try {
            capThread?.interrupt()
            playbackThread?.interrupt()
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Thread interrupt warning", e)
        }
        captureThread = null
        playbackThread = null
        unregisterBluetoothHotSwapCallback()

        synchronized(audioSwapLock) {
            releaseHardwareEffects()
            releaseSpeakerLoudnessEnhancer()
            val rec = audioRecord
            if (rec != null) {
                unregisterAudioRecordingCallbackApi29(rec)
                runCatching { rec.stop() }.onFailure { e ->
                    JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioRecord stop warning", e)
                }
                // Only release externally when capture worker is absent or already exited;
                // otherwise capture worker's finally block releases AudioRecord safely.
                if (capThread == null || !capThread.isAlive) {
                    runCatching { rec.release() }.onFailure { e ->
                        JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioRecord release warning", e)
                    }
                    audioRecord = null
                }
            }

            val tr = audioTrack
            audioTrack = null
            if (tr != null) {
                synchronized(audioTrackFlushLock) {
                    try {
                        if (tr.playState == AudioTrack.PLAYSTATE_PLAYING && lastPlaybackTailSample != 0.toShort()) {
                            val tailRamp = buildScalarFadeOutTail(lastPlaybackTailSample, durationMs = FADE_OUT_MS)
                            runCatching { tr.write(tailRamp, 0, tailRamp.size, AudioTrack.WRITE_NON_BLOCKING) }
                        }
                        tr.pause()
                        tr.flush()
                        tr.stop()
                        tr.release()
                    } catch (e: Exception) {
                        JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioTrack release warning", e)
                    }
                }
            }
        }

        lastPlaybackTailSample = 0
        clearTaggedPreRoll()
        synchronized(playbackRefLock) {
            playbackRefRing.fill(0f)
            playbackRefWriteIdx = 0
        }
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
            var vapSpeechDurationMs = 0L
            var vapSilenceDurationMs = 0L
            var audioStreamEndSentForUtterance = false

            try {
                synchronized(audioSwapLock) {
                    audioRecord?.let { rec ->
                        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                            rec.startRecording()
                            if (activeRouteProfile.isHeadsetOrEarbudsConnected &&
                                isHardwareCallAecModeEnabled(appContext)
                            ) {
                                audioTrack?.let { tr ->
                                    val primer = BluetoothAudioRouter.buildSilencePrimerPcm()
                                    runCatching {
                                        if (tr.playState != AudioTrack.PLAYSTATE_PLAYING) tr.play()
                                        tr.write(primer, 0, primer.size, AudioTrack.WRITE_NON_BLOCKING)
                                    }
                                }
                            }
                        }
                    }
                }
                while (running.get()) {
                    if (micReleasedForHold.get() || SilentHoldMuteController.shouldBlockAudioUplink()) {
                        uplinkSpeechActive.set(false)
                        vapSpeechDurationMs = 0L
                        vapSilenceDurationMs = 0L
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
                    if (read > 0 && !isOutboundMicSuppressed()) {
                        val slice = if (read == chunkBytes.size) chunkBytes.copyOf() else chunkBytes.copyOf(read)
                        val now = System.currentTimeMillis()
                        val rms = computeNormalizedRms(slice)
                        val spectralFlatness = computeSpectralFlatnessApprox(slice)
                        val isHeadset = activeRouteProfile.isHeadsetOrEarbudsConnected
                        val speakingNow = aiSpeaking.get()
                        val inPostSpeechEchoLockout = isPostSpeechEchoLockoutActive(
                            nowMs = now,
                            lastPlaybackEndedMs = lastPlaybackEndedAtMs.get(),
                            isHeadsetConnected = isHeadset,
                            lockoutMs = activeRouteProfile.postSpeechEchoLockoutMs
                        )
                        if (!speakingNow && !inPostSpeechEchoLockout) {
                            playbackRmsEnvelope *= 0.85f
                        }

                        val eval = bargeInDetector.onCaptureFrame(
                            rms = rms,
                            spectralFlatness = spectralFlatness,
                            frameDurationMs = CAPTURE_FRAME_MS,
                            aiSpeaking = speakingNow,
                            isHeadsetConnected = isHeadset,
                            inPostSpeechEchoLockout = inPostSpeechEchoLockout,
                            nowMs = now
                        )

                        val delayedPlaybackPeakRms = getDelayCompensatedPlaybackPeakRms()
                        val blockedSpeakerEcho = shouldBlockSpeakerEcho(
                            rms = rms,
                            spectralFlatness = spectralFlatness,
                            playbackEnvelopeRms = delayedPlaybackPeakRms,
                            aiSpeaking = speakingNow,
                            inPostSpeechEchoLockout = inPostSpeechEchoLockout,
                            isHeadsetConnected = isHeadset,
                            adaptiveNoiseFloorRms = bargeInDetector.currentNoiseFloorRms()
                        )

                        if (eval.action == AdaptiveBargeInAction.TRIGGER_BARGE_IN) {
                            if (blockedSpeakerEcho) {
                                bargeInDetector.resetUtterance()
                                JarvisPipelineDiagnostics.recordSelfBargeInBlocked()
                            } else {
                                val bargeStartNs = System.nanoTime()
                                val playedFraction = interruptPlayback()
                                val flushLatencyMs = ((System.nanoTime() - bargeStartNs) / 1_000_000L).coerceAtLeast(1L)
                                JarvisPipelineDiagnostics.recordBargeInEvent(flushLatencyMs)
                                onLocalBargeInCallback?.invoke(flushLatencyMs, playedFraction)
                            }
                        } else if (eval.action == AdaptiveBargeInAction.IGNORE_SHORT_BACKCHANNEL) {
                            // Short passive backchannel or transient burst ignored; keep audio flowing so sustained speech escalates cleanly.
                            JarvisPipelineDiagnostics.recordSelfBargeInBlocked()
                        } else if (speakingNow && blockedSpeakerEcho &&
                            rms >= max(bargeInDetector.currentNoiseFloorRms() * 1.6f, 0.06f) &&
                            (1f - spectralFlatness) >= AdaptiveBargeInDetector.MIN_TONAL_SPEECH_CONFIDENCE
                        ) {
                            JarvisPipelineDiagnostics.recordSelfBargeInBlocked()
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
                            val musicActiveNow = if (!isHeadset &&
                                (JarvisLiveForegroundService.mediaCoexistListening || focusController.isMediaCoexistListening())
                            ) {
                                if (now - lastMusicActiveSampleAtMs >= MUSIC_ACTIVE_SAMPLE_INTERVAL_MS) {
                                    lastMusicActiveSampleAtMs = now
                                    cachedExternalMusicActive = runCatching {
                                        musicCheckAudioManager?.isMusicActive == true
                                    }.getOrDefault(false)
                                }
                                cachedExternalMusicActive
                            } else {
                                cachedExternalMusicActive = false
                                false
                            }
                            val speechOnsetThreshold = computeMediaCoexistSpeechThreshold(
                                adaptiveNoiseFloorRms = bargeInDetector.currentNoiseFloorRms(),
                                mediaCoexistActive = JarvisLiveForegroundService.mediaCoexistListening || focusController.isMediaCoexistListening(),
                                isMusicActive = musicActiveNow,
                                isHeadsetConnected = isHeadset,
                                aiSpeaking = speakingNow,
                                inPostSpeechEchoLockout = inPostSpeechEchoLockout
                            )
                            val isSpeechFrame = rms >= speechOnsetThreshold && spectralFlatness <= 0.72f
                            if (isSpeechFrame) {
                                activeFollowUpSpeechMs += CAPTURE_FRAME_MS
                                uplinkSpeechActive.set(true)
                                vapSpeechDurationMs += CAPTURE_FRAME_MS
                                vapSilenceDurationMs = 0L
                                audioStreamEndSentForUtterance = false
                            } else {
                                activeFollowUpSpeechMs = 0L
                                if (uplinkSpeechActive.get() && !audioStreamEndSentForUtterance && !inPostSpeechEchoLockout) {
                                    vapSilenceDurationMs += CAPTURE_FRAME_MS
                                    // Wave 5C-2: NEVER spam client-side audioStreamEnd on natural speech pauses!
                                    // Stream continuous 16kHz PCM so Gemini Live's server automatic VAD handles
                                    // Hinglish/elderly breathing & thinking pauses cleanly; dispatch audioStreamEnd
                                    // ONLY on explicit mic mute/stop, OS client_silenced, or transient focus loss.
                                    if (vapSilenceDurationMs >= 1_200L) {
                                        audioStreamEndSentForUtterance = true
                                        uplinkSpeechActive.set(false)
                                        vapSpeechDurationMs = 0L
                                        vapSilenceDurationMs = 0L
                                        JarvisPipelineDiagnostics.recordVadPauseDetected()
                                    }
                                }
                            }
                            onAdaptiveSpeechActivityCallback?.invoke(rms, spectralFlatness, activeFollowUpSpeechMs)
                        } else {
                            activeFollowUpSpeechMs = 0L
                            uplinkSpeechActive.set(false)
                            vapSpeechDurationMs = 0L
                            vapSilenceDurationMs = 0L
                        }

                        val frameSeq = captureFrameSeq.incrementAndGet()
                        val mediaMusicGateBlock = !isHeadset &&
                            !speakingNow &&
                            !inPostSpeechEchoLockout &&
                            (JarvisLiveForegroundService.mediaCoexistListening || focusController.isMediaCoexistListening()) &&
                            cachedExternalMusicActive &&
                            rms < computeMediaCoexistSpeechThreshold(
                                adaptiveNoiseFloorRms = bargeInDetector.currentNoiseFloorRms(),
                                mediaCoexistActive = true,
                                isMusicActive = true,
                                isHeadsetConnected = false,
                                aiSpeaking = false,
                                inPostSpeechEchoLockout = false
                            )
                        val gateBlockedNow = blockedSpeakerEcho ||
                            mediaMusicGateBlock ||
                            (inPostSpeechEchoLockout && rms < max(bargeInDetector.currentNoiseFloorRms() * 1.8f, 0.08f))
                        if (gateBlockedNow) {
                            if (speechHangoverRemainingMs > 0L && !blockedSpeakerEcho && !mediaMusicGateBlock) {
                                speechHangoverRemainingMs = (speechHangoverRemainingMs - CAPTURE_FRAME_MS).coerceAtLeast(0L)
                                lastSentFrameSeq.set(frameSeq)
                                pcmCaptureCallback?.invoke(slice)
                            } else {
                                gateWasClosed = true
                                pushTaggedPreRollFrame(slice, frameSeq, speakingNow || inPostSpeechEchoLockout)
                            }
                            continue
                        }

                        // Gated -> Open transition: flush eligible non-echo pre-roll frames strictly > lastSentFrameSeq
                        if (gateWasClosed) {
                            gateWasClosed = false
                            val prevSent = lastSentFrameSeq.get()
                            val preRollFrames = drainEligibleTaggedPreRollFrames(prevSent)
                            for (pf in preRollFrames) {
                                if (pf.frameSeq < frameSeq && pf.frameSeq > lastSentFrameSeq.get()) {
                                    lastSentFrameSeq.set(pf.frameSeq)
                                    pcmCaptureCallback?.invoke(pf.pcm16k)
                                }
                            }
                        }
                        speechHangoverRemainingMs = SPEECH_HANGOVER_MS
                        if (frameSeq > lastSentFrameSeq.get()) {
                            lastSentFrameSeq.set(frameSeq)
                            pcmCaptureCallback?.invoke(slice)
                        }
                    }
                }
            } catch (e: Exception) {
                if (running.get()) {
                    JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Capture loop error", e)
                }
            } finally {
                if (!running.get()) {
                    synchronized(audioSwapLock) {
                        val rec = audioRecord
                        audioRecord = null
                        if (rec != null) {
                            unregisterAudioRecordingCallbackApi29(rec)
                            runCatching { rec.stop() }
                            runCatching { rec.release() }
                        }
                    }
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
                                synchronized(audioTrackFlushLock) {
                                    drainTracker.resetForNewUtterance(safeReadPlaybackHeadPosition(activeTrack))
                                    if (activeTrack.playState != AudioTrack.PLAYSTATE_PLAYING) {
                                        runCatching { activeTrack.play() }
                                    }
                                }
                            }
                        } else if (!aiSpeaking.get()) {
                            continue
                        }
                    }

                    val readEpoch = playbackEpochGuard.currentEpoch()
                    val readBytes = ringBuffer.readBlocking(
                        dest = ioScratch,
                        offset = 0,
                        maxBytes = ioScratch.size,
                        waitTimeoutMs = 30L
                    )

                    if (!running.get()) break

                    if (readBytes > 0) {
                        // Drop stale chunk if barge-in incremented epoch while waiting/reading
                        if (!playbackEpochGuard.isCurrent(readEpoch)) {
                            continue
                        }
                        playbackResetPending.set(false)
                        val activeTrack = synchronized(audioSwapLock) { audioTrack } ?: continue
                        cancelPendingSpeakingFocusRelease()
                        if (!aiSpeaking.getAndSet(true)) {
                            _isAiSpeakingFlow.value = true
                            focusController.acquire(FOCUS_TAG_LIVE_SPEAKING)
                        }

                        val rawEvenLen = readBytes and 1.inv()
                        if (rawEvenLen <= 0) continue
                        val rawSlice = if (rawEvenLen == ioScratch.size) ioScratch else ioScratch.copyOf(rawEvenLen)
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
                        playbackRmsEnvelope = (playbackRmsEnvelope * 0.72f + rms * 0.28f).coerceIn(0f, 1f)
                        recordPlaybackReferenceRms(rms)
                        _audioLevelFlow.value = (_audioLevelFlow.value * 0.45f + rms * 0.55f).coerceIn(0f, 1f)

                        var currentTrack = activeTrack
                        var offset = 0
                        while (offset < processedPcm.size &&
                            running.get() &&
                            !playbackResetPending.get() &&
                            playbackEpochGuard.isCurrent(readEpoch)
                        ) {
                            val currentExpectedTrack = synchronized(audioSwapLock) { audioTrack }
                            if (currentExpectedTrack !== currentTrack) break
                            val stepBytes = minOf(PLAYBACK_LOCK_SLICE_BYTES, processedPcm.size - offset)
                            // Ensure post-barge-in resume: never write current-epoch audio into a PAUSED track
                            if (currentTrack.playState != AudioTrack.PLAYSTATE_PLAYING) {
                                synchronized(audioTrackFlushLock) {
                                    if (running.get() && !playbackResetPending.get() && playbackEpochGuard.isCurrent(readEpoch) &&
                                        currentTrack.playState != AudioTrack.PLAYSTATE_PLAYING
                                    ) {
                                        runCatching { currentTrack.play() }
                                    }
                                }
                            }
                            // NO lock held across blocking AudioTrack.write() so barge-in flush never stalls
                            var written = if (!running.get() || playbackResetPending.get() || !playbackEpochGuard.isCurrent(readEpoch)) {
                                0
                            } else {
                                runCatching {
                                    currentTrack.write(
                                        processedPcm,
                                        offset,
                                        stepBytes,
                                        AudioTrack.WRITE_BLOCKING
                                    )
                                }.getOrElse { AudioTrack.ERROR_DEAD_OBJECT }
                            }
                            if (written == AudioTrack.ERROR_DEAD_OBJECT ||
                                written == AudioTrack.ERROR_INVALID_OPERATION ||
                                written == AudioTrack.ERROR_BAD_VALUE
                            ) {
                                val rebuilt = rebuildAudioTrackOnWriteFailure(currentTrack)
                                if (rebuilt != null) {
                                    currentTrack = rebuilt
                                    written = if (!running.get() || playbackResetPending.get() || !playbackEpochGuard.isCurrent(readEpoch)) {
                                        0
                                    } else {
                                        runCatching {
                                            if (rebuilt.playState != AudioTrack.PLAYSTATE_PLAYING) rebuilt.play()
                                            rebuilt.write(
                                                processedPcm,
                                                offset,
                                                stepBytes,
                                                AudioTrack.WRITE_BLOCKING
                                            )
                                        }.getOrElse { -1 }
                                    }
                                    if (written > 0 && playbackEpochGuard.isCurrent(readEpoch)) {
                                        drainTracker.onFramesWritten(written)
                                        offset += written
                                        continue
                                    }
                                }
                                break
                            }
                            if (written <= 0 || !playbackEpochGuard.isCurrent(readEpoch)) break
                            drainTracker.onFramesWritten(written)
                            offset += written
                        }
                        sampleAndRecordUnderruns(currentTrack)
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
                playbackRmsEnvelope = 0f
                lastPlaybackEndedAtMs.set(System.currentTimeMillis())
                needsUtterancePreRoll.set(true)
                releaseSpeakingFocusImmediately()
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
        ringBuffer.clearCarryByte()
        needsUtterancePreRoll.set(true)
        bargeInDetector.resetUtterance()
        onTurnBoundaryResetCallback?.invoke()
        scheduleDelayedSpeakingFocusRelease()
        if (activeTrack != null) {
            sampleAndRecordUnderruns(activeTrack)
            drainTracker.resetForNewUtterance(safeReadPlaybackHeadPosition(activeTrack))
        }
        onPlaybackDrainedCallback?.invoke(activeRouteProfile.postSpeechEchoLockoutMs)
    }

    private fun rebuildAudioTrackOnWriteFailure(deadTrack: AudioTrack): AudioTrack? {
        return synchronized(audioSwapLock) {
            if (!running.get()) return@synchronized null
            val current = audioTrack
            if (current !== deadTrack && current != null && current.state == AudioTrack.STATE_INITIALIZED) {
                return@synchronized current
            }
            val newTrack = createConfiguredAudioTrack(activeRouteProfile)
            if (newTrack != null && newTrack.state == AudioTrack.STATE_INITIALIZED) {
                audioTrack = newTrack
                attachSpeakerLoudnessEnhancer(
                    sessionId = newTrack.audioSessionId,
                    isHeadset = activeRouteProfile.isHeadsetOrEarbudsConnected,
                    hardwareCallAecActive = isHardwareCallAecModeEnabled(appContext)
                )
                drainTracker.resetForNewUtterance(safeReadPlaybackHeadPosition(newTrack))
                JarvisPipelineDiagnostics.recordAudioTrackAutoRebuild()
                synchronized(audioTrackFlushLock) {
                    runCatching {
                        deadTrack.pause()
                        deadTrack.flush()
                        deadTrack.stop()
                        deadTrack.release()
                    }
                }
                newTrack
            } else {
                newTrack?.release()
                JarvisPipelineDiagnostics.recordError(
                    "NativeAudioEngine",
                    "AudioTrack auto-rebuild failed after write error"
                )
                null
            }
        }
    }

    private fun cancelPendingSpeakingFocusRelease() {
        speakingFocusGeneration.incrementAndGet()
        pendingFocusReleaseFuture?.cancel(false)
        pendingFocusReleaseFuture = null
    }

    private fun releaseSpeakingFocusImmediately() {
        cancelPendingSpeakingFocusRelease()
        focusController.release(FOCUS_TAG_LIVE_SPEAKING)
    }

    private fun scheduleDelayedSpeakingFocusRelease(delayMs: Long = SPEAKING_FOCUS_RELEASE_DELAY_MS) {
        val gen = speakingFocusGeneration.incrementAndGet()
        pendingFocusReleaseFuture?.cancel(false)
        pendingFocusReleaseFuture = runCatching {
            focusReleaseScheduler.schedule({
                if (running.get() && !aiSpeaking.get() && speakingFocusGeneration.get() == gen) {
                    focusController.release(FOCUS_TAG_LIVE_SPEAKING)
                } else if (!running.get() && speakingFocusGeneration.get() == gen) {
                    focusController.release(FOCUS_TAG_LIVE_SPEAKING)
                }
            }, delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        }.getOrElse {
            focusController.release(FOCUS_TAG_LIVE_SPEAKING)
            null
        }
    }

    private fun sampleAndRecordUnderruns(track: AudioTrack) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val count = runCatching { track.underrunCount }.getOrDefault(0).coerceAtLeast(0)
            if (sampledUnderrunCount.getAndSet(count) != count) {
                _underrunCountFlow.value = count
                JarvisPipelineDiagnostics.recordAudioUnderrunCount(count)
                if (count > 0) {
                    com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                        domain = com.jarvis.assistant.diagnostics.FlightDomain.AUDIO_TTS,
                        severity = if (count > 5) {
                            com.jarvis.assistant.diagnostics.FlightSeverity.WARN
                        } else {
                            com.jarvis.assistant.diagnostics.FlightSeverity.DEBUG
                        },
                        event = "AUDIO_UNDERRUN",
                        message = "AudioTrack underrun count=$count",
                        meta = mapOf("underruns" to count.toString())
                    )
                }
            }
        }
    }

    private fun safeReadPlaybackHeadPosition(track: AudioTrack): Int {
        return runCatching { track.playbackHeadPosition }.getOrDefault(0)
    }

    @SuppressLint("MissingPermission")
    private fun createConfiguredAudioRecord(
        isHeadset: Boolean,
        useHardwareCallAec: Boolean = isHardwareCallAecModeEnabled(appContext)
    ): AudioRecord? {
        val minRecBuf = AudioRecord.getMinBufferSize(
            CAPTURE_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(CAPTURE_CHUNK_BYTES * 4)
        val bufferSizeBytes = max(minRecBuf * 2, CAPTURE_CHUNK_BYTES * 6)
        // Default: wideband VOICE_RECOGNITION (fallback MIC) on MODE_NORMAL.
        // Optional Dev Vault Hardware Call-AEC Mode: VOICE_COMMUNICATION first.
        val sources = if (useHardwareCallAec) {
            intArrayOf(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
            )
        } else {
            intArrayOf(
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
        ).coerceAtLeast(3_840)

        val useSafeFallback = lowLatencyFallbackActive.get()
        // Drop hidden minPlayBuf * 3 latency bloat; promote to 3x ONLY after a low-latency init failure/underrun fallback.
        val playbackBufferBytes = if (useSafeFallback) {
            maxOf(minPlayBuf * 3, HARDWARE_BUFFER_MIN_BYTES)
        } else {
            maxOf(minPlayBuf * 2, HARDWARE_BUFFER_MIN_BYTES)
        }
        val attrs = AudioAttributes.Builder()
            .setUsage(routeProfile.playbackUsage)
            .setContentType(routeProfile.playbackContentType)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(PLAYBACK_SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()

        fun buildTrack(perfMode: Int, bufBytes: Int): AudioTrack? {
            val builder = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                builder.setPerformanceMode(perfMode)
            }
            return try {
                builder.build().also { track ->
                    if (track.state == AudioTrack.STATE_INITIALIZED) {
                        track.play()
                    }
                }
            } catch (e: Exception) {
                JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioTrack build failed (mode=$perfMode)", e)
                null
            }
        }

        val preferredMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !useSafeFallback) {
            AudioTrack.PERFORMANCE_MODE_LOW_LATENCY
        } else {
            AudioTrack.PERFORMANCE_MODE_NONE
        }
        val primary = buildTrack(preferredMode, playbackBufferBytes)
        if (primary != null && primary.state == AudioTrack.STATE_INITIALIZED) {
            return primary
        }
        runCatching { primary?.release() }

        // Safe automatic fallback for OEM HALs that reject PERFORMANCE_MODE_LOW_LATENCY.
        lowLatencyFallbackActive.set(true)
        return buildTrack(
            AudioTrack.PERFORMANCE_MODE_NONE,
            maxOf(minPlayBuf * 3, HARDWARE_BUFFER_MIN_BYTES)
        )
    }

    private var commAudioFocusRequest: android.media.AudioFocusRequest? = null

    private fun registerAudioRecordingCallbackApi29(record: AudioRecord) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        runCatching {
            val cb = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<android.media.AudioRecordingConfiguration>?) {
                    val silencedNow = configs?.any { cfg ->
                        cfg.clientAudioSessionId == record.audioSessionId && cfg.isClientSilenced
                    } == true
                    val prevSilenced = micSilencedByOs.getAndSet(silencedNow)
                    if (silencedNow && !prevSilenced) {
                        uplinkSpeechActive.set(false)
                        // Wave 5C-2 hotfix: do NOT spam audioStreamEnd on transient Android 17 OS mic-silence flickers.
                        // Gemini Live's server-side VAD handles natural gaps; send audioStreamEnd only on explicit mute/stop/focus-loss.
                    }
                }
            }
            record.registerAudioRecordingCallback(commDeviceCallbackExecutor, cb)
            recordingConfigCallback = cb
        }.onFailure { e ->
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AudioRecordingCallback register failed", e)
        }
    }

    private fun unregisterAudioRecordingCallbackApi29(record: AudioRecord?) {
        val cb = recordingConfigCallback
        recordingConfigCallback = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            record != null &&
            cb is AudioManager.AudioRecordingCallback
        ) {
            runCatching { record.unregisterAudioRecordingCallback(cb) }
        }
    }

    private fun acquireCommExclusiveFocus(am: AudioManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener { change ->
                        when (change) {
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                                if (!audioFocusTransientLost.getAndSet(true)) {
                                    uplinkSpeechActive.set(false)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                        runCatching { am.clearCommunicationDevice() }
                                    }
                                    onAudioStreamEndNeededCallback?.invoke("audio_focus_loss_transient")
                                }
                            }
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                                // Do not send audioStreamEnd on brief notification ducking.
                                uplinkSpeechActive.set(false)
                            }
                            AudioManager.AUDIOFOCUS_GAIN -> {
                                audioFocusTransientLost.set(false)
                            }
                            AudioManager.AUDIOFOCUS_LOSS -> {
                                audioFocusTransientLost.set(true)
                                uplinkSpeechActive.set(false)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    runCatching { am.clearCommunicationDevice() }
                                }
                                onAudioStreamEndNeededCallback?.invoke("audio_focus_loss_permanent")
                                onAudioFocusPermanentLossCallback?.invoke()
                            }
                        }
                    }
                    .build()
                commAudioFocusRequest = req
                val eligible = AssistantAudioFocusController.isFocusRequestEligibleOnAndroid15Plus(
                    fgsRunning = JarvisLiveForegroundService.running || JarvisLiveForegroundService.liveVoiceSessionActive,
                    appInForeground = com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks.isAppCurrentlyInForeground()
                )
                if (!eligible) {
                    JarvisPipelineDiagnostics.recordError(
                        "NativeAudioEngine",
                        "Android 15+ AudioFocus ordering warning: Live FGS/foreground not yet active"
                    )
                }
                val focusResult = am.requestAudioFocus(req)
                if (focusResult == AudioManager.AUDIOFOCUS_REQUEST_FAILED) {
                    JarvisPipelineDiagnostics.recordError(
                        "NativeAudioEngine",
                        "Comm exclusive AudioFocus returned AUDIOFOCUS_REQUEST_FAILED"
                    )
                }
            }.onFailure { e ->
                JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Comm exclusive AudioFocus request failed", e)
            }
        }
    }

    private fun releaseCommExclusiveFocus(am: AudioManager?) {
        val req = commAudioFocusRequest
        commAudioFocusRequest = null
        if (req != null && am != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { am.abandonAudioFocusRequest(req) }
        }
    }

    private fun bindPreferredBluetoothInputDevice(record: AudioRecord) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            val activeOut = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.communicationDevice?.let { d ->
                    AudioDeviceCandidate(
                        id = d.id,
                        type = d.type,
                        productName = d.productName?.toString().orEmpty(),
                        address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) d.address else ""
                    )
                }
            } else null
            val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
            val inputCandidates = inputs.map { d ->
                AudioDeviceCandidate(
                    id = d.id,
                    type = d.type,
                    productName = d.productName?.toString().orEmpty(),
                    address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) d.address else ""
                )
            }
            val matched = BluetoothAudioRouter.findMatchingBluetoothInput(activeOut, inputCandidates)
            if (matched != null) {
                val inputInfo = inputs.firstOrNull { it.id == matched.id }
                if (inputInfo != null) {
                    record.setPreferredDevice(inputInfo)
                }
            }
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
    private fun applyApi31CommunicationDeviceSafe(am: AudioManager, isHeadset: Boolean) {
        val hasBtConnect = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
        val available = am.availableCommunicationDevices
        val speakerDevice = available.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        }
        val wiredHeadphonesOnly = !available.any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        } && runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
            }
        }.getOrDefault(false)

        if (isHeadset && wiredHeadphonesOnly) {
            cancelPendingBtFallback()
            runCatching { am.clearCommunicationDevice() }
            return
        }

        val candidates = if (isHeadset) {
            available.map {
                AudioDeviceCandidate(
                    id = it.id,
                    type = it.type,
                    productName = it.productName?.toString().orEmpty(),
                    address = it.address
                )
            }
        } else {
            available.filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }.map {
                AudioDeviceCandidate(
                    id = it.id,
                    type = it.type,
                    productName = it.productName?.toString().orEmpty(),
                    address = it.address
                )
            }
        }

        val selectedCand = BluetoothAudioRouter.selectBestCommunicationDevice(candidates, hasBtConnect)
        val target = selectedCand?.let { sel -> available.firstOrNull { it.id == sel.id } } ?: speakerDevice ?: return
        val isBluetoothTarget = BluetoothAudioRouter.isBluetoothCommType(target.type)

        // Avoid redundant setCommunicationDevice glitches when already routed to the exact same device ID
        val currentId = runCatching { am.communicationDevice?.id }.getOrNull()
        if (!BluetoothAudioRouter.shouldCallSetCommunicationDevice(currentId, selectedCand)) {
            if (isBluetoothTarget) {
                btDeviceConfirmedAtMs = System.currentTimeMillis()
                cancelPendingBtFallback()
            }
            return
        }

        var accepted = try {
            am.setCommunicationDevice(target)
        } catch (iae: IllegalArgumentException) {
            JarvisPipelineDiagnostics.recordError(
                "NativeAudioEngine",
                "setCommunicationDevice IllegalArgumentException for type=${target.type}; retrying once after clear",
                iae
            )
            false
        }
        if (!accepted) {
            // Clean single retry via clearCommunicationDevice()
            runCatching { am.clearCommunicationDevice() }
            accepted = runCatching { am.setCommunicationDevice(target) }.getOrDefault(false)
        }
        if (!accepted) {
            runCatching { am.clearCommunicationDevice() }
            if (isBluetoothTarget && speakerDevice != null) {
                try {
                    am.setCommunicationDevice(speakerDevice)
                    awaitSpeakerConfirmationApi31(am, speakerDevice.id)
                } catch (iae: IllegalArgumentException) {
                    JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Speaker fallback failed", iae)
                }
            }
        } else if (isBluetoothTarget) {
            scheduleBluetoothRoutingFallbackApi31(am, target.id, speakerDevice)
        } else {
            cancelPendingBtFallback()
            if (target.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                awaitSpeakerConfirmationApi31(am, target.id)
            }
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
    private fun awaitSpeakerConfirmationApi31(
        am: AudioManager,
        expectedSpeakerId: Int,
        timeoutMs: Long = BluetoothAudioRouter.SPEAKER_CONFIRM_TIMEOUT_MS
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val cur = runCatching { am.communicationDevice }.getOrNull()
            if (cur != null && cur.id == expectedSpeakerId && !BluetoothAudioRouter.isEarpieceType(cur.type)) {
                return
            }
            if (Thread.currentThread().isInterrupted) return
            try {
                Thread.sleep(20L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        }
    }

    private fun enterHardwareCallAecMode(isHeadset: Boolean) {
        if (isExternalPhoneCallActive(appContext)) {
            JarvisPipelineDiagnostics.recordError(
                "NativeAudioEngine",
                "Skipped enterHardwareCallAecMode: external phone call active"
            )
            return
        }
        val refs = commModeRefCount.incrementAndGet()
        if (refs >= 1) {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            acquireCommExclusiveFocus(am)
            applyAudioManagerMode(AudioManager.MODE_IN_COMMUNICATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                registerCommunicationDeviceChangedListenerApi31(am)
                runCatching {
                    applyApi31CommunicationDeviceSafe(am, isHeadset)
                }.onFailure { e ->
                    JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "API 31+ audio routing failed", e)
                }
            } else {
                // Legacy SCO / speakerphone APIs strictly behind < API 31 guard
                @Suppress("DEPRECATION")
                runCatching {
                    if (isHeadset && am.isBluetoothScoAvailableOffCall) {
                        am.isSpeakerphoneOn = false
                        am.startBluetoothSco()
                        am.isBluetoothScoOn = true
                    } else {
                        if (am.isBluetoothScoOn) {
                            am.stopBluetoothSco()
                            am.isBluetoothScoOn = false
                        }
                        am.isSpeakerphoneOn = !isHeadset
                    }
                }.onFailure { e ->
                    JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Legacy pre-API31 routing failed", e)
                }
            }
        }
    }

    private fun cancelPendingBtFallback() {
        activeBtRouteRequestedAtMs = 0L
        pendingBtFallbackFuture?.cancel(false)
        pendingBtFallbackFuture = null
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
    private fun registerCommunicationDeviceChangedListenerApi31(am: AudioManager) {
        if (commDeviceChangedListener != null) return
        runCatching {
            val listener = AudioManager.OnCommunicationDeviceChangedListener { device ->
                if (device == null || !running.get()) return@OnCommunicationDeviceChangedListener
                if (device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    device.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                ) {
                    btDeviceConfirmedAtMs = System.currentTimeMillis()
                    earpieceRevertRetryCount.set(0)
                    cancelPendingBtFallback()
                } else if (device.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                    earpieceRevertRetryCount.set(0)
                } else if (BluetoothAudioRouter.shouldReapplySpeakerOnEarpieceRevert(
                        newDeviceType = device.type,
                        hasHeadsetConnected = isExternalHeadsetOrEarbudsConnected(appContext),
                        hardwareCallAecEnabled = isHardwareCallAecModeEnabled(appContext),
                        retryCount = earpieceRevertRetryCount.get()
                    ) && !isExternalPhoneCallActive(appContext)
                ) {
                    val attempt = earpieceRevertRetryCount.incrementAndGet()
                    val speaker = runCatching {
                        am.availableCommunicationDevices.firstOrNull {
                            it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                        }
                    }.getOrNull()
                    if (speaker != null) {
                        val alertMsg = formatCoalescedEarpieceAlert(
                            nowMs = System.currentTimeMillis(),
                            attempt = attempt
                        )
                        if (alertMsg != null) {
                            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", alertMsg)
                        }
                        runCatching { am.setCommunicationDevice(speaker) }
                    }
                }
            }
            am.addOnCommunicationDeviceChangedListener(commDeviceCallbackExecutor, listener)
            commDeviceChangedListener = listener
        }.onFailure { e ->
            JarvisPipelineDiagnostics.recordError(
                "NativeAudioEngine",
                "Failed to register OnCommunicationDeviceChangedListener",
                e
            )
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
    private fun unregisterCommunicationDeviceChangedListenerApi31(am: AudioManager?) {
        val listener = commDeviceChangedListener as? AudioManager.OnCommunicationDeviceChangedListener
        commDeviceChangedListener = null
        if (listener != null && am != null) {
            runCatching { am.removeOnCommunicationDeviceChangedListener(listener) }
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
    private fun scheduleBluetoothRoutingFallbackApi31(
        am: AudioManager,
        expectedDeviceId: Int,
        speakerDevice: AudioDeviceInfo?
    ) {
        cancelPendingBtFallback()
        activeBtRouteRequestedAtMs = System.currentTimeMillis()
        pendingBtFallbackFuture = runCatching {
            focusReleaseScheduler.schedule({
                if (!running.get() || activeBtRouteRequestedAtMs == 0L) return@schedule
                val current = runCatching { am.communicationDevice }.getOrNull()
                if (current == null || current.id != expectedDeviceId) {
                    JarvisPipelineDiagnostics.recordError(
                        "NativeAudioEngine",
                        "BT communication route timed out after ${BT_ROUTING_TIMEOUT_MS}ms; falling back to speaker"
                    )
                    runCatching { am.clearCommunicationDevice() }
                    if (speakerDevice != null && !isExternalPhoneCallActive(appContext)) {
                        runCatching { am.setCommunicationDevice(speakerDevice) }
                    }
                }
                activeBtRouteRequestedAtMs = 0L
            }, BT_ROUTING_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrNull()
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
        cancelPendingBtFallback()
        val remainingRefs = commModeRefCount.updateAndGet { cur -> if (cur > 0) cur - 1 else 0 }
        val am = runCatching {
            appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }.getOrNull()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            unregisterCommunicationDeviceChangedListenerApi31(am)
        }
        if (am == null || remainingRefs > 0) return
        if (isExternalPhoneCallActive(appContext)) return
        releaseCommExclusiveFocus(am)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                if (am.isBluetoothScoOn) {
                    am.stopBluetoothSco()
                    am.isBluetoothScoOn = false
                }
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = false
            }
            if (am.mode != AudioManager.MODE_NORMAL) {
                am.mode = AudioManager.MODE_NORMAL
            }
        }.onFailure { e ->
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Failed to restore MODE_NORMAL", e)
        }
    }

    private fun attachHardwareEffects(
        sessionId: Int,
        audioSource: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION
    ) {
        releaseHardwareEffects()
        if (sessionId <= 0) return
        val isVoiceCommSource = audioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION
        var aecReady = false
        var localAec: AcousticEchoCanceler? = null
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                localAec = AcousticEchoCanceler.create(sessionId)
                if (localAec != null) {
                    val alreadyEnabled = localAec.enabled
                    val status = if (alreadyEnabled) AudioEffect.SUCCESS else localAec.setEnabled(true)
                    if (status == AudioEffect.SUCCESS && localAec.enabled) {
                        aec = localAec
                        aecReady = true
                        localAec = null
                    } else {
                        runCatching { localAec?.release() }
                        localAec = null
                    }
                }
            }
        } catch (e: RuntimeException) {
            runCatching { localAec?.release() }
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Hardware AEC attach failed", e)
        }
        hardwareAecAttached.set(aecReady)

        // Respect OEM/HAL-applied DSP on VOICE_COMMUNICATION: avoid double-stacking aggressive software NS/AGC.
        if (!shouldAttachSoftwareNoiseAndAgc(audioSource = audioSource, hardwareAecActive = aecReady)) {
            if (isVoiceCommSource) {
                JarvisPipelineDiagnostics.recordError(
                    "NativeAudioEngine",
                    "Skipping redundant NS/AGC on VOICE_COMMUNICATION (OEM HAL DSP active)"
                )
            }
            return
        }

        var localNs: NoiseSuppressor? = null
        try {
            if (NoiseSuppressor.isAvailable()) {
                localNs = NoiseSuppressor.create(sessionId)
                if (localNs != null) {
                    val status = if (localNs.enabled) AudioEffect.SUCCESS else localNs.setEnabled(true)
                    if (status == AudioEffect.SUCCESS && localNs.enabled) {
                        ns = localNs
                        localNs = null
                    } else {
                        runCatching { localNs?.release() }
                        localNs = null
                    }
                }
            }
        } catch (e: RuntimeException) {
            runCatching { localNs?.release() }
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "NoiseSuppressor attach failed", e)
        }

        var localAgc: AutomaticGainControl? = null
        try {
            if (AutomaticGainControl.isAvailable()) {
                localAgc = AutomaticGainControl.create(sessionId)
                if (localAgc != null) {
                    val status = if (localAgc.enabled) AudioEffect.SUCCESS else localAgc.setEnabled(true)
                    if (status == AudioEffect.SUCCESS && localAgc.enabled) {
                        agc = localAgc
                        localAgc = null
                    } else {
                        runCatching { localAgc?.release() }
                        localAgc = null
                    }
                }
            }
        } catch (e: RuntimeException) {
            runCatching { localAgc?.release() }
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AGC attach failed", e)
        }
    }

    private fun releaseHardwareEffects() {
        hardwareAecAttached.set(false)
        try {
            runCatching { aec?.release() }.onFailure {
                JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AEC release warning", it)
            }
            runCatching { ns?.release() }.onFailure {
                JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "NS release warning", it)
            }
            runCatching { agc?.release() }.onFailure {
                JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "AGC release warning", it)
            }
        } finally {
            aec = null
            ns = null
            agc = null
        }
    }

    private fun attachSpeakerLoudnessEnhancer(
        sessionId: Int,
        isHeadset: Boolean,
        hardwareCallAecActive: Boolean = false
    ) {
        releaseSpeakerLoudnessEnhancer()
        if (isHeadset || hardwareCallAecActive || sessionId <= 0) return
        var created: LoudnessEnhancer? = null
        try {
            created = LoudnessEnhancer(sessionId)
            created.setTargetGain(SPEAKER_LOUDNESS_GAIN_MB)
            val status = created.setEnabled(true)
            if (status == AudioEffect.SUCCESS) {
                loudnessEnhancer = created
                created = null
            } else {
                runCatching { created?.release() }
            }
        } catch (e: RuntimeException) {
            runCatching { created?.release() }
            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "LoudnessEnhancer attach warning", e)
        }
    }

    private fun releaseSpeakerLoudnessEnhancer() {
        try {
            runCatching { loudnessEnhancer?.release() }.onFailure {
                JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "LoudnessEnhancer release warning", it)
            }
        } finally {
            loudnessEnhancer = null
        }
    }

    private fun registerBluetoothHotSwapCallback() {
        runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (audioDeviceCallback != null) return
            val ht = HandlerThread("JarvisAudioRouteCb").apply {
                isDaemon = true
                start()
            }
            val handler = Handler(ht.looper)
            deviceCallbackThread = ht
            deviceCallbackHandler = handler
            val cb = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    handler.removeCallbacks(pendingRouteRefreshRunnable)
                    handler.postDelayed(pendingRouteRefreshRunnable, 150L)
                }
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    handler.removeCallbacks(pendingRouteRefreshRunnable)
                    handler.postDelayed(pendingRouteRefreshRunnable, 150L)
                }
            }
            am.registerAudioDeviceCallback(cb, handler)
            audioDeviceCallback = cb
        }
    }

    private fun unregisterBluetoothHotSwapCallback() {
        val cb = audioDeviceCallback
        audioDeviceCallback = null
        val handler = deviceCallbackHandler
        deviceCallbackHandler = null
        val ht = deviceCallbackThread
        deviceCallbackThread = null
        handler?.removeCallbacks(pendingRouteRefreshRunnable)
        if (cb != null) {
            runCatching {
                val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am?.unregisterAudioDeviceCallback(cb)
            }
        }
        runCatching { ht?.quitSafely() }
    }

    /**
     * Dynamically hot-swaps playback & capture profiles on headset connect/disconnect:
     * - Earbuds connected -> `MODE_NORMAL` + `VOICE_RECOGNITION` + `USAGE_MEDIA` (`0ms` lockout)
     * - Speakerphone -> `MODE_NORMAL` + `VOICE_RECOGNITION` + `USAGE_MEDIA` + capped `LoudnessEnhancer`
     */
    @SuppressLint("MissingPermission")
    internal fun refreshHotSwapRoute() {
        if (isExternalPhoneCallActive(appContext)) {
            JarvisPipelineDiagnostics.recordError(
                "NativeAudioEngine",
                "Skipped hot-swap route refresh: external phone call active"
            )
            return
        }
        val isHeadset = isExternalHeadsetOrEarbudsConnected(appContext)
        val devCallAecMode = isHardwareCallAecModeEnabled(appContext)
        val prevIsHeadset = activeRouteProfile.isHeadsetOrEarbudsConnected
        if (devCallAecMode) {
            applyAudioManagerMode(AudioManager.MODE_IN_COMMUNICATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (am != null) {
                    runCatching { applyApi31CommunicationDeviceSafe(am, isHeadset) }
                        .onFailure { e ->
                            JarvisPipelineDiagnostics.recordError("NativeAudioEngine", "Hot-swap comm device update failed", e)
                        }
                }
            }
        } else {
            applyAudioManagerMode(AudioManager.MODE_NORMAL)
        }

        if (running.get() && isHeadset != prevIsHeadset) {
            val nowMs = System.currentTimeMillis()
            val btBringUpPending = activeBtRouteRequestedAtMs > 0L &&
                (nowMs - activeBtRouteRequestedAtMs) < BT_ROUTING_TIMEOUT_MS
            val btSettling = btDeviceConfirmedAtMs > 0L &&
                (nowMs - btDeviceConfirmedAtMs) < BT_SETTLE_AFTER_CONFIRM_MS
            if (btBringUpPending || btSettling) {
                return
            }
            releaseSpeakingFocusImmediately()
            synchronized(audioSwapLock) {
                if (!micReleasedForHold.get() && !devCallAecMode) {
                    val oldRec = audioRecord
                    unregisterAudioRecordingCallbackApi29(oldRec)
                    releaseHardwareEffects()
                    runCatching { oldRec?.stop() }
                    runCatching { oldRec?.release() }
                    val newRec = createConfiguredAudioRecord(isHeadset = isHeadset, useHardwareCallAec = false)
                    if (newRec != null) {
                        registerAudioRecordingCallbackApi29(newRec)
                    }
                    audioRecord = newRec
                    if (newRec != null && !isHeadset) {
                        attachHardwareEffects(newRec.audioSessionId, newRec.audioSource)
                    }
                    runCatching { newRec?.startRecording() }
                }

                val nextProfile = BluetoothAudioRouter.resolveUnifiedCommProfile(
                    isHeadsetConnected = isHeadset,
                    hardwareAecAttached = hardwareAecAttached.get(),
                    hardwareCallAecMode = devCallAecMode
                )
                activeRouteProfile = nextProfile

                val oldTrack = audioTrack
                releaseSpeakerLoudnessEnhancer()
                val newTrack = createConfiguredAudioTrack(nextProfile)
                if (newTrack != null && newTrack.state == AudioTrack.STATE_INITIALIZED) {
                    audioTrack = newTrack
                    attachSpeakerLoudnessEnhancer(
                        sessionId = newTrack.audioSessionId,
                        isHeadset = isHeadset,
                        hardwareCallAecActive = devCallAecMode
                    )
                    drainTracker.resetForNewUtterance(safeReadPlaybackHeadPosition(newTrack))
                    if (oldTrack != null) {
                        synchronized(audioTrackFlushLock) {
                            runCatching {
                                oldTrack.pause()
                                oldTrack.flush()
                                oldTrack.stop()
                                oldTrack.release()
                            }
                        }
                    }
                }
            }
        } else {
            activeRouteProfile = BluetoothAudioRouter.resolveUnifiedCommProfile(
                isHeadsetConnected = isHeadset,
                hardwareAecAttached = hardwareAecAttached.get(),
                hardwareCallAecMode = devCallAecMode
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
        releaseSpeakingFocusImmediately()
    }

    companion object {
        const val EARPIECE_ALERT_COALESCE_WINDOW_MS = 30_000L

        private val earpieceAlertLock = Any()
        @Volatile
        private var lastEarpieceAlertAtMs: Long = 0L
        @Volatile
        private var suppressedEarpieceAlerts: Int = 0

        /**
         * Coalesces repeated identical earpiece-revert warnings to at most 1 alert per 30s window
         * (with suppressed count summary) while keeping Option B speaker lock 100% active.
         */
        @JvmStatic
        fun formatCoalescedEarpieceAlert(nowMs: Long, attempt: Int): String? {
            synchronized(earpieceAlertLock) {
                if (lastEarpieceAlertAtMs > 0L && (nowMs - lastEarpieceAlertAtMs) < EARPIECE_ALERT_COALESCE_WINDOW_MS) {
                    suppressedEarpieceAlerts++
                    return null
                }
                val suppressed = suppressedEarpieceAlerts
                suppressedEarpieceAlerts = 0
                lastEarpieceAlertAtMs = nowMs
                return if (suppressed > 0) {
                    "Blocked unexpected earpiece revert (#$attempt, +$suppressed suppressed in last 30s); re-applying TYPE_BUILTIN_SPEAKER"
                } else {
                    "Blocked unexpected earpiece revert (#$attempt); re-applying TYPE_BUILTIN_SPEAKER"
                }
            }
        }

        @JvmStatic
        fun resetEarpieceAlertCoalescerForTesting() {
            synchronized(earpieceAlertLock) {
                lastEarpieceAlertAtMs = 0L
                suppressedEarpieceAlerts = 0
            }
        }

        const val CAPTURE_SAMPLE_RATE = 16_000
        const val PLAYBACK_SAMPLE_RATE = 24_000
        const val CAPTURE_FRAME_MS = 20L
        /** Strictly 20ms @ 16kHz 16-bit mono PCM (640 bytes). */
        const val CAPTURE_CHUNK_BYTES = 640
        /** >= 512 KB bounded circular ring buffer (~10.9s @ 24kHz 16-bit mono). */
        const val RING_BUFFER_CAPACITY_BYTES = PcmRingBuffer.DEFAULT_CAPACITY_BYTES
        /** 60ms @ 24kHz 16-bit mono jitter pre-roll cushion (2880 bytes) preserving protected Hotfix lock. */
        const val PRE_ROLL_TARGET_BYTES = 2_880
        private const val PRE_ROLL_MAX_WAIT_MS = 55L
        const val MUSIC_ACTIVE_SAMPLE_INTERVAL_MS = 200L
        const val MEDIA_COEXIST_MUSIC_ONSET_FLOOR_RMS = 0.16f
        /** Minimum 200ms hardware AudioTrack buffer @ 24kHz 16-bit mono (9600 bytes) to prevent underruns. */
        const val HARDWARE_BUFFER_MIN_BYTES = 24_000 * 2 * 200 / 1000
        private const val PLAYBACK_WRITE_CHUNK_BYTES = 1_920 // 40ms @ 24kHz mono
        private const val PLAYBACK_LOCK_SLICE_BYTES = 960 // 20ms @ 24kHz mono
        const val PREROLL_16K_200MS_BYTES = 6_400 // 200ms @ 16kHz mono PCM16
        const val PREROLL_16K_300MS_BYTES = 9_600 // retained alias for binary compatibility
        const val PREROLL_200MS_MAX_FRAMES = 10 // 10 x 20ms frames
        const val SPEECH_HANGOVER_MS = 340L
        const val DRAIN_CEILING_MARGIN_MS = MonotonicFrameDrainTracker.DEFAULT_DRAIN_CEILING_MARGIN_MS

        /** Hardware AEC echo tail lockout (`120ms`, within 110–150ms range). */
        const val HARDWARE_AEC_ECHO_LOCKOUT_MS = 120L
        /** Software fallback echo tail cap (`180ms`, matching V6 echo-lockout guard). */
        const val POST_SPEECH_ECHO_LOCKOUT_MS = 180L
        private val lowLatencyFallbackActive = java.util.concurrent.atomic.AtomicBoolean(false)
        const val SPEAKER_ECHO_TAIL_BARGE_THRESHOLD = 0.22f
        const val SPEAKER_LOUDNESS_GAIN_MB = 750
        const val SPEAKING_FOCUS_RELEASE_DELAY_MS = 250L

        const val FADE_IN_MS = 4
        const val FADE_OUT_MS = 6
        const val FADE_RAMP_MS = FADE_OUT_MS

        private const val FOCUS_TAG_LIVE_SPEAKING = "live_speaking"
        private const val DEV_AUDIO_PREFS = "jarvis_dev_audio_prefs"
        private const val KEY_HARDWARE_CALL_AEC_MODE = "hardware_call_aec_mode"
        private val commModeRefCount = AtomicInteger(0)

        /** Bounded timeout for API 31+ Bluetooth communication device routing before speaker fallback. */
        const val BT_ROUTING_TIMEOUT_MS = 8_000L

        /** Brief settle window after OnCommunicationDeviceChangedListener reports Bluetooth. */
        const val BT_SETTLE_AFTER_CONFIRM_MS = 500L

        /** Pure JVM-testable monotonic playback epoch guard for deadlock-free barge-in flush & resume. */
        class PlaybackEpochGuard {
            private val epoch = AtomicLong(0L)

            fun currentEpoch(): Long = epoch.get()

            fun isCurrent(chunkEpoch: Long): Boolean = chunkEpoch == epoch.get()

            fun advanceOnInterrupt(): Long = epoch.incrementAndGet()

            fun shouldResumePlay(playState: Int, playingStateConstant: Int = AudioTrack.PLAYSTATE_PLAYING): Boolean =
                playState != playingStateConstant
        }

        /** True while JARVIS itself owns `MODE_IN_COMMUNICATION` (Dev Vault Hardware Call-AEC). */
        @JvmStatic
        fun isJarvisCommunicationModeActive(): Boolean = commModeRefCount.get() > 0

        /** Alias for self-safe external call courtesy guards (single source of truth). */
        @JvmStatic
        fun isHoldingCommunicationMode(): Boolean = isJarvisCommunicationModeActive()

        /**
         * Returns `true` when an external GSM/telephony call is ringing or active so JARVIS
         * pauses continuous listening cleanly instead of hijacking routing or crashing AudioRecord.
         */
        @JvmStatic
        fun isExternalPhoneCallActive(context: Context): Boolean = runCatching {
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return@runCatching false
            val mode = am.mode
            mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE
        }.getOrDefault(false)

        /**
         * Avoids destructive double-processing: on `VOICE_COMMUNICATION`, respect OEM/HAL-applied
         * platform DSP instead of blindly stacking redundant software NS/AGC when hardware AEC is active.
         */
        @JvmStatic
        fun shouldAttachSoftwareNoiseAndAgc(
            audioSource: Int,
            hardwareAecActive: Boolean
        ): Boolean {
            if (audioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION && hardwareAecActive) {
                return false
            }
            return true
        }

        /**
         * Pure routing fallback policy for API 31+ Bluetooth `setCommunicationDevice()`.
         */
        @JvmStatic
        fun shouldFallbackBluetoothToSpeaker(
            setDeviceSucceeded: Boolean,
            elapsedWaitMs: Long,
            timeoutMs: Long = BT_ROUTING_TIMEOUT_MS
        ): Boolean {
            if (!setDeviceSucceeded) return true
            return elapsedWaitMs >= timeoutMs
        }

        /**
         * Smart active-music vs paused-video sensitivity gate:
         * - During `MEDIA_COEXIST_LISTENING` with active loudspeaker media and JARVIS silent,
         *   raises speech-onset threshold above typical music floor so lyrics do not false-trigger.
         * - Immediately returns to normal sensitivity when media pauses or a headset is connected.
         */
        @JvmStatic
        fun computeMediaCoexistSpeechThreshold(
            adaptiveNoiseFloorRms: Float,
            mediaCoexistActive: Boolean,
            isMusicActive: Boolean,
            isHeadsetConnected: Boolean,
            aiSpeaking: Boolean,
            inPostSpeechEchoLockout: Boolean
        ): Float {
            val baseThreshold = max(adaptiveNoiseFloorRms * 1.45f, 0.045f)
            if (isHeadsetConnected || !mediaCoexistActive || !isMusicActive || aiSpeaking || inPostSpeechEchoLockout) {
                return baseThreshold
            }
            return max(max(adaptiveNoiseFloorRms * 2.15f, MEDIA_COEXIST_MUSIC_ONSET_FLOOR_RMS), baseThreshold)
        }

        fun isHardwareCallAecModeEnabled(context: Context): Boolean = runCatching {
            context.applicationContext
                .getSharedPreferences(DEV_AUDIO_PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_HARDWARE_CALL_AEC_MODE, true)
        }.getOrDefault(true)

        fun setHardwareCallAecModeEnabled(context: Context, enabled: Boolean) {
            runCatching {
                context.applicationContext
                    .getSharedPreferences(DEV_AUDIO_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_HARDWARE_CALL_AEC_MODE, enabled)
                    .apply()
            }
        }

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
            hardwareAecAttached: Boolean = true,
            hardwareCallAecMode: Boolean = false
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
            } else if (hardwareCallAecMode) {
                NativeAudioRouteProfile(
                    isHeadsetOrEarbudsConnected = false,
                    playbackUsage = AudioAttributes.USAGE_VOICE_COMMUNICATION,
                    playbackContentType = AudioAttributes.CONTENT_TYPE_SPEECH,
                    routeLabel = if (hardwareAecAttached) "SPEAKER_CALL_AEC_HW_24K" else "SPEAKER_CALL_AEC_SW_24K",
                    postSpeechEchoLockoutMs = if (hardwareAecAttached) HARDWARE_AEC_ECHO_LOCKOUT_MS else POST_SPEECH_ECHO_LOCKOUT_MS,
                    desiredAudioMode = AudioManager.MODE_IN_COMMUNICATION,
                    preferredCaptureSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION
                )
            } else {
                // Default Wave B Volume Lock: full loud stereo MODE_NORMAL + USAGE_MEDIA (CONTENT_TYPE_SPEECH)
                NativeAudioRouteProfile(
                    isHeadsetOrEarbudsConnected = false,
                    playbackUsage = AudioAttributes.USAGE_MEDIA,
                    playbackContentType = AudioAttributes.CONTENT_TYPE_SPEECH,
                    routeLabel = if (hardwareAecAttached) "SPEAKER_MEDIA_AEC_HW_24K" else "SPEAKER_MEDIA_AEC_SW_24K",
                    postSpeechEchoLockoutMs = if (hardwareAecAttached) HARDWARE_AEC_ECHO_LOCKOUT_MS else POST_SPEECH_ECHO_LOCKOUT_MS,
                    desiredAudioMode = AudioManager.MODE_NORMAL,
                    preferredCaptureSource = MediaRecorder.AudioSource.VOICE_RECOGNITION
                )
            }
        }

        /**
         * Dynamic adaptive delay-compensated echo shield:
         * - Headset/earbuds: always returns `false` so instant barge-in works unhindered.
         * - Phone loudspeaker during playback or echo tail: blocks self-echo unless uplink speech
         *   clears `max(playbackEnvelopeRms * 1.45f, adaptiveNoiseFloorRms * 2.2f, 0.09f)` with tonal structure.
         */
        fun shouldBlockSpeakerEcho(
            rms: Float,
            spectralFlatness: Float,
            playbackEnvelopeRms: Float,
            aiSpeaking: Boolean,
            inPostSpeechEchoLockout: Boolean,
            isHeadsetConnected: Boolean,
            adaptiveNoiseFloorRms: Float = 0.04f
        ): Boolean {
            if (isHeadsetConnected) return false
            if (!aiSpeaking && !inPostSpeechEchoLockout) return false
            val floorGuard = max(adaptiveNoiseFloorRms.coerceIn(0.015f, 0.35f) * 2.2f, 0.09f)
            val requiredEnvelope = max(playbackEnvelopeRms * 1.45f, floorGuard)
            val isTonalSpeech = (1f - spectralFlatness.coerceIn(0f, 1f)) >= AdaptiveBargeInDetector.MIN_TONAL_SPEECH_CONFIDENCE
            return !(rms >= requiredEnvelope && isTonalSpeech)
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
