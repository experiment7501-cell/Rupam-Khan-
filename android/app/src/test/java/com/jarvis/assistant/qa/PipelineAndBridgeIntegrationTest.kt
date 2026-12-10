package com.jarvis.assistant.qa

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.automation.AccessibilityTreePruner
import com.jarvis.assistant.automation.RawUiNode
import com.jarvis.assistant.autoreply.CallerIntelligencePipeline
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.companion.PcCompanionClient
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.BackupVaultManager
import com.jarvis.assistant.data.ChatMessageItem
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.ContactResolver
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.JarvisThemeMode
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.data.NavigationGuideItem
import com.jarvis.assistant.data.PendingChatAttachment
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.speech.OfflineCommandRouter
import com.jarvis.assistant.speech.OfflineSpeechCallbacks
import com.jarvis.assistant.speech.OfflineSpeechFallbackManager
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.GeminiLiveCallbacks
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.OfflineTtsManager
import kotlinx.coroutines.runBlocking
import java.io.File
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Layer 1 Automated Integration Suite (OkHttp MockWebServer + Vault DB + Bridges):
 * Verifies real WebSocket lifecycle, tool-call roundtrips, reconnect recovery, lossless v2 JSON
 * backup/restore parity, PC Companion MCP discovery/execution/timeouts, offline fallback
 * transitions, semantic UI tree pruning, and API key sanitization.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PipelineAndBridgeIntegrationTest {

    @Test
    fun geminiLiveClient_executesSetupToolCallRoundtripAndAutoReconnectsOnDrop() {
        val server = MockWebServer()
        val setupReceivedLatch = CountDownLatch(1)
        val audioReceivedLatch = CountDownLatch(1)
        val toolResponseLatch = CountDownLatch(1)
        val reconnectOpenLatch = CountDownLatch(2)
        val receivedPayloads = CopyOnWriteArrayList<String>()
        val serverSockets = CopyOnWriteArrayList<WebSocket>()
        var openCount = 0

        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverSockets.add(webSocket)
                    openCount += 1
                    reconnectOpenLatch.countDown()
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    receivedPayloads.add(text)
                    val obj = JSONObject(text)
                    when {
                        obj.has("setup") -> {
                            setupReceivedLatch.countDown()
                            webSocket.send("""{"setupComplete":{}}""")
                        }
                        obj.has("realtimeInput") -> {
                            audioReceivedLatch.countDown()
                            webSocket.send(
                                """{"toolCall":{"functionCalls":[{"id":"fn_1","name":"toggle_flashlight","args":{"enabled":true}}]}}"""
                            )
                        }
                        obj.has("toolResponse") -> {
                            toolResponseLatch.countDown()
                            // Force abnormal socket drop to verify auto-reconnect
                            webSocket.close(1011, "Forced drop")
                        }
                    }
                }
            })
        )
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverSockets.add(webSocket)
                    openCount += 1
                    reconnectOpenLatch.countDown()
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (JSONObject(text).has("setup")) {
                        webSocket.send("""{"setupComplete":{}}""")
                    }
                }
            })
        )

        server.start()
        val wsUrl = server.url("/").toString().replaceFirst("http://", "ws://")
        val states = CopyOnWriteArrayList<LiveConnectionState>()
        val dispatchedTools = CopyOnWriteArrayList<String>()

        val client = GeminiLiveClient(
            callbacks = object : GeminiLiveCallbacks {
                override fun onStateChanged(state: LiveConnectionState, detail: String) {
                    states.add(state)
                }
                override fun onAudioOutput(pcm24kBytes: ByteArray) = Unit
                override fun onBargeInInterrupted() = Unit
                override fun onUserTranscript(text: String) = Unit
                override fun onAssistantTranscript(text: String, turnComplete: Boolean) = Unit
                override suspend fun onToolCall(toolName: String, args: JSONObject): JSONObject {
                    dispatchedTools.add(toolName)
                    return JSONObject().put("ok", true).put("torch", args.optBoolean("enabled"))
                }
            },
            infiniteReconnectForCall = true,
            wsUrlOverride = wsUrl
        )

        try {
            client.connect(
                apiKey = "AIzaSyMockWebServerTestKey1234567890",
                systemInstruction = "Be concise",
                functionDeclarations = AssistantPersonality.buildFunctionDeclarations(true, true),
                webSearchEnabled = true
            )

            assertTrue("Setup payload was not sent", setupReceivedLatch.await(5, TimeUnit.SECONDS))
            Thread.sleep(150)
            client.sendPcmAudioChunk(ByteArray(640) { 0x11 })
            assertTrue("Audio chunk was not sent", audioReceivedLatch.await(5, TimeUnit.SECONDS))
            assertTrue("Tool response was not sent", toolResponseLatch.await(5, TimeUnit.SECONDS))
            assertTrue(dispatchedTools.contains("toggle_flashlight"))

            assertTrue("Client did not auto-reconnect", reconnectOpenLatch.await(8, TimeUnit.SECONDS))
            assertTrue(states.contains(LiveConnectionState.RECONNECTING))
        } finally {
            client.shutdown()
            serverSockets.forEach { ws -> runCatching { ws.cancel() } }
            server.shutdown()
        }
    }

    @Test
    fun backupVault_performsLosslessRoomDatabaseAndWebPwaV2RoundTrip(): Unit = runBlocking<Unit> {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val vault = JarvisVaultDatabase.getInstance(ctx)
        val settingsStore = JarvisSettingsStore.getInstance(ctx)

        // Seed Memories, Guides, Chats, Contacts, Spoken Nicknames, Reminders & Settings
        vault.upsertMemory(
            id = "mem_qa_1",
            fact = "User prefers Warm Cotton light theme on Pixel",
            category = MemoryCategory.PREFERENCES,
            importance = 5
        )
        vault.upsertNavigationGuide("WhatsApp", "read messages", "Open WhatsApp and scroll top chat")
        vault.upsertChatMessage(ChatMessageItem("chat_qa_1", "user", "Namaste Jarvis", 11111L))
        vault.upsertChatMessage(ChatMessageItem("chat_qa_2", "assistant", "Namaste Sir!", 11112L))
        vault.upsertContact(
            ContactRecord(
                id = "ct_qa_1",
                name = "Alex Sharma",
                phone = "+919876543210",
                nickname = "Boss"
            )
        )
        vault.upsertAlias("Boss", "Alex Sharma", "+919876543210")
        vault.upsertReminder(ReminderItem("rem_qa_1", "Deploy Release APK", notes = "After 5 gates"))

        settingsStore.updateAndPersist {
            it.copy(
                language = AssistantLanguage.BENGLISH,
                themeMode = JarvisThemeMode.DARK,
                autoScreenVisionEnabled = true,
                pcBridgeUrl = "http://192.168.1.77:8765",
                pcBridgeToken = "qa-token-xyz"
            )
        }

        val exportedJson = BackupVaultManager.buildBackupJson(
            settings = settingsStore.current,
            memories = vault.memories.value,
            guides = vault.navigationGuides.value,
            chats = vault.chatMessages.value,
            contacts = vault.contacts.value,
            aliases = vault.contactAliases.value,
            reminders = vault.reminders.value
        )

        // Verify Web PWA v2 JSON parity keys
        val root = JSONObject(exportedJson)
        assertEquals("JARVIS_AI_ASSISTANT", root.getString("app"))
        assertEquals(2, root.getInt("version"))
        val storage = root.getJSONObject("storage")
        assertTrue(storage.has("jarvis_memory_bank_v2"))
        assertTrue(storage.has("jarvis_spoken_contact_aliases_v1"))
        assertTrue(storage.has("jarvis_auto_screen_vision_v1"))

        // Wipe DB tables and reset settings
        vault.deleteMemory("mem_qa_1")
        vault.clearChatHistory()
        vault.clearDeviceSyncedContacts()
        vault.deleteContact("ct_qa_1")
        vault.contactAliases.value.forEach { vault.deleteAlias(it.id) }
        vault.reminders.value.forEach { vault.deleteReminder(it.id) }
        vault.navigationGuides.value.forEach { vault.deleteNavigationGuide(it.id) }
        settingsStore.updateAndPersist { JarvisSettings() }

        assertTrue(vault.memories.value.none { it.id == "mem_qa_1" })
        assertTrue(vault.chatMessages.value.isEmpty())

        // Restore from exported JSON & assert 100% lossless roundtrip
        val importedCount = BackupVaultManager.importFromRawJson(exportedJson, settingsStore, vault)
        assertTrue(importedCount >= 6)
        assertTrue(vault.memories.value.any { it.id == "mem_qa_1" && it.importance == 5 })
        // Verify visible chat archive preserves Conversation History while clearing chat window
        assertEquals(2, vault.chatMessages.value.size)
        assertEquals(2, vault.historyMessages.value.size)
        vault.archiveActiveChatView()
        assertTrue(vault.chatMessages.value.isEmpty())
        assertEquals(2, vault.historyMessages.value.size)
        assertTrue(vault.historyMessages.value.all { it.isArchivedFromChat })

        vault.clearChatHistory()
        assertTrue(vault.chatMessages.value.isEmpty())
        assertTrue(vault.historyMessages.value.isEmpty())

        assertTrue(vault.contacts.value.any { it.name == "Alex Sharma" && it.nickname == "Boss" })
        assertTrue(vault.contactAliases.value.any { it.alias == "Boss" })
        assertTrue(vault.reminders.value.any { it.id == "rem_qa_1" })
        assertEquals(AssistantLanguage.BENGLISH, settingsStore.current.language)
        assertEquals(JarvisThemeMode.DARK, settingsStore.current.themeMode)
        assertTrue(settingsStore.current.autoScreenVisionEnabled)
    }

    @Test
    fun pcCompanionClient_discoversToolsRelaysScreenshotsAndHandlesUnauthorizedError(): Unit = runBlocking<Unit> {
        val server = MockWebServer()
        val authSeen = CopyOnWriteArrayList<String>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                authSeen.add(request.getHeader("X-Bridge-Token").orEmpty())
                if (request.getHeader("X-Bridge-Token") != "valid-pc-secret") {
                    return MockResponse().setResponseCode(401).setBody("""{"error":"Unauthorized"}""")
                }
                return when {
                    request.path == "/health" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"ok":true,"version":"4.4.0","hostname":"JARVIS-WORKSTATION","platform":"Windows"}""")
                    request.path == "/mcp" && request.method == "POST" -> {
                        val reqJson = JSONObject(request.body.readUtf8())
                        when (reqJson.optString("method")) {
                            "tools/list" -> MockResponse().setResponseCode(200).setBody(
                                """{"jsonrpc":"2.0","id":1,"result":{"tools":[{"name":"take_screenshot","description":"Capture desktop","inputSchema":{"type":"OBJECT"}},{"name":"open_app","description":"Open PC app","inputSchema":{"type":"OBJECT"}}]}}"""
                            )
                            "tools/call" -> MockResponse().setResponseCode(200).setBody(
                                """{"jsonrpc":"2.0","id":2,"result":{"isError":false,"content":[{"type":"text","text":"Screenshot captured"},{"type":"image","data":"iVBORw0KGgoAAAANS","mimeType":"image/jpeg"}]}}"""
                            )
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()

        try {
            val client = PcCompanionClient()
            val capturedScreenshots = CopyOnWriteArrayList<Pair<String, String>>()
            client.onPcScreenshotCaptured = { b64, tool -> capturedScreenshots.add(b64 to tool) }

            val baseUrl = server.url("/").toString().trimEnd('/')

            // Unauthorized token handled cleanly
            val badHealth = client.checkHealthAndDiscoverTools(baseUrl, "wrong-token")
            assertFalse(badHealth.connected)
            assertTrue(badHealth.lastError.contains("401"))

            // Valid token health + dynamic MCP tool discovery
            val okHealth = client.checkHealthAndDiscoverTools(baseUrl, "valid-pc-secret")
            assertTrue(okHealth.connected)
            assertEquals("JARVIS-WORKSTATION", okHealth.hostname)
            assertEquals(2, okHealth.toolCount)

            // Execute tool returning desktop screenshot -> relays image without leaking giant blob
            val toolOutcome = client.executeTool(baseUrl, "valid-pc-secret", "pc_take_screenshot", JSONObject())
            assertTrue(toolOutcome.optBoolean("ok", false))
            assertTrue(toolOutcome.optBoolean("imageForwardedToVision", false))
            assertEquals(1, capturedScreenshots.size)
            assertEquals("iVBORw0KGgoAAAANS", capturedScreenshots.first().first)
            assertEquals("take_screenshot", capturedScreenshots.first().second)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun offlineFallback_switchesCleanlyOnNetworkDropAndRecoversOnReconnect() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tts = OfflineTtsManager(ctx)
        val transitions = CopyOnWriteArrayList<Boolean>()

        val manager = OfflineSpeechFallbackManager(
            appContext = ctx,
            offlineTts = tts,
            callbacks = object : OfflineSpeechCallbacks {
                override fun onConnectivityChanged(isOnline: Boolean) {
                    transitions.add(isOnline)
                }
                override fun onPartialTranscript(text: String) = Unit
                override fun onFinalUtterance(text: String) = Unit
                override fun onAudioRms(normalizedLevel: Float) = Unit
                override fun onOfflineStatus(status: String) = Unit
            }
        )

        try {
            // Simulate network drop while session active
            manager.simulateConnectivityChangeForTest(false)
            assertFalse(manager.isOnline.value)
            manager.startOfflineLoop(AssistantLanguage.HINGLISH, announceSwitch = false)
            assertTrue(manager.isFallbackActive.value)

            // Verify offline hardware command parsing continues working
            val parsed = OfflineCommandRouter.parse("Maa ko call karo", AssistantLanguage.HINGLISH)
            assertNotNull(parsed)
            assertEquals("make_phone_call", parsed!!.toolName)

            // Simulate connectivity restore -> cleanly tears down offline loop
            manager.simulateConnectivityChangeForTest(true)
            assertTrue(manager.isOnline.value)
            manager.stopOfflineLoop()
            assertFalse(manager.isFallbackActive.value)
            assertEquals(listOf(false, true), transitions.takeLast(2))
        } finally {
            manager.release()
            tts.shutdown()
        }
    }

    @Test
    fun accessibilityContactsKeySanitizationAndLiveSetupTools_passCleanly(): Unit = runBlocking<Unit> {
        // 1. Accessibility Tree Pruner on noisy YouTube/WhatsApp hierarchy
        val noisyTree = (1..60).map { i ->
            RawUiNode(
                index = i,
                text = if (i % 10 == 0) "Action Button $i" else "",
                desc = if (i == 5) "Search YouTube" else "",
                resourceId = "com.google.android.youtube:id/item_$i",
                role = if (i % 10 == 0) "android.widget.Button" else "android.widget.FrameLayout",
                clickable = (i % 10 == 0 || i == 5),
                editable = (i == 5),
                scrollable = false,
                checked = false,
                focused = false,
                left = 20,
                top = i * 30,
                right = 1000,
                bottom = i * 30 + 25
            )
        }
        val pruned = AccessibilityTreePruner.prune("com.google.android.youtube", 1080, 2400, noisyTree, maxNodes = 25)
        assertTrue(pruned.nodes.size <= 25)
        assertTrue(pruned.nodes.any { it.desc == "Search YouTube" && it.flags.contains("E") })
        assertTrue(pruned.toCompactJson().getBoolean("ok"))

        // 2. ContactResolver fuzzy + partial + wipe check
        val contacts = listOf(
            ContactRecord("1", "Sourav Ganguly", "+919831001122", nickname = "Dada"),
            ContactRecord("2", "Priya Sharma", "+919822334455")
        )
        assertEquals("1", ContactResolver.resolve("Dada", contacts, emptyList()).first().contact.id)
        assertEquals("2", ContactResolver.resolve("Priya", contacts, emptyList()).first().contact.id)

        // 3. Gemini API key sanitization + format checks + synchronous persistence
        assertEquals("AIzaSyCleanKey1234", JarvisSettings.sanitizeGeminiApiKey("  \"AIzaSyCleanKey1234\"  "))
        assertTrue(JarvisSettings.isValidGeminiApiKeyFormat("AIzaSyCleanKey1234"))
        assertFalse(JarvisSettings.isValidGeminiApiKeyFormat("short"))
        assertFalse(JarvisSettings.isValidGeminiApiKeyFormat("bad key spaces"))

        // 4. Live setup tools keep functionDeclarations & googleSearch mutually exclusive
        val withDecls = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "Test",
            functionDeclarations = AssistantPersonality.buildFunctionDeclarations(true, true),
            webSearchEnabled = true
        ).getJSONObject("setup").getJSONArray("tools")
        assertEquals(1, withDecls.length())
        assertTrue(withDecls.getJSONObject(0).has("functionDeclarations"))
        assertFalse(withDecls.getJSONObject(0).has("googleSearch"))

        val searchOnly = GeminiLiveClient.buildSetupPayload(
            systemInstruction = "Test",
            functionDeclarations = org.json.JSONArray(),
            webSearchEnabled = true
        ).getJSONObject("setup").getJSONArray("tools")
        assertEquals(1, searchOnly.length())
        assertTrue(searchOnly.getJSONObject(0).has("googleSearch"))

        // 5. Offline command router expanded intents
        assertEquals("clear_recent_apps", OfflineCommandRouter.parse("clear recent apps", AssistantLanguage.ENGLISH)?.toolName)
        assertEquals("search_youtube", OfflineCommandRouter.parse("search youtube for lo-fi", AssistantLanguage.ENGLISH)?.toolName)
        assertEquals("screen_action", OfflineCommandRouter.parse("go back", AssistantLanguage.ENGLISH)?.toolName)
    }

    @Test
    fun geminiLiveClient_haltsImmediatelyOnMissingKeyWithoutInfiniteReconnectLoop() {
        val states = CopyOnWriteArrayList<LiveConnectionState>()
        val client = GeminiLiveClient(
            callbacks = object : GeminiLiveCallbacks {
                override fun onStateChanged(state: LiveConnectionState, detail: String) {
                    states.add(state)
                }
                override fun onAudioOutput(pcm24kBytes: ByteArray) = Unit
                override fun onBargeInInterrupted() = Unit
                override fun onUserTranscript(text: String) = Unit
                override fun onAssistantTranscript(text: String, turnComplete: Boolean) = Unit
                override suspend fun onToolCall(toolName: String, args: JSONObject): JSONObject = JSONObject()
            }
        )
        try {
            client.connect(
                apiKey = "   ",
                systemInstruction = "Be concise",
                functionDeclarations = org.json.JSONArray(),
                webSearchEnabled = true,
                visionEnabled = false
            )
            assertEquals(listOf(LiveConnectionState.AUTH_ERROR), states)
            assertFalse(states.contains(LiveConnectionState.RECONNECTING))

            val defSettings = JarvisSettings()
            assertFalse(defSettings.pcBridgeAutoConnect)
            assertFalse(defSettings.allTimeBgVoice)
        } finally {
            client.shutdown()
        }
    }

    @Test
    fun spokenRepliesNormalizationAndAttachmentVault_workReliably(): Unit = runBlocking<Unit> {
        val ctx = ApplicationProvider.getApplicationContext<Context>()

        // 1. Speech normalization strips code blocks, markdown symbols, and URLs cleanly
        val rawMarkdown = """
            Namaste Sir, **yeh raha** [guide](https://example.com/docs):
            ```kotlin
            println("skip this code block")
            ```
            Visit https://jarvis.local/help for more details!
        """.trimIndent()
        val spoken = CallerIntelligencePipeline.normalizeTextForSpeech(rawMarkdown, maxChars = 650)
        assertTrue(spoken.contains("Namaste Sir, yeh raha guide:"))
        assertTrue(spoken.contains("code snippet"))
        assertTrue(spoken.contains("Visit link for more details!"))
        assertFalse(spoken.contains("println"))
        assertFalse(spoken.contains("https://"))
        assertFalse(spoken.contains("**"))

        // 2. Empty input returns false immediately without hanging
        assertFalse(
            CallerIntelligencePipeline.getInstance(ctx)
                .speakAndAwaitCompletion("   ", AssistantLanguage.HINGLISH.bcp47, forInAppAssistant = true)
        )

        // 3. Video + thumbnail persistence in JarvisVaultDatabase & ChatMessageItem metadata helpers
        val cacheDir = File(ctx.cacheDir, "qa_media_test").apply { mkdirs() }
        val tempVid = File(cacheDir, "sample.mp4").apply { writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03)) }
        val tempThumb = File(cacheDir, "sample_thumb.jpg").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())) }

        val attachment = PendingChatAttachment(
            kind = "video",
            mimeType = "video/mp4",
            localFilePath = tempVid.absolutePath,
            thumbnailFilePath = tempThumb.absolutePath,
            fileName = "sample.mp4",
            sizeBytes = 4L,
            durationSec = 9
        )
        assertTrue(attachment.isVideo)

        val vault = JarvisVaultDatabase.getInstance(ctx)
        val session = vault.createSession(title = "Video QA", isTitleCustom = false)
        val (savedMediaPath, savedThumbPath) = vault.savePendingAttachmentFiles(
            sessionId = session.id,
            messageId = "u_vid_1",
            attachment = attachment
        )
        assertNotNull(savedMediaPath)
        assertNotNull(savedThumbPath)
        assertTrue(File(savedMediaPath!!).exists())
        assertTrue(File(savedThumbPath!!).exists())

        val metaJson = JSONObject().apply {
            put("attachmentKind", "video")
            put("attachmentMimeType", "video/mp4")
            put("durationSec", 9)
            put("sizeBytes", 4L)
            put("thumbnailPath", savedThumbPath)
        }.toString()
        val chatItem = ChatMessageItem(
            id = "u_vid_1",
            role = "user",
            text = "Analyze this clip",
            sessionId = session.id,
            mediaUri = savedMediaPath,
            metadataJson = metaJson
        )
        assertTrue(chatItem.isVideoAttachment())
        assertEquals("video/mp4", chatItem.resolvedMediaMimeType())
        assertEquals(9, chatItem.resolvedVideoDurationSec())
        assertEquals(4L, chatItem.resolvedMediaSizeBytes())
        assertEquals(savedThumbPath, chatItem.resolvedThumbnailPath())

        vault.deleteSessionPermanently(session.id)
        tempVid.delete()
        tempThumb.delete()
        Unit
    }
}
