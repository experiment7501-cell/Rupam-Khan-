package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock
import java.util.Locale

enum class UserBanterReaction {
    PLAYFUL_REPLY,
    LAUGH_OR_TEASE_BACK,
    IGNORED,
    EXPLICIT_SILENCE,
    STRESS_OR_DISTRESS
}

/**
 * 5-Stage Dynamic Bond Escalation Engine backed by Encrypted SQLite v16 `companion_bond_state`
 * and `broken_promises_and_gags`.
 *
 * Stages:
 * - Stage 1 (0-19): Chill Dost (pitch 1.00, rate 1.00)
 * - Stage 2 (20-39): Playful Buddy (pitch 1.03, rate 1.02)
 * - Stage 3 (40-64): Sassy Bestie (pitch 1.04, rate 1.06, 0.4s dramatic pauses)
 * - Stage 4 (65-84): Loud Roaster (pitch 1.09, rate 1.13)
 * - Stage 5 (85-100): Unfiltered Chaos (pitch 1.10, rate 1.14)
 *
 * Safety & Empathy Locks:
 * - Ignored check-ins apply `-2 bond`, NEVER dropping below the unlocked Stage floor.
 * - Explicit silence ("chup", "ruk ja", "stop") enforces a 3-hour cooldown + Gate 5 backoff.
 * - Instant Stress-Override: `socialReceptivityScore < 40` OR stress/sadness/exhaustion/anger
 *   immediately clamps effective stage to Stage 1 (Chill Dost) for 6 hours.
 * - Lightweight post-turn extraction hook automatically detects real user promises/running gags
 *   and saves them (Zero-Leak sanitized) into `broken_promises_and_gags`.
 */
object BondEscalationEngine {

    const val STRESS_OVERRIDE_DURATION_MS = 6L * 3600_000L // 6 hours
    const val EXPLICIT_SILENCE_COOLDOWN_MS = 3L * 3600_000L // 3 hours

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val stateLock get() = AffectiveNeuroEngine.sharedWriteLock

    @Volatile
    private var sessionEscalationGainAccumulated: Int = 0
    @Volatile
    private var sessionEscalationWindowStartMs: Long = 0L

    private val _bondState = MutableStateFlow(CompanionBondStateRecord())
    val bondState: StateFlow<CompanionBondStateRecord> = _bondState.asStateFlow()

    private val STRESS_OR_DISTRESS_REGEX = Regex(
        "\\b(stressed|stress|depressed|anxious|anxiety|panic|exhausted|burnt\\s*out|burnout|overwhelmed|crying|heartbroken|gussa|angry|furious|pissed|dukhi|pareshan|bahut\\s+thak|thak\\s+gaya|thak\\s+gayi|bura\\s+lag|mann\\s+nahi|mood\\s+off|headache|migraine|sick|fever|hospital|emergency|mon\\s+kharap|khub\\s+klanto|not\\s+in\\s+the\\s+mood|leave\\s+me\\s+alone|i\\s+am\\s+sad|feeling\\s+low)\\b|" +
            "(?:परेशान|तनाव|थक\\s*गया|थक\\s*गयी|गुस्सा|दुखी|उदास|मन\\s*(?:बहुत|काफी|काफ़ी|थोड़ा)?\\s*(?:उदास|दुखी|भारी)|बुखार|सिरदर्द|अस्पताल|मन\\s*नहीं|बुरा\\s*लग|" +
            "চিন্তিত|ক্লান্ত|রাগ|মন\\s*(?:টা\\s*)?(?:(?:খুব|অনেক|ভীষণ|একদম|বড্ড)\\s+)?খারাপ|জ্বর|মাথাব্যথা|খুব\\s*কষ্ট)",
        RegexOption.IGNORE_CASE
    )

    private val LAUGH_OR_TEASE_BACK_REGEX = Regex(
        "\\b(haha+|hehe+|lol+|lmao|rofl|pagal|paagal|bakwas|bakwaas|zyada\\s+mat\\s+bol|jyada\\s+mat\\s+bol|tu\\s+bada|tu\\s+bahut|chal\\s+be|abe|abey|hatt|nautanki|drama\\s+queen|overacting|roast|hasaa\\s+diya|funny|mast\\s+tha|sahi\\s+bola)\\b|" +
            "(?:हँसा\\s*दिया|हंसा\\s*दिया|पागल|नौटंकी|मस्त\\s*था|सही\\s*बोला|" +
            "হাসালি|পাগল|মজা\\s*লাগল|দারুণ\\s*ছিল)",
        RegexOption.IGNORE_CASE
    )

    private val PROMISE_DETECTION_REGEX = Regex(
        "(?:\\b(promise|pakka|kasam|kal\\s+se|aaj\\s+se|ab\\s+se|jaldi\\s+so\\s+jaunga|jaldi\\s+so\\s+jaungi|early\\s+sleep|sleep\\s+early|no\\s+more\\s+reels|reels\\s+nahi|instagram\\s+band|phone\\s+rakh\\s+dunga|padhai\\s+shuru|study\\s+karunga|gym\\s+jaunga|workout\\s+karunga|last\\s+match|last\\s+game|bas\\s+5\\s+min|sirf\\s+5\\s+minute|finish\\s+kar\\s+dunga|aaj\\s+complete\\s+karunga)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val RUNNING_GAG_DETECTION_REGEX = Regex(
        "(?:\\b(chai\\s+ke\\s+bina|coffee\\s+addict|always\\s+late|hamesha\\s+late|phir\\s+se\\s+bhool|fir\\s+se\\s+bhool|procrastinat|raat\\s+ko\\s+jaag|night\\s+owl|3\\s*am\\s+thoughts|battery\\s+hamesha\\s+low|charger\\s+nahi\\s+mila)\\b)",
        RegexOption.IGNORE_CASE
    )

    fun refreshFromDb(context: Context): CompanionBondStateRecord {
        val loaded = JarvisAutonomousDatabase.getInstance(context.applicationContext).getCompanionBondState()
        synchronized(stateLock) {
            _bondState.value = loaded
        }
        return loaded
    }

    /**
     * Single authoritative Bond -> Stage derivation function across all UI, prompts, and sync.
     * Guarantees impossible states like Bond=100 / Stage 1 can never occur.
     */
    fun deriveBondStageFromScore(bondScore: Int): BondStage =
        BondStage.fromScore(bondScore.coerceIn(0, 100))

    fun getCurrentState(context: Context): CompanionBondStateRecord {
        return refreshFromDb(context)
    }

    fun getEffectiveStage(
        context: Context,
        socialReceptivityScore: Int,
        nowMs: Long = this.nowMs()
    ): BondStage {
        val state = refreshFromDb(context)
        return state.effectiveStageAt(nowMs = nowMs, socialReceptivityScore = socialReceptivityScore)
    }

    fun isStressOverrideActive(
        context: Context,
        socialReceptivityScore: Int,
        nowMs: Long = this.nowMs()
    ): Boolean {
        val state = refreshFromDb(context)
        return state.isStressOverrideActiveAt(nowMs = nowMs, socialReceptivityScore = socialReceptivityScore)
    }

    fun detectStressOrDistress(text: String): Boolean {
        val clean = DirectedSpeechGate.stripControlTags(text).trim()
        if (clean.length < 3) return false
        return STRESS_OR_DISTRESS_REGEX.containsMatchIn(clean)
    }

    fun detectLaughOrTeaseBack(text: String): Boolean {
        val clean = DirectedSpeechGate.stripControlTags(text).trim()
        if (clean.length < 2) return false
        return LAUGH_OR_TEASE_BACK_REGEX.containsMatchIn(clean)
    }

    /**
     * Evaluates a user's spoken/text turn and auto-evolves bond state + extracts promises/gags.
     */
    fun onUserTurnObserved(
        context: Context,
        userText: String,
        nowMs: Long = this.nowMs()
    ): CompanionBondStateRecord {
        val clean = DirectedSpeechGate.stripControlTags(userText).trim()
        if (clean.isEmpty()) return getCurrentState(context)

        // 1. Instant Stress-Override check takes absolute priority
        if (detectStressOrDistress(clean)) {
            return triggerInstantStressOverride(context, reason = "user_distress_detected", nowMs = nowMs)
        }

        // 2. Explicit silence command -> 3h cooldown + chill mood
        if (DirectedSpeechGate.isHoldOrSilenceCue(clean)) {
            return recordExplicitSilenceCue(context, nowMs = nowMs)
        }

        // 3. Safeguard #2: Lightweight Promise & Running Gag auto-extraction into encrypted SQLite v16
        extractAndPersistPromiseOrGagIfDetected(context, clean, nowMs)

        // 4. Positive banter evolution with session/time pacing on fresh installs (preserves earned user floors)
        val rawGain = if (detectLaughOrTeaseBack(clean)) 4 else 2
        val current = getCurrentState(context)
        val pacedGain = synchronized(stateLock) {
            if (sessionEscalationWindowStartMs == 0L ||
                nowMs < sessionEscalationWindowStartMs ||
                nowMs - sessionEscalationWindowStartMs >= SESSION_ESCALATION_WINDOW_MS
            ) {
                sessionEscalationWindowStartMs = nowMs
                sessionEscalationGainAccumulated = 0
            }
            val windowCap = if (current.highestUnlockedStage <= 2) FRESH_INSTALL_SESSION_GAIN_CAP else ESTABLISHED_SESSION_GAIN_CAP
            val remaining = (windowCap - sessionEscalationGainAccumulated).coerceAtLeast(0)
            val allowed = minOf(rawGain, remaining)
            sessionEscalationGainAccumulated += allowed
            allowed
        }
        return if (pacedGain <= 0) {
            // Track active banterStreak while keeping bondScore protected by the per-session gain cap
            mutateState(context, nowMs) { cur ->
                val nextStreak = cur.banterStreak + 1
                cur.copy(
                    banterStreak = nextStreak,
                    currentJarvisMood = inferMoodForStageAndStreak(
                        BondStage.fromScore(cur.bondScore),
                        nextStreak,
                        cur.isStressOverrideActiveAt(nowMs),
                        nowMs
                    )
                )
            }
        } else {
            mutateState(context, nowMs) { cur ->
                val nextBond = (cur.bondScore + pacedGain).coerceIn(0, 100)
                val nextRoast = (cur.roastTolerance + (if (detectLaughOrTeaseBack(clean)) 2 else 1)).coerceIn(0, 100)
                val nextStreak = cur.banterStreak + 1
                val nextStage = BondStage.fromScore(nextBond)
                val escalated = nextStage.stageNumber > cur.rawStage.stageNumber
                cur.copy(
                    bondScore = nextBond,
                    roastTolerance = nextRoast,
                    currentJarvisMood = inferMoodForStageAndStreak(nextStage, nextStreak, cur.isStressOverrideActiveAt(nowMs), nowMs),
                    banterStreak = nextStreak,
                    lastEscalationAtMs = if (escalated) nowMs else cur.lastEscalationAtMs,
                    highestUnlockedStage = maxOf(cur.highestUnlockedStage, nextStage.stageNumber),
                    updatedAtMs = nowMs
                )
            }
        }
    }

    fun recordPlayfulReply(
        context: Context,
        nowMs: Long = this.nowMs()
    ): CompanionBondStateRecord {
        return mutateState(context, nowMs) { cur ->
            val nextBond = (cur.bondScore + 4).coerceIn(0, 100)
            val nextRoast = (cur.roastTolerance + 3).coerceIn(0, 100)
            val nextStreak = cur.banterStreak + 1
            val nextStage = BondStage.fromScore(nextBond)
            val escalated = nextStage.stageNumber > cur.rawStage.stageNumber
            cur.copy(
                bondScore = nextBond,
                roastTolerance = nextRoast,
                currentJarvisMood = inferMoodForStageAndStreak(nextStage, nextStreak, cur.isStressOverrideActiveAt(nowMs), nowMs),
                banterStreak = nextStreak,
                lastEscalationAtMs = if (escalated) nowMs else cur.lastEscalationAtMs,
                highestUnlockedStage = maxOf(cur.highestUnlockedStage, nextStage.stageNumber),
                updatedAtMs = nowMs
            )
        }
    }

    fun recordLaughOrTeaseBack(
        context: Context,
        nowMs: Long = this.nowMs()
    ): CompanionBondStateRecord {
        return mutateState(context, nowMs) { cur ->
            val nextBond = (cur.bondScore + 6).coerceIn(0, 100)
            val nextRoast = (cur.roastTolerance + 4).coerceIn(0, 100)
            val nextStreak = cur.banterStreak + 1
            val nextStage = BondStage.fromScore(nextBond)
            val escalated = nextStage.stageNumber > cur.rawStage.stageNumber
            cur.copy(
                bondScore = nextBond,
                roastTolerance = nextRoast,
                currentJarvisMood = inferMoodForStageAndStreak(nextStage, nextStreak + 1, cur.isStressOverrideActiveAt(nowMs), nowMs),
                banterStreak = nextStreak,
                lastEscalationAtMs = if (escalated) nowMs else cur.lastEscalationAtMs,
                highestUnlockedStage = maxOf(cur.highestUnlockedStage, nextStage.stageNumber),
                updatedAtMs = nowMs
            )
        }
    }

    /**
     * Ignored check-in: `-2 bond`, NEVER dropping below the unlocked Stage floor.
     */
    fun recordIgnoredCheckIn(
        context: Context,
        nowMs: Long = this.nowMs()
    ): CompanionBondStateRecord {
        return mutateState(context, nowMs) { cur ->
            val unlockedStage = BondStage.fromStageNumber(
                maxOf(cur.highestUnlockedStage, cur.rawStage.stageNumber)
            )
            val stageFloor = unlockedStage.minScore
            val decayedBond = (cur.bondScore - 2).coerceAtLeast(stageFloor)
            cur.copy(
                bondScore = decayedBond,
                banterStreak = 0,
                currentJarvisMood = if (cur.currentJarvisMood == JarvisCompanionMood.LOUD) {
                    JarvisCompanionMood.SASSY
                } else {
                    cur.currentJarvisMood
                },
                highestUnlockedStage = unlockedStage.stageNumber,
                updatedAtMs = nowMs
            )
        }
    }

    /**
     * Explicit "chup" / "ruk ja" / "stop" -> 3-hour cooldown + Gate 5 backoff.
     */
    fun recordExplicitSilenceCue(
        context: Context,
        nowMs: Long = this.nowMs()
    ): CompanionBondStateRecord {
        return mutateState(context, nowMs) { cur ->
            cur.copy(
                currentJarvisMood = JarvisCompanionMood.CHILL,
                banterStreak = 0,
                silenceCooldownUntilMs = nowMs + EXPLICIT_SILENCE_COOLDOWN_MS,
                updatedAtMs = nowMs
            )
        }
    }

    /**
     * Instant Stress-Override: clamps effective behavior to Stage 1 (Chill Dost) for 6 hours.
     */
    fun triggerInstantStressOverride(
        context: Context,
        @Suppress("UNUSED_PARAMETER") reason: String = "stress_detected",
        nowMs: Long = this.nowMs()
    ): CompanionBondStateRecord {
        return mutateState(context, nowMs) { cur ->
            cur.copy(
                currentJarvisMood = JarvisCompanionMood.CHILL,
                banterStreak = 0,
                stressOverrideUntilMs = nowMs + STRESS_OVERRIDE_DURATION_MS,
                updatedAtMs = nowMs
            )
        }
    }

    /**
     * 1-tap Reset Bond in Diagnostics/Device UI -> returns cleanly to Stage 1 (bondScore = 15).
     */
    fun resetBondToStage1(
        context: Context,
        nowMs: Long = this.nowMs()
    ): CompanionBondStateRecord {
        return synchronized(stateLock) {
            val reset = JarvisAutonomousDatabase.getInstance(context.applicationContext)
                .resetCompanionBondState(nowMs)
            sessionEscalationGainAccumulated = 0
            sessionEscalationWindowStartMs = 0L
            _bondState.value = reset
            reset
        }
    }

    /**
     * Safeguard #2: Automatic lightweight post-turn promise & running gag extractor.
     * Detects real user commitments or recurring jokes, applies Zero-Leak sanitization,
     * and inserts into encrypted SQLite v16 `broken_promises_and_gags`.
     */
    fun extractAndPersistPromiseOrGagIfDetected(
        context: Context,
        userText: String,
        nowMs: Long = this.nowMs()
    ): BrokenPromiseOrGagRecord? {
        val clean = DirectedSpeechGate.stripControlTags(userText).trim()
        if (clean.length < 10) return null
        // Never capture during ambient human guard
        if (!ConversationalHyperAwarenessEngine.canPersistToEpisodicMemory(clean)) return null
        // Never store credentials/OTPs/UPI secrets
        if (PromiseAndGagSanitizer.containsBlockedSecret(clean)) return null

        val detectedType = when {
            PROMISE_DETECTION_REGEX.containsMatchIn(clean) -> PromiseOrGagType.PROMISE
            RUNNING_GAG_DETECTION_REGEX.containsMatchIn(clean) -> PromiseOrGagType.RUNNING_GAG
            else -> return null
        }

        val summary = PromiseAndGagSanitizer.sanitizeZeroLeak(clean)
        if (summary.isBlank()) return null

        return JarvisAutonomousDatabase.getInstance(context.applicationContext).insertPromiseOrGag(
            record = BrokenPromiseOrGagRecord(
                id = "",
                type = detectedType,
                summary = summary,
                createdAtMs = nowMs,
                cooldownUntilMs = 0L,
                timesUsed = 0,
                expiresAtMs = nowMs + BrokenPromiseOrGagRecord.DEFAULT_TTL_MS
            ),
            nowMs = nowMs
        )
    }

    private fun inferMoodForStageAndStreak(
        stage: BondStage,
        streak: Int,
        stressOverrideActive: Boolean,
        nowMillis: Long = this.nowMs()
    ): JarvisCompanionMood {
        if (stressOverrideActive) return JarvisCompanionMood.CHILL
        val aff = AffectiveNeuroEngine.currentState
        val derivedLiveMood = AffectiveNeuroEngine.deriveCurrentMood(
            affective = aff,
            stressOverrideActive = false,
            nowMillis = nowMillis
        )
        // Never pin Stage 5 turns to static LOUD; follow live emotional core when hurt/calm/sad/afterglow
        if (aff.hurtScore >= 20f || aff.valence <= 48f || aff.activeAfterglowAt(nowMillis) == AfterglowTag.QUIET_CARE) {
            return derivedLiveMood
        }
        return when (stage) {
            BondStage.STAGE_1_CHILL_DOST -> derivedLiveMood
            BondStage.STAGE_2_PLAYFUL_BUDDY -> if (streak >= 2 && aff.valence >= 62f) JarvisCompanionMood.SASSY else derivedLiveMood
            BondStage.STAGE_3_SASSY_BESTIE -> if (streak >= 3 && aff.arousal >= 62f) JarvisCompanionMood.DRAMATIC else derivedLiveMood
            BondStage.STAGE_4_LOUD_ROASTER -> if (streak >= 2 && aff.arousal >= 70f && aff.valence >= 65f) JarvisCompanionMood.LOUD else derivedLiveMood
            BondStage.STAGE_5_UNFILTERED_CHAOS -> derivedLiveMood
        }
    }

    private inline fun mutateState(
        context: Context,
        nowMs: Long,
        transform: (CompanionBondStateRecord) -> CompanionBondStateRecord
    ): CompanionBondStateRecord {
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        synchronized(stateLock) {
            val current = db.getCompanionBondState()
            val rawUpdated = transform(current)
            val clampedBond = rawUpdated.bondScore.coerceIn(0, 100)
            val derivedStageNum = deriveBondStageFromScore(clampedBond).stageNumber
            val updated = rawUpdated.copy(
                bondScore = clampedBond,
                highestUnlockedStage = maxOf(rawUpdated.highestUnlockedStage, derivedStageNum),
                updatedAtMs = nowMs
            )
            val saved = db.upsertCompanionBondState(updated)
            _bondState.value = saved
            return saved
        }
    }

    /**
     * Production One-Soul synchronization hook used by [LivingVaultsSoulBridge].
     * Applies canonical synced bond state safely via [mutateState].
     */
    fun applySyncedBondState(
        context: Context,
        bondScore: Int? = null,
        roastTolerance: Int? = null,
        bondStageNumber: Int? = null,
        nowMs: Long = this.nowMs()
    ): CompanionBondStateRecord {
        return mutateState(context, nowMs) { cur ->
            val targetBond = bondScore?.coerceIn(0, 100) ?: cur.bondScore
            val targetRoast = roastTolerance?.coerceIn(0, 100) ?: cur.roastTolerance
            val derivedStage = deriveBondStageFromScore(targetBond).stageNumber
            val targetStage = maxOf(
                cur.highestUnlockedStage,
                bondStageNumber?.coerceIn(1, 5) ?: derivedStage,
                derivedStage
            )
            cur.copy(
                bondScore = targetBond,
                roastTolerance = targetRoast,
                highestUnlockedStage = targetStage
            )
        }
    }

    fun updateBondScoreDirectForTesting(context: Context, bondScore: Int): CompanionBondStateRecord {
        return mutateState(context, nowMs()) { cur ->
            cur.copy(bondScore = bondScore.coerceIn(0, 100))
        }
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
        synchronized(stateLock) {
            sessionEscalationGainAccumulated = 0
            sessionEscalationWindowStartMs = 0L
            _bondState.value = CompanionBondStateRecord()
        }
    }

    private const val SESSION_ESCALATION_WINDOW_MS = 30L * 60_000L
    private const val FRESH_INSTALL_SESSION_GAIN_CAP = 12
    private const val ESTABLISHED_SESSION_GAIN_CAP = 20
}
