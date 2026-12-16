package com.jarvis.assistant.ui.theme

import com.jarvis.assistant.automation.NativeDeviceController
import com.jarvis.assistant.data.DevicePermissionsHealth
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.VoiceEnginePreference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests verifying exact v87 parity for tactile haptics physics,
 * 4-tier intensity buckets, OEM skin detection, core permissions counter,
 * and VoiceEnginePreference copy.
 */
class JarvisHapticsAndOemParityTest {

    @After
    fun resetHapticsConfig() {
        JarvisHaptics.updateConfig(
            isEnabled = true,
            intensityFraction = JarvisHaptics.DEFAULT_INTENSITY_PERCENT / 100f
        )
    }

    @Test
    fun hapticsConstants_matchV87Specification() {
        assertEquals(70, JarvisHaptics.DEFAULT_INTENSITY_PERCENT)
        assertEquals(32L, JarvisHaptics.UNIFIED_TAP_MS)
        assertEquals(42L, JarvisHaptics.RAPID_TAP_THROTTLE_MS)
        assertEquals(0.70f, JarvisSettings().hapticsIntensity, 0.0001f)
    }

    @Test
    fun hapticsLabels_followExactV87FourTierBuckets() {
        assertEquals("Gentle", JarvisHaptics.labelForIntensity(10))
        assertEquals("Gentle", JarvisHaptics.labelForIntensity(15))
        assertEquals("Gentle", JarvisHaptics.labelForIntensity(30))

        assertEquals("Soft", JarvisHaptics.labelForIntensity(31))
        assertEquals("Soft", JarvisHaptics.labelForIntensity(55))
        assertEquals("Soft", JarvisHaptics.labelForIntensity(60))

        assertEquals("Medium", JarvisHaptics.labelForIntensity(61))
        assertEquals("Medium", JarvisHaptics.labelForIntensity(70))
        assertEquals("Medium", JarvisHaptics.labelForIntensity(85))

        assertEquals("Strong", JarvisHaptics.labelForIntensity(86))
        assertEquals("Strong", JarvisHaptics.labelForIntensity(100))
    }

    @Test
    fun hapticsAmplitude_andDurationScaleMonotonicallyWithSlider() {
        assertEquals(28, JarvisHaptics.amplitudeForIntensity(0))
        assertEquals(28, JarvisHaptics.amplitudeForIntensity(10))
        assertEquals(255, JarvisHaptics.amplitudeForIntensity(100))
        assertEquals(255, JarvisHaptics.amplitudeForIntensity(150))

        val ampGentle = JarvisHaptics.amplitudeForIntensity(15)
        val ampBalanced = JarvisHaptics.amplitudeForIntensity(55)
        val ampStrong = JarvisHaptics.amplitudeForIntensity(100)
        assertTrue(ampGentle < ampBalanced && ampBalanced < ampStrong)

        val ermLow = JarvisHaptics.durationForStyle(HapticStyle.MEDIUM, 10, hasAmplitudeControl = false)
        val ermMid = JarvisHaptics.durationForStyle(HapticStyle.MEDIUM, 55, hasAmplitudeControl = false)
        val ermHigh = JarvisHaptics.durationForStyle(HapticStyle.MEDIUM, 100, hasAmplitudeControl = false)
        assertTrue(ermLow < ermMid && ermMid < ermHigh)

        val pressLow = JarvisHaptics.durationForStyle(HapticStyle.PRESS_DOWN, 10, hasAmplitudeControl = true)
        val pressHigh = JarvisHaptics.durationForStyle(HapticStyle.PRESS_DOWN, 100, hasAmplitudeControl = true)
        assertTrue(pressLow < pressHigh)
    }

    @Test
    fun updateConfig_clampsFractionToTenThroughHundredPercent() {
        JarvisHaptics.updateConfig(isEnabled = false, intensityFraction = 0.01f)
        assertFalse(JarvisHaptics.enabled)
        assertEquals(10, JarvisHaptics.intensityPercent)

        JarvisHaptics.updateConfig(isEnabled = true, intensityFraction = 1.4f)
        assertTrue(JarvisHaptics.enabled)
        assertEquals(100, JarvisHaptics.intensityPercent)
    }

    @Test
    fun detectOemSkin_identifiesMajorAndroidSkins() {
        assertEquals("MIUI / HyperOS", NativeDeviceController.detectOemSkin("Xiaomi", "Redmi"))
        assertEquals("MIUI / HyperOS", NativeDeviceController.detectOemSkin("Xiaomi", "POCO"))
        assertEquals("OneUI", NativeDeviceController.detectOemSkin("samsung", "samsung"))
        assertEquals("ColorOS", NativeDeviceController.detectOemSkin("OPPO", "OPPO"))
        assertEquals("ColorOS", NativeDeviceController.detectOemSkin("realme", "realme"))
        assertEquals("FuntouchOS", NativeDeviceController.detectOemSkin("vivo", "vivo"))
        assertEquals("FuntouchOS", NativeDeviceController.detectOemSkin("vivo", "iQOO"))
        assertEquals("OxygenOS", NativeDeviceController.detectOemSkin("OnePlus", "OnePlus"))
        assertEquals("Hello UI", NativeDeviceController.detectOemSkin("motorola", "motorola"))
        assertEquals("EMUI / MagicOS", NativeDeviceController.detectOemSkin("HUAWEI", "HONOR"))
        assertEquals("Stock Android", NativeDeviceController.detectOemSkin("Google", "google"))
    }

    @Test
    fun devicePermissionsHealth_countsFourCoreAutomationPermissions() {
        assertEquals(0, DevicePermissionsHealth().coreGrantedCount)
        assertEquals(
            2,
            DevicePermissionsHealth(
                accessibilityEnabled = true,
                batteryOptimizationIgnored = true
            ).coreGrantedCount
        )
        assertEquals(
            4,
            DevicePermissionsHealth(
                accessibilityEnabled = true,
                overlayAllowed = true,
                writeSettingsAllowed = true,
                batteryOptimizationIgnored = true
            ).coreGrantedCount
        )
        assertEquals(11, DevicePermissionsHealth().totalCount)
        assertEquals(
            3,
            DevicePermissionsHealth(
                recordAudio = true,
                camera = true,
                notifications = false,
                accessibilityEnabled = true
            ).grantedCount
        )
    }

    @Test
    fun voiceEnginePreferences_matchV87Copy() {
        assertEquals("JARVIS Original", VoiceEnginePreference.GEMINI_AI.label)
        assertEquals("Authentic JARVIS studio voice · Default", VoiceEnginePreference.GEMINI_AI.subtitle)
        assertEquals(listOf(VoiceEnginePreference.GEMINI_AI), VoiceEnginePreference.entries)
        assertEquals(VoiceEnginePreference.GEMINI_AI, VoiceEnginePreference.fromWire("offline_neural"))
        assertEquals(VoiceEnginePreference.GEMINI_AI, VoiceEnginePreference.fromWire("device_tts"))
    }
}
