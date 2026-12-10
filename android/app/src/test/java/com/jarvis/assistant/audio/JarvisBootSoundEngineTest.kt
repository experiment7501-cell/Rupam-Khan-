package com.jarvis.assistant.audio

import com.jarvis.assistant.ui.components.BootIntroPhase
import com.jarvis.assistant.ui.components.BootIntroSessionGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class JarvisBootSoundEngineTest {

    @Test
    fun synthesizeLaunchIntroStereoPcm_producesCleanStereoNonClippingBuffer() {
        val pcm = JarvisBootSoundEngine.synthesizeLaunchIntroStereoPcm()

        // Expected length: 44.1 kHz * 2.20s * 2 channels (interleaved stereo)
        val expectedSamples = (44_100 * 2.20).toInt() * 2
        assertEquals(expectedSamples, pcm.size)

        // Verify non-silent audio energy across all 3 beats (mallet thock, Cmaj9 bed, marimba chime)
        var peakAbs = 0
        var sumSquares = 0.0
        for (sample in pcm) {
            val a = abs(sample.toInt())
            if (a > peakAbs) peakAbs = a
            sumSquares += sample.toDouble() * sample.toDouble()
        }
        assertTrue("Expected audible peak energy in boot intro PCM, got $peakAbs", peakAbs in 2_000..32_767)
        val rms = kotlin.math.sqrt(sumSquares / pcm.size)
        assertTrue("Expected warm non-zero studio RMS level, got $rms", rms > 150.0)

        // Verify click-free fade-out at the very end of the buffer (tail approaches zero)
        val tailPeak = pcm.takeLast(88).maxOf { abs(it.toInt()) }
        assertTrue("Expected click-free zero-crossing tail, got $tailPeak", tailPeak < 64)
    }

    @Test
    fun bootIntroSessionGuard_playsStrictlyOncePerColdLaunch() {
        BootIntroSessionGuard.resetForTesting()
        assertFalse(BootIntroSessionGuard.hasCompletedColdBootIntro)

        BootIntroSessionGuard.markCompleted()
        assertTrue(BootIntroSessionGuard.hasCompletedColdBootIntro)

        // Secondary UI visibility contract
        assertFalse(BootIntroPhase.BOOT.isSecondaryUiVisible)
        assertFalse(BootIntroPhase.LOCK.isSecondaryUiVisible)
        assertTrue(BootIntroPhase.READY.isSecondaryUiVisible)
        assertTrue(BootIntroPhase.DONE.isSecondaryUiVisible)

        // Verify reopen after backgrounding resets guard and increments launchToken (except on rotation)
        val initialToken = BootIntroSessionGuard.launchToken
        BootIntroSessionGuard.onActivityStopped(isConfigurationChange = false)
        BootIntroSessionGuard.onActivityStarted()
        assertFalse(BootIntroSessionGuard.hasCompletedColdBootIntro)
        assertEquals(initialToken + 1, BootIntroSessionGuard.launchToken)

        BootIntroSessionGuard.markCompleted()
        BootIntroSessionGuard.onActivityStopped(isConfigurationChange = true)
        BootIntroSessionGuard.onActivityStarted()
        assertTrue(BootIntroSessionGuard.hasCompletedColdBootIntro)

        BootIntroSessionGuard.resetForTesting()
    }
}
