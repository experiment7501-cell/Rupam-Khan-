package com.jarvis.assistant.phase3

import com.jarvis.assistant.calling.recorder.DualTrackCallRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DualTrackCallRecorderTest {

    @Test
    fun resampler_downsamples24kTo16kProportionallyAndClampsMixOverflow() {
        // 480 samples at 24kHz (20ms) -> 320 samples at 16kHz (20ms)
        val pcm24k = ByteArray(480 * 2)
        for (i in 0 until 480) {
            val val16 = ((i * 50) % 10_000).toShort()
            pcm24k[i * 2] = (val16.toInt() and 0xFF).toByte()
            pcm24k[i * 2 + 1] = ((val16.toInt() shr 8) and 0xFF).toByte()
        }
        val resampled = DualTrackCallRecorder.resample24kTo16k(pcm24k)
        assertEquals(320, resampled.size)

        // Saturated mixing prevents Int16 wrap-around click
        val trackA = ShortArray(4) { 28_000 }
        val trackB = ShortArray(4) { 25_000 }
        val out = ShortArray(4)
        DualTrackCallRecorder.mixFrames(
            trackA = trackA,
            trackB = trackB,
            sampleCount = 4,
            callerGainScale = 1.0f,
            assistantGainScale = 1.0f,
            out = out
        )
        assertTrue(out.all { it == Short.MAX_VALUE })

        // Track A attenuated to 10% during AI playback window
        DualTrackCallRecorder.mixFrames(
            trackA = ShortArray(4) { 10_000 },
            trackB = ShortArray(4) { 5_000 },
            sampleCount = 4,
            callerGainScale = DualTrackCallRecorder.ATTENUATED_CALLER_GAIN,
            assistantGainScale = 1.0f,
            out = out
        )
        assertEquals(6_000.toShort(), out[0])
    }

    @Test
    fun wavRecorder_writesValidRiffHeaderAndFlagsLowCallerMicLevel() {
        val tempWav = File.createTempFile("jarvis_dual_track_test_", ".wav")
        try {
            val recorder = DualTrackCallRecorder()
            assertTrue(recorder.start(tempWav))

            // Enqueue 4800 24kHz assistant samples (~200ms -> ~3200 16kHz samples)
            val assistant24k = ByteArray(4800 * 2)
            for (i in 0 until 4800) {
                val sample = 6_000
                assistant24k[i * 2] = (sample and 0xFF).toByte()
                assistant24k[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
            }
            recorder.enqueueAssistantPcm24k(assistant24k)

            // Write quiet/muted caller frames during listening window
            val mutedCaller = ShortArray(320) { 0 }
            repeat(10) {
                recorder.writeMixedFrame(mutedCaller, 320, isAiPlaybackWindow = false)
            }

            val res = recorder.stopAndFinalize()
            assertTrue(res.success)
            assertEquals(320 * 10 * 2L, res.bytesWritten)
            assertTrue(tempWav.length() == 44L + res.bytesWritten)

            val bytes = tempWav.readBytes()
            assertEquals('R'.code.toByte(), bytes[0])
            assertEquals('I'.code.toByte(), bytes[1])
            assertEquals('F'.code.toByte(), bytes[2])
            assertEquals('F'.code.toByte(), bytes[3])
            assertEquals('W'.code.toByte(), bytes[8])
            assertEquals('A'.code.toByte(), bytes[9])
            assertEquals('V'.code.toByte(), bytes[10])
            assertEquals('E'.code.toByte(), bytes[11])

            // Verify RMS integrity diagnostic detects muted caller on multi-second call
            val diag = DualTrackCallRecorder.evaluateIntegrityDiagnostics(
                callerRmsDb = -90.0,
                assistantRmsDb = -18.0,
                bytesWritten = res.bytesWritten,
                durationSec = 5
            )
            assertEquals(DualTrackCallRecorder.BADGE_LOW_CALLER_MIC, diag.diagnosticsBadge)
        } finally {
            tempWav.delete()
        }
    }
}
