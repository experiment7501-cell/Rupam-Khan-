package com.jarvis.assistant.v75

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.hyperawareness.Turn1UserMemoryExtractor
import com.jarvis.assistant.ui.components.HoldToResetLogic
import com.jarvis.assistant.ui.components.QrPadlockScannerVector
import com.jarvis.assistant.vision.AutomationLeaseOutcome
import com.jarvis.assistant.vision.VisionAutomationMode
import com.jarvis.assistant.vision.VisionBaseline
import com.jarvis.assistant.vision.VisionFrameArbitrator
import com.jarvis.assistant.voice.DiscoveredGeminiModel
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.JarvisLiveForegroundService
import com.jarvis.assistant.voice.ModelHealthAndQuotaTracker
import com.jarvis.assistant.voice.ProactiveFollowUpMicController
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class JarvisV75SkyVisionAndUiUpgradeTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        VisionFrameArbitrator.resetForTesting()
        ProactiveFollowUpMicController.clearForTesting(context)
        JarvisLiveForegroundService.liveVoiceSessionActive = false
    }

    @After
    fun tearDown() {
        VisionFrameArbitrator.resetForTesting()
        ProactiveFollowUpMicController.clearForTesting(context)
        JarvisLiveForegroundService.liveVoiceSessionActive = false
    }

    @Test
    fun visionArbitrator_caseA_reusesProjectionAndRestoresBaselineInFinally() = runBlocking {
        VisionFrameArbitrator.setUserBaseline(VisionBaseline.LIVE_SCREEN_SHARE)
        assertEquals(VisionFrameArbitrator.PASSIVE_ACTIVE_FPS, VisionFrameArbitrator.updatePassiveScreenDiff(0.08f))
        assertEquals(VisionFrameArbitrator.PASSIVE_STATIC_FPS, VisionFrameArbitrator.updatePassiveScreenDiff(0.01f))

        val outcome = VisionFrameArbitrator.withAutomationLease(
            reason = "test_case_a",
            isProjectionActiveOverride = true,
            isAccessibilityConnectedOverride = true
        ) { mode ->
            assertEquals(VisionAutomationMode.CASE_A_REUSE_PROJECTION, mode)
            assertTrue(VisionFrameArbitrator.isWsScreenPushPaused())
            assertEquals(VisionFrameArbitrator.CASE_A_BURST_FPS, VisionFrameArbitrator.state.value.effectiveFps)
            "ok"
        }

        assertTrue(outcome is AutomationLeaseOutcome.Completed)
        assertFalse(VisionFrameArbitrator.isWsScreenPushPaused())
        assertEquals(VisionBaseline.LIVE_SCREEN_SHARE, VisionFrameArbitrator.state.value.userBaseline)
        assertEquals(VisionAutomationMode.IDLE, VisionFrameArbitrator.state.value.activeMode)
    }

    @Test
    fun visionArbitrator_caseB_blocksHonestlyWhenAccessibilityDisabled_andRecommendsSettings() = runBlocking {
        VisionFrameArbitrator.setUserBaseline(VisionBaseline.NONE)
        val outcome = VisionFrameArbitrator.withAutomationLease(
            reason = "test_blocked",
            isProjectionActiveOverride = false,
            isAccessibilityConnectedOverride = false
        ) { "unreachable" }

        assertTrue(outcome is AutomationLeaseOutcome.Blocked)
        val blocked = outcome as AutomationLeaseOutcome.Blocked
        assertEquals("ACCESSIBILITY_REQUIRED", blocked.code)
        assertTrue(blocked.openAccessibilitySettingsRecommended)
    }

    @Test
    fun visionArbitrator_caseC_pausesCameraAndResumesInFinally_andSecureWindowForcesZeroFps() = runBlocking {
        VisionFrameArbitrator.setUserBaseline(VisionBaseline.LIVE_CAMERA)
        VisionFrameArbitrator.withAutomationLease(
            reason = "test_camera_pause",
            isProjectionActiveOverride = false,
            isAccessibilityConnectedOverride = true
        ) { mode ->
            assertEquals(VisionAutomationMode.CASE_C_PAUSED_CAMERA, mode)
            assertTrue(VisionFrameArbitrator.isCameraPausedForAutomation())
        }
        assertFalse(VisionFrameArbitrator.isCameraPausedForAutomation())
        assertEquals(VisionBaseline.LIVE_CAMERA, VisionFrameArbitrator.state.value.userBaseline)

        VisionFrameArbitrator.reportSecureWindowBlackout("FLAG_SECURE")
        assertTrue(VisionFrameArbitrator.isPrivacyBlackoutActive())
        assertEquals(0f, VisionFrameArbitrator.state.value.effectiveFps)
        assertNull(VisionFrameArbitrator.latestAutomationFrame())
        VisionFrameArbitrator.clearPrivacyBlackout()
        assertFalse(VisionFrameArbitrator.isPrivacyBlackoutActive())
    }

    @Test
    fun visionArbitrator_fastScrollShortcut_orientationMapping_andMidTaskOnStopDowngrade() = runBlocking {
        assertTrue(VisionFrameArbitrator.isFastScrollOrReelCommand("next_reel"))
        assertTrue(VisionFrameArbitrator.isFastScrollOrReelCommand("scroll_down"))
        assertFalse(VisionFrameArbitrator.isFastScrollOrReelCommand("tap"))
        assertFalse(VisionFrameArbitrator.isFastScrollOrReelCommand("clear_and_type"))

        val (x, y) = VisionFrameArbitrator.mapFrameCoordToDisplay(384f, 216f, 768, 432, 2400, 1080)
        assertEquals(1200, x)
        assertEquals(540, y)

        VisionFrameArbitrator.setUserBaseline(VisionBaseline.LIVE_SCREEN_SHARE)
        VisionFrameArbitrator.withAutomationLease(
            reason = "mid_task_stop",
            isProjectionActiveOverride = true,
            isAccessibilityConnectedOverride = true
        ) {
            VisionFrameArbitrator.onMediaProjectionStoppedMidTask()
            assertEquals(VisionAutomationMode.CASE_B_ACCESSIBILITY_SCREENSHOT, VisionFrameArbitrator.state.value.activeMode)
            assertEquals(VisionBaseline.NONE, VisionFrameArbitrator.state.value.userBaseline)
            delay(5)
        }
        assertEquals(VisionAutomationMode.IDLE, VisionFrameArbitrator.state.value.activeMode)
    }

    @Test
    fun turn1MemoryExtractor_scrubsSecrets_rejectsCommands_andPersistsMultilingualFacts() = runBlocking {
        assertNull(Turn1UserMemoryExtractor.scrubSensitiveContent("My OTP is 483920"))
        assertNull(Turn1UserMemoryExtractor.scrubSensitiveContent("Use key AIzaSyB1234567890abcdefghijk"))
        assertNull(Turn1UserMemoryExtractor.scrubSensitiveContent("UPI PIN: 1234"))
        assertTrue(Turn1UserMemoryExtractor.isTransientCommand("open YouTube and scroll"))
        assertTrue(Turn1UserMemoryExtractor.extractDeterministicFacts("play Honey Singh song").isEmpty())

        val vault = JarvisVaultDatabase.getInstance(context)
        val saved1 = Turn1UserMemoryExtractor.extractAndPersistTurn1Facts(
            context = context,
            vault = vault,
            userText = "Mera naam Rupam hai",
            apiKey = "",
            sourceLabel = "turn1_test"
        )
        assertEquals(1, saved1)
        assertTrue(vault.getAllMemories().any { it.fact.contains("Rupam") })

        // Supersede explicit correction cleanly
        val saved2 = Turn1UserMemoryExtractor.extractAndPersistTurn1Facts(
            context = context,
            vault = vault,
            userText = "Actually my name is Rupam Khan",
            apiKey = "",
            sourceLabel = "turn1_test"
        )
        assertEquals(1, saved2)
        val nameEntries = vault.getAllMemories().filter { it.fact.startsWith("User's name is ", ignoreCase = true) }
        assertEquals(1, nameEntries.size)
        assertTrue(nameEntries.first().fact.contains("Rupam Khan"))

        val bnFacts = Turn1UserMemoryExtractor.extractDeterministicFacts("amar naam Sourav, ami Kolkata te thaki")
        assertTrue(bnFacts.any { it.key == "user_name" && it.content.contains("Sourav") })
        val hiDevanagariFacts = Turn1UserMemoryExtractor.extractDeterministicFacts("मेरा नाम रूपम है")
        assertTrue(hiDevanagariFacts.any { it.key == "user_name" && it.content.contains("रूपम") })
        val bnUnicodeFacts = Turn1UserMemoryExtractor.extractDeterministicFacts("আমার নাম সৌরভ, আমি কলকাতা থেকে")
        assertTrue(bnUnicodeFacts.any { it.key == "user_name" && it.content.contains("সৌরভ") })
        assertTrue(bnUnicodeFacts.any { it.key == "user_city" && it.content.contains("কলকাতা") })
    }

    @Test
    fun proactiveMicEchoTail_remains250ms() {
        assertEquals(250L, ProactiveFollowUpMicController.ECHO_SETTLE_TAIL_MS)
        JarvisLiveForegroundService.liveVoiceSessionActive = true
        assertTrue(JarvisLiveForegroundService.liveVoiceSessionActive)
    }

    @Test
    fun modelResolver_ranksHeliumStableAbovePreviewAndHydrogen_andCooldownIs15Min() {
        assertEquals(30_000L, ModelHealthAndQuotaTracker.DEFAULT_429_COOLDOWN_MS)
        assertEquals(15L * 60_000L, ModelHealthAndQuotaTracker.DEFAULT_403_COOLDOWN_MS)
        assertEquals(15L * 60_000L, ModelHealthAndQuotaTracker.DEFAULT_404_COOLDOWN_MS)

        val candidates = listOf(
            DiscoveredGeminiModel(
                id = "models/gemini-4-hydrogen",
                displayName = "Hydrogen",
                supportedMethods = setOf("generateContent"),
                discoveredApiVersions = setOf("v1beta")
            ),
            DiscoveredGeminiModel(
                id = "models/gemini-helium",
                displayName = "Helium",
                supportedMethods = setOf("generateContent"),
                discoveredApiVersions = setOf("v1beta")
            ),
            DiscoveredGeminiModel(
                id = "models/gemini-4-helium",
                displayName = "Invalid Typo Helium",
                supportedMethods = setOf("generateContent"),
                discoveredApiVersions = setOf("v1beta")
            ),
            DiscoveredGeminiModel(
                id = "models/gemini-3.5-flash-lite",
                displayName = "Flash Lite",
                supportedMethods = setOf("generateContent"),
                discoveredApiVersions = setOf("v1beta")
            ),
            DiscoveredGeminiModel(
                id = "models/gemini-2.5-flash-lite",
                displayName = "Legacy Flash Lite",
                supportedMethods = setOf("generateContent"),
                discoveredApiVersions = setOf("v1beta")
            )
        )
        val rankedChat = GeminiModelResolver.rankChatModels(candidates)
        assertEquals("gemini-helium", rankedChat.firstOrNull())
        assertFalse(rankedChat.contains("gemini-4-helium"))
        assertFalse(rankedChat.contains("gemini-2.5-flash-lite"))
        val rankedBg = GeminiModelResolver.rankBackgroundModels(candidates)
        assertEquals("gemini-3.5-flash-lite", rankedBg.firstOrNull())
    }

    @Test
    fun holdToResetLogic_andQrPadlockScannerVector_verifyExactContracts() {
        assertEquals(1300L, HoldToResetLogic.HOLD_DURATION_MS)
        assertEquals(0f, HoldToResetLogic.progressForElapsedMs(0L), 0.001f)
        assertEquals(0.5f, HoldToResetLogic.progressForElapsedMs(650L), 0.001f)
        assertEquals(1f, HoldToResetLogic.progressForElapsedMs(1300L), 0.001f)
        assertFalse(HoldToResetLogic.isCompleted(1299L))
        assertTrue(HoldToResetLogic.isCompleted(1300L))
        assertFalse(HoldToResetLogic.exceededTouchSlop(10f, 10f, 14f, 12f, 16f))
        assertTrue(HoldToResetLogic.exceededTouchSlop(10f, 10f, 40f, 10f, 16f))
        assertNotNull(QrPadlockScannerVector)
        assertEquals("QrPadlockScanner", QrPadlockScannerVector.name)
    }
}
