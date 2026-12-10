package com.jarvis.assistant.vision

import com.jarvis.assistant.JarvisVoiceService
import com.jarvis.assistant.autoreply.ActiveNotificationEntry
import com.jarvis.assistant.autoreply.JarvisNotificationListenerService
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.GeminiLiveCallbacks
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.data.LiveConnectionState
import kotlinx.coroutines.runBlocking
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Layer 1 Integration & Concurrency Verification Suite for:
 * 1. ScreenVisionGate re-entrancy, generation invalidation, finally-resume guarantee, and forceReset.
 * 2. Active Notification Registry indexing across non-system apps, removal tracking, and fuzzy reply lookup.
 * 3. GeminiLiveClient priority writer lane (toolResponse preemption over queued JPEG video frames) & pause-frame drop.
 * 4. AssistantPersonality tool schema declarations (read_notifications, reply_notification, send_message).
 * 5. JarvisVoiceService standby session token & synchronous handover fence.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScreenShareAutomationPipelineTest {

    @Before
    fun setUp() {
        ScreenVisionGate.setScreenVisionStreamActive(false)
        ScreenVisionGate.forceReset()
        JarvisNotificationListenerService.clearAllCaches()
        JarvisNotificationListenerService.clearEchoGuardsForTesting()
    }

    @After
    fun tearDown() {
        ScreenVisionGate.setScreenVisionStreamActive(false)
        ScreenVisionGate.forceReset()
        JarvisNotificationListenerService.clearAllCaches()
    }

    @Test
    fun screenVisionGate_supportsReentrantTokensAndAlwaysResumesOnException() = runBlocking {
        ScreenVisionGate.setScreenVisionStreamActive(true)
        assertFalse(ScreenVisionGate.isPaused())
        val gen0 = ScreenVisionGate.currentGeneration()

        val tokenA = ScreenVisionGate.acquirePause("Sending WhatsApp message")
        val gen1 = ScreenVisionGate.currentGeneration()
        assertTrue(ScreenVisionGate.isPaused())
        assertTrue(gen1 > gen0)
        assertEquals(1, ScreenVisionGate.state.value.activeCount)

        val tokenB = ScreenVisionGate.acquirePause("Checking notification")
        assertTrue(ScreenVisionGate.isPaused())
        assertEquals(2, ScreenVisionGate.state.value.activeCount)

        // Releasing outer token must keep gate paused until inner token also releases
        ScreenVisionGate.releasePause(tokenA, cooldownMs = 0L)
        assertTrue(ScreenVisionGate.isPaused())
        assertEquals(1, ScreenVisionGate.state.value.activeCount)

        ScreenVisionGate.releasePause(tokenB, cooldownMs = 0L)
        assertFalse(ScreenVisionGate.isPaused())
        assertEquals(0, ScreenVisionGate.state.value.activeCount)

        // Exception inside withAutomationGate must still release the lock in finally
        var caught = false
        try {
            ScreenVisionGate.withAutomationGate(
                reason = "Throwing UI action",
                settleMs = 0L,
                cooldownMs = 0L
            ) {
                assertTrue(ScreenVisionGate.isPaused())
                throw IllegalStateException("Simulated UI error")
            }
        } catch (_: IllegalStateException) {
            caught = true
        }
        assertTrue(caught)
        assertFalse("Gate must resume after exception in finally block", ScreenVisionGate.isPaused())
    }

    @Test
    fun notificationRegistry_indexesAllNonSystemAppsFiltersQueriesAndResolvesBestReplyTarget() {
        JarvisNotificationListenerService.indexNotificationForRegistry(
            ActiveNotificationEntry(
                key = "0|com.whatsapp|101|null|1001",
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                senderName = "Rahul Verma",
                conversationTitle = "Rahul Verma",
                messageText = "Bro lunch at 1 PM?",
                timestampMs = 1_000L,
                hasDirectRemoteReply = true,
                isActive = true
            )
        )
        JarvisNotificationListenerService.indexNotificationForRegistry(
            ActiveNotificationEntry(
                key = "0|com.ubercab|202|null|1002",
                packageName = "com.ubercab",
                appLabel = "Uber",
                senderName = "Trip update",
                conversationTitle = "",
                messageText = "Your driver Rohan is arriving in 2 mins",
                timestampMs = 2_000L,
                hasDirectRemoteReply = false,
                isActive = true
            )
        )
        JarvisNotificationListenerService.indexNotificationForRegistry(
            ActiveNotificationEntry(
                key = "0|com.instagram.android|303|null|1003",
                packageName = "com.instagram.android",
                appLabel = "Instagram",
                senderName = "Priya",
                conversationTitle = "Priya",
                messageText = "Check this photo!",
                timestampMs = 3_000L,
                hasDirectRemoteReply = true,
                isActive = true
            )
        )

        val allActive = JarvisNotificationListenerService.getNotificationsSnapshot(activeOnly = true)
        assertEquals(3, allActive.size)
        assertEquals("Instagram", allActive.first().appLabel)

        val uberOnly = JarvisNotificationListenerService.getNotificationsSnapshot(
            platformOrApp = "uber",
            activeOnly = true
        )
        assertEquals(1, uberOnly.size)
        assertTrue(uberOnly.first().messageText.contains("Rohan"))

        // Non-replyable Uber notification must NOT be chosen as a reply target
        val noReplyUber = JarvisNotificationListenerService.findBestReplyCandidate(
            recipientQuery = "Rohan",
            platformOrApp = "uber"
        )
        assertNull(noReplyUber)

        // Replyable WhatsApp contact matches even with partial name
        val waCandidate = JarvisNotificationListenerService.findBestReplyCandidate(
            recipientQuery = "Rahul",
            platformOrApp = "whatsapp"
        )
        assertNotNull(waCandidate)
        assertEquals("0|com.whatsapp|101|null|1001", waCandidate!!.key)

        // Alias fallback resolves "Bhai" -> "Rahul Verma"
        val aliasCandidate = JarvisNotificationListenerService.findBestReplyCandidate(
            recipientQuery = "Bhai",
            platformOrApp = null,
            alternateNames = listOf("Rahul Verma")
        )
        assertNotNull(aliasCandidate)
        assertEquals("Rahul Verma", aliasCandidate!!.senderName)

        // Marking removed disables active + replyable flags without throwing
        JarvisNotificationListenerService.markNotificationRemoved("0|com.whatsapp|101|null|1001")
        assertNull(JarvisNotificationListenerService.findBestReplyCandidate(recipientQuery = "Rahul"))
        assertEquals(2, JarvisNotificationListenerService.getNotificationsSnapshot(activeOnly = true).size)
    }

    @Test
    fun geminiLiveClient_dropsFramesWhileGatePausedAndPrioritizesToolResponse() {
        val server = MockWebServer()
        val setupDoneLatch = CountDownLatch(1)
        val audioReceivedLatch = CountDownLatch(1)
        val toolResponseLatch = CountDownLatch(1)
        val receivedTypes = CopyOnWriteArrayList<String>()
        val serverSockets = CopyOnWriteArrayList<WebSocket>()
        val serverClosedLatch = CountDownLatch(1)

        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverSockets.add(webSocket)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    runCatching { webSocket.close(1000, null) }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    serverClosedLatch.countDown()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    serverClosedLatch.countDown()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (!serverSockets.contains(webSocket)) {
                        serverSockets.add(webSocket)
                    }
                    val obj = JSONObject(text)
                    when {
                        obj.has("setup") -> {
                            receivedTypes.add("setup")
                            webSocket.send("""{"setupComplete":{}}""")
                            setupDoneLatch.countDown()
                        }
                        obj.has("realtimeInput") -> {
                            val rt = obj.getJSONObject("realtimeInput")
                            when {
                                rt.has("audio") -> {
                                    receivedTypes.add("audio")
                                    audioReceivedLatch.countDown()
                                    webSocket.send(
                                        """{"toolCall":{"functionCalls":[{"id":"fn_read_notif","name":"read_notifications","args":{"query":"Rahul"}}]}}"""
                                    )
                                }
                                rt.has("video") -> {
                                    receivedTypes.add("video")
                                }
                            }
                        }
                        obj.has("toolResponse") -> {
                            receivedTypes.add("toolResponse")
                            toolResponseLatch.countDown()
                        }
                    }
                }
            })
        )
        server.start()
        val wsUrl = server.url("/").toString().replaceFirst("http://", "ws://")

        val client = GeminiLiveClient(
            callbacks = object : GeminiLiveCallbacks {
                override fun onStateChanged(state: LiveConnectionState, detail: String) = Unit
                override fun onAudioOutput(pcm24kBytes: ByteArray) = Unit
                override fun onBargeInInterrupted() = Unit
                override fun onUserTranscript(text: String) = Unit
                override fun onAssistantTranscript(text: String, turnComplete: Boolean) = Unit
                override suspend fun onToolCall(toolName: String, args: JSONObject): JSONObject {
                    return JSONObject()
                        .put("ok", true)
                        .put("tool", toolName)
                        .put("count", 1)
                }
            },
            infiniteReconnectForCall = false,
            wsUrlOverride = wsUrl
        )

        try {
            client.connect(
                apiKey = "AIzaSyMockWebServerTestKey1234567890",
                systemInstruction = "Test",
                functionDeclarations = AssistantPersonality.buildFunctionDeclarations(true, true),
                webSearchEnabled = false
            )
            assertTrue("Setup payload timeout", setupDoneLatch.await(5, TimeUnit.SECONDS))
            Thread.sleep(120L)

            // Pause gate -> video frame MUST be dropped without closing or blocking audio/toolResponse
            val pauseToken = ScreenVisionGate.acquirePause("Testing video suppression")
            client.sendVisionJpegFrame("AAAA_DROPPED_FRAME")
            client.sendPcmAudioChunk(ByteArray(320) { 0x05 })

            assertTrue("Audio chunk was blocked", audioReceivedLatch.await(5, TimeUnit.SECONDS))
            assertTrue("ToolResponse did not complete promptly", toolResponseLatch.await(5, TimeUnit.SECONDS))
            assertFalse("Paused vision frame leaked over WebSocket", receivedTypes.contains("video"))
            assertTrue(receivedTypes.contains("toolResponse"))
            ScreenVisionGate.releasePause(pauseToken, cooldownMs = 0L)
        } finally {
            client.shutdown()
            serverSockets.forEach { ws ->
                runCatching { ws.close(1000, "test complete") }
                runCatching { ws.cancel() }
            }
            runCatching { serverClosedLatch.await(1, TimeUnit.SECONDS) }
            Thread.sleep(50L)
            server.shutdown()
        }
    }

    @Test
    fun assistantPersonality_declaresNotificationToolsAndStandbyHandoverWorksCleanly() {
        val decls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true
        )
        val names = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }
        assertTrue(names.contains("read_notifications"))
        assertTrue(names.contains("reply_notification"))
        assertTrue(names.contains("send_message"))

        val t1 = JarvisVoiceService.beginStandbySession()
        val t2 = JarvisVoiceService.beginStandbySession()
        assertTrue(t2 > t1)
        JarvisVoiceService.releaseMicSynchronouslyForLiveHandover()
        assertFalse(JarvisVoiceService.isKeepAliveRequested())
    }
}
