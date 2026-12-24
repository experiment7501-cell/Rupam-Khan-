package com.jarvis.assistant.voice

import androidx.annotation.Keep

/**
 * Result of sanitizing a raw Gemini Live transcript chunk (input or output).
 * Extracts internal emotion tags (never shown or spoken) and strips control tokens,
 * XML pseudo-tags, stage directions, and foreign-script background noise.
 */
@Keep
data class SanitizedTranscriptResult(
    val cleanText: String,
    val tokensStrippedCount: Int = 0,
    val extractedUserEmotion: String? = null,
    val extractedModelEmotion: String? = null,
    val droppedAsControlOnly: Boolean = false,
    val droppedAsForeignNoise: Boolean = false,
    val poisonedControlSignalDetected: Boolean = false
)

/**
 * Companion sanitizer alongside [LiveCaptionSanitizer] (kept intact for existing barge-in tests).
 *
 * Wave 4.5 responsibilities:
 * - Strip `<ctrl\d+>` (e.g. `<ctrl46>`, `<ctrl95>`), XML pseudo-tags, `*(...)*`, `*...*`,
 *   and bracketed stage directions (`[YELL]`, `[SIGH]`, `[DRAMA]`, `[emotion_user=...]`, etc.).
 * - Extract internal `emotion_user` / `emotion_model` signals safely without exposing raw tags.
 * - Drop pure foreign-script noise hallucinations (Arabic, Thai, Malayalam, Cyrillic, CJK, etc.)
 *   while preserving Latin (including accented Latin like "café"), Devanagari, Bengali, digits,
 *   and punctuation.
 * - Provide a 4-step Memory Hygiene Gate for durable memory writes & legacy row filtering.
 * - Provide atomic turn-bubble coalescing so fragmented partials render smoothly.
 */
object LiveTranscriptSanitizer {

    private val CTRL_TOKEN_REGEX = Regex("<\\s*ctrl\\d+\\s*>", RegexOption.IGNORE_CASE)
    private val EMOTION_TAG_REGEX = Regex(
        "(?:<|\\[)?\\s*(emotion_user|emotion_model)\\s*[:=]\\s*([a-zA-Z0-9_-]{2,28})\\s*(?:>|\\])?",
        RegexOption.IGNORE_CASE
    )
    private val XML_PSEUDO_TAG_REGEX = Regex(
        "</?\\s*(?:thought|thinking|reasoning|ctrl|emotion|internal|state_shift|system|tool|speaker|voice|prosody|sfx|audio|cue|stage|noise|silence)[^>]*>",
        RegexOption.IGNORE_CASE
    )
    private val PAREN_STAGE_DIR_REGEX = Regex(
        "\\*\\([^)]{1,80}\\)\\*|\\*\\s*(?:sighs?|yawns?|laughs?|chuckles?|whispers?|pauses?|clears? throat|giggles?|breathes?|smiles?|groans?|snickers?|nods?|gasps?|softly|warmly)\\s*\\*",
        RegexOption.IGNORE_CASE
    )
    private val BRACKET_MARKUP_REGEX = Regex(
        "\\[\\s*(?:YELL|DRAMA|SLOW_SARCASM|WHISPER_TEASE|EXCITED_FAST|GRUMPY_LOW|SOFT_CARE|SLEEPY_SOFT|SIGH|YAWN|HESITATE|PAUSE_SHORT|PAUSE_DRAMATIC|STATE_SHIFT[^\\]]*|PROACTIVE_SPEAK|SPEAK|SILENT_HOLD|SILENT_HUMAN_TALK|WAIT_MORE|LAUGH(?:TER)?|CHUCKLE|GIGGLE|WHISPER|BREATH|NOISE|INAUDIBLE|MUSIC|APPLAUSE|CHEERING|COUGH|STATIC|SILENCE|BLANK_AUDIO|EMOTION[^\\]]*|CTRL\\d+)\\s*\\]|" +
            "\\(\\s*(?:music|applause|laughter|laughing|cheering|clapping|sighs?|yawns?|cough(?:ing)?|breath(?:ing)?|silence|noise|inaudible|background\\s+noise|static|blank\\s+audio|whispering|snort(?:ing)?|gasp(?:ing)?|groan(?:ing)?)\\s*\\)|" +
            "[♪♫♬♩]+",
        RegexOption.IGNORE_CASE
    )
    private val MULTI_SPACE_REGEX = Regex("[ \\t]{2,}")
    private val NBSP_REGEX = Regex("[\\u00A0\\u2007\\u202F]")

    // Universal full-phrase ASR subtitle/credit hallucinations (NEVER matches standalone "Thank you")
    private val PHANTOM_CAPTION_FULL_REGEX = Regex(
        "^(?:please\\s+)?(?:" +
            "thank(?:s|\\s+you)\\s+(?:very\\s+much\\s+)?for\\s+(?:watching|listening|viewing|subscribing|joining)(?:\\s+(?:this\\s+)?video)?|" +
            "(?:please\\s+)?(?:like\\s+(?:and|&)\\s+)?subscribe(?:\\s+(?:to|now|to\\s+(?:the|my|our)\\s+channel))?|" +
            "subtitles?\\s+by\\s+.{2,60}|" +
            "captions?\\s+by\\s+.{2,60}|" +
            "translated\\s+by\\s+.{2,60}|" +
            "transcribed\\s+by\\s+.{2,60}|" +
            "(?:www\\.)?amara\\.org|" +
            "(?:www\\.)?mooji\\.org|" +
            "sous-?titres\\s+(?:r[eé]alis[eé]s\\s+)?par\\s+.{2,60}|" +
            "merci\\s+d['’]avoir\\s+regard[eé]|" +
            "untertitel\\s+(?:der|von)\\s+.{2,60}|" +
            "vielen\\s+dank\\s+f[uü]rs\\s+zuschauen|" +
            "subt[ií]tulos\\s+(?:realizados\\s+)?por\\s+.{2,60}|" +
            "gracias\\s+por\\s+ver(?:\\s+el\\s+video)?|" +
            "legendas?\\s+por\\s+.{2,60}|" +
            "obrigado\\s+por\\s+assistir|" +
            "terima\\s+kasih\\s+(?:sudah|telah)\\s+menonton|" +
            "cảm\\s+ơn\\s+bạn\\s+đã\\s+xem|" +
            "hãy\\s+đăng\\s+ký\\s+kênh|" +
            "субтитры\\s+(?:создал|добавил|сделал).{0,40}|" +
            "спасибо\\s+за\\s+просмотр|" +
            "ご視聴ありがとう(?:ございます|ございました)?|" +
            "시청해\\s*주셔서\\s*감사합니다|" +
            "구독과\\s*좋아요|" +
            "谢谢观看|謝謝觀看|請訂閱" +
            ")[\\s.!?,।…]*$",
        RegexOption.IGNORE_CASE
    )
    private val PHANTOM_CAPTION_INLINE_CREDIT_REGEX = Regex(
        "\\b(?:subtitles?\\s+by\\s+amara\\.org|amara\\.org\\s+community|www\\.mooji\\.org)\\b",
        RegexOption.IGNORE_CASE
    )
    // Finalized-only isolated single-token phantom noise (NEVER applied to streaming chunks)
    private val FINALIZED_SINGLE_TOKEN_NOISE_REGEX = Regex(
        "^(?:uh+|um+|er+|err+|ah+|eh+|oh+|hm+|hmm+|mm+|mhm+|shh+|tsk+|music|applause|laughter|silence|inaudible|noise|static|blank|subtitle|subtitles|caption|captions|subscribe|unsubscribe)[\\s.!?,।…]*$",
        RegexOption.IGNORE_CASE
    )

    // Memory Hygiene Gate: reject raw control tags, stage noise, echo loops, or foreign noise.
    private val MEMORY_POISON_REGEX = Regex(
        "(?:<\\s*ctrl\\d+\\s*>|emotion_(?:user|model)|\\*\\([^)]{1,60}\\)\\*|\\[(?:YELL|DRAMA|SIGH|YAWN|SILENT_HOLD|STATE_SHIFT|BLANK_AUDIO)\\]|<noise>|\\[inaudible\\])",
        RegexOption.IGNORE_CASE
    )
    private val LOW_SIGNAL_FILLER_REGEX = Regex(
        "^(?:hm+|uh+|um+|oh+|ah+|ha+|haan|ok(?:ay)?|yes|no|ji|hmm|hey|hi|hello|bye|\\.\\.\\.|[\\p{P}\\s]+)$",
        RegexOption.IGNORE_CASE
    )

    private val ALLOWED_UNICODE_SCRIPTS: Set<Character.UnicodeScript> = setOf(
        Character.UnicodeScript.LATIN,
        Character.UnicodeScript.DEVANAGARI,
        Character.UnicodeScript.BENGALI,
        Character.UnicodeScript.COMMON,
        Character.UnicodeScript.INHERITED
    )

    fun isAllowedScriptCodePoint(cp: Int): Boolean {
        if (Character.isWhitespace(cp) || Character.isDigit(cp)) return true
        // ASCII printable punctuation & letters
        if (cp in 0x20..0x7E) return true
        // Explicit joiners (ZWNJ/ZWJ for Bengali/Devanagari conjuncts), curly quotes, °C, ₹
        if (cp == 0x200C || cp == 0x200D || cp == 0x00B0 || cp == 0x20B9) return true
        // Explicitly reject Vietnamese Latin Extended Additional (U+1E00..U+1EFF)
        if (cp in 0x1E00..0x1EFF) return false
        val script = Character.UnicodeScript.of(cp)
        return script in ALLOWED_UNICODE_SCRIPTS
    }

    fun isAllowedScriptChar(ch: Char): Boolean = isAllowedScriptCodePoint(ch.code)

    /**
     * Returns true ONLY if the string contains real script letters and ALL (or >= 75%)
     * of its alphabetic code points belong to disallowed noise scripts (Arabic, Thai, Malayalam,
     * Cyrillic, Hangul, CJK, Greek, Hebrew, Vietnamese U+1E00..U+1EFF, etc.).
     * Accented Latin ("café"), Hinglish, Hindi, Bengali (with ZWNJ/ZWJ), emojis, `₹`, and `°C` pass cleanly.
     */
    fun isForeignNoiseOnly(raw: String): Boolean {
        val trimmed = raw.replace(NBSP_REGEX, " ").trim()
        if (trimmed.isEmpty()) return false
        var letterCount = 0
        var disallowedLetterCount = 0
        var vietnameseExtCount = 0
        var idx = 0
        while (idx < trimmed.length) {
            val cp = trimmed.codePointAt(idx)
            idx += Character.charCount(cp)
            if (Character.isLetter(cp)) {
                letterCount++
                if (cp in 0x1E00..0x1EFF) {
                    vietnameseExtCount++
                    disallowedLetterCount++
                } else if (!isAllowedScriptCodePoint(cp)) {
                    disallowedLetterCount++
                }
            }
        }
        if (letterCount == 0) return false
        if (disallowedLetterCount == letterCount ||
            (disallowedLetterCount.toFloat() / letterCount.toFloat()) >= 0.75f
        ) {
            return true
        }
        // Vietnamese Latin Extended Additional chars inside short ASR noise hallucinations
        if (trimmed.length <= 40 && vietnameseExtCount >= 1) {
            return true
        }
        // Catch tiny ASR echo hallucinations containing non-target European diacritics
        // (Nordic/German/Turkish: ä/ö/ü/ø/å/ğ/ş/ı/ß/æ/œ) or known echo words while keeping "café" & Indic/English intact.
        if (trimmed.length <= 24 &&
            (TURKISH_EXCLUSIVE_CHARS_REGEX.containsMatchIn(trimmed) ||
                EUROPEAN_NOISE_DIACRITICS_REGEX.containsMatchIn(trimmed) ||
                TURKISH_ECHO_WORDS_REGEX.containsMatchIn(trimmed))
        ) {
            return true
        }
        return false
    }

    /** True when the entire utterance (after tag stripping) is a known ASR subtitle/credit hallucination. */
    fun isPhantomCaptionHallucination(raw: String): Boolean {
        val cleaned = raw.replace(NBSP_REGEX, " ").replace(MULTI_SPACE_REGEX, " ").trim()
        if (cleaned.isEmpty()) return false
        return PHANTOM_CAPTION_FULL_REGEX.matches(cleaned)
    }

    private val TURKISH_EXCLUSIVE_CHARS_REGEX = Regex("[ğşıĞŞİ]")
    private val EUROPEAN_NOISE_DIACRITICS_REGEX = Regex("[äöüøåßæœÄÖÜØÅÆŒ]")
    private val TURKISH_ECHO_WORDS_REGEX = Regex(
        "\\b(?:sekt[oö]r\\w*|te[sş]ekk[uü]r\\w*|g[oö]r[uü][sş][uü]r[uü]z|merhaba|l[uü]tfen)\\b",
        RegexOption.IGNORE_CASE
    )

    fun sanitize(raw: String, isUserInput: Boolean = false): SanitizedTranscriptResult {
        return sanitizeInternal(raw = raw, isUserInput = isUserInput, preserveChunkEdges = false)
    }

    /**
     * Streaming-safe variant of [sanitize] for live WebSocket delta chunks (`inputTranscription`,
     * `outputTranscription`, `textPart`). Strips `<ctrl*>`, emotion tags, pseudo-XML, audio tags,
     * phantom-caption credits, and foreign-script noise while preserving real boundary spaces on
     * surviving text so adjacent words do not glue together (`"Maintoh"` -> `"Main toh"`).
     */
    fun sanitizeStreamingChunk(raw: String, isUserInput: Boolean = false): SanitizedTranscriptResult {
        return sanitizeInternal(raw = raw, isUserInput = isUserInput, preserveChunkEdges = true)
    }

    private fun stripDisallowedCodePoints(input: String): Pair<String, Int> {
        val sb = StringBuilder(input.length)
        var dropped = 0
        var idx = 0
        while (idx < input.length) {
            val cp = input.codePointAt(idx)
            val count = Character.charCount(cp)
            if (isAllowedScriptCodePoint(cp)) {
                sb.appendCodePoint(cp)
            } else {
                dropped++
            }
            idx += count
        }
        return sb.toString() to dropped
    }

    private fun sanitizeInternal(
        raw: String,
        isUserInput: Boolean,
        preserveChunkEdges: Boolean
    ): SanitizedTranscriptResult {
        if (raw.isEmpty()) {
            return SanitizedTranscriptResult(cleanText = "", droppedAsControlOnly = true)
        }
        val normalizedRaw = raw.replace(NBSP_REGEX, " ")
        val origLeadWs = normalizedRaw.first().isWhitespace()
        val origTrailWs = normalizedRaw.last().isWhitespace()

        var working = normalizedRaw
        var strippedCount = 0
        var userEmotion: String? = null
        var modelEmotion: String? = null
        var poisoned = false

        // 1. Detect & strip <ctrl\d+> tokens
        val ctrlMatches = CTRL_TOKEN_REGEX.findAll(working).count()
        if (ctrlMatches > 0) {
            strippedCount += ctrlMatches
            poisoned = true
            working = CTRL_TOKEN_REGEX.replace(working, " ")
        }

        // 2. Extract & strip emotion_user / emotion_model metadata tags
        working = EMOTION_TAG_REGEX.replace(working) { m ->
            val key = m.groupValues[1].lowercase()
            val value = m.groupValues[2].lowercase()
            if (key == "emotion_user") userEmotion = value else modelEmotion = value
            strippedCount++
            " "
        }

        // 3. Strip XML pseudo-tags
        val xmlMatches = XML_PSEUDO_TAG_REGEX.findAll(working).count()
        if (xmlMatches > 0) {
            strippedCount += xmlMatches
            working = XML_PSEUDO_TAG_REGEX.replace(working, " ")
        }

        // 4. Strip asterisk stage directions *(sighs)* / *laughs*
        val parenMatches = PAREN_STAGE_DIR_REGEX.findAll(working).count()
        if (parenMatches > 0) {
            strippedCount += parenMatches
            working = PAREN_STAGE_DIR_REGEX.replace(working, " ")
        }

        // 5. Strip bracketed/parenthesized/symbol audio tags ([Music], (applause), ♪, ♫)
        val bracketMatches = BRACKET_MARKUP_REGEX.findAll(working).count()
        if (bracketMatches > 0) {
            strippedCount += bracketMatches
            working = BRACKET_MARKUP_REGEX.replace(working, " ")
        }

        // 5b. Strip inline credit hallucinations (amara.org / mooji.org) in BOTH streaming & final
        val creditMatches = PHANTOM_CAPTION_INLINE_CREDIT_REGEX.findAll(working).count()
        if (creditMatches > 0) {
            strippedCount += creditMatches
            working = PHANTOM_CAPTION_INLINE_CREDIT_REGEX.replace(working, " ")
        }

        // 6. Delegate acoustic tag stripping to LiveCaptionSanitizer
        if (preserveChunkEdges) {
            val edgeClean = LiveCaptionSanitizer.sanitizeStreamingChunkPreservingEdges(working)
            if (edgeClean.trim().length < working.trim().length) {
                strippedCount++
            }
            if (edgeClean.isEmpty()) {
                working = ""
            } else if (edgeClean.isBlank()) {
                working = if (strippedCount > 0) "" else " "
            } else {
                val body = edgeClean.trim()
                working = buildString(body.length + 2) {
                    if (origLeadWs && body[0] !in listOf('.', ',', '!', '?', ';', ':', ')', ']', '।')) {
                        append(' ')
                    }
                    append(body)
                    if (origTrailWs) {
                        append(' ')
                    }
                }
            }
        } else {
            val legacySanitized = LiveCaptionSanitizer.sanitizeCaptionChunk(working)
            if (legacySanitized != working.trim() && legacySanitized.length < working.trim().length) {
                strippedCount++
            }
            working = legacySanitized
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
        }

        if (working.isEmpty()) {
            return SanitizedTranscriptResult(
                cleanText = "",
                tokensStrippedCount = strippedCount,
                extractedUserEmotion = userEmotion,
                extractedModelEmotion = modelEmotion,
                droppedAsControlOnly = strippedCount > 0,
                poisonedControlSignalDetected = poisoned
            )
        }
        if (preserveChunkEdges && working.isBlank()) {
            return SanitizedTranscriptResult(
                cleanText = working,
                tokensStrippedCount = strippedCount,
                extractedUserEmotion = userEmotion,
                extractedModelEmotion = modelEmotion,
                droppedAsControlOnly = false,
                poisonedControlSignalDetected = poisoned
            )
        }

        // 7. Filter pure foreign-script noise (BOTH streaming chunks & finalized utterances)
        if (isForeignNoiseOnly(working)) {
            return SanitizedTranscriptResult(
                cleanText = "",
                tokensStrippedCount = strippedCount + 1,
                extractedUserEmotion = userEmotion,
                extractedModelEmotion = modelEmotion,
                droppedAsForeignNoise = true,
                poisonedControlSignalDetected = poisoned
            )
        }

        // 8. Universal full-phrase ASR phantom-caption rejection (BOTH streaming & finalized)
        if (isUserInput &&
            !SpeechConfidenceFilter.isUrgentStopOrControlCommand(working) &&
            !SpeechConfidenceFilter.isAffirmativeConfirmationUtterance(working) &&
            !SpeechConfidenceFilter.isNegativeCancelUtterance(working) &&
            (isPhantomCaptionHallucination(working) ||
                SpeechConfidenceFilter.isLikelyBackgroundMusicHallucination(working))
        ) {
            return SanitizedTranscriptResult(
                cleanText = "",
                tokensStrippedCount = strippedCount + 1,
                extractedUserEmotion = userEmotion,
                extractedModelEmotion = modelEmotion,
                droppedAsControlOnly = true,
                poisonedControlSignalDetected = poisoned
            )
        }

        // 8b. Finalized-only isolated single-token noise guard (NEVER drops streaming chunks like "Ja")
        if (isUserInput && !preserveChunkEdges &&
            !SpeechConfidenceFilter.isUrgentStopOrControlCommand(working) &&
            !SpeechConfidenceFilter.isAffirmativeConfirmationUtterance(working) &&
            !SpeechConfidenceFilter.isNegativeCancelUtterance(working) &&
            FINALIZED_SINGLE_TOKEN_NOISE_REGEX.matches(working.trim())
        ) {
            return SanitizedTranscriptResult(
                cleanText = "",
                tokensStrippedCount = strippedCount + 1,
                extractedUserEmotion = userEmotion,
                extractedModelEmotion = modelEmotion,
                droppedAsControlOnly = true,
                poisonedControlSignalDetected = poisoned
            )
        }

        // 9. Drop isolated disallowed Unicode code points (safe for surrogate pairs, emojis, ZWNJ/ZWJ)
        val (filteredRaw, droppedCps) = stripDisallowedCodePoints(working)
        if (droppedCps > 0) {
            strippedCount += droppedCps
            val filtered = filteredRaw.replace(MULTI_SPACE_REGEX, " ")
            working = if (preserveChunkEdges) {
                val body = filtered.trim()
                if (body.isEmpty()) "" else buildString(body.length + 2) {
                    if (origLeadWs && body[0] !in listOf('.', ',', '!', '?', ';', ':', ')', ']', '।')) {
                        append(' ')
                    }
                    append(body)
                    if (origTrailWs) append(' ')
                }
            } else {
                filtered.trim()
            }
        }

        return SanitizedTranscriptResult(
            cleanText = working,
            tokensStrippedCount = strippedCount,
            extractedUserEmotion = userEmotion,
            extractedModelEmotion = modelEmotion,
            droppedAsControlOnly = working.isEmpty() && strippedCount > 0,
            poisonedControlSignalDetected = poisoned
        )
    }

    /**
     * 4-step Memory Hygiene Gate for durable memory writes and legacy row filtering:
     * 1. Strip control tokens/stage directions & reject poisoned tokens.
     * 2. Reject pure foreign-script hallucinations.
     * 3. Reject ultra-short / low-signal filler ("hmm", "ok", "haan").
     * 4. Reject exact self-echo duplication when [recentOppositeTurn] is provided.
     */
    fun isMemoryWorthyText(
        raw: String,
        recentOppositeTurn: String = "",
        minCleanLength: Int = 4
    ): Boolean {
        if (raw.isBlank()) return false
        if (MEMORY_POISON_REGEX.containsMatchIn(raw)) return false
        if (isForeignNoiseOnly(raw)) return false
        val cleaned = sanitize(raw, isUserInput = true).cleanText
        if (cleaned.length < minCleanLength) return false
        if (LOW_SIGNAL_FILLER_REGEX.matches(cleaned)) return false
        if (recentOppositeTurn.isNotBlank()) {
            val a = cleaned.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
            val b = recentOppositeTurn.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
            if (a.isNotEmpty() && a == b) return false
        }
        return true
    }

    /**
     * Atomic turn-bubble coalescer: merges streaming caption chunks into one readable bubble
     * without doubled spaces or mid-word splits.
     */
    fun coalesceTurnChunk(existingBubble: String, incomingChunk: String): String {
        val cleanIncoming = incomingChunk.trim()
        if (cleanIncoming.isEmpty()) return existingBubble
        val prev = existingBubble.trimEnd()
        if (prev.isEmpty()) return cleanIncoming
        val startsWithPunct = cleanIncoming[0] in listOf('.', ',', '!', '?', ';', ':', ')', ']')
        return if (startsWithPunct || incomingChunk.startsWith(" ").not() && prev.endsWith("-")) {
            prev + cleanIncoming
        } else {
            "$prev $cleanIncoming"
        }.replace(MULTI_SPACE_REGEX, " ").trim()
    }
}
