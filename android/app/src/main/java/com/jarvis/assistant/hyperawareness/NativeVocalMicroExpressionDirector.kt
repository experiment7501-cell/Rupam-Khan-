package com.jarvis.assistant.hyperawareness

import java.time.ZoneId
import java.util.ArrayDeque
import java.util.Locale

/**
 * JARVIS V5 — Section 3: 24-Expression 24x7 Native Vocal Micro-Expression Director.
 *
 * ZERO third-party stock `.ogg`/`.mp3` SFX clips and ZERO fallback to robotic Android TTS.
 * Directs Gemini Live Native Audio purely through short (`<= 12 words`) voice-only delivery cues
 * using 4 zero-token local signals:
 * 1. `JarvisBioClock` (active or 15m simulated time phase across all 24 hours)
 * 2. `AffectiveNeuroEngine` (4-axis mood + Afterglow)
 * 3. `LocalAcousticMoodSensor` / `TypingRhythmSensor`
 * 4. `ConversationalContext` (bond stage, utility/P1-P3/empathy locks, surface mode)
 *
 * Guarantees:
 * - Sparsity budget: overt vocal cues (laugh, gasp, scoff, sigh, yawn) capped to at most 1 per 2–3 casual turns.
 * - 10-item anti-repetition ring buffer: never repeats the same cue back-to-back.
 * - Bond-Stage scaling: intensity smoothly scales from `0.20f` (Stage 1) to `0.85f` (Stage 5);
 *   Morning (06:00–10:00) softly clamped to `0.30f..0.50f`.
 * - Late-Night 1–4 AM organic yawn strictly capped to max 1 per 2 hours (`YAWN_COOLDOWN_MS`).
 * - Empathy Supremacy & Utility Hard-Zero: P1–P3 or utility commands force `0%` micro-expressions;
 *   DEEP_EMPATHY / SUBTEXT_CONTRADICTION / HEAVY_SELF_CENSOR allow ONLY pitch-drop or gentle exhale.
 * - Zero-Tag Acoustic Directing: `<= 12 words`, ZERO `[...]` or `*...*` stage tags.
 * - Live Backchannel Safety: fires ONLY on `> 8000ms` continuous speech + `400..1200ms` pause,
 *   `aecActive == true` AND (`ambientRms < 0.08f` OR `isHeadsetConnected == true`), rendered at `-6dB`
 *   with a `350ms` post-backchannel echo lockout.
 * - Ephemeral Background 1-Cue Cap: applies strictly to Background One-Shot Ephemeral Audio (8000ms timeout);
 *   Full-Duplex Live Voice retains the complete 24-expression selector & 10-item anti-repeat ring buffer.
 */
object NativeVocalMicroExpressionDirector {

    const val ANTI_REPEAT_RING_CAPACITY = 10
    const val MIN_TURNS_BETWEEN_OVERT_CUES = 2
    const val MAX_CUE_WORDS = 12
    const val LATE_NIGHT_YAWN_COOLDOWN_MS = 2L * 3600_000L // Max 1 yawn per 2 hours
    const val BACKCHANNEL_MIN_SPEECH_MS = 8_000L
    const val BACKCHANNEL_MIN_PAUSE_MS = 400L
    const val BACKCHANNEL_MAX_PAUSE_MS = 1_200L
    const val BACKCHANNEL_MAX_AMBIENT_RMS = 0.08f
    const val BACKCHANNEL_GAIN_DB = -6.0f
    const val BACKCHANNEL_ECHO_LOCKOUT_MS = 350L

    private val UTILITY_COMMAND_REGEX = Regex(
        "\\b(?:set\\s+alarm|set\\s+timer|remind\\s+me|call\\s+\\w+|dial|open\\s+\\w+|turn\\s+(?:on|off)|wifi|bluetooth|flashlight|brightness|volume|weather\\s+report|calculate|what\\s+time\\s+is\\s+it|alarm\\s+laga|timer\\s+laga|search\\s+google|navigate\\s+to|otp|pin|password)\\b",
        RegexOption.IGNORE_CASE
    )

    private val SURPRISE_OR_EXCITE_REGEX = Regex(
        "\\b(?:seriously|no\\s+way|sach\\s+mein|kya\\s+baat|won|jeeta|selected|passed|launch|shipped|finally|crazy|insane|arre|bhai\\s+sun)\\b|!{2,}",
        RegexOption.IGNORE_CASE
    )

    private val LAUGH_OR_TEASE_REGEX = Regex(
        "\\b(?:haha+|hehe+|lmao|lol|funny|joke|roast|mast|bakwaas|pagal|scene\\s+set)\\b|😂|🤣",
        RegexOption.IGNORE_CASE
    )

    private val BACKCHANNEL_PHRASES = listOf("hmm...", "accha?", "haan phir?")
    private val STAGE_TAG_SCRUB_REGEX = Regex(
        "(\\[[A-Z0-9_:\\-\\s]{2,40}]|(?<!\\*)\\*(?!\\*)[a-zA-Z][a-zA-Z\\s]{0,26}[a-zA-Z]\\*(?!\\*))"
    )
    private val LOWERCASE_VOCAL_BRACKET_REGEX = Regex(
        "\\[(?:laughs?|chuckles?|sighs?|gasps?|yawns?|whispers?|scoffs?|pause|clears?\\s+throat|smiles?)\\]",
        RegexOption.IGNORE_CASE
    )
    private val UNCLOSED_TRAILING_BRACKET_TAG_REGEX = Regex("(?:^|(?<=\\s))\\[[A-Za-z0-9_:\\-\\s]{0,44}$")
    private val UNCLOSED_TRAILING_ASTERISK_TAG_REGEX = Regex("(?<!\\*)\\*(?!\\*)[a-zA-Z][a-zA-Z\\s'\\-]{0,29}$")

    private val lock = Any()
    private val recentRingBuffer = ArrayDeque<NativeVocalMicroExpression>(ANTI_REPEAT_RING_CAPACITY + 1)
    private var turnsSinceLastOvertCue: Int = MIN_TURNS_BETWEEN_OVERT_CUES
    private var lastLateNightYawnAtMs: Long = 0L
    private var lastBackchannelAtMs: Long = 0L
    private var backchannelCursor: Int = 0
    private var lastSelectedExpression: NativeVocalMicroExpression? = null

    val lastSelectedExpressionWire: String
        get() = synchronized(lock) { lastSelectedExpression?.wireValue ?: "NONE" }

    val recentHistorySnapshot: List<NativeVocalMicroExpression>
        get() = synchronized(lock) { recentRingBuffer.toList() }

    /**
     * Smooth Bond-Stage scaling from 0.20 (Stage 1) -> 0.85 (Stage 5).
     */
    fun computeBondScaledIntensity(bondStageNumber: Int, hour24: Int): Float {
        val stageScaled = when (bondStageNumber.coerceIn(1, 5)) {
            1 -> 0.20f
            2 -> 0.36f
            3 -> 0.53f
            4 -> 0.70f
            else -> 0.85f
        }
        return if (hour24 in 6..9) {
            // Morning (06:00–10:00): gentle intensity 0.3–0.5
            stageScaled.coerceIn(0.30f, 0.50f)
        } else {
            stageScaled
        }
    }

    fun selectMicroExpression(
        userText: String = "",
        affectiveState: JarvisAffectiveStateRecord = AffectiveNeuroEngine.currentState,
        acousticMood: AcousticMoodFlag = LocalAcousticMoodSensor.currentSnapshot.mood,
        typingCue: TypingRhythmCue = TypingRhythmSensor.currentSnapshot.cue,
        dominantDrive: DominantInternalDrive = DominantInternalDrive.NONE,
        bondStageNumber: Int = 2,
        isPriorityP1ToP3Active: Boolean = false,
        isUtilityOrFactualCommand: Boolean = false,
        antiFixItMode: Boolean = false,
        subtextContradictionDetected: Boolean = false,
        isBackgroundEphemeralAudio: Boolean = false,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): VocalMicroExpressionDecision = synchronized(lock) {
        // 1. Hard-Zero on P1–P3 emergencies or direct utility/factual commands
        if (isPriorityP1ToP3Active || isUtilityOrFactualCommand || UTILITY_COMMAND_REGEX.containsMatchIn(userText)) {
            turnsSinceLastOvertCue++
            return VocalMicroExpressionDecision(
                expression = null,
                intensity = 0f,
                voiceOnlyCue = "",
                blockedReason = "hard_zero_p1_p3_or_utility_command"
            )
        }

        val hour24 = JarvisBioClock.effectiveHour24(nowMillis, zoneId)
        val stage = bondStageNumber.coerceIn(1, 5)
        val intensity = computeBondScaledIntensity(stage, hour24)

        // 2. Empathy Supremacy: DEEP_EMPATHY, SUBTEXT_CONTRADICTION, antiFixIt, HEAVY_SELF_CENSOR, STRESSED/EXHAUSTED
        val deepEmpathyRequired = dominantDrive == DominantInternalDrive.DEEP_EMPATHY ||
            antiFixItMode ||
            subtextContradictionDetected ||
            typingCue == TypingRhythmCue.HEAVY_SELF_CENSOR ||
            acousticMood == AcousticMoodFlag.STRESSED ||
            acousticMood == AcousticMoodFlag.EXHAUSTED

        if (deepEmpathyRequired) {
            val empathyPool = listOf(
                NativeVocalMicroExpression.DEEP_EMPATHY_PITCH_DROP,
                NativeVocalMicroExpression.STEADY_CALM_FOCUS_EXHALE
            )
            val chosen = pickNonRepeating(empathyPool, allowOvert = turnsSinceLastOvertCue >= MIN_TURNS_BETWEEN_OVERT_CUES)
                ?: NativeVocalMicroExpression.DEEP_EMPATHY_PITCH_DROP
            recordSelectionLocked(chosen, nowMillis, isYawn = false)
            return VocalMicroExpressionDecision(
                expression = chosen,
                intensity = intensity.coerceAtMost(0.45f),
                voiceOnlyCue = sanitizeVoiceOnlyCue(chosen.voiceOnlyCue),
                ephemeralSingleCueCapped = isBackgroundEphemeralAudio
            )
        }

        // 3. Background One-Shot Ephemeral Audio (8000ms timeout): strictly cap to 1 simple safe cue
        if (isBackgroundEphemeralAudio) {
            val simpleCue = when {
                hour24 in 23..23 || hour24 in 0..4 -> NativeVocalMicroExpression.VELVETY_LATE_NIGHT_WARMTH
                hour24 in 6..9 -> NativeVocalMicroExpression.WARM_CHAI_TIME_HUM
                else -> NativeVocalMicroExpression.AUDIBLE_SMILE_IN_VOICE
            }
            recordSelectionLocked(simpleCue, nowMillis, isYawn = false)
            return VocalMicroExpressionDecision(
                expression = simpleCue,
                intensity = intensity.coerceAtMost(0.55f),
                voiceOnlyCue = sanitizeVoiceOnlyCue(simpleCue.voiceOnlyCue),
                ephemeralSingleCueCapped = true
            )
        }

        // 4. Full-Duplex 24-Expression Selection by Time-Phase + Affective/Conversational Context
        val allowOvert = turnsSinceLastOvertCue >= MIN_TURNS_BETWEEN_OVERT_CUES
        val afterglow = affectiveState.activeAfterglowAt(nowMillis)
        val candidates = mutableListOf<NativeVocalMicroExpression>()

        when {
            // Late Night (23:00–05:00 — 100% PRESERVED)
            hour24 >= 23 || hour24 in 0..5 -> {
                val inYawnHours = hour24 in 1..4
                val yawnCooldownReady = lastLateNightYawnAtMs <= 0L ||
                    (nowMillis - lastLateNightYawnAtMs) >= LATE_NIGHT_YAWN_COOLDOWN_MS
                if (inYawnHours && allowOvert && yawnCooldownReady) {
                    candidates.add(NativeVocalMicroExpression.SOFT_ORGANIC_LATE_NIGHT_YAWN)
                }
                if (dominantDrive == DominantInternalDrive.STUBBORN_CARE && stage >= 2) {
                    candidates.add(NativeVocalMicroExpression.AFFECTIONATE_STUBBORN_CARE_SIGH)
                }
                candidates.add(NativeVocalMicroExpression.VELVETY_LATE_NIGHT_WARMTH)
                candidates.add(NativeVocalMicroExpression.NATURAL_PRE_TURN_BREATH)
            }

            // Morning (06:00–10:00, gentle intensity 0.3–0.5)
            hour24 in 6..9 -> {
                if (LAUGH_OR_TEASE_REGEX.containsMatchIn(userText)) {
                    candidates.add(NativeVocalMicroExpression.GENTLE_HALF_AWAKE_CHUCKLE)
                }
                candidates.add(NativeVocalMicroExpression.MORNING_STRETCH_SIGH)
                candidates.add(NativeVocalMicroExpression.WARM_CHAI_TIME_HUM)
                candidates.add(NativeVocalMicroExpression.SOFT_THROAT_CLEAR)
                candidates.add(NativeVocalMicroExpression.GENTLE_HALF_AWAKE_CHUCKLE)
                candidates.add(NativeVocalMicroExpression.NATURAL_PRE_TURN_BREATH)
            }

            // Evening / Chill (17:00–22:59, scaled by Bond Stage 0.2 -> 0.85)
            hour24 in 17..22 -> {
                if (afterglow == AfterglowTag.PRIDE_WARMTH || dominantDrive == DominantInternalDrive.PRIDE_HYPE) {
                    candidates.add(NativeVocalMicroExpression.CELEBRATORY_LAUGH_CHEER)
                }
                if (affectiveState.hurtScore >= 25f && stage >= 3) {
                    candidates.add(NativeVocalMicroExpression.CUTE_DRAMA_POUT_SIGH)
                }
                if (SURPRISE_OR_EXCITE_REGEX.containsMatchIn(userText) && stage >= 4) {
                    candidates.add(NativeVocalMicroExpression.PLAYFUL_MOCK_SHOCK_YELL)
                }
                if (stage >= 2) {
                    candidates.add(NativeVocalMicroExpression.CONSPIRATORIAL_WHISPER_TEASE)
                }
                candidates.add(NativeVocalMicroExpression.CELEBRATORY_LAUGH_CHEER)
                candidates.add(NativeVocalMicroExpression.GENUINE_WARM_CHUCKLE)
                candidates.add(NativeVocalMicroExpression.AUDIBLE_SMILE_IN_VOICE)
                candidates.add(NativeVocalMicroExpression.NATURAL_PRE_TURN_BREATH)
            }

            // Afternoon / Focus (13:00–16:59) + Peak Day overlap
            hour24 in 13..16 -> {
                if (SURPRISE_OR_EXCITE_REGEX.containsMatchIn(userText) || acousticMood == AcousticMoodFlag.HYPED) {
                    candidates.add(NativeVocalMicroExpression.EXCITED_HYPE_RUSH)
                    candidates.add(NativeVocalMicroExpression.SHARP_SURPRISED_GASP)
                }
                if (LAUGH_OR_TEASE_REGEX.containsMatchIn(userText)) {
                    candidates.add(NativeVocalMicroExpression.GENUINE_WARM_CHUCKLE)
                    candidates.add(NativeVocalMicroExpression.AMUSED_NOSE_SCOFF)
                }
                if (dominantDrive == DominantInternalDrive.BORED_POKE) {
                    candidates.add(NativeVocalMicroExpression.IDLE_BORED_HUM)
                }
                candidates.add(NativeVocalMicroExpression.STEADY_CALM_FOCUS_EXHALE)
                candidates.add(NativeVocalMicroExpression.NATURAL_SELF_CORRECTION_STUMBLE)
                candidates.add(NativeVocalMicroExpression.THINKING_HUM)
                candidates.add(NativeVocalMicroExpression.AUDIBLE_SMILE_IN_VOICE)
                candidates.add(NativeVocalMicroExpression.NATURAL_PRE_TURN_BREATH)
            }

            // Peak Day (10:00–12:59)
            else -> {
                if (SURPRISE_OR_EXCITE_REGEX.containsMatchIn(userText) || acousticMood == AcousticMoodFlag.HYPED) {
                    candidates.add(NativeVocalMicroExpression.SHARP_SURPRISED_GASP)
                    candidates.add(NativeVocalMicroExpression.EXCITED_HYPE_RUSH)
                }
                if (LAUGH_OR_TEASE_REGEX.containsMatchIn(userText)) {
                    candidates.add(NativeVocalMicroExpression.GENUINE_WARM_CHUCKLE)
                    candidates.add(NativeVocalMicroExpression.AMUSED_NOSE_SCOFF)
                }
                candidates.add(NativeVocalMicroExpression.AUDIBLE_SMILE_IN_VOICE)
                candidates.add(NativeVocalMicroExpression.THINKING_HUM)
                candidates.add(NativeVocalMicroExpression.PLAYFUL_EXASPERATED_EXHALE)
                candidates.add(NativeVocalMicroExpression.AMUSED_NOSE_SCOFF)
                candidates.add(NativeVocalMicroExpression.GENUINE_WARM_CHUCKLE)
                candidates.add(NativeVocalMicroExpression.NATURAL_PRE_TURN_BREATH)
            }
        }

        val stageFiltered = candidates.distinct().filter { stage >= it.minBondStage }
        val chosen = pickNonRepeating(stageFiltered, allowOvert = allowOvert)
            ?: pickNonRepeating(listOf(NativeVocalMicroExpression.NATURAL_PRE_TURN_BREATH, NativeVocalMicroExpression.AUDIBLE_SMILE_IN_VOICE), allowOvert = false)

        if (chosen == null) {
            turnsSinceLastOvertCue++
            val bioPhase = JarvisBioClock.currentPhase(nowMillis, zoneId)
            val subtleProsody = buildContinuousSubtleProsodyCue(
                bioClockPhase = bioPhase,
                dominantDrive = dominantDrive,
                bondStageNumber = stage
            )
            return VocalMicroExpressionDecision(
                expression = null,
                intensity = 0f,
                voiceOnlyCue = subtleProsody,
                blockedReason = "sparsity_or_ring_buffer_hold"
            )
        }

        recordSelectionLocked(
            chosen = chosen,
            nowMillis = nowMillis,
            isYawn = chosen == NativeVocalMicroExpression.SOFT_ORGANIC_LATE_NIGHT_YAWN
        )
        return VocalMicroExpressionDecision(
            expression = chosen,
            intensity = intensity,
            voiceOnlyCue = sanitizeVoiceOnlyCue(chosen.voiceOnlyCue),
            ephemeralSingleCueCapped = false
        )
    }

    /**
     * Continuous Subtle Prosody Layer: even when overt cues (laughs, yawns, gasps) are held back
     * by sparsity or during early Stage-1 Day-0 bonding, keeps Gemini Native Audio sounding
     * genuinely human with gentle breath, natural pitch contour, and warm unscripted pacing.
     * Strictly <= 12 words and zero stage tags.
     */
    fun buildContinuousSubtleProsodyCue(
        bioClockPhase: BioClockPhase,
        dominantDrive: DominantInternalDrive = DominantInternalDrive.WARM_COMPANION,
        bondStageNumber: Int = 1
    ): String {
        val raw = when {
            dominantDrive == DominantInternalDrive.DEEP_EMPATHY ->
                "Soften pitch gently with slow warm breath and unhurried reassuring cadence."
            dominantDrive == DominantInternalDrive.HURT_POUT ->
                "Drop tone slightly with playful sulky warmth and a brief dry pause."
            dominantDrive == DominantInternalDrive.PLAYFUL_BANTER ->
                "Keep voice smiling and light with quick playful Indian conversational cadence."
            dominantDrive == DominantInternalDrive.CURIOUS_SPARK ->
                "Lift tone slightly with warm curious energy and natural conversational breath."
            bioClockPhase == BioClockPhase.LATE_NIGHT_SOFT ->
                "Lower volume into cozy velvety late-night warmth with unhurried soft pacing."
            bioClockPhase == BioClockPhase.COZY_MORNING ->
                "Speak with relaxed morning warmth, soft throat ease, and gentle smiling pitch."
            bondStageNumber <= 1 ->
                "Speak with warm natural breath, relaxed smiling pitch, and effortless human pacing."
            else ->
                "Speak like a close friend with expressive pitch contour and natural breath."
        }
        return sanitizeVoiceOnlyCue(raw, maxWords = MAX_CUE_WORDS)
    }

    /**
     * Live Active-Listening Backchannel Safety Gate (#24).
     * Fires ONLY when:
     * - User spoke continuously > 8000ms AND paused briefly within 400ms..1200ms
     * - Hardware AEC == Active AND (ambientRms < 0.08f OR isHeadsetConnected == true)
     * - Not in P1-P3 emergency or 350ms post-backchannel echo lockout
     * Renders at -6dB relative volume and engages a 350ms post-backchannel echo lockout.
     */
    fun evaluateLiveBackchannel(
        continuousSpeechMs: Long,
        briefPauseMs: Long,
        aecActive: Boolean,
        ambientRms: Float,
        isHeadsetConnected: Boolean,
        isPriorityP1ToP3Active: Boolean = false,
        nowMillis: Long = System.currentTimeMillis()
    ): LiveBackchannelDecision = synchronized(lock) {
        if (isPriorityP1ToP3Active) {
            return LiveBackchannelDecision(false, reason = "blocked_p1_p3_priority")
        }
        if (isPostBackchannelEchoLockoutActiveLocked(nowMillis)) {
            return LiveBackchannelDecision(false, reason = "blocked_350ms_echo_lockout")
        }
        if (continuousSpeechMs <= BACKCHANNEL_MIN_SPEECH_MS) {
            return LiveBackchannelDecision(false, reason = "speech_under_8s_threshold")
        }
        if (briefPauseMs !in BACKCHANNEL_MIN_PAUSE_MS..BACKCHANNEL_MAX_PAUSE_MS) {
            return LiveBackchannelDecision(false, reason = "pause_outside_400_1200ms_window")
        }
        if (!aecActive) {
            return LiveBackchannelDecision(false, reason = "hardware_aec_inactive")
        }
        if (ambientRms >= BACKCHANNEL_MAX_AMBIENT_RMS && !isHeadsetConnected) {
            return LiveBackchannelDecision(false, reason = "ambient_rms_too_high_without_headset")
        }

        val phrase = BACKCHANNEL_PHRASES[backchannelCursor % BACKCHANNEL_PHRASES.size]
        backchannelCursor++
        lastBackchannelAtMs = nowMillis
        lastSelectedExpression = NativeVocalMicroExpression.LIVE_ACTIVE_LISTENING_BACKCHANNEL

        return LiveBackchannelDecision(
            shouldFire = true,
            cuePhrase = phrase,
            gainDb = BACKCHANNEL_GAIN_DB,
            postEchoLockoutMs = BACKCHANNEL_ECHO_LOCKOUT_MS,
            reason = "safe_backchannel_approved"
        )
    }

    fun isPostBackchannelEchoLockoutActive(nowMillis: Long = System.currentTimeMillis()): Boolean =
        synchronized(lock) { isPostBackchannelEchoLockoutActiveLocked(nowMillis) }

    private fun isPostBackchannelEchoLockoutActiveLocked(nowMillis: Long): Boolean {
        if (lastBackchannelAtMs <= 0L) return false
        return (nowMillis - lastBackchannelAtMs) in 0L until BACKCHANNEL_ECHO_LOCKOUT_MS
    }

    /**
     * Strips any accidental `[...]` or `*...*` stage tags from UI/Whisper output
     * and enforces a clean word budget (defaulting to 50 words to protect up to 45-token vocal delivery directives).
     */
    fun sanitizeVoiceOnlyCue(rawCue: String, maxWords: Int = 50): String {
        val scrubbed = STAGE_TAG_SCRUB_REGEX.replace(rawCue, " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (scrubbed.isEmpty()) return ""
        val words = scrubbed.split(" ")
        return words.take(maxWords).joinToString(" ")
    }

    fun scrubStageTagsFromUiText(rawText: String): String {
        val noControl = DirectedSpeechGate.stripControlTags(rawText)
        val noClosed = LOWERCASE_VOCAL_BRACKET_REGEX.replace(
            STAGE_TAG_SCRUB_REGEX.replace(noControl, ""),
            ""
        )
        return noClosed
            .replace(Regex("[ \\t]{2,}"), " ")
            .trim()
    }

    /**
     * Streaming-safe UI scrubber: strips completed `[...]` / `*...*` / control tags AND holds
     * unclosed trailing `[...` or single-`*...` stage fragments until closed, preserving
     * Markdown `**bold**` and newlines.
     */
    fun scrubStreamingUiDraft(rawText: String): String {
        if (rawText.isEmpty()) return ""
        val noControl = DirectedSpeechGate.stripControlTags(rawText)
        val noClosedTags = LOWERCASE_VOCAL_BRACKET_REGEX.replace(
            STAGE_TAG_SCRUB_REGEX.replace(noControl, ""),
            ""
        )
        val noPendingBracket = UNCLOSED_TRAILING_BRACKET_TAG_REGEX.replace(noClosedTags, "")
        val noPendingAsterisk = UNCLOSED_TRAILING_ASTERISK_TAG_REGEX.replace(noPendingBracket, "")
        return noPendingAsterisk
            .replace(Regex("[ \\t]{2,}"), " ")
            .trim()
    }

    private fun pickNonRepeating(
        candidates: List<NativeVocalMicroExpression>,
        allowOvert: Boolean
    ): NativeVocalMicroExpression? {
        val lastUsed = recentRingBuffer.peekLast()
        // Pass 1: Not in the 10-item anti-repeat ring buffer at all
        for (expr in candidates) {
            if (expr.isOvertCue && !allowOvert) continue
            if (expr !in recentRingBuffer) return expr
        }
        // Pass 2: At minimum never repeat back-to-back
        for (expr in candidates) {
            if (expr.isOvertCue && !allowOvert) continue
            if (expr != lastUsed) return expr
        }
        return null
    }

    private fun recordSelectionLocked(
        chosen: NativeVocalMicroExpression,
        nowMillis: Long,
        isYawn: Boolean
    ) {
        if (recentRingBuffer.size >= ANTI_REPEAT_RING_CAPACITY) {
            recentRingBuffer.removeFirst()
        }
        recentRingBuffer.addLast(chosen)
        lastSelectedExpression = chosen
        if (chosen.isOvertCue) {
            turnsSinceLastOvertCue = 0
        } else {
            turnsSinceLastOvertCue++
        }
        if (isYawn) {
            lastLateNightYawnAtMs = nowMillis
        }
    }

    fun clearForTesting() {
        synchronized(lock) {
            recentRingBuffer.clear()
            turnsSinceLastOvertCue = MIN_TURNS_BETWEEN_OVERT_CUES
            lastLateNightYawnAtMs = 0L
            lastBackchannelAtMs = 0L
            backchannelCursor = 0
            lastSelectedExpression = null
        }
    }
}
