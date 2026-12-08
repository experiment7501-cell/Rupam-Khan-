package com.jarvis.assistant.calling.recorder

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sqrt

data class RecordingDiagnostics(
    val callerRmsDb: Double,
    val assistantRmsDb: Double,
    val diagnosticsBadge: String,
    val isHealthy: Boolean
)

data class DualTrackRecordingResult(
    val success: Boolean,
    val filePath: String,
    val durationSeconds: Int,
    val bytesWritten: Long,
    val callerRmsDb: Double,
    val assistantRmsDb: Double,
    val diagnosticsBadge: String,
    val recordingMode: String = "DUAL_TRACK_16K_WAV",
    val errorReason: String = ""
)

/**
 * Single-Pipeline Dual-Track PCM Call Recorder (`16kHz`, 16-bit mono uncompressed WAV).
 *
 * - Track A (Caller): fed cleanly by `NativeCallAudioEngine` (zero competing `AudioRecord`!).
 *   Captured at `100%` during the listening window and attenuated to `10%` (`0.10f`) during AI
 *   playback/cooldown to prevent echo bleed in the recording.
 * - Track B (JARVIS AI): Gemini Live `24kHz` PCM linearly resampled to `16kHz` right at
 *   playback enqueue time and mixed using saturated 16-bit summing (`clampInt16(a + b)`).
 * - Buffered disk writes + periodic flush + atomic RIFF header finalization on hangup or takeover.
 * - Computes caller & assistant RMS dB levels to surface `"Low Caller Mic Level"` when muted.
 */
class DualTrackCallRecorder {

    private val lock = Any()
    private val recording = AtomicBoolean(false)

    private val assistantRing = ShortArray(SAMPLE_RATE_HZ * 20)
    private var ringReadIdx = 0
    private var ringWriteIdx = 0
    private var ringCount = 0

    private var outputFile: File? = null
    private var bufferedOut: BufferedOutputStream? = null
    private var startedAtMs: Long = 0L
    private var totalPcmBytesWritten: Long = 0L
    private var framesSinceFlush: Int = 0

    private var callerSqSum: Double = 0.0
    private var callerSampleCount: Long = 0L
    private var assistantSqSum: Double = 0.0
    private var assistantSampleCount: Long = 0L

    fun isRecording(): Boolean = recording.get()

    fun start(targetWavFile: File): Boolean {
        synchronized(lock) {
            if (recording.get()) return true
            return try {
                targetWavFile.parentFile?.mkdirs()
                val bos = BufferedOutputStream(FileOutputStream(targetWavFile), 16_384)
                bos.write(buildWavHeader(0L, SAMPLE_RATE_HZ))
                bos.flush()

                outputFile = targetWavFile
                bufferedOut = bos
                startedAtMs = System.currentTimeMillis()
                totalPcmBytesWritten = 0L
                framesSinceFlush = 0
                ringReadIdx = 0
                ringWriteIdx = 0
                ringCount = 0
                callerSqSum = 0.0
                callerSampleCount = 0L
                assistantSqSum = 0.0
                assistantSampleCount = 0L
                recording.set(true)
                true
            } catch (_: Exception) {
                runCatching { bufferedOut?.close() }
                bufferedOut = null
                outputFile = null
                recording.set(false)
                false
            }
        }
    }

    /**
     * Enqueues JARVIS's outgoing `24kHz` PCM16LE audio into Track B, linearly resampling to `16kHz`
     * at playback enqueue time so both sides stay sample-synchronized.
     */
    fun enqueueAssistantPcm24k(pcm24kBytes: ByteArray) {
        if (!recording.get() || pcm24kBytes.size < 2) return
        val resampled16k = resample24kTo16k(pcm24kBytes)
        if (resampled16k.isEmpty()) return

        synchronized(lock) {
            if (!recording.get()) return
            for (s in resampled16k) {
                val d = s.toDouble()
                assistantSqSum += d * d
                assistantSampleCount++
                if (ringCount >= assistantRing.size) {
                    ringReadIdx = (ringReadIdx + 1) % assistantRing.size
                    ringCount--
                }
                assistantRing[ringWriteIdx] = s
                ringWriteIdx = (ringWriteIdx + 1) % assistantRing.size
                ringCount++
            }
        }
    }

    fun clearAssistantQueue() {
        synchronized(lock) {
            ringReadIdx = 0
            ringWriteIdx = 0
            ringCount = 0
        }
    }

    /**
     * Appends one captured Track A frame, mixing any available Track B samples into the WAV stream.
     * During echo suppression (`isAiPlaybackWindow = true`), Track A is attenuated to `10%` (`0.10f`).
     */
    fun writeMixedFrame(
        callerShorts: ShortArray,
        sampleCount: Int,
        isAiPlaybackWindow: Boolean
    ) {
        if (!recording.get() || sampleCount <= 0) return
        val count = sampleCount.coerceAtMost(callerShorts.size)
        val trackBSlice = ShortArray(count)
        val mixedOut = ShortArray(count)
        val byteBuf = ByteArray(count * 2)

        synchronized(lock) {
            if (!recording.get()) return
            val bos = bufferedOut ?: return

            for (i in 0 until count) {
                val c = callerShorts[i]
                if (!isAiPlaybackWindow) {
                    val cd = c.toDouble()
                    callerSqSum += cd * cd
                    callerSampleCount++
                }
                trackBSlice[i] = if (ringCount > 0) {
                    val b = assistantRing[ringReadIdx]
                    ringReadIdx = (ringReadIdx + 1) % assistantRing.size
                    ringCount--
                    b
                } else {
                    0
                }
            }

            val callerGain = if (isAiPlaybackWindow) ATTENUATED_CALLER_GAIN else FULL_CALLER_GAIN
            mixFrames(
                trackA = callerShorts,
                trackB = trackBSlice,
                sampleCount = count,
                callerGainScale = callerGain,
                assistantGainScale = 1.0f,
                out = mixedOut
            )

            for (i in 0 until count) {
                val s = mixedOut[i].toInt()
                val p = i * 2
                byteBuf[p] = (s and 0xFF).toByte()
                byteBuf[p + 1] = ((s shr 8) and 0xFF).toByte()
            }

            try {
                bos.write(byteBuf, 0, byteBuf.size)
                totalPcmBytesWritten += byteBuf.size.toLong()
                framesSinceFlush++
                if (framesSinceFlush >= FLUSH_EVERY_FRAMES) {
                    framesSinceFlush = 0
                    bos.flush()
                }
            } catch (_: Exception) {
            }
        }
    }

    fun stopAndFinalize(): DualTrackRecordingResult {
        synchronized(lock) {
            val wasActive = recording.getAndSet(false)
            val file = outputFile
            val bos = bufferedOut
            bufferedOut = null
            outputFile = null

            try {
                bos?.flush()
                bos?.close()
            } catch (_: Exception) {
            }

            val elapsedSec = if (startedAtMs > 0L) {
                ((System.currentTimeMillis() - startedAtMs) / 1000L).toInt().coerceAtLeast(1)
            } else {
                0
            }

            if (file != null && file.exists()) {
                patchWavHeaderFileSize(file, totalPcmBytesWritten, SAMPLE_RATE_HZ)
            }

            val callerDb = computeRmsDb(callerSqSum, callerSampleCount)
            val assistantDb = computeRmsDb(assistantSqSum, assistantSampleCount)
            val diag = evaluateIntegrityDiagnostics(
                callerRmsDb = callerDb,
                assistantRmsDb = assistantDb,
                bytesWritten = totalPcmBytesWritten,
                durationSec = elapsedSec
            )

            if (!wasActive || file == null || !file.exists() || totalPcmBytesWritten <= 0L) {
                return DualTrackRecordingResult(
                    success = false,
                    filePath = file?.absolutePath ?: "",
                    durationSeconds = elapsedSec,
                    bytesWritten = totalPcmBytesWritten,
                    callerRmsDb = diag.callerRmsDb,
                    assistantRmsDb = diag.assistantRmsDb,
                    diagnosticsBadge = diag.diagnosticsBadge,
                    errorReason = if (totalPcmBytesWritten <= 0L) "No PCM frames written" else "Recorder not active"
                )
            }

            return DualTrackRecordingResult(
                success = file.length() > 44L,
                filePath = file.absolutePath,
                durationSeconds = elapsedSec,
                bytesWritten = totalPcmBytesWritten,
                callerRmsDb = diag.callerRmsDb,
                assistantRmsDb = diag.assistantRmsDb,
                diagnosticsBadge = diag.diagnosticsBadge
            )
        }
    }

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val ASSISTANT_INPUT_RATE_HZ = 24_000
        const val CHANNELS = 1
        const val BITS_PER_SAMPLE = 16
        const val FULL_CALLER_GAIN = 1.0f
        const val ATTENUATED_CALLER_GAIN = 0.10f
        const val LOW_CALLER_RMS_THRESHOLD_DB = -52.0
        const val BADGE_LOW_CALLER_MIC = "Low Caller Mic Level"
        const val BADGE_EMPTY_RECORDING = "Audio Capture Incomplete"
        private const val FLUSH_EVERY_FRAMES = 25

        fun clampInt16(sample: Int): Short {
            return sample.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }

        fun resample24kTo16k(pcm24kBytes: ByteArray): ShortArray {
            val srcFrames = pcm24kBytes.size / 2
            if (srcFrames <= 0) return ShortArray(0)
            val src = ShortArray(srcFrames)
            for (i in 0 until srcFrames) {
                val p = i * 2
                src[i] = ((pcm24kBytes[p].toInt() and 0xFF) or (pcm24kBytes[p + 1].toInt() shl 8)).toShort()
            }
            if (srcFrames == 1) return src
            val outLen = ((srcFrames.toLong() * SAMPLE_RATE_HZ.toLong()) / ASSISTANT_INPUT_RATE_HZ.toLong())
                .toInt()
                .coerceAtLeast(1)
            val ratio = (srcFrames - 1).toDouble() / (outLen - 1).coerceAtLeast(1).toDouble()
            return ShortArray(outLen) { outIdx ->
                val pos = outIdx * ratio
                val i0 = pos.toInt().coerceIn(0, srcFrames - 1)
                val i1 = (i0 + 1).coerceAtMost(srcFrames - 1)
                val frac = pos - i0
                val interpolated = src[i0] * (1.0 - frac) + src[i1] * frac
                clampInt16(interpolated.toInt())
            }
        }

        fun mixFrames(
            trackA: ShortArray,
            trackB: ShortArray,
            sampleCount: Int,
            callerGainScale: Float,
            assistantGainScale: Float,
            out: ShortArray
        ) {
            val count = minOf(sampleCount, trackA.size, trackB.size, out.size)
            for (i in 0 until count) {
                val a = (trackA[i].toInt() * callerGainScale).toInt()
                val b = (trackB[i].toInt() * assistantGainScale).toInt()
                out[i] = clampInt16(a + b)
            }
        }

        fun computeRmsDb(sumSq: Double, sampleCount: Long): Double {
            if (sampleCount <= 0L || sumSq <= 0.0) return -96.0
            val rms = sqrt(sumSq / sampleCount.toDouble())
            if (rms <= 1e-6) return -96.0
            return (20.0 * log10(rms / 32768.0)).coerceIn(-96.0, 0.0)
        }

        fun evaluateIntegrityDiagnostics(
            callerRmsDb: Double,
            assistantRmsDb: Double,
            bytesWritten: Long,
            durationSec: Int
        ): RecordingDiagnostics {
            val badge = when {
                bytesWritten <= 44L -> BADGE_EMPTY_RECORDING
                durationSec >= 2 && callerRmsDb < LOW_CALLER_RMS_THRESHOLD_DB -> BADGE_LOW_CALLER_MIC
                else -> ""
            }
            return RecordingDiagnostics(
                callerRmsDb = callerRmsDb,
                assistantRmsDb = assistantRmsDb,
                diagnosticsBadge = badge,
                isHealthy = badge.isEmpty()
            )
        }

        fun buildWavHeader(pcmDataLength: Long, sampleRate: Int = SAMPLE_RATE_HZ): ByteArray {
            val totalDataLen = pcmDataLength + 36L
            val byteRate = (sampleRate * CHANNELS * BITS_PER_SAMPLE / 8).toLong()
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
            writeIntLE(header, 24, sampleRate)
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

        fun patchWavHeaderFileSize(file: File, pcmDataLength: Long, sampleRate: Int = SAMPLE_RATE_HZ) {
            if (!file.exists() || file.length() < 44L) return
            val actualDataLen = (file.length() - 44L).coerceAtLeast(pcmDataLength)
            try {
                RandomAccessFile(file, "rw").use { raf ->
                    raf.seek(0)
                    raf.write(buildWavHeader(actualDataLen, sampleRate))
                }
            } catch (_: Exception) {
            }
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
    }
}
