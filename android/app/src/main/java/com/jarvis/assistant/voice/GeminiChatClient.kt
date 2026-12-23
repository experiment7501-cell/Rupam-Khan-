package com.jarvis.assistant.voice

import com.jarvis.assistant.data.ChatMessageItem
import com.jarvis.assistant.data.GroundingSource
import com.jarvis.assistant.data.ToolLogEntry
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

data class ChatStreamResult(
    val finalText: String,
    val toolLogs: List<ToolLogEntry>,
    val groundingSources: List<GroundingSource> = emptyList(),
    val webSearchQueries: List<String> = emptyList(),
    val modelUsed: String,
    val httpStatus: Int = 0,
    val error: String? = null
)

/**
 * Direct OkHttp SSE Streaming Chat Client backed by dynamic [GeminiModelResolver] (`ListModels`),
 * adaptive `thinkingBudget` with HTTP 400 auto-strip, strict connect/read/write/call timeouts,
 * non-streaming `:generateContent` fallback on broken SSE transports, multi-turn tool calling
 * with `thoughtSignature` preservation, and isolated Google Search Grounding.
 */
class GeminiChatClient(
    private val appContext: android.content.Context? = null,
    private val sharedWebSearchEngine: LiveWebSearchEngine? = null,
    private val baseUrlOverride: String? = null,
    private val httpClientOverride: OkHttpClient? = null
) {

    private val defaultOkHttp: OkHttpClient by lazy {
        httpClientOverride ?: OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(com.jarvis.assistant.privacy.NetworkUrlPolicy.okHttpInterceptor())
            .build()
    }

    private val okHttp: OkHttpClient
        get() = httpClientOverride ?: GeminiModelResolver.httpClientOverrideForTesting ?: defaultOkHttp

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
        attachment: com.jarvis.assistant.data.PendingChatAttachment? = null,
        thinkDeeperEnabled: Boolean = false
    ): ChatStreamResult = withContext(Dispatchers.IO) {
        val cleanKey = com.jarvis.assistant.data.JarvisSettings.sanitizeGeminiApiKey(apiKey)
        if (!com.jarvis.assistant.data.JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) {
            return@withContext ChatStreamResult(
                finalText = "",
                toolLogs = emptyList(),
                modelUsed = "",
                error = "API key is not configured yet. Open Settings to add your key."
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
                        error = "Could not upload video right now. Try a shorter clip or check your internet connection."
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
        val thinkingBudget = resolveThinkingBudgetForPrompt(
            prompt = effectivePrompt,
            hasMedia = hasAnyAttachment,
            thinkDeeperEnabled = thinkDeeperEnabled
        )
        val modelsToTry = GeminiModelResolver.resolveChatModelsForTurn(appContext, cleanKey)
        val resolvedFromListModels = GeminiModelResolver.stateFlow.value.resolvedFromListModels
        var modelUsed = modelsToTry.firstOrNull().orEmpty()

        if (modelsToTry.isEmpty()) {
            val isBlocked = GeminiModelResolver.isChatQuotaBlockedNow()
            return@withContext ChatStreamResult(
                finalText = "",
                toolLogs = accumulatedLogs,
                modelUsed = "",
                httpStatus = if (isBlocked) 429 else 404,
                error = if (isBlocked) {
                    "Daily free-tier API quota reached for this key. Switch to another API key in Settings or try again after reset."
                } else {
                    "No healthy JARVIS Engine models available right now. Check your API key in Settings."
                }
            )
        }

        GeminiModelResolver.beginUserChatTurn()
        try {
        for (round in 0 until 8) {
            coroutineContext.ensureActive()
            val roundCandidates = if (round == 0) {
                modelsToTry
            } else {
                GeminiModelResolver.resolveChatModelsForTurn(appContext, cleanKey)
            }.take(GeminiModelResolver.MAX_CHAT_MODELS_PER_TURN)
            val modelQueue = ArrayDeque(roundCandidates.distinct())
            val triedThisRound = mutableSetOf<String>()
            var quotaConsumingAttempts = 0
            var transient429Count = 0
            var lastTransient429DelayMs = ModelHealthAndQuotaTracker.DEFAULT_429_COOLDOWN_MS
            var refillDoneThisRound = false
            var roundOutcome: SingleRoundOutcome? = null
            var lastError = ""
            var lastHttpStatus = 0

            while (modelQueue.isNotEmpty() && quotaConsumingAttempts < GeminiModelResolver.MAX_CHAT_MODELS_PER_TURN) {
                coroutineContext.ensureActive()
                val candidateModel = modelQueue.removeFirst().removePrefix("models/").trim()
                if (candidateModel.isEmpty() || !triedThisRound.add(candidateModel)) continue

                val textLengthBeforeAttempt = accumulatedText.length
                val res = executeSingleSseRound(
                    apiKey = cleanKey,
                    model = candidateModel,
                    systemInstruction = systemInstruction,
                    contents = contents,
                    functionDeclarations = functionDeclarations,
                    webSearchEnabled = webSearchEnabled,
                    thinkingBudget = thinkingBudget,
                    onTokenDelta = { delta ->
                        accumulatedText.append(delta)
                        onTokenDelta(accumulatedText.toString())
                    }
                )
                if (res.error == null) {
                    modelUsed = candidateModel
                    roundOutcome = res
                    GeminiModelResolver.recordModelSuccess(ModelLane.CHAT, candidateModel)
                    GeminiModelResolver.recordActiveChatResolution(candidateModel, resolvedFromListModels)
                    JarvisPipelineDiagnostics.recordChatModelStatus(
                        modelId = candidateModel,
                        httpStatus = res.httpStatus,
                        fromListModels = resolvedFromListModels
                    )
                    res.groundingSources.forEach { src ->
                        if (src.url.isNotBlank()) accumulatedSources[src.url] = src
                    }
                    res.webSearchQueries.forEach { q ->
                        if (q.isNotBlank()) accumulatedQueries.add(q)
                    }
                    break
                } else {
                    modelUsed = candidateModel
                    lastError = res.error
                    lastHttpStatus = res.httpStatus
                    val recordedCode = if (res.httpStatus > 0) res.httpStatus else 500
                    val quotaAnalysis = if (res.httpStatus == 429) {
                        GeminiModelResolver.parseQuotaError(
                            httpCode = 429,
                            retryAfterHeader = res.retryAfterHeader,
                            rawBody = res.rawErrorBody
                        )
                    } else {
                        null
                    }
                    val isDeadSlot = res.httpStatus == 404 || (quotaAnalysis?.isTierUnavailable == true)
                    if (!isDeadSlot) {
                        quotaConsumingAttempts++
                    }
                    when {
                        quotaAnalysis != null && quotaAnalysis.isTierUnavailable -> {
                            GeminiModelResolver.recordModelTierUnavailable(
                                lane = ModelLane.CHAT,
                                modelId = candidateModel,
                                detail = quotaAnalysis.reasonSummary
                            )
                        }
                        quotaAnalysis != null -> {
                            GeminiModelResolver.recordModelFailure(
                                lane = ModelLane.CHAT,
                                modelId = candidateModel,
                                httpOrWsCode = 429,
                                detail = quotaAnalysis.reasonSummary,
                                cooldownMsOverride = quotaAnalysis.retryDelayMs
                            )
                            if (quotaAnalysis.isDailyQuotaExhausted) {
                                GeminiModelResolver.markChatDailyQuotaExhausted()
                            } else {
                                transient429Count++
                                lastTransient429DelayMs = quotaAnalysis.retryDelayMs
                            }
                        }
                        else -> {
                            GeminiModelResolver.recordModelFailure(
                                lane = ModelLane.CHAT,
                                modelId = candidateModel,
                                httpOrWsCode = recordedCode,
                                detail = res.error
                            )
                        }
                    }
                    JarvisPipelineDiagnostics.recordChatModelStatus(
                        modelId = candidateModel,
                        httpStatus = res.httpStatus,
                        fromListModels = resolvedFromListModels
                    )
                    JarvisPipelineDiagnostics.recordError(
                        component = "GeminiChatClient",
                        message = "Chat failed on $candidateModel (HTTP ${res.httpStatus}): ${quotaAnalysis?.reasonSummary?.ifBlank { res.error } ?: res.error}"
                    )
                    if (quotaAnalysis?.isDailyQuotaExhausted == true) {
                        return@withContext ChatStreamResult(
                            finalText = accumulatedText.toString(),
                            toolLogs = accumulatedLogs,
                            groundingSources = accumulatedSources.values.toList(),
                            webSearchQueries = accumulatedQueries.toList(),
                            modelUsed = candidateModel,
                            httpStatus = 429,
                            error = "Daily free-tier API quota reached for this key. Switch to another API key in Settings or try again after reset."
                        )
                    }
                    val isHardInvalidKey = res.httpStatus == 401 ||
                        res.error.contains("api_key_invalid", ignoreCase = true) ||
                        res.error.contains("api key not valid", ignoreCase = true) ||
                        res.error.contains("invalid api key", ignoreCase = true)
                    if (res.isAuthError && (isHardInvalidKey || modelQueue.isEmpty())) {
                        return@withContext ChatStreamResult(
                            finalText = accumulatedText.toString(),
                            toolLogs = accumulatedLogs,
                            groundingSources = accumulatedSources.values.toList(),
                            webSearchQueries = accumulatedQueries.toList(),
                            modelUsed = candidateModel,
                            httpStatus = res.httpStatus,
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
                            httpStatus = res.httpStatus,
                            error = lastError
                        )
                    }
                    // If a dead 404 or limit:0 slot emptied the queue, append healthy replacement
                    // Flash candidates once so dead slots cannot starve working models.
                    if (isDeadSlot && modelQueue.isEmpty() && !refillDoneThisRound &&
                        quotaConsumingAttempts < GeminiModelResolver.MAX_CHAT_MODELS_PER_TURN
                    ) {
                        refillDoneThisRound = true
                        val replacements = GeminiModelResolver.resolveChatModelsForTurn(appContext, cleanKey)
                        for (rep in replacements) {
                            val cleanRep = rep.removePrefix("models/").trim()
                            if (cleanRep.isNotEmpty() && !triedThisRound.contains(cleanRep)) {
                                modelQueue.addLast(cleanRep)
                            }
                        }
                    }
                }
            }

            if (roundOutcome == null) {
                if (transient429Count > 0 && lastHttpStatus == 429) {
                    GeminiModelResolver.markChatTransientCooldown(lastTransient429DelayMs)
                }
                return@withContext ChatStreamResult(
                    finalText = accumulatedText.toString(),
                    toolLogs = accumulatedLogs,
                    groundingSources = accumulatedSources.values.toList(),
                    webSearchQueries = accumulatedQueries.toList(),
                    modelUsed = modelUsed,
                    httpStatus = lastHttpStatus,
                    error = lastError.ifBlank { "Unable to reach JARVIS Engine right now." }
                )
            }

            if (roundOutcome.functionCalls.isEmpty()) {
                return@withContext ChatStreamResult(
                    finalText = accumulatedText.toString().trim(),
                    toolLogs = accumulatedLogs,
                    groundingSources = accumulatedSources.values.toList(),
                    webSearchQueries = accumulatedQueries.toList(),
                    modelUsed = modelUsed,
                    httpStatus = roundOutcome.httpStatus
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
        } finally {
            GeminiModelResolver.endUserChatTurn()
        }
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
        val isAuthError: Boolean = false,
        val retryAfterHeader: String? = null,
        val rawErrorBody: String = ""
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

    private fun buildRequestPayload(
        model: String,
        systemInstruction: String,
        contents: JSONArray,
        functionDeclarations: JSONArray,
        webSearchEnabled: Boolean,
        includeGoogleSearch: Boolean,
        thinkingBudget: Int?,
        includeThinkingConfig: Boolean
    ): JSONObject {
        val toolsArr = buildChatToolsArray(
            functionDeclarations = functionDeclarations,
            webSearchEnabled = webSearchEnabled,
            includeGoogleSearch = includeGoogleSearch
        )

        return JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
            )
            put("contents", contents)
            put(
                "generationConfig",
                buildGenerationConfig(
                    model = model,
                    thinkingBudget = thinkingBudget,
                    includeThinkingConfig = includeThinkingConfig
                )
            )
            if (toolsArr.length() > 0) {
                put("tools", toolsArr)
            }
        }
    }

    private fun executeSingleSseRound(
        apiKey: String,
        model: String,
        systemInstruction: String,
        contents: JSONArray,
        functionDeclarations: JSONArray,
        webSearchEnabled: Boolean,
        thinkingBudget: Int?,
        onTokenDelta: (String) -> Unit
    ): SingleRoundOutcome {
        val cleanModel = model.removePrefix("models/").trim().lowercase(Locale.ROOT)
        val hadThinkingConfig = buildGenerationConfig(
            model = model,
            thinkingBudget = thinkingBudget,
            includeThinkingConfig = true
        ).has("thinkingConfig")
        var includeThinking = true
        var includeGoogleSearch = webSearchEnabled && !combinedSearchUnsupportedModels.contains(cleanModel)

        var outcome = executeSsePost(
            apiKey = apiKey,
            model = model,
            systemInstruction = systemInstruction,
            contents = contents,
            functionDeclarations = functionDeclarations,
            webSearchEnabled = webSearchEnabled,
            includeGoogleSearch = includeGoogleSearch,
            thinkingBudget = thinkingBudget,
            includeThinkingConfig = includeThinking,
            onTokenDelta = onTokenDelta
        )

        repeat(2) {
            if (outcome.httpStatus != 400 || outcome.isAuthError) return@repeat
            val lowerErr = outcome.error.orEmpty().lowercase(Locale.ROOT)
            val combinedWasSent = includeGoogleSearch && webSearchEnabled && functionDeclarations.length() > 0
            val explicitSearchReject = combinedWasSent && looksLikeCombinedSearchRejection(lowerErr)
            val shouldStripSearchFirst = explicitSearchReject || (combinedWasSent && !includeThinking)
            val shouldStripThinking = includeThinking && hadThinkingConfig && !explicitSearchReject

            if (shouldStripSearchFirst && combinedSearchUnsupportedModels.add(cleanModel)) {
                JarvisPipelineDiagnostics.recordError(
                    "GeminiChatClient",
                    "Combined googleSearch + functionDeclarations rejected HTTP 400 on $cleanModel — caching unsupported & retrying with perform_web_search"
                )
                includeGoogleSearch = false
                outcome = executeSsePost(
                    apiKey = apiKey,
                    model = model,
                    systemInstruction = systemInstruction,
                    contents = contents,
                    functionDeclarations = functionDeclarations,
                    webSearchEnabled = webSearchEnabled,
                    includeGoogleSearch = false,
                    thinkingBudget = thinkingBudget,
                    includeThinkingConfig = includeThinking,
                    onTokenDelta = onTokenDelta
                )
            } else if (shouldStripThinking) {
                android.util.Log.w(TAG, "Retrying $model SSE without thinkingConfig after HTTP 400: ${outcome.error}")
                includeThinking = false
                outcome = executeSsePost(
                    apiKey = apiKey,
                    model = model,
                    systemInstruction = systemInstruction,
                    contents = contents,
                    functionDeclarations = functionDeclarations,
                    webSearchEnabled = webSearchEnabled,
                    includeGoogleSearch = includeGoogleSearch,
                    thinkingBudget = thinkingBudget,
                    includeThinkingConfig = false,
                    onTokenDelta = onTokenDelta
                )
            } else if (combinedWasSent && combinedSearchUnsupportedModels.add(cleanModel)) {
                JarvisPipelineDiagnostics.recordError(
                    "GeminiChatClient",
                    "Combined googleSearch + functionDeclarations fallback HTTP 400 on $cleanModel — caching unsupported"
                )
                includeGoogleSearch = false
                outcome = executeSsePost(
                    apiKey = apiKey,
                    model = model,
                    systemInstruction = systemInstruction,
                    contents = contents,
                    functionDeclarations = functionDeclarations,
                    webSearchEnabled = webSearchEnabled,
                    includeGoogleSearch = false,
                    thinkingBudget = thinkingBudget,
                    includeThinkingConfig = includeThinking,
                    onTokenDelta = onTokenDelta
                )
            } else {
                return@repeat
            }
        }

        // Unary :generateContent fallback ONLY if SSE yielded zero visible text/tool-calls AND
        // either returned an empty 200 stream or failed on an SSE-specific transport/406 quirk.
        val shouldTryUnaryFallback = outcome.emittedText.isEmpty() &&
            outcome.functionCalls.isEmpty() &&
            !outcome.isAuthError &&
            ((outcome.error == null) ||
                outcome.httpStatus == 200 ||
                outcome.httpStatus == 406)

        if (shouldTryUnaryFallback) {
            val unary = executeSingleUnaryRound(
                apiKey = apiKey,
                model = model,
                systemInstruction = systemInstruction,
                contents = contents,
                functionDeclarations = functionDeclarations,
                webSearchEnabled = webSearchEnabled,
                thinkingBudget = thinkingBudget,
                onTokenDelta = onTokenDelta
            )
            if (unary.error == null && (unary.emittedText.isNotEmpty() || unary.functionCalls.isNotEmpty())) {
                return unary
            }
            if (outcome.error == null && unary.error != null) {
                return unary
            }
            if (outcome.error == null && outcome.emittedText.isEmpty() && outcome.functionCalls.isEmpty()) {
                return outcome.copy(error = "JARVIS Engine returned an empty response.")
            }
        }
        return outcome
    }

    private fun executeSsePost(
        apiKey: String,
        model: String,
        systemInstruction: String,
        contents: JSONArray,
        functionDeclarations: JSONArray,
        webSearchEnabled: Boolean,
        includeGoogleSearch: Boolean,
        thinkingBudget: Int?,
        includeThinkingConfig: Boolean,
        onTokenDelta: (String) -> Unit
    ): SingleRoundOutcome {
        val bodyJson = buildRequestPayload(
            model = model,
            systemInstruction = systemInstruction,
            contents = contents,
            functionDeclarations = functionDeclarations,
            webSearchEnabled = webSearchEnabled,
            includeGoogleSearch = includeGoogleSearch,
            thinkingBudget = thinkingBudget,
            includeThinkingConfig = includeThinkingConfig
        )
        val base = (baseUrlOverride ?: GeminiModelResolver.baseUrlOverrideForTesting ?: DEFAULT_BASE_URL).trimEnd('/')
        val cleanModel = model.removePrefix("models/").trim()
        val url = "$base/v1beta/models/$cleanModel:streamGenerateContent?alt=sse&key=$apiKey"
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
                    val errText = response.body?.string()?.take(2000).orEmpty()
                    val retryAfter = response.header("Retry-After")
                    runCatching {
                        val safeBody = com.jarvis.assistant.automation.AccessibilityServiceHealth
                            .sanitizeDiagnosticText(errText, 600)
                        android.util.Log.e(TAG, "Chat SSE failed on $cleanModel: HTTP $code, body=$safeBody")
                    }
                    val lowerErr = errText.lowercase()
                    val isAuthErr = code in listOf(401, 403) ||
                        (code == 400 && (
                            lowerErr.contains("api_key_invalid") ||
                                lowerErr.contains("api key not valid") ||
                                lowerErr.contains("invalid api key")
                            ))
                    val friendly = when {
                        isAuthErr -> "API key rejected (HTTP $code). Verify your key in Settings."
                        code == 429 -> "JARVIS Engine rate limit hit (HTTP 429). Please retry in a few seconds."
                        else -> extractFriendlyGeminiError(errText, code)
                    }
                    return SingleRoundOutcome(
                        httpStatus = code,
                        error = friendly,
                        isAuthError = isAuthErr,
                        retryAfterHeader = retryAfter,
                        rawErrorBody = errText
                    )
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
                                android.util.Log.e(TAG, "Chat SSE chunk error on $cleanModel: HTTP $errCode, message=${errMsg.take(400)}")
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
                        parseCandidateNode(
                            chunk = chunk,
                            calls = calls,
                            sources = sources,
                            queries = queries,
                            onVisibleTextDelta = { delta ->
                                roundText.append(delta)
                                onTokenDelta(delta)
                            }
                        )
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
            runCatching { android.util.Log.e(TAG, "Chat SSE exception on $cleanModel: ${e.message}") }
            SingleRoundOutcome(httpStatus = 0, error = e.message ?: "Network error")
        } finally {
            activeCallRef.compareAndSet(call, null)
        }
    }

    private fun executeSingleUnaryRound(
        apiKey: String,
        model: String,
        systemInstruction: String,
        contents: JSONArray,
        functionDeclarations: JSONArray,
        webSearchEnabled: Boolean,
        thinkingBudget: Int?,
        onTokenDelta: (String) -> Unit
    ): SingleRoundOutcome {
        val cleanModelLower = model.removePrefix("models/").trim().lowercase(Locale.ROOT)
        var includeThinking = true
        var includeGoogleSearch = webSearchEnabled && !combinedSearchUnsupportedModels.contains(cleanModelLower)
        val hadThinkingConfig = buildGenerationConfig(
            model = model,
            thinkingBudget = thinkingBudget,
            includeThinkingConfig = true
        ).has("thinkingConfig")

        repeat(3) {
            val bodyJson = buildRequestPayload(
                model = model,
                systemInstruction = systemInstruction,
                contents = contents,
                functionDeclarations = functionDeclarations,
                webSearchEnabled = webSearchEnabled,
                includeGoogleSearch = includeGoogleSearch,
                thinkingBudget = thinkingBudget,
                includeThinkingConfig = includeThinking
            )
            val base = (baseUrlOverride ?: GeminiModelResolver.baseUrlOverrideForTesting ?: DEFAULT_BASE_URL).trimEnd('/')
            val cleanModel = model.removePrefix("models/").trim()
            val url = "$base/v1beta/models/$cleanModel:generateContent?key=$apiKey"
            val req = Request.Builder()
                .url(url)
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val call = okHttp.newCall(req)
            activeCallRef.set(call)
            val res = try {
                call.execute().use { response ->
                    val code = response.code
                    val raw = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val retryAfter = response.header("Retry-After")
                        val lowerErr = raw.lowercase()
                        val isAuthErr = code in listOf(401, 403) ||
                            (code == 400 && (
                                lowerErr.contains("api_key_invalid") ||
                                    lowerErr.contains("api key not valid") ||
                                    lowerErr.contains("invalid api key")
                                ))
                        val friendly = when {
                            isAuthErr -> "API key rejected (HTTP $code). Verify your key in Settings."
                            code == 429 -> "JARVIS Engine rate limit hit (HTTP 429). Please retry in a few seconds."
                            else -> extractFriendlyGeminiError(raw, code)
                        }
                        return@use SingleRoundOutcome(
                            httpStatus = code,
                            error = friendly,
                            isAuthError = isAuthErr,
                            retryAfterHeader = retryAfter,
                            rawErrorBody = raw.take(2000)
                        )
                    }
                    val root = JSONObject(raw)
                    val calls = mutableListOf<ParsedFnCall>()
                    val sources = linkedMapOf<String, GroundingSource>()
                    val queries = linkedSetOf<String>()
                    val sb = StringBuilder()
                    parseCandidateNode(
                        chunk = root,
                        calls = calls,
                        sources = sources,
                        queries = queries,
                        onVisibleTextDelta = { delta ->
                            sb.append(delta)
                            onTokenDelta(delta)
                        }
                    )
                    SingleRoundOutcome(
                        emittedText = sb.toString(),
                        functionCalls = calls,
                        groundingSources = sources.values.toList(),
                        webSearchQueries = queries.toList(),
                        httpStatus = code
                    )
                }
            } catch (e: Exception) {
                SingleRoundOutcome(httpStatus = 0, error = e.message ?: "Network error")
            } finally {
                activeCallRef.compareAndSet(call, null)
            }

            if (res.httpStatus == 400 && !res.isAuthError) {
                val lowerErr = res.error.orEmpty().lowercase(Locale.ROOT)
                val combinedWasSent = includeGoogleSearch && webSearchEnabled && functionDeclarations.length() > 0
                val explicitSearchReject = combinedWasSent && looksLikeCombinedSearchRejection(lowerErr)
                if ((explicitSearchReject || (combinedWasSent && !includeThinking)) &&
                    combinedSearchUnsupportedModels.add(cleanModelLower)
                ) {
                    JarvisPipelineDiagnostics.recordError(
                        "GeminiChatClient",
                        "Unary HTTP 400 rejected combined search on $cleanModelLower — caching unsupported & retrying without googleSearch"
                    )
                    includeGoogleSearch = false
                } else if (includeThinking && hadThinkingConfig) {
                    includeThinking = false
                } else if (combinedWasSent && combinedSearchUnsupportedModels.add(cleanModelLower)) {
                    includeGoogleSearch = false
                } else {
                    return res
                }
            } else {
                return res
            }
        }
        return SingleRoundOutcome(httpStatus = 0, error = "Unable to reach JARVIS Engine right now.")
    }

    private fun parseCandidateNode(
        chunk: JSONObject,
        calls: MutableList<ParsedFnCall>,
        sources: MutableMap<String, GroundingSource>,
        queries: MutableSet<String>,
        onVisibleTextDelta: (String) -> Unit
    ) {
        val candidates = chunk.optJSONArray("candidates") ?: return
        val first = candidates.optJSONObject(0) ?: return
        extractGroundingSources(first).forEach { src ->
            if (src.url.isNotBlank()) sources[src.url] = src
        }
        extractWebSearchQueries(first).forEach { q ->
            if (q.isNotBlank()) queries.add(q)
        }
        val parts = first.optJSONObject("content")?.optJSONArray("parts") ?: return
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            val isThought = part.optBoolean("thought", false)
            if (!isThought) {
                val delta = part.optString("text", "")
                if (delta.isNotEmpty()) {
                    onVisibleTextDelta(delta)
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
        private const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
        private const val MAX_INLINE_MEDIA_BYTES = 8L * 1024L * 1024L
        const val DEFAULT_EXPRESSIVE_CHAT_TEMPERATURE = 0.9

        private val combinedSearchUnsupportedModels = ConcurrentHashMap.newKeySet<String>()

        internal fun isCombinedSearchUnsupported(modelId: String): Boolean {
            val clean = modelId.removePrefix("models/").trim().lowercase(Locale.ROOT)
            return combinedSearchUnsupportedModels.contains(clean)
        }

        fun clearCombinedSearchCacheForTesting() {
            combinedSearchUnsupportedModels.clear()
        }

        internal fun buildChatToolsArray(
            functionDeclarations: JSONArray,
            webSearchEnabled: Boolean,
            includeGoogleSearch: Boolean = webSearchEnabled
        ): JSONArray {
            val toolsArr = JSONArray()
            if (functionDeclarations.length() > 0) {
                toolsArr.put(JSONObject().put("functionDeclarations", functionDeclarations))
            }
            if (webSearchEnabled && includeGoogleSearch) {
                toolsArr.put(JSONObject().put("googleSearch", JSONObject()))
            }
            return toolsArr
        }

        private fun looksLikeCombinedSearchRejection(lowerError: String): Boolean {
            return lowerError.contains("google_search") ||
                lowerError.contains("googlesearch") ||
                lowerError.contains("multiple tools") ||
                lowerError.contains("grounding") ||
                (lowerError.contains("tool") && (
                    lowerError.contains("unsupported") ||
                        lowerError.contains("not supported") ||
                        lowerError.contains("invalid") ||
                        lowerError.contains("cannot")
                    ))
        }

        private val COMPLEX_THINKING_KEYWORDS = listOf(
            "code", "kotlin", "python", "java", "script", "debug", "error", "stack",
            "algorithm", "architect", "architecture", "analyze", "analysis", "compare",
            "explain in detail", "step by step", "math", "prove", "derive", "sql",
            "json", "regex", "refactor", "optimize", "plan", "strategy", "write an essay",
            "summarize", "legal", "medical", "calculate", "equation"
        )

        /**
         * Adaptive thinking budget: casual / conversational prompts like `"Kaise ho?"` get
         * `thinkingBudget = 0` for instant first-token latency; complex coding/analysis/media
         * turns leave `thinkingBudget` unset (`null`) so Gemini thinks freely.
         */
        internal fun resolveThinkingBudgetForPrompt(
            prompt: String,
            hasMedia: Boolean,
            thinkDeeperEnabled: Boolean = false
        ): Int? {
            if (thinkDeeperEnabled) return 4096
            if (hasMedia) return null
            val trimmed = prompt.trim()
            if (trimmed.isEmpty()) return 0
            val words = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }
            val lower = trimmed.lowercase()
            val isComplex = trimmed.length > 140 ||
                words.size > 24 ||
                trimmed.contains("```") ||
                COMPLEX_THINKING_KEYWORDS.any { lower.contains(it) }
            return if (isComplex) null else 0
        }

        internal fun buildGenerationConfig(
            model: String,
            thinkingBudget: Int?,
            includeThinkingConfig: Boolean
        ): JSONObject {
            val cfg = JSONObject().put("temperature", DEFAULT_EXPRESSIVE_CHAT_TEMPERATURE)
            val lowerModel = model.lowercase()
            val supportsThinkingConfig = lowerModel.contains("2.5") ||
                lowerModel.contains("3.") ||
                lowerModel.contains("4.") ||
                lowerModel.contains("hydrogen") ||
                lowerModel.contains("thinking")
            if (includeThinkingConfig && thinkingBudget != null && supportsThinkingConfig) {
                cfg.put("thinkingConfig", JSONObject().put("thinkingBudget", thinkingBudget))
            }
            return cfg
        }
    }
}
