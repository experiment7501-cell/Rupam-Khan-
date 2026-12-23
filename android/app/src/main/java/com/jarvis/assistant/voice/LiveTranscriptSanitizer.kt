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
        "\\[\\s*(?:YELL|DRAMA|SLOW_SARCASM|WHISPER_TEASE|EXCITED_FAST|GRUMPY_LOW|SOFT_CARE|SLEEPY_SOFT|SIGH|YAWN|HESITATE|PAUSE_SHORT|PAUSE_DRAMATIC|STATE_SHIFT[^\\]]*|PROACTIVE_SPEAK|SPEAK|SILENT_HOLD|SILENT_HUMAN_TALK|WAIT_MORE|LAUGH|CHUCKLE|GIGGLE|WHISPER|BREATH|NOISE|INAUDIBLE|MUSIC|APPLAUSE|BLANK_AUDIO|EMOTION[^\\]]*|CTRL\\d+)\\s*\\]",
        RegexOption.IGNORE_CASE
    )
    private val MULTI_SPACE_REGEX = Regex("[ \\t]{2,}")

    // Memory Hygiene Gate: reject raw control tags, stage noise, echo loops, or foreign noise.
    private val MEMORY_POISON_REGEX = Regex(
        "(?:<\\s*ctrl\\d+\\s*>|emotion_(?:user|model)|\\*\\([^)]{1,60}\\)\\*|\\[(?:YELL|DRAMA|SIGH|YAWN|SILENT_HOLD|STATE_SHIFT|BLANK_AUDIO)\\]|<noise>|\\[inaudible\\])",
        RegexOption.IGNORE_CASE
    )
    private val LOW_SIGNAL_FILLER_REGEX = Regex(
        "^(?:hm+|uh+|um+|oh+|ah+|ha+|haan|ok(?:ay)?|yes|no|ji|hmm|hey|hi|hello|bye|\\.\\.\\.|[\\p{P}\\s]+)$",
        RegexOption.IGNORE_CASE
    )

    fun isAllowedScriptChar(ch: Char): Boolean {
        if (ch.isWhitespace() || ch.isDigit()) return true
        val cp = ch.code
        // ASCII printable punctuation & letters
        if (cp in 0x20..0x7E) return true
        // Latin-1 Supplement & Latin Extended-A/B (preserves "café", "naïve", "résumé", currency)
        if (cp in 0x00A0..0x024F) return true
        // General punctuation (curly quotes, em-dash, ellipsis, INR symbol ₹)
        if (cp in 0x2000..0x206F || cp == 0x20B9) return true
        // Devanagari (Hindi)
        if (cp in 0x0900..0x097F) return true
        // Bengali
        if (cp in 0x0980..0x09FF) return true
        return false
    }

    /**
     * Returns true ONLY if the string contains real script characters and ALL (or >= 75%)
     * of its alphabetic characters belong to disallowed noise scripts (Arabic, Thai, Malayalam,
     * Cyrillic, Hangul, CJK, etc.). Accented Latin ("café"), Hinglish, Hindi, Bengali pass cleanly.
     */
    fun isForeignNoiseOnly(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        var letterCount = 0
        var disallowedLetterCount = 0
        for (ch in trimmed) {
            if (ch.isLetter()) {
                letterCount++
                if (!isAllowedScriptChar(ch)) {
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
     * `outputTranscription`, `textPart`). Strips `<ctrl*>`, emotion tags, pseudo-XML, and stage
     * directions while preserving real boundary spaces on surviving text so adjacent words do
     * not glue together (`"Maintoh"` -> `"Main toh"`).
     */
    fun sanitizeStreamingChunk(raw: String, isUserInput: Boolean = false): SanitizedTranscriptResult {
        return sanitizeInternal(raw = raw, isUserInput = isUserInput, preserveChunkEdges = true)
    }

    private fun sanitizeInternal(
        raw: String,
        isUserInput: Boolean,
        preserveChunkEdges: Boolean
    ): SanitizedTranscriptResult {
        if (raw.isEmpty()) {
            return SanitizedTranscriptResult(cleanText = "", droppedAsControlOnly = true)
        }
        val origLeadWs = raw.first().isWhitespace()
        val origTrailWs = raw.last().isWhitespace()

        var working = raw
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

        // 5. Strip bracketed markup cues
        val bracketMatches = BRACKET_MARKUP_REGEX.findAll(working).count()
        if (bracketMatches > 0) {
            strippedCount += bracketMatches
            working = BRACKET_MARKUP_REGEX.replace(working, " ")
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

        // 7. Filter pure foreign-script noise (more common on mic inputTranscription)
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

        // 8. Wire ported Hinglish/Benglish/English filler-noise & music-lyric rejection for user transcripts
        if (isUserInput && !preserveChunkEdges &&
            !SpeechConfidenceFilter.isUrgentStopOrControlCommand(working) &&
            !SpeechConfidenceFilter.isAffirmativeConfirmationUtterance(working) &&
            !SpeechConfidenceFilter.isNegativeCancelUtterance(working) &&
            SpeechConfidenceFilter.isLikelyBackgroundMusicHallucination(working)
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

        // Also drop isolated non-allowed characters mixed inside otherwise clean captions
        if (!isUserInput) {
            val sb = StringBuilder(working.length)
            var droppedChars = 0
            for (ch in working) {
                if (isAllowedScriptChar(ch)) {
                    sb.append(ch)
                } else {
                    droppedChars++
                }
            }
            if (droppedChars > 0) {
                strippedCount += droppedChars
                val filtered = sb.toString().replace(MULTI_SPACE_REGEX, " ")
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
