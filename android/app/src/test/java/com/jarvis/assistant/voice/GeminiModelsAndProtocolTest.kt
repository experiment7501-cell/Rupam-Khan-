package com.jarvis.assistant.voice

import com.jarvis.assistant.data.CompanionToolSchema
import com.jarvis.assistant.data.LiveConnectionState
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Regression test suite verifying Gemini v1beta model identifiers, strict OpenAPI tool schema
 * compliance (no empty OBJECT properties), thought-part filtering, and Live model fallback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GeminiModelsAndProtocolTest {

    @Test
    fun configuredModelLists_useOnlyRealActiveGeminiV1BetaModels() {
        val allModels = AssistantPersonality.LIVE_MODEL_CANDIDATES +
            AssistantPersonality.CHAT_MODEL_CANDIDATES +
            AssistantPersonality.AUTO_REPLY_MODEL_CANDIDATES +
            AssistantPersonality.WEB_SEARCH_MODEL_CANDIDATES +
            AssistantPersonality.TTS_MODEL_CANDIDATES +
            AssistantPersonality.TRANSCRIBE_MODEL_CANDIDATES

        assertEquals("gemini-4-hydrogen", AssistantPersonality.ModelConfig.PRIMARY_MODEL)
        assertEquals("gemini-4-hydrogen", AssistantPersonality.ModelConfig.HYDROGEN_PRIMARY_MODEL)
        assertEquals("gemini-3.5-flash-lite", AssistantPersonality.ModelConfig.FAST_FALLBACK_MODEL)
        assertEquals("gemini-3.1-flash-lite", AssistantPersonality.ModelConfig.LITE_COMPAT_FALLBACK_MODEL)
        assertEquals("models/gemini-2.5-flash-native-audio-preview-12-2025", AssistantPersonality.LIVE_MODEL_ID)
        assertTrue(AssistantPersonality.LIVE_MODEL_CANDIDATES.any { it.contains("native-audio") })
        assertEquals("gemini-4-hydrogen", AssistantPersonality.PRIMARY_CHAT_MODEL)
        assertEquals("gemini-3.5-flash-lite", AssistantPersonality.FALLBACK_CHAT_MODEL)
        assertTrue(AssistantPersonality.CHAT_MODEL_CANDIDATES.contains("gemini-4-hydrogen"))
        assertTrue(AssistantPersonality.CHAT_MODEL_CANDIDATES.contains("gemini-3.5-flash-lite"))
        assertFalse(AssistantPersonality.CHAT_MODEL_CANDIDATES.contains("gemini-2.5-flash"))
        assertFalse(AssistantPersonality.WEB_SEARCH_MODEL_CANDIDATES.contains("gemini-2.5-flash"))
        assertTrue(AssistantPersonality.TTS_MODEL_CANDIDATES.contains("gemini-2.5-flash-preview-tts"))
        assertTrue(AssistantPersonality.TTS_MODEL_CANDIDATES.contains("gemini-2.5-pro-preview-tts"))

        val retiredLiveSlug = "gemini-2.0-" + "flash-live-001"
        allModels.forEach { model ->
            assertFalse("Retired 2.0-flash-live model must never appear: $model", model.contains(retiredLiveSlug))
            assertFalse("Invalid legacy/fictional model found: $model", model.contains("3.5-transcribe"))
        }
    }

    @Test
    fun autoReplyTriageAndZeroLeakGuard_enforcesConservativeSafetyAndZeroLeakRules() {
        val config = com.jarvis.assistant.autoreply.UserPersonalizationConfig(
            userName = "Rupam",
            assistantName = "JARVIS",
            confidenceThreshold = 0.78f
        )

        // 1. Zero-Leak Error Guard must reject API errors, HTTP codes, stack traces, JSON fragments, and empty strings
        assertFalse(com.jarvis.assistant.autoreply.CallerIntelligencePipeline.isSafeOutgoingReplyText(""))
        assertFalse(com.jarvis.assistant.autoreply.CallerIntelligencePipeline.isSafeOutgoingReplyText("HTTP 429 Too Many Requests: RESOURCE_EXHAUSTED"))
        assertFalse(com.jarvis.assistant.autoreply.CallerIntelligencePipeline.isSafeOutgoingReplyText("java.net.SocketTimeoutException: timeout"))
        assertFalse(com.jarvis.assistant.autoreply.CallerIntelligencePipeline.isSafeOutgoingReplyText("{\"decision\":\"AUTO_SEND\",\"replyText\":\"hello\"}"))
        assertTrue(
            com.jarvis.assistant.autoreply.CallerIntelligencePipeline.isSafeOutgoingReplyText(
                "Namaste! Main JARVIS hoon, Rupam Sir abhi busy hain—kya main unke liye koi message note kar loon?"
            )
        )

        // 2. Deterministic risk flags & conservative triage gating must downgrade financial/commitment requests to DRAFT_ONLY
        val moneyFlags = com.jarvis.assistant.autoreply.CallerIntelligencePipeline.detectDeterministicRiskFlags(
            senderName = "Abhi",
            message = "Bhai 5000 rs GPay kar de urgent",
            isGroupConversation = false
        )
        assertTrue(moneyFlags.contains("MONEY_UPI"))

        val gatedMoney = com.jarvis.assistant.autoreply.CallerIntelligencePipeline.applyConservativeTriageGating(
            rawResult = com.jarvis.assistant.autoreply.MessageAnalysisResult(
                shouldSkip = false,
                intent = "financial",
                urgency = "urgent",
                relationship = "friend",
                detectedLanguage = "hinglish",
                replyText = "Main Rupam Sir ko inform kar deta hoon.",
                decision = "AUTO_SEND",
                confidence = 0.92f
            ),
            deterministicRiskFlags = moneyFlags,
            contactRule = null,
            config = config
        )
        assertEquals("DRAFT_ONLY", gatedMoney.decision)
        assertTrue(gatedMoney.riskFlags.contains("MONEY_UPI"))

        // 3. OTP / Security messages must strictly resolve to IGNORE
        val otpFlags = com.jarvis.assistant.autoreply.CallerIntelligencePipeline.detectDeterministicRiskFlags(
            senderName = "VK-HDFCBK",
            message = "Your OTP is 482910 for login verification. Do not share.",
            isGroupConversation = false
        )
        assertTrue(otpFlags.contains("OTP_SECURITY"))
        val gatedOtp = com.jarvis.assistant.autoreply.CallerIntelligencePipeline.applyConservativeTriageGating(
            rawResult = com.jarvis.assistant.autoreply.MessageAnalysisResult(
                shouldSkip = false,
                intent = "otp",
                urgency = "low",
                relationship = "unknown",
                detectedLanguage = "english",
                replyText = "Noted",
                decision = "AUTO_SEND",
                confidence = 0.95f
            ),
            deterministicRiskFlags = otpFlags,
            contactRule = null,
            config = config
        )
        assertTrue(gatedOtp.shouldSkip)
        assertEquals("IGNORE", gatedOtp.decision)
    }

    @Test
    fun functionDeclarations_neverEmitEmptyObjectProperties() {
        val mcpTools = listOf(
            CompanionToolSchema(
                name = "empty_args_tool",
                description = "Zero arg MCP tool",
                inputSchemaJson = """{"type":"object","properties":{}}"""
            ),
            CompanionToolSchema(
                name = "nested_empty_obj_tool",
                description = "Tool with nested empty object",
                inputSchemaJson = """{"type":"object","properties":{"meta":{"type":"object","properties":{}},"title":{"type":"string"}},"required":["title","nonexistent_key"]}"""
            )
        )
        val decls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            pcTools = mcpTools,
            webSearchEnabled = true
        )
        assertTrue(decls.length() >= 20)

        var sawZeroArgBuiltin = false
        var sawEmptyMcpTool = false
        for (i in 0 until decls.length()) {
            val fnObj = decls.getJSONObject(i)
            val name = fnObj.getString("name")
            if (name in setOf("clear_recent_apps", "get_device_status", "get_jarvis_self_status")) {
                sawZeroArgBuiltin = true
                assertFalse(
                    "Zero-arg tool '$name' must omit parameters instead of sending empty OBJECT",
                    fnObj.has("parameters")
                )
            }
            if (name == "pc_empty_args_tool") {
                sawEmptyMcpTool = true
                assertFalse(
                    "Empty-schema MCP tool must omit parameters instead of sending empty OBJECT",
                    fnObj.has("parameters")
                )
            }
            if (fnObj.has("parameters")) {
                assertNoEmptyObjectNodes(name, fnObj.getJSONObject("parameters"))
            }
        }
        assertTrue(sawZeroArgBuiltin)
        assertTrue(sawEmptyMcpTool)
    }

    @Test
    fun autoReplyBriefingTools_haveValidNonEmptyOpenApiSchemas() {
        val decls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true,
            pcTools = emptyList(),
            webSearchEnabled = true
        )
        val byName = mutableMapOf<String, JSONObject>()
        for (i in 0 until decls.length()) {
            val fn = decls.getJSONObject(i)
            byName[fn.getString("name")] = fn
        }

        val reportTool = byName["get_autoreply_activity_report"]
        assertTrue("get_autoreply_activity_report must be declared", reportTool != null)
        val reportParams = reportTool!!.getJSONObject("parameters")
        assertNoEmptyObjectNodes("get_autoreply_activity_report", reportParams)
        assertEquals("OBJECT", reportParams.getString("type"))
        val reportProps = reportParams.getJSONObject("properties")
        assertTrue(reportProps.has("scope"))
        assertTrue(reportProps.has("contact_or_app_filter"))
        val reportEnum = reportProps.getJSONObject("scope").getJSONArray("enum")
        val reportEnumValues = (0 until reportEnum.length()).map { reportEnum.getString(it) }
        assertEquals(listOf("unbriefed", "today", "recent"), reportEnumValues)
        assertEquals("scope", reportParams.getJSONArray("required").getString(0))

        val markTool = byName["mark_autoreply_briefed"]
        assertTrue("mark_autoreply_briefed must be declared", markTool != null)
        val markParams = markTool!!.getJSONObject("parameters")
        assertNoEmptyObjectNodes("mark_autoreply_briefed", markParams)
        assertEquals("OBJECT", markParams.getString("type"))
        val markProps = markParams.getJSONObject("properties")
        assertTrue(markProps.has("scope"))
        val markEnum = markProps.getJSONObject("scope").getJSONArray("enum")
        val markEnumValues = (0 until markEnum.length()).map { markEnum.getString(it) }
        assertEquals(listOf("all_unbriefed", "latest_batch"), markEnumValues)
        assertEquals("scope", markParams.getJSONArray("required").getString(0))
    }

    private fun assertNoEmptyObjectNodes(toolName: String, schemaNode: JSONObject) {
        val type = schemaNode.optString("type", "")
        if (type == "OBJECT") {
            val props = schemaNode.optJSONObject("properties")
            assertTrue(
                "Tool '$toolName' has OBJECT node with empty properties",
                props != null && props.length() > 0
            )
            if (props != null) {
                val keys = props.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val child = props.optJSONObject(key)
                    if (child != null) {
                        assertNoEmptyObjectNodes("$toolName.$key", child)
                    }
                }
                val req = schemaNode.optJSONArray("required")
                if (req != null) {
                    for (j in 0 until req.length()) {
                        val reqKey = req.getString(j)
                        assertTrue(
                            "Tool '$toolName' required key '$reqKey' missing from properties",
                            props.has(reqKey)
                        )
                    }
                }
            }
        }
        val items = schemaNode.optJSONObject("items")
        if (items != null) {
            assertNoEmptyObjectNodes("$toolName[]", items)
        }
    }

    @Test
    fun geminiLiveClient_filtersThoughtPartsAndFallsBackOnModelRejection() {
        val server = MockWebServer()
        val setupModelsSeen = CopyOnWriteArrayList<String>()
        val assistantTranscripts = CopyOnWriteArrayList<String>()
        val serverSockets = CopyOnWriteArrayList<WebSocket>()
        val turnDoneLatch = CountDownLatch(1)

        // First socket: reject primary model with 1008 before setupComplete
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverSockets.add(webSocket)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val model = JSONObject(text).optJSONObject("setup")?.optString("model").orEmpty()
                    if (model.isNotEmpty()) setupModelsSeen.add(model)
                    webSocket.close(1008, "models/test is not found for API version v1beta")
                }
            })
        )

        // Second socket: accept fallback model, emit a thought part + real outputTranscription + turnComplete
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverSockets.add(webSocket)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val model = JSONObject(text).optJSONObject("setup")?.optString("model").orEmpty()
                    if (model.isNotEmpty()) {
                        setupModelsSeen.add(model)
                        webSocket.send("""{"setupComplete":{}}""")
                        webSocket.send(
                            """{
                                "serverContent": {
                                    "modelTurn": {
                                        "parts": [
                                            {"text": "INTERNAL_THOUGHT_SHOULD_BE_HIDDEN", "thought": true},
                                            {"text": "Hello Sir"}
                                        ]
                                    },
                                    "turnComplete": true
                                }
                            }""".trimIndent()
                        )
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
                override fun onAssistantTranscript(text: String, turnComplete: Boolean) {
                    if (text.isNotBlank()) assistantTranscripts.add(text)
                    if (turnComplete) turnDoneLatch.countDown()
                }
                override suspend fun onToolCall(toolName: String, args: JSONObject): JSONObject = JSONObject()
            },
            wsUrlOverride = wsUrl
        )

        try {
            client.connect(
                apiKey = "AIzaSyTestFallbackKey12345",
                systemInstruction = "Be concise",
                functionDeclarations = JSONArray(),
                webSearchEnabled = false
            )
            assertTrue("Expected fallback socket to finish turn", turnDoneLatch.await(8, TimeUnit.SECONDS))
            assertEquals(2, setupModelsSeen.size)
            assertEquals(AssistantPersonality.LIVE_MODEL_CANDIDATES[0], setupModelsSeen[0])
            assertEquals(AssistantPersonality.LIVE_MODEL_CANDIDATES[1], setupModelsSeen[1])
            assertTrue(assistantTranscripts.any { it.contains("Hello Sir") })
            assertFalse(
                "Internal thought part leaked into live transcript: $assistantTranscripts",
                assistantTranscripts.any { it.contains("INTERNAL_THOUGHT_SHOULD_BE_HIDDEN") }
            )
        } finally {
            client.shutdown()
            serverSockets.forEach { ws ->
                runCatching { ws.close(1000, "test complete") }
                runCatching { ws.cancel() }
            }
            Thread.sleep(100)
            runCatching { server.shutdown() }
        }
    }
}
