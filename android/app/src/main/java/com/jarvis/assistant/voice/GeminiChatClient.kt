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
    val webSearchQueries: List<String> = emptyList(),
    val modelUsed: String,
    val error: String? = null
)

/**
 * Direct OkHttp SSE Streaming Chat Client (`gemini-3.8-flash` / `gemini-4-hydrogen` with automatic
 * fallback to `gemini-3.5-flash-lite`), supporting multi-turn conversation, multimodal
 * JPEG input, thought-part filtering + `thoughtSignature` preservation for iterative
 * native Android / PC Companion function-calling rounds, isolated Google Search Grounding
 * (`executeWebSearch`), and stream cancellation.
 */
class GeminiChatClient(
    private val appContext: android.content.Context? = null,
    private val sharedWebSearchEngine: LiveWebSearchEngine? = null
) {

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
        attachmentBase64Jpeg: String? = null,
        functionDeclarations: JSONArray,
        webSearchEnabled: Boolean,
        onTokenDelta: (String) -> Unit,
        onToolExecuted: (ToolLogEntry) -> Unit,
        executeTool: suspend (String, JSONObject) -> JSONObject,
        consumeToolScreenshotBase64: () -> String? = { null },
        activeLanguage: com.jarvis.assistant.data.AssistantLanguage? = null,
        attachment: com.jarvis.assistant.data.PendingChatAttachment? = null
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
        val normalizedHistory = mutableListOf<Pair<String, String>>()
        history.takeLast(16).forEach { msg ->
            val trimmed = msg.text.trim()
            if (trimmed.isNotEmpty() && (msg.role == "user" || msg.role == "assistant")) {
                val role = if (msg.role == "user") "user" else "model"
                // Gemini requires conversation history to start with a user turn and alternate cleanly.
                if (normalizedHistory.isEmpty() && role != "user") return@forEach
                val last = normalizedHistory.lastOrNull()
                if (last != null && last.first == role) {
                    normalizedHistory[normalizedHistory.lastIndex] = role to "${last.second}\n\n$trimmed"
                } else {
                    normalizedHistory.add(role to trimmed)
                }
            }
        }
        // If history ends with an unanswered user turn (e.g. cancelled/failed turn), merge it into the current turn
        // rather than sending two consecutive user turns.
        val trailingUnansweredUser = if (normalizedHistory.lastOrNull()?.first == "user") {
            normalizedHistory.removeAt(normalizedHistory.lastIndex).second
        } else {
            ""
        }
        normalizedHistory.forEach { (role, text) ->
            contents.put(
                JSONObject().apply {
                    put("role", role)
                    put("parts", JSONArray().put(JSONObject().put("text", text)))
                }
            )
        }

        val currentUserParts = JSONArray()
        var hasVideoAttachment = false
        var hasAnyAttachment = false
        if (attachment != null) {
            hasAnyAttachment = true
            hasVideoAttachment = attachment.isVideo
            val targetMime = attachment.mimeType.ifBlank {
                if (attachment.isVideo) "video/mp4" else "image/jpeg"
            }
            val file = attachment.localFilePath.takeIf { it.isNotBlank() }?.let { java.io.File(it) }
            if (attachment.isVideo && file != null && file.exists() && file.length() > MAX_INLINE_MEDIA_BYTES) {
                val uploadedUri = uploadMediaToGeminiFilesApi(cleanKey, file, targetMime)
                if (uploadedUri.isNullOrBlank()) {
                    return@withContext ChatStreamResult(
                        finalText = "",
                        toolLogs = emptyList(),
                        modelUsed = "",
                        error = "Could not upload video to Gemini. Try a shorter clip or check your internet connection."
                    )
                }
                currentUserParts.put(
                    JSONObject().put(
                        "fileData",
                        JSONObject()
                            .put("mimeType", targetMime)
                            .put("fileUri", uploadedUri)
                    )
                )
            } else {
                val b64 = attachment.base64Data?.takeIf { it.isNotBlank() }
                    ?: if (file != null && file.exists() && file.length() <= MAX_INLINE_MEDIA_BYTES) {
                        android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)
                    } else {
                        null
                    }
                if (!b64.isNullOrBlank()) {
                    currentUserParts.put(
                        JSONObject().put(
                            "inlineData",
                            JSONObject()
                                .put("mimeType", targetMime)
                                .put("data", b64)
                        )
                    )
                }
            }
        } else if (!attachmentBase64Jpeg.isNullOrBlank()) {
            hasAnyAttachment = true
            currentUserParts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", attachmentBase64Jpeg)
                )
            )
        }
        val basePrompt = userPrompt.ifBlank {
            when {
                hasVideoAttachment -> "Analyze this attached video."
                hasAnyAttachment -> "Analyze this attached image."
                else -> ""
            }
        }
        val effectivePrompt = if (trailingUnansweredUser.isNotBlank() && basePrompt.isNotBlank()) {
            "$trailingUnansweredUser\n\n$basePrompt"
        } else {
            basePrompt.ifBlank { trailingUnansweredUser }
        }
        val langEnforcementSuffix = when (activeLanguage) {
            com.jarvis.assistant.data.AssistantLanguage.HINGLISH ->
                "\n\n[ACTIVE LANGUAGE LOCK: HINDI (Roman script). Regardless of the language of my message or any earlier messages in this chat, you MUST reply 100% in Hindi written in Roman script. Never reply in English or Bengali.]"
            com.jarvis.assistant.data.AssistantLanguage.BENGLISH ->
                "\n\n[ACTIVE LANGUAGE LOCK: BENGALI (Roman script). Regardless of the language of my message or any earlier messages in this chat, you MUST reply 100% in Bengali written in Roman script. Never reply in Hindi or English.]"
            com.jarvis.assistant.data.AssistantLanguage.ENGLISH ->
                "\n\n[ACTIVE LANGUAGE LOCK: ENGLISH. Regardless of the language of my message or any earlier messages in this chat, you MUST reply 100% in English. Never reply in Hindi or Bengali.]"
            null -> ""
        }
        currentUserParts.put(JSONObject().put("text", effectivePrompt + langEnforcementSuffix))
        contents.put(
            JSONObject().apply {
                put("role", "user")
                put("parts", currentUserParts)
            }
        )

        val accumulatedLogs = mutableListOf<ToolLogEntry>()
        val accumulatedSources = linkedMapOf<String, GroundingSource>()
        val accumulatedQueries = linkedSetOf<String>()
        val accumulatedText = StringBuilder()
        var modelUsed = AssistantPersonality.PRIMARY_CHAT_MODEL

        for (round in 0 until 4) {
            coroutineContext.ensureActive()
            val modelsToTry = AssistantPersonality.CHAT_MODEL_CANDIDATES.distinct()
            var roundOutcome: SingleRoundOutcome? = null
            var lastError = ""

            for (candidateModel in modelsToTry) {
                coroutineContext.ensureActive()
                val textLengthBeforeAttempt = accumulatedText.length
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
                    res.webSearchQueries.forEach { q ->
                        if (q.isNotBlank()) accumulatedQueries.add(q)
                    }
                    break
                } else {
                    lastError = res.error
                    if (res.isAuthError) {
                        return@withContext ChatStreamResult(
                            finalText = accumulatedText.toString(),
                            toolLogs = accumulatedLogs,
                            groundingSources = accumulatedSources.values.toList(),
                            webSearchQueries = accumulatedQueries.toList(),
                            modelUsed = candidateModel,
                            error = lastError
                        )
                    }
                    // If this candidate already streamed partial visible text before dropping,
                    // do not duplicate the response by restarting on another model.
                    if (accumulatedText.length > textLengthBeforeAttempt) {
                        return@withContext ChatStreamResult(
                            finalText = accumulatedText.toString().trim(),
                            toolLogs = accumulatedLogs,
                            groundingSources = accumulatedSources.values.toList(),
                            webSearchQueries = accumulatedQueries.toList(),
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
                    webSearchQueries = accumulatedQueries.toList(),
                    modelUsed = modelUsed,
                    error = lastError.ifBlank { "Unable to reach Gemini right now." }
                )
            }

            if (roundOutcome.functionCalls.isEmpty()) {
                return@withContext ChatStreamResult(
                    finalText = accumulatedText.toString().trim(),
                    toolLogs = accumulatedLogs,
                    groundingSources = accumulatedSources.values.toList(),
                    webSearchQueries = accumulatedQueries.toList(),
                    modelUsed = modelUsed
                )
            }

            val modelParts = JSONArray()
            if (roundOutcome.emittedText.isNotBlank()) {
                modelParts.put(JSONObject().put("text", roundOutcome.emittedText))
            }
            roundOutcome.functionCalls.forEach { fc ->
                val fnCallObj = JSONObject()
                    .put("name", fc.name)
                    .put("args", fc.args)
                if (!fc.id.isNullOrBlank()) {
                    fnCallObj.put("id", fc.id)
                }
                val partObj = JSONObject().put("functionCall", fnCallObj)
                if (!fc.thoughtSignature.isNullOrBlank()) {
                    partObj.put("thoughtSignature", fc.thoughtSignature)
                }
                modelParts.put(partObj)
            }
            contents.put(JSONObject().put("role", "model").put("parts", modelParts))

            val responseParts = JSONArray()
            for (fc in roundOutcome.functionCalls) {
                coroutineContext.ensureActive()
                val resultObj = try {
                    if (fc.name == "perform_web_search" || fc.name == "web_search") {
                        val query = fc.args.optString("query", "").trim()
                        val locationHint = fc.args.optString("location_hint", "").trim()
                        val depth = SearchDepth.fromWire(fc.args.optString("depth", ""), default = SearchDepth.DEEP)
                        val searchOutcome = executeWebSearch(
                            apiKey = cleanKey,
                            query = query,
                            webSearchEnabled = webSearchEnabled,
                            locationHint = locationHint,
                            depth = depth
                        )
                        searchOutcome.sources.forEach { src ->
                            if (src.url.isNotBlank()) accumulatedSources[src.url] = src
                        }
                        searchOutcome.webSearchQueries.forEach { q ->
                            if (q.isNotBlank()) accumulatedQueries.add(q)
                        }
                        searchOutcome.json
                    } else {
                        executeTool(fc.name, fc.args)
                    }
                } catch (e: Exception) {
                    JSONObject().put("ok", false).put("error", e.message ?: "Tool execution failed")
                }

                // Also extract any grounding sources and webSearchQueries returned inside resultObj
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
                val embeddedQueries = resultObj.optJSONArray("webSearchQueries")
                if (embeddedQueries != null) {
                    for (i in 0 until embeddedQueries.length()) {
                        val q = embeddedQueries.optString(i, "").trim()
                        if (q.isNotEmpty()) accumulatedQueries.add(q)
                    }
                }

                val logEntry = ToolLogEntry(
                    name = fc.name,
                    summary = resultObj.optString("message", resultObj.optString("error", "Done")),
                    success = resultObj.optBoolean("ok", true)
                )
                accumulatedLogs.add(logEntry)
                onToolExecuted(logEntry)

                val safeResponseObj = if (resultObj.length() > 0) {
                    resultObj
                } else {
                    JSONObject().put("ok", true)
                }
                val fnRespObj = JSONObject()
                    .put("name", fc.name)
                    .put("response", safeResponseObj)
                if (!fc.id.isNullOrBlank()) {
                    fnRespObj.put("id", fc.id)
                }
                responseParts.put(JSONObject().put("functionResponse", fnRespObj))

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
            webSearchQueries = accumulatedQueries.toList(),
            modelUsed = modelUsed
        )
    }

    private val liveWebSearchEngine: LiveWebSearchEngine by lazy {
        sharedWebSearchEngine ?: LiveWebSearchEngine(appContext = appContext)
    }

    /**
     * Isolated Google Search Grounding call (`tools: [{ googleSearch: {} }]`) backed by
     * `LiveWebSearchEngine` (offline pre-check, 5-min TTL cache, quick/deep depth, zero tool conflict).
     */
    suspend fun executeWebSearch(
        apiKey: String,
        query: String,
        webSearchEnabled: Boolean = true,
        locationHint: String = "",
        depth: SearchDepth = SearchDepth.DEEP
    ): WebSearchOutcome {
        val result = liveWebSearchEngine.search(
            query = query,
            apiKey = apiKey,
            isEnabled = webSearchEnabled,
            locationHint = locationHint,
            depth = depth
        )
        val success = result as? SearchResult.Success
        return WebSearchOutcome(
            json = result.toToolJson(query.trim()),
            sources = success?.sources ?: emptyList(),
            webSearchQueries = success?.webSearchQueries ?: emptyList()
        )
    }

    data class WebSearchOutcome(
        val json: JSONObject,
        val sources: List<GroundingSource>,
        val webSearchQueries: List<String> = emptyList()
    )

    private data class ParsedFnCall(
        val name: String,
        val args: JSONObject,
        val id: String? = null,
        val thoughtSignature: String? = null
    )

    private data class SingleRoundOutcome(
        val emittedText: String = "",
        val functionCalls: List<ParsedFnCall> = emptyList(),
        val groundingSources: List<GroundingSource> = emptyList(),
        val webSearchQueries: List<String> = emptyList(),
        val httpStatus: Int = 200,
        val error: String? = null,
        val isAuthError: Boolean = false
    )

    private fun extractFriendlyGeminiError(rawBody: String, httpCode: Int): String {
        val parsedMsg = try {
            JSONObject(rawBody).optJSONObject("error")?.optString("message", "").orEmpty().trim()
        } catch (_: Exception) {
            ""
        }
        val cleanMsg = parsedMsg.ifEmpty { rawBody.replace(Regex("\\s+"), " ").trim() }.take(220)
        return if (cleanMsg.isNotEmpty()) "Gemini error (HTTP $httpCode): $cleanMsg" else "Gemini error (HTTP $httpCode)"
    }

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
            put(
                "generationConfig",
                JSONObject().put("temperature", DEFAULT_EXPRESSIVE_CHAT_TEMPERATURE)
            )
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
                    val errText = response.body?.string()?.take(800).orEmpty()
                    runCatching {
                        val safeBody = com.jarvis.assistant.automation.AccessibilityServiceHealth
                            .sanitizeDiagnosticText(errText, 600)
                        android.util.Log.e(TAG, "Chat SSE failed on $model: HTTP $code, body=$safeBody")
                    }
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
                        else -> extractFriendlyGeminiError(errText, code)
                    }
                    return SingleRoundOutcome(httpStatus = code, error = friendly, isAuthError = isAuthErr)
                }

                val stream = response.body?.byteStream()
                    ?: return SingleRoundOutcome(httpStatus = code, error = "Empty response stream")
                val calls = mutableListOf<ParsedFnCall>()
                val sources = linkedMapOf<String, GroundingSource>()
                val queries = linkedSetOf<String>()
                val roundText = StringBuilder()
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
                        val errObj = chunk.optJSONObject("error")
                        if (errObj != null) {
                            val errCode = errObj.optInt("code", code)
                            val errMsg = errObj.optString("message", "Stream error")
                            runCatching {
                                android.util.Log.e(TAG, "Chat SSE chunk error on $model: HTTP $errCode, message=${errMsg.take(400)}")
                            }
                            val lowerErr = errMsg.lowercase()
                            val isAuthErr = errCode in listOf(401, 403) ||
                                lowerErr.contains("api_key_invalid") ||
                                lowerErr.contains("api key not valid")
                            return SingleRoundOutcome(
                                emittedText = roundText.toString(),
                                httpStatus = errCode,
                                error = "Gemini stream error ($errCode): ${errMsg.take(200)}",
                                isAuthError = isAuthErr
                            )
                        }
                        val candidates = chunk.optJSONArray("candidates") ?: continue
                        val first = candidates.optJSONObject(0) ?: continue
                        extractGroundingSources(first).forEach { src ->
                            if (src.url.isNotBlank()) sources[src.url] = src
                        }
                        extractWebSearchQueries(first).forEach { q ->
                            if (q.isNotBlank()) queries.add(q)
                        }
                        val parts = first.optJSONObject("content")?.optJSONArray("parts") ?: continue
                        for (i in 0 until parts.length()) {
                            val part = parts.optJSONObject(i) ?: continue
                            val isThought = part.optBoolean("thought", false)
                            if (!isThought) {
                                val delta = part.optString("text", "")
                                if (delta.isNotEmpty()) {
                                    roundText.append(delta)
                                    onTokenDelta(delta)
                                }
                            }
                            val fc = part.optJSONObject("functionCall")
                            if (fc != null) {
                                val fnName = fc.optString("name", "").trim()
                                if (fnName.isNotEmpty()) {
                                    val fcId = fc.optString("id", "").trim().ifEmpty { null }
                                    val thoughtSig = part.optString("thoughtSignature", "").trim().ifEmpty { null }
                                    calls.add(
                                        ParsedFnCall(
                                            name = fnName,
                                            args = fc.optJSONObject("args") ?: JSONObject(),
                                            id = fcId,
                                            thoughtSignature = thoughtSig
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
                SingleRoundOutcome(
                    emittedText = roundText.toString(),
                    functionCalls = calls,
                    groundingSources = sources.values.toList(),
                    webSearchQueries = queries.toList(),
                    httpStatus = code
                )
            }
        } catch (e: Exception) {
            runCatching { android.util.Log.e(TAG, "Chat SSE exception on $model: ${e.message}") }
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

    private fun extractWebSearchQueries(candidate: JSONObject): List<String> {
        val meta = candidate.optJSONObject("groundingMetadata") ?: return emptyList()
        val queriesArr = meta.optJSONArray("webSearchQueries") ?: return emptyList()
        val out = LinkedHashSet<String>()
        for (i in 0 until queriesArr.length()) {
            val q = queriesArr.optString(i, "").trim()
            if (q.isNotEmpty()) out.add(q)
        }
        return out.toList()
    }

    private fun uploadMediaToGeminiFilesApi(
        apiKey: String,
        file: java.io.File,
        mimeType: String
    ): String? {
        if (!file.exists() || file.length() <= 0L) return null
        return runCatching {
            val fileBytes = file.length()
            val startBody = JSONObject().put(
                "file",
                JSONObject().put("display_name", file.name.take(120))
            )
            val startReq = Request.Builder()
                .url("https://generativelanguage.googleapis.com/upload/v1beta/files?key=$apiKey")
                .addHeader("X-Goog-Upload-Protocol", "resumable")
                .addHeader("X-Goog-Upload-Command", "start")
                .addHeader("X-Goog-Upload-Header-Content-Length", fileBytes.toString())
                .addHeader("X-Goog-Upload-Header-Content-Type", mimeType)
                .post(startBody.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val uploadUrl = okHttp.newCall(startReq).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.header("X-Goog-Upload-URL")?.trim().orEmpty()
            }
            if (uploadUrl.isEmpty()) return@runCatching null

            val mediaBody = okhttp3.RequestBody.Companion.let {
                object : okhttp3.RequestBody() {
                    override fun contentType() = mimeType.toMediaType()
                    override fun contentLength() = fileBytes
                    override fun writeTo(sink: okio.BufferedSink) {
                        file.inputStream().use { input ->
                            val buf = ByteArray(16_384)
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                sink.write(buf, 0, read)
                            }
                        }
                    }
                }
            }

            val uploadReq = Request.Builder()
                .url(uploadUrl)
                .addHeader("X-Goog-Upload-Offset", "0")
                .addHeader("X-Goog-Upload-Command", "upload, finalize")
                .post(mediaBody)
                .build()

            val fileJson = okHttp.newCall(uploadReq).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                JSONObject(resp.body?.string().orEmpty())
            }.optJSONObject("file") ?: return@runCatching null

            var fileUri = fileJson.optString("uri", "").trim()
            val fileName = fileJson.optString("name", "").trim()
            var state = fileJson.optString("state", "ACTIVE").trim()
            var attempts = 0
            while (state.equals("PROCESSING", ignoreCase = true) && fileName.isNotEmpty() && attempts < 20) {
                Thread.sleep(1_200L)
                attempts++
                val pollReq = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/$fileName?key=$apiKey")
                    .get()
                    .build()
                okHttp.newCall(pollReq).execute().use { pollResp ->
                    if (pollResp.isSuccessful) {
                        val polled = JSONObject(pollResp.body?.string().orEmpty())
                        state = polled.optString("state", state)
                        val polledUri = polled.optString("uri", "").trim()
                        if (polledUri.isNotEmpty()) fileUri = polledUri
                    }
                }
            }
            if (state.equals("FAILED", ignoreCase = true) || fileUri.isEmpty()) null else fileUri
        }.getOrNull()
    }

    companion object {
        private const val TAG = "GeminiChatClient"
        private const val MAX_INLINE_MEDIA_BYTES = 8L * 1024L * 1024L
        const val DEFAULT_EXPRESSIVE_CHAT_TEMPERATURE = 0.9
    }
}
