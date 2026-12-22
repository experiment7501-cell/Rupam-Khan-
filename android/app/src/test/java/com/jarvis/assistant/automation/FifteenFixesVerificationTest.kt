package com.jarvis.assistant.automation

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.sky.SkyDaemonHelloPayload
import com.jarvis.assistant.sky.SkyWave6Contract
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.youtube.YouTubeSmartController
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FifteenFixesVerificationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun controlYoutube_fullscreenAndSeek_withoutA11y_returnHonestNeedsUserTap() = runBlocking {
        val fullscreen = YouTubeSmartController.controlActivePlayback(
            context = context,
            action = "fullscreen",
            a11yOverride = null
        )
        assertFalse("Fullscreen without A11y must not fake ok=true", fullscreen.ok)
        assertEquals("NEEDS_USER_TAP", fullscreen.error)
        assertEquals("NEEDS_USER_TAP", fullscreen.toToolJson().optString("status"))

        val seekFwd = YouTubeSmartController.controlActivePlayback(
            context = context,
            action = "seek_forward",
            seconds = 10.0,
            a11yOverride = null
        )
        assertFalse("Seek without MediaController and A11y must not fake ok=true", seekFwd.ok)
        assertEquals("NEEDS_USER_TAP", seekFwd.error)
    }

    @Test
    fun makePhoneCall_wiresRequestedSimSlotExtras() {
        val controller = NativeDeviceController(context)
        val (ok, msg) = controller.placePhoneCall("+919876543210", simSlot = 2)
        assertTrue(ok)
        assertTrue(msg.contains("SIM 2"))

        val startedIntent = Shadows.shadowOf(context as Application).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(1, startedIntent!!.getIntExtra("com.android.phone.extra.slot", -1))
        assertEquals(1, startedIntent.getIntExtra("simSlot", -1))
        assertEquals(1, startedIntent.getIntExtra("slot", -1))
    }

    @Test
    fun sendPlatformMessageGrounded_neverReportsFakeVerifiedSuccessForSmsOrNoA11y() {
        val controller = NativeDeviceController(context)

        val smsRes = controller.sendPlatformMessageGrounded(
            platform = "sms",
            recipientName = "Mom",
            phoneNumber = "9876543210",
            message = "Reached safely"
        )
        assertFalse("SMS composer draft must not report sent ok=true", smsRes.ok)
        assertEquals(ToolExecutionStatus.NEEDS_USER_TAP, smsRes.status)
        assertEquals("sms_composer_opened", smsRes.observedEvidence)
        val smsJson = smsRes.toJson()
        assertFalse(smsJson.optBoolean("ok", true))
        assertEquals("NEEDS_USER_TAP", smsJson.optString("status"))
        assertTrue(smsJson.optBoolean("hardFactGuard", false))
        assertTrue(smsJson.optString("message").contains(GroundedToolResult.HARD_FACT_GUARD_TAG))

        val waRes = controller.sendPlatformMessageGrounded(
            platform = "whatsapp",
            recipientName = "Mom",
            phoneNumber = "9876543210",
            message = "Reached safely"
        )
        assertFalse("WhatsApp without A11y must not report sent ok=true", waRes.ok)
        assertNotEquals(ToolExecutionStatus.VERIFIED_SUCCESS, waRes.status)
    }

    @Test
    fun assistantPersonality_deduplicatesRedundantToolSchemasWhileRetainingUnifiedTools() {
        val full = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            webSearchEnabled = true,
            isLiveVoice = false
        )
        val names = (0 until full.length()).map { full.getJSONObject(it).getString("name") }
        assertFalse("Legacy save_memory alias should be hidden from Gemini schema", names.contains("save_memory"))
        assertFalse("Legacy recall_memory alias should be hidden from Gemini schema", names.contains("recall_memory"))
        assertFalse("Legacy delete_memory alias should be hidden from Gemini schema", names.contains("delete_memory"))
        assertTrue("Unified manage_memory must remain declared", names.contains("manage_memory"))

        val controlDevice = (0 until full.length())
            .map { full.getJSONObject(it) }
            .first { it.getString("name") == "control_device" }
        val controlActionDesc = controlDevice
            .getJSONObject("parameters")
            .getJSONObject("properties")
            .getJSONObject("action")
            .getString("description")
        assertFalse("toggle_quick_tile must live only on screen_action", controlActionDesc.contains("toggle_quick_tile"))

        val screenAction = (0 until full.length())
            .map { full.getJSONObject(it) }
            .first { it.getString("name") == "screen_action" }
        val screenDesc = screenAction.getString("description")
        assertTrue(screenDesc.contains("toggle_quick_tile"))
        assertTrue(screenDesc.contains("backspace"))
        assertTrue(screenDesc.contains("dismiss_keyboard"))
    }

    @Test
    fun skyWave6Contract_supportsUnifiedMetadataAndMultipleDiscoveryKeys() {
        assertEquals(18, SkyWave6Contract.SKY_CAPABILITIES_18.size)
        assertEquals(18, SkyWave6Contract.SKY_CAPABILITY_DESCRIPTORS_18.size)

        val payload = JSONObject().put(
            "skyCapabilities",
            JSONArray(SkyWave6Contract.SKY_CAPABILITIES_18)
        )
        val hello = SkyDaemonHelloPayload.fromJson(payload)
        assertEquals(18, hello.capabilitiesSky.size)
        assertEquals(SkyWave6Contract.SKY_CAPABILITIES_18, hello.capabilitiesSky)
    }
}
