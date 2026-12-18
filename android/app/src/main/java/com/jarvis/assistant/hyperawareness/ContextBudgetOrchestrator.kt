package com.jarvis.assistant.hyperawareness

import com.jarvis.assistant.voice.GeminiLiveClient

data class ContextBudgetCandidate(
    val id: String,
    val priority: Int,
    val text: String,
    val suppressIfVetoed: Boolean = false
)

data class OrchestratedContextResult(
    val whisperText: String,
    val estimatedTokens: Int,
    val includedIds: List<String>,
    val suppressedIds: List<String>,
    val safetyOverrideReason: String
)

/**
 * JARVIS V7 Wave 3 — Extensible Priority-Ranked `ContextBudgetOrchestrator` (`<= 100 tokens`).
 *
 * Ranks real-time emotional/safety/anti-repetition directives deterministically, drops lower-priority
 * cues strictly inside `MAX_WHISPER_TOKENS = 100`, enforces absolute safety/privacy suppression
 * (including Wingman Shield), and dispatches ONLY when `!liveClient.isModelSpeaking` via
 * `sendTurnBoundaryWhisper`.
 */
object ContextBudgetOrchestrator {

    const val MAX_WHISPER_TOKENS = 100

    const val PRIORITY_P1_P3_SAFETY = 1_000
    const val PRIORITY_WINGMAN_SHIELD = 920
    const val PRIORITY_SADNESS_LOCK = 860
    const val PRIORITY_ACOUSTIC_STRESS = 780
    const val PRIORITY_ONSET_STILLNESS = 640
    const val PRIORITY_PROSODY_SCULPTOR = 500
    const val PRIORITY_ANTI_REPETITION = 380
    const val PRIORITY_LAYER6_DUE_BET = 310
    const val PRIORITY_LAYER6_TEXTURE = 240
    const val PRIORITY_LAYER7_HABIT_TASTE = 230
    const val PRIORITY_OPTIONAL_SPARK = 220

    fun composeLiveWhisper(
        arcPlan: EmotionalArcPlan,
        matrixDecision: MicroMacroAffectDecision,
        prosodyPlan: ProsodySculptorPlan,
        antiRepetitionBlock: String = AntiRepetitionLedger.buildNegativeConstraintsBlock(maxWords = 18),
        wingmanShieldActive: Boolean = false,
        isPriorityP1ToP3Active: Boolean = false,
        acousticStress: Float = 0f,
        optionalSparkHint: String = "",
        extraCandidates: List<ContextBudgetCandidate> = emptyList(),
        maxTokens: Int = MAX_WHISPER_TOKENS
    ): OrchestratedContextResult {
        val vetoed = prosodyPlan.safetyVetoReason.isNotEmpty() ||
            arcPlan.sadnessEmpathyLock ||
            wingmanShieldActive ||
            isPriorityP1ToP3Active ||
            acousticStress >= ProsodySculptor.ACOUSTIC_STRESS_VETO_THRESHOLD

        val candidates = ArrayList<ContextBudgetCandidate>(10)
        if (isPriorityP1ToP3Active) {
            candidates.add(
                ContextBudgetCandidate(
                    id = "p1_p3_safety",
                    priority = PRIORITY_P1_P3_SAFETY,
                    text = "[SAFETY_PRIORITY] Handle urgent request directly and clearly; zero banter."
                )
            )
        }
        if (wingmanShieldActive) {
            candidates.add(
                ContextBudgetCandidate(
                    id = "wingman_shield",
                    priority = PRIORITY_WINGMAN_SHIELD,
                    text = "[WINGMAN_SHIELD] Public privacy active: stay chill, polite, neutral; zero private memories or wit."
                )
            )
        }
        if (arcPlan.sadnessEmpathyLock && !isPriorityP1ToP3Active) {
            candidates.add(
                ContextBudgetCandidate(
                    id = "sadness_empathy_lock",
                    priority = PRIORITY_SADNESS_LOCK,
                    text = "[SADNESS_EMPATHY_LOCK] Turn-1 soft grounded warmth. Zero jokes, zero silver-lining, listen deeply."
                )
            )
        }
        if (!arcPlan.sadnessEmpathyLock && acousticStress >= ProsodySculptor.ACOUSTIC_STRESS_VETO_THRESHOLD && !wingmanShieldActive) {
            candidates.add(
                ContextBudgetCandidate(
                    id = "acoustic_stress",
                    priority = PRIORITY_ACOUSTIC_STRESS,
                    text = "[STRESS_CARE] User sounds tense/exhausted: validate calmly, zero sarcasm."
                )
            )
        }

        val leadBeat = arcPlan.beats.firstOrNull()
        val arcTag = if (leadBeat != null) {
            "Onset=${matrixDecision.vocalOnset.wireValue}, Stillness=${matrixDecision.stillnessGear.minPauseMs}-${matrixDecision.stillnessGear.maxPauseMs}ms"
        } else {
            "Stillness=${matrixDecision.stillnessGear.minPauseMs}-${matrixDecision.stillnessGear.maxPauseMs}ms"
        }
        candidates.add(
            ContextBudgetCandidate(
                id = "onset_stillness",
                priority = PRIORITY_ONSET_STILLNESS,
                text = arcTag
            )
        )

        if (prosodyPlan.promptLine.isNotBlank()) {
            candidates.add(
                ContextBudgetCandidate(
                    id = "prosody_sculptor",
                    priority = PRIORITY_PROSODY_SCULPTOR,
                    text = prosodyPlan.promptLine
                )
            )
        }

        val cleanAnti = antiRepetitionBlock.trim()
        if (cleanAnti.isNotEmpty() && !isPriorityP1ToP3Active) {
            candidates.add(
                ContextBudgetCandidate(
                    id = "anti_repetition",
                    priority = PRIORITY_ANTI_REPETITION,
                    text = cleanAnti
                )
            )
        }

        val cleanSpark = optionalSparkHint.trim()
        if (cleanSpark.isNotEmpty() && !vetoed && prosodyPlan.witGain > 0.0f) {
            candidates.add(
                ContextBudgetCandidate(
                    id = "optional_spark",
                    priority = PRIORITY_OPTIONAL_SPARK,
                    text = cleanSpark,
                    suppressIfVetoed = true
                )
            )
        }

        extraCandidates.forEach { c ->
            if (!(vetoed && c.suppressIfVetoed) && c.text.isNotBlank()) {
                candidates.add(c)
            }
        }

        val sorted = candidates.sortedByDescending { it.priority }
        val included = mutableListOf<String>()
        val suppressed = mutableListOf<String>()
        val builder = StringBuilder()

        for (item in sorted) {
            val cleanText = item.text.replace(Regex("\\s+"), " ").trim()
            if (cleanText.isEmpty()) continue
            val candidateJoined = if (builder.isEmpty()) cleanText else "${builder} | $cleanText"
            if (estimateTokens(candidateJoined) <= maxTokens) {
                if (builder.isNotEmpty()) builder.append(" | ")
                builder.append(cleanText)
                included.add(item.id)
            } else {
                suppressed.add(item.id)
            }
        }

        // Fallback safeguard if even the single highest-priority item exceeded budget slightly
        var finalWhisper = builder.toString().trim()
        if (finalWhisper.isEmpty() && sorted.isNotEmpty()) {
            finalWhisper = truncateToTokenBudget(sorted.first().text, maxTokens)
            included.add(sorted.first().id)
            sorted.drop(1).forEach { suppressed.add(it.id) }
        }
        if (estimateTokens(finalWhisper) > maxTokens) {
            finalWhisper = truncateToTokenBudget(finalWhisper, maxTokens)
        }

        return OrchestratedContextResult(
            whisperText = finalWhisper,
            estimatedTokens = estimateTokens(finalWhisper),
            includedIds = included,
            suppressedIds = suppressed,
            safetyOverrideReason = prosodyPlan.safetyVetoReason
        )
    }

    /**
     * Strict `!isModelSpeaking` turn-boundary gate using `GeminiLiveClient.isModelSpeaking`
     * property (Lock 3 — avoids any JVM clash) and `sendTurnBoundaryWhisper`.
     */
    fun dispatchLiveWhisperIfIdle(
        liveClient: GeminiLiveClient,
        orchestrated: OrchestratedContextResult,
        forceImmediateOnTurnCompleteQueue: Boolean = true
    ): Boolean {
        if (orchestrated.whisperText.isBlank()) return false
        if (liveClient.isModelSpeaking) {
            return if (forceImmediateOnTurnCompleteQueue) {
                liveClient.sendTurnBoundaryWhisper(orchestrated.whisperText)
            } else {
                false
            }
        }
        return liveClient.sendTurnBoundaryWhisper(orchestrated.whisperText)
    }

    fun estimateTokens(text: String): Int {
        if (text.isBlank()) return 0
        val clean = text.trim()
        val byWords = (clean.split(Regex("\\s+")).size * 1.28f).toInt()
        val byChars = (clean.length + 3) / 4
        return maxOf(byWords, byChars, 1)
    }

    private fun truncateToTokenBudget(text: String, maxTokens: Int): String {
        val maxChars = (maxTokens * 3).coerceAtLeast(16)
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= maxChars && estimateTokens(clean) <= maxTokens) return clean
        val words = clean.split(" ").toMutableList()
        while (words.isNotEmpty() && estimateTokens(words.joinToString(" ")) > maxTokens) {
            words.removeAt(words.lastIndex)
        }
        return words.joinToString(" ").take(maxChars).trim()
    }
}
