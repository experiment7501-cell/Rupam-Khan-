package com.jarvis.assistant.voice

import android.util.Base64
import com.jarvis.assistant.data.LiveConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

interface GeminiLiveCallbacks {
    fun onStateChanged(state: LiveConnectionState, detail: String = "")
    fun onAudioOutput(pcm24kBytes: ByteArray)
    fun onBargeInInterrupted()
    fun onUserTranscript(text: String)
    fun onAssistantTranscript(text: String, turnComplete: Boolean)
    suspend fun onToolCall(toolName: String, args: JSONObject): JSONObject
}

/**
 * Pure-Kotlin OkHttp WebSocket client for Gemini Live (`BidiGenerateContent`).
 * Direct Gemini API key connection (`models/gemini-4-live`, prebuilt voice `"Puck"`),
 * supporting bidirectional PCM audio, live JPEG camera/screen frames, transcriptions,
 * instant barge-in signals, function-calling roundtrips, and exponential backoff reconnect.
 */
class GeminiLiveClient(
    private val callbacks: GeminiLiveCallbacks,
    private val infiniteReconnectForCall: Boolean = false,
    private val wsUrlOverride: String? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var webSocket: WebSocket? = null

    private val intentionallyClosed = AtomicBoolean(true)
    private val setupComplete = AtomicBoolean(false)
    private val reconnectAttempts = AtomicInteger(0)
    private var reconnectJob: Job? = null

    @Volatile
    private var activeApiKey: String = ""

    @Volatile
    private var activeSystemInstruction: String = ""

    @Volatile
    private var activeFunctionDeclarations: JSONArray = JSONArray()

    @Volatile
    private var activeWebSearchEnabled: Boolean = true

    fun connect(
        apiKey: String,
        systemInstruction: String,
        functionDeclarations: JSONArray,
        webSearchEnabled: Boolean
    ) {
        val cleanKey = apiKey.trim()
        if (cleanKey.length < 20) {
            callbacks.onStateChanged(
                LiveConnectionState.ERROR,
                "Add your Gemini API Key in Settings to start a live voice call."
            )
            return
        }

        activeApiKey = cleanKey
        activeSystemInstruction = systemInstruction
        activeFunctionDeclarations = functionDeclarations
        activeWebSearchEnabled = webSearchEnabled
        intentionallyClosed.set(false)
        setupComplete.set(false)
        reconnectAttempts.set(0)
        reconnectJob?.cancel()

        openSocketInternal()
    }

    fun disconnect() {
        intentionallyClosed.set(true)
        setupComplete.set(false)
        reconnectJob?.cancel()
        reconnectJob = null
        val activeWs = webSocket
        webSocket = null
        try {
            activeWs?.close(1000, "User ended session")
        } catch (_: Exception) {
        }
        try {
            activeWs?.cancel()
        } catch (_: Exception) {
        }
        okHttp.dispatcher.cancelAll()
        okHttp.connectionPool.evictAll()
        callbacks.onStateChanged(LiveConnectionState.IDLE)
    }

    fun shutdown() {
        disconnect()
        scope.cancel()
        okHttp.dispatcher.executorService.shutdown()
    }

    fun sendPcmAudioChunk(pcm16kMono: ByteArray) {
        if (!setupComplete.get() || pcm16kMono.isEmpty()) return
        val ws = webSocket ?: return
        val b64 = Base64.encodeToString(pcm16kMono, Base64.NO_WRAP)
        val payload = buildRealtimeAudioPayload(b64)
        ws.send(payload.toString())
    }

    fun sendVisionJpegFrame(base64Jpeg: String) {
        if (!setupComplete.get() || base64Jpeg.isBlank()) return
        val ws = webSocket ?: return
        val payload = buildRealtimeImagePayload(base64Jpeg)
        ws.send(payload.toString())
    }

    fun sendUserTextTurn(text: String) {
        if (!setupComplete.get() || text.isBlank()) return
        val ws = webSocket ?: return
        val payload = JSONObject().apply {
            put(
                "clientContent",
                JSONObject().apply {
                    put(
                        "turns",
                        JSONArray().put(
                            JSONObject().apply {
                                put("role", "user")
                                put("parts", JSONArray().put(JSONObject().put("text", text)))
                            }
                        )
                    )
                    put("turnComplete", true)
                }
            )
        }
        ws.send(payload.toString())
    }

    private fun openSocketInternal() {
        try {
            webSocket?.cancel()
        } catch (_: Exception) {
        }
        setupComplete.set(false)
        callbacks.onStateChanged(
            if (reconnectAttempts.get() > 0) LiveConnectionState.RECONNECTING else LiveConnectionState.CONNECTING
        )

        val url = wsUrlOverride?.takeIf { it.isNotBlank() }
            ?: "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$activeApiKey"
        val req = Request.Builder().url(url).build()

        webSocket = okHttp.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(ws: WebSocket, response: Response) {
                    if (intentionallyClosed.get()) {
                        ws.cancel()
                        return
                    }
                    reconnectAttempts.set(0)
                    val setupPayload = buildSetupPayload(
                        systemInstruction = activeSystemInstruction,
                        functionDeclarations = activeFunctionDeclarations,
                        webSearchEnabled = activeWebSearchEnabled
                    )
                    ws.send(setupPayload.toString())
                }

                override fun onMessage(ws: WebSocket, text: String) {
                    if (intentionallyClosed.get()) return
                    handleServerMessage(ws, text)
                }

                override fun onMessage(ws: WebSocket, bytes: ByteString) {
                    if (intentionallyClosed.get()) return
                    handleServerMessage(ws, bytes.utf8())
                }

                override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                    ws.close(1000, null)
                }

                override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                    setupComplete.set(false)
                    if (!intentionallyClosed.get()) {
                        scheduleReconnect("Connection closed ($code): $reason")
                    }
                }

                override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                    setupComplete.set(false)
                    val httpCode = response?.code ?: 0
                    if (httpCode in listOf(400, 401, 403)) {
                        intentionallyClosed.set(true)
                        callbacks.onStateChanged(
                            LiveConnectionState.ERROR,
                            "Gemini API key rejected (HTTP $httpCode). Check Settings."
                        )
                        return
                    }
                    if (!intentionallyClosed.get()) {
                        scheduleReconnect(t.message ?: "Network error")
                    }
                }
            }
        )
    }

    private fun scheduleReconnect(reason: String) {
        val attempt = reconnectAttempts.incrementAndGet()
        if (!infiniteReconnectForCall && attempt > 5) {
            intentionallyClosed.set(true)
            callbacks.onStateChanged(LiveConnectionState.ERROR, "Unable to reconnect: $reason")
            return
        }
        val statusMsg = if (infiniteReconnectForCall) {
            "Reconnecting Live audio (attempt $attempt)..."
        } else {
            "Reconnecting ($attempt/5)..."
        }
        callbacks.onStateChanged(LiveConnectionState.RECONNECTING, statusMsg)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            val backoffMs = (1_200L * (1 shl (attempt - 1).coerceAtMost(4))).coerceAtMost(15_000L)
            delay(backoffMs)
            if (!intentionallyClosed.get()) {
                openSocketInternal()
            }
        }
    }

    private fun handleServerMessage(ws: WebSocket, rawJson: String) {
        val msg = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            return
        }

        if (msg.has("setupComplete")) {
            setupComplete.set(true)
            callbacks.onStateChanged(LiveConnectionState.LISTENING, "Live connected")
            return
        }

        val serverContent = msg.optJSONObject("serverContent")
        if (serverContent != null) {
            if (serverContent.optBoolean("interrupted", false)) {
                callbacks.onBargeInInterrupted()
                callbacks.onStateChanged(LiveConnectionState.LISTENING)
            }

            val inputTx = serverContent.optJSONObject("inputTranscription")?.optString("text", "")?.trim().orEmpty()
            if (inputTx.isNotEmpty()) {
                callbacks.onUserTranscript(inputTx)
            }

            val outputTx = serverContent.optJSONObject("outputTranscription")?.optString("text", "")?.trim().orEmpty()
            if (outputTx.isNotEmpty()) {
                callbacks.onAssistantTranscript(outputTx, false)
            }

            val modelTurn = serverContent.optJSONObject("modelTurn")
            val parts = modelTurn?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val inlineData = part.optJSONObject("inlineData")
                    if (inlineData != null) {
                        val mime = inlineData.optString("mimeType", "")
                        val dataB64 = inlineData.optString("data", "")
                        if (mime.startsWith("audio/") && dataB64.isNotEmpty()) {
                            val pcm = try {
                                Base64.decode(dataB64, Base64.DEFAULT)
                            } catch (_: Exception) {
                                null
                            }
                            if (pcm != null && pcm.isNotEmpty()) {
                                callbacks.onStateChanged(LiveConnectionState.SPEAKING)
                                callbacks.onAudioOutput(pcm)
                            }
                        }
                    }
                    val textPart = part.optString("text", "").trim()
                    if (textPart.isNotEmpty()) {
                        callbacks.onAssistantTranscript(textPart, false)
                    }
                }
            }

            if (serverContent.optBoolean("turnComplete", false)) {
                callbacks.onAssistantTranscript("", true)
                callbacks.onStateChanged(LiveConnectionState.LISTENING)
            }
        }

        val toolCall = msg.optJSONObject("toolCall")
        val fnCalls = toolCall?.optJSONArray("functionCalls")
        if (fnCalls != null && fnCalls.length() > 0) {
            callbacks.onStateChanged(LiveConnectionState.THINKING, "Running device action...")
            scope.launch {
                val responses = JSONArray()
                for (i in 0 until fnCalls.length()) {
                    val callObj = fnCalls.optJSONObject(i) ?: continue
                    val callId = callObj.optString("id", "call_$i")
                    val fnName = callObj.optString("name", "")
                    val args = callObj.optJSONObject("args") ?: JSONObject()
                    val resultObj = try {
                        callbacks.onToolCall(fnName, args)
                    } catch (e: Exception) {
                        JSONObject().put("ok", false).put("error", e.message ?: "Tool failed")
                    }
                    responses.put(
                        JSONObject().apply {
                            put("id", callId)
                            put("name", fnName)
                            put("response", resultObj)
                        }
                    )
                }
                val toolResponsePayload = JSONObject().apply {
                    put(
                        "toolResponse",
                        JSONObject().put("functionResponses", responses)
                    )
                }
                ws.send(toolResponsePayload.toString())
            }
        }
    }

    companion object {
        fun buildSetupPayload(
            systemInstruction: String,
            functionDeclarations: JSONArray,
            webSearchEnabled: Boolean
        ): JSONObject {
            val toolsArr = JSONArray()
            if (functionDeclarations.length() > 0) {
                toolsArr.put(JSONObject().put("functionDeclarations", functionDeclarations))
            }
            if (webSearchEnabled) {
                toolsArr.put(JSONObject().put("googleSearch", JSONObject()))
            }

            return JSONObject().apply {
                put(
                    "setup",
                    JSONObject().apply {
                        put("model", AssistantPersonality.LIVE_MODEL_ID)
                        put(
                            "generationConfig",
                            JSONObject().apply {
                                put("responseModalities", JSONArray().put("AUDIO"))
                                put(
                                    "speechConfig",
                                    JSONObject().put(
                                        "voiceConfig",
                                        JSONObject().put(
                                            "prebuiltVoiceConfig",
                                            JSONObject().put("voiceName", AssistantPersonality.LIVE_VOICE_NAME)
                                        )
                                    )
                                )
                            }
                        )
                        put("inputAudioTranscription", JSONObject())
                        put("outputAudioTranscription", JSONObject())
                        put(
                            "realtimeInputConfig",
                            JSONObject().put(
                                "automaticActivityDetection",
                                JSONObject().put("disabled", false)
                            )
                        )
                        put(
                            "systemInstruction",
                            JSONObject().put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", systemInstruction))
                            )
                        )
                        if (toolsArr.length() > 0) {
                            put("tools", toolsArr)
                        }
                    }
                )
            }
        }

        fun buildRealtimeAudioPayload(base64Pcm16k: String): JSONObject {
            return JSONObject().put(
                "realtimeInput",
                JSONObject().put(
                    "audio",
                    JSONObject()
                        .put("mimeType", "audio/pcm;rate=16000")
                        .put("data", base64Pcm16k)
                )
            )
        }

        fun buildRealtimeImagePayload(base64Jpeg: String): JSONObject {
            return JSONObject().put(
                "realtimeInput",
                JSONObject().put(
                    "video",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", base64Jpeg)
                )
            )
        }
    }
}
