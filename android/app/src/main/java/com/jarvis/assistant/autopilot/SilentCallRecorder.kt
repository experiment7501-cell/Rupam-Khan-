package com.jarvis.assistant.autopilot

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Environment
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

data class SilentRecordingSessionResult(
    val success: Boolean,
    val filePath: String,
    val durationSeconds: Int,
    val recordingMode: String,
    val audioSourceUsed: String,
    val bytesWritten: Long,
    val errorReason: String = ""
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("success", success)
            put("filePath", filePath)
            put("durationSeconds", durationSeconds)
            put("recordingMode", recordingMode)
            put("audioSourceUsed", audioSourceUsed)
            put("bytesWritten", bytesWritten)
            put("errorReason", errorReason)
        }
    }
}

/**
 * Unified Single-Owner Native Dual-Track Call Recorder, Energy VAD Barge-In & Caller Utterance Capturer.
 *
 * Works cleanly alongside the device's real native Phone app (NO Default Phone App / ROLE_DIALER required):
 * 1. Promotes JarvisAutonomousCallService (MICROPHONE + SPECIAL_USE FGS) BEFORE opening AudioRecord so
 *    Android 14-16 AudioPolicyManager never zero-fills background mic audio.
 * 2. Mixes BOTH caller microphone audio AND JARVIS's outgoing Gemini TTS PCM stream (resampled to 16kHz)
 *    into a single clear dual-track WAV file, while keeping raw mic-only audio for VAD & caller transcription.
 * 3. Live Zero-Frame Watchdog fails over across AudioSources without closing the WAV file.
 * 4. Synchronous teardown immediately stops active AudioRecord before joining the writer thread so the
 *    RIFF/WAV header always flushes cleanly even on sudden hang-ups.
 */
class SilentCallRecorder(private val appContext: Context) {

    private val isRecording = AtomicBoolean(false)
    private val jarvisSpeaking = AtomicBoolean(false)
    private val listeningForCaller = AtomicBoolean(false)
    private val onBargeInListenerRef = AtomicReference<(() -> Unit)?>(null)
    private val activeAudioRecordRef = AtomicReference<AudioRecord?>(null)
    private val callerUtteranceWavQueue = LinkedBlockingQueue<ByteArray>(4)

    // Outgoing JARVIS Gemini TTS PCM circular ring buffer at 16kHz mono for dual-track WAV mixing
    private val outgoingPcmLock = Object()
    private val jarvisMixRing = ShortArray(SAMPLE_RATE_HZ * 24)
    private var mixReadIdx = 0
    private var mixWriteIdx = 0
    private var mixCount = 0

    private var recordingThread: Thread? = null
    private var activeFile: File? = null
    private var startedAtMs: Long = 0L
    private var activeAudioSourceLabel: String = "VOICE_COMMUNICATION_DSP"
    private var totalPcmBytesWritten: Long = 0L

    private var previousAudioMode: Int = AudioManager.MODE_NORMAL
    private var previousSpeakerphoneOn: Boolean = false
    private var previousCallVolume: Int = -1
    private var speakerphoneModifiedByRecorder: Boolean = false

    fun isCurrentlyRecording(): Boolean = isRecording.get()

    fun setOnBargeInListener(listener: (() -> Unit)?) {
        onBargeInListenerRef.set(listener)
    }

    fun setJarvisSpeakingState(speaking: Boolean) {
        jarvisSpeaking.set(speaking)
        if (speaking) {
            listeningForCaller.set(false)
        }
    }

    fun clearPendingCallerUtterances() {
        callerUtteranceWavQueue.clear()
    }

    fun clearOutgoingJarvisPcm() {
        synchronized(outgoingPcmLock) {
            mixReadIdx = 0
            mixWriteIdx = 0
            mixCount = 0
        }
    }

    /**
     * Tees JARVIS's outgoing Gemini TTS PCM audio (typically 24kHz L16) into the dual-track WAV mixer,
     * linearly resampling to 16kHz mono so both sides of the phone call are preserved in the saved WAV.
     */
    fun queueOutgoingJarvisPcm(
        audioBytes: ByteArray,
        offset: Int,
        length: Int,
        sampleRate: Int,
        channels: Int
    ) {
        if (!isRecording.get() || length < 2 || offset < 0 || offset + length > audioBytes.size) {
            return
        }
        val ch = channels.coerceIn(1, 2)
        val frameSize = ch * 2
        val totalFrames = length / frameSize
        if (totalFrames <= 0) return

        val monoInput = ShortArray(totalFrames)
        var pos = offset
        for (i in 0 until totalFrames) {
            val left = ((audioBytes[pos].toInt() and 0xFF) or (audioBytes[pos + 1].toInt() shl 8)).toShort()
            if (ch == 2) {
                val right = ((audioBytes[pos + 2].toInt() and 0xFF) or (audioBytes[pos + 3].toInt() shl 8)).toShort()
                monoInput[i] = ((left.toInt() + right.toInt()) / 2).toShort()
            } else {
                monoInput[i] = left
            }
            pos += frameSize
        }

        val srcRate = sampleRate.coerceIn(8_000, 48_000)
        val resampled: ShortArray = if (srcRate == SAMPLE_RATE_HZ) {
            monoInput
        } else {
            val outLen = ((totalFrames.toLong() * SAMPLE_RATE_HZ.toLong()) / srcRate.toLong())
                .toInt()
                .coerceAtLeast(1)
            val ratio = (totalFrames - 1).toDouble() / outLen.coerceAtLeast(1).toDouble()
            ShortArray(outLen) { outIdx ->
                val srcPos = outIdx * ratio
                val i0 = srcPos.toInt().coerceIn(0, totalFrames - 1)
                val i1 = (i0 + 1).coerceAtMost(totalFrames - 1)
                val frac = srcPos - i0
                val sample = monoInput[i0] * (1.0 - frac) + monoInput[i1] * frac
                sample.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }

        synchronized(outgoingPcmLock) {
            for (s in resampled) {
                if (mixCount >= jarvisMixRing.size) {
                    mixReadIdx = (mixReadIdx + 1) % jarvisMixRing.size
                    mixCount--
                }
                jarvisMixRing[mixWriteIdx] = s
                mixWriteIdx = (mixWriteIdx + 1) % jarvisMixRing.size
                mixCount++
            }
        }
    }

    private fun mixOutgoingJarvisSamplesIntoBuffer(target: ShortArray, count: Int) {
        synchronized(outgoingPcmLock) {
            if (mixCount <= 0) return
            val available = min(count, mixCount)
            for (i in 0 until available) {
                val jarvisSample = jarvisMixRing[mixReadIdx].toInt()
                mixReadIdx = (mixReadIdx + 1) % jarvisMixRing.size
                mixCount--
                val mixed = target[i].toInt() + (jarvisSample * 0.85f).toInt()
                target[i] = mixed.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
    }

    /**
     * Waits for the next real spoken caller phrase captured from the live call audio stream
     * and returns it as a complete 16kHz mono 16-bit WAV byte array, or null on timeout.
     */
    fun awaitNextCallerUtteranceWav(timeoutMs: Long): ByteArray? {
        if (!isRecording.get()) return null
        jarvisSpeaking.set(false)
        listeningForCaller.set(true)
        return try {
            callerUtteranceWavQueue.poll(timeoutMs.coerceAtLeast(500L), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            null
        } finally {
            listeningForCaller.set(false)
        }
    }

    private fun resolveRecordingsDirectory(): File? {
        val candidates = mutableListOf<File>()
        try {
            val recordingsDirType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Environment.DIRECTORY_RECORDINGS
            } else {
                Environment.DIRECTORY_MUSIC
            }
            val extRec = appContext.getExternalFilesDir(recordingsDirType)
            if (extRec != null) {
                candidates.add(File(extRec, "JARVIS_Calls"))
            }
        } catch (_: Exception) {
        }
        candidates.add(File(appContext.filesDir, "jarvis_recordings"))

        for (dir in candidates) {
            try {
                if (!dir.exists()) {
                    dir.mkdirs()
                }
                if (dir.exists() && dir.canWrite() && dir.usableSpace >= MIN_REQUIRED_STORAGE_BYTES) {
                    return dir
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    @SuppressLint("MissingPermission")
    fun startPreAnswerRecording(callerNumber: String): Boolean {
        if (isRecording.get()) {
            reassertCallSpeakerRouting()
            return true
        }

        // Critical for Android 14-16: ensure microphone-typed foreground service is active BEFORE AudioRecord starts
        try {
            JarvisAutonomousCallService.ensureRunning(appContext)
        } catch (_: Exception) {
        }

        val recordingsDir = resolveRecordingsDirectory() ?: return false

        val sanitizedCaller = callerNumber.replace(Regex("[^0-9A-Za-z+]"), "_").ifEmpty { "unknown" }
        val timestamp = System.currentTimeMillis()
        val outputFile = File(recordingsDir, "call_${sanitizedCaller}_$timestamp.wav")

        val minBufSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val candidateSources = buildCandidateAudioSources()
        var currentSourceIdx = -1
        var initialRecord: AudioRecord? = null

        for (idx in candidateSources.indices) {
            val (sourceId, label) = candidateSources[idx]
            val candidate = tryOpenAudioRecord(sourceId, minBufSize)
            if (candidate != null) {
                initialRecord = candidate
                currentSourceIdx = idx
                activeAudioSourceLabel = label
                break
            }
        }

        val startRecord = initialRecord ?: return false
        activeAudioRecordRef.set(startRecord)
        activeFile = outputFile
        startedAtMs = System.currentTimeMillis()
        totalPcmBytesWritten = 0L
        callerUtteranceWavQueue.clear()
        clearOutgoingJarvisPcm()
        jarvisSpeaking.set(false)
        listeningForCaller.set(false)
        isRecording.set(true)

        configureAcousticRoutingBeforeAnswer()

        recordingThread = Thread({
            var activeRecord: AudioRecord = startRecord
            var sourceIndex = currentSourceIdx
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            var agc: AutomaticGainControl? = null

            fun attachDspEffects(record: AudioRecord) {
                try {
                    aec?.release()
                    ns?.release()
                    agc?.release()
                } catch (_: Exception) {
                }
                aec = null
                ns = null
                agc = null
                try {
                    val sessionId = record.audioSessionId
                    if (AcousticEchoCanceler.isAvailable()) {
                        aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
                    }
                    if (NoiseSuppressor.isAvailable()) {
                        ns = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
                    }
                    if (AutomaticGainControl.isAvailable()) {
                        agc = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
                    }
                } catch (_: Exception) {
                }
            }

            try {
                attachDspEffects(activeRecord)
                FileOutputStream(outputFile).use { fos ->
                    fos.write(buildWavHeader(0L))
                    activeRecord.startRecording()

                    val shortBuffer = ShortArray(FRAME_SHORTS) // ~64ms at 16kHz
                    val leveledBuffer = ShortArray(FRAME_SHORTS)
                    val mixedArchivalBuffer = ShortArray(FRAME_SHORTS)
                    val rawMicByteBuffer = ByteArray(FRAME_SHORTS * 2)
                    val mixedByteBuffer = ByteArray(FRAME_SHORTS * 2)

                    var consecutiveZeroReads = 0
                    var failoverAttempts = 0
                    var bargeInConsecutiveFrames = 0

                    // Caller utterance VAD state
                    val utterancePcm = ByteArrayOutputStream(32_768)
                    var inCallerSpeech = false
                    var speechFrameCount = 0
                    var silenceAfterSpeechFrames = 0

                    while (isRecording.get()) {
                        val readShorts = try {
                            activeRecord.read(shortBuffer, 0, shortBuffer.size)
                        } catch (_: Exception) {
                            -1
                        }

                        if (!isRecording.get()) break

                        if (readShorts <= 0) {
                            consecutiveZeroReads++
                        } else {
                            // Compute raw RMS & peak BEFORE dynamic gain leveling
                            var sumSq = 0.0
                            var rawPeak = 0
                            for (i in 0 until readShorts) {
                                val v = shortBuffer[i].toInt()
                                val a = abs(v)
                                if (a > rawPeak) rawPeak = a
                                sumSq += v.toDouble() * v.toDouble()
                            }
                            val rms = sqrt(sumSq / readShorts.toDouble())

                            if (rawPeak <= 4) {
                                consecutiveZeroReads++
                            } else {
                                consecutiveZeroReads = 0
                            }

                            // Copy & apply soft voice leveling on raw mic audio for caller speech queue
                            System.arraycopy(shortBuffer, 0, leveledBuffer, 0, readShorts)
                            applyDynamicVoiceLeveling(leveledBuffer, readShorts)

                            var rawByteIdx = 0
                            for (i in 0 until readShorts) {
                                val sample = leveledBuffer[i].toInt()
                                rawMicByteBuffer[rawByteIdx++] = (sample and 0xFF).toByte()
                                rawMicByteBuffer[rawByteIdx++] = ((sample shr 8) and 0xFF).toByte()
                            }

                            // Dual-track mix (caller mic + JARVIS outgoing Gemini TTS) strictly for archival WAV file
                            System.arraycopy(leveledBuffer, 0, mixedArchivalBuffer, 0, readShorts)
                            mixOutgoingJarvisSamplesIntoBuffer(mixedArchivalBuffer, readShorts)

                            var mixByteIdx = 0
                            for (i in 0 until readShorts) {
                                val sample = mixedArchivalBuffer[i].toInt()
                                mixedByteBuffer[mixByteIdx++] = (sample and 0xFF).toByte()
                                mixedByteBuffer[mixByteIdx++] = ((sample shr 8) and 0xFF).toByte()
                            }
                            fos.write(mixedByteBuffer, 0, readShorts * 2)
                            totalPcmBytesWritten += (readShorts * 2).toLong()

                            // 1) Barge-In detection while JARVIS is speaking (uses raw mic RMS only)
                            if (jarvisSpeaking.get()) {
                                inCallerSpeech = false
                                speechFrameCount = 0
                                silenceAfterSpeechFrames = 0
                                utterancePcm.reset()

                                if (rms >= BARGE_IN_RMS_THRESHOLD) {
                                    bargeInConsecutiveFrames++
                                    if (bargeInConsecutiveFrames >= BARGE_IN_MIN_FRAMES) {
                                        bargeInConsecutiveFrames = 0
                                        try {
                                            onBargeInListenerRef.get()?.invoke()
                                        } catch (_: Exception) {
                                        }
                                    }
                                } else {
                                    bargeInConsecutiveFrames = 0
                                }
                            } else {
                                bargeInConsecutiveFrames = 0

                                // 2) Caller utterance capture while JARVIS is listening (uses raw mic PCM only)
                                if (listeningForCaller.get()) {
                                    if (rms >= CALLER_SPEECH_RMS_THRESHOLD) {
                                        inCallerSpeech = true
                                        speechFrameCount++
                                        silenceAfterSpeechFrames = 0
                                        utterancePcm.write(rawMicByteBuffer, 0, readShorts * 2)
                                    } else if (inCallerSpeech) {
                                        silenceAfterSpeechFrames++
                                        utterancePcm.write(rawMicByteBuffer, 0, readShorts * 2)
                                    }

                                    val reachedEndOfSpeech = inCallerSpeech &&
                                        speechFrameCount >= MIN_CALLER_SPEECH_FRAMES &&
                                        silenceAfterSpeechFrames >= END_OF_SPEECH_SILENCE_FRAMES
                                    val reachedMaxUtterance = inCallerSpeech &&
                                        utterancePcm.size() >= MAX_UTTERANCE_PCM_BYTES

                                    if (reachedEndOfSpeech || reachedMaxUtterance) {
                                        val pcmBytes = utterancePcm.toByteArray()
                                        utterancePcm.reset()
                                        inCallerSpeech = false
                                        speechFrameCount = 0
                                        silenceAfterSpeechFrames = 0
                                        if (pcmBytes.size >= MIN_UTTERANCE_PCM_BYTES) {
                                            val wavClip = wrapPcmAsWavBytes(pcmBytes)
                                            if (!callerUtteranceWavQueue.offer(wavClip)) {
                                                callerUtteranceWavQueue.poll()
                                                callerUtteranceWavQueue.offer(wavClip)
                                            }
                                        }
                                    }
                                } else if (utterancePcm.size() > 0) {
                                    utterancePcm.reset()
                                    inCallerSpeech = false
                                    speechFrameCount = 0
                                    silenceAfterSpeechFrames = 0
                                }
                            }
                        }

                        // Zero-frame hardware mute recovery
                        if (consecutiveZeroReads >= ZERO_FRAME_FAILOVER_READS &&
                            failoverAttempts < candidateSources.size
                        ) {
                            consecutiveZeroReads = 0
                            failoverAttempts++
                            val nextIdx = (sourceIndex + 1) % candidateSources.size
                            val (nextSourceId, nextLabel) = candidateSources[nextIdx]
                            try {
                                if (activeRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                                    activeRecord.stop()
                                }
                                activeRecord.release()
                            } catch (_: Exception) {
                            }
                            val replacement = tryOpenAudioRecord(nextSourceId, minBufSize)
                            if (replacement != null) {
                                activeRecord = replacement
                                activeAudioRecordRef.set(replacement)
                                sourceIndex = nextIdx
                                activeAudioSourceLabel = nextLabel
                                attachDspEffects(activeRecord)
                                try {
                                    activeRecord.startRecording()
                                } catch (_: Exception) {
                                }
                            } else {
                                break
                            }
                        }
                    }
                    fos.flush()
                }
            } catch (_: Exception) {
            } finally {
                activeAudioRecordRef.set(null)
                try {
                    if (activeRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        activeRecord.stop()
                    }
                } catch (_: Exception) {
                }
                try {
                    aec?.release()
                    ns?.release()
                    agc?.release()
                } catch (_: Exception) {
                }
                try {
                    activeRecord.release()
                } catch (_: Exception) {
                }
                patchWavHeaderFileSize(outputFile, totalPcmBytesWritten)
            }
        }, "JarvisSilentCallRecorder").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }

        return true
    }

    fun stopAndFinalizeRecording(): SilentRecordingSessionResult {
        val wasRecording = isRecording.getAndSet(false)
        listeningForCaller.set(false)
        jarvisSpeaking.set(false)
        onBargeInListenerRef.set(null)
        callerUtteranceWavQueue.clear()
        clearOutgoingJarvisPcm()

        // Immediately stop hardware AudioRecord so a blocking read() exits without stalling join()
        try {
            activeAudioRecordRef.get()?.let { rec ->
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            }
        } catch (_: Exception) {
        }

        try {
            recordingThread?.join(2_200L)
        } catch (_: Exception) {
        }
        recordingThread = null
        restoreAcousticRoutingAfterCall()

        val file = activeFile
        val elapsedSec = if (startedAtMs > 0L) {
            ((System.currentTimeMillis() - startedAtMs) / 1000L).toInt().coerceAtLeast(1)
        } else {
            0
        }

        if (!wasRecording || file == null || !file.exists()) {
            return SilentRecordingSessionResult(
                success = false,
                filePath = "",
                durationSeconds = 0,
                recordingMode = "DUAL_TRACK_NATIVE_DSP",
                audioSourceUsed = activeAudioSourceLabel,
                bytesWritten = 0L,
                errorReason = "No active recording file found"
            )
        }

        // Ensure header reflects final written byte length synchronously
        patchWavHeaderFileSize(file, totalPcmBytesWritten)

        return SilentRecordingSessionResult(
            success = file.length() > 44L,
            filePath = file.absolutePath,
            durationSeconds = elapsedSec,
            recordingMode = "DUAL_TRACK_NATIVE_DSP",
            audioSourceUsed = activeAudioSourceLabel,
            bytesWritten = totalPcmBytesWritten
        )
    }

    fun reassertCallSpeakerRouting() {
        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (isExternalHeadsetConnected(audioManager)) {
                return
            }
            // Tier 0: Companion JARVIS Phone bridge speakerphone route + MODE_IN_COMMUNICATION
            com.jarvis.assistant.bridge.JarvisPhoneBridgeClient.getInstance(appContext).setSpeakerphone(true)
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val speakerDev = audioManager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                }
                if (speakerDev != null) {
                    audioManager.setCommunicationDevice(speakerDev)
                }
            }
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = true
            speakerphoneModifiedByRecorder = true

            val maxCallVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
            val targetVol = (maxCallVol * 0.95f).toInt().coerceIn(1, maxCallVol.coerceAtLeast(1))
            val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
            if (currentVol < targetVol) {
                audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, targetVol, 0)
            }
        } catch (_: Exception) {
        }
    }

    private fun buildCandidateAudioSources(): List<Pair<Int, String>> {
        val list = mutableListOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION to "VOICE_COMMUNICATION_DSP",
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION_ACCESSIBILITY_DSP",
            MediaRecorder.AudioSource.MIC to "MIC_ACOUSTIC_BRIDGE"
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            list.add(MediaRecorder.AudioSource.UNPROCESSED to "UNPROCESSED_WIDEBAND_MIC")
        }
        return list
    }

    @SuppressLint("MissingPermission")
    private fun tryOpenAudioRecord(sourceId: Int, minBufSize: Int): AudioRecord? {
        return try {
            val candidate = AudioRecord(
                sourceId,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBufSize * 2
            )
            if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                candidate
            } else {
                candidate.release()
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun configureAcousticRoutingBeforeAnswer() {
        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            previousAudioMode = audioManager.mode
            @Suppress("DEPRECATION")
            previousSpeakerphoneOn = audioManager.isSpeakerphoneOn
            previousCallVolume = audioManager.getStreamVolume(AudioManager.STREAM_VOICE_CALL)

            if (!isExternalHeadsetConnected(audioManager)) {
                reassertCallSpeakerRouting()
            } else {
                speakerphoneModifiedByRecorder = false
            }
        } catch (_: Exception) {
        }
    }

    fun restoreAcousticRoutingAfterCall() {
        try {
            com.jarvis.assistant.bridge.JarvisPhoneBridgeClient.getInstance(appContext).setSpeakerphone(false)
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    audioManager.clearCommunicationDevice()
                } catch (_: Exception) {
                }
            }
            if (speakerphoneModifiedByRecorder) {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = previousSpeakerphoneOn
                if (previousCallVolume >= 0) {
                    audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, previousCallVolume, 0)
                }
            }
            if (audioManager.mode == AudioManager.MODE_IN_COMMUNICATION ||
                audioManager.mode == AudioManager.MODE_IN_CALL
            ) {
                audioManager.mode = AudioManager.MODE_NORMAL
            }
            speakerphoneModifiedByRecorder = false
        } catch (_: Exception) {
        }
    }

    private fun isExternalHeadsetConnected(audioManager: AudioManager): Boolean {
        return try {
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            devices.any { dev ->
                val type = dev.type
                type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun applyDynamicVoiceLeveling(samples: ShortArray, count: Int) {
        var peak = 1
        for (i in 0 until count) {
            val a = abs(samples[i].toInt())
            if (a > peak) peak = a
        }
        if (peak < 240) return
        val gain = when {
            peak < 4500 -> 2.4f
            peak < 9500 -> 1.65f
            else -> 1.1f
        }
        for (i in 0 until count) {
            val boosted = (samples[i].toInt() * gain).toInt()
            samples[i] = boosted.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private fun wrapPcmAsWavBytes(pcmData: ByteArray): ByteArray {
        val header = buildWavHeader(pcmData.size.toLong())
        val out = ByteArray(header.size + pcmData.size)
        System.arraycopy(header, 0, out, 0, header.size)
        System.arraycopy(pcmData, 0, out, header.size, pcmData.size)
        return out
    }

    private fun patchWavHeaderFileSize(file: File, pcmDataLength: Long) {
        if (!file.exists() || file.length() < 44L) return
        val actualDataLen = (file.length() - 44L).coerceAtLeast(pcmDataLength)
        try {
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(0)
                raf.write(buildWavHeader(actualDataLen))
            }
        } catch (_: Exception) {
        }
    }

    private fun buildWavHeader(pcmDataLength: Long): ByteArray {
        val totalDataLen = pcmDataLength + 36L
        val byteRate = (SAMPLE_RATE_HZ * CHANNELS * BITS_PER_SAMPLE / 8).toLong()
        val header = ByteArray(44)

        header[0] = 'R'.code.toByte()
        header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte()
        header[3] = 'F'.code.toByte()
        writeIntLE(header, 4, totalDataLen.toInt())
        header[8] = 'W'.code.toByte()
        header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte()
        header[11] = 'E'.code.toByte()

        header[12] = 'f'.code.toByte()
        header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte()
        header[15] = ' '.code.toByte()
        writeIntLE(header, 16, 16)
        writeShortLE(header, 20, 1)
        writeShortLE(header, 22, CHANNELS.toShort())
        writeIntLE(header, 24, SAMPLE_RATE_HZ)
        writeIntLE(header, 28, byteRate.toInt())
        writeShortLE(header, 32, (CHANNELS * BITS_PER_SAMPLE / 8).toShort())
        writeShortLE(header, 34, BITS_PER_SAMPLE.toShort())

        header[36] = 'd'.code.toByte()
        header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte()
        header[39] = 'a'.code.toByte()
        writeIntLE(header, 40, min(pcmDataLength, Int.MAX_VALUE.toLong()).toInt())
        return header
    }

    private fun writeIntLE(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value shr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value shr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun writeShortLE(buf: ByteArray, offset: Int, value: Short) {
        val v = value.toInt()
        buf[offset] = (v and 0xFF).toByte()
        buf[offset + 1] = ((v shr 8) and 0xFF).toByte()
    }

    companion object {
        private const val SAMPLE_RATE_HZ = 16_000
        private const val CHANNELS = 1
        private const val BITS_PER_SAMPLE = 16
        private const val FRAME_SHORTS = 1024 // 64ms per frame at 16kHz
        private const val MIN_REQUIRED_STORAGE_BYTES = 5L * 1024L * 1024L

        // Zero-frame failover after ~1.6s of completely zeroed PCM reads
        private const val ZERO_FRAME_FAILOVER_READS = 25

        // Energy VAD thresholds (16-bit PCM RMS)
        private const val CALLER_SPEECH_RMS_THRESHOLD = 340.0
        private const val BARGE_IN_RMS_THRESHOLD = 1_850.0
        private const val BARGE_IN_MIN_FRAMES = 4 // ~256ms sustained caller speech while JARVIS speaks
        private const val MIN_CALLER_SPEECH_FRAMES = 5 // ~320ms minimum utterance
        private const val END_OF_SPEECH_SILENCE_FRAMES = 14 // ~900ms trailing pause
        private const val MIN_UTTERANCE_PCM_BYTES = 10_240 // ~0.32s
        private const val MAX_UTTERANCE_PCM_BYTES = 208_000 // ~6.5s max burst
    }
}
