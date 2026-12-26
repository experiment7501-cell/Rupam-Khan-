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
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@Keep
enum class ModelLane(val wireValue: String, val displayLabel: String) {
    LIVE("LIVE", "Live Voice"),
    CHAT("CHAT", "Primary Chat"),
    BACKGROUND("BACKGROUND", "Background Utility")
}

@Keep
enum class ModelHealthStatus(val wireValue: String, val badgeLabel: String) {
    HEALTHY("HEALTHY", "HEALTHY"),
    COOLDOWN_429("COOLDOWN_429", "429 COOLDOWN"),
    TIER_UNAVAILABLE("TIER_UNAVAILABLE", "LIMIT 0"),
    RESTRICTED_403("RESTRICTED_403", "403 RESTRICTED"),
    UNAVAILABLE_404("UNAVAILABLE_404", "404 UNAVAILABLE"),
    REJECTED_SETUP("REJECTED_SETUP", "SETUP REJECTED")
}

@Keep
data class QuotaErrorAnalysis(
    val isTierUnavailable: Boolean = false,
    val isDailyQuotaExhausted: Boolean = false,
    val retryDelayMs: Long = ModelHealthAndQuotaTracker.DEFAULT_429_COOLDOWN_MS,
    val reasonSummary: String = ""
)

@Keep
data class ModelHealthRecord(
    val modelId: String,
    val status: ModelHealthStatus = ModelHealthStatus.HEALTHY,
    val cooldownUntilMs: Long = 0L,
    val lastHttpCode: Int = 0,
    val detail: String = "",
    val updatedAtMs: Long = 0L
)

@Keep
data class ModelFailoverEvent(
    val lane: ModelLane,
    val fromModel: String,
    val toModel: String,
    val reasonCode: Int,
    val reasonDetail: String,
    val timestampMs: Long
)

@Keep
data class DiscoveredModelHealthView(
    val modelId: String,
    val displayName: String,
    val discoveredApiVersions: Set<String> = emptySet(),
    val supportedMethods: Set<String> = emptySet(),
    val healthStatus: ModelHealthStatus = ModelHealthStatus.HEALTHY,
    val cooldownRemainingMs: Long = 0L,
    val isDefaultModel: Boolean = false,
    val isActiveModel: Boolean = false,
    val isManualOverride: Boolean = false
)

@Keep
data class ModelLaneRuntimeSnapshot(
    val lane: ModelLane,
    val defaultModelId: String = "",
    val activeModelId: String = "",
    val models: List<DiscoveredModelHealthView> = emptyList()
)

@Keep
data class ModelRuntimeState(
    val status: ModelResolverStatus = ModelResolverStatus.UNCONFIGURED,
    val apiKeyFingerprint: String = "",
    val resolvedFromListModels: Boolean = false,
    val lastRefreshedAtMs: Long = 0L,
    val cacheTtlMs: Long = GeminiModelResolver.CACHE_TTL_MS,
    val liveLane: ModelLaneRuntimeSnapshot = ModelLaneRuntimeSnapshot(ModelLane.LIVE),
    val chatLane: ModelLaneRuntimeSnapshot = ModelLaneRuntimeSnapshot(ModelLane.CHAT),
    val backgroundLane: ModelLaneRuntimeSnapshot = ModelLaneRuntimeSnapshot(ModelLane.BACKGROUND),
    val ttsModels: List<String> = emptyList(),
    val lastFailoverEvent: ModelFailoverEvent? = null,
    val manualLiveOverride: String = "",
    val manualChatOverride: String = ""
)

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
    val backgroundCandidates: List<String> = emptyList(),
    val activeLiveModel: String = "",
    val activeLiveApiVersion: String = GeminiLiveClient.LIVE_API_VERSION_AFFECTIVE,
    val activeChatModel: String = "",
    val activeBackgroundModel: String = "",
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
 * Thread-safe per-lane model health, cooldown & automatic primary restoration tracker.
 *
 * - Keeps primary lane leaders anchored as `DEFAULT` while routing live requests around models in
 *   temporary cooldown (`429`, `403`, `404`, `1008`/`1011`).
 * - Automatically restores `HEALTHY` and snaps `ACTIVE` back onto the `DEFAULT` model as soon as
 *   its cooldown window expires (monotonically testable via injected `nowMs`).
 */
object ModelHealthAndQuotaTracker {

    const val MIN_TRANSIENT_429_COOLDOWN_MS: Long = 15_000L
    const val MAX_TRANSIENT_429_COOLDOWN_MS: Long = 60_000L
    const val DEFAULT_429_COOLDOWN_MS: Long = 30_000L
    const val SHARED_429_COOLDOWN_PIN_MS: Long = 180_000L
    const val MAX_SHARED_429_COOLDOWN_MS: Long = 600_000L
    const val TIER_UNAVAILABLE_TTL_MS: Long = 24L * 60L * 60_000L
    const val DEFAULT_403_COOLDOWN_MS: Long = 15L * 60_000L
    const val DEFAULT_404_COOLDOWN_MS: Long = 15L * 60_000L
    const val DEFAULT_SETUP_COOLDOWN_MS: Long = 5L * 60_000L

    private val healthByLaneAndModel = ConcurrentHashMap<String, ModelHealthRecord>()

    @Volatile
    private var latestFailoverEvent: ModelFailoverEvent? = null

    private fun key(lane: ModelLane, modelId: String): String =
        "${lane.wireValue}:${modelId.removePrefix("models/").trim().lowercase(Locale.ROOT)}"

    /** Shared cross-lane lookup so a 429 on BACKGROUND/CHAT/SEARCH skips that model across ALL utility callers. */
    fun isModelCoolingDownAcrossUtilityLanes(
        modelId: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        return !isHealthy(ModelLane.BACKGROUND, modelId, nowMs) ||
            !isHealthy(ModelLane.CHAT, modelId, nowMs)
    }

    fun pruneExpired(nowMs: Long = System.currentTimeMillis()) {
        val iterator = healthByLaneAndModel.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val rec = entry.value
            if (rec.status != ModelHealthStatus.HEALTHY && rec.cooldownUntilMs > 0L && nowMs >= rec.cooldownUntilMs) {
                iterator.remove()
            }
        }
    }

    fun getHealth(
        lane: ModelLane,
        modelId: String,
        nowMs: Long = System.currentTimeMillis()
    ): ModelHealthRecord {
        pruneExpired(nowMs)
        val clean = modelId.removePrefix("models/").trim()
        return healthByLaneAndModel[key(lane, clean)] ?: ModelHealthRecord(modelId = clean)
    }

    fun isHealthy(
        lane: ModelLane,
        modelId: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = getHealth(lane, modelId, nowMs).status == ModelHealthStatus.HEALTHY

    fun isTemporarilyOrPermanentlySkipped(
        lane: ModelLane,
        modelId: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val status = getHealth(lane, modelId, nowMs).status
        return status != ModelHealthStatus.HEALTHY
    }

    fun recordTierUnavailable(
        lane: ModelLane,
        failedModelId: String,
        detail: String,
        nowMs: Long = System.currentTimeMillis()
    ): ModelHealthRecord {
        val cleanFailed = failedModelId.removePrefix("models/").trim()
        val record = ModelHealthRecord(
            modelId = cleanFailed,
            status = ModelHealthStatus.TIER_UNAVAILABLE,
            cooldownUntilMs = nowMs + TIER_UNAVAILABLE_TTL_MS,
            lastHttpCode = 429,
            detail = detail.take(180),
            updatedAtMs = nowMs
        )
        if (cleanFailed.isNotEmpty()) {
            healthByLaneAndModel[key(lane, cleanFailed)] = record
        }
        return record
    }

    fun recordFailure(
        lane: ModelLane,
        failedModelId: String,
        httpOrWsCode: Int,
        detail: String,
        nextHealthyFallback: String = "",
        cooldownMsOverride: Long? = null,
        nowMs: Long = System.currentTimeMillis()
    ): ModelHealthRecord {
        val cleanFailed = failedModelId.removePrefix("models/").trim()
        val (status, defaultDuration) = when (httpOrWsCode) {
            429 -> ModelHealthStatus.COOLDOWN_429 to SHARED_429_COOLDOWN_PIN_MS
            403 -> ModelHealthStatus.RESTRICTED_403 to DEFAULT_403_COOLDOWN_MS
            404 -> ModelHealthStatus.UNAVAILABLE_404 to DEFAULT_404_COOLDOWN_MS
            else -> ModelHealthStatus.REJECTED_SETUP to DEFAULT_SETUP_COOLDOWN_MS
        }
        val rawDuration = cooldownMsOverride ?: defaultDuration
        val duration = if (httpOrWsCode == 429) {
            rawDuration.coerceIn(SHARED_429_COOLDOWN_PIN_MS, MAX_SHARED_429_COOLDOWN_MS)
        } else {
            rawDuration.coerceAtLeast(1_000L)
        }
        val record = ModelHealthRecord(
            modelId = cleanFailed,
            status = status,
            cooldownUntilMs = nowMs + duration,
            lastHttpCode = httpOrWsCode,
            detail = detail.take(180),
            updatedAtMs = nowMs
        )
        if (cleanFailed.isNotEmpty()) {
            healthByLaneAndModel[key(lane, cleanFailed)] = record
        }
        val cleanNext = nextHealthyFallback.removePrefix("models/").trim()
        if (cleanFailed.isNotEmpty() && !cleanFailed.equals(cleanNext, ignoreCase = true)) {
            latestFailoverEvent = ModelFailoverEvent(
                lane = lane,
                fromModel = cleanFailed,
                toModel = cleanNext.ifBlank { "fallback_exhausted" },
                reasonCode = httpOrWsCode,
                reasonDetail = detail.take(160),
                timestampMs = nowMs
            )
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.MODEL_429,
                severity = if (httpOrWsCode == 429) {
                    com.jarvis.assistant.diagnostics.FlightSeverity.WARN
                } else {
                    com.jarvis.assistant.diagnostics.FlightSeverity.ERROR
                },
                event = if (httpOrWsCode == 429) "MODEL_429_COOLDOWN" else "MODEL_FAILOVER",
                message = "Model $cleanFailed -> ${cleanNext.ifBlank { "fallback_exhausted" }} (lane=${lane.name}, code=$httpOrWsCode, cooldown=${duration / 1000L}s): ${detail.take(120)}",
                meta = mapOf(
                    "model" to cleanFailed,
                    "fallback" to cleanNext.ifBlank { "exhausted" },
                    "http_status" to httpOrWsCode.toString(),
                    "lane" to lane.name
                )
            )
        }
        return record
    }

    fun recordSuccess(
        lane: ModelLane,
        modelId: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        pruneExpired(nowMs)
        val clean = modelId.removePrefix("models/").trim()
        if (clean.isNotEmpty()) {
            healthByLaneAndModel.remove(key(lane, clean))
        }
    }

    fun clearTransientCooldownsForLane(lane: ModelLane) {
        val prefix = "${lane.wireValue}:"
        val iterator = healthByLaneAndModel.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key.startsWith(prefix) && entry.value.status == ModelHealthStatus.COOLDOWN_429) {
                iterator.remove()
            }
        }
    }

    fun lastFailover(): ModelFailoverEvent? = latestFailoverEvent

    fun clearAll() {
        healthByLaneAndModel.clear()
        latestFailoverEvent = null
    }
}

/**
 * Dynamic, single-source-of-truth 3-lane Gemini Model Resolver (`LIVE`, `CHAT`, `BACKGROUND`)
 * backed by live `ListModels` (`v1alpha` + `v1beta`), persistent 24-hour SHA-256 fingerprint caching,
 * and [ModelHealthAndQuotaTracker] failover + auto-recovery.
 *
 * - **Zero-Hardcode Lane Discovery**: Ranks whatever models the configured API key exposes using
 *   discovered generation capabilities (`bidiGenerateContent` vs `generateContent`) and family/tier
 *   capability scoring (`live-duplex` -> `live` -> `native-audio` for Live; flagship/Hydrogen ->
 *   newer Flash/Pro for Chat; high-RPD `flash-lite` -> `flash` for Background).
 * - **Strict Retired-Slug Exclusion**: Never selects retired `2.0-flash-live` slugs.
 * - **No Raw API Key Storage**: Cache entries use a one-way truncated SHA-256 fingerprint only.
 */
object GeminiModelResolver {

    const val CACHE_TTL_MS: Long = 24L * 60L * 60L * 1000L
    const val QUARANTINE_404_TTL_MS: Long = 24L * 60L * 60L * 1000L
    const val MAX_CHAT_MODELS_PER_TURN: Int = 3
    private const val PREFS_OVERRIDES = "jarvis_dev_model_overrides_v1"
    private const val PREFS_CATALOG_CACHE = "jarvis_model_resolver_cache_v1"
    private const val KEY_MANUAL_LIVE_OVERRIDE = "manual_live_model_override"
    private const val KEY_MANUAL_CHAT_OVERRIDE = "manual_chat_model_override"
    private const val CATALOG_KEY_PREFIX = "catalog_"
    private const val KEY_QUARANTINE_404_PREFIX = "q404_"
    private const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
    private val RETIRED_LIVE_PREFIX = "gemini-2.0-" + "flash-live"

    /**
     * Exact-ID dead/invalid Chat REST models pruned ONLY from the active Chat REST chain.
     * CRITICAL: Never substring-match these IDs and never apply them to Live Voice
     * WebSocket models (e.g. `models/gemini-2.5-flash-native-audio-preview-*`).
     */
    val DEAD_CHAT_REST_EXACT_IDS: Set<String> = setOf(
        "gemini-4-argon",
        "gemini-4-helium",
        "gemini-2.5-flash",
        "gemini-2.5-pro",
        "gemini-2.5-flash-lite"
    )

    private val groundingUnavailableByKeyAndModel = ConcurrentHashMap<String, Boolean>()
    private val runtime404QuarantineByKeyAndModel = ConcurrentHashMap<String, Long>()

    private val JSON_RETRY_DELAY_REGEX = Regex("""retryDelay["']?\s*[:=]\s*["']?(\d+(?:\.\d+)?)s""", RegexOption.IGNORE_CASE)
    private val LIMIT_ZERO_REGEX = Regex("""\blimit\s*[:=]\s*0\b|["']limit["']\s*:\s*0\b|quotaValue["']?\s*[:=]\s*["']0["']""", RegexOption.IGNORE_CASE)
    private val DAILY_QUOTA_REGEX = Regex("""per\s*day|requestsperday|\brpd\b|daily\s+quota|daily\s+limit|generate_content_free_tier_requests""", RegexOption.IGNORE_CASE)

    private val activeUserChatTurns = AtomicInteger(0)
    private val chatDailyQuotaBlockedUntilMs = AtomicLong(0L)
    private val chatTransientCooldownUntilMs = AtomicLong(0L)
    private val lastCooldownsClearedAtMs = AtomicLong(0L)

    @Volatile
    private var lastMaskedKeyTail: String = ""

    private val NON_TEXT_CHAT_EXCLUDED_FRAGMENTS = listOf(
        "antigravity",
        "lyria",
        "music",
        "audio",
        "image",
        "imagen",
        "veo",
        "nano-banana",
        "speech",
        "tts",
        "realtime",
        "-live",
        "live-",
        "chirp",
        "learnlm",
        "deep-research",
        "medgemma",
        "transcribe",
        "computer-use",
        "embedding",
        "aqa",
        "gemma-",
        "robotics",
        "bisect",
        "moderation"
    )

    private val LIVE_EXCLUDED_FRAGMENTS = listOf(
        "robotics",
        "transcribe",
        "translate",
        "lyria",
        "music",
        "imagen",
        "veo",
        "embedding",
        "aqa",
        "gemma-",
        "antigravity"
    )

    private data class KeyModelCacheEntry(
        val fetchedAtMs: Long,
        val modelsByShortId: Map<String, DiscoveredGeminiModel>,
        val liveRanked: List<LiveModelCandidate>,
        val chatRanked: List<String>,
        val backgroundRanked: List<String>,
        val ttsRanked: List<String>,
        val usedListModels: Boolean
    )

    private val cacheByKeyFingerprint = ConcurrentHashMap<String, KeyModelCacheEntry>()
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var lastContextRef: WeakReference<Context>? = null

    private val resolverHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .addInterceptor(com.jarvis.assistant.privacy.NetworkUrlPolicy.okHttpInterceptor())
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

    private val _runtimeStateFlow = MutableStateFlow(ModelRuntimeState())
    val runtimeStateFlow: StateFlow<ModelRuntimeState> = _runtimeStateFlow.asStateFlow()

    fun getManualLiveOverride(context: Context?): String {
        val ctx = resolveCtx(context) ?: return _stateFlow.value.manualLiveOverride
        return runCatching {
            ctx.getSharedPreferences(PREFS_OVERRIDES, Context.MODE_PRIVATE)
                .getString(KEY_MANUAL_LIVE_OVERRIDE, "")
                .orEmpty()
                .trim()
        }.getOrDefault("")
    }

    fun getManualChatOverride(context: Context?): String {
        val ctx = resolveCtx(context) ?: return _stateFlow.value.manualChatOverride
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
        chatModelOverride: String?,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val appCtx = context.applicationContext
        lastContextRef = WeakReference(appCtx)
        val cleanLive = normalizeOverrideInput(liveModelOverride, addModelsPrefix = false)
        val cleanChat = normalizeOverrideInput(chatModelOverride, addModelsPrefix = false)
        runCatching {
            appCtx.getSharedPreferences(PREFS_OVERRIDES, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_MANUAL_LIVE_OVERRIDE, cleanLive)
                .putString(KEY_MANUAL_CHAT_OVERRIDE, cleanChat)
                .apply()
        }
        val fp = _stateFlow.value.apiKeyFingerprint
        val cached = if (fp.isNotBlank()) cacheByKeyFingerprint[fp] else null
        if (cached != null) {
            publishStates(
                entry = cached,
                fingerprint = fp,
                manualLive = cleanLive,
                manualChat = cleanChat,
                nowMs = nowMs
            )
        } else {
            val cur = _stateFlow.value
            val updatedLive = if (cleanLive.isNotBlank()) "models/$cleanLive" else {
                cur.liveCandidates.firstOrNull { !it.isManualOverride }?.modelId ?: cur.activeLiveModel
            }
            val updatedChat = cleanChat.ifBlank {
                cur.chatCandidates.firstOrNull() ?: cur.activeChatModel
            }
            _stateFlow.value = cur.copy(
                manualLiveOverride = cleanLive,
                manualChatOverride = cleanChat,
                activeLiveModel = updatedLive,
                activeChatModel = updatedChat
            )
            _runtimeStateFlow.value = _runtimeStateFlow.value.copy(
                manualLiveOverride = cleanLive,
                manualChatOverride = cleanChat
            )
        }
    }

    fun clearModelCacheOnly(context: Context? = null) {
        cacheByKeyFingerprint.clear()
        groundingUnavailableByKeyAndModel.clear()
        runtime404QuarantineByKeyAndModel.clear()
        resolveCtx(context)?.let { ctx ->
            runCatching {
                ctx.getSharedPreferences(PREFS_CATALOG_CACHE, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit()
            }
        }
        ModelHealthAndQuotaTracker.clearAll()
        val cur = _stateFlow.value
        _stateFlow.value = cur.copy(
            apiKeyFingerprint = "",
            liveCandidates = emptyList(),
            chatCandidates = emptyList(),
            backgroundCandidates = emptyList(),
            lastResolvedAtMs = 0L,
            resolvedFromListModels = false
        )
        _runtimeStateFlow.value = ModelRuntimeState(
            manualLiveOverride = cur.manualLiveOverride,
            manualChatOverride = cur.manualChatOverride
        )
    }

    fun clearAllOverridesAndCache(context: Context? = null) {
        resolveCtx(context)?.let { ctx ->
            runCatching {
                ctx.getSharedPreferences(PREFS_OVERRIDES, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit()
                ctx.getSharedPreferences(PREFS_CATALOG_CACHE, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit()
            }
        }
        cacheByKeyFingerprint.clear()
        ModelHealthAndQuotaTracker.clearAll()
        _stateFlow.value = ResolvedModelsSnapshot(status = ModelResolverStatus.UNCONFIGURED)
        _runtimeStateFlow.value = ModelRuntimeState(status = ModelResolverStatus.UNCONFIGURED)
    }

    private fun isPoisonedModelIdForLane(rawModelId: String, isLiveLane: Boolean): Boolean {
        val lower = rawModelId.removePrefix("models/").trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return false
        if (isLiveLane) {
            if (lower.contains(RETIRED_LIVE_PREFIX)) return true
            return LIVE_EXCLUDED_FRAGMENTS.any { lower.contains(it) }
        }
        return NON_TEXT_CHAT_EXCLUDED_FRAGMENTS.any { lower.contains(it) }
    }

    /**
     * Wave D In-Place Upgrade Hygiene:
     * Idempotently clears stale poisoned manual overrides and cached model lists
     * (`lyria-*`, `antigravity-*`, `nano-banana-*`, `robotics-*`, `transcribe-*`, `translate-*`)
     * from SharedPreferences without touching user data, chats, memories, or API keys.
     */
    fun sanitizePoisonedCachedAndManualModels(context: Context): Int {
        val appCtx = context.applicationContext
        lastContextRef = WeakReference(appCtx)
        var cleared = 0
        runCatching {
            val overridePrefs = appCtx.getSharedPreferences(PREFS_OVERRIDES, Context.MODE_PRIVATE)
            val liveOv = overridePrefs.getString(KEY_MANUAL_LIVE_OVERRIDE, "").orEmpty()
            val chatOv = overridePrefs.getString(KEY_MANUAL_CHAT_OVERRIDE, "").orEmpty()
            val editor = overridePrefs.edit()
            var dirty = false
            if (isPoisonedModelIdForLane(liveOv, isLiveLane = true)) {
                editor.remove(KEY_MANUAL_LIVE_OVERRIDE)
                dirty = true
                cleared++
            }
            if (isPoisonedModelIdForLane(chatOv, isLiveLane = false)) {
                editor.remove(KEY_MANUAL_CHAT_OVERRIDE)
                dirty = true
                cleared++
            }
            if (dirty) editor.commit()
        }
        runCatching {
            val cachePrefs = appCtx.getSharedPreferences(PREFS_CATALOG_CACHE, Context.MODE_PRIVATE)
            val allEntries = cachePrefs.all
            val editor = cachePrefs.edit()
            var dirty = false
            for ((k, v) in allEntries) {
                if (!k.startsWith(CATALOG_KEY_PREFIX)) continue
                val raw = (v as? String).orEmpty()
                if (raw.isBlank()) continue
                val lower = raw.lowercase(Locale.ROOT)
                val poisoned = LIVE_EXCLUDED_FRAGMENTS.any { lower.contains(it) } ||
                    lower.contains("nano-banana") ||
                    lower.contains("lyria") ||
                    lower.contains("antigravity") ||
                    lower.contains(RETIRED_LIVE_PREFIX)
                if (poisoned) {
                    editor.remove(k)
                    dirty = true
                    cleared++
                }
            }
            if (dirty) {
                editor.commit()
                cacheByKeyFingerprint.clear()
            }
        }
        // V7.5 One-time idempotent auto-cache migration: refresh auto-cached Chat ranking so helium ranks #1
        // while strictly preserving any manual Developer Vault override and active cooldowns.
        runCatching {
            val overridePrefs = appCtx.getSharedPreferences(PREFS_OVERRIDES, Context.MODE_PRIVATE)
            val migrationKey = "v75_chat_helium_auto_migrated"
            if (!overridePrefs.getBoolean(migrationKey, false)) {
                val hasManualChat = overridePrefs.getString(KEY_MANUAL_CHAT_OVERRIDE, "").orEmpty().isNotBlank()
                if (!hasManualChat) {
                    val curActive = _stateFlow.value.activeChatModel
                    if (curActive.contains("hydrogen", ignoreCase = true)) {
                        _stateFlow.value = _stateFlow.value.copy(activeChatModel = "")
                    }
                    cacheByKeyFingerprint.clear()
                    appCtx.getSharedPreferences(PREFS_CATALOG_CACHE, Context.MODE_PRIVATE).edit().clear().commit()
                    cleared++
                }
                overridePrefs.edit().putBoolean(migrationKey, true).apply()
            }
        }
        val cur = _stateFlow.value
        val cleanLive = if (isPoisonedModelIdForLane(cur.manualLiveOverride, isLiveLane = true)) "" else cur.manualLiveOverride
        val cleanChat = if (isPoisonedModelIdForLane(cur.manualChatOverride, isLiveLane = false)) "" else cur.manualChatOverride
        val cleanActiveLive = if (isPoisonedModelIdForLane(cur.activeLiveModel, isLiveLane = true)) "" else cur.activeLiveModel
        val cleanActiveChat = if (isPoisonedModelIdForLane(cur.activeChatModel, isLiveLane = false)) "" else cur.activeChatModel
        if (cleanLive != cur.manualLiveOverride || cleanChat != cur.manualChatOverride ||
            cleanActiveLive != cur.activeLiveModel || cleanActiveChat != cur.activeChatModel
        ) {
            _stateFlow.value = cur.copy(
                manualLiveOverride = cleanLive,
                manualChatOverride = cleanChat,
                activeLiveModel = cleanActiveLive,
                activeChatModel = cleanActiveChat
            )
            _runtimeStateFlow.value = _runtimeStateFlow.value.copy(
                manualLiveOverride = cleanLive,
                manualChatOverride = cleanChat
            )
        }
        return cleared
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
        resolveCtx(null)?.let { ctx ->
            runCatching {
                ctx.getSharedPreferences(PREFS_CATALOG_CACHE, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit()
            }
        }
        cacheByKeyFingerprint.clear()
        groundingUnavailableByKeyAndModel.clear()
        runtime404QuarantineByKeyAndModel.clear()
        ModelHealthAndQuotaTracker.clearAll()
        activeUserChatTurns.set(0)
        chatDailyQuotaBlockedUntilMs.set(0L)
        chatTransientCooldownUntilMs.set(0L)
        lastCooldownsClearedAtMs.set(0L)
        lastMaskedKeyTail = ""
        baseUrlOverrideForTesting = null
        httpClientOverrideForTesting = null
        _stateFlow.value = ResolvedModelsSnapshot()
        _runtimeStateFlow.value = ModelRuntimeState()
    }

    fun maskApiKeyTail(apiKey: String): String {
        val clean = JarvisSettings.sanitizeGeminiApiKey(apiKey)
        if (clean.length < 4) return "none"
        return "...${clean.takeLast(4)}"
    }

    fun getLastMaskedKeyTail(): String = lastMaskedKeyTail

    fun getLastCooldownsClearedAtMs(): Long = lastCooldownsClearedAtMs.get()

    fun isDeadChatRestModelExact(modelId: String): Boolean {
        val clean = normalizeShortModelId(modelId).lowercase(Locale.ROOT)
        return clean in DEAD_CHAT_REST_EXACT_IDS
    }

    fun markGroundingUnavailable(apiKey: String, modelId: String) {
        val fp = keyFingerprint(JarvisSettings.sanitizeGeminiApiKey(apiKey)).ifBlank { "default" }
        val clean = normalizeShortModelId(modelId).lowercase(Locale.ROOT)
        if (clean.isNotEmpty()) {
            groundingUnavailableByKeyAndModel["$fp:$clean"] = true
        }
    }

    fun isGroundingUnavailable(apiKey: String, modelId: String): Boolean {
        val fp = keyFingerprint(JarvisSettings.sanitizeGeminiApiKey(apiKey)).ifBlank { "default" }
        val clean = normalizeShortModelId(modelId).lowercase(Locale.ROOT)
        return groundingUnavailableByKeyAndModel["$fp:$clean"] == true
    }

    fun clearGroundingUnavailableCacheForTesting() {
        groundingUnavailableByKeyAndModel.clear()
        runtime404QuarantineByKeyAndModel.clear()
    }

    fun quarantine404Model(
        modelId: String,
        apiKeyFingerprint: String = _stateFlow.value.apiKeyFingerprint,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val clean = normalizeShortModelId(modelId).lowercase(Locale.ROOT)
        if (clean.isEmpty()) return
        val fp = apiKeyFingerprint.ifBlank { "default" }
        val untilMs = nowMs + QUARANTINE_404_TTL_MS
        runtime404QuarantineByKeyAndModel["$fp:$clean"] = untilMs
        resolveCtx(null)?.let { ctx ->
            runCatching {
                ctx.getSharedPreferences(PREFS_CATALOG_CACHE, Context.MODE_PRIVATE)
                    .edit()
                    .putLong("$KEY_QUARANTINE_404_PREFIX${fp}_$clean", untilMs)
                    .apply()
            }
        }
    }

    fun isQuarantined404(
        modelId: String,
        apiKeyFingerprint: String = _stateFlow.value.apiKeyFingerprint,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val clean = normalizeShortModelId(modelId).lowercase(Locale.ROOT)
        if (clean.isEmpty()) return false
        val fp = apiKeyFingerprint.ifBlank { "default" }
        val memKey = "$fp:$clean"
        val memUntil = runtime404QuarantineByKeyAndModel[memKey]
        if (memUntil != null) {
            if (nowMs < memUntil) return true
            runtime404QuarantineByKeyAndModel.remove(memKey)
        }
        val persistedUntil = resolveCtx(null)?.let { ctx ->
            runCatching {
                ctx.getSharedPreferences(PREFS_CATALOG_CACHE, Context.MODE_PRIVATE)
                    .getLong("$KEY_QUARANTINE_404_PREFIX${fp}_$clean", 0L)
            }.getOrDefault(0L)
        } ?: 0L
        if (persistedUntil > nowMs) {
            runtime404QuarantineByKeyAndModel[memKey] = persistedUntil
            return true
        }
        return false
    }

    fun beginUserChatTurn() {
        activeUserChatTurns.incrementAndGet()
    }

    fun endUserChatTurn() {
        while (true) {
            val cur = activeUserChatTurns.get()
            if (cur <= 0) break
            if (activeUserChatTurns.compareAndSet(cur, cur - 1)) break
        }
    }

    fun markChatDailyQuotaExhausted(cooldownMs: Long = 10L * 60_000L, nowMs: Long = System.currentTimeMillis()) {
        chatDailyQuotaBlockedUntilMs.set(nowMs + cooldownMs.coerceAtLeast(60_000L))
    }

    fun markChatTransientCooldown(delayMs: Long, nowMs: Long = System.currentTimeMillis()) {
        val clamped = delayMs.coerceIn(
            ModelHealthAndQuotaTracker.MIN_TRANSIENT_429_COOLDOWN_MS,
            ModelHealthAndQuotaTracker.MAX_TRANSIENT_429_COOLDOWN_MS
        )
        val prev = chatTransientCooldownUntilMs.get()
        if (nowMs + clamped > prev) {
            chatTransientCooldownUntilMs.set(nowMs + clamped)
        }
    }

    fun isChatQuotaBlockedNow(nowMs: Long = System.currentTimeMillis()): Boolean {
        return nowMs < chatDailyQuotaBlockedUntilMs.get() || nowMs < chatTransientCooldownUntilMs.get()
    }

    fun isBackgroundLlmPaused(nowMs: Long = System.currentTimeMillis()): Boolean {
        return activeUserChatTurns.get() > 0 || isChatQuotaBlockedNow(nowMs)
    }

    /**
     * Parses HTTP `Retry-After` header and JSON error body for real quota semantics:
     * - `limit: 0` / tier block -> `isTierUnavailable = true` (skip ONLY that model for the active key).
     * - Daily RPD exhaustion -> `isDailyQuotaExhausted = true` (fail fast with honest daily quota copy).
     * - Transient RPM/TPM burst -> clamp parsed delay strictly to `15s..60s` (never 900s).
     */
    fun parseQuotaError(
        httpCode: Int,
        retryAfterHeader: String? = null,
        rawBody: String = ""
    ): QuotaErrorAnalysis {
        if (httpCode != 429) {
            return QuotaErrorAnalysis(
                isTierUnavailable = false,
                isDailyQuotaExhausted = false,
                retryDelayMs = ModelHealthAndQuotaTracker.DEFAULT_429_COOLDOWN_MS,
                reasonSummary = "HTTP $httpCode"
            )
        }
        val body = rawBody.trim()
        val isTierZero = LIMIT_ZERO_REGEX.containsMatchIn(body)
        val isDaily = !isTierZero && DAILY_QUOTA_REGEX.containsMatchIn(body)

        val headerSeconds = retryAfterHeader?.trim()?.toDoubleOrNull()
        val jsonSeconds = JSON_RETRY_DELAY_REGEX.find(body)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        val parsedMs = when {
            headerSeconds != null && headerSeconds > 0.0 -> (headerSeconds * 1000.0).toLong()
            jsonSeconds != null && jsonSeconds > 0.0 -> (jsonSeconds * 1000.0).toLong()
            else -> ModelHealthAndQuotaTracker.DEFAULT_429_COOLDOWN_MS
        }
        val clampedTransientMs = parsedMs.coerceIn(
            ModelHealthAndQuotaTracker.MIN_TRANSIENT_429_COOLDOWN_MS,
            ModelHealthAndQuotaTracker.MAX_TRANSIENT_429_COOLDOWN_MS
        )
        return QuotaErrorAnalysis(
            isTierUnavailable = isTierZero,
            isDailyQuotaExhausted = isDaily,
            retryDelayMs = clampedTransientMs,
            reasonSummary = when {
                isTierZero -> "TIER_UNAVAILABLE (limit: 0)"
                isDaily -> "DAILY_RPD_EXHAUSTED"
                else -> "TRANSIENT_429 (${clampedTransientMs / 1000L}s)"
            }
        )
    }

    /**
     * Atomically clears all cached catalogs, cooldowns, TIER_UNAVAILABLE, and 404 flags when a
     * new API key is saved in Settings, and logs masked key tail + clear timestamp to diagnostics.
     */
    fun resetForNewApiKey(
        context: Context? = null,
        newApiKey: String,
        pcPaired: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        clearModelCacheOnly(context)
        chatDailyQuotaBlockedUntilMs.set(0L)
        chatTransientCooldownUntilMs.set(0L)
        lastCooldownsClearedAtMs.set(nowMs)
        val maskedTail = maskApiKeyTail(newApiKey)
        lastMaskedKeyTail = maskedTail
        JarvisPipelineDiagnostics.recordApiKeyReset(
            maskedTail = maskedTail,
            clearedAtMs = nowMs,
            pcPaired = pcPaired
        )
        prewarmAsync(context, newApiKey)
    }

    fun clearTransientChatCooldownsForManualRetry(nowMs: Long = System.currentTimeMillis()) {
        ModelHealthAndQuotaTracker.clearTransientCooldownsForLane(ModelLane.CHAT)
        chatTransientCooldownUntilMs.set(0L)
        val fp = _stateFlow.value.apiKeyFingerprint
        val cached = if (fp.isNotBlank()) cacheByKeyFingerprint[fp] else null
        if (cached != null) {
            publishStates(
                entry = cached,
                fingerprint = fp,
                manualLive = _stateFlow.value.manualLiveOverride,
                manualChat = _stateFlow.value.manualChatOverride,
                nowMs = nowMs
            )
        }
    }

    /**
     * Selects at most [MAX_CHAT_MODELS_PER_TURN] (3) healthy, non-dead Chat REST models for a single turn.
     * - Exact-ID prunes [DEAD_CHAT_REST_EXACT_IDS] (NEVER touches Live native-audio models) whenever
     *   other non-dead healthy Flash models are available; if ListModels/candidates contain ONLY
     *   discovered Flash models from that set (e.g. `gemini-2.5-flash`), preserves non-skipped
     *   models (never fake `gemini-4-argon`) instead of starving with 0 candidates.
     * - Skips models currently in `TIER_UNAVAILABLE`, `UNAVAILABLE_404`, `RESTRICTED_403`, or active `COOLDOWN_429`.
     * - When no manual Chat override is set, strictly prioritizes verified lightweight Free-Tier Flash
     *   models (excluding paid-only/pro/preview models where possible).
     */
    fun selectTurnChatCandidates(
        rawCandidates: List<String>,
        manualOverride: String = "",
        nowMs: Long = System.currentTimeMillis(),
        maxPerTurn: Int = MAX_CHAT_MODELS_PER_TURN
    ): List<String> {
        ModelHealthAndQuotaTracker.pruneExpired(nowMs)
        val cap = maxPerTurn.coerceIn(1, MAX_CHAT_MODELS_PER_TURN)
        val cleanOverride = normalizeShortModelId(manualOverride)
        val normalized = rawCandidates.map { normalizeShortModelId(it) }.filter { it.isNotBlank() }.distinct()

        val selected = mutableListOf<String>()
        if (cleanOverride.isNotBlank() &&
            !ModelHealthAndQuotaTracker.isTemporarilyOrPermanentlySkipped(ModelLane.CHAT, cleanOverride, nowMs)
        ) {
            selected.add(cleanOverride)
        }

        val strictEligible = normalized.filter { candidate ->
            val lower = candidate.lowercase(Locale.ROOT)
            if (lower in DEAD_CHAT_REST_EXACT_IDS && !candidate.equals(cleanOverride, ignoreCase = true)) {
                return@filter false
            }
            if (candidate.equals(cleanOverride, ignoreCase = true)) {
                return@filter false
            }
            !ModelHealthAndQuotaTracker.isTemporarilyOrPermanentlySkipped(ModelLane.CHAT, candidate, nowMs) &&
                !isQuarantined404(candidate, nowMs = nowMs)
        }

        val hasNonDeadFlash = strictEligible.any { id ->
            val lower = id.lowercase(Locale.ROOT)
            lower.contains("flash") && !lower.contains("pro")
        }
        val eligible = if (hasNonDeadFlash) {
            strictEligible
        } else {
            val relaxed = normalized.filter { candidate ->
                val lower = candidate.lowercase(Locale.ROOT)
                if (lower == "gemini-4-argon" || lower == "gemini-4-helium") return@filter false
                if (candidate.equals(cleanOverride, ignoreCase = true)) return@filter false
                !ModelHealthAndQuotaTracker.isTemporarilyOrPermanentlySkipped(ModelLane.CHAT, candidate, nowMs) &&
                    !isQuarantined404(candidate, nowMs = nowMs)
            }
            if (relaxed.isNotEmpty()) relaxed else strictEligible
        }

        val freeTierFlash = eligible.filter { id ->
            val lower = id.lowercase(Locale.ROOT)
            lower.contains("flash") &&
                !lower.contains("pro") &&
                !lower.contains("preview") &&
                !lower.contains("exp") &&
                !lower.contains("thinking")
        }
        val otherFlash = eligible.filter { id ->
            val lower = id.lowercase(Locale.ROOT)
            id !in freeTierFlash && lower.contains("flash") && !lower.contains("pro")
        }
        val remaining = eligible.filter { id -> id !in freeTierFlash && id !in otherFlash }

        val buckets = if (cleanOverride.isBlank() && (freeTierFlash.isNotEmpty() || otherFlash.isNotEmpty())) {
            listOf(freeTierFlash, otherFlash)
        } else {
            listOf(freeTierFlash, otherFlash, remaining)
        }
        for (bucket in buckets) {
            for (model in bucket) {
                if (selected.size >= cap) break
                if (selected.none { it.equals(model, ignoreCase = true) }) {
                    selected.add(model)
                }
            }
            if (selected.size >= cap) break
        }
        return selected.take(cap)
    }

    fun resolveChatModelsForTurn(
        context: Context?,
        apiKey: String,
        forceRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): List<String> {
        val raw = resolveChatModels(context = context, apiKey = apiKey, forceRefresh = forceRefresh, nowMs = nowMs)
        val manualChat = getManualChatOverride(context)
        return selectTurnChatCandidates(rawCandidates = raw, manualOverride = manualChat, nowMs = nowMs)
    }

    fun recordModelTierUnavailable(
        lane: ModelLane,
        modelId: String,
        detail: String,
        nowMs: Long = System.currentTimeMillis()
    ): ModelHealthRecord {
        val cleanFailed = normalizeShortModelId(modelId)
        val rec = ModelHealthAndQuotaTracker.recordTierUnavailable(lane, cleanFailed, detail, nowMs)
        val fp = _stateFlow.value.apiKeyFingerprint
        val cached = if (fp.isNotBlank()) cacheByKeyFingerprint[fp] else null
        if (cached != null) {
            publishStates(cached, fp, _stateFlow.value.manualLiveOverride, _stateFlow.value.manualChatOverride, nowMs)
        }
        return rec
    }

    fun prewarmAsync(context: Context?, apiKey: String) {
        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(apiKey)
        if (!JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) return
        val appCtx = context?.applicationContext
        if (appCtx != null) lastContextRef = WeakReference(appCtx)
        refreshScope.launch {
            runCatching {
                resolveLiveCandidates(appCtx, cleanKey, forceRefresh = false)
            }
        }
    }

    /**
     * Explicit manual/24h refresh triggered from Developer Vault Inspector (`Refresh Catalog`):
     * clears active lane health cooldowns, forces a live `ListModels` fetch, updates the 24h cache,
     * and emits fresh runtime snapshots.
     */
    fun refreshCatalog(
        context: Context?,
        apiKey: String,
        nowMs: Long = System.currentTimeMillis()
    ): ModelRuntimeState {
        ModelHealthAndQuotaTracker.clearAll()
        resolveLiveCandidates(
            context = context,
            apiKey = apiKey,
            forceRefresh = true,
            nowMs = nowMs
        )
        return _runtimeStateFlow.value
    }

    fun getRuntimeStateSnapshot(nowMs: Long = System.currentTimeMillis()): ModelRuntimeState {
        ModelHealthAndQuotaTracker.pruneExpired(nowMs)
        val fp = _stateFlow.value.apiKeyFingerprint
        val cached = if (fp.isNotBlank()) cacheByKeyFingerprint[fp] else null
        if (cached != null) {
            return buildRuntimeState(
                entry = cached,
                fingerprint = fp,
                manualLive = _stateFlow.value.manualLiveOverride,
                manualChat = _stateFlow.value.manualChatOverride,
                nowMs = nowMs
            ).also { _runtimeStateFlow.value = it }
        }
        return _runtimeStateFlow.value
    }

    fun recordModelFailure(
        lane: ModelLane,
        modelId: String,
        httpOrWsCode: Int,
        detail: String,
        cooldownMsOverride: Long? = null,
        nowMs: Long = System.currentTimeMillis()
    ): ModelHealthRecord {
        val cleanFailed = normalizeShortModelId(modelId)
        val fp = _stateFlow.value.apiKeyFingerprint
        val cached = if (fp.isNotBlank()) cacheByKeyFingerprint[fp] else null
        val nextHealthy = when {
            cached == null -> ""
            lane == ModelLane.LIVE -> orderLiveCandidatesWithHealth(
                base = mergeManualLiveOverride(getManualLiveOverride(null), cached),
                nowMs = nowMs
            ).firstOrNull { !normalizeShortModelId(it.modelId).equals(cleanFailed, ignoreCase = true) }?.modelId.orEmpty()
            lane == ModelLane.CHAT -> orderChatModelsWithHealth(
                lane = ModelLane.CHAT,
                base = mergeManualChatOverride(getManualChatOverride(null), cached.chatRanked.ifEmpty { fallbackChatModels() }),
                nowMs = nowMs
            ).firstOrNull { !it.equals(cleanFailed, ignoreCase = true) }.orEmpty()
            else -> orderChatModelsWithHealth(
                lane = ModelLane.BACKGROUND,
                base = cached.backgroundRanked.ifEmpty { fallbackBackgroundModels() },
                nowMs = nowMs
            ).firstOrNull { !it.equals(cleanFailed, ignoreCase = true) }.orEmpty()
        }
        val rec = ModelHealthAndQuotaTracker.recordFailure(
            lane = lane,
            failedModelId = cleanFailed,
            httpOrWsCode = httpOrWsCode,
            detail = detail,
            nextHealthyFallback = nextHealthy,
            cooldownMsOverride = cooldownMsOverride,
            nowMs = nowMs
        )
        if (httpOrWsCode == 404 && cleanFailed.isNotBlank()) {
            quarantine404Model(cleanFailed, fp, nowMs)
        }
        if (cached != null) {
            publishStates(
                entry = cached,
                fingerprint = fp,
                manualLive = _stateFlow.value.manualLiveOverride,
                manualChat = _stateFlow.value.manualChatOverride,
                nowMs = nowMs
            )
        } else {
            _runtimeStateFlow.value = _runtimeStateFlow.value.copy(
                lastFailoverEvent = ModelHealthAndQuotaTracker.lastFailover()
            )
        }
        return rec
    }

    fun recordModelSuccess(
        lane: ModelLane,
        modelId: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        ModelHealthAndQuotaTracker.recordSuccess(lane, modelId, nowMs)
        val fp = _stateFlow.value.apiKeyFingerprint
        val cached = if (fp.isNotBlank()) cacheByKeyFingerprint[fp] else null
        if (cached != null) {
            publishStates(
                entry = cached,
                fingerprint = fp,
                manualLive = _stateFlow.value.manualLiveOverride,
                manualChat = _stateFlow.value.manualChatOverride,
                nowMs = nowMs
            )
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
        val curRuntime = _runtimeStateFlow.value
        _runtimeStateFlow.value = curRuntime.copy(
            liveLane = curRuntime.liveLane.copy(
                activeModelId = normalizeShortModelId(norm).ifBlank { curRuntime.liveLane.activeModelId }
            )
        )
    }

    fun recordActiveChatResolution(
        modelId: String,
        fromListModels: Boolean
    ) {
        val short = normalizeShortModelId(modelId)
        if (short.isBlank()) return
        val fromList = fromListModels || _stateFlow.value.resolvedFromListModels
        _stateFlow.value = _stateFlow.value.copy(
            activeChatModel = short,
            resolvedFromListModels = fromList,
            status = if (fromList) ModelResolverStatus.LIST_MODELS_LIVE else ModelResolverStatus.LOCAL_FALLBACK
        )
        val curRuntime = _runtimeStateFlow.value
        _runtimeStateFlow.value = curRuntime.copy(
            chatLane = curRuntime.chatLane.copy(activeModelId = short)
        )
    }

    fun resolveLiveCandidates(
        context: Context?,
        apiKey: String,
        forceRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): List<LiveModelCandidate> {
        val ctx = resolveCtx(context)
        ModelHealthAndQuotaTracker.pruneExpired(nowMs)
        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(apiKey)
        val fp = keyFingerprint(cleanKey)
        val manualLive = getManualLiveOverride(ctx)
        val manualChat = getManualChatOverride(ctx)

        if (!JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) {
            setUnconfiguredState(manualLive, manualChat)
            return emptyList()
        }

        val entry = getOrFetchEntry(ctx, cleanKey, fp, forceRefresh, nowMs)
        publishStates(entry, fp, manualLive, manualChat, nowMs)
        return _stateFlow.value.liveCandidates
    }

    fun resolveChatModels(
        context: Context?,
        apiKey: String,
        forceRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): List<String> {
        val ctx = resolveCtx(context)
        ModelHealthAndQuotaTracker.pruneExpired(nowMs)
        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(apiKey)
        val fp = keyFingerprint(cleanKey)
        val manualLive = getManualLiveOverride(ctx)
        val manualChat = getManualChatOverride(ctx)

        if (!JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) {
            setUnconfiguredState(manualLive, manualChat)
            return emptyList()
        }

        val entry = getOrFetchEntry(ctx, cleanKey, fp, forceRefresh, nowMs)
        publishStates(entry, fp, manualLive, manualChat, nowMs)
        return _stateFlow.value.chatCandidates
    }

    /**
     * High-RPD background utility lane (`flash-lite` prioritized -> non-Hydrogen `flash` -> rest) so
     * background cognition, titles, memories, and Layer 7 extraction never starve primary Chat quota.
     */
    fun resolveBackgroundModels(
        context: Context?,
        apiKey: String,
        forceRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): List<String> {
        if (isBackgroundLlmPaused(nowMs)) {
            return emptyList()
        }
        val ctx = resolveCtx(context)
        ModelHealthAndQuotaTracker.pruneExpired(nowMs)
        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(apiKey)
        val fp = keyFingerprint(cleanKey)
        val manualLive = getManualLiveOverride(ctx)
        val manualChat = getManualChatOverride(ctx)

        if (!JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) {
            setUnconfiguredState(manualLive, manualChat)
            return emptyList()
        }

        val entry = getOrFetchEntry(ctx, cleanKey, fp, forceRefresh, nowMs)
        publishStates(entry, fp, manualLive, manualChat, nowMs)
        return _stateFlow.value.backgroundCandidates
    }

    /**
     * Foreground user-initiated tool lane (Web Search, Goal Planning, Vision Fallback).
     * Unlike [resolveBackgroundModels], this is NOT paused while [activeUserChatTurns] > 0,
     * ensuring active Chat turns never starve their own requested tools. Prioritizes healthy
     * high-RPD Flash models first (Free-Tier friendly), falling back to healthy Chat models.
     */
    fun resolveForegroundToolModels(
        context: Context?,
        apiKey: String,
        forceRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): List<String> {
        val ctx = resolveCtx(context)
        ModelHealthAndQuotaTracker.pruneExpired(nowMs)
        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(apiKey)
        val fp = keyFingerprint(cleanKey)
        val manualLive = getManualLiveOverride(ctx)
        val manualChat = getManualChatOverride(ctx)

        if (!JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) {
            setUnconfiguredState(manualLive, manualChat)
            return emptyList()
        }

        val entry = getOrFetchEntry(ctx, cleanKey, fp, forceRefresh, nowMs)
        publishStates(entry, fp, manualLive, manualChat, nowMs)
        val combined = (_stateFlow.value.backgroundCandidates + _stateFlow.value.chatCandidates)
            .map { normalizeShortModelId(it) }
            .filter { it.isNotBlank() }
            .distinct()
        val healthy = combined.filterNot {
            ModelHealthAndQuotaTracker.isModelCoolingDownAcrossUtilityLanes(it, nowMs)
        }
        return if (healthy.isNotEmpty()) healthy else combined
    }

    fun resolveTtsModels(
        context: Context?,
        apiKey: String,
        forceRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): List<String> {
        val ctx = resolveCtx(context)
        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(apiKey)
        if (!JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) {
            return fallbackTtsModels()
        }
        val fp = keyFingerprint(cleanKey)
        val entry = getOrFetchEntry(ctx, cleanKey, fp, forceRefresh, nowMs)
        return entry.ttsRanked.takeIf { it.isNotEmpty() } ?: fallbackTtsModels()
    }

    fun refreshChatModelsAfter404(
        context: Context?,
        apiKey: String,
        failedModel: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<String> {
        val cleanFailed = normalizeShortModelId(failedModel)
        recordModelFailure(ModelLane.CHAT, cleanFailed, 404, "HTTP 404 Not Found", nowMs = nowMs)
        val refreshed = resolveChatModels(
            context = context,
            apiKey = apiKey,
            forceRefresh = true,
            nowMs = nowMs
        )
        val filtered = refreshed.filterNot { it.equals(cleanFailed, ignoreCase = true) }
        return if (filtered.isNotEmpty()) filtered else refreshed
    }

    fun refreshBackgroundModelsAfter404(
        context: Context?,
        apiKey: String,
        failedModel: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<String> {
        val cleanFailed = normalizeShortModelId(failedModel)
        recordModelFailure(ModelLane.BACKGROUND, cleanFailed, 404, "HTTP 404 Not Found", nowMs = nowMs)
        val refreshed = resolveBackgroundModels(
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
        recordModelFailure(ModelLane.LIVE, normFailed, 1008, "Setup rejected", nowMs = nowMs)
        val refreshed = resolveLiveCandidates(
            context = context,
            apiKey = apiKey,
            forceRefresh = true,
            nowMs = nowMs
        )
        val filtered = refreshed.filterNot { it.modelId.equals(normFailed, ignoreCase = true) }
        return if (filtered.isNotEmpty()) filtered else refreshed
    }

    fun fallbackLiveCandidatesForInit(): List<LiveModelCandidate> = fallbackLiveCandidates()

    fun fallbackPrimaryLiveCandidate(): LiveModelCandidate = fallbackLiveCandidates().first()

    fun parseListModelsResponse(rawJson: String, apiVersion: String): List<DiscoveredGeminiModel> {
        return parseListModelsPage(rawJson, apiVersion).first
    }

    fun rankLiveModels(discovered: List<DiscoveredGeminiModel>): List<LiveModelCandidate> {
        val bidiModels = discovered.filter { model ->
            if (!model.supportsBidiGenerateContent) return@filter false
            val lower = model.shortId.lowercase(Locale.ROOT)
            lower.startsWith("gemini-") &&
                !lower.contains(RETIRED_LIVE_PREFIX) &&
                LIVE_EXCLUDED_FRAGMENTS.none { lower.contains(it) }
        }
        if (bidiModels.isEmpty()) return emptyList()

        return bidiModels
            .sortedByDescending { scoreLiveModel(it) }
            .map { model ->
                val lower = model.shortId.lowercase(Locale.ROOT)
                val lowerDisp = model.displayName.lowercase(Locale.ROOT)
                val nativeAudio = lower.contains("native-audio") ||
                    (lower.contains("native") && lower.contains("audio")) ||
                    lowerDisp.contains("native audio") ||
                    lower.contains("live-duplex")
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
        val chatModels = filterTextGenerateModels(discovered)
        if (chatModels.isEmpty()) return emptyList()
        return chatModels
            .sortedByDescending { scoreChatModel(it) }
            .map { it.shortId }
            .distinct()
    }

    fun rankBackgroundModels(discovered: List<DiscoveredGeminiModel>): List<String> {
        val bgModels = filterTextGenerateModels(discovered)
        if (bgModels.isEmpty()) return emptyList()
        return bgModels
            .sortedByDescending { scoreBackgroundModel(it) }
            .map { it.shortId }
            .distinct()
    }

    fun rankTtsModels(discovered: List<DiscoveredGeminiModel>): List<String> {
        val ttsModels = discovered.filter { model ->
            val lower = model.shortId.lowercase(Locale.ROOT)
            model.supportsGenerateContent && lower.startsWith("gemini-") && lower.contains("-tts")
        }
        if (ttsModels.isEmpty()) return emptyList()
        return ttsModels
            .sortedByDescending { model ->
                val lower = model.shortId.lowercase(Locale.ROOT)
                var score = extractMajorMinorScore(lower) * 1_000
                if (lower.contains("flash")) score += 300
                else if (lower.contains("pro")) score += 150
                score + extractPreviewDateScore(lower)
            }
            .map { it.shortId }
            .distinct()
    }

    private fun filterTextGenerateModels(discovered: List<DiscoveredGeminiModel>): List<DiscoveredGeminiModel> {
        return discovered.filter { model ->
            if (!model.supportsGenerateContent) return@filter false
            val lower = model.shortId.lowercase(Locale.ROOT)
            if (!lower.startsWith("gemini-")) return@filter false
            if (lower.contains(RETIRED_LIVE_PREFIX) || lower.endsWith("-live")) return@filter false
            if (lower in DEAD_CHAT_REST_EXACT_IDS) return@filter false
            if (lower.startsWith("gemini-2.0-") || lower.startsWith("gemini-1.")) return@filter false
            NON_TEXT_CHAT_EXCLUDED_FRAGMENTS.none { lower.contains(it) }
        }
    }

    private fun scoreLiveModel(model: DiscoveredGeminiModel): Int {
        val lower = model.shortId.lowercase(Locale.ROOT)
        val disp = model.displayName.lowercase(Locale.ROOT)
        var score = 0
        val isDuplex = lower.contains("live-duplex") || disp.contains("duplex")
        val isNativeAudio = lower.contains("native-audio") ||
            (lower.contains("native") && lower.contains("audio")) ||
            disp.contains("native audio")
        val majorMinor = extractMajorMinorScore(lower)

        when {
            isDuplex -> score += 350_000
            isNativeAudio -> score += 250_000
            lower.contains("live-1") || (lower.contains("live") && majorMinor >= 40) -> score += 120_000
            lower.contains("live") && majorMinor >= 30 -> score += 100_000
        }
        score += majorMinor * 1_000
        if (lower.contains("live")) score += 200
        if (lower.contains("flash")) score += 80
        if (lower.contains("latest")) score += 45
        score += extractPreviewDateScore(lower)
        if (lower.contains("-exp")) score -= 40
        if (model.discoveredApiVersions.contains(GeminiLiveClient.LIVE_API_VERSION_COMPAT)) score += 500
        return score
    }

    private fun scoreChatModel(model: DiscoveredGeminiModel): Int {
        val lower = model.shortId.lowercase(Locale.ROOT)
        var score = 0
        // Official active model ranking: gemini-helium > gemini-3.5-flash-lite / gemini-3.8-flash / gemini-3.6-flash > gemini-4-neon / gemini-4-hydrogen
        when {
            lower == "gemini-helium" || lower.startsWith("gemini-helium-") -> score += 320_000
            lower.contains("3.5-flash-lite") -> score += 280_000
            lower.contains("3.8-flash") -> score += 260_000
            lower.contains("3.6-flash") -> score += 240_000
            lower.contains("4-neon") -> score += 220_000
            lower.contains("4-hydrogen") || lower.contains("hydrogen") -> score += 200_000
        }
        score += extractMajorMinorScore(lower) * 1_000
        when {
            lower.contains("helium") -> score += 500
            lower.contains("hydrogen") -> score += 450
            lower.contains("flash") && !lower.contains("lite") -> score += 320
            lower.contains("pro") -> score += 220
            lower.contains("flash-lite") || lower.contains("lite") -> score += 140
            else -> score += 100
        }
        if (lower.contains("latest")) score += 40
        if (!lower.contains("preview") && !lower.contains("exp")) score += 25
        score += extractPreviewDateScore(lower)
        if (lower.contains("exp") || lower.contains("thinking")) score -= 60
        // Deprioritize May 7, 2027 retiring gemini-3.1-flash-lite whenever newer healthy models exist
        if (lower.startsWith("gemini-3.1-flash-lite")) score -= 80_000
        if (lower.contains("gemini-1.")) score -= 50_000
        return score
    }

    private fun scoreBackgroundModel(model: DiscoveredGeminiModel): Int {
        val lower = model.shortId.lowercase(Locale.ROOT)
        var score = 0
        val isFlagshipChatFamily = lower.contains("helium") || lower.contains("hydrogen")
        when {
            lower.contains("3.5-flash-lite") -> score += 200_000
            lower.contains("flash-lite") || lower.contains("lite") -> score += 120_000
            lower.contains("flash") && !isFlagshipChatFamily -> score += 60_000
            isFlagshipChatFamily -> score -= 20_000 // Protect flagship Chat quota (helium/hydrogen) from background jobs
        }
        if (lower.startsWith("gemini-3.1-flash-lite")) score -= 80_000
        score += extractMajorMinorScore(lower) * 1_000
        if (lower.contains("latest")) score += 40
        if (!lower.contains("preview") && !lower.contains("exp")) score += 25
        score += extractPreviewDateScore(lower)
        if (lower.contains("gemini-1.")) score -= 50_000
        return score
    }

    private fun extractMajorMinorScore(lowerId: String): Int {
        val normalized = lowerId.removePrefix("models/").trim().lowercase(Locale.ROOT)
        if (!normalized.startsWith("gemini-")) return -1000
        val numericMatch = Regex("""^gemini-(\d+)(?:\.(\d+))?(?:-|$)""").find(normalized)
        if (numericMatch != null) {
            val major = numericMatch.groupValues[1].toIntOrNull() ?: 0
            val minor = numericMatch.groupValues[2].toIntOrNull() ?: 0
            return major * 10 + minor
        }
        // Future codename families like gemini-<major>-<codename> or gemini-<codename>-<minor>
        val embedded = Regex("""gemini-[a-z-]*?(\d+)(?:\.(\d+))?""").find(normalized)
        if (embedded != null) {
            val major = embedded.groupValues[1].toIntOrNull() ?: 0
            val minor = embedded.groupValues[2].toIntOrNull() ?: 0
            return major * 10 + minor
        }
        return 10
    }

    private fun extractPreviewDateScore(lowerId: String): Int {
        val m = Regex("""(\d{2})-(\d{4})""").find(lowerId) ?: return 0
        val month = m.groupValues[1].toIntOrNull() ?: 0
        val year = m.groupValues[2].toIntOrNull() ?: 0
        return ((year - 2020).coerceAtLeast(0) * 12) + month
    }

    private fun setUnconfiguredState(manualLive: String, manualChat: String) {
        _stateFlow.value = ResolvedModelsSnapshot(
            apiKeyFingerprint = "",
            liveCandidates = emptyList(),
            chatCandidates = emptyList(),
            backgroundCandidates = emptyList(),
            activeLiveModel = "",
            activeChatModel = "",
            activeBackgroundModel = "",
            lastResolvedAtMs = 0L,
            resolvedFromListModels = false,
            manualLiveOverride = manualLive,
            manualChatOverride = manualChat,
            status = ModelResolverStatus.UNCONFIGURED
        )
        _runtimeStateFlow.value = ModelRuntimeState(
            status = ModelResolverStatus.UNCONFIGURED,
            manualLiveOverride = manualLive,
            manualChatOverride = manualChat
        )
    }

    private fun publishStates(
        entry: KeyModelCacheEntry,
        fingerprint: String,
        manualLive: String,
        manualChat: String,
        nowMs: Long
    ) {
        val baseLive = mergeManualLiveOverride(manualLive, entry)
        val orderedLive = orderLiveCandidatesWithHealth(baseLive, nowMs)

        val baseChat = mergeManualChatOverride(
            manualChat = manualChat,
            ranked = entry.chatRanked.takeIf { it.isNotEmpty() } ?: fallbackChatModels()
        )
        val orderedChat = orderChatModelsWithHealth(ModelLane.CHAT, baseChat, nowMs)

        val baseBg = entry.backgroundRanked.takeIf { it.isNotEmpty() } ?: fallbackBackgroundModels()
        val orderedBg = orderChatModelsWithHealth(ModelLane.BACKGROUND, baseBg, nowMs)

        val fromList = entry.usedListModels
        val activeLive = orderedLive.firstOrNull()?.modelId.orEmpty()
        val activeChat = orderedChat.firstOrNull().orEmpty()
        val activeBg = orderedBg.firstOrNull().orEmpty()

        _stateFlow.value = ResolvedModelsSnapshot(
            apiKeyFingerprint = fingerprint,
            liveCandidates = orderedLive,
            chatCandidates = orderedChat,
            backgroundCandidates = orderedBg,
            activeLiveModel = activeLive,
            activeLiveApiVersion = orderedLive.firstOrNull()?.let {
                if (it.discoveredApiVersions.contains(GeminiLiveClient.LIVE_API_VERSION_AFFECTIVE)) {
                    GeminiLiveClient.LIVE_API_VERSION_AFFECTIVE
                } else {
                    it.preferredCompatApiVersion
                }
            } ?: GeminiLiveClient.LIVE_API_VERSION_AFFECTIVE,
            activeChatModel = activeChat,
            activeBackgroundModel = activeBg,
            lastResolvedAtMs = entry.fetchedAtMs,
            resolvedFromListModels = fromList,
            manualLiveOverride = manualLive,
            manualChatOverride = manualChat,
            status = if (fromList) ModelResolverStatus.LIST_MODELS_LIVE else ModelResolverStatus.LOCAL_FALLBACK
        )

        _runtimeStateFlow.value = buildRuntimeState(
            entry = entry,
            fingerprint = fingerprint,
            manualLive = manualLive,
            manualChat = manualChat,
            nowMs = nowMs
        )
    }

    private fun buildRuntimeState(
        entry: KeyModelCacheEntry,
        fingerprint: String,
        manualLive: String,
        manualChat: String,
        nowMs: Long
    ): ModelRuntimeState {
        val baseLive = mergeManualLiveOverride(manualLive, entry)
        val defaultLiveShort = normalizeShortModelId(
            baseLive.firstOrNull { !it.isManualOverride }?.modelId
                ?: baseLive.firstOrNull()?.modelId.orEmpty()
        )
        val orderedLive = orderLiveCandidatesWithHealth(baseLive, nowMs)
        val activeLiveShort = normalizeShortModelId(orderedLive.firstOrNull()?.modelId.orEmpty())
        val liveViews = baseLive.map { cand ->
            val short = normalizeShortModelId(cand.modelId)
            val discovered = entry.modelsByShortId[short.lowercase(Locale.ROOT)]
            val health = ModelHealthAndQuotaTracker.getHealth(ModelLane.LIVE, short, nowMs)
            DiscoveredModelHealthView(
                modelId = short,
                displayName = discovered?.displayName?.ifBlank { short } ?: short,
                discoveredApiVersions = cand.discoveredApiVersions,
                supportedMethods = discovered?.supportedMethods ?: setOf("bidiGenerateContent"),
                healthStatus = health.status,
                cooldownRemainingMs = (health.cooldownUntilMs - nowMs).coerceAtLeast(0L),
                isDefaultModel = short.equals(defaultLiveShort, ignoreCase = true),
                isActiveModel = short.equals(activeLiveShort, ignoreCase = true),
                isManualOverride = cand.isManualOverride
            )
        }

        val baseChat = mergeManualChatOverride(
            manualChat = manualChat,
            ranked = entry.chatRanked.takeIf { it.isNotEmpty() } ?: fallbackChatModels()
        )
        val defaultChat = entry.chatRanked.firstOrNull() ?: baseChat.firstOrNull().orEmpty()
        val orderedChat = orderChatModelsWithHealth(ModelLane.CHAT, baseChat, nowMs)
        val activeChat = orderedChat.firstOrNull().orEmpty()
        val chatViews = baseChat.map { short ->
            val discovered = entry.modelsByShortId[short.lowercase(Locale.ROOT)]
            val health = ModelHealthAndQuotaTracker.getHealth(ModelLane.CHAT, short, nowMs)
            DiscoveredModelHealthView(
                modelId = short,
                displayName = discovered?.displayName?.ifBlank { short } ?: short,
                discoveredApiVersions = discovered?.discoveredApiVersions ?: setOf(GeminiLiveClient.LIVE_API_VERSION_COMPAT),
                supportedMethods = discovered?.supportedMethods ?: setOf("generateContent"),
                healthStatus = health.status,
                cooldownRemainingMs = (health.cooldownUntilMs - nowMs).coerceAtLeast(0L),
                isDefaultModel = short.equals(defaultChat, ignoreCase = true),
                isActiveModel = short.equals(activeChat, ignoreCase = true),
                isManualOverride = manualChat.isNotBlank() && short.equals(manualChat, ignoreCase = true)
            )
        }

        val baseBg = entry.backgroundRanked.takeIf { it.isNotEmpty() } ?: fallbackBackgroundModels()
        val defaultBg = baseBg.firstOrNull().orEmpty()
        val orderedBg = orderChatModelsWithHealth(ModelLane.BACKGROUND, baseBg, nowMs)
        val activeBg = orderedBg.firstOrNull().orEmpty()
        val bgViews = baseBg.map { short ->
            val discovered = entry.modelsByShortId[short.lowercase(Locale.ROOT)]
            val health = ModelHealthAndQuotaTracker.getHealth(ModelLane.BACKGROUND, short, nowMs)
            DiscoveredModelHealthView(
                modelId = short,
                displayName = discovered?.displayName?.ifBlank { short } ?: short,
                discoveredApiVersions = discovered?.discoveredApiVersions ?: setOf(GeminiLiveClient.LIVE_API_VERSION_COMPAT),
                supportedMethods = discovered?.supportedMethods ?: setOf("generateContent"),
                healthStatus = health.status,
                cooldownRemainingMs = (health.cooldownUntilMs - nowMs).coerceAtLeast(0L),
                isDefaultModel = short.equals(defaultBg, ignoreCase = true),
                isActiveModel = short.equals(activeBg, ignoreCase = true)
            )
        }

        return ModelRuntimeState(
            status = if (entry.usedListModels) ModelResolverStatus.LIST_MODELS_LIVE else ModelResolverStatus.LOCAL_FALLBACK,
            apiKeyFingerprint = fingerprint,
            resolvedFromListModels = entry.usedListModels,
            lastRefreshedAtMs = entry.fetchedAtMs,
            cacheTtlMs = CACHE_TTL_MS,
            liveLane = ModelLaneRuntimeSnapshot(
                lane = ModelLane.LIVE,
                defaultModelId = defaultLiveShort,
                activeModelId = activeLiveShort,
                models = liveViews
            ),
            chatLane = ModelLaneRuntimeSnapshot(
                lane = ModelLane.CHAT,
                defaultModelId = defaultChat,
                activeModelId = activeChat,
                models = chatViews
            ),
            backgroundLane = ModelLaneRuntimeSnapshot(
                lane = ModelLane.BACKGROUND,
                defaultModelId = defaultBg,
                activeModelId = activeBg,
                models = bgViews
            ),
            ttsModels = entry.ttsRanked.takeIf { it.isNotEmpty() } ?: fallbackTtsModels(),
            lastFailoverEvent = ModelHealthAndQuotaTracker.lastFailover(),
            manualLiveOverride = manualLive,
            manualChatOverride = manualChat
        )
    }

    private fun mergeManualLiveOverride(
        manualLive: String,
        entry: KeyModelCacheEntry
    ): List<LiveModelCandidate> {
        val resolvedBase = entry.liveRanked.takeIf { it.isNotEmpty() } ?: fallbackLiveCandidates()
        return buildList {
            if (manualLive.isNotBlank() && !manualLive.contains(RETIRED_LIVE_PREFIX, ignoreCase = true)) {
                val matchedDiscovered = entry.modelsByShortId[manualLive.lowercase(Locale.ROOT)]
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
    }

    private fun orderLiveCandidatesWithHealth(
        base: List<LiveModelCandidate>,
        nowMs: Long
    ): List<LiveModelCandidate> {
        val healthy = ArrayList<LiveModelCandidate>(base.size)
        val cooledDown = ArrayList<LiveModelCandidate>(base.size)
        base.forEach { cand ->
            if (ModelHealthAndQuotaTracker.isHealthy(ModelLane.LIVE, cand.modelId, nowMs)) {
                healthy.add(cand)
            } else {
                cooledDown.add(cand)
            }
        }
        return healthy + cooledDown
    }

    private fun orderChatModelsWithHealth(
        lane: ModelLane,
        base: List<String>,
        nowMs: Long
    ): List<String> {
        val healthy = ArrayList<String>(base.size)
        val cooledDown = ArrayList<String>(base.size)
        base.forEach { modelId ->
            if (ModelHealthAndQuotaTracker.isHealthy(lane, modelId, nowMs)) {
                healthy.add(modelId)
            } else {
                cooledDown.add(modelId)
            }
        }
        return healthy + cooledDown
    }

    private fun getOrFetchEntry(
        context: Context?,
        cleanKey: String,
        fingerprint: String,
        forceRefresh: Boolean,
        nowMs: Long
    ): KeyModelCacheEntry {
        val memExisting = cacheByKeyFingerprint[fingerprint]
        if (!forceRefresh && memExisting != null && (nowMs - memExisting.fetchedAtMs) < CACHE_TTL_MS) {
            return memExisting
        }
        if (!forceRefresh && memExisting == null && context != null) {
            loadPersistedCatalog(context, fingerprint)?.let { persisted ->
                if ((nowMs - persisted.fetchedAtMs) < CACHE_TTL_MS) {
                    cacheByKeyFingerprint[fingerprint] = persisted
                    return persisted
                }
            }
        }

        val discovered = fetchAllListModels(cleanKey)
        if (discovered.isEmpty()) {
            // Offline/network-failure fallback: keep last-known-good sanitized catalog (even if TTL expired
            // or forceRefresh=true was requested) before dropping to static defaults.
            if (memExisting != null && memExisting.usedListModels && memExisting.modelsByShortId.isNotEmpty()) {
                val resanitized = resanitizeEntry(memExisting)
                cacheByKeyFingerprint[fingerprint] = resanitized
                return resanitized
            }
            if (context != null) {
                loadPersistedCatalog(context, fingerprint)?.let { persisted ->
                    cacheByKeyFingerprint[fingerprint] = persisted
                    return persisted
                }
            }
            if (memExisting != null) return memExisting
            val fallbackEntry = KeyModelCacheEntry(
                fetchedAtMs = nowMs,
                modelsByShortId = emptyMap(),
                liveRanked = fallbackLiveCandidates(),
                chatRanked = fallbackChatModels(),
                backgroundRanked = fallbackBackgroundModels(),
                ttsRanked = fallbackTtsModels(),
                usedListModels = false
            )
            cacheByKeyFingerprint[fingerprint] = fallbackEntry
            return fallbackEntry
        }

        val byShortId = discovered.associateBy { it.shortId.lowercase(Locale.ROOT) }
        val fresh = KeyModelCacheEntry(
            fetchedAtMs = nowMs,
            modelsByShortId = byShortId,
            liveRanked = rankLiveModels(discovered),
            chatRanked = rankChatModels(discovered),
            backgroundRanked = rankBackgroundModels(discovered),
            ttsRanked = rankTtsModels(discovered),
            usedListModels = true
        )
        cacheByKeyFingerprint[fingerprint] = fresh
        if (context != null) {
            savePersistedCatalog(context, fingerprint, fresh, discovered)
        }
        return fresh
    }

    private fun savePersistedCatalog(
        context: Context,
        fingerprint: String,
        entry: KeyModelCacheEntry,
        discovered: List<DiscoveredGeminiModel>
    ) {
        if (fingerprint.isBlank() || discovered.isEmpty()) return
        runCatching {
            val arr = JSONArray()
            discovered.forEach { m ->
                arr.put(
                    JSONObject().apply {
                        put("id", m.id)
                        put("displayName", m.displayName)
                        put("methods", JSONArray(m.supportedMethods.toList()))
                        put("versions", JSONArray(m.discoveredApiVersions.toList()))
                    }
                )
            }
            val root = JSONObject().apply {
                put("fetchedAtMs", entry.fetchedAtMs)
                put("usedListModels", entry.usedListModels)
                put("models", arr)
            }
            context.applicationContext
                .getSharedPreferences(PREFS_CATALOG_CACHE, Context.MODE_PRIVATE)
                .edit()
                .putString("$CATALOG_KEY_PREFIX$fingerprint", root.toString())
                .apply()
        }
    }

    private fun loadPersistedCatalog(
        context: Context,
        fingerprint: String
    ): KeyModelCacheEntry? {
        if (fingerprint.isBlank()) return null
        return runCatching {
            val raw = context.applicationContext
                .getSharedPreferences(PREFS_CATALOG_CACHE, Context.MODE_PRIVATE)
                .getString("$CATALOG_KEY_PREFIX$fingerprint", null)
                ?: return@runCatching null
            val root = JSONObject(raw)
            val fetchedAtMs = root.optLong("fetchedAtMs", 0L)
            val usedListModels = root.optBoolean("usedListModels", true)
            val arr = root.optJSONArray("models") ?: return@runCatching null
            val discovered = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    if (id.isEmpty()) continue
                    val methods = linkedSetOf<String>()
                    obj.optJSONArray("methods")?.let { mArr ->
                        for (j in 0 until mArr.length()) {
                            val m = mArr.optString(j, "").trim()
                            if (m.isNotEmpty()) methods.add(m)
                        }
                    }
                    val versions = linkedSetOf<String>()
                    obj.optJSONArray("versions")?.let { vArr ->
                        for (j in 0 until vArr.length()) {
                            val v = vArr.optString(j, "").trim()
                            if (v.isNotEmpty()) versions.add(v)
                        }
                    }
                    add(
                        DiscoveredGeminiModel(
                            id = id,
                            displayName = obj.optString("displayName", "").trim(),
                            supportedMethods = methods,
                            discoveredApiVersions = versions
                        )
                    )
                }
            }
            if (discovered.isEmpty()) return@runCatching null
            KeyModelCacheEntry(
                fetchedAtMs = fetchedAtMs,
                modelsByShortId = discovered.associateBy { it.shortId.lowercase(Locale.ROOT) },
                liveRanked = rankLiveModels(discovered),
                chatRanked = rankChatModels(discovered),
                backgroundRanked = rankBackgroundModels(discovered),
                ttsRanked = rankTtsModels(discovered),
                usedListModels = usedListModels
            )
        }.getOrNull()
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
                val pageParam = if (pageToken.isNotBlank()) {
                    "&pageToken=${java.net.URLEncoder.encode(pageToken, "UTF-8")}"
                } else {
                    ""
                }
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
                    val key = m.shortId.lowercase(Locale.ROOT)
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

    private fun resolveCtx(context: Context?): Context? {
        val appCtx = context?.applicationContext
        if (appCtx != null) {
            lastContextRef = WeakReference(appCtx)
            return appCtx
        }
        return lastContextRef?.get()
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

    private fun resanitizeEntry(entry: KeyModelCacheEntry): KeyModelCacheEntry {
        if (entry.modelsByShortId.isEmpty()) return entry
        val discovered = entry.modelsByShortId.values.toList()
        return entry.copy(
            liveRanked = rankLiveModels(discovered),
            chatRanked = rankChatModels(discovered),
            backgroundRanked = rankBackgroundModels(discovered),
            ttsRanked = rankTtsModels(discovered)
        )
    }

    private fun fallbackLiveCandidates(): List<LiveModelCandidate> =
        AssistantPersonality.LIVE_MODEL_CANDIDATES
            .filter { id ->
                val lower = normalizeShortModelId(id).lowercase(Locale.ROOT)
                lower.startsWith("gemini-") &&
                    !lower.contains(RETIRED_LIVE_PREFIX) &&
                    LIVE_EXCLUDED_FRAGMENTS.none { lower.contains(it) }
            }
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
            .filter { id ->
                val lower = id.lowercase(Locale.ROOT)
                lower.startsWith("gemini-") &&
                    !lower.contains(RETIRED_LIVE_PREFIX) &&
                    !lower.endsWith("-live") &&
                    NON_TEXT_CHAT_EXCLUDED_FRAGMENTS.none { lower.contains(it) }
            }
            .distinct()

    private fun fallbackBackgroundModels(): List<String> =
        fallbackChatModels()
            .sortedByDescending { id ->
                val lower = id.lowercase(Locale.ROOT)
                if (lower.contains("lite")) 100 else if (lower.contains("flash")) 50 else 10
            }
            .distinct()

    private fun fallbackTtsModels(): List<String> =
        AssistantPersonality.TTS_MODEL_CANDIDATES
            .map { it.removePrefix("models/").trim() }
            .distinct()
}
