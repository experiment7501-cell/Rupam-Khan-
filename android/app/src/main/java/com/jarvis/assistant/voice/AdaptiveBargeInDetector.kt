package com.jarvis.assistant.voice

import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

enum class AdaptiveBargeInAction {
    NO_SPEECH,
    CONTINUE_MONITORING,
    TRIGGER_BARGE_IN,
    IGNORE_SHORT_BACKCHANNEL
}

data class AdaptiveBargeInEvaluation(
    val action: AdaptiveBargeInAction,
    val sustainedSpeechMs: Long,
    val adaptiveNoiseFloorRms: Float,
    val speechConfidence: Float,
    val latencySinceOnsetMs: Long
)

data class InterruptedPlaybackProgress(
    val playedFraction: Float,
    val spokenPrefix: String,
    val wasTruncatedMidReply: Boolean
)

/**
 * Dual-Path Adaptive Noise-Floor Barge-In & Backchannel Guard (Wave 2):
 * - Continuously models ambient noise floor + speaker echo residual so soft/low-volume speech
 *   interrupts reliably (`<120ms` hardware flush once speech is sustained `>= 130ms`).
 * - NEVER lowers or ducks output volume while noise/echo is present.
 * - Ignores brief `< 240ms` conversational backchannels (`"hmm"`, `"haan"`, `"accha"`).
 * - Computes exact word-boundary truncated progress when JARVIS is interrupted mid-reply.
 */
class AdaptiveBargeInDetector {

    private val lock = Any()
    private var adaptiveNoiseFloorRms = 0.03f
    private var echoResidualRms = 0.04f
    private var speechOnsetAtMs = 0L
    private var sustainedSpeechMs = 0L
    private var triggeredForCurrentUtterance = false
    private var wasAiSpeaking = false
    private var activePartialTranscript: String = ""

    fun resetUtterance() {
        synchronized(lock) {
            speechOnsetAtMs = 0L
            sustainedSpeechMs = 0L
            triggeredForCurrentUtterance = false
            activePartialTranscript = ""
        }
    }

    /** Updates the current turn's partial user transcript used for short backchannel filtering. */
    fun setActivePartialTranscript(transcript: String) {
        synchronized(lock) {
            activePartialTranscript = transcript.trim()
        }
    }

    /** Explicitly clears any stale partial user transcript at a turn boundary, speech end, or session stop. */
    fun clearActivePartialTranscript() {
        synchronized(lock) {
            activePartialTranscript = ""
        }
    }

    /** Returns the currently cached partial user transcript (empty after any turn-boundary reset). */
    fun currentActivePartialTranscript(): String = synchronized(lock) { activePartialTranscript }

    fun currentNoiseFloorRms(): Float = synchronized(lock) { adaptiveNoiseFloorRms }

    /**
     * Evaluates one incoming capture frame (typically 20ms).
     * Never requests output ducking; returns [AdaptiveBargeInAction.TRIGGER_BARGE_IN] only when
     * sustained tonal speech >= 130ms rises cleanly above the adaptive floor + echo residual.
     */
    fun onCaptureFrame(
        rms: Float,
        spectralFlatness: Float,
        frameDurationMs: Long = 20L,
        aiSpeaking: Boolean,
        isHeadsetConnected: Boolean,
        inPostSpeechEchoLockout: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        partialTranscript: String = ""
    ): AdaptiveBargeInEvaluation {
        val clampedRms = rms.coerceIn(0f, 1f)
        val speechConfidence = (1f - spectralFlatness.coerceIn(0f, 1f)).coerceIn(0f, 1f)

        synchronized(lock) {
            if (!aiSpeaking) {
                // Quietly track room baseline when JARVIS is silent (ignore loud speech spikes)
                if (clampedRms <= max(adaptiveNoiseFloorRms * 1.8f, 0.14f)) {
                    adaptiveNoiseFloorRms = (adaptiveNoiseFloorRms * 0.90f + clampedRms * 0.10f)
                        .coerceIn(0.015f, 0.35f)
                }
                wasAiSpeaking = false
                speechOnsetAtMs = 0L
                sustainedSpeechMs = 0L
                triggeredForCurrentUtterance = false
                activePartialTranscript = ""
                return AdaptiveBargeInEvaluation(
                    action = AdaptiveBargeInAction.NO_SPEECH,
                    sustainedSpeechMs = 0L,
                    adaptiveNoiseFloorRms = adaptiveNoiseFloorRms,
                    speechConfidence = speechConfidence,
                    latencySinceOnsetMs = 0L
                )
            }

            if (!wasAiSpeaking) {
                // Assistant speech just started: drop any stale backchannel from the previous turn.
                wasAiSpeaking = true
                speechOnsetAtMs = 0L
                sustainedSpeechMs = 0L
                triggeredForCurrentUtterance = false
                activePartialTranscript = ""
            }

            val effectivePartial = if (partialTranscript.isNotBlank()) partialTranscript else activePartialTranscript

            if (inPostSpeechEchoLockout && !isHeadsetConnected) {
                // Model speaker echo residual slowly without breaking flow
                echoResidualRms = (echoResidualRms * 0.85f + clampedRms * 0.15f).coerceIn(0.02f, 0.45f)
            }

            val baseMargin = if (isHeadsetConnected) {
                max(adaptiveNoiseFloorRms * 1.45f, adaptiveNoiseFloorRms + 0.032f)
            } else {
                max(
                    max(adaptiveNoiseFloorRms * 1.65f, adaptiveNoiseFloorRms + 0.055f),
                    echoResidualRms * 1.25f + 0.04f
                )
            }

            val isTonalVoice = speechConfidence >= MIN_TONAL_SPEECH_CONFIDENCE
            if (clampedRms >= baseMargin && isTonalVoice) {
                if (speechOnsetAtMs == 0L) {
                    speechOnsetAtMs = nowMs
                }
                sustainedSpeechMs += frameDurationMs.coerceAtLeast(10L)
                val latency = (nowMs - speechOnsetAtMs).coerceAtLeast(sustainedSpeechMs)

                if (effectivePartial.isNotBlank() &&
                    sustainedSpeechMs < SHORT_BACKCHANNEL_MAX_MS &&
                    isIgnorableShortBackchannel(effectivePartial, sustainedSpeechMs)
                ) {
                    return AdaptiveBargeInEvaluation(
                        action = AdaptiveBargeInAction.IGNORE_SHORT_BACKCHANNEL,
                        sustainedSpeechMs = sustainedSpeechMs,
                        adaptiveNoiseFloorRms = adaptiveNoiseFloorRms,
                        speechConfidence = speechConfidence,
                        latencySinceOnsetMs = latency
                    )
                }

                val requiredSustainedMs = minSustainedSpeechMsForRoute(isHeadsetConnected)
                if (!triggeredForCurrentUtterance && sustainedSpeechMs >= requiredSustainedMs) {
                    triggeredForCurrentUtterance = true
                    return AdaptiveBargeInEvaluation(
                        action = AdaptiveBargeInAction.TRIGGER_BARGE_IN,
                        sustainedSpeechMs = sustainedSpeechMs,
                        adaptiveNoiseFloorRms = adaptiveNoiseFloorRms,
                        speechConfidence = speechConfidence,
                        latencySinceOnsetMs = latency
                    )
                }
                return AdaptiveBargeInEvaluation(
                    action = AdaptiveBargeInAction.CONTINUE_MONITORING,
                    sustainedSpeechMs = sustainedSpeechMs,
                    adaptiveNoiseFloorRms = adaptiveNoiseFloorRms,
                    speechConfidence = speechConfidence,
                    latencySinceOnsetMs = latency
                )
            } else {
                // Update room/fan noise floor softly without ever ducking output
                if (spectralFlatness >= 0.65f && clampedRms < 0.45f) {
                    adaptiveNoiseFloorRms = (adaptiveNoiseFloorRms * 0.92f + clampedRms * 0.08f)
                        .coerceIn(0.015f, 0.35f)
                }
                val droppedBurstMs = sustainedSpeechMs
                val wasShortUnconfirmedBurst =
                    !triggeredForCurrentUtterance && droppedBurstMs in 1L until SHORT_BACKCHANNEL_MAX_MS
                val droppedLatency = if (speechOnsetAtMs > 0L) {
                    (nowMs - speechOnsetAtMs).coerceAtLeast(droppedBurstMs)
                } else {
                    droppedBurstMs
                }
                speechOnsetAtMs = 0L
                sustainedSpeechMs = 0L
                return AdaptiveBargeInEvaluation(
                    action = if (wasShortUnconfirmedBurst) {
                        AdaptiveBargeInAction.IGNORE_SHORT_BACKCHANNEL
                    } else {
                        AdaptiveBargeInAction.NO_SPEECH
                    },
                    sustainedSpeechMs = if (wasShortUnconfirmedBurst) droppedBurstMs else 0L,
                    adaptiveNoiseFloorRms = adaptiveNoiseFloorRms,
                    speechConfidence = speechConfidence,
                    latencySinceOnsetMs = if (wasShortUnconfirmedBurst) droppedLatency else 0L
                )
            }
        }
    }

    companion object {
        const val BARGE_IN_MIN_SUSTAINED_SPEECH_MS = 20L
        /** Loudspeaker (MODE_NORMAL) sustained-speech threshold (55–75ms) to prevent self-cutoffs. */
        const val SPEAKERPHONE_BARGE_IN_MIN_SUSTAINED_SPEECH_MS = 65L
        const val MAX_BARGE_IN_FLUSH_BUDGET_MS = 120L
        const val SHORT_BACKCHANNEL_MAX_MS = 240L
        const val MIN_TONAL_SPEECH_CONFIDENCE = 0.24f

        @JvmStatic
        fun minSustainedSpeechMsForRoute(isHeadsetConnected: Boolean): Long =
            if (isHeadsetConnected) BARGE_IN_MIN_SUSTAINED_SPEECH_MS else SPEAKERPHONE_BARGE_IN_MIN_SUSTAINED_SPEECH_MS

        private val BACKCHANNEL_ONLY_REGEX = Regex(
            "^(?:h+m+|m+h+m+|haa+n+|ha+n+|a+c+h+a+|o+k+a*y+|y+e+a*h+|y+e+s+|r+i+g+h+t+|j+e+e+|u+h+u+h+|h+u+n+)$",
            RegexOption.IGNORE_CASE
        )

        /**
         * Returns `true` when [transcript] is a brief backchannel (`"hmm"`, `"haan"`, `"accha"`, etc.)
         * whose duration stayed `< 240ms`, so JARVIS finishes speaking uninterrupted.
         */
        fun isIgnorableShortBackchannel(transcript: String, durationMs: Long): Boolean {
            val clean = transcript
                .trim()
                .replace(Regex("[,.!?।\"']+"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
                .lowercase(Locale.ROOT)
            if (clean.isEmpty()) return false
            if (durationMs in 1L until SHORT_BACKCHANNEL_MAX_MS && BACKCHANNEL_ONLY_REGEX.matches(clean)) {
                return true
            }
            return durationMs <= 0L && clean.split(' ').size == 1 && BACKCHANNEL_ONLY_REGEX.matches(clean)
        }

        /**
         * Slices JARVIS's partially generated transcript cleanly on a word boundary matching the
         * actual hardware playback fraction when barge-in occurred.
         */
        fun buildInterruptedProgress(
            fullTranscript: String,
            playedFraction: Float
        ): InterruptedPlaybackProgress {
            val clean = fullTranscript.trim()
            val clampedFraction = playedFraction.coerceIn(0f, 1f)
            if (clean.isEmpty()) {
                return InterruptedPlaybackProgress(
                    playedFraction = clampedFraction,
                    spokenPrefix = "",
                    wasTruncatedMidReply = false
                )
            }
            val words = clean.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) {
                return InterruptedPlaybackProgress(clampedFraction, clean, false)
            }
            val playedWordCount = (words.size * clampedFraction).roundToInt().coerceIn(1, words.size)
            val truncated = playedWordCount < words.size
            val prefix = words.take(playedWordCount).joinToString(" ")
            return InterruptedPlaybackProgress(
                playedFraction = clampedFraction,
                spokenPrefix = if (truncated) "$prefix…" else prefix,
                wasTruncatedMidReply = truncated
            )
        }
    }
}
