package com.jarvis.assistant.hyperawareness

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs

/**
 * JARVIS V4.5 — RAM-Only In-App Chat Typing Kinematics Sensor (0 API Tokens, Zero Keylogging).
 *
 * Strictly observes ONLY the app's own Compose chat `BasicTextField` draft changes.
 * NEVER records keystrokes to disk, NEVER installs any system-wide keylogger, and
 * automatically ignores:
 * - Secret/password/OTP/PIN/numeric-only sensitive inputs
 * - Clipboard pastes or voice-to-text bulk inserts (`abs(delta) >= 8` in one frame)
 * - Programmatic text clears (`newText.isEmpty()`)
 *
 * Emits `HEAVY_SELF_CENSOR` ONLY when:
 *   `(deletedChars >= 18 || backspaceRatio >= 0.45f) && draftDurationMs >= 6000L`
 *   (or a long >= 32-char draft gets manually shrunk back to <= 12 chars after >= 6000ms).
 */
object TypingRhythmSensor {

    const val BULK_PASTE_OR_DICTATION_DELTA = 8
    const val HEAVY_SELF_CENSOR_MIN_DELETED = 18
    const val HEAVY_SELF_CENSOR_MIN_RATIO = 0.45f
    const val HEAVY_SELF_CENSOR_MIN_DURATION_MS = 6_000L
    const val HESITANT_PAUSE_MIN_MS = 4_000L
    const val RUSHED_MIN_INSERTED = 24
    const val RUSHED_MAX_DURATION_MS = 5_500L

    private val SECRET_OR_OTP_PATTERN = Regex(
        "(?:\\b(?:otp|pin|cvv|password|passwd|passcode|mpin|upi\\s*pin|secret|token)\\b|^\\d{4,8}$)",
        RegexOption.IGNORE_CASE
    )

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val lock = Any()
    private var draftStartMs: Long = 0L
    private var lastEventMs: Long = 0L
    private var lastLength: Int = 0
    private var peakLength: Int = 0
    private var insertedChars: Int = 0
    private var deletedChars: Int = 0
    private var maxPauseMs: Long = 0L
    private var secretDraftSuppressed: Boolean = false
    private var lastSubmittedSnapshot: TypingRhythmSnapshot = TypingRhythmSnapshot()

    private val _snapshotFlow = MutableStateFlow(TypingRhythmSnapshot())
    val snapshotFlow: StateFlow<TypingRhythmSnapshot> = _snapshotFlow.asStateFlow()

    val currentSnapshot: TypingRhythmSnapshot
        get() = _snapshotFlow.value

    fun isDraftInProgress(): Boolean = synchronized(lock) {
        _snapshotFlow.value.draftInProgress && lastLength > 0
    }

    /**
     * Passive Compose `onValueChange` callback. Never stores raw text.
     */
    fun onDraftChanged(
        previousText: String,
        newText: String,
        isSecretField: Boolean = false,
        nowMillis: Long = nowMs()
    ): TypingRhythmSnapshot {
        synchronized(lock) {
            if (isSecretField || SECRET_OR_OTP_PATTERN.containsMatchIn(newText.trim())) {
                secretDraftSuppressed = true
                val suppressed = TypingRhythmSnapshot(
                    cue = TypingRhythmCue.CALM_FLOW,
                    draftInProgress = false,
                    updatedAtMs = nowMillis
                )
                _snapshotFlow.value = suppressed
                return suppressed
            }

            // Programmatic clear (or user sent message): reset cleanly without triggering self-censor
            if (newText.isEmpty()) {
                resetDraftCountersLocked()
                val cleared = TypingRhythmSnapshot(
                    cue = TypingRhythmCue.CALM_FLOW,
                    draftInProgress = false,
                    updatedAtMs = nowMillis
                )
                _snapshotFlow.value = cleared
                return cleared
            }

            if (secretDraftSuppressed) {
                // Fresh non-secret draft started after a secret field
                resetDraftCountersLocked()
            }

            val prevLen = previousText.length
            val newLen = newText.length
            val delta = newLen - prevLen

            // Ignore clipboard paste, voice-to-text bulk dictation, or autocorrect whole-phrase swaps
            if (abs(delta) >= BULK_PASTE_OR_DICTATION_DELTA) {
                if (draftStartMs == 0L) draftStartMs = nowMillis
                lastEventMs = nowMillis
                lastLength = newLen
                if (newLen > peakLength) peakLength = newLen
                val unchanged = buildSnapshotLocked(nowMillis, inProgress = true)
                _snapshotFlow.value = unchanged
                return unchanged
            }

            if (draftStartMs == 0L) {
                draftStartMs = nowMillis
                lastEventMs = nowMillis
                peakLength = maxOf(prevLen, newLen)
            } else {
                val pause = (nowMillis - lastEventMs).coerceAtLeast(0L)
                if (pause > maxPauseMs) {
                    maxPauseMs = pause
                }
                lastEventMs = nowMillis
            }

            if (delta > 0) {
                insertedChars += delta
            } else if (delta < 0) {
                deletedChars += abs(delta)
            }

            lastLength = newLen
            if (newLen > peakLength) peakLength = newLen

            val updated = buildSnapshotLocked(nowMillis, inProgress = true)
            _snapshotFlow.value = updated
            return updated
        }
    }

    /**
     * Captures the final kinematics snapshot when the user taps Send, then resets live draft state.
     */
    fun onDraftSubmitted(nowMillis: Long = nowMs()): TypingRhythmSnapshot {
        synchronized(lock) {
            val finalSnap = if (secretDraftSuppressed) {
                TypingRhythmSnapshot(cue = TypingRhythmCue.CALM_FLOW, draftInProgress = false, updatedAtMs = nowMillis)
            } else {
                buildSnapshotLocked(nowMillis, inProgress = false)
            }
            lastSubmittedSnapshot = finalSnap
            resetDraftCountersLocked()
            _snapshotFlow.value = finalSnap.copy(draftInProgress = false)
            return finalSnap
        }
    }

    fun getLastSubmittedSnapshot(): TypingRhythmSnapshot = synchronized(lock) { lastSubmittedSnapshot }

    fun onDraftClearedOrSent(nowMillis: Long = nowMs()) {
        synchronized(lock) {
            resetDraftCountersLocked()
            _snapshotFlow.value = TypingRhythmSnapshot(
                cue = TypingRhythmCue.CALM_FLOW,
                draftInProgress = false,
                updatedAtMs = nowMillis
            )
        }
    }

    private fun buildSnapshotLocked(nowMillis: Long, inProgress: Boolean): TypingRhythmSnapshot {
        val durationMs = if (draftStartMs > 0L) (nowMillis - draftStartMs).coerceAtLeast(0L) else 0L
        val totalKeystrokes = (insertedChars + deletedChars).coerceAtLeast(1)
        val backspaceRatio = deletedChars.toFloat() / totalKeystrokes.toFloat()
        val longDraftReducedToShort = peakLength >= 32 && lastLength in 1..12 && deletedChars >= 16

        val cue = when {
            durationMs >= HEAVY_SELF_CENSOR_MIN_DURATION_MS &&
                (deletedChars >= HEAVY_SELF_CENSOR_MIN_DELETED ||
                    backspaceRatio >= HEAVY_SELF_CENSOR_MIN_RATIO ||
                    longDraftReducedToShort) -> TypingRhythmCue.HEAVY_SELF_CENSOR

            maxPauseMs >= HESITANT_PAUSE_MIN_MS && (deletedChars >= 4 || durationMs >= 5_000L) ->
                TypingRhythmCue.HESITANT_EDIT

            insertedChars >= RUSHED_MIN_INSERTED &&
                durationMs in 500L..RUSHED_MAX_DURATION_MS &&
                backspaceRatio < 0.12f -> TypingRhythmCue.RUSHED_HYPED

            else -> TypingRhythmCue.CALM_FLOW
        }

        return TypingRhythmSnapshot(
            cue = cue,
            draftDurationMs = durationMs,
            deletedChars = deletedChars,
            insertedChars = insertedChars,
            backspaceRatio = backspaceRatio,
            maxPauseMs = maxPauseMs,
            longDraftReducedToShort = longDraftReducedToShort,
            draftInProgress = inProgress,
            updatedAtMs = nowMillis
        )
    }

    private fun resetDraftCountersLocked() {
        draftStartMs = 0L
        lastEventMs = 0L
        lastLength = 0
        peakLength = 0
        insertedChars = 0
        deletedChars = 0
        maxPauseMs = 0L
        secretDraftSuppressed = false
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
        synchronized(lock) {
            resetDraftCountersLocked()
            lastSubmittedSnapshot = TypingRhythmSnapshot()
            _snapshotFlow.value = TypingRhythmSnapshot()
        }
    }
}

/**
 * JARVIS V4.5 — Zero-Token Subtext & Contradiction Intelligence.
 *
 * Detects when the user writes/says a minimizing brush-off ("sab theek hai", "theek hoon",
 * "chhod yaar", "chill hoon", "kuch nahi", "i'm fine", "leave it") while contradicted by:
 * - `LocalAcousticMoodSensor` (`EXHAUSTED` / `STRESSED`)
 * - `TypingRhythmSensor` (`HEAVY_SELF_CENSOR` / `HESITANT_EDIT`)
 * - An active `WORRY` emotional imprint or `STALLED`/`ONGOING` stress-linked story arc.
 *
 * Strictly NEVER exposes raw metrics (backspace counts, pause ms, RMS) to the user.
 */
object SubtextContradictionEngine {

    private val MINIMIZING_PHRASE_REGEX = Regex(
        "(?:\\b(?:sab\\s+theek\\s+hai|sab\\s+thik\\s+hai|main\\s+theek\\s+hoon|main\\s+thik\\s+hoon|theek\\s+hoon|thik\\s+hoon|chhod\\s+yaar|chhod\\s+na|chhod\\s+de|chill\\s+hoon|kuch\\s+nahi|kuch\\s+nhi|koi\\s+baat\\s+nahi|i'?m\\s+fine|im\\s+fine|i\\s+am\\s+fine|it'?s\\s+fine|all\\s+good|leave\\s+it|never\\s*mind|nothing\\s+much)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val STRESS_ARC_HINT_REGEX = Regex(
        "(?:stress|deadline|exam|interview|fail|fight|sick|hospital|pressure|overwhelm|tension|broke|anxious|tired|burnout|stuck|problem|issue|loss)",
        RegexOption.IGNORE_CASE
    )

    private val _lastAssessmentFlow = MutableStateFlow(SubtextAssessment())
    val lastAssessmentFlow: StateFlow<SubtextAssessment> = _lastAssessmentFlow.asStateFlow()

    val lastAssessment: SubtextAssessment
        get() = _lastAssessmentFlow.value

    fun evaluate(
        userText: String,
        acousticSnapshot: AcousticMoodSnapshot = LocalAcousticMoodSensor.currentSnapshot,
        typingSnapshot: TypingRhythmSnapshot = TypingRhythmSensor.getLastSubmittedSnapshot(),
        emotionalImprints: List<EmotionalMemoryImprintRecord> = emptyList(),
        activeStoryArcs: List<ActiveStoryArcRecord> = emptyList(),
        nowMs: Long = System.currentTimeMillis()
    ): SubtextAssessment {
        val clean = userText.trim()
        val isMinimizing = clean.isNotEmpty() && MINIMIZING_PHRASE_REGEX.containsMatchIn(clean)
        val acousticContradiction =
            acousticSnapshot.mood == AcousticMoodFlag.EXHAUSTED ||
                acousticSnapshot.mood == AcousticMoodFlag.STRESSED
        val typingContradiction =
            typingSnapshot.cue == TypingRhythmCue.HEAVY_SELF_CENSOR ||
                typingSnapshot.cue == TypingRhythmCue.HESITANT_EDIT
        val recentWorryImprint = emotionalImprints.any {
            it.jarvisEmotionTag == EmotionalImprintTag.WORRY && it.isUnresolvedWithin48hAt(nowMs)
        }
        val tenseStoryArc = activeStoryArcs.any { arc ->
            arc.status != StoryArcStatus.RESOLVED &&
                (STRESS_ARC_HINT_REGEX.containsMatchIn(arc.arcTitle) ||
                    STRESS_ARC_HINT_REGEX.containsMatchIn(arc.latestUpdate))
        }

        val contradicted = isMinimizing &&
            (acousticContradiction || typingContradiction || recentWorryImprint || tenseStoryArc)

        val assessment = if (contradicted) {
            SubtextAssessment(
                contradictionDetected = true,
                flagWire = "SUBTEXT_CONTRADICTION_DETECTED",
                intuitionHint = "User is brushing it off while visibly carrying weight. Gently call it out with pure care — NEVER mention typing, backspaces, pauses, or audio metrics.",
                literalMinimizingDetected = true
            )
        } else if (typingSnapshot.cue == TypingRhythmCue.HEAVY_SELF_CENSOR && clean.length <= 28) {
            SubtextAssessment(
                contradictionDetected = true,
                flagWire = "SUBTEXT_CONTRADICTION_DETECTED",
                intuitionHint = "User seems to be holding something back. Keep the door gently open with warmth — NEVER mention typing or editing behavior.",
                literalMinimizingDetected = isMinimizing
            )
        } else {
            SubtextAssessment(
                contradictionDetected = false,
                flagWire = "NONE",
                intuitionHint = "",
                literalMinimizingDetected = isMinimizing
            )
        }

        _lastAssessmentFlow.value = assessment
        return assessment
    }

    fun clearForTesting() {
        _lastAssessmentFlow.value = SubtextAssessment()
    }
}

/**
 * JARVIS V4.5 — Anti-Fix-It Empathy Listening Lock.
 *
 * When genuine vulnerability, stress, exhaustion, or subtext contradiction is active,
 * sets `antiFixItMode = true` so JARVIS validates emotions warmly with ZERO unsolicited
 * bullet lists, pep-talk lectures, or productivity tips.
 *
 * Immediately unlocks (`antiFixItMode = false`) when the user explicitly asks for help/solutions.
 */
object EmpathyListeningLock {

    private val EXPLICIT_HELP_REGEX = Regex(
        "(?:\\b(?:kya\\s+karoon|kya\\s+karu|kya\\s+karna\\s+chahiye|solution\\s+bata|help\\s+kar|help\\s+me|help|fix\\s+bata|kaise\\s+theek\\s+karu|idea\\s+de|suggest\\s+kar|suggest|advice|steps\\s+bata|plan\\s+bata|what\\s+should\\s+i\\s+do|how\\s+do\\s+i\\s+fix)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val VULNERABILITY_REGEX = Regex(
        "(?:\\b(?:thak\\s+gaya|thak\\s+gayi|exhausted|burnout|overwhelmed|stressed|depressed|lonely|akela\\s+lag|mann\\s+nahi|ro\\s+raha|rona\\s+aa|dard\\s+ho|dimag\\s+kharab|bahut\\s+bura|vent|just\\s+listen|bas\\s+sun\\s+le|sun\\s+le\\s+yaar)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val _stateFlow = MutableStateFlow(EmpathyLockState())
    val stateFlow: StateFlow<EmpathyLockState> = _stateFlow.asStateFlow()

    val currentState: EmpathyLockState
        get() = _stateFlow.value

    fun evaluate(
        userText: String,
        dominantDrive: DominantInternalDrive = DominantInternalDrive.NONE,
        subtext: SubtextAssessment = SubtextContradictionEngine.lastAssessment,
        typingCue: TypingRhythmCue = TypingRhythmSensor.getLastSubmittedSnapshot().cue,
        acousticMood: AcousticMoodFlag = LocalAcousticMoodSensor.currentSnapshot.mood,
        nowMs: Long = System.currentTimeMillis()
    ): EmpathyLockState {
        val clean = userText.trim()
        val askedForHelp = clean.isNotEmpty() && EXPLICIT_HELP_REGEX.containsMatchIn(clean)
        if (askedForHelp) {
            val unlocked = EmpathyLockState(
                antiFixItMode = false,
                reason = "explicit_help_requested",
                explicitHelpRequested = true,
                updatedAtMs = nowMs
            )
            _stateFlow.value = unlocked
            return unlocked
        }

        val shouldLock = dominantDrive == DominantInternalDrive.DEEP_EMPATHY ||
            subtext.contradictionDetected ||
            typingCue == TypingRhythmCue.HEAVY_SELF_CENSOR ||
            acousticMood == AcousticMoodFlag.EXHAUSTED ||
            acousticMood == AcousticMoodFlag.STRESSED ||
            (clean.isNotEmpty() && VULNERABILITY_REGEX.containsMatchIn(clean))

        val reason = when {
            dominantDrive == DominantInternalDrive.DEEP_EMPATHY -> "deep_empathy_drive"
            subtext.contradictionDetected -> "subtext_contradiction"
            typingCue == TypingRhythmCue.HEAVY_SELF_CENSOR -> "heavy_self_censor"
            acousticMood == AcousticMoodFlag.EXHAUSTED -> "acoustic_exhausted"
            acousticMood == AcousticMoodFlag.STRESSED -> "acoustic_stressed"
            shouldLock -> "emotional_vent_detected"
            else -> "clear"
        }

        val state = EmpathyLockState(
            antiFixItMode = shouldLock,
            reason = reason,
            explicitHelpRequested = false,
            updatedAtMs = nowMs
        )
        _stateFlow.value = state
        return state
    }

    fun clearForTesting() {
        _stateFlow.value = EmpathyLockState()
    }
}

/**
 * JARVIS V4.5 — Human Micro-Imperfections & Cognitive Recall Cadence Gate.
 *
 * Strictly DISABLED (0%) during P1–P3 emergencies/reminders/navigation, utility commands,
 * or `DEEP_EMPATHY` / `antiFixItMode` vulnerability turns.
 * In casual conversation, caps subtle mid-thought self-corrections to at most once every 5 turns.
 */
object HumanCadenceEngine {

    const val MIN_CASUAL_TURNS_BETWEEN_SELF_CORRECTIONS = 5

    private val UTILITY_COMMAND_REGEX = Regex(
        "(?:\\b(?:alarm|timer|reminder|navigate|directions|route|call|dial|whatsapp|sms|send\\s+message|otp|weather|calculate|convert|open\\s+app|turn\\s+on|turn\\s+off|battery|volume|brightness)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val lock = Any()
    private var casualTurnCounter: Int = 0
    private var lastSelfCorrectionTurn: Int = -MIN_CASUAL_TURNS_BETWEEN_SELF_CORRECTIONS

    fun evaluateCadenceGate(
        userText: String = "",
        isP1ToP3Active: Boolean = false,
        isUtilityCommand: Boolean = false,
        dominantDrive: DominantInternalDrive = DominantInternalDrive.NONE,
        antiFixItMode: Boolean = EmpathyListeningLock.currentState.antiFixItMode,
        isRecallingOlderMemory: Boolean = false
    ): CadenceGateDecision {
        val detectedUtility = isUtilityCommand ||
            (userText.isNotBlank() && UTILITY_COMMAND_REGEX.containsMatchIn(userText))

        if (isP1ToP3Active || detectedUtility || dominantDrive == DominantInternalDrive.DEEP_EMPATHY || antiFixItMode) {
            val reason = when {
                isP1ToP3Active -> "p1_to_p3_priority_lock"
                detectedUtility -> "utility_command_clarity_lock"
                dominantDrive == DominantInternalDrive.DEEP_EMPATHY -> "deep_empathy_sincerity_lock"
                else -> "anti_fix_it_empathy_lock"
            }
            return CadenceGateDecision(
                enabled = false,
                allowSelfCorrectionThisTurn = false,
                allowRecallHesitation = false,
                directive = "Direct, crystal-clear sincere delivery — ZERO self-corrections or filler.",
                reason = reason
            )
        }

        synchronized(lock) {
            casualTurnCounter++
            val allowCorrection = (casualTurnCounter - lastSelfCorrectionTurn) >= MIN_CASUAL_TURNS_BETWEEN_SELF_CORRECTIONS
            if (allowCorrection) {
                lastSelfCorrectionTurn = casualTurnCounter
            }
            val directive = buildString {
                append("Natural unscripted human cadence")
                if (allowCorrection) {
                    append("; one subtle mid-thought self-correction allowed if organic (e.g., 'matlab—nahi, actually...')")
                } else {
                    append("; keep phrasing smooth without forced self-corrections")
                }
                if (isRecallingOlderMemory) {
                    append("; warm natural recall beat allowed ('ek second, woh wala... haan!')")
                }
                append(".")
            }
            return CadenceGateDecision(
                enabled = true,
                allowSelfCorrectionThisTurn = allowCorrection,
                allowRecallHesitation = isRecallingOlderMemory,
                directive = directive,
                reason = "casual_dialogue_open"
            )
        }
    }

    fun clearForTesting() {
        synchronized(lock) {
            casualTurnCounter = 0
            lastSelfCorrectionTurn = -MIN_CASUAL_TURNS_BETWEEN_SELF_CORRECTIONS
        }
    }
}

/**
 * JARVIS V4.5 — Human Fuzzy-Time Formatter.
 *
 * Converts raw millisecond timestamps into natural conversational Hinglish/English fuzzy time
 * ("thodi der pehle", "kal raat", "do-teen din pehle", "pichle hafte") so JARVIS NEVER sounds
 * like an SQLite database reciting raw dates or clock times in casual dialogue.
 */
object FuzzyTimeFormatter {

    fun formatCasualFuzzyTime(
        eventMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        if (eventMillis <= 0L) return "kuch time pehle"
        val deltaMs = (nowMillis - eventMillis).coerceAtLeast(0L)
        val deltaMinutes = deltaMs / 60_000L
        val deltaHours = deltaMs / 3_600_000L

        val eventZdt = Instant.ofEpochMilli(eventMillis).atZone(zoneId)
        val nowZdt = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
        val dayDiff = ChronoUnit.DAYS.between(eventZdt.toLocalDate(), nowZdt.toLocalDate())

        return when {
            deltaMinutes < 15L -> "abhi thodi der pehle"
            deltaHours < 3L -> "thodi der pehle"
            dayDiff == 0L -> {
                val hour = eventZdt.hour
                when {
                    hour in 5..11 -> "aaj subah"
                    hour in 12..16 -> "aaj dopahar"
                    hour in 17..20 -> "aaj shaam"
                    else -> "aaj thodi der pehle"
                }
            }
            dayDiff == 1L -> {
                val hour = eventZdt.hour
                when {
                    hour >= 20 || hour <= 3 -> "kal raat"
                    hour in 5..11 -> "kal subah"
                    else -> "kal"
                }
            }
            dayDiff in 2L..4L -> "do-teen din pehle"
            dayDiff in 5L..11L -> "pichle hafte"
            dayDiff in 12L..25L -> "do-teen hafte pehle"
            dayDiff in 26L..45L -> "pichle mahine"
            else -> "kuch mahine pehle"
        }
    }

    /**
     * Checks that a formatted fuzzy string does not leak raw ISO dates (`2026-06-15`) or raw clock times (`14:32`).
     */
    fun containsRawTimestampLeak(text: String): Boolean {
        val rawDateOrClock = Regex("(?:\\b20\\d{2}[-/]\\d{2}[-/]\\d{2}\\b|\\b\\d{1,2}:\\d{2}(?::\\d{2})?\\b)")
        return rawDateOrClock.containsMatchIn(text.lowercase(Locale.ROOT))
    }
}
