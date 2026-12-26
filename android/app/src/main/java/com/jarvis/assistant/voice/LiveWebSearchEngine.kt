package com.jarvis.assistant.voice

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.jarvis.assistant.automation.AccessibilityServiceHealth
import com.jarvis.assistant.data.GroundingSource
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class SearchDepth(val wireValue: String) {
    QUICK("quick"),
    DEEP("deep");

    companion object {
        fun fromWire(raw: String?, default: SearchDepth = QUICK): SearchDepth {
            return when (raw?.trim()?.lowercase(Locale.ROOT)) {
                "deep", "detailed", "full" -> DEEP
                "quick", "fast", "brief", "short" -> QUICK
                else -> default
            }
        }
    }
}

sealed class SearchResult(val diagnosticCode: String) {
    data class Success(
        val summary: String,
        val sources: List<GroundingSource>,
        val webSearchQueries: List<String> = emptyList(),
        val fromCache: Boolean = false,
        val modelUsed: String = "",
        val depth: SearchDepth = SearchDepth.QUICK
    ) : SearchResult(if (fromCache) "SUCCESS_CACHE" else "SUCCESS")

    data class DisabledInSettings(
        val message: String = "Web Search is turned OFF in Jovin Settings."
    ) : SearchResult("DISABLED_IN_SETTINGS")

    data class NetworkOffline(
        val message: String = "Device is offline. Connect to the internet and try again."
    ) : SearchResult("NETWORK_OFFLINE")

    data class InvalidApiKey(
        val message: String = HumanSpokenErrorFormatter.toPlainSpokenMessage("INVALID_API_KEY", "english")
    ) : SearchResult("INVALID_API_KEY")

    data class BadRequestOrModel(
        val httpCode: Int,
        val message: String
    ) : SearchResult("BAD_REQUEST_HTTP_$httpCode")

    data class QuotaExceeded(
        val message: String = HumanSpokenErrorFormatter.toPlainSpokenMessage("QUOTA_429", "english"),
        val retryAfterMs: Long = LiveWebSearchEngine.QUOTA_CIRCUIT_BREAKER_MS
    ) : SearchResult("QUOTA_EXCEEDED")

    data class NetworkTimeout(
        val message: String = HumanSpokenErrorFormatter.toPlainSpokenMessage("TIMEOUT", "english")
    ) : SearchResult("NETWORK_TIMEOUT")

    data class EmptyResults(
        val message: String = "No current grounded results found for this query."
    ) : SearchResult("EMPTY_RESULTS")

    data class UnexpectedError(
        val message: String
    ) : SearchResult("UNEXPECTED_ERROR")

    fun toToolJson(query: String): JSONObject {
        return when (this) {
            is Success -> {
                val sourcesArr = JSONArray()
                sources.forEach { src ->
                    sourcesArr.put(JSONObject().put("title", src.title).put("url", src.url))
                }
                val queriesArr = JSONArray()
                webSearchQueries.forEach { q -> queriesArr.put(q) }
                JSONObject().apply {
                    put("ok", true)
                    put("status", diagnosticCode)
                    put("cached", fromCache)
                    put("depth", depth.wireValue)
                    put("query", query)
                    put("answer", summary)
                    put("sources", sourcesArr)
                    put("webSearchQueries", queriesArr)
                    put(
                        "message",
                        if (fromCache) {
                            "Retrieved cached grounded answer for '$query' (${sources.size} sources)."
                        } else {
                            "Searched Google for '$query' (${sources.size} sources)."
                        }
                    )
                }
            }

            is DisabledInSettings -> JSONObject()
                .put("ok", false)
                .put("status", diagnosticCode)
                .put("message", message)

            is NetworkOffline -> JSONObject()
                .put("ok", false)
                .put("status", diagnosticCode)
                .put("error", message)
                .put("message", message)

            is InvalidApiKey -> JSONObject()
                .put("ok", false)
                .put("status", diagnosticCode)
                .put("error", message)
                .put("message", message)

            is BadRequestOrModel -> JSONObject()
                .put("ok", false)
                .put("status", diagnosticCode)
                .put("httpCode", httpCode)
                .put("error", message)
                .put("message", message)

            is QuotaExceeded -> JSONObject()
                .put("ok", false)
                .put("status", diagnosticCode)
                .put("error", message)
                .put("message", message)

            is NetworkTimeout -> JSONObject()
                .put("ok", false)
                .put("status", diagnosticCode)
                .put("error", message)
                .put("message", message)

            is EmptyResults -> JSONObject()
                .put("ok", false)
                .put("status", diagnosticCode)
                .put("error", message)
                .put("message", message)

            is UnexpectedError -> JSONObject()
                .put("ok", false)
                .put("status", diagnosticCode)
                .put("error", message)
                .put("message", message)
        }
    }
}

/**
 * Isolated, Settings-Controlled Gemini Flash Google Search Grounding Engine.
 *
 * Guarantees:
 * - Strictly enforces `webSearchEnabled` before touching cache or network.
 * - Pre-checks `ConnectivityManager` to fail fast (<100ms) with `NetworkOffline` when offline.
 * - Uses a 5-minute TTL, 20-entry LRU in-memory cache keyed by normalized `(query, location, depth)`.
 * - Sends ONLY `contents` + `"tools": [{"googleSearch": {}}]` (zero `functionDeclarations`,
 *   zero `responseMimeType`, zero deprecated `googleSearchRetrieval`).
 * - Never requests GPS permissions; `location_hint` is strictly optional conversational text.
 * - Never logs API keys or authorization headers.
 */
class LiveWebSearchEngine(
    private val appContext: Context? = null,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val models: List<String> = emptyList(),
    private val retryDelayMs: Long = DEFAULT_RETRY_DELAY_MS,
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val maxCacheEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
    private val connectivityChecker: () -> Boolean = { defaultIsOnline(appContext) },
    private val okHttpClient: OkHttpClient = defaultOkHttpClient()
) {
    private data class CacheKey(
        val normalizedQuery: String,
        val normalizedLocation: String,
        val depth: SearchDepth
    )

    private data class CacheEntry(
        val storedAtMs: Long,
        val summary: String,
        val sources: List<GroundingSource>,
        val webSearchQueries: List<String> = emptyList(),
        val modelUsed: String
    )

    private val cacheLock = Any()
    private val lruCache = object : LinkedHashMap<CacheKey, CacheEntry>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, CacheEntry>?): Boolean {
            return size > maxCacheEntries
        }
    }

    /** Optional event-driven retry queue (strictly read-only WEB_SEARCH; max 1 attempt, 0 polling). */
    @Volatile
    var retryQueue: PendingRetryQueue? = null

    fun clearCache() {
        synchronized(cacheLock) {
            lruCache.clear()
        }
    }

    fun cacheSize(): Int = synchronized(cacheLock) { lruCache.size }

    suspend fun search(
        query: String,
        apiKey: String,
        isEnabled: Boolean,
        locationHint: String = "",
        depth: SearchDepth = SearchDepth.QUICK,
        isRetryAttempt: Boolean = false
    ): SearchResult {
        if (!isEnabled) {
            return record(SearchResult.DisabledInSettings())
        }

        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return record(SearchResult.BadRequestOrModel(400, "Missing search query."))
        }

        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(apiKey)
        if (!JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) {
            return record(SearchResult.InvalidApiKey("API key is not configured or has invalid format."))
        }

        val cleanLocation = locationHint.trim()
        val cacheKey = CacheKey(
            normalizedQuery = normalizeCacheToken(cleanQuery),
            normalizedLocation = normalizeCacheToken(cleanLocation),
            depth = depth
        )
        val nowMs = nowMsProvider()

        synchronized(cacheLock) {
            val existing = lruCache[cacheKey]
            if (existing != null) {
                if ((nowMs - existing.storedAtMs) <= cacheTtlMs) {
                    return record(
                        SearchResult.Success(
                            summary = existing.summary,
                            sources = existing.sources,
                            webSearchQueries = existing.webSearchQueries,
                            fromCache = true,
                            modelUsed = existing.modelUsed,
                            depth = depth
                        )
                    )
                } else {
                    lruCache.remove(cacheKey)
                }
            }
        }

        // Fast offline pre-check (<100ms) before firing OkHttp
        val isOnline = runCatching { connectivityChecker() }.getOrDefault(true)
        if (!isOnline) {
            if (!isRetryAttempt) {
                retryQueue?.enqueueIfAllowed(
                    kind = PendingRetryKind.WEB_SEARCH,
                    query = cleanQuery,
                    trigger = PendingRetryTrigger.NETWORK_ONLINE,
                    locationHint = cleanLocation,
                    nowMs = nowMs
                )
            }
            return record(SearchResult.NetworkOffline())
        }

        return withContext(Dispatchers.IO) {
            val requestBody = buildSearchRequestPayload(
                query = cleanQuery,
                locationHint = cleanLocation,
                depth = depth,
                nowMs = nowMs,
                zoneId = zoneIdProvider()
            )
            val bodyString = requestBody.toString()
            val useDynamicResolver = baseUrl == DEFAULT_BASE_URL && models.isEmpty()
            val initialCandidates = if (useDynamicResolver) {
                GeminiModelResolver.resolveForegroundToolModels(appContext, cleanKey)
            } else {
                models.ifEmpty { GeminiModelResolver.resolveForegroundToolModels(appContext, cleanKey) }.distinct()
            }.filterNot { it.equals("gemini-2.5-flash", ignoreCase = true) }
                .ifEmpty {
                    if (useDynamicResolver) {
                        GeminiModelResolver.resolveChatModelsForTurn(appContext, cleanKey)
                            .filterNot { it.equals("gemini-2.5-flash", ignoreCase = true) }
                    } else {
                        models.distinct()
                    }
                }
            if (initialCandidates.isEmpty()) {
                return@withContext record(
                    if (GeminiModelResolver.isChatQuotaBlockedNow(nowMsProvider())) {
                        SearchResult.QuotaExceeded(
                            message = HumanSpokenErrorFormatter.toPlainSpokenMessage("QUOTA_429", "english"),
                            retryAfterMs = QUOTA_CIRCUIT_BREAKER_MS
                        )
                    } else {
                        SearchResult.EmptyResults(HumanSpokenErrorFormatter.toPlainSpokenMessage("UNAVAILABLE", "english"))
                    }
                )
            }
            val curNow = nowMsProvider()
            val healthyCandidates = initialCandidates.filter { cand ->
                val until = perModelQuotaBlockedUntilMs[cand.lowercase(Locale.ROOT)] ?: 0L
                val sharedBlocked = useDynamicResolver &&
                    ModelHealthAndQuotaTracker.isModelCoolingDownAcrossUtilityLanes(cand, curNow)
                val groundingBlocked = useDynamicResolver && GeminiModelResolver.isGroundingUnavailable(cleanKey, cand)
                curNow >= until && !sharedBlocked && !groundingBlocked
            }
            if (healthyCandidates.isEmpty()) {
                val earliestUntil = initialCandidates.minOfOrNull { cand ->
                    val localUntil = perModelQuotaBlockedUntilMs[cand.lowercase(Locale.ROOT)] ?: curNow
                    val sharedUntil = ModelHealthAndQuotaTracker.getHealth(ModelLane.BACKGROUND, cand, curNow).cooldownUntilMs
                    maxOf(localUntil, sharedUntil)
                } ?: (curNow + QUOTA_CIRCUIT_BREAKER_MS)
                val waitMs = (earliestUntil - curNow).coerceAtLeast(1_000L)
                val waitSec = ((waitMs + 999L) / 1000L).coerceAtLeast(1L).toInt()
                if (!isRetryAttempt) {
                    retryQueue?.enqueueIfAllowed(
                        kind = PendingRetryKind.WEB_SEARCH,
                        query = cleanQuery,
                        trigger = PendingRetryTrigger.COOLDOWN_END,
                        locationHint = cleanLocation,
                        cooldownDelayMs = waitMs,
                        nowMs = curNow
                    )
                }
                return@withContext record(
                    SearchResult.QuotaExceeded(
                        message = HumanSpokenErrorFormatter.toPlainSpokenMessage("QUOTA_429", "english", waitSec = waitSec),
                        retryAfterMs = waitMs
                    )
                )
            }
            val queue = ArrayDeque(healthyCandidates.take(MAX_SEARCH_ATTEMPTS))
            val attempted = mutableSetOf<String>()
            var totalAttempts = 0
            var refreshedAfter404 = false

            var lastFailure: SearchResult = SearchResult.EmptyResults()

            while (queue.isNotEmpty() && totalAttempts < MAX_SEARCH_ATTEMPTS) {
                val model = queue.removeFirst()
                if (!attempted.add(model)) continue
                totalAttempts++
                val callStartElapsed = android.os.SystemClock.elapsedRealtime()
                val attemptResult = executeSingleHttpCall(
                    model = model,
                    apiKey = cleanKey,
                    bodyJson = bodyString,
                    depth = depth
                )
                val callLatencyMs = (android.os.SystemClock.elapsedRealtime() - callStartElapsed).coerceAtLeast(0L)
                when (attemptResult) {
                    is SearchResult.Success -> {
                        com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                            domain = com.jarvis.assistant.diagnostics.FlightDomain.MODEL_429,
                            severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                            event = "SEARCH_MODEL_OK",
                            message = "LiveWebSearch OK on $model",
                            latencyMs = callLatencyMs,
                            meta = mapOf("model" to model, "http_status" to "200")
                        )
                        perModelQuotaBlockedUntilMs.remove(model.lowercase(Locale.ROOT))
                        if (useDynamicResolver) {
                            GeminiModelResolver.recordModelSuccess(ModelLane.BACKGROUND, model)
                        }
                        synchronized(cacheLock) {
                            lruCache[cacheKey] = CacheEntry(
                                storedAtMs = nowMsProvider(),
                                summary = attemptResult.summary,
                                sources = attemptResult.sources,
                                webSearchQueries = attemptResult.webSearchQueries,
                                modelUsed = attemptResult.modelUsed
                            )
                        }
                        return@withContext record(attemptResult)
                    }

                    is SearchResult.InvalidApiKey -> {
                        return@withContext record(attemptResult)
                    }

                    is SearchResult.QuotaExceeded -> {
                        com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                            domain = com.jarvis.assistant.diagnostics.FlightDomain.MODEL_429,
                            severity = com.jarvis.assistant.diagnostics.FlightSeverity.WARN,
                            event = "SEARCH_MODEL_429",
                            message = "LiveWebSearch 429 on $model (cooldown 180s)",
                            latencyMs = callLatencyMs,
                            meta = mapOf("model" to model, "http_status" to "429")
                        )
                        // Shared >= 180s per-model cooldown isolation across all background callers.
                        val nowAfter = nowMsProvider()
                        perModelQuotaBlockedUntilMs[model.lowercase(Locale.ROOT)] = nowAfter + QUOTA_CIRCUIT_BREAKER_MS
                        lastFailure = attemptResult
                        if (useDynamicResolver) {
                            if (attemptResult.message.contains("grounding", ignoreCase = true) ||
                                attemptResult.message.contains("search", ignoreCase = true)
                            ) {
                                GeminiModelResolver.markGroundingUnavailable(cleanKey, model)
                            }
                            GeminiModelResolver.recordModelFailure(
                                lane = ModelLane.BACKGROUND,
                                modelId = model,
                                httpOrWsCode = 429,
                                detail = "Per-model search cooldown 180s",
                                cooldownMsOverride = QUOTA_CIRCUIT_BREAKER_MS,
                                nowMs = nowAfter
                            )
                        }
                    }

                    is SearchResult.BadRequestOrModel -> {
                        lastFailure = attemptResult
                        val errLower = attemptResult.message.lowercase(Locale.ROOT)
                        val isGroundingReject = errLower.contains("google_search") ||
                            errLower.contains("googlesearch") ||
                            errLower.contains("grounding") ||
                            errLower.contains("search tool") ||
                            errLower.contains("paid tier") ||
                            errLower.contains("billing") ||
                            attemptResult.httpCode == 403
                        if (isGroundingReject && useDynamicResolver) {
                            GeminiModelResolver.markGroundingUnavailable(cleanKey, model)
                        }
                        if (useDynamicResolver) {
                            GeminiModelResolver.recordModelFailure(
                                lane = ModelLane.BACKGROUND,
                                modelId = model,
                                httpOrWsCode = attemptResult.httpCode,
                                detail = attemptResult.message
                            )
                        }
                        if (attemptResult.httpCode == 404 && useDynamicResolver && !refreshedAfter404 && totalAttempts < MAX_SEARCH_ATTEMPTS) {
                            refreshedAfter404 = true
                            GeminiModelResolver
                                .refreshBackgroundModelsAfter404(appContext, cleanKey, model)
                                .filterNot { it.equals("gemini-2.5-flash", ignoreCase = true) }
                                .forEach { cand -> if (cand !in attempted && queue.size < MAX_SEARCH_ATTEMPTS) queue.addLast(cand) }
                        }
                    }

                    is SearchResult.NetworkTimeout,
                    is SearchResult.EmptyResults,
                    is SearchResult.UnexpectedError,
                    is SearchResult.NetworkOffline,
                    is SearchResult.DisabledInSettings -> {
                        lastFailure = attemptResult
                    }
                }
            }

            if (!isRetryAttempt && lastFailure is SearchResult.QuotaExceeded) {
                val quotaFailure = lastFailure as SearchResult.QuotaExceeded
                retryQueue?.enqueueIfAllowed(
                    kind = PendingRetryKind.WEB_SEARCH,
                    query = cleanQuery,
                    trigger = PendingRetryTrigger.COOLDOWN_END,
                    locationHint = cleanLocation,
                    cooldownDelayMs = quotaFailure.retryAfterMs,
                    nowMs = nowMsProvider()
                )
            }
            record(lastFailure)
        }
    }

    private fun executeSingleHttpCall(
        model: String,
        apiKey: String,
        bodyJson: String,
        depth: SearchDepth
    ): SearchResult {
        val cleanBase = baseUrl.trimEnd('/')
        val url = "$cleanBase/v1beta/models/$model:generateContent?key=$apiKey"
        val req = Request.Builder()
            .url(url)
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return try {
            okHttpClient.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val sanitizedRaw = AccessibilityServiceHealth.sanitizeDiagnosticText(rawBody, 550)
                    val sanitizedErr = extractSanitizedErrorMessage(rawBody)
                    logSanitizedError("HTTP ${resp.code} from $model: rawBody=$sanitizedRaw")
                    return classifyHttpError(resp.code, sanitizedErr)
                }

                if (rawBody.isBlank()) {
                    logSanitizedError("HTTP ${resp.code} from $model returned empty response body")
                    return SearchResult.EmptyResults()
                }
                val root = JSONObject(rawBody)
                val firstCandidate = root.optJSONArray("candidates")?.optJSONObject(0)
                    ?: run {
                        logSanitizedError("HTTP ${resp.code} from $model had zero candidates: ${AccessibilityServiceHealth.sanitizeDiagnosticText(rawBody, 400)}")
                        return SearchResult.EmptyResults()
                    }
                val parts = firstCandidate.optJSONObject("content")?.optJSONArray("parts")
                val answerSb = StringBuilder()
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val part = parts.optJSONObject(i) ?: continue
                        if (part.optBoolean("thought", false)) continue
                        val t = part.optString("text", "")
                        if (t.isNotEmpty()) answerSb.append(t)
                    }
                }
                val summary = answerSb.toString().trim()
                val sources = parseGroundingSources(firstCandidate)
                val queries = parseWebSearchQueries(firstCandidate)
                if (summary.isEmpty() && sources.isEmpty()) {
                    return SearchResult.EmptyResults()
                }
                SearchResult.Success(
                    summary = summary.ifEmpty {
                        sources.take(3).joinToString("; ") { it.title }
                    },
                    sources = sources,
                    webSearchQueries = queries,
                    fromCache = false,
                    modelUsed = model,
                    depth = depth
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SocketTimeoutException) {
            logSanitizedError("Timeout on $model: ${e.message}")
            SearchResult.NetworkTimeout()
        } catch (e: IOException) {
            logSanitizedError("Network I/O error on $model: ${e.message}")
            SearchResult.NetworkTimeout("Web search network error. Please try again.")
        } catch (e: Exception) {
            val safe = AccessibilityServiceHealth.sanitizeDiagnosticText(e.message, 120)
            logSanitizedError("Unexpected error on $model: $safe")
            SearchResult.UnexpectedError(safe.ifBlank { "Unexpected search failure." })
        }
    }

    private fun classifyHttpError(code: Int, sanitizedErr: String): SearchResult {
        val lower = sanitizedErr.lowercase(Locale.ROOT)
        return when {
            code == 403 && (lower.contains("grounding") || lower.contains("google_search") || lower.contains("googlesearch") || lower.contains("search tool") || lower.contains("paid") || lower.contains("billing") || lower.contains("not available on free")) ->
                SearchResult.BadRequestOrModel(
                    403,
                    sanitizedErr.ifBlank { "Grounding unavailable on free tier for this model" }
                )
            code == 401 || code == 403 -> SearchResult.InvalidApiKey(
                HumanSpokenErrorFormatter.toPlainSpokenMessage("INVALID_API_KEY", "english")
            )
            code == 400 && (lower.contains("api_key_invalid") || lower.contains("api key not valid") || lower.contains("invalid api key")) ->
                SearchResult.InvalidApiKey(
                    HumanSpokenErrorFormatter.toPlainSpokenMessage("INVALID_API_KEY", "english")
                )
            code == 429 -> SearchResult.QuotaExceeded()
            code == 503 -> SearchResult.BadRequestOrModel(
                503,
                HumanSpokenErrorFormatter.toPlainSpokenMessage("BUSY_503", "english")
            )
            code == 400 || code == 404 -> SearchResult.BadRequestOrModel(
                code,
                sanitizedErr.ifBlank { HumanSpokenErrorFormatter.toPlainSpokenMessage("UNAVAILABLE", "english") }
            )
            else -> SearchResult.UnexpectedError(
                HumanSpokenErrorFormatter.toPlainSpokenMessage("UNEXPECTED", "english")
            )
        }
    }

    private fun extractSanitizedErrorMessage(rawBody: String): String {
        val parsed = runCatching {
            JSONObject(rawBody).optJSONObject("error")?.optString("message", "").orEmpty()
        }.getOrDefault("")
        return AccessibilityServiceHealth.sanitizeDiagnosticText(parsed.ifBlank { rawBody }, 140)
    }

    private fun logSanitizedError(message: String) {
        val clean = AccessibilityServiceHealth.sanitizeDiagnosticText(message, 600)
        runCatching { Log.e(TAG, clean) }
        JarvisPipelineDiagnostics.recordError("LiveWebSearchEngine", clean)
    }

    private fun <T : SearchResult> record(result: T): T {
        _lastResultCode.value = result.diagnosticCode
        if (result !is SearchResult.Success && result !is SearchResult.DisabledInSettings) {
            val detail = when (result) {
                is SearchResult.NetworkOffline -> result.message
                is SearchResult.InvalidApiKey -> result.message
                is SearchResult.BadRequestOrModel -> result.message
                is SearchResult.QuotaExceeded -> result.message
                is SearchResult.NetworkTimeout -> result.message
                is SearchResult.EmptyResults -> result.message
                is SearchResult.UnexpectedError -> result.message
                else -> result.diagnosticCode
            }
            JarvisPipelineDiagnostics.recordError(
                component = "LiveWebSearchEngine",
                message = "${result.diagnosticCode}: $detail"
            )
        }
        return result
    }

    companion object {
        private const val TAG = "LiveWebSearchEngine"
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
        const val DEFAULT_RETRY_DELAY_MS = 800L
        const val DEFAULT_CACHE_TTL_MS = 5 * 60 * 1000L
        const val DEFAULT_MAX_CACHE_ENTRIES = 20
        const val MAX_SEARCH_ATTEMPTS = 2
        const val QUOTA_CIRCUIT_BREAKER_MS = 180_000L

        val DEFAULT_SEARCH_MODELS: List<String> = emptyList()

        private val perModelQuotaBlockedUntilMs = ConcurrentHashMap<String, Long>()
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val LOCAL_DATE_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z", Locale.US)

        private val _lastResultCode = MutableStateFlow("NONE")
        val lastResultCode: StateFlow<String> = _lastResultCode.asStateFlow()

        fun resetLastResultCode() {
            _lastResultCode.value = "NONE"
            perModelQuotaBlockedUntilMs.clear()
        }

        fun resetQuotaCircuitBreakerForTesting() {
            perModelQuotaBlockedUntilMs.clear()
        }

        fun normalizeCacheToken(raw: String): String {
            return raw.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        }

        fun defaultOkHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .addInterceptor(com.jarvis.assistant.privacy.NetworkUrlPolicy.okHttpInterceptor())
                .build()
        }

        fun defaultIsOnline(context: Context?): Boolean {
            if (context == null) return true
            return runCatching {
                val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return@runCatching true
                val activeNetwork = cm.activeNetwork ?: return@runCatching false
                val caps = cm.getNetworkCapabilities(activeNetwork) ?: return@runCatching false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }.getOrDefault(true)
        }

        /**
         * Builds a strictly clean Gemini REST `generateContent` search request containing ONLY
         * `contents` and `"tools": [{"googleSearch": {}}]`.
         * ZERO `functionDeclarations`, ZERO `responseMimeType`, ZERO deprecated `googleSearchRetrieval`.
         */
        fun buildSearchRequestPayload(
            query: String,
            locationHint: String = "",
            depth: SearchDepth = SearchDepth.QUICK,
            nowMs: Long = System.currentTimeMillis(),
            zoneId: ZoneId = ZoneId.systemDefault()
        ): JSONObject {
            val localDateTime = Instant.ofEpochMilli(nowMs).atZone(zoneId).format(LOCAL_DATE_TIME_FORMAT)
            val locationClause = locationHint.trim().takeIf { it.isNotEmpty() }
                ?.let { "\nLocation context: $it" }
                .orEmpty()
            val depthDirective = when (depth) {
                SearchDepth.QUICK ->
                    "Return a crisp, accurate, spoken-ready factual answer in 2-3 concise sentences. Do NOT include raw URLs or markdown tables."
                SearchDepth.DEEP ->
                    "Return a thorough, accurate, structured factual summary with key numbers, dates, and context."
            }
            val promptText = buildString {
                appendLine("Current local date/time: $localDateTime$locationClause")
                appendLine("Use Google Search grounding to answer this query accurately:")
                appendLine(query.trim())
                append(depthDirective)
            }
            return JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", promptText))
                            )
                    )
                )
                put(
                    "tools",
                    JSONArray().put(JSONObject().put("googleSearch", JSONObject()))
                )
            }
        }

        fun parseGroundingSources(candidate: JSONObject): List<GroundingSource> {
            val out = linkedMapOf<String, GroundingSource>()
            val metadata = candidate.optJSONObject("groundingMetadata") ?: return emptyList()
            val chunks = metadata.optJSONArray("groundingChunks") ?: return emptyList()
            for (i in 0 until chunks.length()) {
                val web = chunks.optJSONObject(i)?.optJSONObject("web") ?: continue
                val url = web.optString("uri", "").trim()
                val title = web.optString("title", url).trim()
                if (url.isNotBlank() && !out.containsKey(url)) {
                    out[url] = GroundingSource(title = title.ifBlank { url }, url = url)
                }
            }
            return out.values.toList()
        }

        fun parseWebSearchQueries(candidate: JSONObject): List<String> {
            val metadata = candidate.optJSONObject("groundingMetadata") ?: return emptyList()
            val queriesArr = metadata.optJSONArray("webSearchQueries") ?: return emptyList()
            val out = LinkedHashSet<String>()
            for (i in 0 until queriesArr.length()) {
                val q = queriesArr.optString(i, "").trim()
                if (q.isNotEmpty()) out.add(q)
            }
            return out.toList()
        }
    }
}
