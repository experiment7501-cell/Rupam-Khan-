package com.jarvis.assistant.hyperawareness

import android.content.Context
import androidx.annotation.Keep
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.data.AssistantLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

@Keep
data class CuriosityHookRecord(
    val id: String = UUID.randomUUID().toString(),
    val topic: String,
    val questionHint: String,
    val language: AssistantLanguage = AssistantLanguage.HINGLISH,
    val salience: Int = 60,
    val createdAtMs: Long = System.currentTimeMillis(),
    val askedAtMs: Long = 0L,
    val resolved: Boolean = false
)

@Keep
data class CuriosityDecision(
    val shouldAsk: Boolean,
    val hook: CuriosityHookRecord? = null,
    val reason: String = "governor_idle",
    val askRatioRecent: Float = 0f
)

/**
 * JARVIS V6 — Genuine Curiosity Engine.
 *
 * Detects emotional cues, unfinished stories, and active project threads, generating at most
 * 1 organic, grounded follow-up question when appropriate, strictly bounded by:
 * - `<= 35%` turn cooldown governor over a rolling window (never feels like an interrogation).
 * - `0%` during rapid commands, PC automation execution, Quiet Co-Working, or Wingman Shield.
 * - Links unresolved curiosity hooks into `Parked` threads and open commitments.
 */
object CuriosityEngine {

    const val MAX_CURIOSITY_TURN_RATIO = 0.35f
    const val MIN_TURNS_BETWEEN_QUESTIONS = 2
    private const val ROLLING_WINDOW_SIZE = 10

    private val lock = Any()
    private val turnHistoryAsked = ArrayDeque<Boolean>()
    private var turnsSinceLastQuestion = MIN_TURNS_BETWEEN_QUESTIONS
    private val activeHooks = mutableListOf<CuriosityHookRecord>()

    private val _openHooksFlow = MutableStateFlow<List<CuriosityHookRecord>>(emptyList())
    val openHooksFlow: StateFlow<List<CuriosityHookRecord>> = _openHooksFlow.asStateFlow()

    private val RAPID_COMMAND_REGEX = Regex(
        "^\\s*(?:open|close|play|pause|stop|mute|unmute|set\\s+alarm|set\\s+timer|turn\\s+on|turn\\s+off|call|dial|send|type|click|press|run|kill|restart|lock|volume|brightness)\\b",
        RegexOption.IGNORE_CASE
    )

    private val UNFINISHED_STORY_OR_PROJECT_REGEX = Regex(
        "\\b(?:working\\s+on|building|shipping|debugging|stuck\\s+on|interview|exam|deadline|meeting|trip|plan|planning|thinking\\s+about|confused\\s+about|excited\\s+about|nervous\\s+about|baad\\s+mein\\s+bataunga|pore\\s+bolbo|kaam\\s+chal\\s+raha|kaj\\s+cholche|started\\s+a\\s+new|almost\\s+done)\\b",
        RegexOption.IGNORE_CASE
    )

    private val EMOTIONAL_CUE_REGEX = Regex(
        "\\b(?:finally|exhausted|stressed|weird\\s+day|crazy\\s+day|rough\\s+day|super\\s+happy|relieved|frustrated|overwhelmed|thak\\s+gaya|klanto|mon\\s+kharap|ajeeb\\s+din|bawal\\s+ho\\s+gaya)\\b",
        RegexOption.IGNORE_CASE
    )

    /**
     * Evaluates a user turn and decides whether JARVIS should ask ONE genuine curiosity question.
     */
    fun evaluateTurn(
        context: Context? = null,
        userText: String,
        register: AssistantLanguage = LanguageSoulEngine.activeRegister,
        isCommandOrPcExecution: Boolean = false,
        isQuietModeActive: Boolean = false,
        isWingmanShieldActive: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): CuriosityDecision = synchronized(lock) {
        val clean = DirectedSpeechGate.stripControlTags(userText).trim()
        if (clean.length < 6) {
            recordTurnOutcome(asked = false)
            return CuriosityDecision(false, null, "short_utterance", currentAskRatioLocked())
        }

        // 0% curiosity governor during rapid commands, PC execution, quiet mode, or Wingman shield
        if (isCommandOrPcExecution || isQuietModeActive || isWingmanShieldActive || RAPID_COMMAND_REGEX.containsMatchIn(clean)) {
            recordTurnOutcome(asked = false)
            return CuriosityDecision(false, null, "suppressed_command_quiet_or_wingman", currentAskRatioLocked())
        }

        // Extract curiosity hook if user hinted at an unfinished story, project, or emotional cue
        val extracted = extractHookLocked(clean, register, nowMs)
        if (extracted != null) {
            val duplicate = activeHooks.any {
                !it.resolved && it.topic.equals(extracted.topic, ignoreCase = true)
            }
            if (!duplicate) {
                activeHooks.add(0, extracted)
                if (activeHooks.size > 20) {
                    activeHooks.removeAt(activeHooks.lastIndex)
                }
                _openHooksFlow.value = activeHooks.filter { !it.resolved }
                // Link unresolved hook to Parked threads in SQLite if context available & safe
                if (context != null && !UnifiedMemoryRepository.containsBlockedPrivateSecret(extracted.topic)) {
                    runCatching {
                        JarvisAutonomousDatabase.getInstance(context.applicationContext)
                            .insertParkedConversationThread(
                                ParkedConversationThreadRecord(
                                    id = "curiosity_${extracted.topic.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").take(36)}",
                                    topicSummary = extracted.topic.take(160),
                                    parkedAtMillis = nowMs,
                                    expiresAtMillis = nowMs + ParkedConversationThreadRecord.DEFAULT_TTL_MS,
                                    resumed = false
                                )
                            )
                    }
                }
            }
        }

        // Enforce cooldown + <= 35% ratio governor
        val projectedRatio = projectedAskRatioLocked()
        if (turnsSinceLastQuestion < MIN_TURNS_BETWEEN_QUESTIONS || projectedRatio > MAX_CURIOSITY_TURN_RATIO) {
            recordTurnOutcome(asked = false)
            return CuriosityDecision(false, null, "ratio_or_cooldown_governor", currentAskRatioLocked())
        }

        val candidate = extracted ?: activeHooks.firstOrNull { !it.resolved && it.askedAtMs == 0L }
        if (candidate == null) {
            recordTurnOutcome(asked = false)
            return CuriosityDecision(false, null, "no_salient_hook", currentAskRatioLocked())
        }

        // Check anti-repetition ledger so we never repeat the same curiosity hook
        if (AntiRepetitionLedger.wasCuriosityHookUsedRecently(candidate.topic)) {
            recordTurnOutcome(asked = false)
            return CuriosityDecision(false, null, "anti_repetition_blocked", currentAskRatioLocked())
        }

        val marked = candidate.copy(askedAtMs = nowMs)
        val idx = activeHooks.indexOfFirst { it.id == candidate.id }
        if (idx >= 0) {
            activeHooks[idx] = marked
        }
        _openHooksFlow.value = activeHooks.filter { !it.resolved }
        AntiRepetitionLedger.recordCuriosityHook(candidate.topic)
        recordTurnOutcome(asked = true)

        CuriosityDecision(
            shouldAsk = true,
            hook = marked,
            reason = "genuine_curiosity_selected",
            askRatioRecent = currentAskRatioLocked()
        )
    }

    fun markHookResolved(topicSnippet: String) = synchronized(lock) {
        val needle = topicSnippet.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) return@synchronized
        for (i in activeHooks.indices) {
            if (activeHooks[i].topic.lowercase(Locale.ROOT).contains(needle)) {
                activeHooks[i] = activeHooks[i].copy(resolved = true)
            }
        }
        _openHooksFlow.value = activeHooks.filter { !it.resolved }
    }

    fun buildPromptHint(decision: CuriosityDecision): String {
        if (!decision.shouldAsk || decision.hook == null) return ""
        return "<curiosity_hook>Ask at most ONE natural, warm follow-up question about \"${decision.hook.topic}\" (${decision.hook.questionHint}). Never interrogate.</curiosity_hook>"
    }

    fun currentAskRatio(): Float = synchronized(lock) { currentAskRatioLocked() }

    private fun extractHookLocked(
        cleanText: String,
        register: AssistantLanguage,
        nowMs: Long
    ): CuriosityHookRecord? {
        val hasStory = UNFINISHED_STORY_OR_PROJECT_REGEX.containsMatchIn(cleanText)
        val hasEmotion = EMOTIONAL_CUE_REGEX.containsMatchIn(cleanText)
        if (!hasStory && !hasEmotion) return null
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(cleanText)) return null

        val topic = cleanText.replace(Regex("\\s+"), " ").take(90)
        val hint = when (register) {
            AssistantLanguage.HINGLISH ->
                if (hasEmotion) "gently ask what happened today without fixing" else "ask one casual question on how that is shaping up"
            AssistantLanguage.BENGLISH ->
                if (hasEmotion) "gently ask ajke ki holo without lecturing" else "ask one warm casual follow-up in Banglish"
            AssistantLanguage.ENGLISH ->
                if (hasEmotion) "gently ask what made today feel that way" else "ask one concise, genuine follow-up question"
        }
        return CuriosityHookRecord(
            topic = topic,
            questionHint = hint,
            language = register,
            salience = if (hasEmotion) 85 else 70,
            createdAtMs = nowMs
        )
    }

    private fun recordTurnOutcome(asked: Boolean) {
        turnHistoryAsked.addLast(asked)
        while (turnHistoryAsked.size > ROLLING_WINDOW_SIZE) {
            turnHistoryAsked.removeFirst()
        }
        turnsSinceLastQuestion = if (asked) 0 else turnsSinceLastQuestion + 1
    }

    private fun currentAskRatioLocked(): Float {
        if (turnHistoryAsked.isEmpty()) return 0f
        return turnHistoryAsked.count { it }.toFloat() / turnHistoryAsked.size.toFloat()
    }

    private fun projectedAskRatioLocked(): Float {
        val window = turnHistoryAsked.takeLast(ROLLING_WINDOW_SIZE - 1)
        val askedCount = window.count { it } + 1
        val total = (window.size + 1).coerceAtLeast(3)
        return askedCount.toFloat() / total.toFloat()
    }

    fun resetToDay0() = synchronized(lock) {
        turnHistoryAsked.clear()
        turnsSinceLastQuestion = MIN_TURNS_BETWEEN_QUESTIONS
        activeHooks.clear()
        _openHooksFlow.value = emptyList()
    }
}
