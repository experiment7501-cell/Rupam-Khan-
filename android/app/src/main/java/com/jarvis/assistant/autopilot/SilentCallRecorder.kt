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
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.min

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
 * 100% Standalone Native Pre-Answer Silent Call Recorder (Zero third-party helper apps).
 *
 * Architectural Guarantees:
 * 1. NEVER clicks or triggers the stock OEM dialer record button, completely eliminating any
 *    "This call is now being recorded" announcement to the caller.
 * 2. Initializes internal AudioRecord capture ~450ms BEFORE programmatic call pickup so microphone
 *    and hardware DSP buffers are locked cleanly before Telecom audio transitions to MODE_IN_CALL.
 * 3. Uses an automatic native AudioSource fallback chain:
 *    VOICE_RECOGNITION (preferred when AccessibilityService is active on Android 10–16)
 *    -> VOICE_COMMUNICATION -> MIC.
 * 4. Attaches hardware AcousticEchoCanceler (AEC), NoiseSuppressor (NS), and AutomaticGainControl (AGC)
 *    plus software dynamic range boost to capture both near-end assistant TTS and far-end caller speech.
 */
class SilentCallRecorder(private val appContext: Context) {

    private val isRecording = AtomicBoolean(false)
    private var recordingThread: Thread? = null
    private var activeFile: File? = null
    private var startedAtMs: Long = 0L
    private var activeAudioSourceLabel: String = "VOICE_RECOGNITION"
    private var totalPcmBytesWritten: Long = 0L

    private var previousAudioMode: Int = AudioManager.MODE_NORMAL
    private var previousSpeakerphoneOn: Boolean = false
    private varpreviousCallVolume: Int = -1
    private var speakerphoneModifiedByRecorder: Boolean = false

    fun isCurrentlyRecording(): Boolean = isRecording.get()

    @SuppressLint("MissingPermission")
    fun startPreAnswerRecording(callerNumber: String): Boolean {
        if (isRecording.get()) return true

        val recordingsDir = File(appContext.filesDir, "jarvis_recordings")
        if (!recordingsDir.exists()) {
            recordingsDir.mkdirs()
        }

        // Edge-Case Guard: Verify at least 50 MB of free internal storage before recording
        if (recordingsDir.usableSpace < MIN_REQUIRED_STORAGE_BYTES) {
            return false
        }

        val sanitizedCaller = callerNumber.replace(Regex("[^0-9A-Za-z+]"), "_").ifEmpty { "unknown" }
        val timestamp = System.currentTimeMillis()
        val outputFile = File(recordingsDir, "call_${sanitizedCaller}_$timestamp.wav")

        val minBufSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val candidateSources = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION_ACCESSIBILITY_DSP",
            MediaRecorder.AudioSource.VOICE_COMMUNICATION to "VOICE_COMMUNICATION_DSP",
            MediaRecorder.AudioSource.MIC to "MIC_ACOUSTIC_BRIDGE"
        )

        var initializedRecord: AudioRecord? = null
        var chosenLabel = "VOICE_RECOGNITION_ACCESSIBILITY_DSP"

        for ((sourceId, label) in candidateSources) {
            try {
                val candidate = AudioRecord(
                    sourceId,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBufSize * 2
                )
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    initializedRecord = candidate
                    chosenLabel = label
                    break
                } else {
                    candidate.release()
                }
            } catch (_: Exception) {
            }
        }

        val audioRecord = initializedRecord ?: return false
        activeAudioSourceLabel = chosenLabel
        activeFile = outputFile
        startedAtMs = System.currentTimeMillis()
        totalPcmBytesWritten = 0L
        isRecording.set(true)

        configureAcousticRoutingBeforeAnswer()

        recordingThread = Thread({
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            var agc: AutomaticGainControl? = null

            try {
                val sessionId = audioRecord.audioSessionId
                if (AcousticEchoCanceler.isAvailable()) {
                    aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
                }
                if (NoiseSuppressor.isAvailable()) {
                    ns = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
                }
                if (AutomaticGainControl.isAvailable()) {
                    agc = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
                }

                FileOutputStream(outputFile).use { fos ->
                    // Write placeholder 44-byte RIFF/WAVE header (updated with exact size on stop)
                    fos.write(buildWavHeader(0L))

                    audioRecord.startRecording()
                    val shortBuffer = ShortArray(2048)
                    val byteBuffer = ByteArray(shortBuffer.size * 2)

                    while (isRecording.get()) {
                        val readShorts = audioRecord.read(shortBuffer, 0, shortBuffer.size)
                        if (readShorts > 0) {
                            applyDynamicVoiceLeveling(shortBuffer, readShorts)
                            var byteIdx = 0
                            for (i in 0 until readShorts) {
                                val sample = shortBuffer[i].toInt()
                                byteBuffer[byteIdx++] = (sample and 0xFF).toByte()
                                byteBuffer[byteIdx++] = ((sample shr 8) and 0xFF).toByte()
                            }
                            fos.write(byteBuffer, 0, readShorts * 2)
                            totalPcmBytesWritten += (readShorts * 2).toLong()
                        }
                    }
                    fos.flush()
                }
            } catch (_: Exception) {
            } finally {
                try {
                    if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        audioRecord.stop()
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
                    audioRecord.release()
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
        try {
            recordingThread?.join(1800L)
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
                recordingMode = "STANDALONE_NATIVE_DSP",
                audioSourceUsed = activeAudioSourceLabel,
                bytesWritten = 0L,
                errorReason = "No active recording file found"
            )
        }

        return SilentRecordingSessionResult(
            success = file.length() > 44L,
            filePath = file.absolutePath,
            durationSeconds = elapsedSec,
            recordingMode = "STANDALONE_NATIVE_DSP",
            audioSourceUsed = activeAudioSourceLabel,
            bytesWritten = totalPcmBytesWritten
        )
    }

    /**
     * Calibrates speakerphone and in-call volume for clear two-way acoustic coupling when no
     * Bluetooth or wired headset is connected.
     */
    private fun configureAcousticRoutingBeforeAnswer() {
        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            previousAudioMode = audioManager.mode
            @Suppress("DEPRECATION")
            previousSpeakerphoneOn = audioManager.isSpeakerphoneOn
            varpreviousCallVolume = audioManager.getStreamVolume(AudioManager.STREAM_VOICE_CALL)

            if (!isExternalHeadsetConnected(audioManager)) {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = true
                speakerphoneModifiedByRecorder = true

                val maxCallVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
                val targetVol = (maxCallVol * 0.78f).toInt().coerceAtLeast(1)
                audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, targetVol, 0)
            } else {
                speakerphoneModifiedByRecorder = false
            }
        } catch (_: Exception) {
        }
    }

    private fun restoreAcousticRoutingAfterCall() {
        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (speakerphoneModifiedByRecorder) {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = previousSpeakerphoneOn
                if (varpreviousCallVolume >= 0) {
                    audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, varpreviousCallVolume, 0)
                }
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

    /**
     * Soft knee dynamic range boost so quiet far-end caller voice is clearly audible on playback
     * while preventing clipping on loud near-end TTS audio.
     */
    private fun applyDynamicVoiceLeveling(samples: ShortArray, count: Int) {
        var peak = 1
        for (i in 0 until count) {
            val a = abs(samples[i].toInt())
            if (a > peak) peak = a
        }
        if (peak < 280) return // Silence floor; avoid amplifying background hiss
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

    private fun patchWavHeaderFileSize(file: File, pcmDataLength: Long) {
        if (!file.exists() || file.length() < 44L) return
        try {
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(0)
                raf.write(buildWavHeader(pcmDataLength))
            }
        } catch (_: Exception) {
        }
    }

    private fun buildWavHeader(pcmDataLength: Long): ByteArray {
        val totalDataLen = pcmDataLength + 36L
        val byteRate = (SAMPLE_RATE_HZ * CHANNELS * BITS_PER_SAMPLE / 8).toLong()
        val header = ByteArray(44)

        // RIFF/WAVE magic
        header[0] = 'R'.code.toByte()
        header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte()
        header[3] = 'F'.code.toByte()
        writeIntLE(header, 4, totalDataLen.toInt())
        header[8] = 'W'.code.toByte()
        header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte()
        header[11] = 'E'.code.toByte()

        // fmt subchunk
        header[12] = 'f'.code.toByte()
        header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte()
        header[15] = ' '.code.toByte()
        writeIntLE(header, 16, 16) // PCM chunk size
        writeShortLE(header, 20, 1) // AudioFormat = 1 (PCM)
        writeShortLE(header, 22, CHANNELS.toShort())
        writeIntLE(header, 24, SAMPLE_RATE_HZ)
        writeIntLE(header, 28, byteRate.toInt())
        writeShortLE(header, 32, (CHANNELS * BITS_PER_SAMPLE / 8).toShort())
        writeShortLE(header, 34, BITS_PER_SAMPLE.toShort())

        // data subchunk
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
        private const val MIN_REQUIRED_STORAGE_BYTES = 50L * 1024L * 1024L // 50 MB guard
    }
}
