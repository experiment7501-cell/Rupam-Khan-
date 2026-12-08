package com.jarvis.assistant.voice

import com.jarvis.assistant.data.ChatMessageItem
import com.jarvis.assistant.data.ToolLogEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class ChatStreamResult(
    val finalText: String,
    val toolLogs: List<ToolLogEntry>,
    val modelUsed: String,
    val error: String? = null
)

/**
 * Direct OkHttp SSE Streaming Chat Client (`gemini-4-hydrogen` with automatic fallback to
 * `gemini-3.1-flash-lite`), supporting multi-turn conversation, multimodal JPEG input,
 * and iterative native Android / PC Companion function-calling rounds.
 */
class GeminiChatClient {

    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun streamChat(
        apiKey: String,
        systemInstruction: String,
        history: List<ChatMessageItem>,
        userPrompt: String,
        attachmentBase64Jpeg: String?,
        functionDeclarations: JSONArray,
        webSearchEnabled: Boolean,
        onTokenDelta: (String) -> Unit,
        onToolExecuted: (ToolLogEntry) -> Unit,
        executeTool: suspend (String, JSONObject) -> JSONObject,
        consumeToolScreenshotBase64: () -> String? = { null }
    ): ChatStreamResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.length < 20) {
            return@withContext ChatStreamResult(
                finalText = "",
                toolLogs = emptyList(),
                modelUsed = "",
                error = "Gemini API Key is not configured yet. Open Settings -> Gemini API Key to add your key."
            )
        }

        val contents = JSONArray()
        history.takeLast(16).forEach { msg ->
            if (msg.text.isNotBlank() && (msg.role == "user" || msg.role == "assistant")) {
                contents.put(
                    JSONObject().apply {
                        put("role", if (msg.role == "user") "user" else "model")
                        put("parts", JSONArray().put(JSONObject().put("text", msg.text)))
                    }
                )
            }
        }

        val currentUserParts = JSONArray()
        if (!attachmentBase64Jpeg.isNullOrBlank()) {
            currentUserParts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", attachmentBase64Jpeg)
                )
            )
        }
        currentUserParts.put(JSONObject().put("text", userPrompt))
        contents.put(
            JSONObject().apply {
                put("role", "user")
                put("parts", currentUserParts)
            }
        )

        val accumulatedLogs = mutableListOf<ToolLogEntry>()
        val accumulatedText = StringBuilder()
        var modelUsed = AssistantPersonality.PRIMARY_CHAT_MODEL

        for (round in 0 until 4) {
            val modelsToTry = listOf(
                AssistantPersonality.PRIMARY_CHAT_MODEL,
                AssistantPersonality.FALLBACK_CHAT_MODEL
            )
            var roundOutcome: SingleRoundOutcome? = null
            var lastError = ""

            for (candidateModel in modelsToTry) {
                val res = executeSingleSseRound(
                    apiKey = cleanKey,
                    model = candidateModel,
                    systemInstruction = systemInstruction,
                    contents = contents,
                    functionDeclarations = functionDeclarations,
                    webSearchEnabled = webSearchEnabled,
                    onTokenDelta = { delta ->
                        accumulatedText.append(delta)
                        onTokenDelta(accumulatedText.toString())
                    }
                )
                if (res.error == null) {
                    modelUsed = candidateModel
                    roundOutcome = res
                    break
                } else {
                    lastError = res.error
                    // Only fall back on 404/429/5xx/network; don't retry invalid API key
                    if (res.httpStatus in listOf(400, 401, 403)) {
                        return@withContext ChatStreamResult(
                            finalText = accumulatedText.toString(),
                            toolLogs = accumulatedLogs,
                            modelUsed = candidateModel,
                            error = lastError
                        )
                    }
                }
            }

            if (roundOutcome == null) {
                return@withContext ChatStreamResult(
                    finalText = accumulatedText.toString(),
                    toolLogs = accumulatedLogs,
                    modelUsed = modelUsed,
                    error = lastError.ifBlank { "Unable to reach Gemini right now." }
                )
            }

            if (roundOutcome.functionCalls.isEmpty()) {
                return@withContext ChatStreamResult(
                    finalText = accumulatedText.toString().trim(),
                    toolLogs = accumulatedLogs,
                    modelUsed = modelUsed
                )
            }

            // Append model functionCall turn and tool responses, then loop for final spoken/text answer
            val modelParts = JSONArray()
            roundOutcome.functionCalls.forEach { fc ->
                modelParts.put(
                    JSONObject().put(
                        "functionCall",
                        JSONObject()
                            .put("name", fc.name)
                            .put("args", fc.args)
                    )
                )
            }
            contents.put(JSONObject().put("role", "model").put("parts", modelParts))

            val responseParts = JSONArray()
            for (fc in roundOutcome.functionCalls) {
                val resultObj = try {
                    executeTool(fc.name, fc.args)
                } catch (e: Exception) {
                    JSONObject().put("ok", false).put("error", e.message ?: "Tool execution failed")
                }
                val logEntry = ToolLogEntry(
                    name = fc.name,
                    summary = resultObj.optString("message", resultObj.optString("error", "Done")),
                    success = resultObj.optBoolean("ok", true)
                )
                accumulatedLogs.add(logEntry)
                onToolExecuted(logEntry)

                responseParts.put(
                    JSONObject().put(
                        "functionResponse",
                        JSONObject()
                            .put("name", fc.name)
                            .put("response", resultObj)
                    )
                )

                val pcScreenshot = consumeToolScreenshotBase64()
                if (!pcScreenshot.isNullOrBlank()) {
                    responseParts.put(
                        JSONObject().put(
                            "inlineData",
                            JSONObject()
                                .put("mimeType", "image/jpeg")
                                .put("data", pcScreenshot)
                        )
                    )
                }
            }
            contents.put(JSONObject().put("role", "user").put("parts", responseParts))
        }

        ChatStreamResult(
            finalText = accumulatedText.toString().trim(),
            toolLogs = accumulatedLogs,
            modelUsed = modelUsed
        )
    }

    private data class ParsedFnCall(val name: String, val args: JSONObject)

    private data class SingleRoundOutcome(
        val functionCalls: List<ParsedFnCall> = emptyList(),
        val httpStatus: Int = 200,
        val error: String? = null
    )

    private fun executeSingleSseRound(
        apiKey: String,
        model: String,
        systemInstruction: String,
        contents: JSONArray,
        functionDeclarations: JSONArray,
        webSearchEnabled: Boolean,
        onTokenDelta: (String) -> Unit
    ): SingleRoundOutcome {
        val toolsArr = JSONArray()
        if (functionDeclarations.length() > 0) {
            toolsArr.put(JSONObject().put("functionDeclarations", functionDeclarations))
        } else if (webSearchEnabled) {
            toolsArr.put(JSONObject().put("googleSearch", JSONObject()))
        }

        val bodyJson = JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
            )
            put("contents", contents)
            if (toolsArr.length() > 0) {
                put("tools", toolsArr)
            }
        }

        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:streamGenerateContent?alt=sse&key=$apiKey"
        val req = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        return try {
            okHttp.newCall(req).execute().use { response ->
                val code = response.code
                if (!response.isSuccessful) {
                    val errText = response.body?.string()?.take(220).orEmpty()
                    val friendly = when (code) {
                        401, 403 -> "Gemini API key rejected (HTTP $code). Verify your key in Settings."
                        429 -> "Gemini API rate limit hit (HTTP 429). Please retry in a few seconds."
                        else -> "Gemini error HTTP $code: $errText"
                    }
                    return SingleRoundOutcome(httpStatus = code, error = friendly)
                }

                val stream = response.body?.byteStream()
                    ?: return SingleRoundOutcome(httpStatus = code, error = "Empty response stream")
                val calls = mutableListOf<ParsedFnCall>()
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val trimmed = line?.trim().orEmpty()
                        if (!trimmed.startsWith("data:")) continue
                        val payload = trimmed.removePrefix("data:").trim()
                        if (payload.isEmpty() || payload == "[DONE]") continue
                        val chunk = try {
                            JSONObject(payload)
                        } catch (_: Exception) {
                            continue
                        }
                        val candidates = chunk.optJSONArray("candidates") ?: continue
                        val first = candidates.optJSONObject(0) ?: continue
                        val parts = first.optJSONObject("content")?.optJSONArray("parts") ?: continue
                        for (i in 0 until parts.length()) {
                            val part = parts.optJSONObject(i) ?: continue
                            val delta = part.optString("text", "")
                            if (delta.isNotEmpty()) {
                                onTokenDelta(delta)
                            }
                            val fc = part.optJSONObject("functionCall")
                            if (fc != null) {
                                val fnName = fc.optString("name", "").trim()
                                if (fnName.isNotEmpty()) {
                                    calls.add(ParsedFnCall(fnName, fc.optJSONObject("args") ?: JSONObject()))
                                }
                            }
                        }
                    }
                }
                SingleRoundOutcome(functionCalls = calls, httpStatus = code)
            }
        } catch (e: Exception) {
            SingleRoundOutcome(httpStatus = 0, error = e.message ?: "Network error")
        }
    }
}
