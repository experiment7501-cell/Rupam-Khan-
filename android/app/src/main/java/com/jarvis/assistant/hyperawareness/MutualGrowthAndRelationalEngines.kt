package com.jarvis.assistant.hyperawareness

import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/**
 * JARVIS V4.5 — Shared Slang Absorption & Lore / Inside-Joke Vault Engine.
 *
 * - Learns user catchphrases ONLY when `usageCount >= 3` across `distinctDays >= 2`.
 * - Strictly filters typos, OTPs, phone numbers, URLs, secrets, and profanity.
 * - Anti-cringe cap: JARVIS may echo at most ONE learned catchphrase every 3–4 turns.
 * - Promotes recurring laugh / valence-spike moments (`laughTriggerCount >= 2`) to `lore_vault`
 *   and computes natural Growth Anniversaries.
 */
object SlangAndLoreEngine {

    const val MIN_USAGE_COUNT_TO_APPROVE = 3
    const val MIN_DISTINCT_DAYS_TO_APPROVE = 2
    const val ANTI_CRINGE_MIN_TURNS_GAP = 3

    private data class SlangSpanMatch(
        val start: Int,
        val endExclusive: Int,
        val phrase: String
    )

    private val CANDIDATE_SLANG_PHRASE_PATTERNS = listOf(
        "scene\\s+set\\s+hai",
        "scene\\s+on\\s+hai",
        "full\\s+scene",
        "full\\s+vibe",
        "ekdum\\s+solid",
        "bilkul\\s+solid",
        "sorted\\s+hai",
        "chill\\s+scene",
        "heavy\\s+scene",
        "pakka\\s+scene",
        "bawaal\\s+hai",
        "op\\s+scene",
        "mast\\s+scene",
        "zyada\\s+hi",
        "bhai\\s+scene",
        "khatarnak\\s+hai",
        "kadak\\s+hai",
        "jhakaas",
        "solid\\s+hai",
        "vibe\\s+hai",
        "no\\s+cap",
        "lowkey",
        "highkey",
        "big\\s+w",
        "massive\\s+w",
        "let'?s\\s+gooo?",
        "cooked\\s+hard",
        "locked\\s+in",
        "clean\\s+af",
        "straight\\s+fire",
        "peak\\s+vibes",
        "zero\\s+chill"
    ).map { pattern -> Regex("\\b($pattern)\\b", RegexOption.IGNORE_CASE) }

    private val BLOCKED_NOISE_REGEX = Regex(
        "(?:https?://|www\\.|\\d{4,}|\\b(?:fuck|fucking|shit|bitch|asshole|madarchod|behenchod|bhosdike|chutiya|gaand|lund|randi|otp|pin|cvv|password)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val LAUGH_OR_LORE_REGEX = Regex(
        "(?:\\b(?:haha+|hehe+|lmao|lmfao|rofl|dead|has\\s+has\\s+ke|pagal\\s+hai\\s+kya|iconic|legendary|inside\\s+joke|yaad\\s+hai\\s+woh|remember\\s+that\\s+time)\\b|😂|🤣)",
        RegexOption.IGNORE_CASE
    )

    private val lock = Any()
    private var turnsSinceJarvisUsedSlang: Int = ANTI_CRINGE_MIN_TURNS_GAP

    fun observeUserUtteranceForSlang(
        db: JarvisAutonomousDatabase,
        userText: String,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<SharedSlangRecord> {
        val clean = userText.trim()
        if (clean.length < 4) return emptyList()
        if (!ConversationalHyperAwarenessEngine.canPersistToEpisodicMemory(clean)) return emptyList()
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(clean)) return emptyList()

        val dayKey = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate().toString()
        val allMatches = mutableListOf<SlangSpanMatch>()
        for (regex in CANDIDATE_SLANG_PHRASE_PATTERNS) {
            regex.findAll(clean).forEach { m ->
                val p = normalizeSlangPhrase(m.value)
                if (isSafeSlangPhrase(p)) {
                    allMatches.add(
                        SlangSpanMatch(
                            start = m.range.first,
                            endExclusive = m.range.last + 1,
                            phrase = p
                        )
                    )
                }
            }
        }
        if (allMatches.isEmpty()) return emptyList()

        // Resolve overlapping phrase spans deterministically by preferring the longest phrase match
        val selectedMatches = mutableListOf<SlangSpanMatch>()
        val sortedByLength = allMatches.sortedWith(
            compareByDescending<SlangSpanMatch> { it.endExclusive - it.start }
                .thenBy { it.start }
        )
        for (candidate in sortedByLength) {
            val overlapsExisting = selectedMatches.any { chosen ->
                candidate.start < chosen.endExclusive && candidate.endExclusive > chosen.start
            }
            if (!overlapsExisting) {
                selectedMatches.add(candidate)
            }
        }
        val foundPhrases = LinkedHashSet<String>()
        selectedMatches.sortedBy { it.start }.forEach { foundPhrases.add(it.phrase) }
        if (foundPhrases.isEmpty()) return emptyList()

        val updatedList = mutableListOf<SharedSlangRecord>()
        for (phrase in foundPhrases) {
            val saved = recordSlangOccurrence(db, phrase, dayKey)
            if (saved != null) updatedList.add(saved)
        }
        return updatedList
    }

    fun recordSlangOccurrence(
        db: JarvisAutonomousDatabase,
        rawPhrase: String,
        dayKey: String
    ): SharedSlangRecord? {
        val phrase = normalizeSlangPhrase(rawPhrase)
        if (!isSafeSlangPhrase(phrase)) return null

        val existing = db.getSharedSlang(phrase)
        val nextCount = (existing?.usageCount ?: 0) + 1
        val nextDistinctDays = when {
            existing == null -> 1
            existing.lastSeenDayKey == dayKey -> existing.distinctDays
            else -> existing.distinctDays + 1
        }
        val approved = nextCount >= MIN_USAGE_COUNT_TO_APPROVE &&
            nextDistinctDays >= MIN_DISTINCT_DAYS_TO_APPROVE

        val record = SharedSlangRecord(
            phrase = phrase,
            usageCount = nextCount,
            distinctDays = nextDistinctDays,
            lastSeenDayKey = dayKey,
            lastUsedByJarvisAt = existing?.lastUsedByJarvisAt ?: 0L,
            approved = approved
        )
        db.upsertSharedSlang(record)
        return record
    }

    fun isSafeSlangPhrase(phrase: String): Boolean {
        val p = phrase.trim()
        if (p.length !in 4..28) return false
        if (BLOCKED_NOISE_REGEX.containsMatchIn(p)) return false
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(p)) return false
        // Reject typo gibberish (no vowels or 4+ identical consecutive chars)
        if (!p.any { it.lowercaseChar() in "aeiou" }) return false
        if (Regex("(.)\\1{3,}").containsMatchIn(p)) return false
        return true
    }

    fun canUseSlangThisTurn(): Boolean = synchronized(lock) {
        turnsSinceJarvisUsedSlang >= ANTI_CRINGE_MIN_TURNS_GAP
    }

    fun recordTurnForAntiCringe(jarvisUsedSlang: Boolean, db: JarvisAutonomousDatabase? = null, usedPhrase: String? = null, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            if (jarvisUsedSlang) {
                turnsSinceJarvisUsedSlang = 0
                if (db != null && !usedPhrase.isNullOrBlank()) {
                    db.markSharedSlangUsedByJarvis(usedPhrase, nowMs)
                }
            } else {
                turnsSinceJarvisUsedSlang++
            }
        }
    }

    fun observeMomentForLoreVault(
        db: JarvisAutonomousDatabase,
        userText: String,
        assistantReply: String = "",
        valenceSpikeDetected: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): LoreVaultRecord? {
        val clean = userText.trim()
        if (clean.length < 10) return null
        if (!ConversationalHyperAwarenessEngine.canPersistToEpisodicMemory(clean)) return null
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(clean)) return null
        if (!valenceSpikeDetected && !LAUGH_OR_LORE_REGEX.containsMatchIn(clean)) return null

        val candidateTitle = clean.take(48).replace(Regex("\\s+"), " ").trim()
        val normTitle = MemoryTopicHasher.normalizeFactKey(candidateTitle)
        if (normTitle.length < 6) return null

        val existing = db.getAllLoreItems().firstOrNull { item ->
            val existingNorm = MemoryTopicHasher.normalizeFactKey(item.loreTitle)
            existingNorm == normTitle || existingNorm.contains(normTitle.take(20)) || normTitle.contains(existingNorm.take(20))
        }
        val epochDay = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate().toEpochDay()
        val updated = if (existing != null) {
            existing.copy(
                laughTriggerCount = existing.laughTriggerCount + 1,
                lastReferencedAt = nowMs
            )
        } else {
            val summary = buildString {
                append(clean.take(120))
                if (assistantReply.isNotBlank()) {
                    append(" -> ")
                    append(DirectedSpeechGate.stripControlTags(assistantReply).take(80))
                }
            }
            LoreVaultRecord(
                id = "lore_${UUID.randomUUID().toString().take(10)}",
                loreTitle = candidateTitle,
                summary = summary,
                laughTriggerCount = 1,
                lastReferencedAt = nowMs,
                anniversaryEpochDay = epochDay
            )
        }
        db.upsertLoreItem(updated)
        return updated
    }

    fun findGrowthAnniversaryHint(
        db: JarvisAutonomousDatabase,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String? {
        val todayEpochDay = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate().toEpochDay()
        val match = db.getAllLoreItems().firstOrNull { lore ->
            val ageDays = todayEpochDay - lore.anniversaryEpochDay
            lore.laughTriggerCount >= 2 && (ageDays == 30L || ageDays == 90L || ageDays == 180L || ageDays == 365L)
        } ?: return null
        return "Growth anniversary: '${match.loreTitle}' started ${FuzzyTimeFormatter.formatCasualFuzzyTime(match.lastReferencedAt, nowMs, zoneId)}."
    }

    private fun normalizeSlangPhrase(raw: String): String {
        return raw.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
    }

    fun clearForTesting() {
        synchronized(lock) {
            turnsSinceJarvisUsedSlang = ANTI_CRINGE_MIN_TURNS_GAP
        }
    }
}

/**
 * JARVIS V4.5 — Multi-Week Story Arc Continuity & Predictive Energy Rhythm / Micro-Ritual Engine.
 */
object StoryArcAndRhythmEngine {

    const val MICRO_RITUAL_ANTI_REPEAT_DAYS = 2L // Strictly >= 48 hours

    private val ONGOING_ARC_REGEX = Regex(
        "(?:\\b(?:working\\s+on|preparing\\s+for|studying\\s+for|building|training\\s+for|interview|exam|project|startup|gym\\s+streak|diet\\s+plan|shifting\\s+to|learning|internship|placement|thesis|app\\s+ban)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val RESOLVED_ARC_REGEX = Regex(
        "(?:\\b(?:finished|completed|cracked\\s+it|passed|got\\s+selected|done\\s+with|shipped\\s+it|ho\\s+gaya\\s+finally|khatam\\s+ho\\s+gaya|submitted\\s+finally)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val RITUAL_HINTS = listOf(
        "chai" to "chai_break_ritual",
        "coffee" to "coffee_ritual",
        "gym" to "gym_session_ritual",
        "walk" to "evening_walk_ritual",
        "study" to "focus_study_ritual",
        "coding" to "late_night_coding_ritual",
        "music" to "chill_music_ritual"
    )

    fun observeTurnForStoryArc(
        db: JarvisAutonomousDatabase,
        userText: String,
        nowMs: Long = System.currentTimeMillis()
    ): ActiveStoryArcRecord? {
        val clean = userText.trim()
        if (clean.length < 12) return null
        if (!ConversationalHyperAwarenessEngine.canPersistToEpisodicMemory(clean)) return null
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(clean)) return null

        val activeArcs = db.getActiveStoryArcs(nowMs, ActiveStoryArcRecord.MAX_ACTIVE_ARCS)
        val normClean = MemoryTopicHasher.normalizeFactKey(clean)

        // Check if updating or resolving an existing active arc
        val matchingArc = activeArcs.firstOrNull { arc ->
            val arcWords = MemoryTopicHasher.normalizeFactKey(arc.arcTitle)
                .split(" ")
                .filter { it.length >= 4 }
            arcWords.isNotEmpty() && arcWords.any { normClean.contains(it) }
        }
        if (matchingArc != null) {
            val nextStatus = if (RESOLVED_ARC_REGEX.containsMatchIn(clean)) {
                StoryArcStatus.RESOLVED
            } else {
                StoryArcStatus.ONGOING
            }
            val updated = matchingArc.copy(
                status = nextStatus,
                latestUpdate = clean.take(200),
                updatedAt = nowMs
            )
            db.upsertStoryArc(updated)
            return updated
        }

        // Only open a new arc if it matches multi-week life/goal signals and respects max 3 active cap
        if (!ONGOING_ARC_REGEX.containsMatchIn(clean)) return null
        if (activeArcs.size >= ActiveStoryArcRecord.MAX_ACTIVE_ARCS) {
            // Archive oldest stale arc only if already older than 7 days; otherwise keep top 3 clean
            val oldest = activeArcs.minByOrNull { it.updatedAt }
            if (oldest != null && (nowMs - oldest.updatedAt) >= 7L * 24L * 3600_000L) {
                db.upsertStoryArc(oldest.copy(status = StoryArcStatus.STALLED))
            } else {
                return null
            }
        }

        val title = clean.take(64).replace(Regex("\\s+"), " ").trim()
        val created = ActiveStoryArcRecord(
            id = "arc_${UUID.randomUUID().toString().take(10)}",
            arcTitle = title,
            status = StoryArcStatus.ONGOING,
            latestUpdate = clean.take(200),
            updatedAt = nowMs
        )
        db.upsertStoryArc(created)
        return created
    }

    /**
     * Records a passive 0..23 hour energy sample and optional micro-ritual tag.
     */
    fun recordEnergySample(
        db: JarvisAutonomousDatabase,
        userText: String,
        energyScore: Float,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): RhythmPatternRecord {
        val hour = Instant.ofEpochMilli(nowMs).atZone(zoneId).hour
        val existing = db.getRhythmPattern(hour)
        val count = (existing?.sampleCount ?: 0) + 1
        val prevAvg = existing?.avgEnergyScore ?: energyScore
        val nextAvg = ((prevAvg * (count - 1)) + energyScore.coerceIn(0f, 100f)) / count.toFloat()

        val lower = userText.lowercase(Locale.ROOT)
        val detectedRitual = RITUAL_HINTS.firstOrNull { lower.contains(it.first) }?.second
            ?: existing?.ritualTag

        val record = RhythmPatternRecord(
            hourBucket = hour,
            avgEnergyScore = nextAvg.coerceIn(0f, 100f),
            sampleCount = count,
            ritualTag = detectedRitual,
            lastRitualFiredEpochDay = existing?.lastRitualFiredEpochDay ?: 0L,
            updatedAt = nowMs
        )
        db.upsertRhythmPattern(record)
        return record
    }

    /**
     * Returns an optional micro-ritual cue for the current hour ONLY if:
     * - `sampleCount >= 3` and `ritualTag != null`
     * - Last fired >= 48 hours ago (strict anti-repeat guard)
     */
    fun getEligibleMicroRitualCue(
        db: JarvisAutonomousDatabase,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        markAsFired: Boolean = false
    ): String {
        val zdt = Instant.ofEpochMilli(nowMs).atZone(zoneId)
        val hour = zdt.hour
        val todayEpochDay = zdt.toLocalDate().toEpochDay()
        val pattern = db.getRhythmPattern(hour) ?: return ""
        val ritual = pattern.ritualTag?.takeIf { it.isNotBlank() } ?: return ""
        if (pattern.sampleCount < 3) return ""
        if (pattern.lastRitualFiredEpochDay > 0L &&
            (todayEpochDay - pattern.lastRitualFiredEpochDay) < MICRO_RITUAL_ANTI_REPEAT_DAYS
        ) {
            return ""
        }
        if (markAsFired) {
            db.upsertRhythmPattern(pattern.copy(lastRitualFiredEpochDay = todayEpochDay, updatedAt = nowMs))
        }
        val energyHint = when {
            pattern.avgEnergyScore < 42f -> "usually low-energy right now"
            pattern.avgEnergyScore > 72f -> "usually high-energy right now"
            else -> "steady pace right now"
        }
        return "Usual ${ritual.replace('_', ' ')} window ($energyHint)"
    }
}

/**
 * JARVIS V4.5 + V7 Wave 5 (Layer 6B) — Playful Friendly Bets & Persistent Non-Monetary Challenges Engine.
 *
 * Hard Caps & Safety Locks:
 * - Hard real-money / gambling blocklist before `PROPOSED` (₹, rs, inr, rupee, paisa, taka, bdt, usd, dollar, cash, upi, paytm, gpay, phonepe, satta, casino, dream11, etc.).
 * - Wave 5 concurrent `ACTIVE` cap: max 3 active bets (`Layer6Thresholds.MAX_WAVE5_ACTIVE_BETS = 3`).
 * - Wave 5 proposal cooldown: 6–12h (default 8h).
 * - Lifecycle: `PROPOSED -> ACTIVE -> WON_BY_JARVIS / WON_BY_USER / DRAW / EXPIRED` (plus legacy `WON`/`LOST`).
 * - Strictly blocked (eligibility = false, surfacing = suppressed) on `P1–P3`, `SADNESS_EMPATHY_LOCK`, `DEEP_EMPATHY`,
 *   `antiFixItMode`, `hurtScore > 15.0f`, `acousticStress >= 0.55f`, `Wingman Shield`, `SilentHoldMuteController`, `Quiet Hours`, or active calls.
 */
object FriendlyBetsEngine {

    const val MIN_BOND_STAGE = 2
    const val MIN_NEW_BET_COOLDOWN_MS = 24L * 3600_000L
    const val MAX_WAVE5_ACTIVE_BETS = Layer6Thresholds.MAX_WAVE5_ACTIVE_BETS

    private val BET_PROPOSAL_REGEX = Regex(
        "(?:\\b(?:bet\\s+laga|shart\\s+laga|challenge\\s+hai|bet\\s+you|pakka\\s+kar\\s+loonga|aaj\\s+raat\\s+tak\\s+khatam|i\\s+bet\\s+i\\s+can|bet\\s+kar|baji\\s+dhor)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val BET_WIN_REGEX = Regex(
        "(?:\\b(?:kar\\s+diya|jeet\\s+gaya|won\\s+the\\s+bet|finished\\s+it|done\\s+bhai|challenge\\s+done|shart\\s+jeet|jite\\s+gechi)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val BET_LOSS_REGEX = Regex(
        "(?:\\b(?:haar\\s+gaya|nahi\\s+ho\\s+paya|lost\\s+the\\s+bet|couldn'?t\\s+do\\s+it|give\\s+up|here\\s+gechi)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val REAL_MONEY_GAMBLING_REGEX = Regex(
        "(?:₹|\\$|\\b(?:rs|inr|rupee|rupees|paisa|paise|taka|bdt|usd|dollar|dollars|cash|upi|paytm|gpay|phonepe|satta|casino|dream11|mpl|rummy|poker|stake\\s+money|bet\\s+money|real\\s+money|wager\\s+money|paise\\s+ki\\s+shart|taka\\s+baji|gamble|gambling|betting\\s+app)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val surfacedBetIdsThisSession = LinkedHashSet<String>()
    private val sessionLock = Any()

    fun containsRealMoneyOrGambling(text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        return REAL_MONEY_GAMBLING_REGEX.containsMatchIn(clean)
    }

    /**
     * Wave 5 full shield & cooldown eligibility check.
     */
    fun evaluateBetEligibility(
        db: JarvisAutonomousDatabase,
        bondStage: Int,
        dominantDrive: DominantInternalDrive = DominantInternalDrive.NONE,
        antiFixItMode: Boolean = EmpathyListeningLock.currentState.antiFixItMode,
        sadnessLockActive: Boolean = false,
        hurtScore: Float = 0f,
        acousticStress: Float = 0f,
        wingmanShieldActive: Boolean = SocialContextShield.isActive(),
        silentHoldActive: Boolean = false,
        quietHoursActive: Boolean = false,
        activeCall: Boolean = false,
        isPriorityP1ToP3Active: Boolean = false,
        proposalCooldownMs: Long = Layer6Thresholds.DEFAULT_BET_PROPOSAL_COOLDOWN_MS,
        nowMs: Long = System.currentTimeMillis()
    ): BetEligibilityDecision {
        val boundedCooldown = proposalCooldownMs.coerceIn(
            Layer6Thresholds.MIN_BET_PROPOSAL_COOLDOWN_MS,
            Layer6Thresholds.MAX_BET_PROPOSAL_COOLDOWN_MS
        )
        expireStaleBets(db, nowMs)

        val activeCount = db.getActiveFriendlyBets(limit = 10).size
        val latestCreated = db.getLatestFriendlyBetCreatedAt()
        val elapsedSinceLast = if (latestCreated > 0L) (nowMs - latestCreated).coerceAtLeast(0L) else boundedCooldown
        val cooldownRem = if (latestCreated > 0L && elapsedSinceLast < boundedCooldown) {
            boundedCooldown - elapsedSinceLast
        } else {
            0L
        }

        val blocked = when {
            isPriorityP1ToP3Active -> "p1_p3_priority_lock"
            sadnessLockActive || dominantDrive == DominantInternalDrive.DEEP_EMPATHY -> "sadness_empathy_lock"
            antiFixItMode -> "anti_fix_it_empathy_lock"
            hurtScore > Layer6Thresholds.LAYER6_HURT_THRESHOLD -> "hurt_threshold_blocked"
            acousticStress >= Layer6Thresholds.LAYER6_ACOUSTIC_STRESS_THRESHOLD -> "acoustic_stress_blocked"
            wingmanShieldActive -> "wingman_shield_active"
            silentHoldActive -> "silent_hold_active"
            quietHoursActive -> "quiet_hours_active"
            activeCall -> "active_call_blocked"
            bondStage < MIN_BOND_STAGE -> "stage_below_2"
            activeCount >= MAX_WAVE5_ACTIVE_BETS -> "max_active_bets_reached"
            cooldownRem > 0L -> "bet_proposal_cooldown_active"
            else -> ""
        }

        return BetEligibilityDecision(
            eligible = blocked.isEmpty(),
            blockedReason = blocked,
            activeCount = activeCount,
            maxActiveCap = MAX_WAVE5_ACTIVE_BETS,
            cooldownRemainingMs = cooldownRem
        )
    }

    /**
     * Proposes a new friendly non-monetary bet into `PROPOSED` state after checking real-money
     * blocklist, secret filter, active <= 3 cap, 6-12h proposal cooldown, and all safety shields.
     */
    fun proposeBet(
        db: JarvisAutonomousDatabase,
        topic: String,
        jarvisPrediction: String,
        userStance: String,
        funStake: String,
        bondStage: Int,
        checkAfterMs: Long,
        dominantDrive: DominantInternalDrive = DominantInternalDrive.NONE,
        antiFixItMode: Boolean = EmpathyListeningLock.currentState.antiFixItMode,
        sadnessLockActive: Boolean = false,
        hurtScore: Float = 0f,
        acousticStress: Float = 0f,
        wingmanShieldActive: Boolean = SocialContextShield.isActive(nowMs = System.currentTimeMillis()),
        silentHoldActive: Boolean = false,
        quietHoursActive: Boolean = false,
        activeCall: Boolean = false,
        isPriorityP1ToP3Active: Boolean = false,
        proposalCooldownMs: Long = Layer6Thresholds.DEFAULT_BET_PROPOSAL_COOLDOWN_MS,
        nowMs: Long = System.currentTimeMillis()
    ): BetProposalResult {
        val cleanTopic = ZeroCreepinessSanitizer.sanitize(topic, fallbackIfUnsafe = topic.trim()).take(180)
        val cleanPred = ZeroCreepinessSanitizer.sanitize(jarvisPrediction, fallbackIfUnsafe = jarvisPrediction.trim()).take(180)
        val cleanStance = ZeroCreepinessSanitizer.sanitize(userStance, fallbackIfUnsafe = userStance.trim()).take(180)
        val cleanStake = ZeroCreepinessSanitizer.sanitize(funStake, fallbackIfUnsafe = funStake.trim()).take(140)
            .ifBlank { "bragging rights" }

        if (cleanTopic.length < 4) {
            return BetProposalResult(accepted = false, rejectedReason = "topic_too_short")
        }
        val combined = "$topic $jarvisPrediction $userStance $funStake"
        if (containsRealMoneyOrGambling(combined)) {
            return BetProposalResult(accepted = false, rejectedReason = "real_money_gambling_blocked")
        }
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(combined)) {
            return BetProposalResult(accepted = false, rejectedReason = "private_secret_blocked")
        }

        val eligibility = evaluateBetEligibility(
            db = db,
            bondStage = bondStage,
            dominantDrive = dominantDrive,
            antiFixItMode = antiFixItMode,
            sadnessLockActive = sadnessLockActive,
            hurtScore = hurtScore,
            acousticStress = acousticStress,
            wingmanShieldActive = wingmanShieldActive,
            silentHoldActive = silentHoldActive,
            quietHoursActive = quietHoursActive,
            activeCall = activeCall,
            isPriorityP1ToP3Active = isPriorityP1ToP3Active,
            proposalCooldownMs = proposalCooldownMs,
            nowMs = nowMs
        )
        if (!eligibility.eligible) {
            return BetProposalResult(accepted = false, rejectedReason = eligibility.blockedReason)
        }

        val id = "bet_${UUID.randomUUID().toString().take(10)}"
        val resolvedCheckAfter = checkAfterMs.coerceAtLeast(nowMs + 15L * 60_000L)
        val summary = "$cleanTopic (Stake: $cleanStake)".take(195)
        val record = FriendlyBetRecord(
            id = id,
            betSummary = summary,
            targetCheckTimeMillis = resolvedCheckAfter,
            status = FriendlyBetStatus.PROPOSED,
            createdAt = nowMs,
            betId = id,
            topic = cleanTopic,
            jarvisPrediction = cleanPred,
            userStance = cleanStance,
            funStake = cleanStake,
            checkAfterMs = resolvedCheckAfter
        )
        db.upsertFriendlyBet(record)
        return BetProposalResult(accepted = true, record = record)
    }

    fun acceptBet(
        db: JarvisAutonomousDatabase,
        betId: String,
        nowMs: Long = System.currentTimeMillis(),
        sadnessLockActive: Boolean = false,
        hurtScore: Float = 0f,
        acousticStress: Float = 0f,
        wingmanShieldActive: Boolean = SocialContextShield.isActive(nowMs),
        silentHoldActive: Boolean = false,
        quietHoursActive: Boolean = false,
        activeCall: Boolean = false,
        isPriorityP1ToP3Active: Boolean = false
    ): FriendlyBetRecord? {
        if (sadnessLockActive || hurtScore > Layer6Thresholds.LAYER6_HURT_THRESHOLD ||
            acousticStress >= Layer6Thresholds.LAYER6_ACOUSTIC_STRESS_THRESHOLD ||
            wingmanShieldActive || silentHoldActive || quietHoursActive || activeCall || isPriorityP1ToP3Active
        ) {
            return null
        }
        val existing = db.getFriendlyBetById(betId) ?: return null
        if (existing.status != FriendlyBetStatus.PROPOSED && existing.status != FriendlyBetStatus.ACTIVE) {
            return null
        }
        if (existing.status == FriendlyBetStatus.PROPOSED &&
            db.getActiveFriendlyBets(limit = 10).size >= MAX_WAVE5_ACTIVE_BETS
        ) {
            return null
        }
        val activated = existing.copy(status = FriendlyBetStatus.ACTIVE)
        db.upsertFriendlyBet(activated)
        return activated
    }

    fun resolveBet(
        db: JarvisAutonomousDatabase,
        betId: String,
        outcome: FriendlyBetStatus,
        nowMs: Long = System.currentTimeMillis()
    ): FriendlyBetRecord? {
        if (outcome == FriendlyBetStatus.PROPOSED || outcome == FriendlyBetStatus.ACTIVE) {
            return null
        }
        val existing = db.getFriendlyBetById(betId) ?: return null
        val resolved = existing.copy(status = outcome)
        db.upsertFriendlyBet(resolved)
        return resolved
    }

    fun expireStaleBets(
        db: JarvisAutonomousDatabase,
        nowMs: Long = System.currentTimeMillis(),
        proposedTtlMs: Long = 12L * 3600_000L,
        activeGraceAfterCheckMs: Long = 24L * 3600_000L
    ): Int {
        var expiredCount = 0
        db.getProposedFriendlyBets(limit = 20).forEach { bet ->
            if (bet.createdAt > 0L && (nowMs - bet.createdAt) >= proposedTtlMs) {
                db.updateFriendlyBetStatus(bet.effectiveBetId(), FriendlyBetStatus.EXPIRED)
                expiredCount++
            }
        }
        db.getActiveFriendlyBets(limit = 20).forEach { bet ->
            val checkAt = bet.effectiveCheckAfterMs()
            if (checkAt > 0L && nowMs > (checkAt + activeGraceAfterCheckMs)) {
                db.updateFriendlyBetStatus(bet.effectiveBetId(), FriendlyBetStatus.EXPIRED)
                expiredCount++
            }
        }
        return expiredCount
    }

    /**
     * Returns at most ONE due `ACTIVE` friendly bet callback cue for natural mention on the next
     * calm casual turn (Confirmed Decision 1). Unconditionally suppressed when ANY safety lock is active.
     */
    fun collectDueBetCallback(
        db: JarvisAutonomousDatabase,
        nowMs: Long = System.currentTimeMillis(),
        language: com.jarvis.assistant.data.AssistantLanguage = com.jarvis.assistant.data.AssistantLanguage.HINGLISH,
        sadnessLockActive: Boolean = false,
        dominantDrive: DominantInternalDrive = DominantInternalDrive.NONE,
        antiFixItMode: Boolean = EmpathyListeningLock.currentState.antiFixItMode,
        hurtScore: Float = 0f,
        acousticStress: Float = 0f,
        wingmanShieldActive: Boolean = SocialContextShield.isActive(nowMs),
        silentHoldActive: Boolean = false,
        quietHoursActive: Boolean = false,
        activeCall: Boolean = false,
        isPriorityP1ToP3Active: Boolean = false,
        markSurfacedInSession: Boolean = true
    ): DueBetSurfaceCue? {
        if (isPriorityP1ToP3Active ||
            sadnessLockActive ||
            dominantDrive == DominantInternalDrive.DEEP_EMPATHY ||
            antiFixItMode ||
            hurtScore > Layer6Thresholds.LAYER6_HURT_THRESHOLD ||
            acousticStress >= Layer6Thresholds.LAYER6_ACOUSTIC_STRESS_THRESHOLD ||
            wingmanShieldActive ||
            silentHoldActive ||
            quietHoursActive ||
            activeCall
        ) {
            return null
        }

        val dueBets = db.getDueFriendlyBets(nowMs = nowMs, limit = 5)
        val chosen = synchronized(sessionLock) {
            dueBets.firstOrNull { it.effectiveBetId() !in surfacedBetIdsThisSession }
        } ?: return null

        val topicText = chosen.effectiveTopic().take(100)
        val stakeText = chosen.funStake.ifBlank { "bragging rights" }.take(60)
        val predText = chosen.jarvisPrediction.take(80)
        val rawHint = when (language) {
            com.jarvis.assistant.data.AssistantLanguage.HINGLISH -> buildString {
                append("Waise hamari '$topicText' wali friendly shart check karne ka time ho gaya hai")
                if (predText.isNotEmpty()) append(" (maine kaha tha: $predText)")
                append(" — kaun jeeta, $stakeText ready?")
            }
            com.jarvis.assistant.data.AssistantLanguage.BENGLISH -> buildString {
                append("Achha amader '$topicText' niye friendly baji tar time kintu hoye geche")
                if (predText.isNotEmpty()) append(" (ami bolechilam: $predText)")
                append(" — ke jitlo, $stakeText ki obostha?")
            }
            com.jarvis.assistant.data.AssistantLanguage.ENGLISH -> buildString {
                append("By the way, it's time to check our friendly bet on '$topicText'")
                if (predText.isNotEmpty()) append(" (I called: $predText)")
                append(" — who won, $stakeText on the line?")
            }
        }
        val cleanHint = ZeroCreepinessSanitizer.sanitize(rawHint, fallbackIfUnsafe = "Time to check in on our friendly bet: $topicText")
        if (cleanHint.isEmpty()) return null

        if (markSurfacedInSession) {
            synchronized(sessionLock) {
                surfacedBetIdsThisSession.add(chosen.effectiveBetId())
            }
        }
        return DueBetSurfaceCue(bet = chosen, callbackHint = cleanHint)
    }

    fun clearSessionSurfacingForTesting() {
        synchronized(sessionLock) {
            surfacedBetIdsThisSession.clear()
        }
    }

    // =========================================================================
    // V4.5 Legacy Compatibility APIs (kept 100% intact for V4.5 & tests)
    // =========================================================================

    fun canCreateNewBet(
        db: JarvisAutonomousDatabase,
        bondStage: Int,
        dominantDrive: DominantInternalDrive = DominantInternalDrive.NONE,
        antiFixItMode: Boolean = EmpathyListeningLock.currentState.antiFixItMode,
        socialShieldActive: Boolean = SocialContextShield.isActive(),
        nowMs: Long = System.currentTimeMillis()
    ): Pair<Boolean, String> {
        if (bondStage < MIN_BOND_STAGE) return false to "stage_below_2"
        if (socialShieldActive) return false to "wingman_shield_active"
        if (dominantDrive == DominantInternalDrive.DEEP_EMPATHY || antiFixItMode) {
            return false to "deep_empathy_or_stress_blocked"
        }
        val active = db.getActiveFriendlyBet()
        if (active != null) {
            if (active.targetCheckTimeMillis > 0L && nowMs > active.targetCheckTimeMillis + 12L * 3600_000L) {
                db.updateFriendlyBetStatus(active.id, FriendlyBetStatus.EXPIRED)
            } else {
                return false to "active_bet_already_exists"
            }
        }
        val latestCreated = db.getLatestFriendlyBetCreatedAt()
        if (latestCreated > 0L && (nowMs - latestCreated) < MIN_NEW_BET_COOLDOWN_MS) {
            return false to "24h_bet_cooldown_active"
        }
        return true to "allowed"
    }

    fun tryCreateBet(
        db: JarvisAutonomousDatabase,
        betSummary: String,
        bondStage: Int,
        targetCheckTimeMillis: Long,
        dominantDrive: DominantInternalDrive = DominantInternalDrive.NONE,
        antiFixItMode: Boolean = EmpathyListeningLock.currentState.antiFixItMode,
        socialShieldActive: Boolean = SocialContextShield.isActive(),
        nowMs: Long = System.currentTimeMillis()
    ): FriendlyBetRecord? {
        val clean = betSummary.trim().take(180)
        if (clean.length < 6) return null
        if (containsRealMoneyOrGambling(clean)) return null
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(clean)) return null
        val (allowed, _) = canCreateNewBet(
            db = db,
            bondStage = bondStage,
            dominantDrive = dominantDrive,
            antiFixItMode = antiFixItMode,
            socialShieldActive = socialShieldActive,
            nowMs = nowMs
        )
        if (!allowed) return null

        val id = "bet_${UUID.randomUUID().toString().take(10)}"
        val resolvedCheck = targetCheckTimeMillis.coerceAtLeast(nowMs + 15L * 60_000L)
        val record = FriendlyBetRecord(
            id = id,
            betSummary = clean,
            targetCheckTimeMillis = resolvedCheck,
            status = FriendlyBetStatus.ACTIVE,
            createdAt = nowMs,
            betId = id,
            topic = clean,
            funStake = "bragging rights",
            checkAfterMs = resolvedCheck
        )
        db.upsertFriendlyBet(record)
        return record
    }

    fun observeTurnForBetLifecycle(
        db: JarvisAutonomousDatabase,
        userText: String,
        bondStage: Int,
        dominantDrive: DominantInternalDrive = DominantInternalDrive.NONE,
        antiFixItMode: Boolean = EmpathyListeningLock.currentState.antiFixItMode,
        socialShieldActive: Boolean = SocialContextShield.isActive(),
        nowMs: Long = System.currentTimeMillis()
    ): FriendlyBetRecord? {
        val clean = userText.trim()
        if (clean.isEmpty()) return null
        val active = db.getActiveFriendlyBet()
        if (active != null) {
            if (BET_WIN_REGEX.containsMatchIn(clean)) {
                db.updateFriendlyBetStatus(active.id, FriendlyBetStatus.WON)
                return active.copy(status = FriendlyBetStatus.WON)
            }
            if (BET_LOSS_REGEX.containsMatchIn(clean)) {
                db.updateFriendlyBetStatus(active.id, FriendlyBetStatus.LOST)
                return active.copy(status = FriendlyBetStatus.LOST)
            }
            return null
        }

        if (BET_PROPOSAL_REGEX.containsMatchIn(clean) && !containsRealMoneyOrGambling(clean)) {
            return tryCreateBet(
                db = db,
                betSummary = clean,
                bondStage = bondStage,
                targetCheckTimeMillis = nowMs + 6L * 3600_000L,
                dominantDrive = dominantDrive,
                antiFixItMode = antiFixItMode,
                socialShieldActive = socialShieldActive,
                nowMs = nowMs
            )
        }
        return null
    }
}

/**
 * JARVIS V4.5 — Mutual Growth Reflection Engine (Stage >= 2).
 *
 * Tracks authentic ways JARVIS's own habits/style evolved from talking with the user
 * (max 12 rolling Zero-Leak entries) and surfaces a reflection at most ONCE per 7 days.
 */
object MutualGrowthEngine {

    const val MIN_BOND_STAGE = 2

    private val GROWTH_SIGNAL_REGEX = Regex(
        "(?:\\b(?:straight\\s+bol|short\\s+mein\\s+bol|seedha\\s+bata|don'?t\\s+lecture|lecture\\s+mat\\s+de|funny\\s+ban|zyada\\s+formal\\s+mat|chill\\s+baat\\s+kar|i\\s+prefer\\s+direct|tu\\s+ekdum\\s+mere\\s+jaisa)\\b)",
        RegexOption.IGNORE_CASE
    )

    fun observeTurnForMutualGrowth(
        db: JarvisAutonomousDatabase,
        userText: String,
        bondStage: Int,
        nowMs: Long = System.currentTimeMillis()
    ): MutualGrowthRecord? {
        if (bondStage < MIN_BOND_STAGE) return null
        val clean = userText.trim()
        if (clean.length < 10) return null
        if (!ConversationalHyperAwarenessEngine.canPersistToEpisodicMemory(clean)) return null
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(clean)) return null
        if (!GROWTH_SIGNAL_REGEX.containsMatchIn(clean)) return null

        val lower = clean.lowercase(Locale.ROOT)
        val traitShift = when {
            lower.contains("short") || lower.contains("seedha") || lower.contains("direct") ->
                "Learned to keep things crisp and direct instead of over-explaining"
            lower.contains("lecture") ->
                "Learned to just listen warmly instead of jumping into advice mode"
            lower.contains("formal") || lower.contains("chill") ->
                "Dropped stiff formality and relaxed into natural easygoing banter"
            else ->
                "Adapted tone and timing from real conversations together"
        }

        val record = MutualGrowthRecord(
            id = "growth_${UUID.randomUUID().toString().take(10)}",
            traitShiftSummary = traitShift,
            triggerContext = clean.take(120),
            createdAtMillis = nowMs,
            lastMentionedAtMillis = 0L
        )
        db.insertMutualGrowthEntry(record)
        return record
    }

    fun getEligibleReflectionForPrompt(
        db: JarvisAutonomousDatabase,
        bondStage: Int,
        nowMs: Long = System.currentTimeMillis(),
        markMentioned: Boolean = false
    ): MutualGrowthRecord? {
        if (bondStage < MIN_BOND_STAGE) return null
        val eligible = db.getEligibleMutualGrowthReflection(nowMs) ?: return null
        if (markMentioned) {
            db.markMutualGrowthMentioned(eligible.id, nowMs)
        }
        return eligible
    }
}
