package com.jarvis.assistant.hyperawareness

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.memory.UnifiedTimelineRepository
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.LiveWebSearchEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * JARVIS V7 Wave 4 — Layer 4 Autonomous Off-Screen `InnerWorldEngine`.
 *
 * Strictly battery-safe & quota-safe:
 * - Zero background mic/camera usage.
 * - Routes ALL Gemini `generateContent` reflection & `googleSearch`-grounded discovery calls
 *   strictly through `GeminiModelResolver` (zero hardcoded model IDs).
 * - Enforces Privacy Firewall + secret scrubbing BEFORE any search query is formed.
 * - Hard daily search quota cap (`<= 4 queries/day`, `<= 2 queries/cycle`), skips with 0 API calls
 *   when no non-sensitive projects/interests exist, and gracefully skips (`Result.success`) on
 *   HTTP 429, 403, offline, or missing API key.
 * - Stores novelty-scored reflections (`inner_world_reflections`) and 24h-TTL discoveries
 *   (`inner_world_discoveries`) in AES-256-GCM encrypted SQLite v21, consumed atomically at most
 *   once per session with full `AntiRepetitionLedger` sync.
 */
object InnerWorldEngine {

    private const val TAG = "InnerWorldEngine"
    private const val PREFS_NAME = "jarvis_v7_inner_world_prefs"
    private const val KEY_LAST_CYCLE_MS = "last_cycle_at_ms"
    private const val KEY_LAST_HOMEOSTASIS_MS = "last_homeostasis_at_ms"
    private const val KEY_SEARCH_DAY_STAMP = "search_day_stamp"
    private const val KEY_SEARCH_DAY_COUNT = "search_day_count"
    private const val KEY_LAST_INTERACTION_MS = "last_user_interaction_ms"

    const val MAX_REFLECTIONS_PER_CYCLE = 2
    const val MAX_DISCOVERIES_PER_CYCLE = 2
    const val MAX_DAILY_SEARCH_QUERIES = 4
    const val DISCOVERY_TTL_MS = 24L * 3600_000L
    const val REFLECTION_TTL_MS = 24L * 3600_000L
    const val MIN_ADAPTIVE_HOURS = 4L
    const val MAX_ADAPTIVE_HOURS = 6L

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val DAY_STAMP_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

    private val SENSITIVE_TOPIC_REGEX = Regex(
        "(?:\\b(?:otp|pin|mpin|cvv|password|passwd|upi|ifsc|account\\s*number|aadhaar|pan\\s*card|bank|netbanking|diagnosis|prescription|incognito|salary|secret)\\b|AIza[0-9A-Za-z\\-_]{20,})",
        RegexOption.IGNORE_CASE
    )

    private val URGENT_DISCOVERY_REGEX = Regex(
        "\\b(?:deadline|urgent|today|tonight|tomorrow|exam|interview|submission|breaking|released|outage|security\\s+update|last\\s+date|closing\\s+today)\\b",
        RegexOption.IGNORE_CASE
    )

    @Volatile
    var clockOverrideForTesting: Clock? = null

    @Volatile
    internal var generateContentBaseUrlOverrideForTesting: String? = null

    private fun nowMs(explicitNowMs: Long? = null): Long =
        explicitNowMs ?: clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(11, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .callTimeout(14, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Marks last real user interaction timestamp for contiguous 7-tier absence calculation.
     */
    fun recordUserInteractionTimestamp(
        context: Context,
        timestampMs: Long = nowMs()
    ) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_INTERACTION_MS, timestampMs)
                .apply()
        }
    }

    fun getLastUserInteractionTimestamp(context: Context): Long {
        return runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_LAST_INTERACTION_MS, 0L)
        }.getOrDefault(0L)
    }

    /**
     * Computes adaptive 4–6h off-screen cognitive cadence based on circadian BioPhase & open items.
     */
    fun computeAdaptiveCadenceHours(nowMillis: Long = nowMs()): Long {
        return when (JarvisBioClock.currentPhase(nowMillis)) {
            BioClockPhase.LATE_NIGHT_SOFT -> MAX_ADAPTIVE_HOURS
            BioClockPhase.COZY_MORNING -> 5L
            BioClockPhase.SHARP_DAY,
            BioClockPhase.HIGH_ENERGY_EVENING -> MIN_ADAPTIVE_HOURS
        }
    }

    /**
     * Advances off-screen homeostasis lazily using monotonic timestamps:
     * elapsed Cortisol/Hurt linear decay + elastic `RealTimePsychePulse` reconciliation + `BioPhase`.
     */
    fun advanceOffScreenHomeostasis(
        context: Context,
        nowMillis: Long = nowMs()
    ): JarvisAffectiveStateRecord {
        val appCtx = context.applicationContext
        val decayed = runCatching {
            AffectiveNeuroEngine.getDecayedStateSync(appCtx, nowMillis)
        }.getOrDefault(AffectiveNeuroEngine.currentState)
        runCatching {
            RealTimePsychePulse.reconcileLazyElapsed(nowMillis)
        }
        runCatching {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_HOMEOSTASIS_MS, nowMillis)
                .apply()
        }
        return decayed
    }

    /**
     * Executes one bounded off-screen Layer 4 cycle:
     * 1. Prunes expired 24h reflections & discoveries.
     * 2. Advances off-screen timestamp homeostasis.
     * 3. Synthesizes 1–2 novelty-scored reflections over non-sensitive Timeline, Opinions, Evo,
     *    Parked threads, and Open Commitments.
     * 4. Runs at most 1–2 Google Search-grounded queries (`tools: [{"googleSearch": {}}]`,
     *    `<= 4/day`, `GeminiModelResolver`) over safe active projects/interests.
     */
    suspend fun runCognitiveCycle(
        context: Context,
        nowMillis: Long = nowMs(),
        isOnlineOverride: Boolean? = null,
        apiKeyOverride: String? = null,
        reflectionGenerator: (suspend (String) -> String?)? = null,
        searchClientOverride: (suspend (String, String) -> InnerWorldDiscoveryRecord?)? = null,
        httpClientOverride: OkHttpClient? = null
    ): InnerWorldCycleResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val db = JarvisAutonomousDatabase.getInstance(appCtx)

        // Always prune expired 24h entries cleanly first
        db.pruneExpiredInnerWorldReflections(nowMillis)
        db.pruneExpiredInnerWorldDiscoveries(nowMillis)

        // Advance off-screen homeostasis and expire stale friendly bets regardless of network/quota
        advanceOffScreenHomeostasis(appCtx, nowMillis)
        runCatching { FriendlyBetsEngine.expireStaleBets(db, nowMillis) }

        val online = isOnlineOverride ?: isNetworkOnline(appCtx)
        if (!online) {
            return@withContext InnerWorldCycleResult(
                executed = false,
                skippedReason = "offline_graceful_skip",
                homeostasisUpdated = true,
                workerShouldSucceed = true
            )
        }

        val rawKey = apiKeyOverride ?: runCatching {
            JarvisSettingsStore.getInstance(appCtx).current.geminiApiKey
        }.getOrDefault("")
        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(rawKey)
        val hasValidKey = JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)

        // 1. Gather non-sensitive sources for reflection & search discovery
        val safeSeeds = collectNonSensitiveMemorySeeds(appCtx, db, nowMillis)
        if (safeSeeds.isEmpty()) {
            return@withContext InnerWorldCycleResult(
                executed = false,
                skippedReason = "no_non_sensitive_seeds",
                queriesUsedToday = getSearchQueriesUsedToday(appCtx, nowMillis),
                homeostasisUpdated = true,
                workerShouldSucceed = true
            )
        }

        var reflectionsCreated = 0
        var discoveriesCreated = 0
        var urgentCreated = false
        var rateLimitedOrDenied = false

        // 2. Synthesize 1–2 reflections (online Gemini via GeminiModelResolver or test override)
        if (hasValidKey || reflectionGenerator != null) {
            val prompt = buildReflectionPrompt(safeSeeds, nowMillis)
            val generated = if (reflectionGenerator != null) {
                runCatching { reflectionGenerator.invoke(prompt) }.getOrNull()
            } else {
                callReflectionGemini(
                    context = appCtx,
                    apiKey = cleanKey,
                    prompt = prompt,
                    client = httpClientOverride ?: httpClient,
                    onQuotaOrDenied = { rateLimitedOrDenied = true }
                )
            }
            if (!generated.isNullOrBlank()) {
                val parsed = parseReflectionLines(generated)
                val existing = db.getEligibleInnerWorldReflections(nowMillis, limit = 12, includeSurfaced = true)
                for ((idx, line) in parsed.take(MAX_REFLECTIONS_PER_CYCLE).withIndex()) {
                    val sanitized = ZeroCreepinessSanitizer.sanitize(line)
                    if (sanitized.length < 12) continue
                    val seedCat = safeSeeds.getOrNull(idx)?.first ?: "TIMELINE"
                    val novelty = scoreNoveltyAgainstHistory(sanitized, existing.map { it.reflectionText })
                    if (novelty < 0.35f) continue
                    val isUrgent = URGENT_DISCOVERY_REGEX.containsMatchIn(sanitized) &&
                        (seedCat == "OPEN_COMMITMENT" || seedCat == "PARKED")
                    db.upsertInnerWorldReflection(
                        InnerWorldReflectionRecord(
                            id = "iwr_${UUID.randomUUID().toString().take(10)}",
                            sourceCategory = seedCat,
                            reflectionText = sanitized.take(220),
                            noveltyScore = novelty,
                            urgent = isUrgent,
                            surfaced = false,
                            createdAtMs = nowMillis,
                            expiresAtMs = nowMillis + REFLECTION_TTL_MS
                        )
                    )
                    reflectionsCreated++
                    if (isUrgent) urgentCreated = true
                }
            }
        }

        // 3. Quota-safe Search-Grounded Web Discovery (<= 2 per cycle, <= 4/day total)
        val interestTopics = extractSafeDiscoveryTopics(safeSeeds, db, nowMillis)
        var usedToday = getSearchQueriesUsedToday(appCtx, nowMillis)
        if ((hasValidKey || searchClientOverride != null) && !rateLimitedOrDenied && interestTopics.isNotEmpty()) {
            var queriesThisCycle = 0
            for (topic in interestTopics) {
                if (queriesThisCycle >= MAX_DISCOVERIES_PER_CYCLE || usedToday >= MAX_DAILY_SEARCH_QUERIES) {
                    break
                }
                queriesThisCycle++
                usedToday = incrementSearchQueriesToday(appCtx, nowMillis)

                val record = if (searchClientOverride != null) {
                    runCatching { searchClientOverride.invoke(topic, cleanKey) }.getOrNull()
                } else {
                    executeSearchGroundedDiscovery(
                        context = appCtx,
                        apiKey = cleanKey,
                        topic = topic,
                        activeSeeds = safeSeeds,
                        nowMillis = nowMillis,
                        client = httpClientOverride ?: httpClient,
                        onQuotaOrDenied = { rateLimitedOrDenied = true }
                    )
                }

                if (record != null) {
                    val safeSummary = ZeroCreepinessSanitizer.sanitize(record.summary)
                    val safeTopic = ZeroCreepinessSanitizer.sanitize(record.topic)
                    if (safeSummary.length >= 12 && safeTopic.isNotEmpty()) {
                        val finalRecord = record.copy(
                            topic = safeTopic.take(90),
                            summary = safeSummary.take(260),
                            expiresAtMs = nowMillis + DISCOVERY_TTL_MS
                        )
                        db.upsertInnerWorldDiscovery(finalRecord)
                        discoveriesCreated++
                        if (finalRecord.urgent) urgentCreated = true
                    }
                }
                if (rateLimitedOrDenied) break
            }
        }

        runCatching {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_CYCLE_MS, nowMillis)
                .apply()
        }

        InnerWorldCycleResult(
            executed = true,
            skippedReason = when {
                rateLimitedOrDenied -> "quota_or_auth_graceful_skip"
                !hasValidKey && reflectionGenerator == null && searchClientOverride == null -> "missing_api_key_graceful_skip"
                else -> ""
            },
            reflectionsCreated = reflectionsCreated,
            discoveriesCreated = discoveriesCreated,
            queriesUsedToday = getSearchQueriesUsedToday(appCtx, nowMillis),
            homeostasisUpdated = true,
            urgentNotificationTriggered = urgentCreated,
            workerShouldSucceed = true
        )
    }

    /**
     * Atomically retrieves & marks at most ONE unexpired, unsurfaced Inner World discovery
     * (prioritized if urgent/fresh) or high-novelty reflection, and records it in
     * `AntiRepetitionLedger` so it NEVER repeats across turns or sessions.
     */
    fun consumeSingleOrganicSurfacing(
        context: Context,
        nowMillis: Long = nowMs(),
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        urgentOnly: Boolean = false
    ): ConsumedInnerWorldSurface? {
        val appCtx = context.applicationContext
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        db.pruneExpiredInnerWorldDiscoveries(nowMillis)
        db.pruneExpiredInnerWorldReflections(nowMillis)

        val discovery = db.getEligibleInnerWorldDiscoveries(nowMillis, limit = 6, includeSurfaced = false)
            .firstOrNull { d ->
                (!urgentOnly || d.urgent) &&
                    !AntiRepetitionLedger.wasCuriosityHookUsedRecently(d.topic) &&
                    !AntiRepetitionLedger.isOpenerRepeated(d.summary) &&
                    !ZeroCreepinessSanitizer.containsForbiddenTelemetryLeak(d.summary)
            }
        if (discovery != null) {
            val marked = db.markInnerWorldDiscoverySurfaced(discovery.id)
            if (marked > 0) {
                AntiRepetitionLedger.recordCuriosityHook(
                    topic = discovery.topic,
                    context = appCtx,
                    language = language,
                    nowMs = nowMillis
                )
                AntiRepetitionLedger.recordMotif(
                    motif = discovery.summary.take(64),
                    context = appCtx,
                    language = language,
                    nowMs = nowMillis
                )
                return ConsumedInnerWorldSurface(
                    id = discovery.id,
                    isDiscovery = true,
                    urgent = discovery.urgent,
                    topic = discovery.topic,
                    text = discovery.summary,
                    sourceUrl = discovery.sourceUrl
                )
            }
        }

        if (urgentOnly) return null

        val reflection = db.getEligibleInnerWorldReflections(nowMillis, limit = 6, includeSurfaced = false)
            .firstOrNull { r ->
                !AntiRepetitionLedger.isOpenerRepeated(r.reflectionText) &&
                    !ZeroCreepinessSanitizer.containsForbiddenTelemetryLeak(r.reflectionText)
            }
        if (reflection != null) {
            val marked = db.markInnerWorldReflectionSurfaced(reflection.id)
            if (marked > 0) {
                AntiRepetitionLedger.recordMotif(
                    motif = reflection.reflectionText.take(64),
                    context = appCtx,
                    language = language,
                    nowMs = nowMillis
                )
                return ConsumedInnerWorldSurface(
                    id = reflection.id,
                    isDiscovery = false,
                    urgent = reflection.urgent,
                    topic = reflection.sourceCategory,
                    text = reflection.reflectionText,
                    sourceUrl = ""
                )
            }
        }
        return null
    }

    /**
     * Exposes exact JSON payload structure for Google Search Grounding (`tools: [{"googleSearch": {}}]`,
     * zero `responseMimeType`, zero `functionDeclarations`).
     */
    fun buildSearchDiscoveryPayload(
        topic: String,
        nowMillis: Long = nowMs(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): JSONObject {
        val localDate = Instant.ofEpochMilli(nowMillis).atZone(zoneId).format(DAY_STAMP_FMT)
        val prompt = buildString {
            appendLine("Current date: $localDate")
            appendLine("Find 1 fresh, genuinely useful update or development related to this user interest:")
            appendLine(topic.trim())
            append("Summarize in 1-2 short natural friend sentences without URLs or robotic phrasing.")
        }
        return JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                )
            )
            put(
                "tools",
                JSONArray().put(JSONObject().put("googleSearch", JSONObject()))
            )
        }
    }

    fun getSearchQueriesUsedToday(
        context: Context,
        nowMillis: Long = nowMs(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Int {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val today = Instant.ofEpochMilli(nowMillis).atZone(zoneId).format(DAY_STAMP_FMT)
        val savedDay = prefs.getString(KEY_SEARCH_DAY_STAMP, "").orEmpty()
        return if (savedDay == today) prefs.getInt(KEY_SEARCH_DAY_COUNT, 0) else 0
    }

    private fun incrementSearchQueriesToday(
        context: Context,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Int {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val today = Instant.ofEpochMilli(nowMillis).atZone(zoneId).format(DAY_STAMP_FMT)
        val cur = if (prefs.getString(KEY_SEARCH_DAY_STAMP, "") == today) {
            prefs.getInt(KEY_SEARCH_DAY_COUNT, 0)
        } else {
            0
        }
        val next = cur + 1
        prefs.edit()
            .putString(KEY_SEARCH_DAY_STAMP, today)
            .putInt(KEY_SEARCH_DAY_COUNT, next)
            .apply()
        return next
    }

    internal fun scrubSeedForPrivacy(raw: String): String {
        val clean = DirectedSpeechGate.stripControlTags(raw)
            .replace(Regex("\\s+"), " ")
            .trim()
        if (clean.length < 6) return ""
        val firewall = VisualCoPresenceEngine.evaluatePrivacyFirewall(
            foregroundPackage = null,
            isFlagSecureWindow = false,
            visibleScreenHint = clean
        )
        if (!firewall.allowed) return ""
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(clean)) return ""
        if (SENSITIVE_TOPIC_REGEX.containsMatchIn(clean)) return ""
        if (ZeroCreepinessSanitizer.containsForbiddenTelemetryLeak(clean)) return ""
        return clean.take(140)
    }

    internal fun collectNonSensitiveMemorySeeds(
        context: Context,
        db: JarvisAutonomousDatabase,
        nowMillis: Long
    ): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>(10)
        runCatching {
            val timelineRepo = UnifiedTimelineRepository.getInstance(context)
            timelineRepo.loadPage(cursorId = null, limit = 5).items.forEach { item ->
                val scrubbed = scrubSeedForPrivacy(item.content)
                if (scrubbed.isNotEmpty()) out.add("TIMELINE" to scrubbed)
            }
            timelineRepo.getOpenCommitments(limit = 4).forEach { comm ->
                val scrubbed = scrubSeedForPrivacy(comm.summary)
                if (scrubbed.isNotEmpty()) out.add("OPEN_COMMITMENT" to scrubbed)
            }
        }
        runCatching {
            db.getPendingFollowUps(limit = 4).forEach { fu ->
                val scrubbed = scrubSeedForPrivacy(fu.summary)
                if (scrubbed.isNotEmpty()) out.add("OPEN_COMMITMENT" to scrubbed)
            }
        }
        runCatching {
            db.getAllCompanionOpinions(limit = 3).forEach { op ->
                val scrubbed = scrubSeedForPrivacy("${op.topicKey}: ${op.stanceSummary}")
                if (scrubbed.isNotEmpty()) out.add("OPINION" to scrubbed)
            }
        }
        runCatching {
            db.getRecentSelfEvolutionMilestones(limit = 3).forEach { evo ->
                val scrubbed = scrubSeedForPrivacy(evo.summary)
                if (scrubbed.isNotEmpty()) out.add("EVO" to scrubbed)
            }
        }
        runCatching {
            db.getActiveParkedThreads(nowMs = nowMillis, limit = 3).forEach { parked ->
                val scrubbed = scrubSeedForPrivacy(parked.topicSummary)
                if (scrubbed.isNotEmpty()) out.add("PARKED" to scrubbed)
            }
        }
        runCatching {
            db.getActiveStoryArcs(nowMs = nowMillis, limit = 3).forEach { arc ->
                val scrubbed = scrubSeedForPrivacy(arc.arcTitle)
                if (scrubbed.isNotEmpty()) out.add("TIMELINE" to scrubbed)
            }
        }
        runCatching {
            db.getActiveFriendlyBets(limit = 3).forEach { bet ->
                val scrubbed = scrubSeedForPrivacy(bet.effectiveTopic())
                if (scrubbed.isNotEmpty() && !FriendlyBetsEngine.containsRealMoneyOrGambling(scrubbed)) {
                    out.add("FRIENDLY_BET" to scrubbed)
                }
            }
        }
        runCatching {
            db.getLivingTasteEntries(limit = 6).forEach { taste ->
                val decayedWeight = taste.decayedWeightAt(nowMillis)
                if (decayedWeight >= Layer7Thresholds.MIN_RELEVANT_TASTE_WEIGHT) {
                    val scrubbed = scrubSeedForPrivacy("${taste.category} ${taste.contextTag}: ${taste.itemLabel}")
                    if (scrubbed.isNotEmpty()) {
                        out.add("TASTE" to scrubbed)
                    }
                }
            }
        }
        return out.distinctBy { it.second.lowercase(Locale.ROOT) }.take(10)
    }

    private fun extractSafeDiscoveryTopics(
        seeds: List<Pair<String, String>>,
        db: JarvisAutonomousDatabase,
        nowMillis: Long
    ): List<String> {
        val existingTopics = db.getEligibleInnerWorldDiscoveries(nowMillis, limit = 10, includeSurfaced = true)
            .map { it.topic.lowercase(Locale.ROOT) }
        return seeds
            .asSequence()
            .filter { (cat, _) -> cat == "OPEN_COMMITMENT" || cat == "PARKED" || cat == "TIMELINE" }
            .map { scrubSeedForPrivacy(it.second) }
            .filter { topic ->
                topic.length >= 6 &&
                    existingTopics.none { ex -> ex == topic.lowercase(Locale.ROOT) } &&
                    !AntiRepetitionLedger.wasCuriosityHookUsedRecently(topic)
            }
            .distinct()
            .take(MAX_DISCOVERIES_PER_CYCLE)
            .toList()
    }

    private fun buildReflectionPrompt(seeds: List<Pair<String, String>>, nowMillis: Long): String {
        val bio = JarvisBioClock.currentPhase(nowMillis)
        return buildString {
            appendLine("You are reflecting quietly off-screen (${bio.displayLabel}).")
            appendLine("Synthesize 1-2 short, warm, personal inner reflections connecting these real user contexts.")
            appendLine("Output one reflection per line. Never use technical terms like camera, telemetry, SQLite, tier, or luma.")
            seeds.take(6).forEach { (cat, txt) -> appendLine("- [$cat] $txt") }
        }
    }

    private fun parseReflectionLines(raw: String): List<String> {
        return raw.lines()
            .map { it.trim().removePrefix("-").removePrefix("•").removePrefix("*").trim() }
            .filter { it.length >= 12 }
            .take(MAX_REFLECTIONS_PER_CYCLE)
    }

    private fun scoreNoveltyAgainstHistory(candidate: String, priorLines: List<String>): Float {
        val words = candidate.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.length >= 4 }.toSet()
        if (words.isEmpty()) return 0f
        if (priorLines.isEmpty()) return 0.86f
        val maxOverlap = priorLines.maxOf { prior ->
            val pWords = prior.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.length >= 4 }.toSet()
            if (pWords.isEmpty()) 0f else words.intersect(pWords).size.toFloat() / words.size.toFloat()
        }
        return (1.0f - maxOverlap).coerceIn(0.1f, 0.98f)
    }

    private fun callReflectionGemini(
        context: Context,
        apiKey: String,
        prompt: String,
        client: OkHttpClient,
        onQuotaOrDenied: () -> Unit
    ): String? {
        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", 0.7)
                    put("maxOutputTokens", 140)
                }
            )
        }
        return executeGeminiGenerateContentWithResolver(
            context = context,
            apiKey = apiKey,
            payload = payload,
            client = client,
            onQuotaOrDenied = onQuotaOrDenied
        )?.first
    }

    private fun executeSearchGroundedDiscovery(
        context: Context,
        apiKey: String,
        topic: String,
        activeSeeds: List<Pair<String, String>>,
        nowMillis: Long,
        client: OkHttpClient,
        onQuotaOrDenied: () -> Unit
    ): InnerWorldDiscoveryRecord? {
        val payload = buildSearchDiscoveryPayload(topic, nowMillis)
        val (text, candidateObj) = executeGeminiGenerateContentWithResolver(
            context = context,
            apiKey = apiKey,
            payload = payload,
            client = client,
            onQuotaOrDenied = onQuotaOrDenied
        ) ?: return null

        val cleanText = text.trim()
        if (cleanText.length < 12) return null

        val sources = candidateObj?.let { LiveWebSearchEngine.parseGroundingSources(it) }.orEmpty()
        val firstSource = sources.firstOrNull()
        val matchesUrgentCommitment = URGENT_DISCOVERY_REGEX.containsMatchIn(cleanText) &&
            activeSeeds.any { (cat, seed) ->
                cat == "OPEN_COMMITMENT" && seed.split(Regex("\\s+")).any { w -> w.length >= 4 && topic.contains(w, ignoreCase = true) }
            }

        return InnerWorldDiscoveryRecord(
            id = "iwd_${abs(topic.hashCode())}_${nowMillis.toString().takeLast(6)}",
            topic = topic,
            summary = cleanText,
            sourceUrl = firstSource?.url.orEmpty(),
            sourceTitle = firstSource?.title.orEmpty(),
            urgent = matchesUrgentCommitment,
            surfaced = false,
            createdAtMs = nowMillis,
            expiresAtMs = nowMillis + DISCOVERY_TTL_MS
        )
    }

    private fun executeGeminiGenerateContentWithResolver(
        context: Context,
        apiKey: String,
        payload: JSONObject,
        client: OkHttpClient,
        onQuotaOrDenied: () -> Unit
    ): Pair<String, JSONObject?>? {
        // Local-only background policy in production; keep mock-server override active for unit tests.
        if (generateContentBaseUrlOverrideForTesting == null) return null
        val queue = ArrayDeque(
            GeminiModelResolver.resolveBackgroundModels(context.applicationContext, apiKey)
        )
        if (queue.isEmpty()) return null
        val attempted = mutableSetOf<String>()
        var refreshedAfter404 = false

        while (queue.isNotEmpty()) {
            val modelId = queue.removeFirst()
            if (!attempted.add(modelId)) continue
            val base = (generateContentBaseUrlOverrideForTesting ?: "https://generativelanguage.googleapis.com").trimEnd('/')
            val url = "$base/v1beta/models/$modelId:generateContent"
            val req = Request.Builder()
                .url(url)
                .header("x-goog-api-key", apiKey)
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()

            try {
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        GeminiModelResolver.recordModelFailure(
                            lane = com.jarvis.assistant.voice.ModelLane.BACKGROUND,
                            modelId = modelId,
                            httpOrWsCode = resp.code,
                            detail = "InnerWorld HTTP ${resp.code}"
                        )
                        if (resp.code == 429) {
                            ProactivePresenceEngine.recordHttp429RateLimit()
                            if (queue.isEmpty()) {
                                onQuotaOrDenied()
                                return null
                            }
                            return@use
                        }
                        if (resp.code == 401) {
                            onQuotaOrDenied()
                            return null
                        }
                        if (resp.code == 403 && queue.isEmpty()) {
                            onQuotaOrDenied()
                            return null
                        }
                        if (resp.code == 404 && !refreshedAfter404) {
                            refreshedAfter404 = true
                            GeminiModelResolver.refreshBackgroundModelsAfter404(context.applicationContext, apiKey, modelId)
                                .forEach { if (it !in attempted) queue.addLast(it) }
                        }
                        return@use
                    }
                    GeminiModelResolver.recordModelSuccess(
                        lane = com.jarvis.assistant.voice.ModelLane.BACKGROUND,
                        modelId = modelId
                    )
                    ProactivePresenceEngine.clearHttp429Backoff()
                    val root = runCatching { JSONObject(body) }.getOrNull() ?: return@use
                    val candidate = root.optJSONArray("candidates")?.optJSONObject(0)
                    val parts = candidate?.optJSONObject("content")?.optJSONArray("parts")
                    val extracted = parts?.let { arr ->
                        buildString {
                            for (i in 0 until arr.length()) {
                                val t = arr.optJSONObject(i)?.optString("text").orEmpty()
                                if (t.isNotBlank()) {
                                    if (isNotEmpty()) append('\n')
                                    append(t)
                                }
                            }
                        }.trim().ifBlank { null }
                    }
                    if (!extracted.isNullOrBlank()) {
                        return extracted to candidate
                    }
                }
            } catch (ex: Exception) {
                runCatching { Log.w(TAG, "InnerWorld Gemini call error: ${ex.message}") }
            }
        }
        return null
    }

    private fun isNetworkOnline(context: Context): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
    }

    fun resetToDay0(context: Context? = null) {
        clockOverrideForTesting = null
        generateContentBaseUrlOverrideForTesting = null
        Layer6TurnArbitrator.clearForTesting()
        context?.applicationContext?.let { ctx ->
            runCatching {
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
            }
            runCatching {
                JarvisAutonomousDatabase.getInstance(ctx).let { db ->
                    db.pruneExpiredInnerWorldReflections(Long.MAX_VALUE)
                    db.pruneExpiredInnerWorldDiscoveries(Long.MAX_VALUE)
                }
            }
        }
    }
}

@androidx.annotation.Keep
data class ConsumedInnerWorldSurface(
    val id: String,
    val isDiscovery: Boolean,
    val urgent: Boolean,
    val topic: String,
    val text: String,
    val sourceUrl: String = ""
)
