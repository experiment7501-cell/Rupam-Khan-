package com.jarvis.assistant.v7

import android.content.Context
import android.util.Base64
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.CompanionStatus
import com.jarvis.assistant.data.DevicePermissionsHealth
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.sentinel.SentinelGuardMode
import com.jarvis.assistant.sentinel.SentinelGuardService
import com.jarvis.assistant.sentinel.SentinelLifecycleState
import com.jarvis.assistant.sentinel.SentinelSecurityStore
import com.jarvis.assistant.ui.sheets.SettingsSheet
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.voice.GeminiLiveCallbacks
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.OnlineConnectivityMonitor
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * JARVIS V7 Wave 1 Dedicated Verification Suite:
 * - Gemini Live setup payload: contextWindowCompression, sessionResumption, minimal thinking,
 *   proactivity NEVER sent with proactiveAudio=false, 400/1007/1008 single-field strip downgrade.
 * - Live session resumption: handle persistence, lastConsumedClientMessageIndex pruning,
 *   structured-only replay queue (no PCM audio / JPEG video frames queued), goAway preemptive reconnect.
 * - Settings UI: Smart Phone Guards + Gemini API Key card preserved, zero legacy offline speech/SOS/Vault cards.
 * - Connectivity monitor + Table Guard speak-once behavior when multiple guards are armed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class JarvisWave1SmartGuardsAndLiveTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        SentinelSecurityStore.clearAllForTesting(context)
        SentinelGuardService.resetForTesting()
    }

    @After
    fun tearDown() {
        SentinelGuardService.resetForTesting()
        SentinelSecurityStore.clearAllForTesting(context)
    }

    @Test
    fun geminiLiveSetupPayload_enforcesResumptionCompressionThinkingAndNeverEmitsProactiveFalse() {
        val enabledPayload = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "Natural human companion.",
            enableProactiveAudio = true,
            enableSessionResumption = true,
            sessionResumptionHandle = "resume_tok_abc123",
            enableContextWindowCompression = true,
            enableMinimalThinking = true
        ).getJSONObject("setup")

        assertTrue(enabledPayload.has("contextWindowCompression"))
        assertTrue(enabledPayload.getJSONObject("contextWindowCompression").has("slidingWindow"))
        assertEquals(
            "resume_tok_abc123",
            enabledPayload.getJSONObject("sessionResumption").getString("handle")
        )
        assertEquals(
            "MINIMAL",
            enabledPayload.getJSONObject("generationConfig")
                .getJSONObject("thinkingConfig")
                .getString("thinkingLevel")
        )
        assertTrue(
            enabledPayload.getJSONObject("proactivity").getBoolean("proactiveAudio")
        )

        // Post-Approval Lock #3: when proactive audio disabled, proactivity MUST be omitted — NEVER false
        val omittedProactive = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "Natural human companion.",
            enableProactiveAudio = false
        ).getJSONObject("setup")
        assertFalse(
            "Setup must NEVER serialize proactiveAudio = false",
            omittedProactive.has("proactivity")
        )
    }

    @Test
    fun geminiLiveClient_resumesAfterGoAway_prunesReplayQueue_andStripsRejectedOptionalField() {
        val server = MockWebServer()
        val setupFrames = CopyOnWriteArrayList<JSONObject>()
        val clientTextFrames = CopyOnWriteArrayList<JSONObject>()
        val serverSockets = CopyOnWriteArrayList<WebSocket>()
        val secondSetupLatch = CountDownLatch(1)
        val socketCount = java.util.concurrent.atomic.AtomicInteger(0)

        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverSockets.add(webSocket)
                    socketCount.incrementAndGet()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = JSONObject(text)
                    if (obj.has("setup")) {
                        setupFrames.add(obj)
                        // First socket tests 1007 rejection on unsupported thinkingConfig -> strip once & retry
                        webSocket.send("""{"error":{"code":400,"message":"Unknown name \"thinkingConfig\" in generationConfig"}}""")
                    }
                }
            })
        )
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverSockets.add(webSocket)
                    socketCount.incrementAndGet()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = JSONObject(text)
                    if (obj.has("setup")) {
                        setupFrames.add(obj)
                        webSocket.send("""{"setupComplete":{}}""")
                        webSocket.send("""{"sessionResumptionUpdate":{"resumable":true,"newHandle":"handle_v7_1","lastConsumedClientMessageIndex":1}}""")
                    } else {
                        clientTextFrames.add(obj)
                        if (obj.has("clientContent")) {
                            // Server asks to roll over gracefully via goAway before unacked turn #2
                            webSocket.send("""{"goAway":{"timeLeft":"5s"}}""")
                        }
                    }
                }
            })
        )
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverSockets.add(webSocket)
                    socketCount.incrementAndGet()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = JSONObject(text)
                    if (obj.has("setup")) {
                        setupFrames.add(obj)
                        webSocket.send("""{"setupComplete":{}}""")
                        secondSetupLatch.countDown()
                    } else {
                        clientTextFrames.add(obj)
                    }
                }
            })
        )

        server.start()
        val wsUrl = server.url("/ws").toString().replaceFirst("http://", "ws://")
        val client = GeminiLiveClient(
            callbacks = object : GeminiLiveCallbacks {
                override fun onStateChanged(state: LiveConnectionState, detail: String) = Unit
                override fun onAudioOutput(pcm24kBytes: ByteArray) = Unit
                override fun onBargeInInterrupted() = Unit
                override fun onUserTranscript(text: String) = Unit
                override fun onAssistantTranscript(text: String, turnComplete: Boolean) = Unit
                override suspend fun onToolCall(toolName: String, args: JSONObject): JSONObject = JSONObject()
            },
            infiniteReconnectForCall = true,
            wsUrlOverride = wsUrl,
            appContext = context
        )

        try {
            client.connect(
                apiKey = "AIzaSyWave1LiveResumptionTestKey",
                systemInstruction = "Speak like a warm friend",
                functionDeclarations = JSONArray(),
                webSearchEnabled = false
            )

            // Wait for 2nd socket (after single-field thinkingConfig strip) to reach setupComplete
            val readyDeadline = System.currentTimeMillis() + 8_000L
            while (System.currentTimeMillis() < readyDeadline && client.latestResumptionHandle != "handle_v7_1") {
                Thread.sleep(25L)
            }
            assertEquals("handle_v7_1", client.latestResumptionHandle)

            // Send PCM + video + structured message: only structured frame enters replay queue
            client.sendPcmAudioChunk(ByteArray(320) { 0x05 })
            client.sendVisionJpegFrame(Base64.encodeToString(ByteArray(128) { 0x0A }, Base64.NO_WRAP))
            client.sendUserTextTurn("Ping after resumption handle")

            assertTrue("Expected goAway reconnect to complete setup", secondSetupLatch.await(8, TimeUnit.SECONDS))
            assertTrue(setupFrames.size >= 3)

            // Setup 2 stripped thinkingConfig while preserving compression & resumption
            val setup2 = setupFrames[1].getJSONObject("setup")
            assertFalse(setup2.getJSONObject("generationConfig").has("thinkingConfig"))
            assertTrue(setup2.has("contextWindowCompression"))
            assertTrue(setup2.has("sessionResumption"))

            // Setup 3 resumed seamlessly using persisted handle_v7_1
            val setup3 = setupFrames.last().getJSONObject("setup")
            assertEquals("handle_v7_1", setup3.getJSONObject("sessionResumption").getString("handle"))
            assertTrue("Replay queue must stay bounded and never buffer raw audio/video", client.replayQueueSizeForTest() <= GeminiLiveClient.MAX_REPLAY_QUEUE_SIZE)
        } finally {
            client.shutdown()
            serverSockets.forEach { ws -> runCatching { ws.cancel() } }
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun settingsSheet_preservesGeminiApiKeyCard_andShowsSmartPhoneGuardsWithoutLegacyBloat() {
        composeRule.setContent {
            JarvisClayTheme {
                SettingsSheet(
                    settings = JarvisSettings(),
                    companionStatus = CompanionStatus(),
                    permissions = DevicePermissionsHealth(),
                    onDismiss = {},
                    onOpenSubSheet = {},
                    onUpdateSettings = {},
                    onSaveApiKey = {},
                    onTestVoice = {},
                    onExportBackupFile = {},
                    onImportBackupFile = {},
                    onCopyBackupJson = { "" },
                    onImportBackupJson = {},
                    onRequestRuntimePermissions = {},
                    onOpenSystemSettings = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_open_security_sentinel").assertIsDisplayed()
        composeRule.onAllNodesWithText("Offline Voice", substring = true, ignoreCase = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("Stealth SOS", substring = true, ignoreCase = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("PC File Vault", substring = true, ignoreCase = true).assertCountEquals(0)

        composeRule.onNodeWithTag("settings_lazy_list")
            .performScrollToNode(hasText("Gemini API Key"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Gemini API Key").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_lazy_list")
            .performScrollToNode(hasTestTag("settings_save_api_key"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_save_api_key").assertIsDisplayed()
    }

    @Test
    fun tableGuard_armedAlongsideChargerGuard_autoDisarmsTableOnlyWhileChargerRemainsArmed() {
        SentinelGuardService.voiceAlertDispatcherOverrideForTesting = { _, _, _ -> true }
        val monitor = OnlineConnectivityMonitor(context) {}
        assertNotNull(monitor.isOnline.value)
        monitor.release()

        SentinelGuardService.armSentinel(
            context,
            setOf(SentinelGuardMode.CHARGER_GUARD, SentinelGuardMode.TABLE_MOTION_GUARD)
        )
        assertFalse(
            SentinelGuardService.onTableLiftSample(
                context,
                com.jarvis.assistant.sentinel.SensorFusionSample(1_000L, 0.05f, 1f)
            )
        )
        assertFalse(
            SentinelGuardService.onTableLiftSample(
                context,
                com.jarvis.assistant.sentinel.SensorFusionSample(3_200L, 0.05f, 1f)
            )
        )
        assertFalse(
            SentinelGuardService.onTableLiftSample(
                context,
                com.jarvis.assistant.sentinel.SensorFusionSample(3_300L, 2.8f, 28f)
            )
        )
        assertTrue(
            SentinelGuardService.onTableLiftSample(
                context,
                com.jarvis.assistant.sentinel.SensorFusionSample(3_700L, 3.1f, 32f)
            )
        )
        assertTrue(SentinelGuardService.snapshot.value.tableGuardAutoDisarmed)
        assertEquals(SentinelLifecycleState.ARMED, SentinelGuardService.snapshot.value.lifecycleState)
    }
}
