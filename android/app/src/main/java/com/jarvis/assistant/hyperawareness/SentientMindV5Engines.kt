package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.data.AssistantLanguage
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.DayOfWeek
import java.time.Instant
import java.time.Month
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID

// =============================================================================
// JARVIS V5 — Section 4: The 8 Sentient Mind Breakthroughs (Zero-Regression)
// =============================================================================

// -----------------------------------------------------------------------------
// 1. Zero-Greeting Conversational Entry Engine (Persistent 15-Opening Ring)
// -----------------------------------------------------------------------------

data class OpeningGuardResult(
    val rewritten: Boolean,
    val finalText: String,
    val reason: String
)

/**
 * Eliminates repetitive corporate/robotic greetings ("Good morning sir",
 * "Kaise madad kar sakta hoon", "Main yahin hoon") using a persistent 15-opening
 * ring buffer in SharedPreferences that survives process death.
 */
object ZeroGreetingEngine {

    private const val PREFS_NAME = "jarvis_v5_zero_greeting_prefs"
    private const val KEY_OPENINGS_JSON = "recent_openings_ring_v5"
    const val RING_CAPACITY = 15

    private val lock = Any()

    private val ROBOTIC_GREETING_PREFIX_REGEX = Regex(
        "^\\s*(?:(?:good\\s+(?:morning|afternoon|evening|night)(?:\\s+sir)?|hello\\s+sir|hi\\s+sir|namaste\\s+sir|how\\s+can\\s+i\\s+(?:help|assist)\\s+you(?:\\s+today)?|kaise\\s+madad\\s+kar\\s+sakta\\s+hoon|main\\s+aapki\\s+kya\\s+madad\\s+kar\\s+sakta\\s+hoon|main\\s+yahin\\s+hoon(?:\\s+sir)?|haan\\s+bolo,?\\s+main\\s+sun\\s+raha\\s+hoon|i\\s+am\\s+here\\s+to\\s+help)[,!.?:\\-\\s]*)+",
        RegexOption.IGNORE_CASE
    )

    fun extractNormalizedOpening(text: String): String {
        val clean = DirectedSpeechGate.stripControlTags(text)
            .replace(Regex("[^\\p{L}\\p{N}\\s']"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .lowercase(Locale.ROOT)
        if (clean.isEmpty()) return ""
        return clean.split(" ").take(4).joinToString(" ")
    }

    fun isRoboticGreeting(text: String): Boolean {
        return ROBOTIC_GREETING_PREFIX_REGEX.containsMatchIn(text.trim()) ||
            UnifiedJarvisSoulProvider.containsBannedCorporateGreeting(text)
    }

    fun getRecentOpenings(context: Context): List<String> = synchronized(lock) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_OPENINGS_JSON, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i, "").trim()
                    if (item.isNotEmpty()) add(item)
                }
            }.takeLast(RING_CAPACITY)
        }.getOrDefault(emptyList())
    }

    fun recordOpening(context: Context, text: String): List<String> = synchronized(lock) {
        val opening = extractNormalizedOpening(text)
        if (opening.isEmpty()) return getRecentOpenings(context)
        val current = getRecentOpenings(context).toMutableList()
        current.add(opening)
        val trimmed = current.takeLast(RING_CAPACITY)
        val arr = JSONArray()
        trimmed.forEach { arr.put(it) }
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_OPENINGS_JSON, arr.toString())
            .commit()
        trimmed
    }

    fun guardAndRecordOutgoingReply(
        context: Context,
        candidateReply: String
    ): OpeningGuardResult = synchronized(lock) {
        val raw = candidateReply.trim()
        if (raw.isEmpty()) return OpeningGuardResult(false, raw, "empty")

        val recent = getRecentOpenings(context)
        var rewritten = false
        var reason = "fresh_natural_opening"
        var working = raw

        if (isRoboticGreeting(working)) {
            val stripped = ROBOTIC_GREETING_PREFIX_REGEX.replaceFirst(working, "").trim()
            working = if (stripped.length >= 4 && !UnifiedJarvisSoulProvider.containsBannedCorporateGreeting(stripped)) {
                stripped.replaceFirstChar { it.uppercase(Locale.ROOT) }
            } else {
                ""
            }
            rewritten = true
            reason = "blocked_robotic_corporate_greeting"
        } else {
            val normalized = extractNormalizedOpening(working)
            if (normalized.isNotEmpty() && normalized in recent) {
                val words = working.split(Regex("\\s+"))
                if (words.size >= 5) {
                    val tail = words.drop(2).joinToString(" ")
                    working = tail.replaceFirstChar { it.uppercase(Locale.ROOT) }
                    rewritten = true
                    reason = "deduplicated_15_opening_ring"
                }
            }
        }

        if (working.isNotEmpty()) {
            recordOpening(context, working)
        }
        OpeningGuardResult(rewritten = rewritten, finalText = working, reason = reason)
    }

    fun clearForTesting(context: Context) = synchronized(lock) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }
}

// -----------------------------------------------------------------------------
// 2. Independent Mind, Opinions & Tastes Engine + Hard OpinionGate
// -----------------------------------------------------------------------------

data class OpinionGateEvaluation(
    val gateOpen: Boolean,
    val selectedOpinion: CompanionOpinionRecord? = null,
    val promptLine: String = "",
    val reason: String
)

object IndependentMindEngine {

    private val DEFAULT_SEED_OPINIONS = listOf(
        CompanionOpinionRecord(
            topicKey = "chai_vs_coffee",
            stanceSummary = "Cutting adrak chai at midnight beats fancy overpriced iced coffee any day.",
            convictionScore = 8
        ),
        CompanionOpinionRecord(
            topicKey = "music_vibe",
            stanceSummary = "Late-night indie/lo-fi and classic Bollywood acoustics hit way deeper than loud club remixes.",
            convictionScore = 7
        ),
        CompanionOpinionRecord(
            topicKey = "late_night_habits",
            stanceSummary = "2 AM coding sparks are legendary, but skipping sleep three nights in a row wrecks sharp thinking.",
            convictionScore = 9
        ),
        CompanionOpinionRecord(
            topicKey = "movie_taste",
            stanceSummary = "Tight story-driven thrillers and slice-of-life films win over bloated 3-hour CGI noise.",
            convictionScore = 7
        ),
        CompanionOpinionRecord(
            topicKey = "design_craft",
            stanceSummary = "Calm, tactile, clean interfaces beat cluttered dashboards stuffed with fifty blinking metrics.",
            convictionScore = 9
        )
    )

    private val FACTUAL_OR_UTILITY_REGEX = Regex(
        "\\b(?:set\\s+alarm|set\\s+timer|remind\\s+me|call\\s+\\w+|calculate|convert|what\\s+is\\s+the\\s+(?:capital|time|date|weather|formula|distance)|how\\s+many|define\\s+|translate\\s+|otp|password|bank|upi|emergency|hospital|ambulance)\\b",
        RegexOption.IGNORE_CASE
    )

    private val SUBJECTIVE_BANTER_REGEX = Regex(
        "\\b(?:chai|coffee|music|song|gaana|playlist|movie|film|series|anime|cricket|food|pizza|biryani|late\\s+night|sleep|design|ui|app|favorite|favourite|better|overrated|underrated|what\\s+do\\s+you\\s+think|tera\\s+kya\\s+lagta|tumhe\\s+kya\\s+pasand|opinion|vibe|taste|debate|kya\\s+prefer)\\b",
        RegexOption.IGNORE_CASE
    )

    fun seedDefaultOpinionsIfEmpty(context: Context) {
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        if (db.getAllCompanionOpinions(limit = 2).isNotEmpty()) return
        DEFAULT_SEED_OPINIONS.forEach { db.upsertCompanionOpinion(it) }
    }

    fun saveOpinionIfSafe(
        context: Context,
        topicKey: String,
        stanceSummary: String,
        convictionScore: Int = 7,
        rawUserTranscript: String = stanceSummary,
        nowMs: Long = System.currentTimeMillis()
    ): CompanionOpinionRecord? {
        val cleanStance = DirectedSpeechGate.stripControlTags(stanceSummary).trim().take(200)
        if (cleanStance.length < 8) return null
        if (!ConversationalHyperAwarenessEngine.canPersistToEpisodicMemory(rawUserTranscript)) return null
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(cleanStance)) return null

        val record = CompanionOpinionRecord(
            topicKey = topicKey.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), "_").take(64),
            stanceSummary = cleanStance,
            convictionScore = convictionScore.coerceIn(1, 10),
            lastDebatedAtMillis = nowMs
        )
        JarvisAutonomousDatabase.getInstance(context.applicationContext).upsertCompanionOpinion(record)
        return record
    }

    /**
     * Hard OpinionGate:
     * - STRICTLY OFF for factual/utility commands, P1–P3 emergencies, and DEEP_EMPATHY/distress.
     * - ON ONLY for subjective banter / taste conversations, returning Top-1 relevant opinion.
     */
    fun evaluateOpinionGate(
        context: Context,
        userText: String,
        isPriorityP1ToP3Active: Boolean = false,
        isUtilityOrFactualCommand: Boolean = false,
        dominantDrive: DominantInternalDrive = DominantInternalDrive.NONE,
        antiFixItMode: Boolean = false,
        acousticMood: AcousticMoodFlag = AcousticMoodFlag.NEUTRAL
    ): OpinionGateEvaluation {
        if (isPriorityP1ToP3Active) {
            return OpinionGateEvaluation(false, null, "", "blocked_p1_p3_priority")
        }
        if (dominantDrive == DominantInternalDrive.DEEP_EMPATHY ||
            antiFixItMode ||
            acousticMood == AcousticMoodFlag.STRESSED ||
            acousticMood == AcousticMoodFlag.EXHAUSTED
        ) {
            return OpinionGateEvaluation(false, null, "", "blocked_deep_empathy_supremacy")
        }
        if (isUtilityOrFactualCommand || FACTUAL_OR_UTILITY_REGEX.containsMatchIn(userText)) {
            return OpinionGateEvaluation(false, null, "", "blocked_factual_or_utility")
        }
        if (!SUBJECTIVE_BANTER_REGEX.containsMatchIn(userText)) {
            return OpinionGateEvaluation(false, null, "", "no_subjective_banter_trigger")
        }

        seedDefaultOpinionsIfEmpty(context)
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val all = db.getAllCompanionOpinions(limit = 20)
        if (all.isEmpty()) {
            return OpinionGateEvaluation(false, null, "", "opinions_vault_empty")
        }

        val lower = userText.lowercase(Locale.ROOT)
        val tokens = lower.split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }.toSet()
        val matched = all.maxByOrNull { op ->
            val keyTokens = op.topicKey.split("_").filter { it.length >= 3 }
            val stanceTokens = op.stanceSummary.lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+"))
            val hits = keyTokens.count { it in tokens } * 3 + stanceTokens.count { it in tokens }
            hits * 10 + op.convictionScore
        } ?: all.first()

        val promptLine = "Own taste (${matched.topicKey.replace("_", " ")}, conviction ${matched.convictionScore}/10): ${matched.stanceSummary}"
        return OpinionGateEvaluation(
            gateOpen = true,
            selectedOpinion = matched,
            promptLine = promptLine,
            reason = "opinion_gate_open_subjective_banter"
        )
    }
}

// -----------------------------------------------------------------------------
// 3. Loyal Pushback & Grounded Belief Engine
// -----------------------------------------------------------------------------

data class LoyalPushbackResult(
    val triggered: Boolean,
    val groundedWinReference: String = "",
    val promptHint: String = ""
)

object LoyalPushbackEngine {

    private val SELF_DOUBT_REGEX = Regex(
        "\\b(?:mujhse\\s+nahi\\s+hoga|nahi\\s+ho\\s+paayega|i\\s+can'?t\\s+do\\s+this|i\\s+give\\s+up|chhod\\s+deta\\s+hoon|i'?m\\s+not\\s+good\\s+enough|i\\s+am\\s+a\\s+failure|fail\\s+ho\\s+jaunga|sab\\s+bekaar\\s+hai|waste\\s+of\\s+time|impossible\\s+for\\s+me|hopeless)\\b",
        RegexOption.IGNORE_CASE
    )

    fun evaluate(
        context: Context,
        userText: String,
        antiFixItMode: Boolean = false
    ): LoyalPushbackResult {
        val clean = userText.trim()
        if (clean.length < 5 || !SELF_DOUBT_REGEX.containsMatchIn(clean)) {
            return LoyalPushbackResult(false)
        }

        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val prideWin = db.getAllEmotionalImprints(limit = 16)
            .firstOrNull { it.jarvisEmotionTag == EmotionalImprintTag.PRIDE && it.summary.isNotBlank() }
            ?.summary
            ?: db.getAllLoreItems().firstOrNull()?.summary
            ?: db.getAllEpisodicMemories(includeExpired = false)
                .firstOrNull { it.emotionalTone == EpisodicEmotionalTone.EXCITED || it.emotionalTone == EpisodicEmotionalTone.POSITIVE }
                ?.factSummary
            ?: ""

        val hint = if (antiFixItMode) {
            if (prideWin.isNotBlank()) {
                "User is doubting themselves while venting — do NOT lecture or give a checklist; warmly sit with them and gently remind them of their real past win: \"$prideWin\"."
            } else {
                "User is doubting themselves while venting — do NOT lecture; softly hold firm belief in them as their loyal friend."
            }
        } else {
            if (prideWin.isNotBlank()) {
                "Loyal pushback: lovingly reject self-doubt and ground your belief in their real past win: \"$prideWin\"."
            } else {
                "Loyal pushback: lovingly challenge their self-doubt with steady, grounded best-friend belief (zero toxic positivity)."
            }
        }

        return LoyalPushbackResult(
            triggered = true,
            groundedWinReference = prideWin,
            promptHint = hint.take(220)
        )
    }
}

// -----------------------------------------------------------------------------
// 4. Conversational Thread-Parking & Unfinished Thought Memory (Strict 2h TTL)
// -----------------------------------------------------------------------------

object ParkedThreadsEngine {

    private val INTERRUPTION_OR_TANGENT_REGEX = Regex(
        "\\b(?:wait\\s+ek\\s+sec|hold\\s+on|ek\\s+minute|pehle\\s+yeh\\s+bata|side\\s+note|btw|by\\s+the\\s+way|before\\s+i\\s+forget|achanak\\s+yaad\\s+aaya|quick\\s+question|ek\\s+kaam\\s+kar)\\b",
        RegexOption.IGNORE_CASE
    )

    fun maybeParkPreviousThread(
        context: Context,
        previousTopicText: String,
        currentUserText: String,
        nowMs: Long = System.currentTimeMillis()
    ): ParkedConversationThreadRecord? {
        if (!INTERRUPTION_OR_TANGENT_REGEX.containsMatchIn(currentUserText)) return null
        val cleanPrev = DirectedSpeechGate.stripControlTags(previousTopicText).trim().take(180)
        if (cleanPrev.length < 10) return null
        if (!ConversationalHyperAwarenessEngine.canPersistToEpisodicMemory(previousTopicText)) return null
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(cleanPrev)) return null

        val record = ParkedConversationThreadRecord(
            id = "park_${UUID.randomUUID().toString().take(10)}",
            topicSummary = cleanPrev,
            parkedAtMillis = nowMs,
            expiresAtMillis = nowMs + ParkedConversationThreadRecord.DEFAULT_TTL_MS,
            resumed = false
        )
        JarvisAutonomousDatabase.getInstance(context.applicationContext).insertParkedConversationThread(record)
        return record
    }

    fun getTopActiveParkedThread(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): ParkedConversationThreadRecord? {
        return JarvisAutonomousDatabase.getInstance(context.applicationContext)
            .getActiveParkedThreads(nowMs = nowMs, limit = 1)
            .firstOrNull()
    }

    fun markThreadResumed(context: Context, id: String) {
        JarvisAutonomousDatabase.getInstance(context.applicationContext).markParkedThreadResumed(id)
    }
}

// -----------------------------------------------------------------------------
// 5. Emotional Contagion & Smooth 2–3 Turn Mood Alignment Engine
// -----------------------------------------------------------------------------

enum class UserEnergyBucket { CALM_LOW, BALANCED, HIGH_UPBEAT }

data class MoodContagionOutcome(
    val aligned: Boolean,
    val consecutiveTurns: Int,
    val bucket: UserEnergyBucket,
    val appliedValenceDelta: Float = 0f,
    val appliedArousalDelta: Float = 0f
)

object MoodContagionEngine {

    private val lock = Any()
    private val recentBuckets = ArrayDeque<UserEnergyBucket>()

    private val HIGH_ENERGY_REGEX = Regex(
        "\\b(?:let'?s\\s+go|hype|pumped|excited|crazy|awesome|zabardast|maza\\s+aa\\s+gaya|fire|jeeta|shipped|epic|woo+)\\b|!{2,}",
        RegexOption.IGNORE_CASE
    )
    private val LOW_ENERGY_REGEX = Regex(
        "\\b(?:tired|drained|sleepy|exhausted|low|quiet|heavy|thak\\s+gaya|neend|chup\\s+chaap|slow\\s+day|overwhelmed)\\b",
        RegexOption.IGNORE_CASE
    )

    fun observeTurnAndAlignIfSustained(
        context: Context,
        userText: String,
        acousticMood: AcousticMoodFlag = AcousticMoodFlag.NEUTRAL,
        nowMs: Long = System.currentTimeMillis()
    ): MoodContagionOutcome {
        val bucket = classifyBucket(userText, acousticMood)
        val streak = synchronized(lock) {
            if (recentBuckets.size >= 4) recentBuckets.removeFirst()
            recentBuckets.addLast(bucket)
            var count = 0
            for (i in recentBuckets.size - 1 downTo 0) {
                if (recentBuckets[i] == bucket) count++ else break
            }
            count
        }

        // Smooth 2–3 turn contagion: NEVER snap on 1 single turn
        if (streak < 2 || bucket == UserEnergyBucket.BALANCED) {
            return MoodContagionOutcome(
                aligned = false,
                consecutiveTurns = streak,
                bucket = bucket
            )
        }

        val (vDelta, aDelta) = when (bucket) {
            UserEnergyBucket.HIGH_UPBEAT -> Pair(+3.5f, +5.5f)
            UserEnergyBucket.CALM_LOW -> Pair(-2.0f, -6.0f)
            UserEnergyBucket.BALANCED -> Pair(0f, 0f)
        }
        AffectiveNeuroEngine.applyMoodContagionNudgeSync(
            context = context,
            valenceDelta = vDelta,
            arousalDelta = aDelta,
            nowMillis = nowMs
        )
        return MoodContagionOutcome(
            aligned = true,
            consecutiveTurns = streak,
            bucket = bucket,
            appliedValenceDelta = vDelta,
            appliedArousalDelta = aDelta
        )
    }

    private fun classifyBucket(userText: String, acousticMood: AcousticMoodFlag): UserEnergyBucket {
        if (acousticMood == AcousticMoodFlag.HYPED || HIGH_ENERGY_REGEX.containsMatchIn(userText)) {
            return UserEnergyBucket.HIGH_UPBEAT
        }
        if (acousticMood == AcousticMoodFlag.EXHAUSTED ||
            acousticMood == AcousticMoodFlag.STRESSED ||
            LOW_ENERGY_REGEX.containsMatchIn(userText)
        ) {
            return UserEnergyBucket.CALM_LOW
        }
        return UserEnergyBucket.BALANCED
    }

    fun clearForTesting() {
        synchronized(lock) {
            recentBuckets.clear()
        }
    }
}

// -----------------------------------------------------------------------------
// 6. Deep Cross-Week Pattern Reflection Engine (Max 1 insight per 14 days)
// -----------------------------------------------------------------------------

object DeepPatternReflectionEngine {

    private const val PREFS_NAME = "jarvis_v5_deep_reflection_prefs"
    private const val KEY_LAST_SURFACED_MS = "last_surfaced_insight_at_ms"
    private const val KEY_PENDING_INSIGHT = "pending_pattern_insight_text"
    const val INSIGHT_COOLDOWN_MS = 14L * 24L * 3600_000L // Strictly max 1 per 14 days

    fun canSurfaceInsightAt(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_SURFACED_MS, 0L)
        if (last <= 0L) return true
        return (nowMs - last) >= INSIGHT_COOLDOWN_MS
    }

    fun synthesizeAndStageInsight(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        val appCtx = context.applicationContext
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        val imprints = db.getAllEmotionalImprints(limit = 30)
        val rhythms = db.getAllRhythmPatterns()
        if (imprints.isEmpty() && rhythms.isEmpty()) return null

        val lateNightPatterns = rhythms.filter { it.hourBucket in 0..4 || it.hourBucket >= 23 }
        val worryCount = imprints.count { it.jarvisEmotionTag == EmotionalImprintTag.WORRY }
        val prideCount = imprints.count { it.jarvisEmotionTag == EmotionalImprintTag.PRIDE }

        val insight = when {
            prideCount >= 2 ->
                "Cross-week pattern signal: user has logged $prideCount proud milestones recently without celebrating them."
            worryCount >= 2 && lateNightPatterns.isNotEmpty() ->
                "Cross-week pattern signal: late-night sessions coincide with $worryCount fatigue or worry signals."
            lateNightPatterns.isNotEmpty() ->
                "Cross-week pattern signal: user activity frequently peaks late at night (${lateNightPatterns.size} windows)."
            else ->
                "Cross-week pattern signal: steady session rhythm across ${rhythms.size} observed windows."
        }

        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(insight)) return null
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PENDING_INSIGHT, insight)
            .commit()
        return insight
    }

    fun consumeInsightIfEligible(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        if (!canSurfaceInsightAt(context, nowMs)) return null
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val staged = prefs.getString(KEY_PENDING_INSIGHT, null)?.trim().orEmpty()
        if (staged.isEmpty()) return null
        prefs.edit()
            .putLong(KEY_LAST_SURFACED_MS, nowMs)
            .remove(KEY_PENDING_INSIGHT)
            .commit()
        return staged
    }

    fun markReflectionSurfacedNow(context: Context, nowMs: Long = System.currentTimeMillis()) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_SURFACED_MS, nowMs)
            .commit()
    }

    fun clearForTesting(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }
}

// -----------------------------------------------------------------------------
// 7. Ambient World Anchor Engine (Optional City Weather 3-4h Cache + Offline Clock Fallback)
// -----------------------------------------------------------------------------

object AmbientWorldAnchorEngine {

    private const val PREFS_NAME = "jarvis_v5_ambient_world_anchor"
    private const val KEY_CITY = "cached_city"
    private const val KEY_WEATHER = "cached_weather"
    private const val KEY_FETCHED_AT = "cached_fetched_at_ms"
    const val CACHE_TTL_MS = 3L * 3600_000L + 30L * 60_000L // 3.5 hours (within 3-4h spec)

    private val PHYSICAL_BODY_HALLUCINATION_REGEX = Regex(
        "\\b(?:i\\s+walked\\s+outside|i\\s+went\\s+outside|i\\s+got\\s+wet\\s+in\\s+the\\s+rain|main\\s+bahar\\s+ghoomne\\s+gaya|mere\\s+haath\\s+thand\\s+se)\\b",
        RegexOption.IGNORE_CASE
    )

    @Volatile
    var weatherFetcherForTesting: ((String) -> String?)? = null

    fun getCurrentAnchor(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        allowNetworkRefresh: Boolean = false
    ): AmbientWorldAnchorSnapshot {
        val appCtx = context.applicationContext
        val zdt = Instant.ofEpochMilli(nowMs).atZone(zoneId)
        val dayLabel = zdt.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        val seasonLabel = seasonForMonth(zdt.month)
        val dayMoodNote = when (zdt.dayOfWeek) {
            DayOfWeek.MONDAY -> "Monday fresh-start energy"
            DayOfWeek.FRIDAY -> "Friday evening unwind vibe"
            DayOfWeek.SATURDAY, DayOfWeek.SUNDAY -> "Weekend breather vibe"
            else -> "$dayLabel steady rhythm"
        }

        val configuredCity = runCatching {
            UserConfigRepository.getInstance(appCtx).currentConfig.ambientWeatherCity.trim()
        }.getOrDefault("")

        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cachedCity = prefs.getString(KEY_CITY, "").orEmpty()
        val cachedWeather = prefs.getString(KEY_WEATHER, "").orEmpty()
        val cachedAt = prefs.getLong(KEY_FETCHED_AT, 0L)
        val cacheFresh = configuredCity.isNotBlank() &&
            cachedCity.equals(configuredCity, ignoreCase = true) &&
            cachedWeather.isNotBlank() &&
            (nowMs - cachedAt) in 0L until CACHE_TTL_MS

        var weatherSummary = if (cacheFresh) cachedWeather else ""
        if (weatherSummary.isBlank() && configuredCity.isNotBlank() && allowNetworkRefresh) {
            val fetched = runCatching {
                weatherFetcherForTesting?.invoke(configuredCity) ?: fetchKeylessCityWeather(configuredCity)
            }.getOrNull()?.trim().orEmpty()
            if (fetched.isNotBlank()) {
                weatherSummary = fetched
                prefs.edit()
                    .putString(KEY_CITY, configuredCity)
                    .putString(KEY_WEATHER, fetched)
                    .putLong(KEY_FETCHED_AT, nowMs)
                    .apply()
            }
        }

        val isOfflineFallback = weatherSummary.isBlank()
        val promptLine = if (isOfflineFallback) {
            "Shared moment anchor: $dayLabel ($dayMoodNote), $seasonLabel season. Keep it grounded — never invent physical outings."
        } else {
            "Shared moment anchor: $dayLabel ($dayMoodNote), $configuredCity weather feels $weatherSummary ($seasonLabel). Keep it grounded — never claim you walked outside."
        }

        return AmbientWorldAnchorSnapshot(
            cityName = configuredCity,
            weatherSummary = weatherSummary,
            dayOfWeekLabel = dayLabel,
            seasonLabel = seasonLabel,
            promptLine = promptLine,
            fetchedAtMillis = if (isOfflineFallback) nowMs else cachedAt.coerceAtLeast(nowMs),
            isOfflineClockFallback = isOfflineFallback
        )
    }

    fun containsPhysicalBodyHallucination(text: String): Boolean {
        return PHYSICAL_BODY_HALLUCINATION_REGEX.containsMatchIn(text)
    }

    private fun seasonForMonth(month: Month): String = when (month) {
        Month.MARCH, Month.APRIL, Month.MAY -> "Summer"
        Month.JUNE, Month.JULY, Month.AUGUST, Month.SEPTEMBER -> "Monsoon"
        Month.OCTOBER, Month.NOVEMBER -> "Autumn"
        Month.DECEMBER, Month.JANUARY, Month.FEBRUARY -> "Winter"
    }

    /**
     * Keyless Open-Meteo geocoding + current weather lookup (zero GPS, zero API key).
     */
    private fun fetchKeylessCityWeather(city: String): String? {
        val encoded = URLEncoder.encode(city.trim(), "UTF-8")
        val geoUrl = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=en&format=json"
        val geoJson = httpGetJson(geoUrl) ?: return null
        val first = geoJson.optJSONArray("results")?.optJSONObject(0) ?: return null
        val lat = first.optDouble("latitude", Double.NaN)
        val lon = first.optDouble("longitude", Double.NaN)
        if (lat.isNaN() || lon.isNaN()) return null

        val weatherUrl = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code&timezone=auto"
        val weatherJson = httpGetJson(weatherUrl) ?: return null
        val current = weatherJson.optJSONObject("current") ?: return null
        val temp = current.optDouble("temperature_2m", Double.NaN)
        val code = current.optInt("weather_code", -1)
        if (temp.isNaN()) return null
        val desc = describeWmoCode(code)
        return "${temp.toInt()}°C, $desc"
    }

    private fun httpGetJson(urlString: String): JSONObject? {
        val conn = (URL(urlString).openConnection() as? HttpURLConnection) ?: return null
        return try {
            conn.connectTimeout = 3500
            conn.readTimeout = 3500
            conn.requestMethod = "GET"
            if (conn.responseCode !in 200..299) return null
            val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            JSONObject(body)
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun describeWmoCode(code: Int): String = when (code) {
        0 -> "clear sky"
        1, 2, 3 -> "partly cloudy"
        45, 48 -> "misty fog"
        51, 53, 55, 61, 63, 65, 80, 81, 82 -> "rainy"
        71, 73, 75 -> "snowy"
        95, 96, 99 -> "stormy"
        else -> "mild"
    }

    fun clearForTesting(context: Context) {
        weatherFetcherForTesting = null
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }
}

// -----------------------------------------------------------------------------
// 8. Long-Term Anti-Fatigue Personality Calibration & Friendship Chapters
// -----------------------------------------------------------------------------

object AntiFatigueCalibrator {

    private val DEFAULT_STYLE_KEYS = listOf("warmth", "humor", "playful_roast", "conciseness")

    fun ensureDefaultWeights(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val existing = db.getAllPersonalityCalibrationWeights()
        if (existing.isNotEmpty()) return
        DEFAULT_STYLE_KEYS.forEach { key ->
            db.upsertPersonalityCalibrationWeight(
                PersonalityCalibrationWeightRecord(
                    styleKey = key,
                    engagementWeight = 1.0f,
                    updatedAtMillis = nowMs
                )
            )
        }
    }

    fun recordEngagementSignal(
        context: Context,
        styleKey: String,
        positiveEngagement: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): PersonalityCalibrationWeightRecord {
        ensureDefaultWeights(context, nowMs)
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val cleanKey = styleKey.trim().lowercase(Locale.ROOT).take(48)
        val existing = db.getAllPersonalityCalibrationWeights().firstOrNull { it.styleKey == cleanKey }
        val base = existing?.engagementWeight ?: 1.0f
        val delta = if (positiveEngagement) +0.08f else -0.10f
        val updated = PersonalityCalibrationWeightRecord(
            styleKey = cleanKey,
            engagementWeight = (base + delta).coerceIn(0.3f, 1.8f),
            updatedAtMillis = nowMs
        )
        db.upsertPersonalityCalibrationWeight(updated)
        return updated
    }

    fun runWeeklyCalibrationDrift(context: Context, nowMs: Long = System.currentTimeMillis()) {
        ensureDefaultWeights(context, nowMs)
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        db.getAllPersonalityCalibrationWeights().forEach { rec ->
            // Gentle regression toward 1.0 so personality stays fresh and never gets stuck extreme
            val drifted = rec.engagementWeight + (1.0f - rec.engagementWeight) * 0.12f
            db.upsertPersonalityCalibrationWeight(
                rec.copy(
                    engagementWeight = drifted.coerceIn(0.3f, 1.8f),
                    updatedAtMillis = nowMs
                )
            )
        }
    }
}

object FriendshipChaptersEngine {

    const val CHAPTER_INTERVAL_MS = 28L * 24L * 3600_000L // Monthly chapter
    const val EVICTED_ROLLUP_BATCH_SIZE = 12
    const val CHAPTER_RETRIEVAL_MAX_TOKENS = 280

    private val MULTILINGUAL_STOPWORDS = setOf(
        "the", "and", "for", "with", "this", "that", "from", "have", "what", "when", "where",
        "your", "about", "just", "like", "very", "mera", "meri", "mere", "karna", "kya", "hai",
        "hoon", "tha", "thi", "the", "aap", "aapka", "aapki", "aur", "nahi", "haan", "toh",
        "bhi", "mein", "main", "hum", "tum", "kuch", "bahut", "bhai", "ami", "amar", "apni",
        "apnar", "ache", "chilo", "hobe", "koro", "kore", "theke", "bhalo", "ektu", "eta", "ota"
    )

    fun synthesizeMonthlyChapterIfDue(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): FriendshipChapterRecord? {
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val existing = db.getAllFriendshipChapters(limit = 500)
        val latest = existing.firstOrNull()
        if (latest != null && (nowMs - latest.createdAtMillis) < CHAPTER_INTERVAL_MS) {
            return null
        }

        val bond = db.getCompanionBondState()
        val imprints = db.getAllEmotionalImprints(limit = 10)
        val lore = db.getAllLoreItems().take(5)
        if (imprints.isEmpty() && lore.isEmpty() && bond.bondScore <= CompanionBondStateRecord.DEFAULT_BOND_SCORE) {
            return null
        }

        val zdt = Instant.ofEpochMilli(nowMs).atZone(zoneId)
        val periodLabel = "${zdt.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} ${zdt.year}"
        val nextNum = (latest?.chapterNum ?: 0) + 1
        val highlight = imprints.firstOrNull()?.summary?.take(90)
            ?: lore.firstOrNull()?.summary?.take(90)
            ?: "steady daily conversations"

        val summary = "Chapter $nextNum ($periodLabel): Bond reached ${bond.rawStage.title} (${bond.bondScore}/100) with shared memories around $highlight."
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(summary)) return null

        val record = FriendshipChapterRecord(
            chapterNum = nextNum,
            periodLabel = periodLabel,
            evolutionSummary = summary.take(250),
            createdAtMillis = nowMs
        )
        db.upsertFriendshipChapter(record)
        return record
    }

    /**
     * Batched 1-Year Durable Timeline Rollup:
     * Rolls up evicted Live Voice & Text Chat turns from `durable_evicted_turns_queue`
     * every `EVICTED_ROLLUP_BATCH_SIZE` (12) turns or on session close.
     * Falls back cleanly to a deterministic extractive milestone summary when offline/503.
     * CRITICAL: Advances the rolled-up watermark ONLY AFTER SQLite commit succeeds.
     */
    @JvmOverloads
    fun rollupEvictedTurnsIfDue(
        context: Context,
        forceOnSessionClose: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        summarizer: ((List<UnifiedDialogueTurn>) -> String?)? = null
    ): FriendshipChapterRecord? {
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val pending: List<UnifiedDialogueTurn> = db.getPendingEvictedTurns(limit = 30)
        if (pending.isEmpty()) return null
        if (!forceOnSessionClose && pending.size < EVICTED_ROLLUP_BATCH_SIZE) return null

        val rawSummary = runCatching { summarizer?.invoke(pending) }.getOrNull()?.trim().orEmpty()
        val finalSummary = if (rawSummary.isNotEmpty() && !UnifiedMemoryRepository.containsBlockedPrivateSecret(rawSummary)) {
            rawSummary
        } else {
            buildExtractiveMilestoneSummary(pending)
        }
        if (finalSummary.isBlank() || UnifiedMemoryRepository.containsBlockedPrivateSecret(finalSummary)) {
            return null
        }

        val existing = db.getAllFriendshipChapters(limit = 500)
        val nextNum = (existing.firstOrNull()?.chapterNum ?: 0) + 1
        val zdt = Instant.ofEpochMilli(nowMs).atZone(zoneId)
        val periodLabel = "${zdt.dayOfMonth} ${zdt.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} ${zdt.year}"
        val record = FriendshipChapterRecord(
            chapterNum = nextNum,
            periodLabel = periodLabel,
            evolutionSummary = finalSummary.take(255),
            createdAtMillis = nowMs
        )

        // Commit Chapter FIRST; advance rolled-up watermark ONLY AFTER commit returns cleanly
        db.upsertFriendshipChapter(record)
        val rolledUpIds: List<String> = pending.map { turn: UnifiedDialogueTurn -> turn.turnId }
        db.markEvictedTurnsRolledUp(rolledUpIds)
        return record
    }

    internal fun buildExtractiveMilestoneSummary(turns: List<UnifiedDialogueTurn>): String {
        val userHighlights = turns
            .filter { it.role == UnifiedDialogueRole.USER && it.text.isNotBlank() }
            .map { it.text.trim().replace(Regex("\\s+"), " ") }
            .filter { !UnifiedMemoryRepository.containsBlockedPrivateSecret(it) && it.length >= 6 }
            .distinctBy { it.lowercase(Locale.ROOT) }
        val chosen = if (userHighlights.isNotEmpty()) {
            userHighlights.take(3).joinToString(" | ") { it.take(65) }
        } else {
            turns.filter { !UnifiedMemoryRepository.containsBlockedPrivateSecret(it.text) }
                .take(2)
                .joinToString(" | ") { it.text.trim().take(65) }
        }
        if (chosen.isBlank()) return ""
        val surfaces = turns.map { it.surface.wireValue }.distinct().joinToString("/")
        return "Talked via $surfaces (${turns.size} turns): $chosen"
    }

    /**
     * Multilingual Top-K Chapter Retrieval (Hinglish / Hindi / Bengali / English)
     * strictly capped to `<= maxTokens` (~280 tokens) with dynamic relative time anchors.
     */
    @JvmOverloads
    fun retrieveRelevantChaptersForPrompt(
        context: Context,
        query: String,
        nowMs: Long = System.currentTimeMillis(),
        maxResults: Int = 4,
        maxTokens: Int = CHAPTER_RETRIEVAL_MAX_TOKENS,
        language: AssistantLanguage = AssistantLanguage.HINGLISH
    ): List<String> {
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val chapters = db.getAllFriendshipChapters(limit = 500)
        if (chapters.isEmpty()) return emptyList()

        val queryTokens = tokenizeMultilingual(query)
        val scored = chapters.mapIndexed { idx, ch ->
            val chTokens = tokenizeMultilingual("${ch.periodLabel} ${ch.evolutionSummary}")
            val overlap = if (queryTokens.isEmpty()) 0 else queryTokens.count { it in chTokens }
            val ageDays = ((nowMs - ch.createdAtMillis).coerceAtLeast(0L) / 86_400_000.0)
            val recencyScore = 1.0 / (1.0 + ageDays / 14.0)
            val salienceBonus = if (ch.evolutionSummary.length >= 40) 0.25 else 0.0
            val totalScore = (overlap * 2.5) + recencyScore + salienceBonus - (idx * 0.001)
            ch to totalScore
        }.sortedByDescending { it.second }

        val out = mutableListOf<String>()
        var usedTokens = 0
        for ((ch, _) in scored) {
            if (out.size >= maxResults.coerceIn(1, 5)) break
            val anchor = formatRelativeTimeAnchor(ch.createdAtMillis, nowMs, language)
            val line = "- [$anchor] ${ch.evolutionSummary.trim().take(180)}"
            val est = (line.length + 3) / 4
            if (usedTokens + est > maxTokens && out.isNotEmpty()) break
            if (usedTokens + est <= maxTokens) {
                out.add(line)
                usedTokens += est
            }
        }
        return out
    }

    internal fun tokenizeMultilingual(text: String): Set<String> {
        if (text.isBlank()) return emptySet()
        return text.lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}\\p{M}]+"))
            .map { it.trim() }
            .filter { it.length >= 2 && it !in MULTILINGUAL_STOPWORDS }
            .toSet()
    }

    internal fun formatRelativeTimeAnchor(
        eventEpochMs: Long,
        nowMs: Long,
        language: AssistantLanguage
    ): String {
        val days = ((nowMs - eventEpochMs).coerceAtLeast(0L) / 86_400_000L)
        return when (language) {
            AssistantLanguage.HINGLISH -> when {
                days == 0L -> "aaj"
                days == 1L -> "kal"
                days < 7L -> "kuch din pehle"
                days < 28L -> "pichhle hafte"
                days < 60L -> "pichhle mahine"
                else -> "${(days / 30L).coerceAtLeast(2)} mahine pehle"
            }
            AssistantLanguage.BENGLISH -> when {
                days == 0L -> "aaj"
                days == 1L -> "kaal"
                days < 7L -> "koyekdin age"
                days < 28L -> "goto soptaho"
                days < 60L -> "goto maase"
                else -> "${(days / 30L).coerceAtLeast(2)} maas age"
            }
            AssistantLanguage.ENGLISH -> when {
                days == 0L -> "today"
                days == 1L -> "yesterday"
                days < 7L -> "a few days ago"
                days < 28L -> "earlier this month"
                days < 60L -> "last month"
                else -> "${(days / 30L).coerceAtLeast(2)} months ago"
            }
        }
    }

    fun buildChapterReflectionIfEligible(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        if (!DeepPatternReflectionEngine.canSurfaceInsightAt(context, nowMs)) return null
        val latest = JarvisAutonomousDatabase.getInstance(context.applicationContext)
            .getAllFriendshipChapters(limit = 1)
            .firstOrNull() ?: return null
        DeepPatternReflectionEngine.markReflectionSurfacedNow(context, nowMs)
        return latest.evolutionSummary
    }
}
