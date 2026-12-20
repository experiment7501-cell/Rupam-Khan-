package com.jarvis.assistant.hyperawareness

import kotlin.math.abs

enum class EmotionalBeatRole(val wireValue: String) {
    OPEN_HOOK("OPEN_HOOK"),
    CORE_SHIFT("CORE_SHIFT"),
    GROUNDED_TURN("GROUNDED_TURN"),
    SOFT_LANDING("SOFT_LANDING")
}

data class EmotionalBeat(
    val beatIndex: Int,
    val role: EmotionalBeatRole,
    val valence: Float,     // [-1.0, +1.0]
    val arousal: Float,     // [-1.0, +1.0]
    val dominance: Float,   // [-1.0, +1.0]
    val rareExpressiveHint: String = ""
)

data class EmotionalArcPlan(
    val beatCount: Int,
    val beats: List<EmotionalBeat>,
    val sadnessEmpathyLock: Boolean,
    val witGainCeiling: Float,              // 0.0f when SADNESS_EMPATHY_LOCK or stress vetoed
    val allowSilverLining: Boolean,         // Strictly false under SADNESS_EMPATHY_LOCK
    val enableAffectiveDialog: Boolean = true,
    val maxIntraTurnStepDelta: Float,
    val rareExpressiveUsed: String = ""
)

/**
 * JARVIS V7 Wave 3 — Extreme Layer 1: `EmotionalArcDirector`.
 *
 * Plans 2-, 3-, or 4-beat intra-turn trajectories in continuous 3D affective space
 * (`Valence x Arousal x Dominance`, each strictly `[-1.0, +1.0]`) with smooth transitions
 * (`maxDeltaPerBeat <= 0.45f`), while enforcing instant **Turn-1 `SADNESS_EMPATHY_LOCK`**:
 * - Immediate drop on Turn 1 to `Valence [-0.85, -0.55]`, `Arousal [-0.70, -0.45]`,
 *   `Dominance [-0.30, 0.0]`.
 * - Forces `witGainCeiling = 0.0f`, forbids toxic silver-lining cheerleading.
 * - Throttles overt expressives (chuckle / soft sigh / breathy surprise) so they remain
 *   rare and genuinely earned.
 */
object EmotionalArcDirector {

    const val MAX_DELTA_PER_BEAT = 0.45f
    const val EXPRESSIVE_COOLDOWN_TURNS = 3
    const val MAX_ACTIVE_ARCS = 3

    private val TRIVIAL_GREETING_REGEX = Regex(
        "^(?:hi+|hello+|hey+|haan+|han+|hm+|hmm+|ok+|okay+|acha+|achha+|theek\\s+hai|yo+|sup|good\\s+(?:morning|evening|night)|नमस्ते|हाँ|हां|ঠিক\\s*আছে|হ্যাঁ|হ্যালো)[!.?\\s]*$",
        RegexOption.IGNORE_CASE
    )

    private val SADNESS_TURN1_REGEX = Regex(
        "(?:\\b(?:" +
            "(?:so|very|really)\\s+sad|feel\\s+(?:so|very|really|super|pretty|quite)?\\s*sad|i\\s+am\\s+sad|i'?m\\s+sad|heartbroken|crying|tears|" +
            "depressed|hopeless|feel\\s+empty|so\\s+alone|lonely|broken\\s+inside|sad\\s+and\\s+(?:broken|empty|lost|exhausted)|grief|" +
            "can'?t\\s+stop\\s+crying|miss\\s+(?:him|her|them|mom|dad)|failed\\s+everything|" +
            "rona\\s+aa|ro\\s+raha|toot\\s+gaya|bohot\\s+bura\\s+lag|bahut\\s+bura\\s+lag|" +
            "akela\\s+hoon|akela\\s+lag|sab\\s+khatam|mann\\s+bohot\\s+bhaari|dukh\\s+ho|" +
            "khub\\s+kosto|mon\\s+kharap|eka\\s+lagche|kanna\\s+pacchi|bhenge\\s+porechi" +
            ")\\b)|" +
            "(?:रोना\\s*आ|टूट\\s*गया|टूट\\s*गयी|बहुत\\s*(?:दुख|उदास)|दुखी|उदास\\s*हूँ|मन\\s*(?:बहुत|काफी|काफ़ी|थोड़ा)?\\s*(?:उदास|दुखी|भारी)|सब\\s*खत्म|" +
            "খুব\\s*কষ্ট|মন\\s*(?:টা\\s*)?(?:(?:খুব|অনেক|ভীষণ|একদম|বড্ড)\\s+)?খারাপ|কান্না\\s*পাচ্ছে|ভেঙে\\s*পড়েছি|একা\\s*লাগছে)",
        RegexOption.IGNORE_CASE
    )

    private val GENUINE_PEAK_MOMENT_REGEX = Regex(
        "(?:\\b(?:" +
            "won|cracked|got\\s+the\\s+job|selected|launched|shipped|hilarious|lmao|haha{2,}|" +
            "no\\s+way|seriously\\?!|jeeta|kamaal|maza\\s+aa\\s+gaya" +
            ")\\b|(?:जीत\\s*गया|कमाल|জিতেছি|দারুণ)|!{2,})",
        RegexOption.IGNORE_CASE
    )

    data class MultiTurnArcEntry(
        val id: String,
        val label: String,
        val valenceNorm: Float,
        val arousalNorm: Float,
        val turnsSustained: Int,
        val openedAtMs: Long,
        val updatedAtMs: Long,
        val resolved: Boolean = false
    )

    private val lock = Any()
    private val activeArcEntries = mutableListOf<MultiTurnArcEntry>()
    private var turnsSinceLastExpressive: Int = EXPRESSIVE_COOLDOWN_TURNS
    private var lastExpressiveKind: String = ""
    @Volatile
    private var latestUserEmotionSignal: String = ""
    @Volatile
    private var latestModelEmotionSignal: String = ""
    @Volatile
    private var lastEmotionSignalAtMs: Long = 0L

    fun getActiveArcsSnapshot(): List<MultiTurnArcEntry> = synchronized(lock) {
        activeArcEntries.filter { !it.resolved }.toList()
    }

    fun getActiveArcLabels(): List<String> = synchronized(lock) {
        activeArcEntries.filter { !it.resolved }.map { "${it.label}(${it.turnsSustained}t)" }
    }

    private fun updateMultiTurnArcsLocked(
        cleanText: String,
        sadnessLock: Boolean,
        targetV: Float,
        targetA: Float,
        hurtScore: Float,
        nowMs: Long
    ) {
        // Hysteresis: ignore trivial greetings/acknowledgements so arcs don't flicker
        if (cleanText.isEmpty() || TRIVIAL_GREETING_REGEX.matches(cleanText)) {
            return
        }
        val candidateLabel = when {
            sadnessLock -> "EMPATHY_SUPPORT"
            hurtScore >= 25f -> "HURT_REPAIR"
            targetV >= 0.35f && targetA >= 0.25f -> "JOY_MOMENTUM"
            targetV <= -0.25f -> "LOW_MOOD_CARE"
            else -> ""
        }
        if (candidateLabel.isEmpty()) {
            // Gradually resolve aged arcs on neutral substantial turns
            val it = activeArcEntries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (nowMs - e.updatedAtMs > 6L * 3600_000L) {
                    it.remove()
                }
            }
            return
        }
        val existingIdx = activeArcEntries.indexOfFirst { !it.resolved && it.label == candidateLabel }
        if (existingIdx >= 0) {
            val prev = activeArcEntries[existingIdx]
            activeArcEntries[existingIdx] = prev.copy(
                valenceNorm = targetV,
                arousalNorm = targetA,
                turnsSustained = prev.turnsSustained + 1,
                updatedAtMs = nowMs
            )
        } else {
            activeArcEntries.add(
                MultiTurnArcEntry(
                    id = "${candidateLabel}_${nowMs}",
                    label = candidateLabel,
                    valenceNorm = targetV,
                    arousalNorm = targetA,
                    turnsSustained = 1,
                    openedAtMs = nowMs,
                    updatedAtMs = nowMs
                )
            )
            // Keep strictly capped at MAX_ACTIVE_ARCS (drop oldest)
            while (activeArcEntries.size > MAX_ACTIVE_ARCS) {
                activeArcEntries.removeAt(0)
            }
        }
    }

    /**
     * Ingests internal emotion labels stripped by `LiveTranscriptSanitizer` (never displayed or spoken).
     * Drives subtle Orb/arc bias with smooth natural decay.
     */
    fun ingestInternalEmotionSignal(
        userEmotion: String?,
        modelEmotion: String?,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val u = userEmotion?.trim()?.lowercase().orEmpty()
        val m = modelEmotion?.trim()?.lowercase().orEmpty()
        if (u.isEmpty() && m.isEmpty()) return
        synchronized(lock) {
            if (u.isNotEmpty()) latestUserEmotionSignal = u
            if (m.isNotEmpty()) latestModelEmotionSignal = m
            lastEmotionSignalAtMs = nowMs
        }
    }

    fun activeInternalEmotionHint(nowMs: Long = System.currentTimeMillis()): String {
        synchronized(lock) {
            if (nowMs - lastEmotionSignalAtMs > 25_000L) return ""
            return latestUserEmotionSignal.ifBlank { latestModelEmotionSignal }
        }
    }

    fun detectSadnessEmpathyTrigger(
        userText: String,
        acousticMood: AcousticMoodFlag = LocalAcousticMoodSensor.currentSnapshot.mood,
        acousticStress: Float = inferAcousticStress(LocalAcousticMoodSensor.currentSnapshot)
    ): Boolean {
        val clean = DirectedSpeechGate.stripControlTags(userText).trim()
        if (clean.isNotEmpty() && SADNESS_TURN1_REGEX.containsMatchIn(clean)) {
            return true
        }
        return (acousticMood == AcousticMoodFlag.EXHAUSTED || acousticMood == AcousticMoodFlag.STRESSED) &&
            acousticStress >= 0.82f &&
            clean.isNotEmpty()
    }

    fun inferAcousticStress(snapshot: AcousticMoodSnapshot): Float {
        return when (snapshot.mood) {
            AcousticMoodFlag.STRESSED, AcousticMoodFlag.EXHAUSTED -> snapshot.confidence.coerceIn(0.68f, 1.0f)
            AcousticMoodFlag.HYPED -> 0.15f
            AcousticMoodFlag.NEUTRAL -> (snapshot.pauseRatio * 0.45f).coerceIn(0f, 0.45f)
        }
    }

    fun planTurnArc(
        userText: String,
        affectiveState: JarvisAffectiveStateRecord,
        psycheState: RealTimePsycheState = RealTimePsychePulse.currentState,
        acousticMood: AcousticMoodFlag = LocalAcousticMoodSensor.currentSnapshot.mood,
        acousticStress: Float = inferAcousticStress(LocalAcousticMoodSensor.currentSnapshot),
        dominantDrive: DominantInternalDrive = affectiveState.dominantDrive,
        wingmanShieldActive: Boolean = false,
        isPriorityP1ToP3Active: Boolean = false
    ): EmotionalArcPlan = synchronized(lock) {
        val clean = DirectedSpeechGate.stripControlTags(userText).trim()
        val sadnessLock = detectSadnessEmpathyTrigger(clean, acousticMood, acousticStress) ||
            dominantDrive == DominantInternalDrive.DEEP_EMPATHY

        // Turn-1 Sadness Empathy Lock: immediate grounded compassionate descent, zero silver-lining
        if (sadnessLock) {
            turnsSinceLastExpressive++
            val baseV = (-0.70f).coerceIn(-0.85f, -0.55f)
            val baseA = (-0.58f).coerceIn(-0.70f, -0.45f)
            val baseD = (-0.16f).coerceIn(-0.30f, 0.0f)
            val beats = listOf(
                EmotionalBeat(
                    beatIndex = 0,
                    role = EmotionalBeatRole.OPEN_HOOK,
                    valence = baseV,
                    arousal = baseA,
                    dominance = baseD
                ),
                EmotionalBeat(
                    beatIndex = 1,
                    role = EmotionalBeatRole.CORE_SHIFT,
                    valence = (baseV + 0.06f).coerceIn(-0.85f, -0.55f),
                    arousal = (baseA - 0.04f).coerceIn(-0.70f, -0.45f),
                    dominance = (baseD + 0.04f).coerceIn(-0.30f, 0.0f)
                ),
                EmotionalBeat(
                    beatIndex = 2,
                    role = EmotionalBeatRole.SOFT_LANDING,
                    valence = (baseV + 0.12f).coerceIn(-0.85f, -0.55f),
                    arousal = (baseA + 0.02f).coerceIn(-0.70f, -0.45f),
                    dominance = (baseD + 0.08f).coerceIn(-0.30f, 0.0f)
                )
            )
            updateMultiTurnArcsLocked(clean, true, baseV, baseA, affectiveState.hurtScore, System.currentTimeMillis())
            return EmotionalArcPlan(
                beatCount = beats.size,
                beats = beats,
                sadnessEmpathyLock = true,
                witGainCeiling = 0.0f,
                allowSilverLining = false,
                enableAffectiveDialog = true,
                maxIntraTurnStepDelta = computeMaxDelta(beats),
                rareExpressiveUsed = ""
            )
        }

        // Standard emotional turn: choose 2, 3, or 4 beats based on utterance richness
        val wordCount = clean.split(Regex("\\s+")).count { it.isNotBlank() }
        val beatCount = when {
            wordCount <= 5 -> 2
            wordCount >= 18 -> 4
            else -> 3
        }

        val startV = psycheState.valenceNorm.coerceIn(-1f, 1f)
        val startA = psycheState.arousalNorm.coerceIn(-1f, 1f)
        val startD = psycheState.dominanceNorm.coerceIn(-1f, 1f)

        val targetV = RealTimePsychePulse.neuroToUnit(affectiveState.valence)
        val targetA = RealTimePsychePulse.neuroToUnit(affectiveState.arousal)
        val targetD = when {
            wingmanShieldActive -> 0.05f
            affectiveState.hurtScore > 20f -> -0.18f
            dominantDrive == DominantInternalDrive.PLAYFUL_BANTER -> 0.25f
            else -> 0.10f
        }

        // Rare and earned expressive touch (User Clarification #3)
        val isGenuinePeak = !isPriorityP1ToP3Active &&
            !wingmanShieldActive &&
            acousticStress < 0.65f &&
            affectiveState.hurtScore <= 20f &&
            clean.isNotEmpty() &&
            GENUINE_PEAK_MOMENT_REGEX.containsMatchIn(clean)
        val rareExpressive = if (isGenuinePeak && turnsSinceLastExpressive >= EXPRESSIVE_COOLDOWN_TURNS) {
            val picked = if (lastExpressiveKind == "soft chuckle") "breathy lift" else "soft chuckle"
            turnsSinceLastExpressive = 0
            lastExpressiveKind = picked
            picked
        } else {
            turnsSinceLastExpressive++
            ""
        }

        val rawBeats = ArrayList<EmotionalBeat>(beatCount)
        var prevV = startV
        var prevA = startA
        var prevD = startD

        for (i in 0 until beatCount) {
            val t = (i + 1).toFloat() / beatCount.toFloat()
            val desiredV = lerp(startV, targetV, t)
            val desiredA = lerp(startA, targetA, t)
            val desiredD = lerp(startD, targetD, t)

            val steppedV = clampStep(prevV, desiredV, MAX_DELTA_PER_BEAT).coerceIn(-1f, 1f)
            val steppedA = clampStep(prevA, desiredA, MAX_DELTA_PER_BEAT).coerceIn(-1f, 1f)
            val steppedD = clampStep(prevD, desiredD, MAX_DELTA_PER_BEAT).coerceIn(-1f, 1f)

            val role = when {
                i == 0 -> EmotionalBeatRole.OPEN_HOOK
                i == beatCount - 1 -> EmotionalBeatRole.SOFT_LANDING
                i == 1 -> EmotionalBeatRole.CORE_SHIFT
                else -> EmotionalBeatRole.GROUNDED_TURN
            }
            val expressiveHint = if (i == 0 && rareExpressive.isNotEmpty()) rareExpressive else ""
            rawBeats.add(
                EmotionalBeat(
                    beatIndex = i,
                    role = role,
                    valence = steppedV,
                    arousal = steppedA,
                    dominance = steppedD,
                    rareExpressiveHint = expressiveHint
                )
            )
            prevV = steppedV
            prevA = steppedA
            prevD = steppedD
        }

        updateMultiTurnArcsLocked(clean, false, targetV, targetA, affectiveState.hurtScore, System.currentTimeMillis())
        EmotionalArcPlan(
            beatCount = beatCount,
            beats = rawBeats,
            sadnessEmpathyLock = false,
            witGainCeiling = 1.0f,
            allowSilverLining = true,
            enableAffectiveDialog = true,
            maxIntraTurnStepDelta = computeMaxDelta(rawBeats),
            rareExpressiveUsed = rareExpressive
        )
    }

    private fun clampStep(prev: Float, target: Float, maxDelta: Float): Float {
        val diff = target - prev
        return if (abs(diff) <= maxDelta) target else prev + diff.coerceIn(-maxDelta, maxDelta)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t.coerceIn(0f, 1f)

    private fun computeMaxDelta(beats: List<EmotionalBeat>): Float {
        if (beats.size < 2) return 0f
        var maxD = 0f
        for (i in 1 until beats.size) {
            val p = beats[i - 1]
            val c = beats[i]
            maxD = maxOf(maxD, abs(c.valence - p.valence), abs(c.arousal - p.arousal), abs(c.dominance - p.dominance))
        }
        return maxD
    }

    fun clearForTesting() = synchronized(lock) {
        activeArcEntries.clear()
        turnsSinceLastExpressive = EXPRESSIVE_COOLDOWN_TURNS
        lastExpressiveKind = ""
    }
}
