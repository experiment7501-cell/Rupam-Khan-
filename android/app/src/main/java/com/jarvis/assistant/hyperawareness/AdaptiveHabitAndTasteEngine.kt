package com.jarvis.assistant.hyperawareness

import android.content.Context
import androidx.annotation.Keep
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel
import com.jarvis.assistant.voice.GeminiLiveClient
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.ModelLane
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * JARVIS V7 Wave 6 — Layer 7: Self-Evolving Adaptive Habit & Living Taste Engine.
 *
 * Implements:
 * 1. Multilingual Talk-to-Ritual online background extraction & deduplication.
 * 2. Living Taste Graph with deterministic half-life decay (21d obsession / 90d core) & supersedes chain.
 * 3. Silent Pattern Observation (>= 3 clean sessions -> 1 friendly proposal, 14-day decline cooldown).
 * 4. Fast Skip & Stop Friction Learning (<= 15s -> -0.22 confidence penalty, auto-pause < 0.40).
 * 5. Single-Arbitrator Cross-Device Router (AUTO_SMART: PC vs Phone, zero double-play).
 * 6. Dual-Gate Shields, 4-Layer Privacy Firewall, and 100-token Zero-Creepiness budgeted notice.
 */
object AdaptiveHabitAndTasteEngine {

    private val JOKE_OR_HYPOTHETICAL_REGEX = Regex(
        "\\b(?:majak|mazak|joking|just kidding|hypothetical|suppose|what if|let's say|imagine if|kidding|prank|khel|kotha bolchhi)\\b",
        RegexOption.IGNORE_CASE
    )

    private val RITUAL_DIRECTIVE_REGEX = Regex(
        "(?:\\b(?:whenever|every\\s+time|every\\s+(?:morning|night|evening|day)|from\\s+now\\s+on|make\\s+(?:it|this)\\s+a\\s+(?:habit|routine|rule)|routine|habit|always\\s+.+\\bwhen\\b|whenever\\s+i\\s+(?:say|open|start|finish)|jab\\s+bhi|jabh\\s+bhi|har\\s+roz|har\\s+din|roz\\s+(?:subah|raat|shaam)|hamesha|meri\\s+(?:habit|aadat|routine)|mera\\s+routine|bolu\\s+toh|boloon\\s+toh|kar\\s+diya\\s+kar|jakhon|jokhon|jokhoni|protidin|shobshomoy|sob\\s+somoy|amar\\s+(?:habit|routine)|bolbo\\s+tokhon)\\b|(?:जब\\s*भी|हर\\s*रोज|हर\\s*दिन|हमेशा|मेरी\\s*आदत|मेरा\\s*रूटीन|कर\\s*दिया\\s*कर|बोल[ूंूँ]\\s*तो)|(?:যখনই?|সবসম[য়য]|প্রতিদিন|রোজ|আমার\\s*রুটিন|করে\\s*দিস)|\\bwhen\\b.+\\b(?:always|usually|open|start|turn|mute|play|dim)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val BANKING_OR_SECRET_KEYWORDS = listOf(
        "password", "otp", "pin", "cvv", "credit card", "bank account", "secret", "token", "auth"
    )

    // In-memory dwell tracker per trigger signature: signature -> firstObservedMs
    private val dwellTracker = ConcurrentHashMap<String, Long>()

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private const val DEFAULT_GEMINI_BASE_URL = "https://generativelanguage.googleapis.com"

    private val defaultExtractionHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .callTimeout(14, TimeUnit.SECONDS)
            .addInterceptor(com.jarvis.assistant.privacy.NetworkUrlPolicy.okHttpInterceptor())
            .build()
    }

    // Optional test hook for background LLM simulation in Robolectric
    @Volatile
    internal var backgroundExtractionMockHook: ((String) -> String?)? = null

    // -------------------------------------------------------------------------
    // 1. Talk-to-Ritual Extraction & Refinement (Multilingual: Hinglish/Banglish/English)
    // -------------------------------------------------------------------------

    suspend fun extractSpokenRitualOnline(
        context: Context,
        userText: String,
        apiKey: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): Layer7TalkExtractionResult {
        val clean = DirectedSpeechGate.stripControlTags(userText).trim()
        if (clean.length < 8) {
            return Layer7TalkExtractionResult(handled = false, rejectedReason = "TOO_SHORT")
        }

        // 1. Privacy Firewall
        val firewall = VisualCoPresenceEngine.evaluatePrivacyFirewall(
            foregroundPackage = null,
            isFlagSecureWindow = false,
            visibleScreenHint = clean
        )
        if (!firewall.allowed) {
            return Layer7TalkExtractionResult(handled = false, rejectedReason = "PRIVACY_FIREWALL_BLOCKED")
        }
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(clean)) {
            return Layer7TalkExtractionResult(handled = false, rejectedReason = "PRIVATE_SECRET_BLOCKED")
        }
        val lowerClean = clean.lowercase(Locale.ROOT)
        if (BANKING_OR_SECRET_KEYWORDS.any { lowerClean.contains(it) }) {
            return Layer7TalkExtractionResult(handled = false, rejectedReason = "SENSITIVE_KEYWORD_BLOCKED")
        }

        // 2. Deterministic Joke / Hypothetical Filter
        if (JOKE_OR_HYPOTHETICAL_REGEX.containsMatchIn(clean)) {
            return Layer7TalkExtractionResult(handled = false, rejectedReason = "JOKE_OR_HYPOTHETICAL_REJECTED")
        }

        // 3. Directive / Routine intent detection
        if (!RITUAL_DIRECTIVE_REGEX.containsMatchIn(clean)) {
            return Layer7TalkExtractionResult(handled = false, rejectedReason = "NO_RITUAL_INTENT")
        }

        val appCtx = context.applicationContext
        val db = JarvisAutonomousDatabase.getInstance(appCtx)

        // 4. Local-only deterministic extraction (mock hook preserved for unit tests; zero remote quota burn)
        val extractedJson = backgroundExtractionMockHook?.invoke(clean)
            ?: parseRitualDirectlyOrFallback(clean)

        val parsed = parseRitualJson(extractedJson, clean)
            ?: return Layer7TalkExtractionResult(handled = false, rejectedReason = "PARSE_FAILED")

        // 5. Deduplication & signature normalization
        val existing = db.getLearnedRitualByTriggerSignature(parsed.triggerSignature)
        val updatedExisting = existing != null

        val finalRecord = if (existing != null) {
            existing.copy(
                phrase = parsed.phrase.ifBlank { existing.phrase },
                actionPayload = parsed.actionPayload.ifBlank { existing.actionPayload },
                triggerContext = parsed.triggerContext.ifBlank { existing.triggerContext },
                targetPlatform = parsed.targetPlatform,
                status = RitualStatus.ACTIVE,
                confidence = Layer7Thresholds.TALK_RITUAL_DEFAULT_CONFIDENCE,
                updatedAtMs = nowMs
            )
        } else {
            parsed.copy(
                status = RitualStatus.ACTIVE,
                confidence = Layer7Thresholds.TALK_RITUAL_DEFAULT_CONFIDENCE,
                updatedAtMs = nowMs,
                createdAtMs = nowMs
            )
        }

        db.upsertLearnedRitual(finalRecord)

        val rawNotice = if (updatedExisting) {
            "Updated your routine: whenever you say ${finalRecord.phrase}, I will ${finalRecord.actionPayload}."
        } else {
            "Noted. Whenever you say ${finalRecord.phrase}, I will ${finalRecord.actionPayload}."
        }
        val sanitizedNotice = ZeroCreepinessSanitizer.sanitize(rawNotice, fallbackIfUnsafe = "Routine updated.")

        return Layer7TalkExtractionResult(
            handled = true,
            createdOrUpdatedRitual = finalRecord,
            updatedExisting = updatedExisting,
            spokenNotice = sanitizedNotice
        )
    }

    private fun parseRitualDirectlyOrFallback(text: String): String {
        val lower = text.lowercase(Locale.ROOT)
        val target = when {
            lower.contains("pc") || lower.contains("laptop") || lower.contains("computer") -> "PC"
            lower.contains("phone") || lower.contains("mobile") -> "ANDROID"
            else -> "AUTO_SMART"
        }

        var triggerPhrase = ""
        var action = ""

        val wheneverMatch = Regex(
            "(?:whenever|when|every\\s+time|jab\\s+bhi|jabh\\s+bhi|har\\s+roz|roz|hamesha|jakhon|jokhon|jokhoni|protidin|जब\\s*भी|हमेशा|हर\\s*रोज|যখনই?|প্রতিদিন)\\s+(?:(?:main|mein|i|ami)\\s+)?(?:say|bolu|boloon|bolbo|bolechi|बोल[ूंूँ]|বলি)?\\s*[\"']?([^,\"'–—]+)[\"']?\\s*(?:,|then|toh|to|tahole|tokhon|tarpor|तो|তাহলে)\\s*(.+)",
            RegexOption.IGNORE_CASE
        ).find(text)

        if (wheneverMatch != null) {
            triggerPhrase = wheneverMatch.groupValues[1].trim()
            action = wheneverMatch.groupValues[2].trim()
        } else {
            triggerPhrase = text.take(40).trim()
            action = text.takeLast(48).trim()
        }

        val normSig = normalizeSignature(triggerPhrase)
        val json = JSONObject().apply {
            put("triggerSignature", normSig)
            put("phrase", triggerPhrase)
            put("actionPayload", action)
            put("triggerContext", text)
            put("targetPlatform", target)
        }
        return json.toString()
    }

    private suspend fun extractRitualViaBackgroundGemini(
        appCtx: Context,
        cleanText: String,
        rawApiKey: String
    ): String? = withContext(Dispatchers.IO) {
        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(rawApiKey)
        if (!JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) return@withContext null

        val initialModels = runCatching {
            GeminiModelResolver.resolveBackgroundModels(appCtx, cleanKey)
        }.getOrDefault(emptyList())
        if (initialModels.isEmpty()) return@withContext null

        JarvisPipelineDiagnostics.recordLayer7OnlineExtractionCall()

        val extractionPrompt = """
            Extract a structured user automation/ritual from this spoken/typed sentence.
            Return ONLY valid JSON with these exact keys:
            {
              "triggerSignature": "snake_case_identifier",
              "phrase": "trigger phrase user will say",
              "actionPayload": "concise action to execute",
              "triggerContext": "brief context",
              "targetPlatform": "PC" | "ANDROID" | "AUTO_SMART"
            }
            User sentence: $cleanText
        """.trimIndent()

        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().put(JSONObject().put("text", extractionPrompt)))
                    }
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", 0.2)
                    put("maxOutputTokens", 220)
                    put("responseMimeType", "application/json")
                }
            )
        }

        val queue = ArrayDeque(initialModels)
        val attempted = HashSet<String>()
        var refreshedAfter404 = false
        val client = GeminiModelResolver.httpClientOverrideForTesting ?: defaultExtractionHttpClient
        val base = (GeminiModelResolver.baseUrlOverrideForTesting ?: DEFAULT_GEMINI_BASE_URL).trimEnd('/')

        while (queue.isNotEmpty()) {
            val cleanModel = queue.removeFirst().removePrefix("models/").trim()
            if (cleanModel.isEmpty() || !attempted.add(cleanModel)) continue
            val req = Request.Builder()
                .url("$base/v1beta/models/$cleanModel:generateContent")
                .header("x-goog-api-key", cleanKey)
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()

            var hitNotFound404 = false
            val jsonCandidate = try {
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        GeminiModelResolver.recordModelFailure(
                            lane = ModelLane.BACKGROUND,
                            modelId = cleanModel,
                            httpOrWsCode = resp.code,
                            detail = "Layer7 extraction HTTP ${resp.code}"
                        )
                        if (resp.code == 404) hitNotFound404 = true
                        if (resp.code == 401) return@withContext null
                        null
                    } else {
                        GeminiModelResolver.recordModelSuccess(ModelLane.BACKGROUND, cleanModel)
                        val parts = runCatching {
                            JSONObject(body).optJSONArray("candidates")
                                ?.optJSONObject(0)
                                ?.optJSONObject("content")
                                ?.optJSONArray("parts")
                        }.getOrNull()
                        val rawOut = parts?.let { arr ->
                            buildString {
                                for (i in 0 until arr.length()) {
                                    val t = arr.optJSONObject(i)?.optString("text").orEmpty()
                                    if (t.isNotBlank()) {
                                        if (isNotEmpty()) append('\n')
                                        append(t)
                                    }
                                }
                            }.trim()
                        }.orEmpty()
                        val cleanedJson = rawOut
                            .removePrefix("```json")
                            .removePrefix("```")
                            .removeSuffix("```")
                            .trim()
                        val obj = runCatching { JSONObject(cleanedJson) }.getOrNull()
                        if (obj != null &&
                            obj.optString("phrase", "").isNotBlank() &&
                            obj.optString("actionPayload", "").isNotBlank()
                        ) {
                            obj.toString()
                        } else {
                            null
                        }
                    }
                }
            } catch (ex: Exception) {
                JarvisPipelineDiagnostics.recordError(
                    component = "Layer7Extraction",
                    message = ex.message ?: "Layer 7 HTTP extraction error",
                    throwable = ex
                )
                null
            }

            if (jsonCandidate != null) return@withContext jsonCandidate
            if (hitNotFound404 && !refreshedAfter404) {
                refreshedAfter404 = true
                runCatching {
                    GeminiModelResolver.refreshBackgroundModelsAfter404(appCtx, cleanKey, cleanModel)
                        .forEach { if (it.removePrefix("models/") !in attempted) queue.addLast(it) }
                }
            }
        }
        null
    }

    private fun parseRitualJson(jsonStr: String, fallbackText: String): LearnedRitualRecord? {
        return try {
            val obj = JSONObject(jsonStr)
            val phrase = obj.optString("phrase", "").trim().ifBlank { fallbackText.take(30) }
            val action = obj.optString("actionPayload", "").trim().ifBlank { fallbackText.takeLast(40) }
            val sig = obj.optString("triggerSignature", "").trim().ifBlank { normalizeSignature(phrase) }
            val target = RitualTargetPlatform.fromWire(obj.optString("targetPlatform", "AUTO_SMART"))

            LearnedRitualRecord(
                ritualId = "rit_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                triggerType = "CONTEXT",
                triggerSignature = sig,
                triggerContext = obj.optString("triggerContext", fallbackText),
                phrase = phrase,
                actionPayload = action,
                targetPlatform = target,
                status = RitualStatus.ACTIVE,
                confidence = Layer7Thresholds.TALK_RITUAL_DEFAULT_CONFIDENCE
            )
        } catch (_: Exception) {
            null
        }
    }

    fun normalizeSignature(phrase: String): String {
        return phrase.trim().lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(64)
            .ifBlank { "custom_routine" }
    }

    // -------------------------------------------------------------------------
    // 2. Living Taste Graph (21d obsession / 90d core half-life & supersedes chain)
    // -------------------------------------------------------------------------

    fun recordTastePreference(
        context: Context,
        category: String,
        itemLabel: String,
        contextTag: String = "general",
        isCoreFavorite: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): LivingTasteRecord {
        val appCtx = context.applicationContext
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        val cleanCat = category.trim().lowercase(Locale.ROOT).ifBlank { "general" }
        val cleanContext = contextTag.trim().lowercase(Locale.ROOT).ifBlank { "general" }
        val cleanLabel = itemLabel.trim().take(120)

        // Find existing taste in same (category, contextTag)
        val existingList = db.getLivingTasteEntries(category = cleanCat, contextTag = cleanContext, limit = 20)
        val matchingExact = existingList.firstOrNull { it.itemLabel.equals(cleanLabel, ignoreCase = true) }

        val record = if (matchingExact != null) {
            // Reinforce weight and update lastReinforcedMs
            matchingExact.copy(
                initialWeight = (matchingExact.initialWeight + 0.5f).coerceAtMost(5.0f),
                lastReinforcedMs = nowMs,
                coreFavorite = isCoreFavorite || matchingExact.coreFavorite
            )
        } else {
            // New favorite in same context: chain supersedesId from previous active favorite
            val previousActive = existingList.firstOrNull { it.supersedesId.isEmpty() }
            val newId = "taste_${UUID.randomUUID().toString().replace("-", "").take(12)}"
            LivingTasteRecord(
                tasteId = newId,
                category = cleanCat,
                contextTag = cleanContext,
                itemLabel = cleanLabel,
                supersedesId = previousActive?.tasteId ?: "",
                coreFavorite = isCoreFavorite,
                halfLifeDays = if (isCoreFavorite) {
                    Layer7Thresholds.CORE_FAVORITE_HALF_LIFE_DAYS
                } else {
                    Layer7Thresholds.DEFAULT_TASTE_HALF_LIFE_DAYS
                },
                initialWeight = 1.0f,
                lastReinforcedMs = nowMs,
                createdAtMs = nowMs
            )
        }

        db.upsertLivingTaste(record)
        return record
    }

    fun getActiveFavorites(
        context: Context,
        category: String? = null,
        contextTag: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        minWeight: Float = Layer7Thresholds.MIN_RELEVANT_TASTE_WEIGHT
    ): List<LivingTasteRecord> {
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        return db.getLivingTasteEntries(category = category, contextTag = contextTag, limit = 60)
            .filter { it.supersedesId.isEmpty() && it.decayedWeightAt(nowMs) >= minWeight }
            .sortedByDescending { it.decayedWeightAt(nowMs) }
    }

    fun getOldClassics(
        context: Context,
        category: String? = null,
        contextTag: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): List<LivingTasteRecord> {
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        return db.getLivingTasteEntries(category = category, contextTag = contextTag, limit = 60)
            .filter { it.supersedesId.isNotEmpty() || it.decayedWeightAt(nowMs) < Layer7Thresholds.MIN_RELEVANT_TASTE_WEIGHT }
            .sortedByDescending { it.lastReinforcedMs }
    }

    // -------------------------------------------------------------------------
    // 3. Silent Pattern Observation (>= 3 clean sessions -> 1 proposal, 14d decline cooldown)
    // -------------------------------------------------------------------------

    fun observeCandidatePattern(
        context: Context,
        patternSignature: String,
        category: String,
        summary: String,
        nowMs: Long = System.currentTimeMillis()
    ): PatternObservationRecord? {
        val clean = summary.trim()
        val firewall = VisualCoPresenceEngine.evaluatePrivacyFirewall(
            foregroundPackage = null,
            isFlagSecureWindow = false,
            visibleScreenHint = clean
        )
        if (!firewall.allowed || UnifiedMemoryRepository.containsBlockedPrivateSecret(clean)) {
            return null
        }
        val lower = clean.lowercase(Locale.ROOT)
        if (BANKING_OR_SECRET_KEYWORDS.any { lower.contains(it) }) {
            return null
        }

        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        return db.recordPatternObservation(
            patternSignature = patternSignature,
            category = category,
            summary = clean,
            nowMs = nowMs
        )
    }

    fun evaluatePatternProposal(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        shieldContext: Layer7ShieldContext = Layer7ShieldContext()
    ): Layer7ProposalDecision {
        val shieldBlocked = evaluateSafetyShields(shieldContext)
        if (shieldBlocked != null) {
            return Layer7ProposalDecision(shouldPropose = false, blockedReason = shieldBlocked)
        }

        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val eligible = db.getEligiblePatternProposals(
            minSessions = Layer7Thresholds.PATTERN_PROPOSAL_MIN_SESSIONS,
            nowMs = nowMs,
            limit = 1
        )
        val candidate = eligible.firstOrNull()
            ?: return Layer7ProposalDecision(shouldPropose = false, blockedReason = "NO_ELIGIBLE_PATTERNS")

        val rawProposal = "Noticed you often ${candidate.summary.lowercase(Locale.ROOT)} around this time—want me to set that up automatically next time?"
        val sanitizedProposal = ZeroCreepinessSanitizer.sanitize(rawProposal, fallbackIfUnsafe = "")
        if (sanitizedProposal.isBlank()) {
            return Layer7ProposalDecision(shouldPropose = false, blockedReason = "SANITIZER_BLOCKED")
        }

        db.markPatternProposalStatus(candidate.patternId, PatternObservationStatus.PROPOSED)
        return Layer7ProposalDecision(
            shouldPropose = true,
            pattern = candidate,
            spokenProposal = sanitizedProposal
        )
    }

    fun handlePatternProposalResponse(
        context: Context,
        patternId: String,
        accepted: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val record = db.getAllPatternObservations().firstOrNull { it.patternId == patternId }
            ?: return false

        return if (accepted) {
            db.markPatternProposalStatus(patternId, PatternObservationStatus.ACCEPTED)
            // Create active ritual
            val ritual = LearnedRitualRecord(
                ritualId = "rit_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                triggerType = "OBSERVED_PATTERN",
                triggerSignature = record.patternSignature,
                triggerContext = record.summary,
                phrase = record.summary,
                actionPayload = record.summary,
                targetPlatform = RitualTargetPlatform.AUTO_SMART,
                status = RitualStatus.ACTIVE,
                confidence = Layer7Thresholds.TALK_RITUAL_DEFAULT_CONFIDENCE,
                createdAtMs = nowMs,
                updatedAtMs = nowMs
            )
            db.upsertLearnedRitual(ritual)
            true
        } else {
            // Decline -> strict 14-day decline cooldown
            val cooldownUntil = nowMs + Layer7Thresholds.PATTERN_DECLINE_COOLDOWN_MS
            db.markPatternProposalStatus(patternId, PatternObservationStatus.DECLINED, cooldownUntil)
            true
        }
    }

    // -------------------------------------------------------------------------
    // 4. Fast Skip & Stop Friction Learning (<= 15s -> -0.22 confidence, auto-pause < 0.40)
    // -------------------------------------------------------------------------

    fun recordRitualSkipOrStop(
        context: Context,
        ritualId: String,
        playbackDurationMs: Long,
        exceptionTag: String = "USER_SKIPPED_EARLY",
        nowMs: Long = System.currentTimeMillis()
    ): Layer7SkipFeedbackResult {
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val ritual = db.getLearnedRitualById(ritualId)
            ?: return Layer7SkipFeedbackResult(null, false, false, 0f)

        if (playbackDurationMs <= Layer7Thresholds.FAST_SKIP_THRESHOLD_MS) {
            val newConfidence = (ritual.confidence - Layer7Thresholds.SKIP_CONFIDENCE_PENALTY).coerceAtLeast(0f)
            val shouldAutoPause = newConfidence < Layer7Thresholds.AUTO_PAUSE_CONFIDENCE_THRESHOLD
            val newStatus = if (shouldAutoPause) RitualStatus.PAUSED else ritual.status
            val currentExceptions = if (ritual.exceptionTags.isBlank()) {
                exceptionTag
            } else {
                "${ritual.exceptionTags},$exceptionTag"
            }

            val updated = db.updateRitualStatusAndConfidence(
                ritualId = ritualId,
                status = newStatus,
                confidence = newConfidence,
                exceptionTags = currentExceptions,
                incrementSkips = true,
                nowMs = nowMs
            )
            return Layer7SkipFeedbackResult(
                updatedRitual = updated,
                penaltyApplied = true,
                autoPaused = shouldAutoPause,
                confidenceAfter = newConfidence
            )
        }

        return Layer7SkipFeedbackResult(
            updatedRitual = ritual,
            penaltyApplied = false,
            autoPaused = false,
            confidenceAfter = ritual.confidence
        )
    }

    // -------------------------------------------------------------------------
    // 5. Dual-Gate Shields & Dwell Filter
    // -------------------------------------------------------------------------

    fun evaluateDwellTrigger(dwellElapsedMs: Long): Boolean {
        return dwellElapsedMs in Layer7Thresholds.MIN_DWELL_MS..Layer7Thresholds.MAX_DWELL_MS
    }

    fun updateDwellObservation(triggerSignature: String, nowMs: Long): Long {
        if (dwellTracker.size > 200) {
            val cutoff = nowMs - (Layer7Thresholds.MAX_DWELL_MS * 2L).coerceAtLeast(60_000L)
            dwellTracker.entries.removeIf { it.value < cutoff }
            if (dwellTracker.size > 200) {
                dwellTracker.keys.firstOrNull()?.let { dwellTracker.remove(it) }
            }
        }
        val firstObserved = dwellTracker.computeIfAbsent(triggerSignature) { nowMs }
        return nowMs - firstObserved
    }

    fun clearDwellObservation(triggerSignature: String) {
        dwellTracker.remove(triggerSignature)
    }

    fun evaluateSafetyShields(context: Layer7ShieldContext): String? {
        if (context.callActive || context.inPhoneCall) return "CALL_ACTIVE"
        if (context.phoneAudioBusy || context.mediaPlaying) return "PHONE_AUDIO_BUSY"
        if (context.quietHoursActive) return "QUIET_HOURS_ACTIVE"
        if (context.silentHoldActive) return "SILENT_HOLD_ACTIVE"
        if (context.wingmanShieldActive) return "WINGMAN_SHIELD_ACTIVE"
        if (context.sadnessLockActive) return "SADNESS_EMPATHY_LOCK_ACTIVE"
        if (context.hurtScore > Layer6Thresholds.LAYER6_HURT_THRESHOLD) return "HURT_SCORE_ELEVATED"
        if (context.acousticStress >= Layer6Thresholds.LAYER6_ACOUSTIC_STRESS_THRESHOLD) return "ACOUSTIC_STRESS_ELEVATED"
        return null
    }

    // -------------------------------------------------------------------------
    // 6. Single-Arbitrator Cross-Device Router (AUTO_SMART: PC vs Phone, 0 Double-Play)
    // -------------------------------------------------------------------------

    fun evaluateRitualTrigger(
        context: Context,
        triggerSignature: String,
        isVerbalExplicit: Boolean,
        dwellElapsedMs: Long = 0L,
        shieldContext: Layer7ShieldContext = Layer7ShieldContext(),
        nowMs: Long = System.currentTimeMillis()
    ): Layer7ArbitrationDecision {
        val shieldReason = evaluateSafetyShields(shieldContext)
        if (shieldReason != null) {
            return Layer7ArbitrationDecision(
                shouldTrigger = false,
                blockedReason = shieldReason
            )
        }

        // Dwell gate: explicit verbal command bypasses dwell, autonomous background requires 45..60s
        if (!isVerbalExplicit && !evaluateDwellTrigger(dwellElapsedMs)) {
            return Layer7ArbitrationDecision(
                shouldTrigger = false,
                blockedReason = "DWELL_TIME_INSUFFICIENT"
            )
        }

        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val ritual = db.getLearnedRitualByTriggerSignature(triggerSignature)
            ?: return Layer7ArbitrationDecision(
                shouldTrigger = false,
                blockedReason = "RITUAL_NOT_FOUND"
            )

        if (ritual.status != RitualStatus.ACTIVE) {
            return Layer7ArbitrationDecision(
                shouldTrigger = false,
                blockedReason = "RITUAL_NOT_ACTIVE:${ritual.status.wireValue}"
            )
        }

        // 15-minute per-ritual cooldown
        if (nowMs < ritual.cooldownUntilMs) {
            return Layer7ArbitrationDecision(
                shouldTrigger = false,
                blockedReason = "COOLDOWN_ACTIVE"
            )
        }

        // Single-arbitrator device selection (Zero Double-Play)
        val target = when (ritual.targetPlatform) {
            RitualTargetPlatform.PC -> Layer7ExecutionTarget.PC_ONLY
            RitualTargetPlatform.ANDROID -> Layer7ExecutionTarget.ANDROID_ONLY
            RitualTargetPlatform.AUTO_SMART -> {
                // Route to PC ONLY when PC is connected, unlocked, active within 90s, and NOT audio-busy
                if (shieldContext.pcConnected &&
                    shieldContext.pcUnlocked &&
                    shieldContext.pcIdleSeconds < Layer7Thresholds.PC_IDLE_ARBITRATION_MAX_SEC &&
                    !shieldContext.pcAudioBusy
                ) {
                    Layer7ExecutionTarget.PC_ONLY
                } else {
                    Layer7ExecutionTarget.ANDROID_ONLY
                }
            }
        }

        // User-confirmed preference: Brief natural spoken notice right before running
        val rawNotice = "Starting your ${ritual.phrase} routine now."
        val sanitizedNotice = ZeroCreepinessSanitizer.sanitize(rawNotice, fallbackIfUnsafe = "Starting routine.")

        return Layer7ArbitrationDecision(
            shouldTrigger = true,
            target = target,
            ritual = ritual,
            spokenNotice = sanitizedNotice,
            executedActionPayload = ritual.actionPayload
        )
    }

    /**
     * Executes the ritual action after arbitration approval, updates cooldown and stats.
     */
    fun markRitualExecuted(
        context: Context,
        ritualId: String,
        nowMs: Long = System.currentTimeMillis()
    ): LearnedRitualRecord? {
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val ritual = db.getLearnedRitualById(ritualId) ?: return null
        val cooldownUntil = nowMs + Layer7Thresholds.RITUAL_EXECUTION_COOLDOWN_MS
        return db.updateRitualStatusAndConfidence(
            ritualId = ritualId,
            status = ritual.status,
            confidence = ritual.confidence,
            cooldownUntilMs = cooldownUntil,
            lastTriggeredAtMs = nowMs,
            incrementExecutions = true,
            nowMs = nowMs
        )
    }

    fun buildWave6ContextCandidates(
        context: Context,
        shieldContext: Layer7ShieldContext,
        nowMs: Long = System.currentTimeMillis()
    ): List<ContextBudgetCandidate> {
        if (evaluateSafetyShields(shieldContext) != null) {
            return emptyList()
        }

        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val tastes = db.getLivingTasteEntries(limit = 3)
            .filter { it.decayedWeightAt(nowMs) >= 0.65f && it.supersedesId.isNullOrEmpty() }
        if (tastes.isEmpty()) return emptyList()

        val topTaste = tastes.first()
        val rawHint = "[LIVING_TASTE] User currently vibing with ${topTaste.category.lowercase(Locale.ROOT)}: ${topTaste.itemLabel}."
        val sanitized = ZeroCreepinessSanitizer.sanitize(rawHint, fallbackIfUnsafe = "")
        if (sanitized.isBlank()) return emptyList()

        return listOf(
            ContextBudgetCandidate(
                id = "layer7_living_taste",
                priority = ContextBudgetOrchestrator.PRIORITY_LAYER7_HABIT_TASTE,
                text = sanitized
            )
        )
    }

    fun resetToDay0(context: Context) {
        dwellTracker.clear()
        backgroundExtractionMockHook = null
    }

    fun clearForTesting() {
        dwellTracker.clear()
        backgroundExtractionMockHook = null
    }
}
