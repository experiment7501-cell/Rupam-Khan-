package com.jarvis.assistant.calling.guards

import org.json.JSONObject
import java.util.Locale

enum class SilenceWatchdogAction {
    NONE,
    CHECK_IN_1,
    CHECK_IN_2,
    AUTO_HANGUP_ALLOWED
}

data class EndCallDecision(
    val allowed: Boolean,
    val reason: String,
    val blockFeedbackForModel: String = ""
)

/**
 * Deterministic Anti-Auto-Hangup Safety Guard for Gemini Live calls.
 *
 * Intercepts `end_call` tool requests before they reach `Jarvis-Dialer` and blocks hangup unless:
 * 1. `(validCallerTurnCount >= 2 && explicitGoodbyeIntent)`, OR
 * 2. `(continuousSilenceMs >= 75_000L && checkInsDeliveredCount >= 2)` (with check-ins around ~25s and ~50s).
 */
class EndCallPolicyGuard(
    private val timeProviderMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()

    private var sessionStartedAtMs: Long = 0L
    private var lastCallerSpeechAtMs: Long = 0L
    private var validCallerTurnCount: Int = 0
    private var checkInsDeliveredCount: Int = 0
    private var lastCheckInAtMs: Long = 0L
    private var explicitGoodbyeIntent: Boolean = false
    private var lastCallerUtterance: String = ""

    fun reset(nowMs: Long = timeProviderMs()) {
        synchronized(lock) {
            sessionStartedAtMs = nowMs
            lastCallerSpeechAtMs = nowMs
            validCallerTurnCount = 0
            checkInsDeliveredCount = 0
            lastCheckInAtMs = 0L
            explicitGoodbyeIntent = false
            lastCallerUtterance = ""
        }
    }

    fun recordCallerTranscript(rawText: String, nowMs: Long = timeProviderMs()) {
        val clean = rawText.trim()
        if (clean.length < 2) return
        synchronized(lock) {
            if (sessionStartedAtMs == 0L) {
                sessionStartedAtMs = nowMs
            }
            lastCallerSpeechAtMs = nowMs
            // Count distinct non-trivial caller turns (avoid double-counting incremental ASR prefixes)
            val isIncrementalExtension = lastCallerUtterance.isNotEmpty() &&
                clean.startsWith(lastCallerUtterance, ignoreCase = true)
            val isNewValidTurn = !isIncrementalExtension && clean.any { it.isLetterOrDigit() }
            if (isNewValidTurn) {
                validCallerTurnCount++
                explicitGoodbyeIntent = hasExplicitGoodbyePhrase(clean)
            } else if (hasExplicitGoodbyePhrase(clean)) {
                explicitGoodbyeIntent = true
            }
            lastCallerUtterance = clean
        }
    }

    fun markVoiceActivityDetected(nowMs: Long = timeProviderMs()) {
        synchronized(lock) {
            lastCallerSpeechAtMs = nowMs
        }
    }

    fun recordCheckInDelivered(nowMs: Long = timeProviderMs()) {
        synchronized(lock) {
            checkInsDeliveredCount++
            lastCheckInAtMs = nowMs
        }
    }

    fun evaluateSilenceAction(nowMs: Long = timeProviderMs()): SilenceWatchdogAction {
        synchronized(lock) {
            if (sessionStartedAtMs == 0L || lastCallerSpeechAtMs == 0L) {
                return SilenceWatchdogAction.NONE
            }
            val silentMs = (nowMs - lastCallerSpeechAtMs).coerceAtLeast(0L)
            return when {
                silentMs >= MAX_SILENCE_HANGUP_MS && checkInsDeliveredCount >= MIN_CHECKINS_BEFORE_SILENCE_HANGUP ->
                    SilenceWatchdogAction.AUTO_HANGUP_ALLOWED
                silentMs >= CHECK_IN_2_SILENCE_MS &&
                    checkInsDeliveredCount == 1 &&
                    (nowMs - lastCheckInAtMs) >= 18_000L ->
                    SilenceWatchdogAction.CHECK_IN_2
                silentMs >= CHECK_IN_1_SILENCE_MS && checkInsDeliveredCount == 0 ->
                    SilenceWatchdogAction.CHECK_IN_1
                else -> SilenceWatchdogAction.NONE
            }
        }
    }

    fun evaluateEndCallRequest(
        args: JSONObject? = null,
        nowMs: Long = timeProviderMs()
    ): EndCallDecision {
        val reasonArg = args?.optString("reason", "")?.trim().orEmpty()
        synchronized(lock) {
            val silentMs = if (lastCallerSpeechAtMs > 0L) (nowMs - lastCallerSpeechAtMs).coerceAtLeast(0L) else 0L
            val goodbyeInReason = reasonArg.isNotEmpty() && hasExplicitGoodbyePhrase(reasonArg)
            val goodbyeSatisfied = validCallerTurnCount >= MIN_CALLER_TURNS_FOR_GOODBYE &&
                (explicitGoodbyeIntent || goodbyeInReason)
            val silenceSatisfied = silentMs >= MAX_SILENCE_HANGUP_MS &&
                checkInsDeliveredCount >= MIN_CHECKINS_BEFORE_SILENCE_HANGUP

            return when {
                goodbyeSatisfied -> EndCallDecision(
                    allowed = true,
                    reason = "caller_explicit_goodbye_after_${validCallerTurnCount}_turns"
                )
                silenceSatisfied -> EndCallDecision(
                    allowed = true,
                    reason = "continuous_silence_${silentMs / 1000}s_after_${checkInsDeliveredCount}_checkins"
                )
                else -> {
                    val missing = buildList {
                        if (validCallerTurnCount < MIN_CALLER_TURNS_FOR_GOODBYE) {
                            add("only $validCallerTurnCount/${MIN_CALLER_TURNS_FOR_GOODBYE} caller turns heard")
                        }
                        if (!explicitGoodbyeIntent && !goodbyeInReason) {
                            add("caller has not said goodbye yet")
                        }
                        if (silentMs < MAX_SILENCE_HANGUP_MS || checkInsDeliveredCount < MIN_CHECKINS_BEFORE_SILENCE_HANGUP) {
                            add("silence ${silentMs / 1000}s < 75s or check-ins $checkInsDeliveredCount/2")
                        }
                    }.joinToString("; ")
                    EndCallDecision(
                        allowed = false,
                        reason = "blocked_premature_hangup: $missing",
                        blockFeedbackForModel = "Do NOT hang up yet ($missing). Keep the call open, listen politely, or check in if the caller paused."
                    )
                }
            }
        }
    }

    fun snapshotSummary(): String {
        synchronized(lock) {
            return "turns=$validCallerTurnCount, checkIns=$checkInsDeliveredCount, goodbye=$explicitGoodbyeIntent"
        }
    }

    companion object {
        const val MIN_CALLER_TURNS_FOR_GOODBYE = 2
        const val CHECK_IN_1_SILENCE_MS = 25_000L
        const val CHECK_IN_2_SILENCE_MS = 50_000L
        const val MAX_SILENCE_HANGUP_MS = 75_000L
        const val MIN_CHECKINS_BEFORE_SILENCE_HANGUP = 2

        private val GOODBYE_KEYWORDS = listOf(
            "goodbye",
            "good bye",
            "bye",
            "bye bye",
            "see you",
            "talk to you later",
            "talk later",
            "take care",
            "hang up",
            "cut the call",
            "disconnect",
            "thank you bye",
            "thanks bye",
            "ok bye",
            "okay bye",
            "chalo bye",
            "theek hai bye",
            "rakhta hoon",
            "rakhti hoon",
            "rakhte hain",
            "phone rakho",
            "call cut",
            "kaat do",
            "baad mein baat",
            "namaste bye",
            "tata",
            "rakhi",
            "rakhchi",
            "pore kotha",
            "bhalo thako",
            "अलविदा",
            "नमस्ते",
            "रखता हूँ",
            "रखती हूँ",
            "রাখছি",
            "ভালো থাকবেন"
        )

        fun hasExplicitGoodbyePhrase(text: String): Boolean {
            val lower = text.trim().lowercase(Locale.ROOT)
            if (lower.isEmpty()) return false
            return GOODBYE_KEYWORDS.any { kw ->
                if (kw.contains(' ')) {
                    lower.contains(kw)
                } else {
                    Regex("(^|\\b)${Regex.escape(kw)}(\\b|$)").containsMatchIn(lower)
                }
            }
        }
    }
}
