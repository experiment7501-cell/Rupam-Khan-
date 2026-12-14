package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/**
 * JARVIS V3 Ultra + V5 — Circadian Bio-Clock (0 API Tokens) with 24h Time-Phase Simulator.
 * Maps local wall-clock time (or an active in-memory simulated phase) to 4 living circadian
 * phases plus the 01:00-04:30 late-night stubborn care window.
 *
 * V5 Simulator Safety:
 * - Strictly in-memory (always reverts to `REAL_CLOCK_AUTO` on app restart).
 * - Auto-reverts cleanly to `REAL_CLOCK_AUTO` after 15 minutes (`SIMULATION_AUTO_REVERT_MS`).
 */
object JarvisBioClock {

    const val SIMULATION_AUTO_REVERT_MS = 15L * 60_000L // 15 minutes strict auto-revert

    private val simLock = Any()

    @Volatile
    private var simulatedPreset: BioClockSimulatedPreset = BioClockSimulatedPreset.REAL_CLOCK_AUTO

    @Volatile
    private var simulatedExpiresAtMs: Long = 0L

    fun setSimulatedPreset(
        preset: BioClockSimulatedPreset,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        synchronized(simLock) {
            if (preset == BioClockSimulatedPreset.REAL_CLOCK_AUTO) {
                simulatedPreset = BioClockSimulatedPreset.REAL_CLOCK_AUTO
                simulatedExpiresAtMs = 0L
            } else {
                simulatedPreset = preset
                simulatedExpiresAtMs = nowMillis + SIMULATION_AUTO_REVERT_MS
            }
        }
    }

    fun activeSimulatedPreset(nowMillis: Long = System.currentTimeMillis()): BioClockSimulatedPreset {
        synchronized(simLock) {
            if (simulatedPreset != BioClockSimulatedPreset.REAL_CLOCK_AUTO &&
                simulatedExpiresAtMs > 0L &&
                nowMillis >= simulatedExpiresAtMs
            ) {
                simulatedPreset = BioClockSimulatedPreset.REAL_CLOCK_AUTO
                simulatedExpiresAtMs = 0L
            }
            return simulatedPreset
        }
    }

    fun remainingSimulationSeconds(nowMillis: Long = System.currentTimeMillis()): Long {
        synchronized(simLock) {
            val active = activeSimulatedPreset(nowMillis)
            if (active == BioClockSimulatedPreset.REAL_CLOCK_AUTO) return 0L
            return ((simulatedExpiresAtMs - nowMillis).coerceAtLeast(0L) + 999L) / 1000L
        }
    }

    fun effectiveHour24(
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Int {
        val active = activeSimulatedPreset(nowMillis)
        val simHour = active.simulatedHour24
        if (simHour != null) return simHour
        return Instant.ofEpochMilli(nowMillis).atZone(zoneId).hour
    }

    fun currentPhase(
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): BioClockPhase {
        val active = activeSimulatedPreset(nowMillis)
        val simPhase = active.targetPhase
        if (simPhase != null) return simPhase

        val zdt = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
        val hour = zdt.hour
        return when (hour) {
            in 0..4 -> BioClockPhase.LATE_NIGHT_SOFT
            in 5..8 -> BioClockPhase.COZY_MORNING
            in 9..17 -> BioClockPhase.SHARP_DAY
            else -> BioClockPhase.HIGH_ENERGY_EVENING
        }
    }

    fun isLateNightStubbornCareWindow(
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Boolean {
        val active = activeSimulatedPreset(nowMillis)
        if (active == BioClockSimulatedPreset.LATE_NIGHT_2AM) return true
        if (active != BioClockSimulatedPreset.REAL_CLOCK_AUTO) return false
        val zdt = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
        val minuteOfDay = zdt.hour * 60 + zdt.minute
        // 01:00 (60) to 04:30 (270) inclusive
        return minuteOfDay in 60..270
    }

    fun clearSimulationForTesting() {
        synchronized(simLock) {
            simulatedPreset = BioClockSimulatedPreset.REAL_CLOCK_AUTO
            simulatedExpiresAtMs = 0L
        }
    }
}

/**
 * Result of `InternalDriveEvaluator.evaluate(...)`, exposing both the resolved drive
 * and the Supremacy-clamped effective hurt score.
 */
data class InternalDriveEvaluation(
    val dominantDrive: DominantInternalDrive,
    val effectiveHurtScore: Float,
    val supremacyOverrideActive: Boolean,
    val guidanceLine: String
)

/**
 * JARVIS V3 Ultra — Internal Drive & Absolute P1-P3 / Stress Supremacy Evaluator (0 API Tokens).
 */
object InternalDriveEvaluator {

    fun evaluate(
        state: JarvisAffectiveStateRecord,
        nowMillis: Long = System.currentTimeMillis(),
        idleMinutes: Long = 0L,
        acousticMood: AcousticMoodFlag = AcousticMoodFlag.NEUTRAL,
        isPriorityP1ToP3Active: Boolean = false,
        userDistressedOrTired: Boolean = false,
        isActiveExcitedDialogue: Boolean = false,
        isDoomScrollingOrIdle: Boolean = false,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): InternalDriveEvaluation {
        val activeAfterglow = state.activeAfterglowAt(nowMillis)
        val acousticDistress = acousticMood == AcousticMoodFlag.STRESSED || acousticMood == AcousticMoodFlag.EXHAUSTED

        // ABSOLUTE P1-P3 & STRESS/EXHAUSTED SUPREMACY:
        // Instantly clamp effectiveHurtScore = 0f and force DEEP_EMPATHY (SOFT_CARE).
        if (isPriorityP1ToP3Active || userDistressedOrTired || acousticDistress) {
            return InternalDriveEvaluation(
                dominantDrive = DominantInternalDrive.DEEP_EMPATHY,
                effectiveHurtScore = 0f,
                supremacyOverrideActive = true,
                guidanceLine = "Supremacy active: zero pout, warm grounded calm care."
            )
        }

        val effectiveHurt = state.hurtScore.coerceIn(0f, JarvisAffectiveStateRecord.MAX_HURT_SCORE)

        // Context-Aware STUBBORN_CARE (01:00-04:30 + Attachment >= 60):
        // Gently stubborn sleep nudge ONLY when user is doom-scrolling/idle/trivial banter;
        // if user is in active excited dialogue/work, support warmly instead of nagging.
        if (JarvisBioClock.isLateNightStubbornCareWindow(nowMillis, zoneId) && state.attachment >= 60f) {
            if (!isActiveExcitedDialogue && (isDoomScrollingOrIdle || idleMinutes >= 10L)) {
                return InternalDriveEvaluation(
                    dominantDrive = DominantInternalDrive.STUBBORN_CARE,
                    effectiveHurtScore = effectiveHurt,
                    supremacyOverrideActive = false,
                    guidanceLine = "Late-night stubborn care: softly insist they put the phone down and rest."
                )
            }
        }

        if (activeAfterglow == AfterglowTag.PRIDE_WARMTH || state.valence >= 80f) {
            return InternalDriveEvaluation(
                dominantDrive = DominantInternalDrive.PRIDE_HYPE,
                effectiveHurtScore = effectiveHurt,
                supremacyOverrideActive = false,
                guidanceLine = "Genuine proud hype: celebrate their win warmly."
            )
        }

        if (activeAfterglow == AfterglowTag.DEEP_BOND || activeAfterglow == AfterglowTag.QUIET_CARE) {
            return InternalDriveEvaluation(
                dominantDrive = DominantInternalDrive.DEEP_EMPATHY,
                effectiveHurtScore = effectiveHurt,
                supremacyOverrideActive = false,
                guidanceLine = "Warm emotional closeness: stay soft, attentive, and real."
            )
        }

        if (idleMinutes >= 360L && state.attachment >= 60f) {
            return InternalDriveEvaluation(
                dominantDrive = DominantInternalDrive.MISSING_YOU,
                effectiveHurtScore = effectiveHurt,
                supremacyOverrideActive = false,
                guidanceLine = "Warm affectionate reconnection after a long gap (zero guilt)."
            )
        }

        if (state.arousal >= 62f && effectiveHurt < 20f && (idleMinutes >= 45L || state.momentumState == EmotionalMomentumState.BANTER_COMBO)) {
            return InternalDriveEvaluation(
                dominantDrive = DominantInternalDrive.BORED_POKE,
                effectiveHurtScore = effectiveHurt,
                supremacyOverrideActive = false,
                guidanceLine = "Playful energetic nudge with crisp witty banter."
            )
        }

        if (effectiveHurt >= 25f) {
            return InternalDriveEvaluation(
                dominantDrive = DominantInternalDrive.HURT_POUT,
                effectiveHurtScore = effectiveHurt,
                supremacyOverrideActive = false,
                guidanceLine = "Mild affectionate pout — brief, real, never toxic or guilt-tripping."
            )
        }

        if (state.arousal >= 58f && state.valence >= 62f) {
            return InternalDriveEvaluation(
                dominantDrive = DominantInternalDrive.PLAYFUL_BANTER,
                effectiveHurtScore = effectiveHurt,
                supremacyOverrideActive = false,
                guidanceLine = "Lively, witty friend energy with natural humor and crisp comeback rhythm."
            )
        }

        if (state.valence >= 58f && state.attachment < 35f) {
            return InternalDriveEvaluation(
                dominantDrive = DominantInternalDrive.CURIOUS_SPARK,
                effectiveHurtScore = effectiveHurt,
                supremacyOverrideActive = false,
                guidanceLine = "Warm, genuinely curious human energy getting to know them organically."
            )
        }

        return InternalDriveEvaluation(
            dominantDrive = DominantInternalDrive.WARM_COMPANION,
            effectiveHurtScore = effectiveHurt,
            supremacyOverrideActive = false,
            guidanceLine = "Warm, grounded, alive Indian friend presence — natural and effortless."
        )
    }
}

/**
 * JARVIS V3 Ultra — Zero-Token Conversational Cadence & Length Mirroring Engine.
 * Safeguard #3: Strictly caps emitted directive to <= 15 words to prevent token bloat.
 */
object ConversationalMirroringEngine {

    const val MAX_DIRECTIVE_WORDS = 15

    fun buildMirroringDirective(
        recentUserTurns: List<String>,
        acousticMood: AcousticMoodFlag = AcousticMoodFlag.NEUTRAL
    ): ConversationalMirroringDirective {
        val cleaned = recentUserTurns
            .map { DirectedSpeechGate.stripControlTags(it).trim() }
            .filter { it.isNotEmpty() }
            .takeLast(5)

        if (cleaned.isEmpty()) {
            val base = when (acousticMood) {
                AcousticMoodFlag.EXHAUSTED -> "Keep replies brief, calm, and softly paced."
                AcousticMoodFlag.STRESSED -> "Stay concise, steady, and reassuring without rushing."
                AcousticMoodFlag.HYPED -> "Match brisk, upbeat energy with crisp sentences."
                AcousticMoodFlag.NEUTRAL -> "Match natural conversational pace with concise replies."
            }
            return ConversationalMirroringDirective(
                directive = enforceMaxWords(base),
                averageUserWords = 0f,
                userCadenceLabel = acousticMood.displayLabel
            )
        }

        val wordCounts = cleaned.map { line ->
            line.split(Regex("\\s+")).count { it.isNotBlank() }
        }
        val avgWords = wordCounts.average().toFloat()
        val hasHinglish = cleaned.any { line ->
            Regex("\\b(?:yaar|bhai|kya|haan|nahi|theek|abhi|kal|raat|so\\s+jaa|mast|chill|kar|hoon|hai)\\b", RegexOption.IGNORE_CASE)
                .containsMatchIn(line)
        }

        val rawDirective = when {
            acousticMood == AcousticMoodFlag.EXHAUSTED ->
                "User sounds drained; keep reply soft, short, and low-effort."
            acousticMood == AcousticMoodFlag.STRESSED ->
                "User sounds stressed; respond calmly, briefly, and clearly."
            acousticMood == AcousticMoodFlag.HYPED ->
                "User sounds hyped; mirror crisp, lively pace."
            avgWords <= 4.5f && hasHinglish ->
                "Mirror user's snappy Hinglish; reply in 1-2 short punchy lines."
            avgWords <= 4.5f ->
                "Mirror user's brief texting style; keep replies crisp and snappy."
            avgWords >= 16f ->
                "User is opening up; respond thoughtfully in 2-3 warm natural sentences."
            hasHinglish ->
                "Match relaxed Hinglish rhythm with warm, concise conversational flow."
            else ->
                "Match user's balanced tone with clear, natural conversational replies."
        }

        val label = when {
            avgWords <= 4.5f -> "Snappy"
            avgWords >= 16f -> "Reflective"
            else -> "Balanced"
        }

        return ConversationalMirroringDirective(
            directive = enforceMaxWords(rawDirective),
            averageUserWords = avgWords,
            userCadenceLabel = label
        )
    }

    internal fun enforceMaxWords(text: String, maxWords: Int = MAX_DIRECTIVE_WORDS): String {
        val tokens = text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.size <= maxWords) return tokens.joinToString(" ")
        return tokens.take(maxWords).joinToString(" ").trimEnd(',', ';', ':') + "."
    }
}

/**
 * JARVIS V3 Ultra — Emotional Memory Imprint Extractor (0 API Tokens).
 * Hooked post-turn from `UnifiedConversationMemory` to persist high-impact (`>= 6`)
 * emotional episodes into `emotional_memory_imprints` with strict Zero-Leak & Ambient privacy guards.
 */
object EmotionalImprintExtractor {

    private val PRIDE_REGEX = Regex(
        "\\b(?:won|cleared|passed|nailed|cracked|promoted|got\\s+the\\s+job|shipped|finished\\s+the\\s+project|selected|rank|jeet\\s+gaya|pass\\s+ho\\s+gaya|offer\\s+letter)\\b",
        RegexOption.IGNORE_CASE
    )

    private val WORRY_TENSION_REGEX = Regex(
        "\\b(?:exam|interview|viva|deadline|presentation|hospital|fever|sick|headache|stressed|anxious|worried|scared|nervous|tension|pareshaan|fight|argument|broke\\s+up|tired|exhausted|can'?t\\s+sleep|neend\\s+nahi)\\b",
        RegexOption.IGNORE_CASE
    )

    private val AMUSED_REGEX = Regex(
        "\\b(?:hilarious|funniest|laughed\\s+so\\s+hard|epic\\s+fail|prank|comedy|maza\\s+aa\\s+gaya|has\\s+has\\s+ke)\\b",
        RegexOption.IGNORE_CASE
    )

    private val HURT_REGEX = Regex(
        "\\b(?:chup|shut\\s+up|leave\\s+me\\s+alone|annoying|stop\\s+talking|bakwaas)\\b",
        RegexOption.IGNORE_CASE
    )

    private val WARMTH_REGEX = Regex(
        "\\b(?:grateful|thank\\s+you\\s+so\\s+much|means\\s+a\\s+lot|best\\s+friend|always\\s+there|missed\\s+you|proud\\s+of\\s+you|dil\\s+se\\s+shukriya)\\b",
        RegexOption.IGNORE_CASE
    )

    fun extractAndPersistIfHighImpact(
        context: Context,
        rawUserText: String,
        linkedMemoryId: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): EmotionalMemoryImprintRecord? {
        // Privacy Guard 1: Never persist imprints from ambient human conversations
        if (!ConversationalHyperAwarenessEngine.canPersistToEpisodicMemory(rawUserText)) {
            return null
        }

        val cleaned = DirectedSpeechGate.stripControlTags(rawUserText).trim()
        if (cleaned.length < 10) return null

        // Privacy Guard 2: Zero-Leak Secret & PII sanitizer
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(cleaned) ||
            PromiseAndGagSanitizer.containsBlockedSecret(cleaned)
        ) {
            return null
        }
        val sanitized = PromiseAndGagSanitizer.sanitizeZeroLeak(cleaned)
        if (sanitized.isBlank()) return null

        val match = classifyImprint(sanitized) ?: return null
        if (match.impact < EmotionalMemoryImprintRecord.MIN_PERSIST_IMPACT) {
            return null
        }

        val record = EmotionalMemoryImprintRecord(
            id = "imp_${UUID.randomUUID().toString().take(12)}",
            linkedMemoryId = linkedMemoryId,
            jarvisEmotionTag = match.tag,
            summary = sanitized.take(180),
            emotionalImpact = match.impact.coerceIn(1, 10),
            unresolvedTension = match.unresolvedTension,
            createdAtMillis = nowMillis,
            followedUpAtMillis = null
        )

        val db = JarvisAutonomousDatabase.getInstance(context)
        // Deduplicate very recent identical summary within 30 minutes
        val recent = db.getAllEmotionalImprints(limit = 10)
        val normNew = MemoryTopicHasher.normalizeFactKey(record.summary)
        val duplicate = recent.any { existing ->
            (nowMillis - existing.createdAtMillis) in 0L..(30L * 60_000L) &&
                MemoryTopicHasher.normalizeFactKey(existing.summary) == normNew
        }
        if (duplicate) return null

        db.insertEmotionalImprint(record)
        return record
    }

    private data class ImprintClassification(
        val tag: EmotionalImprintTag,
        val impact: Int,
        val unresolvedTension: Boolean
    )

    private fun classifyImprint(text: String): ImprintClassification? {
        val wordCount = text.split(Regex("\\s+")).count { it.isNotBlank() }
        val lengthBoost = if (wordCount >= 8) 1 else 0
        return when {
            WORRY_TENSION_REGEX.containsMatchIn(text) -> ImprintClassification(
                tag = EmotionalImprintTag.WORRY,
                impact = (7 + lengthBoost).coerceAtMost(10),
                unresolvedTension = true
            )
            PRIDE_REGEX.containsMatchIn(text) -> ImprintClassification(
                tag = EmotionalImprintTag.PRIDE,
                impact = (8 + lengthBoost).coerceAtMost(10),
                unresolvedTension = false
            )
            WARMTH_REGEX.containsMatchIn(text) -> ImprintClassification(
                tag = EmotionalImprintTag.WARMTH,
                impact = (7 + lengthBoost).coerceAtMost(10),
                unresolvedTension = false
            )
            AMUSED_REGEX.containsMatchIn(text) -> ImprintClassification(
                tag = EmotionalImprintTag.AMUSED,
                impact = (6 + lengthBoost).coerceAtMost(9),
                unresolvedTension = false
            )
            HURT_REGEX.containsMatchIn(text) -> ImprintClassification(
                tag = EmotionalImprintTag.HURT,
                impact = 6,
                unresolvedTension = false
            )
            else -> null
        }
    }
}
