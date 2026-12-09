package com.jarvis.assistant.voice

import com.jarvis.assistant.data.ChatMessageItem
import com.jarvis.assistant.data.GroundingSource
import com.jarvis.assistant.data.ToolLogEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

data class ChatStreamResult(
    val finalText: String,
    val toolLogs: List<ToolLogEntry>,
    val groundingSources: List<GroundingSource> = emptyList(),
    val modelUsed: String,
    val error: String? = null
)

/**
 * Direct OkHttp SSE Streaming Chat Client (`gemini-4-hydrogen` with automatic fallback to
 * `gemini-3.1-flash-lite`), supporting multi-turn conversation, multimodal JPEG input,
 * iterative native Android / PC Companion function-calling rounds, isolated Google Search
 * Grounding (`executeWebSearch` matching v87 `src/lib/webSearch.ts`), and stream cancellation.
 */
class GeminiChatClient {

    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val activeCallRef = AtomicReference<Call?>(null)

    fun cancelActiveStream() {
        runCatching { activeCallRef.getAndSet(null)?.cancel() }
    }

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
        val cleanKey = com.jarvis.assistant.data.JarvisSettings.sanitizeGeminiApiKey(apiKey)
        if (!com.jarvis.assistant.data.JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) {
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
        val effectivePrompt = userPrompt.ifBlank {
            if (!attachmentBase64Jpeg.isNullOrBlank()) "Analyze this attached image." else ""
        }
        currentUserParts.put(JSONObject().put("text", effectivePrompt))
        contents.put(
            JSONObject().apply {
                put("role", "user")
                put("parts", currentUserParts)
            }
        )

        val accumulatedLogs = mutableListOf<ToolLogEntry>()
        val accumulatedSources = linkedMapOf<String, GroundingSource>()
        val accumulatedText = StringBuilder()
        var modelUsed = AssistantPersonality.PRIMARY_CHAT_MODEL

        for (round in 0 until 4) {
            coroutineContext.ensureActive()
            val modelsToTry = listOf(
                AssistantPersonality.PRIMARY_CHAT_MODEL,
                AssistantPersonality.FALLBACK_CHAT_MODEL,
                "gemini-2.5-flash"
            ).distinct()
            var roundOutcome: SingleRoundOutcome? = null
            var lastError = ""

            for (candidateModel in modelsToTry) {
                coroutineContext.ensureActive()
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
                    res.groundingSources.forEach { src ->
                        if (src.url.isNotBlank()) accumulatedSources[src.url] = src
                    }
                    break
                } else {
                    lastError = res.error
                    if (res.isAuthError) {
                        return@withContext ChatStreamResult(
                            finalText = accumulatedText.toString(),
                            toolLogs = accumulatedLogs,
                            groundingSources = accumulatedSources.values.toList(),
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
                    groundingSources = accumulatedSources.values.toList(),
                    modelUsed = modelUsed,
                    error = lastError.ifBlank { "Unable to reach Gemini right now." }
                )
            }

            if (roundOutcome.functionCalls.isEmpty()) {
                return@withContext ChatStreamResult(
                    finalText = accumulatedText.toString().trim(),
                    toolLogs = accumulatedLogs,
                    groundingSources = accumulatedSources.values.toList(),
                    modelUsed = modelUsed
                )
            }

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
                coroutineContext.ensureActive()
                val resultObj = try {
                    if (fc.name == "web_search") {
                        val query = fc.args.optString("query", "").trim()
                        val searchOutcome = executeWebSearch(cleanKey, query)
                        searchOutcome.sources.forEach { src ->
                            if (src.url.isNotBlank()) accumulatedSources[src.url] = src
                        }
                        searchOutcome.json
                    } else {
                        executeTool(fc.name, fc.args)
                    }
                } catch (e: Exception) {
                    JSONObject().put("ok", false).put("error", e.message ?: "Tool execution failed")
                }

                // Also extract any grounding sources returned inside resultObj
                val embeddedSources = resultObj.optJSONArray("sources")
                if (embeddedSources != null) {
                    for (i in 0 until embeddedSources.length()) {
                        val sObj = embeddedSources.optJSONObject(i) ?: continue
                        val url = sObj.optString("url", "").trim()
                        val title = sObj.optString("title", url).trim()
                        if (url.isNotBlank()) {
                            accumulatedSources[url] = GroundingSource(title = title.ifBlank { url }, url = url)
                        }
                    }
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
            groundingSources = accumulatedSources.values.toList(),
            modelUsed = modelUsed
        )
    }

    /**
     * Isolated Google Search Grounding call (`tools: [{ googleSearch: {} }]`) matching
     * v87 `src/lib/webSearch.ts` so Web Search works seamlessly alongside functionDeclarations.
     */
    fun executeWebSearch(apiKey: String, query: String): WebSearchOutcome {
        val cleanKey = com.jarvis.assistant.data.JarvisSettings.sanitizeGeminiApiKey(apiKey)
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty() || !com.jarvis.assistant.data.JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) {
            return WebSearchOutcome(
                json = JSONObject().put("ok", false).put("error", if (cleanQuery.isEmpty()) "Missing search query." else "Gemini API key not configured."),
                sources = emptyList()
            )
        }
        val modelsToTry = listOf(
            AssistantPersonality.FALLBACK_CHAT_MODEL,
            AssistantPersonality.PRIMARY_CHAT_MODEL,
            "gemini-2.5-flash"
        ).distinct()
        for (model in modelsToTry) {
            try {
                val bodyJson = JSONObject().apply {
                    put(
                        "contents",
                        JSONArray().put(
                            JSONObject()
                                .put("role", "user")
                                .put(
                                    "parts",
                                    JSONArray().put(
                                        JSONObject().put(
                                            "text",
                                            "Provide an accurate, up-to-date factual answer using Google Search for: $cleanQuery"
                                        )
                                    )
                                )
                        )
                    )
                    put("tools", JSONArray().put(JSONObject().put("googleSearch", JSONObject())))
                }
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$cleanKey"
                val req = Request.Builder()
                    .url(url)
                    .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                okHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val raw = resp.body?.string().orEmpty()
                    if (raw.isBlank()) return@use
                    val root = JSONObject(raw)
                    val firstCandidate = root.optJSONArray("candidates")?.optJSONObject(0) ?: return@use
                    val parts = firstCandidate.optJSONObject("content")?.optJSONArray("parts")
                    val answerSb = StringBuilder()
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val t = parts.optJSONObject(i)?.optString("text", "").orEmpty()
                            if (t.isNotEmpty()) answerSb.append(t)
                        }
                    }
                    val sources = extractGroundingSources(firstCandidate)
                    val sourcesArr = JSONArray()
                    sources.forEach { s ->
                        sourcesArr.put(JSONObject().put("title", s.title).put("url", s.url))
                    }
                    val summary = answerSb.toString().trim()
                    return WebSearchOutcome(
                        json = JSONObject().apply {
                            put("ok", true)
                            put("query", cleanQuery)
                            put("answer", summary)
                            put("sources", sourcesArr)
                            put("message", "Searched Google for '$cleanQuery' (${sources.size} sources).")
                        },
                        sources = sources
                    )
                }
            } catch (_: Exception) {
                // try next model
            }
        }
        return WebSearchOutcome(
            json = JSONObject()
                .put("ok", false)
                .put("error", "Live web search unavailable right now."),
            sources = emptyList()
        )
    }

    data class WebSearchOutcome(
        val json: JSONObject,
        val sources: List<GroundingSource>
    )

    private data class ParsedFnCall(val name: String, val args: JSONObject)

    private data class SingleRoundOutcome(
        val functionCalls: List<ParsedFnCall> = emptyList(),
        val groundingSources: List<GroundingSource> = emptyList(),
        val httpStatus: Int = 200,
        val error: String? = null,
        val isAuthError: Boolean = false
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

        val call = okHttp.newCall(req)
        activeCallRef.set(call)
        return try {
            call.execute().use { response ->
                val code = response.code
                if (!response.isSuccessful) {
                    val errText = response.body?.string()?.take(400).orEmpty()
                    val lowerErr = errText.lowercase()
                    val isAuthErr = code in listOf(401, 403) ||
                        (code == 400 && (
                            lowerErr.contains("api_key_invalid") ||
                                lowerErr.contains("api key not valid") ||
                                lowerErr.contains("invalid api key")
                            ))
                    val friendly = when {
                        isAuthErr -> "Gemini API key rejected (HTTP $code). Verify your key in Settings."
                        code == 429 -> "Gemini API rate limit hit (HTTP 429). Please retry in a few seconds."
                        else -> "Gemini error HTTP $code: ${errText.take(220)}"
                    }
                    return SingleRoundOutcome(httpStatus = code, error = friendly, isAuthError = isAuthErr)
                }

                val stream = response.body?.byteStream()
                    ?: return SingleRoundOutcome(httpStatus = code, error = "Empty response stream")
                val calls = mutableListOf<ParsedFnCall>()
                val sources = linkedMapOf<String, GroundingSource>()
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
                        extractGroundingSources(first).forEach { src ->
                            if (src.url.isNotBlank()) sources[src.url] = src
                        }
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
                SingleRoundOutcome(
                    functionCalls = calls,
                    groundingSources = sources.values.toList(),
                    httpStatus = code
                )
            }
        } catch (e: Exception) {
            SingleRoundOutcome(httpStatus = 0, error = e.message ?: "Network error")
        } finally {
            activeCallRef.compareAndSet(call, null)
        }
    }

    private fun extractGroundingSources(candidate: JSONObject): List<GroundingSource> {
        val meta = candidate.optJSONObject("groundingMetadata") ?: return emptyList()
        val chunks = meta.optJSONArray("groundingChunks") ?: return emptyList()
        val out = mutableListOf<GroundingSource>()
        for (i in 0 until chunks.length()) {
            val web = chunks.optJSONObject(i)?.optJSONObject("web") ?: continue
            val uri = web.optString("uri", "").trim()
            val title = web.optString("title", uri).trim()
            if (uri.isNotEmpty()) {
                out.add(GroundingSource(title = title.ifBlank { uri }, url = uri))
            }
        }
        return out
    }
}
