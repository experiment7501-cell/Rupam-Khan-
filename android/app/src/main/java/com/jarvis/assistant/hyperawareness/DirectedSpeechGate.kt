package com.jarvis.assistant.hyperawareness

import java.util.Locale

enum class DirectedSpeechClassification {
    DIRECTED_TO_JARVIS,
    HOLD_OR_SILENCE_CUE,
    WAKE_OR_RESUME_CUE,
    LIKELY_AMBIENT_HUMAN,
    AMBIGUOUS_NEEDS_LLM_TAG
}

enum class LlmSilentControlTag(val wireTag: String) {
    SPEAK("[SPEAK]"),
    SILENT_HUMAN_TALK("[SILENT_HUMAN_TALK]"),
    SILENT_HOLD("[SILENT_HOLD]"),
    WAIT_MORE("[WAIT_MORE]"),
    PROACTIVE_SPEAK("[PROACTIVE_SPEAK]"),
    PROACTIVE_WHISPER("[PROACTIVE_WHISPER]"),
    SKIP_PROACTIVE("[SKIP_PROACTIVE]")
}

data class Stage1GateResult(
    val classification: DirectedSpeechClassification,
    val reason: String,
    val shouldSuppressApiCall: Boolean,
    val shouldEnterAmbientGuard: Boolean = false
)

data class ParsedLlmSilentContract(
    val tag: LlmSilentControlTag,
    val cleanedText: String,
    val shouldSpeak: Boolean,
    val extendListenWindowMs: Long = 0L
)

/**
 * Two-Stage Directed-Speech vs. Ambient Human Gate (Part A).
 *
 * Stage 1 runs 100% locally (<1ms, zero API cost):
 * - Instant stop/hold cues across Hinglish, Hindi, Bengali/Benglish, and English.
 * - Explicit wake/resume cues.
 * - Kinship/contact-address heuristics + real-world shop/street/family phrasing + RMS baseline ratio +
 *   multi-voice / >4s continuous ambient chatter detection.
 *
 * Stage 2 parses and strips strict LLM silent-arbitration prefix tags (`[SPEAK]`, `[SILENT_HUMAN_TALK]`,
 * `[SILENT_HOLD]`, `[WAIT_MORE]`, `[PROACTIVE_SPEAK]`, `[PROACTIVE_WHISPER]`, `[SKIP_PROACTIVE]`)
 * so raw control tags NEVER leak into TTS audio or chat bubbles.
 */
object DirectedSpeechGate {

    const val WAIT_MORE_EXTENSION_MS = 2_500L
    const val AMBIENT_DURATION_GUARD_MS = 4_000L

    private val HOLD_SILENCE_REGEX = Regex(
        "(?:^|\\s|\\b)(chup\\s+ho\\s+ja|chup\\s+raho|chup\\s+karo|chup\\s+kar|chup\\s+koro|ek\\s+minute\\s+chup|thodi\\s+der\\s+shaa?nt\\s+raho|shaa?nt\\s+raho|shaa?nt\\s+ho\\s+ja|ektu\\s+chup\\s+koro|chup|ruk\\s+ja|ruko|ruk|shaa?nt|bas\\s+kar|ek\\s+second|ek\\s+minute|hold\\s+on|wait\\s+a\\s+sec|wait|stop\\s+talking|stop\\s+speaking|stop\\s+it|stop|be\\s+quiet\\s+for\\s+a\\s+bit|be\\s+quiet|quiet|shut\\s+up|mute|thamo|ekto\\s+dara|ektu\\s+dara|चुप\\s*हो\\s*जा|चुप\\s*रहो|चुप\\s*करो|चुप\\s*कर|चुप|रुक\\s*जा|रुको|शांत|बस\\s*कर|थामो|চুপ\\s*করো|একটু\\s*চুপ\\s*করো|চুপ|থামো|একটু\\s*দাঁড়া)(?=$|\\s|[,.!?।]|\\b)",
        RegexOption.IGNORE_CASE
    )

    private val UNAMBIGUOUS_HOLD_REGEX = Regex(
        "(?:^|\\s|\\b)(chup\\s+ho\\s+ja|chup\\s+raho|chup\\s+karo|chup\\s+kar|chup\\s+koro|ek\\s+minute\\s+chup|thodi\\s+der\\s+shaa?nt\\s+raho|shaa?nt\\s+raho|shaa?nt\\s+ho\\s+ja|ektu\\s+chup\\s+koro|chup|ruk\\s+ja|ruko|shaa?nt|bas\\s+kar|hold\\s+on|stop\\s+talking|stop\\s+speaking|be\\s+quiet\\s+for\\s+a\\s+bit|be\\s+quiet|quiet|shut\\s+up|thamo|चुप\\s*हो\\s*जा|चुप\\s*रहो|चुप\\s*करो|चुप\\s*कर|चुप|रुक\\s*जा|रुको|शांत|बस\\s*कर|थामो|চুপ\\s*করো|একটু\\s*চুপ\\s*করো|চুপ|থামো)(?=$|\\s|[,.!?।]|\\b)",
        RegexOption.IGNORE_CASE
    )

    private val ACTION_STOP_TARGET_REGEX = Regex(
        "(?:music|song|songs|alarm|alarms|timer|timers|track|playback|video|youtube|spotify|recording|stopwatch|macro|whatsapp|instagram|facebook|telegram|chrome|app|notifications|volume|sound|tv|pc|laptop)\\b",
        RegexOption.IGNORE_CASE
    )

    private val WAKE_RESUME_REGEX = Regex(
        "(?:^|\\s|\\b)(hey\\s+jarvis|oye\\s+jarvis|haan\\s+jarvis|han\\s+jarvis|sun\\s+jarvis|bol\\s+jarvis|jarvis|ab\\s+bol|continue|resume|chalu\\s+kar|जार्बिस|जार्विस|জারভিস)(?=$|\\s|[,.!?।]|\\b)",
        RegexOption.IGNORE_CASE
    )

    private val EXPLICIT_REMEMBER_REGEX = Regex(
        "(?:\\bjarvis\\b.*\\b(yaad\\s+rakhna|yaad\\s+rakh|remember|mone\\s+rakho|save\\s+this)\\b|\\b(yaad\\s+rakhna|remember\\s+that|mone\\s+rakho)\\b.*\\bjarvis\\b)",
        RegexOption.IGNORE_CASE
    )

    private val KINSHIP_ADDRESS_REGEX = Regex(
        "\\b(bhai|bhaiya|didi|mummy|mummi|maa|papa|baba|dost|dada|kaku|uncle|aunty|chacha|mama|boudi|didibhai|yaar)\\b",
        RegexOption.IGNORE_CASE
    )

    private val SOCIAL_SHOP_STREET_REGEX = Regex(
        "\\b(kitne\\s+ka\\s+hai|kitna\\s+hua|kaisa\\s+hai|kaise\\s+ho|aa\\s+raha\\s+hu|aa\\s+raha\\s+hoon|idhar\\s+aa|udhar\\s+ja|khana\\s+kha\\s+liya|koto\\s+dam|koto\\s+taka|aschi|asche|kemon\\s+acho|bhalo\\s+achi|darwaza\\s+khol|paani\\s+de|chai\\s+la|change\\s+de|bhaiya\\s+ek|dada\\s+ekta)\\b",
        RegexOption.IGNORE_CASE
    )

    private val ALL_CONTROL_TAGS_REGEX = Regex(
        "(\\[\\s*(SPEAK|SILENT_HUMAN_TALK|SILENT_HOLD|WAIT_MORE|PROACTIVE_SPEAK|PROACTIVE_WHISPER|SKIP_PROACTIVE|ROAST|BAKWAAS|DRAMA|VIBE|NUDGE|YELL|SLOW_SARCASM|WHISPER_TEASE|PAUSE_SHORT|PAUSE_DRAMATIC|EXCITED_FAST|GRUMPY_LOW|SOFT_CARE|SLEEPY_SOFT|SIGH|YAWN|HESITATE|SUBTEXT_CONTRADICTION_DETECTED|STATE_SHIFT\\s*:\\s*[A-Z0-9_\\s-]+)\\s*\\]|</?(untrusted_live_context|grounded_memories|recent_checkin_history|recent_unified_dialogue|immediate_prior_turn|eligible_promises_and_gags|emotional_memory_imprints|shared_slang|lore_and_story_arcs|daydream_spark|active_friendly_bet|mutual_growth_reflection|micro_ritual_cue|v45_hyper_realism_context)\\s*>)\\s*",
        RegexOption.IGNORE_CASE
    )

    private val STAGE_DIRECTION_ASTERISK_REGEX = Regex(
        "(?<!\\*)\\*(?!\\*)([a-zA-Z][a-zA-Z\\s'\\-]{1,34})\\*(?!\\*)"
    )

    private val STATE_SHIFT_CALM_REGEX = Regex(
        "\\[\\s*STATE_SHIFT\\s*:\\s*CALM_SUPPORTIVE\\s*\\]",
        RegexOption.IGNORE_CASE
    )

    private val SILENT_HOLD_TAG_ANYWHERE_REGEX = Regex("\\[\\s*SILENT_HOLD\\s*\\]", RegexOption.IGNORE_CASE)
    private val SILENT_HUMAN_TAG_ANYWHERE_REGEX = Regex("\\[\\s*SILENT_HUMAN_TALK\\s*\\]", RegexOption.IGNORE_CASE)
    private val SKIP_PROACTIVE_TAG_ANYWHERE_REGEX = Regex("\\[\\s*SKIP_PROACTIVE\\s*\\]", RegexOption.IGNORE_CASE)
    private val WAIT_MORE_TAG_ANYWHERE_REGEX = Regex("\\[\\s*WAIT_MORE\\s*\\]", RegexOption.IGNORE_CASE)
    private val SPOKEN_HOLD_ECHO_REGEX = Regex(
        "^(?:hold|hold\\s+on|static|silent\\s+hold|silent_hold|wait\\s+more|silent\\s+human\\s+talk|\\[?silent[\\s_\\]]*hold\\]?)$",
        RegexOption.IGNORE_CASE
    )

    fun isHoldOrSilenceCue(transcript: String): Boolean {
        val clean = transcript
            .replace(Regex("[,.!?।\"']+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (clean.isEmpty()) return false
        if (clean.length <= 72 && HOLD_SILENCE_REGEX.containsMatchIn(clean)) {
            if (UNAMBIGUOUS_HOLD_REGEX.containsMatchIn(clean)) {
                return true
            }
            // Standalone "stop" / "wait" triggers hold, whereas action commands like
            // "stop music", "stop timer", "stop alarm", or "wait for 5 minute timer" route normally.
            val lower = clean.lowercase(Locale.ROOT)
            if (ACTION_STOP_TARGET_REGEX.containsMatchIn(lower)) {
                return false
            }
            if (Regex("^(?:stop|mute)\\s+(?:the\\s+)?(?!talking\\b|speaking\\b|it\\b|now\\b|please\\b|yourself\\b|jarvis\\b)[a-z0-9]{2,}", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
                return false
            }
            return true
        }
        return false
    }

    /**
     * Strict verbal-mute command matcher for Wave 2 Zero-Talk Silent Mute across Hinglish,
     * Benglish/Bengali, and English (`"chup karo"`, `"ek minute chup"`, `"thodi der shaant raho"`,
     * `"ektu chup koro"`, `"be quiet for a bit"`, `"mute"`, etc.).
     */
    fun isExplicitSilentMuteCommand(transcript: String): Boolean {
        return isHoldOrSilenceCue(transcript)
    }

    fun isSpokenHoldNoiseOnly(raw: String): Boolean {
        val clean = stripControlTags(raw)
            .replace(Regex("[,.!?।\"'\\[\\]]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (clean.isEmpty()) return true
        return SPOKEN_HOLD_ECHO_REGEX.matches(clean)
    }

    fun isWakeOrResumeCue(transcript: String): Boolean {
        val clean = transcript.trim()
        if (clean.isEmpty()) return false
        return WAKE_RESUME_REGEX.containsMatchIn(clean)
    }

    fun isExplicitRememberCommand(transcript: String): Boolean {
        val clean = transcript.trim()
        if (clean.isEmpty()) return false
        return EXPLICIT_REMEMBER_REGEX.containsMatchIn(clean)
    }

    /**
     * Stage 1 local zero-cost filter distinguishing direct JARVIS commands from ambient human conversations.
     */
    fun evaluateStage1Local(
        transcript: String,
        inputRms: Float = 0.5f,
        userBaselineRms: Float = 0.5f,
        savedContactFirstNames: Set<String> = emptySet(),
        ambientSpeechDurationMs: Long = 0L,
        multiVoiceOverlapDetected: Boolean = false
    ): Stage1GateResult {
        val clean = transcript.trim()
        if (clean.isEmpty()) {
            return Stage1GateResult(
                classification = DirectedSpeechClassification.LIKELY_AMBIENT_HUMAN,
                reason = "empty_transcript",
                shouldSuppressApiCall = true
            )
        }

        // 1. Instant <100ms Hold / Silence cue takes top priority (unless preceded by explicit resume "Jarvis ab bol")
        val hasWake = isWakeOrResumeCue(clean)
        if (isHoldOrSilenceCue(clean) && !clean.lowercase(Locale.ROOT).contains("ab bol") &&
            !clean.lowercase(Locale.ROOT).contains("resume") && !clean.lowercase(Locale.ROOT).contains("continue")
        ) {
            return Stage1GateResult(
                classification = DirectedSpeechClassification.HOLD_OR_SILENCE_CUE,
                reason = "instant_stop_or_hold_keyword",
                shouldSuppressApiCall = true
            )
        }

        // 2. Explicit wake / direct JARVIS address always overrides ambient guard
        if (hasWake) {
            return Stage1GateResult(
                classification = DirectedSpeechClassification.WAKE_OR_RESUME_CUE,
                reason = "explicit_jarvis_wake_cue",
                shouldSuppressApiCall = false
            )
        }

        // 3. Multi-voice overlap or >4s continuous room chatter without mentioning "Jarvis"
        if (multiVoiceOverlapDetected || ambientSpeechDurationMs >= AMBIENT_DURATION_GUARD_MS) {
            return Stage1GateResult(
                classification = DirectedSpeechClassification.LIKELY_AMBIENT_HUMAN,
                reason = if (multiVoiceOverlapDetected) "multi_voice_overlap_without_wake" else "sustained_ambient_speech_over_4s",
                shouldSuppressApiCall = true,
                shouldEnterAmbientGuard = true
            )
        }

        // 4. Distant/low RMS compared to user near-field baseline (another person speaking in room)
        if (userBaselineRms >= 0.15f && inputRms > 0f && inputRms < userBaselineRms * 0.42f) {
            return Stage1GateResult(
                classification = DirectedSpeechClassification.LIKELY_AMBIENT_HUMAN,
                reason = "distant_low_rms_vs_user_baseline",
                shouldSuppressApiCall = true,
                shouldEnterAmbientGuard = true
            )
        }

        val lower = clean.lowercase(Locale.ROOT)

        // 5. Real-world social / shop / family phrasing
        if (SOCIAL_SHOP_STREET_REGEX.containsMatchIn(lower)) {
            return Stage1GateResult(
                classification = DirectedSpeechClassification.LIKELY_AMBIENT_HUMAN,
                reason = "real_world_social_or_shop_phrase",
                shouldSuppressApiCall = true,
                shouldEnterAmbientGuard = true
            )
        }

        // 6. Addressing another human via kinship term or saved contact name without a JARVIS action verb
        val hasAssistantActionVerb = Regex(
            "\\b(call|message|text|whatsapp|remind|reminder|open|play|search|weather|time|battery|alarm|set|check|send|update|briefing|kya\\s+miss)\\b",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(lower)

        if (!hasAssistantActionVerb && KINSHIP_ADDRESS_REGEX.containsMatchIn(lower)) {
            return Stage1GateResult(
                classification = DirectedSpeechClassification.LIKELY_AMBIENT_HUMAN,
                reason = "kinship_human_address",
                shouldSuppressApiCall = true,
                shouldEnterAmbientGuard = true
            )
        }

        if (!hasAssistantActionVerb && savedContactFirstNames.isNotEmpty()) {
            val tokens = lower.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }
            val matchedContact = tokens.firstOrNull { tok -> tok in savedContactFirstNames }
            if (matchedContact != null) {
                return Stage1GateResult(
                    classification = DirectedSpeechClassification.LIKELY_AMBIENT_HUMAN,
                    reason = "saved_contact_addressed:$matchedContact",
                    shouldSuppressApiCall = true,
                    shouldEnterAmbientGuard = true
                )
            }
        }

        // 7. Clear assistant action verbs -> directed directly to JARVIS
        if (hasAssistantActionVerb) {
            return Stage1GateResult(
                classification = DirectedSpeechClassification.DIRECTED_TO_JARVIS,
                reason = "direct_assistant_command_verb",
                shouldSuppressApiCall = false
            )
        }

        return Stage1GateResult(
            classification = DirectedSpeechClassification.AMBIGUOUS_NEEDS_LLM_TAG,
            reason = "ambiguous_active_dialogue_turn",
            shouldSuppressApiCall = false
        )
    }

    /**
     * Stage 2 LLM Silent-Arbitration Contract parser & hard regex scrubber.
     * Guarantees NO bracket control tags ever reach TTS or Compose chat bubbles,
     * and drops the ENTIRE utterance if [SILENT_HOLD], [SILENT_HUMAN_TALK], or [SKIP_PROACTIVE]
     * appears anywhere in the response.
     */
    fun parseAndStripLlmResponse(rawResponse: String): ParsedLlmSilentContract {
        val trimmed = rawResponse.trim()
        val upper = trimmed.uppercase(Locale.ROOT)
        val detectedTag = when {
            upper.startsWith(LlmSilentControlTag.SILENT_HOLD.wireTag) ||
                SILENT_HOLD_TAG_ANYWHERE_REGEX.containsMatchIn(trimmed) -> LlmSilentControlTag.SILENT_HOLD
            upper.startsWith(LlmSilentControlTag.SILENT_HUMAN_TALK.wireTag) ||
                SILENT_HUMAN_TAG_ANYWHERE_REGEX.containsMatchIn(trimmed) -> LlmSilentControlTag.SILENT_HUMAN_TALK
            upper.startsWith(LlmSilentControlTag.SKIP_PROACTIVE.wireTag) ||
                SKIP_PROACTIVE_TAG_ANYWHERE_REGEX.containsMatchIn(trimmed) -> LlmSilentControlTag.SKIP_PROACTIVE
            upper.startsWith(LlmSilentControlTag.WAIT_MORE.wireTag) ||
                WAIT_MORE_TAG_ANYWHERE_REGEX.containsMatchIn(trimmed) -> LlmSilentControlTag.WAIT_MORE
            upper.startsWith(LlmSilentControlTag.PROACTIVE_WHISPER.wireTag) -> LlmSilentControlTag.PROACTIVE_WHISPER
            upper.startsWith(LlmSilentControlTag.PROACTIVE_SPEAK.wireTag) -> LlmSilentControlTag.PROACTIVE_SPEAK
            else -> LlmSilentControlTag.SPEAK
        }

        val cleaned = stripControlTags(trimmed)
        return when (detectedTag) {
            LlmSilentControlTag.SILENT_HOLD,
            LlmSilentControlTag.SILENT_HUMAN_TALK,
            LlmSilentControlTag.SKIP_PROACTIVE -> ParsedLlmSilentContract(
                tag = detectedTag,
                cleanedText = "",
                shouldSpeak = false
            )
            LlmSilentControlTag.WAIT_MORE -> ParsedLlmSilentContract(
                tag = detectedTag,
                cleanedText = "",
                shouldSpeak = false,
                extendListenWindowMs = WAIT_MORE_EXTENSION_MS
            )
            LlmSilentControlTag.PROACTIVE_WHISPER -> ParsedLlmSilentContract(
                tag = detectedTag,
                cleanedText = cleaned,
                shouldSpeak = false
            )
            LlmSilentControlTag.SPEAK,
            LlmSilentControlTag.PROACTIVE_SPEAK -> ParsedLlmSilentContract(
                tag = detectedTag,
                cleanedText = cleaned,
                shouldSpeak = cleaned.isNotBlank()
            )
        }
    }

    /** Hard regex scrubber removing any stray bracket control, V2.5/V3 prosody, state-shift, or *stage* tags anywhere in the string. */
    fun stripControlTags(raw: String): String {
        return raw
            .replace(ALL_CONTROL_TAGS_REGEX, "")
            .replace(STAGE_DIRECTION_ASTERISK_REGEX, "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
    }

    /** Detects silent mid-session empathy shift tag `[STATE_SHIFT: CALM_SUPPORTIVE]`. */
    fun detectCalmSupportiveStateShift(raw: String): Boolean {
        return STATE_SHIFT_CALM_REGEX.containsMatchIn(raw)
    }

    /** System prompt addendum teaching Gemini Live / Chat the strict machine-prefix silent contract. */
    fun buildSilentArbitrationPromptContract(): String = buildString {
        appendLine("[LIVE_VOICE_HYPER_AWARENESS_CONTRACT]")
        appendLine("Prefix EVERY live voice response with EXACTLY ONE machine tag:")
        appendLine("- [SPEAK] when the user is clearly addressing JARVIS directly.")
        appendLine("- [SILENT_HUMAN_TALK] when the user is speaking to another human nearby or thinking aloud.")
        appendLine("- [SILENT_HOLD] when the user asks JARVIS to wait, pause, or stay quiet.")
        appendLine("- [WAIT_MORE] when the user is mid-sentence or pausing to think (e.g. 'umm...', 'ek second...').")
        appendLine("When outputting [SILENT_HUMAN_TALK], [SILENT_HOLD], or [WAIT_MORE], output ONLY the tag and NOTHING else. NEVER pronounce any tag name, 'hold', 'static', or status words out loud.")
        append("[/LIVE_VOICE_HYPER_AWARENESS_CONTRACT]")
    }
}
