package com.jarvis.assistant.voice

import androidx.annotation.Keep
import com.jarvis.assistant.hyperawareness.AffectiveNeuroEngine
import java.util.Locale
import kotlin.math.abs

enum class VapPauseClass(val wireValue: String) {
    HOLD("HOLD"),
    SHIFT("SHIFT"),
    BACKCHANNEL("BACKCHANNEL")
}

enum class ResponsePacingGear(val minDelayMs: Long, val maxDelayMs: Long) {
    CASUAL(180L, 350L),
    THOUGHTFUL(500L, 1_100L),
    EMOTIONAL_OR_HURT(800L, 1_500L)
}

@Keep
data class VapTurnDecision(
    val pauseClass: VapPauseClass,
    val pacingGear: ResponsePacingGear,
    val targetDelayMs: Long,
    val shouldDispatchAudioStreamEnd: Boolean,
    val reason: String
)

@Keep
data class AcousticStressSubtextResult(
    val stressDetected: Boolean,
    val fatigueScore0To100: Int,
    val maskedFineSubtext: Boolean,
    val promptSubtextHint: String = "",
    val reason: String = "baseline"
)

/**
 * JARVIS V6 — Voice Activity Projection (VAP) & On-Device Acoustic Stress/Subtext Engine.
 *
 * - Classifies user pauses into `HOLD` (unfinished syntax / mid-thought hesitation),
 *   `SHIFT` (complete turn ready for response), or `BACKCHANNEL` (brief active-listening cue).
 * - Selects natural 3-gear human pacing (`180-350ms` casual, `500-1100ms` thoughtful,
 *   `800-1500ms` emotional or hurt inertia).
 * - Analyzes on-device speech pace, pause density, and RMS energy envelope to detect fatigue
 *   or emotional stress even when the user verbally claims "theek hoon" / "thik achi" / "I'm fine".
 */
object VoiceActivityProjectionEngine {

    private val TRAILING_HOLD_REGEX = Regex(
        "(?:\\b(?:and|or|but|so|because|like|uh+|um+|hmm+|matlab|aur|lekin|ki|toh|mane|kintu|ar|ebong)\\s*$|[,\\-–—]$|\\.{3}$)",
        RegexOption.IGNORE_CASE
    )

    private val THOUGHTFUL_QUERY_REGEX = Regex(
        "\\b(?:why|how\\s+does|explain|compare|architecture|plan|strategy|decision|should\\s+i|kya\\s+karna\\s+chahiye|ki\\s+kora\\s+uchit|confused|career|future)\\b",
        RegexOption.IGNORE_CASE
    )

    private val EMOTIONAL_UTTERANCE_REGEX = Regex(
        "\\b(?:tired|exhausted|stressed|sad|hurt|lonely|anxious|crying|overwhelmed|thak\\s+gaya|thak\\s+gayi|bura\\s+lag|mon\\s+kharap|klanto|sorry|maaf)\\b",
        RegexOption.IGNORE_CASE
    )

    private val MASKED_FINE_REGEX = Regex(
        "\\b(?:i'?m\\s+fine|all\\s+good|nothing\\s+much|just\\s+tired|theek\\s+hoon|thik\\s+hoon|sab\\s+theek|kuch\\s+nahi|thik\\s+achi|bhalo\\s+achi|kichu\\s+na|shob\\s+thik)\\b",
        RegexOption.IGNORE_CASE
    )

    /**
     * Classifies a current pause in user speech into HOLD, SHIFT, or BACKCHANNEL and computes
     * the exact 3-gear human response pacing delay.
     */
    fun evaluatePause(
        partialTranscript: String,
        silenceDurationMs: Long,
        utteranceDurationMs: Long,
        hurtScore: Float = AffectiveNeuroEngine.currentState.hurtScore,
        acousticStressDetected: Boolean = false
    ): VapTurnDecision {
        val clean = partialTranscript.trim()
        val endsWithQuestionOrStop = clean.endsWith("?") || clean.endsWith(".") || clean.endsWith("!")
        val endsWithHoldCue = TRAILING_HOLD_REGEX.containsMatchIn(clean)
        val wordCount = clean.split(Regex("\\s+")).count { it.isNotBlank() }

        val gear = when {
            hurtScore >= 25f || acousticStressDetected || EMOTIONAL_UTTERANCE_REGEX.containsMatchIn(clean) ->
                ResponsePacingGear.EMOTIONAL_OR_HURT
            THOUGHTFUL_QUERY_REGEX.containsMatchIn(clean) || wordCount >= 18 ->
                ResponsePacingGear.THOUGHTFUL
            else ->
                ResponsePacingGear.CASUAL
        }

        // Long monologue with brief breath pause -> BACKCHANNEL ("hmm", "accha") without stealing floor
        if (utteranceDurationMs >= 7_000L && silenceDurationMs in 260L..520L && !endsWithQuestionOrStop) {
            return VapTurnDecision(
                pauseClass = VapPauseClass.BACKCHANNEL,
                pacingGear = gear,
                targetDelayMs = 220L,
                shouldDispatchAudioStreamEnd = false,
                reason = "long_story_breath_backchannel"
            )
        }

        // Trailing conjunction/hesitation and short silence -> HOLD floor so JARVIS never interrupts mid-thought
        if (endsWithHoldCue && silenceDurationMs < 1_050L) {
            return VapTurnDecision(
                pauseClass = VapPauseClass.HOLD,
                pacingGear = gear,
                targetDelayMs = 0L,
                shouldDispatchAudioStreamEnd = false,
                reason = "trailing_conjunction_hold"
            )
        }

        val shiftThresholdMs = when (gear) {
            ResponsePacingGear.CASUAL -> if (endsWithQuestionOrStop) 380L else 550L
            ResponsePacingGear.THOUGHTFUL -> if (endsWithQuestionOrStop) 550L else 780L
            ResponsePacingGear.EMOTIONAL_OR_HURT -> 900L
        }

        if (silenceDurationMs < shiftThresholdMs) {
            return VapTurnDecision(
                pauseClass = VapPauseClass.HOLD,
                pacingGear = gear,
                targetDelayMs = 0L,
                shouldDispatchAudioStreamEnd = false,
                reason = "waiting_for_shift_threshold"
            )
        }

        val targetDelay = when (gear) {
            ResponsePacingGear.CASUAL -> 240L
            ResponsePacingGear.THOUGHTFUL -> 720L
            ResponsePacingGear.EMOTIONAL_OR_HURT -> if (hurtScore >= 25f) 1_150L else 950L
        }.coerceIn(gear.minDelayMs, gear.maxDelayMs)

        return VapTurnDecision(
            pauseClass = VapPauseClass.SHIFT,
            pacingGear = gear,
            targetDelayMs = targetDelay,
            shouldDispatchAudioStreamEnd = true,
            reason = "turn_complete_shift_${gear.name.lowercase(Locale.ROOT)}"
        )
    }

    /**
     * On-Device Acoustic Stress & Subtext Detector:
     * Combines speech rate (words/sec), pause density (ratio of silence to speech), and mean RMS
     * energy envelope to catch low-energy fatigue or tense rapid speech even when surface text
     * says "theek hoon" / "thik achi" / "I'm fine".
     */
    fun detectAcousticStressAndSubtext(
        transcript: String,
        wordsPerSecond: Float,
        pauseDensityRatio: Float,
        meanRms0To1: Float
    ): AcousticStressSubtextResult {
        val clean = transcript.trim()
        val lowFlatEnergy = meanRms0To1 in 0.01f..0.14f
        val slowHeavyPace = wordsPerSecond in 0.2f..1.45f
        val tenseFastPace = wordsPerSecond >= 3.8f
        val highPauseDensity = pauseDensityRatio >= 0.38f

        var score = 15
        if (lowFlatEnergy) score += 28
        if (slowHeavyPace) score += 25
        if (highPauseDensity) score += 22
        if (tenseFastPace && meanRms0To1 >= 0.45f) score += 30
        if (EMOTIONAL_UTTERANCE_REGEX.containsMatchIn(clean)) score += 25
        score = score.coerceIn(0, 100)

        val stressDetected = score >= 60
        val saysFine = MASKED_FINE_REGEX.containsMatchIn(clean)
        val maskedFine = stressDetected && saysFine

        val hint = when {
            maskedFine ->
                "<acoustic_subtext>User verbally said they are fine, but their voice pace/energy sounds genuinely tired or heavy (score=$score/100). Respond gently with warmth without interrogating.</acoustic_subtext>"
            stressDetected ->
                "<acoustic_subtext>User's acoustic cadence signals fatigue or stress (score=$score/100). Slow down, lower intensity, and stay supportive.</acoustic_subtext>"
            else -> ""
        }

        return AcousticStressSubtextResult(
            stressDetected = stressDetected,
            fatigueScore0To100 = score,
            maskedFineSubtext = maskedFine,
            promptSubtextHint = hint,
            reason = when {
                maskedFine -> "masked_fine_acoustic_contradiction"
                stressDetected -> "acoustic_fatigue_or_tension"
                else -> "baseline"
            }
        )
    }
}
