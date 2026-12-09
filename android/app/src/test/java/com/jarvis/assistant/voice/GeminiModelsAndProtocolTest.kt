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
            AssistantPersonality.WEB_SEARCH_MODEL_CANDIDATES +
            AssistantPersonality.TTS_MODEL_CANDIDATES +
            AssistantPersonality.TRANSCRIBE_MODEL_CANDIDATES

        assertTrue(AssistantPersonality.LIVE_MODEL_ID.startsWith("models/gemini-2.5-flash-native-audio"))
        assertEquals("gemini-2.5-flash", AssistantPersonality.PRIMARY_CHAT_MODEL)
        assertEquals("gemini-2.5-flash-lite", AssistantPersonality.FALLBACK_CHAT_MODEL)
        assertTrue(AssistantPersonality.TTS_MODEL_CANDIDATES.contains("gemini-2.5-flash-preview-tts"))

        allModels.forEach { model ->
            assertFalse("Invalid legacy/fictional model found: $model", model.contains("gemini-4"))
            assertFalse("Invalid legacy/fictional model found: $model", model.contains("hydrogen"))
            assertFalse("Invalid legacy/fictional model found: $model", model.contains("3.8-flash"))
            assertFalse("Invalid legacy/fictional model found: $model", model.contains("3.5-transcribe"))
            assertFalse("Invalid unprefixed/broken 3.1-flash-lite found: $model", model == "gemini-3.1-flash-lite")
        }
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
