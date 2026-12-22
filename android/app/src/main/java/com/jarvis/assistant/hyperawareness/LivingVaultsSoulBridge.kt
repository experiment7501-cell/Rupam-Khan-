package com.jarvis.assistant.hyperawareness

import android.content.Context
import androidx.annotation.Keep
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.data.AssistantLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

@Keep
data class OpinionEvolutionDelta(
    val topicKey: String,
    val previousStance: String,
    val evolvedStance: String,
    val reason: String,
    val convictionAfter: Int,
    val timestampMs: Long
)

@Keep
data class VaultsSoulInjection(
    val opinionDirective: String = "",
    val evoDirective: String = "",
    val parkedDirective: String = "",
    val chapterDirective: String = "",
    val wingmanMasked: Boolean = false
)

/**
 * JARVIS V6 — Living Vaults Soul Bridge (`Opinions` / `Evo` / `Parked` / `Chapters` / `Ring`).
 *
 * Connects all 5 existing Living Vaults seamlessly into:
 * - Warm candid pushback (Confirmed User Preference #2: warm candid friend with honest reasoning,
 *   bounded by `roastTolerance` and mood — never a blind yes-man, never hostile).
 * - `Evo` stance evolution ledger (`previousStance -> evolvedStance`, reason, timestamp), persisted
 *   durably in encrypted SQLite v23 (`opinion_evolution_deltas`) across process restarts.
 * - `Parked` contextual resurfacing with TTL and non-interruption during urgent commands.
 * - `Chapters` & `Ring` continuity with `AntiRepetitionLedger` and `UnifiedTimelineRepository`.
 * - Wingman Privacy Shield masking (masks sharp opinions, private parked threads, and hurt state
 *   when guests/strangers are present).
 * - Android <-> PC One-Soul JSON delta serialization + canonical snapshot restoration + Fresh-Start wipe.
 */
object LivingVaultsSoulBridge {

    private const val MAX_EVO_HISTORY = 30
    private const val PARKED_DEFAULT_TTL_MS = 14L * 24L * 3600_000L // 14 days
    private const val EVO_TOPIC_COOLDOWN_MS = 60L * 60_000L // 1 hour per topic

    private val lock = Any()
    private val evolutionDeltas = mutableListOf<OpinionEvolutionDelta>()

    @Volatile
    private var deltasHydratedFromDb = false

    private val _evoHistoryFlow = MutableStateFlow<List<OpinionEvolutionDelta>>(emptyList())
    val evoHistoryFlow: StateFlow<List<OpinionEvolutionDelta>> = _evoHistoryFlow.asStateFlow()

    private val FLAWED_PLAN_PUSHBACK_REGEX = Regex(
        "\\b(?:skip\\s+sleep|all[- ]nighter|no\\s+backup|push\\s+straight\\s+to\\s+prod|force\\s+push|delete\\s+all\\s+tests|ignore\\s+security|hardcode\\s+password|quit\\s+everything\\s+today|spend\\s+all\\s+savings|bet\\s+everything)\\b",
        RegexOption.IGNORE_CASE
    )

    private val URGENT_OR_EXECUTION_REGEX = Regex(
        "\\b(?:emergency|urgent|ambulance|hospital|call\\s+now|run\\s+now|open\\s+|kill\\s+|restart\\s+|lock\\s+pc|abort|stop\\s+now)\\b",
        RegexOption.IGNORE_CASE
    )

    private val PERSUASION_OR_RECONSIDER_REGEX = Regex(
        "\\b(?:actually|not\\s+really|change\\s+your\\s+mind|consider|instead|better\\s+than|overrated|underrated|disagree|agree\\s+to|because|kyunki|lekin|par\\s+yaar|nahi\\s+yaar|sahi\\s+mein|soch\\s+ke\\s+dekh|kintu|karon|asole|amar\\s+mone\\s+hoy)\\b",
        RegexOption.IGNORE_CASE
    )

    private fun ensureHydratedFromDbLocked(context: Context) {
        if (deltasHydratedFromDb) return
        val dbRows = runCatching {
            JarvisAutonomousDatabase.getInstance(context.applicationContext)
                .getOpinionEvolutionDeltas(limit = MAX_EVO_HISTORY)
        }.getOrDefault(emptyList())
        if (dbRows.isNotEmpty() && evolutionDeltas.isEmpty()) {
            evolutionDeltas.addAll(dbRows.take(MAX_EVO_HISTORY))
            _evoHistoryFlow.value = evolutionDeltas.toList()
        }
        deltasHydratedFromDb = true
    }

    /**
     * Records a genuine stance evolution (`previousStance -> evolvedStance`) when the user's
     * reasoning persuades JARVIS to revise an existing `Opinions` Vault entry, persisting both
     * the updated opinion and the `Evo` ledger delta to encrypted SQLite v23.
     */
    fun evolveOpinion(
        context: Context,
        topicKey: String,
        newStance: String,
        reason: String,
        newConviction0To100: Int = 70,
        nowMs: Long = System.currentTimeMillis()
    ): OpinionEvolutionDelta? = synchronized(lock) {
        ensureHydratedFromDbLocked(context)
        val cleanKey = topicKey.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), "_").take(64)
        val cleanStance = DirectedSpeechGate.stripControlTags(newStance).trim().take(200)
        val cleanReason = DirectedSpeechGate.stripControlTags(reason).trim().take(160)
        if (cleanKey.isEmpty() || cleanStance.length < 8) return null
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(cleanStance) ||
            UnifiedMemoryRepository.containsBlockedPrivateSecret(cleanReason)
        ) {
            return null
        }

        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val existing = db.getAllCompanionOpinions(limit = 40)
            .firstOrNull { it.topicKey.equals(cleanKey, ignoreCase = true) }
        val prevStance = existing?.stanceSummary ?: "Initial neutral stance"
        val scaledConviction = ((newConviction0To100.coerceIn(10, 100) + 5) / 10).coerceIn(1, 10)

        db.upsertCompanionOpinion(
            CompanionOpinionRecord(
                topicKey = cleanKey,
                stanceSummary = cleanStance,
                convictionScore = scaledConviction,
                lastDebatedAtMillis = nowMs
            )
        )

        val delta = OpinionEvolutionDelta(
            topicKey = cleanKey,
            previousStance = prevStance,
            evolvedStance = cleanStance,
            reason = cleanReason.ifBlank { "Updated after thoughtful conversation" },
            convictionAfter = newConviction0To100.coerceIn(0, 100),
            timestampMs = nowMs
        )
        db.insertOpinionEvolutionDelta(delta)
        evolutionDeltas.add(0, delta)
        while (evolutionDeltas.size > MAX_EVO_HISTORY) {
            evolutionDeltas.removeAt(evolutionDeltas.lastIndex)
        }
        _evoHistoryFlow.value = evolutionDeltas.toList()
        delta
    }

    /**
     * Live Voice & Text Chat post-turn hook: evaluates whether a subjective exchange shifted or
     * deepened JARVIS's stance on a resonated `Opinions` topic and persists an `Evo` delta cleanly.
     */
    fun evaluateAndRecordStanceEvolutionIfTriggered(
        context: Context,
        userText: String,
        assistantReply: String,
        nowMs: Long = System.currentTimeMillis()
    ): OpinionEvolutionDelta? {
        val cleanUser = DirectedSpeechGate.stripControlTags(userText).trim()
        val cleanReply = DirectedSpeechGate.stripControlTags(assistantReply).trim()
        if (cleanUser.length < 16 || cleanReply.length < 16) return null
        if (URGENT_OR_EXECUTION_REGEX.containsMatchIn(cleanUser)) return null
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(cleanUser) ||
            UnifiedMemoryRepository.containsBlockedPrivateSecret(cleanReply)
        ) {
            return null
        }
        if (!PERSUASION_OR_RECONSIDER_REGEX.containsMatchIn(cleanUser)) return null

        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val opinions = runCatching { db.getAllCompanionOpinions(limit = 24) }.getOrDefault(emptyList())
        if (opinions.isEmpty()) return null

        val lowerUser = cleanUser.lowercase(Locale.ROOT)
        val userTokens = lowerUser.split(Regex("[^a-z0-9]+")).filter { it.length >= 4 }.toSet()
        if (userTokens.isEmpty()) return null

        val resonated = opinions.firstOrNull { op ->
            val keyWords = op.topicKey.split('_').filter { it.length >= 4 }
            val stanceWords = op.stanceSummary.lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+")).filter { it.length >= 4 }
            keyWords.any { it in userTokens } || stanceWords.count { it in userTokens } >= 2
        } ?: return null

        if ((nowMs - resonated.lastDebatedAtMillis) in 0L until EVO_TOPIC_COOLDOWN_MS) {
            return null
        }

        val firstSentence = cleanReply
            .split(Regex("(?<=[.!?।])\\s+"))
            .firstOrNull { it.trim().length >= 16 }
            ?.trim()
            ?.take(180)
            ?: return null
        if (firstSentence.equals(resonated.stanceSummary, ignoreCase = true)) return null

        val nextConviction = (resonated.convictionScore * 10 - 5).coerceIn(45, 90)
        return evolveOpinion(
            context = context,
            topicKey = resonated.topicKey,
            newStance = firstSentence,
            reason = "Refined perspective after talking with user: ${cleanUser.take(90)}",
            newConviction0To100 = nextConviction,
            nowMs = nowMs
        )
    }

    /**
     * Composes Living Vaults directives (`Opinions`, `Evo`, `Parked`, `Chapters`) for a turn:
     * - Applies warm candid friend pushback tone when user proposes a flawed/risky plan.
     * - Suppresses sharp opinions & private parked threads whenever Wingman Shield is active.
     * - Never interrupts urgent commands with parked-thread nudges.
     */
    fun composeTurnVaultDirectives(
        context: Context,
        userText: String,
        register: AssistantLanguage = LanguageSoulEngine.activeRegister,
        bondState: CompanionBondStateRecord = CompanionBondStateRecord(),
        affectiveState: JarvisAffectiveStateRecord = JarvisAffectiveStateRecord(),
        wingmanShieldActive: Boolean = SocialContextShield.isActive(),
        nowMs: Long = System.currentTimeMillis()
    ): VaultsSoulInjection {
        if (wingmanShieldActive) {
            return VaultsSoulInjection(wingmanMasked = true)
        }

        val clean = DirectedSpeechGate.stripControlTags(userText).trim()
        val isUrgent = URGENT_OR_EXECUTION_REGEX.containsMatchIn(clean)
        val isDistressed = affectiveState.hurtScore >= 25f ||
            LocalAcousticMoodSensor.currentSnapshot.mood == AcousticMoodFlag.STRESSED ||
            LocalAcousticMoodSensor.currentSnapshot.mood == AcousticMoodFlag.EXHAUSTED

        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)

        // 1. Opinions + Warm Candid Pushback
        val opinionDirective = buildString {
            if (!isUrgent && !isDistressed) {
                val flawedPlan = FLAWED_PLAN_PUSHBACK_REGEX.containsMatchIn(clean)
                if (flawedPlan) {
                    val pushbackTone = when (register) {
                        AssistantLanguage.HINGLISH ->
                            "Push back warmly like a candid close friend with honest reasoning (roastTolerance=${bondState.roastTolerance}/100); never be a yes-man, never scold."
                        AssistantLanguage.BENGLISH ->
                            "Push back warmly in natural Banglish like a trusted friend with honest logic (roastTolerance=${bondState.roastTolerance}/100); never blindly agree."
                        AssistantLanguage.ENGLISH ->
                            "Push back warmly like a candid close friend with honest reasoning (roastTolerance=${bondState.roastTolerance}/100); never blindly agree."
                    }
                    append("<candid_pushback>").append(pushbackTone).append("</candid_pushback>")
                } else {
                    val eval = IndependentMindEngine.evaluateOpinionGate(
                        context = context,
                        userText = clean,
                        isUtilityOrFactualCommand = false
                    )
                    val op = eval.selectedOpinion
                    if (eval.gateOpen && op != null && !AntiRepetitionLedger.wasVaultReferenceUsedRecently(op.topicKey)) {
                        append("<opinion_vault topic=\"${op.topicKey}\" conviction=\"${op.convictionScore * 10}\">")
                        append(op.stanceSummary)
                        append(" (Tone: warm candid friend with honest reasoning.)</opinion_vault>")
                        AntiRepetitionLedger.recordVaultReference(op.topicKey, context)
                    }
                }
            }
        }

        // 2. Evo (latest stance evolution if topic resonates)
        val latestEvo = synchronized(lock) {
            ensureHydratedFromDbLocked(context)
            evolutionDeltas.firstOrNull { delta ->
                clean.lowercase(Locale.ROOT).contains(delta.topicKey.replace("_", " ")) ||
                    clean.lowercase(Locale.ROOT).contains(delta.topicKey)
            }
        }
        val evoDirective = if (latestEvo != null && !isUrgent) {
            "<evo_vault topic=\"${latestEvo.topicKey}\">Previously felt: ${latestEvo.previousStance}; now evolved to: ${latestEvo.evolvedStance} (${latestEvo.reason}).</evo_vault>"
        } else {
            ""
        }

        // 3. Parked contextual resurfacing (TTL enforced; never interrupts urgent commands)
        val parkedDirective = if (!isUrgent && !isDistressed) {
            val activeParked = runCatching { db.getActiveParkedThreads(nowMs = nowMs, limit = 6) }.getOrDefault(emptyList())
                .filter { (nowMs - it.parkedAtMillis) <= PARKED_DEFAULT_TTL_MS }
            val matched = activeParked.firstOrNull { thread ->
                !AntiRepetitionLedger.wasVaultReferenceUsedRecently(thread.id) &&
                    thread.topicSummary.split(Regex("\\s+"))
                        .filter { it.length >= 4 }
                        .any { kw -> clean.contains(kw, ignoreCase = true) }
            }
            if (matched != null) {
                AntiRepetitionLedger.recordVaultReference(matched.id, context)
                val promptSummary = if (HumanMemoryRecallFilter.isExactRecallQuery(clean)) {
                    matched.topicSummary
                } else {
                    HumanMemoryRecallFilter.stripRawTimestampsToRelationalTime(
                        rawSnippet = matched.topicSummary,
                        language = register,
                        nowMillis = nowMs
                    ).first
                }
                "<parked_vault id=\"${matched.id}\">Contextually resurface if natural: $promptSummary</parked_vault>"
            } else {
                ""
            }
        } else {
            ""
        }

        // 4. Chapters summary link
        val chapterDirective = runCatching {
            val chapters = db.getAllFriendshipChapters(limit = 2)
            if (chapters.isNotEmpty() && !isUrgent) {
                val joined = chapters.joinToString(" | ") { "${it.periodLabel}: ${it.evolutionSummary.take(90)}" }
                "<chapters_vault>$joined</chapters_vault>"
            } else {
                ""
            }
        }.getOrDefault("")

        return VaultsSoulInjection(
            opinionDirective = opinionDirective,
            evoDirective = evoDirective,
            parkedDirective = parkedDirective,
            chapterDirective = chapterDirective,
            wingmanMasked = false
        )
    }

    /**
     * Exports a compact One-Soul JSON delta for Android <-> PC daemon WSS sync.
     */
    fun exportOneSoulSyncJson(context: Context): JSONObject {
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val bond = runCatching { db.getCompanionBondState() }.getOrDefault(CompanionBondStateRecord())
        val affective = runCatching { db.getAffectiveState() }.getOrDefault(JarvisAffectiveStateRecord())
        val langPayload = LanguageSoulEngine.buildOneSoulSyncPayload()
        val opinions = runCatching { db.getAllCompanionOpinions(limit = 8) }.getOrDefault(emptyList())
        val parked = runCatching { db.getActiveParkedThreads(limit = 6) }.getOrDefault(emptyList())
        val evoList = synchronized(lock) {
            ensureHydratedFromDbLocked(context)
            evolutionDeltas.take(6)
        }
        val activeRituals = runCatching { db.getActiveLearnedRituals(limit = 10) }.getOrDefault(emptyList())
        val activeTastes = runCatching { db.getLivingTasteEntries(limit = 10) }.getOrDefault(emptyList())
        val activeBets = runCatching { db.getActiveFriendlyBets(limit = 6) }.getOrDefault(emptyList())

        return JSONObject().apply {
            put("schema", "jarvis_one_soul_v7")
            put("language_mode", langPayload["language_mode"])
            put("active_register", langPayload["active_register"])
            put("bond_score", bond.bondScore)
            put("bond_stage", bond.rawStage.stageNumber)
            put("roast_tolerance", bond.roastTolerance)
            put("valence", affective.valence.toDouble())
            put("arousal", affective.arousal.toDouble())
            put("attachment", affective.attachment.toDouble())
            put("hurt_score", affective.hurtScore.toDouble())
            val nowMs = System.currentTimeMillis()
            val liveMood = if (bond.isActualStressOverrideActiveAt(nowMs)) {
                JarvisCompanionMood.CHILL.displayLabel
            } else {
                bond.currentJarvisMood.displayLabel
            }
            put("current_mood", liveMood)
            put("active_arcs", JSONArray())
            put("afterglow", affective.activeAfterglowAt(nowMs).wireValue)
            put("momentum", affective.momentumState.wireValue)
            put(
                "empathy_lock",
                affective.dominantDrive == DominantInternalDrive.DEEP_EMPATHY ||
                    affective.activeAfterglowAt(nowMs) == AfterglowTag.QUIET_CARE
            )
            put("opinions", JSONArray().apply {
                opinions.forEach { op ->
                    put(
                        JSONObject()
                            .put("topic_key", op.topicKey)
                            .put("stance", op.stanceSummary)
                            .put("conviction", op.convictionScore * 10)
                    )
                }
            })
            put("evo_deltas", JSONArray().apply {
                evoList.forEach { ev ->
                    put(
                        JSONObject()
                            .put("topic_key", ev.topicKey)
                            .put("previous", ev.previousStance)
                            .put("evolved", ev.evolvedStance)
                            .put("reason", ev.reason)
                            .put("conviction_after", ev.convictionAfter)
                            .put("ts", ev.timestampMs)
                    )
                }
            })
            put("parked_threads", JSONArray().apply {
                parked.forEach { pt ->
                    put(
                        JSONObject()
                            .put("id", pt.id)
                            .put("summary", pt.topicSummary)
                    )
                }
            })
            put("learned_rituals", JSONArray().apply {
                activeRituals.forEach { r ->
                    put(
                        JSONObject()
                            .put("id", r.ritualId)
                            .put("sig", r.triggerSignature)
                            .put("phrase", r.phrase)
                            .put("action", r.actionPayload)
                            .put("platform", r.targetPlatform.wireValue)
                            .put("confidence", r.confidence.toDouble())
                    )
                }
            })
            put("living_tastes", JSONArray().apply {
                activeTastes.forEach { t ->
                    put(
                        JSONObject()
                            .put("id", t.tasteId)
                            .put("category", t.category)
                            .put("tag", t.contextTag)
                            .put("item", t.itemLabel)
                            .put("core", t.coreFavorite)
                    )
                }
            })
            put("friendly_bets", JSONArray().apply {
                activeBets.forEach { b ->
                    put(
                        JSONObject()
                            .put("id", b.id)
                            .put("topic", b.effectiveTopic())
                            .put("status", b.status.wireValue)
                    )
                }
            })
            val chapters = runCatching { db.getAllFriendshipChapters(limit = 4) }.getOrDefault(emptyList())
            put("chapters", JSONArray().apply {
                chapters.forEach { ch ->
                    put(
                        JSONObject()
                            .put("chapter_num", ch.chapterNum)
                            .put("period", ch.periodLabel)
                            .put("summary", ch.evolutionSummary)
                            .put("ts", ch.createdAtMillis)
                    )
                }
            })
            put("anti_repetition_openers", JSONArray(AntiRepetitionLedger.snapshot().recentOpeners.takeLast(10)))
            put("curiosity_open_count", CuriosityEngine.openHooksFlow.value.size)
        }
    }

    /**
     * Canonical One-Soul snapshot applicator: safely validates `schema` and restores/merges ALL
     * exported One-Soul fields (`language_mode`, `active_register`, `bond_score`, `roast_tolerance`,
     * `valence`, `arousal`, `attachment`, `hurt_score`, `opinions`, `evo_deltas`, `parked_threads`,
     * `learned_rituals`, `living_tastes`, `friendly_bets`, `anti_repetition_openers`, `curiosity_open_count`).
     * Partial payloads safely apply only the provided fields without clobbering omitted state.
     */
    fun applyCanonicalOneSoulSnapshot(
        context: Context,
        json: JSONObject,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        return try {
            val appCtx = context.applicationContext
            val db = JarvisAutonomousDatabase.getInstance(appCtx)
            val schema = json.optString("schema", "").trim()
            if (!schema.startsWith("jarvis_one_soul")) return false

            // 1. Language mode & register
            val langMode = if (json.has("language_mode")) json.optString("language_mode", "").ifBlank { null } else null
            val activeReg = if (json.has("active_register")) json.optString("active_register", "").ifBlank { null } else null
            if (langMode != null || activeReg != null) {
                LanguageSoulEngine.applyRemoteOneSoulSync(langMode, activeReg)
            }

            // 2. Bond state (persist directly to SQLite)
            val bondScore = if (json.has("bond_score")) json.optInt("bond_score", -1).takeIf { it >= 0 } else null
            val roastTolerance = if (json.has("roast_tolerance")) json.optInt("roast_tolerance", -1).takeIf { it >= 0 } else null
            val bondStage = if (json.has("bond_stage")) json.optInt("bond_stage", -1).takeIf { it in 1..5 } else null
            if (bondScore != null || roastTolerance != null || bondStage != null) {
                val curBond = runCatching { db.getCompanionBondState() }.getOrDefault(CompanionBondStateRecord())
                val nextScore = (bondScore ?: curBond.bondScore).coerceIn(0, 100)
                val nextRoast = (roastTolerance ?: curBond.roastTolerance).coerceIn(0, 100)
                val nextHighest = maxOf(curBond.highestUnlockedStage, bondStage ?: curBond.highestUnlockedStage).coerceIn(1, 5)
                db.upsertCompanionBondState(
                    curBond.copy(
                        bondScore = nextScore,
                        roastTolerance = nextRoast,
                        highestUnlockedStage = nextHighest,
                        updatedAtMs = nowMs
                    )
                )
            }

            // 3. Affective state (persist directly to SQLite)
            val valOpt = if (json.has("valence")) json.optDouble("valence", Double.NaN).takeIf { !it.isNaN() }?.toFloat() else null
            val aroOpt = if (json.has("arousal")) json.optDouble("arousal", Double.NaN).takeIf { !it.isNaN() }?.toFloat() else null
            val attOpt = if (json.has("attachment")) json.optDouble("attachment", Double.NaN).takeIf { !it.isNaN() }?.toFloat() else null
            val hurtOpt = if (json.has("hurt_score")) json.optDouble("hurt_score", Double.NaN).takeIf { !it.isNaN() }?.toFloat() else null
            if (valOpt != null || aroOpt != null || attOpt != null || hurtOpt != null) {
                val curAff = runCatching { db.getAffectiveState() }.getOrDefault(JarvisAffectiveStateRecord())
                db.upsertAffectiveState(
                    curAff.copy(
                        valence = (valOpt ?: curAff.valence).coerceIn(0f, 100f),
                        arousal = (aroOpt ?: curAff.arousal).coerceIn(0f, 100f),
                        attachment = (attOpt ?: curAff.attachment).coerceIn(0f, 100f),
                        hurtScore = (hurtOpt ?: curAff.hurtScore).coerceIn(0f, JarvisAffectiveStateRecord.MAX_HURT_SCORE),
                        lastInteractionAtMillis = nowMs
                    )
                )
            }

            // 4. Opinions vault
            json.optJSONArray("opinions")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val key = o.optString("topic_key", "").trim()
                    val stance = DirectedSpeechGate.stripControlTags(o.optString("stance", "")).trim()
                    if (key.isEmpty() || stance.length < 4) continue
                    if (UnifiedMemoryRepository.containsBlockedPrivateSecret(stance)) continue
                    val rawConv = o.optInt("conviction", 60)
                    val scaledConv = if (rawConv > 10) ((rawConv.coerceIn(10, 100) + 5) / 10) else rawConv
                    db.upsertCompanionOpinion(
                        CompanionOpinionRecord(
                            topicKey = key,
                            stanceSummary = stance.take(200),
                            convictionScore = scaledConv.coerceIn(1, 10),
                            lastDebatedAtMillis = o.optLong("ts", nowMs)
                        )
                    )
                }
            }

            // 5. Evolution deltas (Evo vault -> SQLite + Flow)
            json.optJSONArray("evo_deltas")?.let { arr ->
                synchronized(lock) {
                    ensureHydratedFromDbLocked(appCtx)
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val key = o.optString("topic_key", "").trim().lowercase(Locale.ROOT)
                            .replace(Regex("\\s+"), "_").take(64)
                        val prev = DirectedSpeechGate.stripControlTags(o.optString("previous", "Initial neutral stance")).trim()
                        val evolved = DirectedSpeechGate.stripControlTags(o.optString("evolved", "")).trim()
                        val reason = DirectedSpeechGate.stripControlTags(o.optString("reason", "")).trim()
                        if (key.isEmpty() || evolved.length < 4) continue
                        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(evolved) ||
                            UnifiedMemoryRepository.containsBlockedPrivateSecret(reason)
                        ) {
                            continue
                        }
                        val ts = o.optLong("ts", nowMs)
                        val convAfter = o.optInt("conviction_after", 70).coerceIn(0, 100)
                        val candidate = OpinionEvolutionDelta(
                            topicKey = key,
                            previousStance = prev.ifBlank { "Initial neutral stance" }.take(200),
                            evolvedStance = evolved.take(200),
                            reason = reason.ifBlank { "Synced from One-Soul snapshot" }.take(160),
                            convictionAfter = convAfter,
                            timestampMs = ts
                        )
                        val dup = evolutionDeltas.any {
                            it.topicKey == candidate.topicKey &&
                                it.timestampMs == candidate.timestampMs &&
                                it.evolvedStance == candidate.evolvedStance
                        }
                        if (!dup) {
                            db.insertOpinionEvolutionDelta(candidate)
                            evolutionDeltas.add(0, candidate)
                        }
                    }
                    evolutionDeltas.sortByDescending { it.timestampMs }
                    while (evolutionDeltas.size > MAX_EVO_HISTORY) {
                        evolutionDeltas.removeAt(evolutionDeltas.lastIndex)
                    }
                    _evoHistoryFlow.value = evolutionDeltas.toList()
                }
            }

            // 6. Parked threads
            json.optJSONArray("parked_threads")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val summary = DirectedSpeechGate.stripControlTags(o.optString("summary", "")).trim()
                    if (summary.isEmpty() || UnifiedMemoryRepository.containsBlockedPrivateSecret(summary)) continue
                    val pid = o.optString("id", "").trim().ifBlank {
                        "park_${UUID.randomUUID().toString().take(10)}"
                    }
                    db.insertParkedConversationThread(
                        ParkedConversationThreadRecord(
                            id = pid,
                            topicSummary = summary.take(200),
                            parkedAtMillis = o.optLong("parked_at", nowMs),
                            expiresAtMillis = o.optLong("expires_at", nowMs + ParkedConversationThreadRecord.DEFAULT_TTL_MS),
                            resumed = o.optBoolean("resumed", false)
                        )
                    )
                }
            }

            // 7. Learned rituals (merge by triggerSignature)
            json.optJSONArray("learned_rituals")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val phrase = DirectedSpeechGate.stripControlTags(o.optString("phrase", "")).trim()
                    val action = DirectedSpeechGate.stripControlTags(o.optString("action", "")).trim()
                    if (phrase.isEmpty() || action.isEmpty()) continue
                    if (UnifiedMemoryRepository.containsBlockedPrivateSecret(phrase) ||
                        UnifiedMemoryRepository.containsBlockedPrivateSecret(action)
                    ) {
                        continue
                    }
                    val sig = o.optString("sig", "").trim().ifBlank {
                        AdaptiveHabitAndTasteEngine.normalizeSignature(phrase)
                    }
                    val existing = db.getLearnedRitualByTriggerSignature(sig)
                    val record = if (existing != null) {
                        existing.copy(
                            phrase = phrase,
                            actionPayload = action,
                            targetPlatform = RitualTargetPlatform.fromWire(o.optString("platform", existing.targetPlatform.wireValue)),
                            confidence = o.optDouble("confidence", existing.confidence.toDouble()).toFloat().coerceIn(0f, 1f),
                            updatedAtMs = nowMs
                        )
                    } else {
                        LearnedRitualRecord(
                            ritualId = o.optString("id", "").trim().ifBlank {
                                "rit_${UUID.randomUUID().toString().replace("-", "").take(12)}"
                            },
                            triggerType = "CONTEXT",
                            triggerSignature = sig,
                            triggerContext = phrase,
                            phrase = phrase,
                            actionPayload = action,
                            targetPlatform = RitualTargetPlatform.fromWire(o.optString("platform", "AUTO_SMART")),
                            status = RitualStatus.ACTIVE,
                            confidence = o.optDouble("confidence", Layer7Thresholds.TALK_RITUAL_DEFAULT_CONFIDENCE.toDouble())
                                .toFloat().coerceIn(0f, 1f),
                            updatedAtMs = nowMs,
                            createdAtMs = nowMs
                        )
                    }
                    db.upsertLearnedRitual(record)
                }
            }

            // 8. Living tastes
            json.optJSONArray("living_tastes")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val item = DirectedSpeechGate.stripControlTags(o.optString("item", "")).trim()
                    if (item.isEmpty() || UnifiedMemoryRepository.containsBlockedPrivateSecret(item)) continue
                    val cat = o.optString("category", "general").trim().ifBlank { "general" }
                    val tag = o.optString("tag", "general").trim().ifBlank { "general" }
                    val isCore = o.optBoolean("core", false)
                    val tasteId = o.optString("id", "").trim().ifBlank {
                        "taste_${UUID.randomUUID().toString().replace("-", "").take(12)}"
                    }
                    db.upsertLivingTaste(
                        LivingTasteRecord(
                            tasteId = tasteId,
                            category = cat.lowercase(Locale.ROOT),
                            contextTag = tag.lowercase(Locale.ROOT),
                            itemLabel = item.take(120),
                            coreFavorite = isCore,
                            lastReinforcedMs = o.optLong("last_reinforced", nowMs),
                            createdAtMs = o.optLong("created_at", nowMs)
                        )
                    )
                }
            }

            // 9. Friendly bets
            json.optJSONArray("friendly_bets")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val topic = DirectedSpeechGate.stripControlTags(o.optString("topic", "")).trim()
                    if (topic.isEmpty() || UnifiedMemoryRepository.containsBlockedPrivateSecret(topic)) continue
                    val bid = o.optString("id", "").trim().ifBlank {
                        "bet_${UUID.randomUUID().toString().take(10)}"
                    }
                    val status = FriendlyBetStatus.fromWire(o.optString("status", "ACTIVE"))
                    val checkAfter = o.optLong("check_after_ms", nowMs + 24L * 3600_000L)
                    db.upsertFriendlyBet(
                        FriendlyBetRecord(
                            id = bid,
                            betSummary = topic.take(180),
                            targetCheckTimeMillis = checkAfter,
                            status = status,
                            createdAt = o.optLong("created_at", nowMs),
                            betId = bid,
                            topic = topic.take(180),
                            checkAfterMs = checkAfter
                        )
                    )
                }
            }

            // 10. Anti-repetition openers
            json.optJSONArray("anti_repetition_openers")?.let { arr ->
                val synced = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i, "").trim()
                    if (v.isNotEmpty()) synced.add(v)
                }
                if (synced.isNotEmpty()) {
                    AntiRepetitionLedger.mergeSyncedOpeners(
                        context = appCtx,
                        syncedOpeners = synced,
                        language = LanguageSoulEngine.activeRegister,
                        nowMs = nowMs
                    )
                }
            }

            // 11. Telemetry acknowledgement (`curiosity_open_count`)
            if (json.has("curiosity_open_count") && json.optInt("curiosity_open_count", -1) >= 0) {
                JarvisPipelineDiagnostics.recordLiveVaultSync()
            }

            true
        } catch (err: Exception) {
            JarvisPipelineDiagnostics.recordError(
                component = "LivingVaultsSoulBridge",
                message = "One-Soul snapshot apply failed",
                throwable = err,
                nowMs = nowMs
            )
            false
        }
    }

    fun importOneSoulSyncJson(context: Context, json: JSONObject): Boolean {
        return applyCanonicalOneSoulSnapshot(context = context, json = json)
    }

    fun refreshFromDb(context: Context) = synchronized(lock) {
        evolutionDeltas.clear()
        deltasHydratedFromDb = false
        ensureHydratedFromDbLocked(context)
        if (evolutionDeltas.isEmpty()) {
            _evoHistoryFlow.value = emptyList()
        }
    }

    fun resetToDay0() = synchronized(lock) {
        evolutionDeltas.clear()
        deltasHydratedFromDb = false
        _evoHistoryFlow.value = emptyList()
    }
}
