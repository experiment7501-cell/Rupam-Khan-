package com.jarvis.assistant.voice

import android.content.Context
import androidx.annotation.Keep
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@Keep
data class DiscoveredGeminiModel(
    val id: String,
    val displayName: String,
    val supportedMethods: Set<String>,
    val discoveredApiVersions: Set<String>
) {
    val shortId: String
        get() = id.removePrefix("models/").trim()

    val resourceName: String
        get() = "models/$shortId"

    val supportsBidiGenerateContent: Boolean
        get() = supportedMethods.any { it.equals("bidiGenerateContent", ignoreCase = true) }

    val supportsGenerateContent: Boolean
        get() = supportedMethods.any { it.equals("generateContent", ignoreCase = true) }
}

@Keep
data class LiveModelCandidate(
    val modelId: String,
    val discoveredApiVersions: Set<String>,
    val supportsNativeAudio: Boolean,
    val fromListModels: Boolean,
    val isManualOverride: Boolean = false
) {
    val preferredCompatApiVersion: String
        get() = when {
            discoveredApiVersions.contains(GeminiLiveClient.LIVE_API_VERSION_COMPAT) ->
                GeminiLiveClient.LIVE_API_VERSION_COMPAT
            discoveredApiVersions.contains(GeminiLiveClient.LIVE_API_VERSION_AFFECTIVE) ->
                GeminiLiveClient.LIVE_API_VERSION_AFFECTIVE
            else -> GeminiLiveClient.LIVE_API_VERSION_COMPAT
        }
}

@Keep
enum class ModelResolverStatus {
    UNCONFIGURED,
    LIST_MODELS_LIVE,
    LOCAL_FALLBACK
}

@Keep
data class ResolvedModelsSnapshot(
    val apiKeyFingerprint: String = "",
    val liveCandidates: List<LiveModelCandidate> = emptyList(),
    val chatCandidates: List<String> = emptyList(),
    val activeLiveModel: String = "",
    val activeLiveApiVersion: String = GeminiLiveClient.LIVE_API_VERSION_AFFECTIVE,
    val activeChatModel: String = "",
    val lastResolvedAtMs: Long = 0L,
    val resolvedFromListModels: Boolean = false,
    val manualLiveOverride: String = "",
    val manualChatOverride: String = "",
    val status: ModelResolverStatus = ModelResolverStatus.UNCONFIGURED
) {
    val resolvedLiveModel: String?
        get() = activeLiveModel.trim().ifBlank { null }

    val resolvedChatModel: String?
        get() = activeChatModel.trim().ifBlank { null }

    val effectiveStatus: ModelResolverStatus
        get() = when {
            resolvedFromListModels -> ModelResolverStatus.LIST_MODELS_LIVE
            status != ModelResolverStatus.UNCONFIGURED -> status
            activeLiveModel.isNotBlank() || activeChatModel.isNotBlank() -> ModelResolverStatus.LOCAL_FALLBACK
            else -> ModelResolverStatus.UNCONFIGURED
        }
}

/**
 * Dynamic, per-API-key 6-hour cached Gemini `ListModels` resolver (`v1alpha` + `v1beta`).
 *
 * - Queries `ListModels` for the active key and strictly filters capabilities:
 *   - Live Voice: `supportedGenerationMethods` MUST include `"bidiGenerateContent"`, prioritizing
 *     newest Gemini Native Audio Live models (`gemini-*-native-audio*`) before general Live slugs.
 *   - Text Chat: `supportedGenerationMethods` MUST include `"generateContent"`, supporting
 *     Hydrogen/flagship models when exposed on the key and prioritizing fast high-quality Flash models.
 * - Permanently excludes retired `2.0-flash-live` slugs from primary/fallback selection.
 * - Supports Developer Vault manual Live/Chat model overrides with automatic `ListModels` fallback
 *   if an override returns `404` or `1008`.
 */
object GeminiModelResolver {

    const val CACHE_TTL_MS: Long = 6L * 60L * 60L * 1000L
    private const val PREFS_OVERRIDES = "jarvis_dev_model_overrides_v1"
    private const val KEY_MANUAL_LIVE_OVERRIDE = "manual_live_model_override"
    private const val KEY_MANUAL_CHAT_OVERRIDE = "manual_chat_model_override"
    private const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
    private val RETIRED_LIVE_PREFIX = "gemini-2.0-" + "flash-live"

    private data class KeyModelCacheEntry(
        val fetchedAtMs: Long,
        val modelsByShortId: Map<String, DiscoveredGeminiModel>,
        val liveRanked: List<LiveModelCandidate>,
        val chatRanked: List<String>,
        val usedListModels: Boolean
    )

    private val cacheByKeyFingerprint = ConcurrentHashMap<String, KeyModelCacheEntry>()
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val resolverHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    var baseUrlOverrideForTesting: String? = null

    @Volatile
    var httpClientOverrideForTesting: OkHttpClient? = null

    private val _stateFlow = MutableStateFlow(ResolvedModelsSnapshot())
    val stateFlow: StateFlow<ResolvedModelsSnapshot> = _stateFlow.asStateFlow()
    val resolvedModelsFlow: StateFlow<ResolvedModelsSnapshot>
        get() = stateFlow

    fun getManualLiveOverride(context: Context?): String {
        val ctx = context?.applicationContext ?: return _stateFlow.value.manualLiveOverride
        return runCatching {
            ctx.getSharedPreferences(PREFS_OVERRIDES, Context.MODE_PRIVATE)
                .getString(KEY_MANUAL_LIVE_OVERRIDE, "")
                .orEmpty()
                .trim()
        }.getOrDefault("")
    }

    fun getManualChatOverride(context: Context?): String {
        val ctx = context?.applicationContext ?: return _stateFlow.value.manualChatOverride
        return runCatching {
            ctx.getSharedPreferences(PREFS_OVERRIDES, Context.MODE_PRIVATE)
                .getString(KEY_MANUAL_CHAT_OVERRIDE, "")
                .orEmpty()
                .trim()
        }.getOrDefault("")
    }

    fun setManualOverrides(
        context: Context,
        liveModelOverride: String?,
        chatModelOverride: String?
    ) {
        val appCtx = context.applicationContext
        val cleanLive = normalizeOverrideInput(liveModelOverride, addModelsPrefix = false)
        val cleanChat = normalizeOverrideInput(chatModelOverride, addModelsPrefix = false)
        runCatching {
            appCtx.getSharedPreferences(PREFS_OVERRIDES, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_MANUAL_LIVE_OVERRIDE, cleanLive)
                .putString(KEY_MANUAL_CHAT_OVERRIDE, cleanChat)
                .apply()
        }
        val cur = _stateFlow.value
        _stateFlow.value = cur.copy(
            manualLiveOverride = cleanLive,
            manualChatOverride = cleanChat,
            activeLiveModel = if (cleanLive.isNotBlank()) "models/$cleanLive" else {
                cur.liveCandidates.firstOrNull { !it.isManualOverride }?.modelId ?: cur.activeLiveModel
            },
            activeChatModel = cleanChat.ifBlank {
                cur.chatCandidates.firstOrNull() ?: cur.activeChatModel
            }
        )
    }

    fun clearModelCacheOnly() {
        cacheByKeyFingerprint.clear()
        val cur = _stateFlow.value
        _stateFlow.value = cur.copy(
            apiKeyFingerprint = "",
            liveCandidates = emptyList(),
            chatCandidates = emptyList(),
            lastResolvedAtMs = 0L,
            resolvedFromListModels = false
        )
    }

    fun clearAllOverridesAndCache(context: Context? = null) {
        context?.applicationContext?.let { ctx ->
            runCatching {
                ctx.getSharedPreferences(PREFS_OVERRIDES, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit()
            }
        }
        cacheByKeyFingerprint.clear()
        _stateFlow.value = ResolvedModelsSnapshot(status = ModelResolverStatus.UNCONFIGURED)
    }

    fun onApiKeyCleared(context: Context? = null) {
        clearAllOverridesAndCache(context)
        JarvisPipelineDiagnostics.updateLastTurn { cur ->
            cur.copy(
                liveModelId = "",
                chatModelId = "",
                resolvedFromListModels = false
            )
        }
    }

    fun clearCacheForTesting() {
        cacheByKeyFingerprint.clear()
        baseUrlOverrideForTesting = null
        httpClientOverrideForTesting = null
        _stateFlow.value = ResolvedModelsSnapshot()
    }

    fun prewarmAsync(context: Context?, apiKey: String) {
        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(apiKey)
        if (!JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) return
        val appCtx = context?.applicationContext
        refreshScope.launch {
            runCatching {
                resolveLiveCandidates(appCtx, cleanKey, forceRefresh = false)
            }
        }
    }

    fun recordActiveLiveResolution(
        modelId: String,
        apiVersion: String,
        fromListModels: Boolean
    ) {
        val norm = normalizeResourceName(modelId)
        val fromList = fromListModels || _stateFlow.value.resolvedFromListModels
        _stateFlow.value = _stateFlow.value.copy(
            activeLiveModel = norm,
            activeLiveApiVersion = apiVersion,
            resolvedFromListModels = fromList,
            status = when {
                fromList -> ModelResolverStatus.LIST_MODELS_LIVE
                norm.isNotBlank() -> ModelResolverStatus.LOCAL_FALLBACK
                else -> _stateFlow.value.status
            }
        )
    }

    fun recordActiveChatResolution(
        modelId: String,
        fromListModels: Boolean
    ) {
        val short = modelId.removePrefix("models/").trim()
        if (short.isBlank()) return
        val fromList = fromListModels || _stateFlow.value.resolvedFromListModels
        _stateFlow.value = _stateFlow.value.copy(
            activeChatModel = short,
            resolvedFromListModels = fromList,
            status = if (fromList) ModelResolverStatus.LIST_MODELS_LIVE else ModelResolverStatus.LOCAL_FALLBACK
        )
    }

    fun resolveLiveCandidates(
        context: Context?,
        apiKey: String,
        forceRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): List<LiveModelCandidate> {
        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(apiKey)
        val fp = keyFingerprint(cleanKey)
        val manualLive = getManualLiveOverride(context)
        val manualChat = getManualChatOverride(context)

        if (!JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) {
            _stateFlow.value = ResolvedModelsSnapshot(
                apiKeyFingerprint = "",
                liveCandidates = emptyList(),
                chatCandidates = emptyList(),
                activeLiveModel = "",
                activeChatModel = "",
                lastResolvedAtMs = 0L,
                resolvedFromListModels = false,
                manualLiveOverride = manualLive,
                manualChatOverride = manualChat,
                status = ModelResolverStatus.UNCONFIGURED
            )
            return emptyList()
        }

        val entry = getOrFetchEntry(cleanKey, fp, forceRefresh, nowMs)

        val resolvedBase = entry.liveRanked.takeIf { it.isNotEmpty() }
            ?: fallbackLiveCandidates()
        val withOverride = buildList {
            if (manualLive.isNotBlank() && !manualLive.contains(RETIRED_LIVE_PREFIX, ignoreCase = true)) {
                val matchedDiscovered = entry.modelsByShortId[manualLive.lowercase()]
                add(
                    LiveModelCandidate(
                        modelId = "models/$manualLive",
                        discoveredApiVersions = matchedDiscovered?.discoveredApiVersions
                            ?: setOf(
                                GeminiLiveClient.LIVE_API_VERSION_AFFECTIVE,
                                GeminiLiveClient.LIVE_API_VERSION_COMPAT
                            ),
                        supportsNativeAudio = manualLive.contains("native-audio", ignoreCase = true),
                        fromListModels = matchedDiscovered != null,
                        isManualOverride = true
                    )
                )
            }
            resolvedBase.forEach { cand ->
                if (none { it.modelId.equals(cand.modelId, ignoreCase = true) }) {
                    add(cand)
                }
            }
        }

        val chatList = mergeManualChatOverride(
            manualChat = manualChat,
            ranked = entry.chatRanked.takeIf { it.isNotEmpty() } ?: fallbackChatModels()
        )

        val firstLive = withOverride.firstOrNull()
        val fromList = entry.usedListModels
        _stateFlow.value = _stateFlow.value.copy(
            apiKeyFingerprint = fp,
            liveCandidates = withOverride,
            chatCandidates = chatList,
            activeLiveModel = firstLive?.modelId.orEmpty(),
            activeLiveApiVersion = GeminiLiveClient.LIVE_API_VERSION_AFFECTIVE,
            activeChatModel = chatList.firstOrNull().orEmpty(),
            lastResolvedAtMs = entry.fetchedAtMs,
            resolvedFromListModels = fromList,
            manualLiveOverride = manualLive,
            manualChatOverride = manualChat,
            status = if (fromList) ModelResolverStatus.LIST_MODELS_LIVE else ModelResolverStatus.LOCAL_FALLBACK
        )
        return withOverride
    }

    fun resolveChatModels(
        context: Context?,
        apiKey: String,
        forceRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): List<String> {
        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(apiKey)
        val fp = keyFingerprint(cleanKey)
        val manualLive = getManualLiveOverride(context)
        val manualChat = getManualChatOverride(context)

        if (!JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) {
            _stateFlow.value = ResolvedModelsSnapshot(
                apiKeyFingerprint = "",
                liveCandidates = emptyList(),
                chatCandidates = emptyList(),
                activeLiveModel = "",
                activeChatModel = "",
                lastResolvedAtMs = 0L,
                resolvedFromListModels = false,
                manualLiveOverride = manualLive,
                manualChatOverride = manualChat,
                status = ModelResolverStatus.UNCONFIGURED
            )
            return emptyList()
        }

        val entry = getOrFetchEntry(cleanKey, fp, forceRefresh, nowMs)

        val ranked = entry.chatRanked.takeIf { it.isNotEmpty() } ?: fallbackChatModels()
        val withOverride = mergeManualChatOverride(manualChat, ranked)
        val liveList = entry.liveRanked.takeIf { it.isNotEmpty() } ?: fallbackLiveCandidates()
        val fromList = entry.usedListModels

        _stateFlow.value = _stateFlow.value.copy(
            apiKeyFingerprint = fp,
            liveCandidates = liveList,
            chatCandidates = withOverride,
            activeLiveModel = _stateFlow.value.activeLiveModel.ifBlank { liveList.firstOrNull()?.modelId.orEmpty() },
            activeChatModel = withOverride.firstOrNull().orEmpty(),
            lastResolvedAtMs = entry.fetchedAtMs,
            resolvedFromListModels = fromList,
            manualLiveOverride = manualLive,
            manualChatOverride = manualChat,
            status = if (fromList) ModelResolverStatus.LIST_MODELS_LIVE else ModelResolverStatus.LOCAL_FALLBACK
        )
        return withOverride
    }

    fun refreshChatModelsAfter404(
        context: Context?,
        apiKey: String,
        failedModel: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<String> {
        val cleanFailed = failedModel.removePrefix("models/").trim()
        val refreshed = resolveChatModels(
            context = context,
            apiKey = apiKey,
            forceRefresh = true,
            nowMs = nowMs
        )
        val filtered = refreshed.filterNot { it.equals(cleanFailed, ignoreCase = true) }
        return if (filtered.isNotEmpty()) filtered else refreshed
    }

    fun refreshLiveCandidatesAfterReject(
        context: Context?,
        apiKey: String,
        failedModel: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<LiveModelCandidate> {
        val normFailed = normalizeResourceName(failedModel)
        val refreshed = resolveLiveCandidates(
            context = context,
            apiKey = apiKey,
            forceRefresh = true,
            nowMs = nowMs
        )
        val filtered = refreshed.filterNot { it.modelId.equals(normFailed, ignoreCase = true) }
        return if (filtered.isNotEmpty()) filtered else refreshed
    }

    private fun getOrFetchEntry(
        cleanKey: String,
        fingerprint: String,
        forceRefresh: Boolean,
        nowMs: Long
    ): KeyModelCacheEntry {
        val existing = cacheByKeyFingerprint[fingerprint]
        if (!forceRefresh && existing != null && (nowMs - existing.fetchedAtMs) < CACHE_TTL_MS) {
            return existing
        }

        val discovered = fetchAllListModels(cleanKey)
        if (discovered.isEmpty()) {
            // Preserve valid stale entry on transient network blip rather than throwing away real models
            if (existing != null && !forceRefresh) return existing
            val fallbackEntry = KeyModelCacheEntry(
                fetchedAtMs = nowMs,
                modelsByShortId = emptyMap(),
                liveRanked = fallbackLiveCandidates(),
                chatRanked = fallbackChatModels(),
                usedListModels = false
            )
            cacheByKeyFingerprint[fingerprint] = fallbackEntry
            return fallbackEntry
        }

        val byShortId = discovered.associateBy { it.shortId.lowercase() }
        val rankedLive = rankLiveModels(discovered)
        val rankedChat = rankChatModels(discovered)
        val fresh = KeyModelCacheEntry(
            fetchedAtMs = nowMs,
            modelsByShortId = byShortId,
            liveRanked = rankedLive,
            chatRanked = rankedChat,
            usedListModels = true
        )
        cacheByKeyFingerprint[fingerprint] = fresh
        return fresh
    }

    private fun fetchAllListModels(apiKey: String): List<DiscoveredGeminiModel> {
        val merged = linkedMapOf<String, DiscoveredGeminiModel>()
        val client = httpClientOverrideForTesting ?: resolverHttpClient
        val base = (baseUrlOverrideForTesting ?: DEFAULT_BASE_URL).trimEnd('/')

        listOf(
            GeminiLiveClient.LIVE_API_VERSION_AFFECTIVE,
            GeminiLiveClient.LIVE_API_VERSION_COMPAT
        ).forEach { version ->
            var pageToken = ""
            var pages = 0
            while (pages < 3) {
                pages++
                val pageParam = if (pageToken.isNotBlank()) "&pageToken=${java.net.URLEncoder.encode(pageToken, "UTF-8")}" else ""
                val url = "$base/$version/models?pageSize=200$pageParam&key=$apiKey"
                val req = Request.Builder().url(url).get().build()
                val rawBody = try {
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            JarvisPipelineDiagnostics.recordError(
                                component = "GeminiModelResolver",
                                message = "ListModels ($version) HTTP ${resp.code}"
                            )
                            return@use null
                        }
                        resp.body?.string().orEmpty()
                    }
                } catch (e: Exception) {
                    JarvisPipelineDiagnostics.recordError(
                        component = "GeminiModelResolver",
                        message = "ListModels ($version) failed",
                        throwable = e
                    )
                    null
                } ?: break

                val (parsed, nextToken) = parseListModelsPage(rawBody, version)
                parsed.forEach { m ->
                    val key = m.shortId.lowercase()
                    val prev = merged[key]
                    merged[key] = if (prev == null) {
                        m
                    } else {
                        prev.copy(
                            displayName = prev.displayName.ifBlank { m.displayName },
                            supportedMethods = prev.supportedMethods + m.supportedMethods,
                            discoveredApiVersions = prev.discoveredApiVersions + m.discoveredApiVersions
                        )
                    }
                }
                if (nextToken.isBlank()) break
                pageToken = nextToken
            }
        }
        return merged.values.toList()
    }

    fun parseListModelsResponse(rawJson: String, apiVersion: String): List<DiscoveredGeminiModel> {
        return parseListModelsPage(rawJson, apiVersion).first
    }

    private fun parseListModelsPage(
        rawJson: String,
        apiVersion: String
    ): Pair<List<DiscoveredGeminiModel>, String> {
        val root = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            return emptyList<DiscoveredGeminiModel>() to ""
        }
        val modelsArr = root.optJSONArray("models") ?: return emptyList<DiscoveredGeminiModel>() to ""
        val nextPageToken = root.optString("nextPageToken", "").trim()
        val list = buildList {
            for (i in 0 until modelsArr.length()) {
                val obj = modelsArr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                if (name.isEmpty()) continue
                val displayName = obj.optString("displayName", "").trim()
                val methodsArr = obj.optJSONArray("supportedGenerationMethods")
                val methods = linkedSetOf<String>()
                if (methodsArr != null) {
                    for (j in 0 until methodsArr.length()) {
                        val method = methodsArr.optString(j, "").trim()
                        if (method.isNotEmpty()) methods.add(method)
                    }
                }
                add(
                    DiscoveredGeminiModel(
                        id = name,
                        displayName = displayName,
                        supportedMethods = methods,
                        discoveredApiVersions = setOf(apiVersion)
                    )
                )
            }
        }
        return list to nextPageToken
    }

    fun rankLiveModels(discovered: List<DiscoveredGeminiModel>): List<LiveModelCandidate> {
        val bidiModels = discovered.filter { model ->
            model.supportsBidiGenerateContent &&
                !model.shortId.contains(RETIRED_LIVE_PREFIX, ignoreCase = true)
        }
        if (bidiModels.isEmpty()) return emptyList()

        return bidiModels
            .sortedByDescending { scoreLiveModel(it) }
            .map { model ->
                val lower = model.shortId.lowercase()
                val lowerDisp = model.displayName.lowercase()
                val nativeAudio = lower.contains("native-audio") ||
                    (lower.contains("native") && lower.contains("audio")) ||
                    lowerDisp.contains("native audio")
                LiveModelCandidate(
                    modelId = model.resourceName,
                    discoveredApiVersions = model.discoveredApiVersions,
                    supportsNativeAudio = nativeAudio,
                    fromListModels = true,
                    isManualOverride = false
                )
            }
    }

    fun rankChatModels(discovered: List<DiscoveredGeminiModel>): List<String> {
        val chatModels = discovered.filter { model ->
            if (!model.supportsGenerateContent) return@filter false
            val lower = model.shortId.lowercase()
            if (lower.contains(RETIRED_LIVE_PREFIX)) return@filter false
            val excludedFragments = listOf(
                "-tts", "embedding", "imagen", "veo", "aqa", "robotics",
                "computer-use", "transcribe", "native-audio", "live-"
            )
            excludedFragments.none { lower.contains(it) } &&
                !lower.endsWith("-live") &&
                !lower.startsWith("gemma-")
        }
        if (chatModels.isEmpty()) return emptyList()

        return chatModels
            .sortedByDescending { scoreChatModel(it) }
            .map { it.shortId }
            .distinct()
    }

    private fun scoreLiveModel(model: DiscoveredGeminiModel): Int {
        val lower = model.shortId.lowercase()
        val disp = model.displayName.lowercase()
        var score = 0
        val isNativeAudio = lower.contains("native-audio") ||
            (lower.contains("native") && lower.contains("audio")) ||
            disp.contains("native audio")
        // Highest priority: native-audio capability + strictly newer generation (4.x > 3.x > 2.5)
        if (isNativeAudio) score += 100_000
        score += extractMajorMinorScore(lower) * 1_000
        if (lower.contains("live")) score += 200
        if (lower.contains("flash")) score += 80
        if (lower.contains("latest")) score += 45
        score += extractPreviewDateScore(lower)
        if (lower.contains("-exp")) score -= 40
        if (model.discoveredApiVersions.contains(GeminiLiveClient.LIVE_API_VERSION_AFFECTIVE)) score += 10
        return score
    }

    private fun scoreChatModel(model: DiscoveredGeminiModel): Int {
        val lower = model.shortId.lowercase()
        var score = 0
        // Strictly guarantee newer major/minor generation outranks older generations (4.x > 3.x > 2.5)
        score += extractMajorMinorScore(lower) * 1_000
        if (lower.contains("hydrogen")) score += 450
        if (lower.contains("flash") && !lower.contains("lite")) score += 320
        else if (lower.contains("flash-lite") || lower.contains("lite")) score += 260
        else if (lower.contains("pro")) score += 220
        else score += 100

        if (lower.contains("latest")) score += 40
        if (!lower.contains("preview") && !lower.contains("exp")) score += 25
        score += extractPreviewDateScore(lower)
        if (lower.contains("exp") || lower.contains("thinking")) score -= 60
        if (lower.contains("gemini-1.")) score -= 50_000
        return score
    }

    private fun extractMajorMinorScore(lowerId: String): Int {
        val m = Regex("""gemini-(\d+)(?:\.(\d+))?""").find(lowerId) ?: return 10
        val major = m.groupValues[1].toIntOrNull() ?: 0
        val minor = m.groupValues[2].toIntOrNull() ?: 0
        return major * 10 + minor
    }

    private fun extractPreviewDateScore(lowerId: String): Int {
        val m = Regex("""(\d{2})-(\d{4})""").find(lowerId) ?: return 0
        val month = m.groupValues[1].toIntOrNull() ?: 0
        val year = m.groupValues[2].toIntOrNull() ?: 0
        return ((year - 2020).coerceAtLeast(0) * 12) + month
    }

    private fun mergeManualChatOverride(manualChat: String, ranked: List<String>): List<String> {
        val cleanOverride = manualChat.removePrefix("models/").trim()
        return buildList {
            if (cleanOverride.isNotBlank() && !cleanOverride.contains(RETIRED_LIVE_PREFIX, ignoreCase = true)) {
                add(cleanOverride)
            }
            ranked.forEach { m ->
                val short = m.removePrefix("models/").trim()
                if (short.isNotBlank() && none { it.equals(short, ignoreCase = true) }) {
                    add(short)
                }
            }
        }
    }

    private fun normalizeOverrideInput(raw: String?, addModelsPrefix: Boolean): String {
        val cleaned = raw.orEmpty()
            .replace(Regex("\\s+"), "")
            .removePrefix("models/")
            .trim()
        if (cleaned.isEmpty()) return ""
        return if (addModelsPrefix) "models/$cleaned" else cleaned
    }

    fun normalizeResourceName(modelId: String): String {
        val clean = modelId.trim().removePrefix("models/").trim()
        return if (clean.isEmpty()) "" else "models/$clean"
    }

    fun normalizeShortModelId(modelId: String): String =
        modelId.trim().removePrefix("models/").trim()

    private fun keyFingerprint(cleanKey: String): String {
        if (cleanKey.isBlank()) return ""
        val digest = MessageDigest.getInstance("SHA-256").digest(cleanKey.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun fallbackLiveCandidates(): List<LiveModelCandidate> =
        AssistantPersonality.LIVE_MODEL_CANDIDATES
            .filterNot { it.contains(RETIRED_LIVE_PREFIX, ignoreCase = true) }
            .map { id ->
                LiveModelCandidate(
                    modelId = normalizeResourceName(id),
                    discoveredApiVersions = setOf(
                        GeminiLiveClient.LIVE_API_VERSION_AFFECTIVE,
                        GeminiLiveClient.LIVE_API_VERSION_COMPAT
                    ),
                    supportsNativeAudio = id.contains("native-audio", ignoreCase = true),
                    fromListModels = false
                )
            }

    private fun fallbackChatModels(): List<String> =
        AssistantPersonality.CHAT_MODEL_CANDIDATES
            .map { it.removePrefix("models/").trim() }
            .distinct()
}
