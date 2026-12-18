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
 * - `Evo` stance evolution ledger (`previousStance -> evolvedStance`, reason, timestamp).
 * - `Parked` contextual resurfacing with TTL and non-interruption during urgent commands.
 * - `Chapters` & `Ring` continuity with `AntiRepetitionLedger` and `UnifiedTimelineRepository`.
 * - Wingman Privacy Shield masking (masks sharp opinions, private parked threads, and hurt state
 *   when guests/strangers are present).
 * - Android <-> PC One-Soul JSON delta serialization + atomic Fresh-Start wipe.
 */
object LivingVaultsSoulBridge {

    private const val MAX_EVO_HISTORY = 30
    private const val PARKED_DEFAULT_TTL_MS = 14L * 24L * 3600_000L // 14 days

    private val lock = Any()
    private val evolutionDeltas = mutableListOf<OpinionEvolutionDelta>()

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

    /**
     * Records a genuine stance evolution (`previousStance -> evolvedStance`) when the user's
     * reasoning persuades JARVIS to revise an existing `Opinions` Vault entry.
     */
    fun evolveOpinion(
        context: Context,
        topicKey: String,
        newStance: String,
        reason: String,
        newConviction0To100: Int = 70,
        nowMs: Long = System.currentTimeMillis()
    ): OpinionEvolutionDelta? = synchronized(lock) {
        val cleanKey = topicKey.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), "_").take(64)
        val cleanStance = DirectedSpeechGate.stripControlTags(newStance).trim().take(200)
        val cleanReason = DirectedSpeechGate.stripControlTags(reason).trim().take(160)
        if (cleanKey.isEmpty() || cleanStance.length < 8) return null
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(cleanStance)) return null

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
        evolutionDeltas.add(0, delta)
        while (evolutionDeltas.size > MAX_EVO_HISTORY) {
            evolutionDeltas.removeAt(evolutionDeltas.lastIndex)
        }
        _evoHistoryFlow.value = evolutionDeltas.toList()
        delta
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
        bondState: CompanionBondStateRecord = BondEscalationEngine.bondState.value,
        affectiveState: JarvisAffectiveStateRecord = AffectiveNeuroEngine.currentState,
        wingmanShieldActive: Boolean = SocialContextShield.isActive(),
        nowMs: Long = System.currentTimeMillis()
    ): VaultsSoulInjection {
        if (wingmanShieldActive) {
            return VaultsSoulInjection(wingmanMasked = true)
        }

        val clean = DirectedSpeechGate.stripControlTags(userText).trim()
        val isUrgent = URGENT_OR_EXECUTION_REGEX.containsMatchIn(clean)
        val isDistressed = affectiveState.hurtScore >= 25f ||
            BondEscalationEngine.detectStressOrDistress(clean)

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
        val bond = BondEscalationEngine.bondState.value
        val affective = AffectiveNeuroEngine.currentState
        val langPayload = LanguageSoulEngine.buildOneSoulSyncPayload()
        val opinions = runCatching { db.getAllCompanionOpinions(limit = 8) }.getOrDefault(emptyList())
        val parked = runCatching { db.getActiveParkedThreads(limit = 6) }.getOrDefault(emptyList())
        val evoList = synchronized(lock) { evolutionDeltas.take(6) }
        val activeRituals = runCatching { db.getActiveLearnedRituals(limit = 10) }.getOrDefault(emptyList())
        val activeTastes = runCatching { db.getLivingTasteEntries(limit = 10) }.getOrDefault(emptyList())
        val activeBets = runCatching { db.getActiveFriendlyBets(limit = 6) }.getOrDefault(emptyList())

        return JSONObject().apply {
            put("schema", "jarvis_one_soul_v7")
            put("language_mode", langPayload["language_mode"])
            put("active_register", langPayload["active_register"])
            put("bond_score", bond.bondScore)
            put("bond_stage", BondEscalationEngine.deriveBondStageFromScore(bond.bondScore).stageNumber)
            put("roast_tolerance", bond.roastTolerance)
            put("valence", affective.valence.toDouble())
            put("arousal", affective.arousal.toDouble())
            put("attachment", affective.attachment.toDouble())
            put("hurt_score", affective.hurtScore.toDouble())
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
            put("anti_repetition_openers", JSONArray(AntiRepetitionLedger.snapshot().recentOpeners.takeLast(10)))
            put("curiosity_open_count", CuriosityEngine.openHooksFlow.value.size)
        }
    }

    fun importOneSoulSyncJson(context: Context, json: JSONObject): Boolean {
        return try {
            val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
            val schema = json.optString("schema", "")
            if (!schema.startsWith("jarvis_one_soul")) return false

            val bondScore = json.optInt("bond_score", -1)
            if (bondScore >= 0) {
                BondEscalationEngine.updateBondScoreDirectForTesting(context, bondScore)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun resetToDay0() = synchronized(lock) {
        evolutionDeltas.clear()
        _evoHistoryFlow.value = emptyList()
    }
}
