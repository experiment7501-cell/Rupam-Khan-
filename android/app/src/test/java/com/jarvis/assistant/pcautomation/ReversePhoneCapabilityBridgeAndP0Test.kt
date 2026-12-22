package com.jarvis.assistant.pcautomation

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.automation.AgentActionPlanner
import com.jarvis.assistant.automation.AndroidAutonomousAgent
import com.jarvis.assistant.automation.GestureDispatchBackend
import com.jarvis.assistant.automation.GroundedScreenSnapshot
import com.jarvis.assistant.automation.GroundedUiElement
import com.jarvis.assistant.automation.NativeDeviceController
import com.jarvis.assistant.automation.NativeToolExecutor
import com.jarvis.assistant.automation.PlannedAgentAction
import com.jarvis.assistant.automation.ScreenFingerprint
import com.jarvis.assistant.autoreply.MidDelayInterventionMonitor
import com.jarvis.assistant.autoreply.InterventionProbeState
import com.jarvis.assistant.autoreply.TypingDelayAbortReason
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.vision.HardwareTorchController
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.LiveWebSearchEngine
import com.jarvis.assistant.voice.SearchResult
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class ReversePhoneCapabilityBridgeAndP0Test {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ReversePhoneCapabilityBridge.resetForTesting()
        LiveWebSearchEngine.resetQuotaCircuitBreakerForTesting()
        GeminiModelResolver.clearCacheForTesting()
    }

    @After
    fun tearDown() {
        ReversePhoneCapabilityBridge.resetForTesting()
        LiveWebSearchEngine.resetQuotaCircuitBreakerForTesting()
        GeminiModelResolver.clearCacheForTesting()
    }

    @Test
    fun reverseBridge_clockSkewSafeExpiry_replayBlock_draftOnlyMessages_andEmergencyCallBlock() {
        val token = "super_secret_shared_token_0123456789"
        val localNowSec = 1_760_500_000L
        // PC clock is 15 seconds ahead of Android
        ReversePhoneCapabilityBridge.recordDaemonHelloTimestampMs((localNowSec + 15L) * 1000L, localNowSec * 1000L)
        assertEquals(15L, ReversePhoneCapabilityBridge.getClockOffsetSec())

        // Signed envelope using PC timestamp must succeed cleanly (no false expiry)
        val msgPayload = JSONObject()
            .put("capability", "send_whatsapp")
            .put("args", JSONObject().put("recipient", "Aarav").put("message", "Hello").put("auto_send", true))
            .toString()
        val pcTs = localNowSec + 15L
        val msgEnv = JSONObject()
            .put("requestId", "req_msg_1")
            .put("ts", pcTs)
            .put("nonce", "nonce_msg_001")
            .put("payload", msgPayload)
            .put("hmac", PcTunnelCrypto.signEnvelopePayload(token, "req_msg_1", pcTs, msgPayload))

        val okMsg = ReversePhoneCapabilityBridge.verifyAndAuthorize(null, token, msgEnv, nowSec = localNowSec)
        assertTrue(okMsg.ok)
        assertTrue("Option 2 must force messages draft-only", okMsg.forcedDraftOnly)
        assertTrue(okMsg.args.optBoolean("draft_only"))
        assertFalse(okMsg.args.optBoolean("auto_send"))

        // Replay of the exact same nonce must be blocked 100%
        val replayMsg = ReversePhoneCapabilityBridge.verifyAndAuthorize(null, token, msgEnv, nowSec = localNowSec)
        assertFalse(replayMsg.ok)
        assertEquals("REPLAYED_REVERSE_ENVELOPE", replayMsg.error)

        // Emergency numbers strictly blocked from remote PC direct calls
        listOf("100", "112", "911", "101", "102", "108").forEachIndexed { idx, emergency ->
            val callPayload = JSONObject()
                .put("capability", "make_phone_call")
                .put("args", JSONObject().put("phone", emergency))
                .toString()
            val reqId = "req_em_$idx"
            val callEnv = JSONObject()
                .put("requestId", reqId)
                .put("ts", pcTs)
                .put("nonce", "nonce_em_$idx")
                .put("payload", callPayload)
                .put("hmac", PcTunnelCrypto.signEnvelopePayload(token, reqId, pcTs, callPayload))
            val res = ReversePhoneCapabilityBridge.verifyAndAuthorize(null, token, callEnv, nowSec = localNowSec)
            assertFalse("Emergency number $emergency must be blocked", res.ok)
            assertEquals("EMERGENCY_NUMBER_BLOCKED", res.error)
        }
    }

    @Test
    fun liveWebSearch_enforces2AttemptCeilingAnd60s429CircuitBreaker() = runBlocking {
        val server = MockWebServer()
        val hits = AtomicInteger(0)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                hits.incrementAndGet()
                return MockResponse().setResponseCode(429).setBody("""{"error":{"code":429}}""")
            }
        }
        server.start()
        try {
            var fakeNowMs = 1_760_600_000_000L
            val engine = LiveWebSearchEngine(
                appContext = context,
                baseUrl = server.url("/").toString().trimEnd('/'),
                models = listOf("model-a", "model-b"),
                retryDelayMs = 0L,
                nowMsProvider = { fakeNowMs },
                connectivityChecker = { true }
            )
            val first = engine.search(
                query = "cricket live score",
                apiKey = "AIzaSyTestSearchCircuitBreakerKey123456",
                isEnabled = true
            )
            assertTrue(first is SearchResult.QuotaExceeded)
            assertTrue("Expected <= 2 attempts on 429, got ${hits.get()}", hits.get() in 1..2)

            val hitsAfterFirst = hits.get()
            // Immediate second query within 60s must short-circuit locally without hitting HTTP
            val second = engine.search(
                query = "weather kolkata",
                apiKey = "AIzaSyTestSearchCircuitBreakerKey123456",
                isEnabled = true
            )
            assertTrue(second is SearchResult.QuotaExceeded)
            assertEquals("429 circuit breaker must block follow-up HTTP calls for 60s", hitsAfterFirst, hits.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun midDelayInterventionMonitor_ignoresPickupAndUnlock_abortsOnNotificationDismiss() = runBlocking {
        val pickupUnlockRes = MidDelayInterventionMonitor.awaitDelayWithInterventionWatch(
            context = context,
            packageName = "com.whatsapp",
            senderName = "Aarav",
            delayMs = 40L,
            hasNewerBurst = { false },
            pollIntervalMs = 10L,
            isNotificationStillActive = { true },
            probeOverride = {
                InterventionProbeState(
                    isScreenOn = true,
                    isDeviceLocked = false,
                    hasPickupSpike = true,
                    isActiveChatOpen = false,
                    hasNewerBurst = false
                )
            }
        )
        assertFalse("Screen-on/unlock/pickup must NOT falsely abort auto-reply", pickupUnlockRes.aborted)

        val dismissedRes = MidDelayInterventionMonitor.awaitDelayWithInterventionWatch(
            context = context,
            packageName = "com.whatsapp",
            senderName = "Aarav",
            delayMs = 60L,
            hasNewerBurst = { false },
            pollIntervalMs = 10L,
            isNotificationStillActive = { false },
            probeOverride = { InterventionProbeState(isScreenOn = false, isDeviceLocked = true) }
        )
        assertTrue("Dismissing notification must abort pending auto-reply", dismissedRes.aborted)
        assertEquals(TypingDelayAbortReason.USER_OPENED_CHAT, dismissedRes.reason)
    }

    @Test
    fun autonomousAgent_failsFastWhenAccessibilityOffline_andUsesTier2LocalMatchBeforeVision() = runBlocking {
        val offlineBackend = object : GestureDispatchBackend {
            override suspend fun dispatchPath(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) = false
            override suspend fun dispatchPinch(centerX: Float, centerY: Float, zoomIn: Boolean, durationMs: Long) = false
            override fun performGlobal(globalAction: Int) = false
            override fun clearAndSetText(targetText: String, newText: String) = false
            override fun launchIntent(intent: Intent) = false
            override fun captureSnapshot(): GroundedScreenSnapshot = GroundedScreenSnapshot(
                packageName = "",
                widthPx = 1080,
                heightPx = 2400,
                elements = emptyList(),
                fingerprint = ScreenFingerprint("", "", 0, "offline", 1L),
                privacyBlocked = true,
                blockReason = "ACCESSIBILITY_OFFLINE"
            )
        }
        val nullPlanner = object : AgentActionPlanner {
            override suspend fun planNextAction(goal: String, screen: GroundedScreenSnapshot, history: List<String>, apiKey: String): PlannedAgentAction? = null
        }
        val offlineAgent = AndroidAutonomousAgent(backend = offlineBackend, planner = nullPlanner)
        val offlineOutcome = offlineAgent.runGoal("Open Settings search")
        assertFalse(offlineOutcome.ok)
        assertEquals("BLOCKED", offlineOutcome.status)
        assertTrue(
            offlineOutcome.message.contains("Settings", ignoreCase = true) ||
                offlineOutcome.message.contains("internet", ignoreCase = true)
        )
        assertTrue(
            offlineOutcome.message.contains("screen madad", ignoreCase = true) ||
                offlineOutcome.message.contains("screen assistance", ignoreCase = true) ||
                offlineOutcome.message.contains("internet", ignoreCase = true)
        )
        assertFalse(offlineOutcome.message.contains("ACCESSIBILITY_OFFLINE"))

        // Tier 2 local A11y match should find "Search" element and tap it cleanly when planner returns null
        var tapped = false
        val onlineBackend = object : GestureDispatchBackend {
            override suspend fun dispatchPath(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long): Boolean {
                tapped = true
                return true
            }
            override suspend fun dispatchPinch(centerX: Float, centerY: Float, zoomIn: Boolean, durationMs: Long) = false
            override fun performGlobal(globalAction: Int) = false
            override fun clearAndSetText(targetText: String, newText: String) = false
            override fun launchIntent(intent: Intent) = false
            override fun captureSnapshot(): GroundedScreenSnapshot {
                val el = GroundedUiElement(
                    id = 1,
                    text = "Settings",
                    contentDescription = "Settings",
                    className = "android.widget.Button",
                    viewId = "id/settings_btn",
                    centerX = 540,
                    centerY = 800,
                    left = 200,
                    top = 740,
                    right = 880,
                    bottom = 860,
                    isClickable = true,
                    isEditable = false,
                    isScrollable = false
                )
                return GroundedScreenSnapshot(
                    packageName = "com.example.app",
                    widthPx = 1080,
                    heightPx = 2400,
                    elements = if (!tapped) listOf(el) else emptyList(),
                    fingerprint = ScreenFingerprint("com.example.app", "", if (!tapped) 1 else 0, if (!tapped) "h1" else "h2", 1L)
                )
            }
        }
        val tier2Agent = AndroidAutonomousAgent(backend = onlineBackend, planner = nullPlanner)
        tier2Agent.runGoal("tap Settings", maxSteps = 1)
        assertTrue("Tier 2 local Accessibility match must tap matching node before Vision fallback", tapped)
    }

    @Test
    fun nativeToolExecutor_returnsHonestPcOnlyHudForNonPcSpotlightTarget() = runBlocking {
        val executor = NativeToolExecutor(
            appContext = context,
            settingsStore = JarvisSettingsStore.getInstance(context),
            vault = JarvisVaultDatabase.getInstance(context),
            deviceController = NativeDeviceController(context),
            torchController = HardwareTorchController.getInstance(context)
        )
        val res = executor.execute(
            toolName = "android_visual_spotlight",
            args = JSONObject().put("label", "Tap here").put("target_device", "phone")
        )
        assertFalse(res.optBoolean("ok"))
        assertEquals("PC_ONLY_HUD", res.optString("error"))
        assertTrue(res.optString("message").contains("Windows PC-only", ignoreCase = true))
    }
}
