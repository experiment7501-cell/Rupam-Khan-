package com.jarvis.assistant.automation

import androidx.annotation.Keep
import com.jarvis.assistant.diagnostics.FlightDomain
import com.jarvis.assistant.diagnostics.FlightSeverity
import com.jarvis.assistant.diagnostics.JovinFlightRecorder
import java.util.Locale

@Keep
enum class AmbiguityKind {
    MISSING_TARGET_RECIPIENT,
    MULTI_MATCH_COLLISION,
    MULTIPLE_APP_HANDLERS,
    UNCLEAR_DEICTIC_REFERENCE
}

@Keep
data class ClarificationCandidate(
    val id: String,
    val label: String,
    val packageName: String = "",
    val detail: String = ""
)

@Keep
data class PendingClarificationState(
    val subgoalKey: String,
    val kind: AmbiguityKind,
    val question: String,
    val options: List<ClarificationCandidate>,
    val expectedPackageName: String,
    val expiresAtMs: Long,
    val createdAtMs: Long
)

@Keep
data class NavigationBreadcrumb(
    val packageName: String,
    val screenTitleOrHash: String,
    val recordedAtMs: Long
)

enum class SpokenTurnRoute {
    EMERGENCY_STOP,
    TIER_C_CONFIRMATION,
    CLARIFICATION_REPLY,
    LIVE_STEER,
    AMBIENT_FILLER_IGNORED,
    NORMAL_CHAT
}

enum class SteerIntent {
    STOP_CANCEL,
    EXPLICIT_STEER,
    AMBIENT_FILLER,
    NONE
}

sealed interface ClarificationResumeResult {
    data class Resolved(
        val selected: ClarificationCandidate,
        val driftDetected: Boolean,
        val message: String
    ) : ClarificationResumeResult

    data object Unresolved : ClarificationResumeResult
    data class TimedOut(val closureMessage: String) : ClarificationResumeResult
}

/**
 * Strict deterministic spoken-turn arbitration mutex so live states NEVER collide:
 * 1. Unambiguous Emergency Stop / Cancel
 * 2. Pending Confirmation (Tier-C)
 * 3. AWAITING_CLARIFICATION (ask_user)
 * 4. Explicit Live SteerDirective
 * 5. Noise-safe filler suppression (while goal running)
 * 6. Normal Live Chat
 *
 * CRITICAL NEGATION-STEER RULE:
 * Leading `"nahi"` / `"no"` followed by a steering/choice correction (e.g., `"nahi upar wala"`,
 * `"nahi dusra wala"`, `"no, the second one"`) MUST NOT trigger Emergency Stop — it routes
 * cleanly to Clarification / Live Steer!
 */
object SpokenTurnArbitrator {
    private val lock = Any()

    private val UNAMBIGUOUS_STOP_REGEX = Regex(
        "(?:^|\\s)(?:ruko|ruk\\s+jao|stop|band\\s+karo|cancel|mat\\s+karo|chhod\\s+do|chhodo|bas\\s+karo|tham\\s+jao|থামো|বন্ধ\\s+করো|বাতিল|रुको|बंद\\s+करो|मत\\s+करो|छोड़\\s+दो)(?:$|\\s|[.,!?।])",
        RegexOption.IGNORE_CASE
    )
    private val STANDALONE_NO_REGEX = Regex(
        "^\\s*(?:nahi|nahin|no|nope|naa?|rehne\\s+do|rahne\\s+do|रहने\\s+दो|नहीं|না|থাক)\\s*[.,!?।]*\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val NEGATION_PREFIX_STEER_REGEX = Regex(
        "^\\s*(?:nahi|nahin|no|nope|naa?|नहीं|না)\\s*[,:-]?\\s*(.+)$",
        RegexOption.IGNORE_CASE
    )
    private val STEER_DIRECTION_OR_CHOICE_REGEX = Regex(
        "(?:upar|up|neeche|niche|down|peeche|piche|back|aage|next|pichla|prev|previous|dusra|doosra|teesra|pehla|first|second|third|1st|2nd|3rd|wala|wali|wale|left|right|baya|daya|scroll|switch|badal|alag|other|another|instead|ऊपर|नीचे|पीछे|पहला|दूसरा|तीसरा|উপরে|নিচে|প্রথম|দ্বিতীয়|তৃতীয়)",
        RegexOption.IGNORE_CASE
    )
    private val AMBIENT_FILLER_REGEX = Regex(
        "^\\s*(?:hmm+|hm+|uh+|um+|ok(?:ay)?|accha|achha|acha|haan+|han+|theek\\s+hai|thik\\s+hai|oh+|aah+|right|yeah|sahi\\s+hai|আচ্ছা|ঠিক\\s+আছে|अच्छा|ठीक\\s+है|हम्म)+\\s*[.,!?।]*\\s*$",
        RegexOption.IGNORE_CASE
    )

    @JvmStatic
    fun isUnambiguousEmergencyStop(utterance: String): Boolean {
        val clean = utterance.trim()
        if (clean.isEmpty()) return false
        // Standalone "nahi" / "rehne do" is an unambiguous stop
        if (STANDALONE_NO_REGEX.matches(clean)) return true
        // Negation + steering/choice correction ("nahi upar wala", "no, the second one") is NOT a stop!
        val negMatch = NEGATION_PREFIX_STEER_REGEX.find(clean)
        if (negMatch != null) {
            val tail = negMatch.groupValues[1].trim()
            if (STEER_DIRECTION_OR_CHOICE_REGEX.containsMatchIn(tail) &&
                !UNAMBIGUOUS_STOP_REGEX.containsMatchIn(tail)
            ) {
                return false
            }
        }
        return UNAMBIGUOUS_STOP_REGEX.containsMatchIn(clean)
    }

    @JvmStatic
    fun classifySteerIntent(utterance: String): SteerIntent {
        val clean = utterance.trim()
        if (clean.isEmpty()) return SteerIntent.NONE
        if (isUnambiguousEmergencyStop(clean)) return SteerIntent.STOP_CANCEL
        if (AMBIENT_FILLER_REGEX.matches(clean)) return SteerIntent.AMBIENT_FILLER
        val negMatch = NEGATION_PREFIX_STEER_REGEX.find(clean)
        if (negMatch != null && STEER_DIRECTION_OR_CHOICE_REGEX.containsMatchIn(negMatch.groupValues[1])) {
            return SteerIntent.EXPLICIT_STEER
        }
        if (STEER_DIRECTION_OR_CHOICE_REGEX.containsMatchIn(clean)) {
            return SteerIntent.EXPLICIT_STEER
        }
        return SteerIntent.NONE
    }

    @JvmStatic
    fun arbitrate(
        utterance: String,
        isGoalRunning: Boolean,
        isTierCPending: Boolean,
        isClarificationPending: Boolean
    ): SpokenTurnRoute = synchronized(lock) {
        val clean = utterance.trim()
        if (clean.isEmpty()) return@synchronized SpokenTurnRoute.NORMAL_CHAT

        // Priority 1: Unambiguous Emergency Stop / Cancel
        if (isUnambiguousEmergencyStop(clean)) {
            return@synchronized SpokenTurnRoute.EMERGENCY_STOP
        }
        // Priority 2: Pending Tier-C Confirmation
        if (isTierCPending) {
            return@synchronized SpokenTurnRoute.TIER_C_CONFIRMATION
        }
        // Priority 3: AWAITING_CLARIFICATION (ask_user)
        if (isClarificationPending) {
            return@synchronized SpokenTurnRoute.CLARIFICATION_REPLY
        }
        // Priority 4 & 5: Explicit Live SteerDirective or noise-safe filler suppression
        if (isGoalRunning) {
            return@synchronized when (classifySteerIntent(clean)) {
                SteerIntent.STOP_CANCEL -> SpokenTurnRoute.EMERGENCY_STOP
                SteerIntent.EXPLICIT_STEER -> SpokenTurnRoute.LIVE_STEER
                SteerIntent.AMBIENT_FILLER -> SpokenTurnRoute.AMBIENT_FILLER_IGNORED
                SteerIntent.NONE -> SpokenTurnRoute.NORMAL_CHAT
            }
        }
        SpokenTurnRoute.NORMAL_CHAT
    }
}

/**
 * Generic, zero-hardcoding clarification engine (`ask_user`) preventing blind guessing across
 * 4 universal ambiguity cases without interrogating the user.
 */
object SmartClarificationEngine {

    const val CLARIFICATION_TIMEOUT_MS = 45_000L
    const val MAX_QUESTIONS_PER_SUBGOAL = 1

    private val lock = Any()
    private var pendingState: PendingClarificationState? = null
    private val askedCountBySubgoal = HashMap<String, Int>()

    private val MISSING_RECIPIENT_VERB_REGEX = Regex(
        "^\\s*(?:call|dial|message|msg|text|send(?:\\s+a)?\\s+message|share|voice\\s+call|video\\s+call|bhejo|call\\s+karo|message\\s+bhejo|msg\\s+karo|কল\\s+করো|ম্যাসেজ\\s+পাঠাও|कॉल\\s+करो|मैसेज\\s+भेजो)(?:\\s+(?:karo|kar\\s+do|bhej\\s+do|please|now|bhai|sir|it|this))?\\s*[.,!?।]*\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val DEICTIC_REFERENCE_REGEX = Regex(
        "\\b(?:isko|ispe|is\\s+pe|ise|ye\\s+wala|yeh\\s+wala|this\\s+one|that\\s+one|open\\s+this|tap\\s+this|click\\s+this|kholo\\s+isko|tap\\s+karo\\s+ispe|এটা|ওটা|इसको|इसपे)\\b",
        RegexOption.IGNORE_CASE
    )
    private val UNDO_BACK_REGEX = Regex(
        "\\b(?:wapas\\s+jao|vaapas\\s+jao|pichli\\s+screen|pichle\\s+page|go\\s+back|back\\s+jao|undo\\s+navigation|peeche\\s+chalo|piche\\s+chalo|পিছনে\\s+যাও|আগের\\s+স্ক্রিন|वापस\\s+जाओ|पिछली\\s+स्क्रीन)\\b",
        RegexOption.IGNORE_CASE
    )

    private val ORDINAL_PATTERNS: List<Pair<Int, Regex>> = listOf(
        0 to Regex("(?:\\b(?:1st|first|one|pehla|pehle|pahla|ek)\\b|पहला|पहले|প্রথম(?:টা|টি)?)", RegexOption.IGNORE_CASE),
        1 to Regex("(?:\\b(?:2nd|second|two|dusra|doosra|dusre|do)\\b|दूसरा|दूसरे|দ্বিতীয়(?:টা|টি)?)", RegexOption.IGNORE_CASE),
        2 to Regex("(?:\\b(?:3rd|third|three|teesra|tisra|teesre|teen)\\b|तीसरा|तीसरे|তৃতীয়(?:টা|টি)?)", RegexOption.IGNORE_CASE),
        3 to Regex("(?:\\b(?:4th|fourth|four|chautha|char)\\b|चौथा|চতুর্থ(?:টা|টি)?)", RegexOption.IGNORE_CASE),
        4 to Regex("(?:\\b(?:5th|fifth|five|paanchva|panchva|paanch)\\b|पांचवां|পঞ্চম(?:টা|টি)?)", RegexOption.IGNORE_CASE)
    )

    @JvmStatic
    fun isUndoNavigationRequest(utterance: String): Boolean =
        UNDO_BACK_REGEX.containsMatchIn(utterance.trim())

    /**
     * Evaluates the 4 generic ambiguity cases before taking an irreversible or target-ambiguous action.
     * Returns `null` if unambiguous OR if the subgoal already reached the max 1-question cap.
     */
    @JvmStatic
    fun evaluateAmbiguity(
        subgoalKey: String,
        userRequest: String,
        matchingScreenOrContactCandidates: List<ClarificationCandidate> = emptyList(),
        matchingAppHandlers: List<ClarificationCandidate> = emptyList(),
        visibleDistinctCardCount: Int = 0,
        hasActiveSelection: Boolean = false,
        hasForegroundContext: Boolean = false,
        hasDefaultHandler: Boolean = false,
        expectedPackageName: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): PendingClarificationState? {
        val cleanKey = subgoalKey.trim().ifEmpty { "default" }
        synchronized(lock) {
            if ((askedCountBySubgoal[cleanKey] ?: 0) >= MAX_QUESTIONS_PER_SUBGOAL) {
                return null
            }
        }
        val req = userRequest.trim()

        // Case 1: Missing Target / Recipient
        if (MISSING_RECIPIENT_VERB_REGEX.matches(req)) {
            return createAndStoreLocked(
                subgoalKey = cleanKey,
                kind = AmbiguityKind.MISSING_TARGET_RECIPIENT,
                question = "Kiske liye karna hai? Naam ya target bata dijiye.",
                options = emptyList(),
                expectedPackageName = expectedPackageName,
                nowMs = nowMs
            )
        }

        // Case 2: Multi-Match Collision (2+ distinct equally plausible matches)
        val distinctMatches = matchingScreenOrContactCandidates
            .filter { it.label.isNotBlank() }
            .distinctBy { it.label.trim().lowercase(Locale.ROOT) + "|" + it.detail.trim().lowercase(Locale.ROOT) }
        if (distinctMatches.size >= 2) {
            val preview = distinctMatches.take(3).mapIndexed { i, c -> "${i + 1}. ${c.label}" }.joinToString(", ")
            return createAndStoreLocked(
                subgoalKey = cleanKey,
                kind = AmbiguityKind.MULTI_MATCH_COLLISION,
                question = "Yahan ${distinctMatches.size} matches mile hain: $preview. Kaunsa choose karoon?",
                options = distinctMatches.take(5),
                expectedPackageName = expectedPackageName,
                nowMs = nowMs
            )
        }

        // Case 3: Multiple App Handlers without foreground context or clear default
        val distinctApps = matchingAppHandlers
            .filter { it.label.isNotBlank() }
            .distinctBy { it.packageName.ifBlank { it.label }.lowercase(Locale.ROOT) }
        if (distinctApps.size >= 2 && !hasForegroundContext && !hasDefaultHandler) {
            val appPreview = distinctApps.take(3).joinToString(" ya ") { it.label }
            return createAndStoreLocked(
                subgoalKey = cleanKey,
                kind = AmbiguityKind.MULTIPLE_APP_HANDLERS,
                question = "$appPreview mein se kis app mein kholoon?",
                options = distinctApps.take(5),
                expectedPackageName = expectedPackageName,
                nowMs = nowMs
            )
        }

        // Case 4: Unclear Deictic Reference ("isko kholo" / "ispe tap karo")
        if (DEICTIC_REFERENCE_REGEX.containsMatchIn(req) && visibleDistinctCardCount >= 2 && !hasActiveSelection) {
            val cardOptions = distinctMatches.ifEmpty {
                (1..minOf(visibleDistinctCardCount, 5)).map { idx ->
                    ClarificationCandidate(id = "card_$idx", label = "Option $idx")
                }
            }
            return createAndStoreLocked(
                subgoalKey = cleanKey,
                kind = AmbiguityKind.UNCLEAR_DEICTIC_REFERENCE,
                question = "Screen par $visibleDistinctCardCount items hain — pehla, dusra ya kaunsa wala kholoon?",
                options = cardOptions,
                expectedPackageName = expectedPackageName,
                nowMs = nowMs
            )
        }

        return null
    }

    private fun createAndStoreLocked(
        subgoalKey: String,
        kind: AmbiguityKind,
        question: String,
        options: List<ClarificationCandidate>,
        expectedPackageName: String,
        nowMs: Long
    ): PendingClarificationState {
        val state = PendingClarificationState(
            subgoalKey = subgoalKey,
            kind = kind,
            question = question,
            options = options,
            expectedPackageName = expectedPackageName.trim(),
            expiresAtMs = nowMs + CLARIFICATION_TIMEOUT_MS,
            createdAtMs = nowMs
        )
        synchronized(lock) {
            pendingState = state
            askedCountBySubgoal[subgoalKey] = (askedCountBySubgoal[subgoalKey] ?: 0) + 1
        }
        JovinFlightRecorder.record(
            domain = FlightDomain.AGENT_BRAIN,
            severity = FlightSeverity.INFO,
            event = "ASK_USER_PAUSED",
            message = "Paused for clarification (${kind.name}, ${options.size} options)",
            meta = mapOf("kind" to kind.name, "pkg" to expectedPackageName.take(40))
        )
        return state
    }

    @JvmStatic
    fun currentPending(nowMs: Long = System.currentTimeMillis()): PendingClarificationState? = synchronized(lock) {
        val cur = pendingState ?: return@synchronized null
        if (nowMs > cur.expiresAtMs) {
            pendingState = null
            null
        } else {
            cur
        }
    }

    @JvmStatic
    fun expireIfNeeded(nowMs: Long = System.currentTimeMillis()): String? {
        val expired = synchronized(lock) {
            val cur = pendingState ?: return@synchronized false
            if (nowMs > cur.expiresAtMs) {
                pendingState = null
                true
            } else {
                false
            }
        }
        if (!expired) return null
        JovinFlightRecorder.record(
            domain = FlightDomain.AGENT_BRAIN,
            severity = FlightSeverity.INFO,
            event = "ASK_USER_RESUMED",
            message = "Clarification timed out cleanly after 45s",
            meta = mapOf("reason" to "timeout")
        )
        return "Koi baat nahi, jawab nahi mila toh maine woh step rok diya."
    }

    /** Resolves an active clarification reply via multilingual ordinals OR partial name/label tokens. */
    @JvmStatic
    fun resolveReply(
        reply: String,
        currentForegroundPackage: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): ClarificationResumeResult {
        val cur = synchronized(lock) {
            val state = pendingState ?: return ClarificationResumeResult.Unresolved
            if (nowMs > state.expiresAtMs) {
                pendingState = null
                return ClarificationResumeResult.TimedOut("Koi baat nahi, jawab nahi mila toh maine woh step rok diya.")
            }
            state
        }
        val selected = resolveChoiceFromOptions(reply, cur.options) ?: return ClarificationResumeResult.Unresolved
        synchronized(lock) { pendingState = null }
        val drift = cur.expectedPackageName.isNotBlank() &&
            currentForegroundPackage.isNotBlank() &&
            !cur.expectedPackageName.equals(currentForegroundPackage.trim(), ignoreCase = true)

        JovinFlightRecorder.record(
            domain = FlightDomain.AGENT_BRAIN,
            severity = FlightSeverity.INFO,
            event = "ASK_USER_RESUMED",
            message = "Clarification resolved -> '${selected.label.take(36)}' (drift=$drift)",
            meta = mapOf("drift" to drift.toString(), "kind" to cur.kind.name)
        )
        val msg = if (drift) {
            "App badal gaya hai, main '${selected.label}' ke liye dubara screen check kar raha hoon."
        } else {
            "Theek hai, '${selected.label}' choose kar raha hoon."
        }
        return ClarificationResumeResult.Resolved(selected = selected, driftDetected = drift, message = msg)
    }

    /** Pure multilingual ordinal + partial token matcher across Hindi/Hinglish/Bengali/English. */
    @JvmStatic
    fun resolveChoiceFromOptions(
        reply: String,
        options: List<ClarificationCandidate>
    ): ClarificationCandidate? {
        if (options.isEmpty()) return null
        val clean = reply.trim()
        if (clean.isEmpty()) return null

        // 1. Exact/ordinal match ("pehla wala", "dusra", "second", "প্রথমটা", "पहला", "2")
        val digitOnly = Regex("\\b([1-5])\\b").find(clean)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (digitOnly != null && digitOnly - 1 in options.indices) {
            return options[digitOnly - 1]
        }
        for ((idx, pattern) in ORDINAL_PATTERNS) {
            if (idx in options.indices && pattern.containsMatchIn(clean)) {
                return options[idx]
            }
        }

        // 2. Partial label/token match (requires token length >= 2, best overlap wins)
        val replyTokens = clean.lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 2 && it !in CHOICE_FILLERS }
        if (replyTokens.isEmpty()) return null

        val scored = options.mapNotNull { candidate ->
            val hay = "${candidate.label} ${candidate.detail}".lowercase(Locale.ROOT)
            val hits = replyTokens.count { tok -> hay.contains(tok) }
            if (hits > 0) candidate to hits else null
        }
        if (scored.isEmpty()) return null
        return scored.maxByOrNull { it.second }?.first
    }

    @JvmStatic
    fun clearPending() {
        synchronized(lock) { pendingState = null }
    }

    @JvmStatic
    fun resetSubgoalCap(subgoalKey: String) {
        synchronized(lock) { askedCountBySubgoal.remove(subgoalKey.trim()) }
    }

    @JvmStatic
    fun resetForTesting() {
        synchronized(lock) {
            pendingState = null
            askedCountBySubgoal.clear()
        }
    }

    private val CHOICE_FILLERS = setOf(
        "wala", "wali", "wale", "one", "the", "this", "that", "open", "kholo", "tap", "karo", "nahi", "no", "please", "choose", "select"
    )
}
