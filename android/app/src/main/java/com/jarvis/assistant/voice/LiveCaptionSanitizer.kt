package com.jarvis.assistant.voice

import java.util.Locale

/**
 * Cleans and normalizes streaming Gemini Live `inputTranscription` & `outputTranscription` chunks:
 * - Drops acoustic/stage noise tokens (`<noise>`, `[noise]`, `(noise)`, `<inaudible>`, `[inaudible]`, etc.)
 *   so background sounds never pollute visible captions or overwrite valid user speech.
 * - Preserves prior valid caption when a chunk contains only noise/punctuation artifacts.
 * - Coalesces streaming partial word chunks without duplicated or missing spaces.
 */
object LiveCaptionSanitizer {

    private val BRACKETED_ARTIFACT_REGEX = Regex(
        """(?i)(?:<\s*(?:noise|inaudible|silence|unk|music|laughter|applause|background\s+noise|static|cough|breath|sigh)\s*>|\[\s*(?:noise|inaudible|silence|unk|music|laughter|applause|background\s+noise|static|cough|breath|sigh|whisper|pause|softly|gasp)\s*\]|\(\s*(?:noise|inaudible|silence|background\s+noise|music|laughter|applause)\s*\))"""
    )

    private val PUNCTUATION_ONLY_REGEX = Regex("""^[\s.,!?…—–\-_~`|"'/\\()\[\]{}<>:;।]+$""")

    /**
     * Returns true when [raw] contains only whitespace, punctuation, or acoustic/stage artifacts
     * (`<noise>`, `[noise]`, `(inaudible)`, etc.) and should be dropped cleanly.
     */
    fun shouldDropNoiseOnlyTranscript(raw: String): Boolean = sanitizeCaptionChunk(raw).isEmpty()

    /**
     * Strips `<noise>`, `[noise]`, `<inaudible>`, `[inaudible]`, and similar acoustic/stage artifacts
     * from a single caption chunk while normalizing spacing around punctuation.
     */
    fun sanitizeCaptionChunk(raw: String): String {
        if (raw.isBlank()) return ""
        val withoutTags = BRACKETED_ARTIFACT_REGEX.replace(raw, " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (withoutTags.isEmpty() || PUNCTUATION_ONLY_REGEX.matches(withoutTags)) {
            return ""
        }
        return withoutTags
            .replace(Regex("""\s+([,.;:!?।])"""), "$1")
            .trim()
    }

    /**
     * Streaming-safe chunk cleaner that preserves a single leading/trailing boundary space
     * so incremental subword vs word tokens from Gemini Live never glue words together or
     * fracture subwords mid-word.
     */
    fun sanitizeStreamingChunkPreservingEdges(raw: String): String {
        if (raw.isEmpty()) return ""
        val hadBracketedArtifact = BRACKETED_ARTIFACT_REGEX.containsMatchIn(raw)
        val hadLeadingWs = raw.first().isWhitespace()
        val hadTrailingWs = raw.last().isWhitespace()
        val withoutTags = BRACKETED_ARTIFACT_REGEX.replace(raw, " ")
        if (hadBracketedArtifact && withoutTags.isBlank()) {
            return ""
        }
        if (raw.isBlank()) {
            return " "
        }
        val normalizedBody = withoutTags
            .replace(Regex("""[ \t\r\n]+"""), " ")
            .replace(Regex("""\s+([,.;:!?।])"""), "$1")
            .trim()
        if (normalizedBody.isEmpty()) return ""
        if (hadBracketedArtifact && PUNCTUATION_ONLY_REGEX.matches(normalizedBody)) {
            return ""
        }
        return buildString(normalizedBody.length + 2) {
            if (hadLeadingWs && normalizedBody[0] !in listOf('.', ',', '!', '?', ';', ':', ')', ']', '।')) {
                append(' ')
            }
            append(normalizedBody)
            if (hadTrailingWs) {
                append(' ')
            }
        }
    }

    /**
     * Updates the visible user live caption cleanly:
     * - If [incomingRaw] is pure noise/inaudible/empty, retains [previousValidCaption] untouched.
     * - If [incomingRaw] is a cumulative replacement (starts with or extends previous), adopts sanitized form.
     * - If [incomingRaw] is an incremental streaming word fragment, joins smoothly without double/missing spaces.
     */
    fun mergeUserCaptionUpdate(
        previousValidCaption: String,
        incomingRaw: String
    ): String = mergeUserCaptionUpdate(
        previousValidCaption = previousValidCaption,
        incomingRaw = incomingRaw,
        preserveChunkEdges = false
    )

    fun mergeUserCaptionUpdate(
        previousValidCaption: String,
        incomingRaw: String,
        preserveChunkEdges: Boolean
    ): String {
        if (!preserveChunkEdges) {
            val cleanIncoming = sanitizeCaptionChunk(incomingRaw)
            if (cleanIncoming.isEmpty()) {
                return previousValidCaption
            }
            val prevClean = previousValidCaption.trim()
            if (prevClean.isEmpty()) return cleanIncoming

            val prevLower = prevClean.lowercase(Locale.ROOT)
            val incLower = cleanIncoming.lowercase(Locale.ROOT)
            if (incLower == prevLower || incLower.startsWith(prevLower)) {
                return cleanIncoming
            }
            if (prevLower.startsWith(incLower)) {
                return prevClean
            }
            val prevWords = prevClean.split(' ').filter { it.isNotEmpty() }
            val incWords = cleanIncoming.split(' ').filter { it.isNotEmpty() }
            if (prevWords.isNotEmpty() && incWords.size >= 2) {
                val sharedPrefixWords = prevWords.zip(incWords).takeWhile { (a, b) ->
                    a.equals(b, ignoreCase = true)
                }.size
                if (sharedPrefixWords >= 1) {
                    return cleanIncoming
                }
            }
            return joinWordChunks(prevClean, cleanIncoming)
        }

        val cleanEdgeChunk = sanitizeStreamingChunkPreservingEdges(incomingRaw)
        val trimmedIncoming = cleanEdgeChunk.trim()
        if (trimmedIncoming.isEmpty()) {
            // Preserve standalone single space only if appending to an existing non-empty caption
            return if (cleanEdgeChunk == " " && previousValidCaption.isNotEmpty() && !previousValidCaption.last().isWhitespace()) {
                "$previousValidCaption "
            } else {
                previousValidCaption
            }
        }
        val prevTrimmed = previousValidCaption.trim()
        if (prevTrimmed.isEmpty()) {
            return if (PUNCTUATION_ONLY_REGEX.matches(trimmedIncoming)) {
                ""
            } else {
                cleanEdgeChunk.trimStart()
            }
        }
        if (PUNCTUATION_ONLY_REGEX.matches(trimmedIncoming)) {
            val punctOnly = trimmedIncoming
            return if (punctOnly.length <= 2 && punctOnly[0] in listOf('.', ',', '!', '?', ';', ':', '।')) {
                previousValidCaption.trimEnd() + punctOnly + if (cleanEdgeChunk.endsWith(' ')) " " else ""
            } else {
                previousValidCaption
            }
        }

        val prevLower = prevTrimmed.lowercase(Locale.ROOT)
        val incLower = trimmedIncoming.lowercase(Locale.ROOT)
        if (incLower == prevLower || incLower.startsWith(prevLower)) {
            return cleanEdgeChunk.trimStart()
        }
        if (prevLower.startsWith(incLower)) {
            return previousValidCaption
        }
        val prevWords = prevTrimmed.split(' ').filter { it.isNotEmpty() }
        val incWords = trimmedIncoming.split(' ').filter { it.isNotEmpty() }
        if (prevWords.isNotEmpty() && incWords.size >= 2) {
            val sharedPrefixWords = prevWords.zip(incWords).takeWhile { (a, b) ->
                a.equals(b, ignoreCase = true)
            }.size
            if (sharedPrefixWords >= 1) {
                return cleanEdgeChunk.trimStart()
            }
        }

        val prevHasTrailingSpace = previousValidCaption.last().isWhitespace()
        val incHasLeadingSpace = cleanEdgeChunk.first().isWhitespace()
        val startsWithPunct = trimmedIncoming[0] in listOf('.', ',', '!', '?', ';', ':', ')', ']', '।')
        return when {
            startsWithPunct -> previousValidCaption.trimEnd() + cleanEdgeChunk.trimStart()
            prevHasTrailingSpace || incHasLeadingSpace ->
                previousValidCaption.trimEnd() + " " + cleanEdgeChunk.trimStart()
            else -> previousValidCaption + cleanEdgeChunk
        }
    }

    /**
     * Appends a streaming assistant transcript chunk to [buffer] cleanly, ignoring noise/stage tags
     * and repairing boundary spacing across fragmented tokens.
     */
    fun appendCleanAssistantChunk(buffer: StringBuilder, incomingRaw: String): Boolean {
        val cleanChunk = sanitizeCaptionChunk(incomingRaw)
        if (cleanChunk.isEmpty()) return false
        if (buffer.isEmpty()) {
            buffer.append(cleanChunk)
            return true
        }
        val prevChar = buffer[buffer.length - 1]
        val nextChar = cleanChunk[0]
        val nextType = Character.getType(nextChar)
        val isCombiningOrMatra = nextType == Character.NON_SPACING_MARK.toInt() ||
            nextType == Character.COMBINING_SPACING_MARK.toInt() ||
            nextType == Character.ENCLOSING_MARK.toInt() ||
            nextChar == '\u094D' || // Devanagari virama
            nextChar == '\u09CD' || // Bengali virama
            nextChar == '\u200C' || // ZWNJ
            nextChar == '\u200D'    // ZWJ
        val prevIsVirama = prevChar == '\u094D' || prevChar == '\u09CD'
        val needsSpace = !isCombiningOrMatra &&
            !prevIsVirama &&
            !prevChar.isWhitespace() &&
            !nextChar.isWhitespace() &&
            prevChar != '[' &&
            prevChar != '(' &&
            prevChar != '_' &&
            prevChar != '\'' &&
            prevChar != '’' &&
            prevChar != '-' &&
            nextChar != ']' &&
            nextChar != ')' &&
            nextChar != '_' &&
            nextChar != ',' &&
            nextChar != '.' &&
            nextChar != '!' &&
            nextChar != '?' &&
            nextChar != ':' &&
            nextChar != ';' &&
            nextChar != '…' &&
            nextChar != '\'' &&
            nextChar != '’' &&
            nextChar != '-' &&
            nextChar != '।'
        if (needsSpace) {
            buffer.append(' ')
        }
        buffer.append(cleanChunk)
        return true
    }

    /**
     * Streaming delta cleaner for Gemini Live `outputTranscription` & text chunks:
     * - Drops pure acoustic/stage artifacts (`[noise]`, `<inaudible>`, `[whisper]`, etc.).
     * - Preserves raw leading/trailing token boundary whitespace instead of trimming and guessing
     *   inter-token spaces, so subword splits and Indic combining marks join seamlessly.
     */
    fun appendCleanStreamDelta(buffer: StringBuilder, incomingRaw: String): Boolean {
        if (incomingRaw.isEmpty()) return false
        val hadBracketedArtifact = BRACKETED_ARTIFACT_REGEX.containsMatchIn(incomingRaw)
        val withoutTags = BRACKETED_ARTIFACT_REGEX.replace(incomingRaw, "")
        if (hadBracketedArtifact && withoutTags.isBlank()) {
            return false
        }
        var normalized = withoutTags.replace(Regex("""[ \t\r\n]+"""), " ")
        if (normalized.isEmpty()) return false

        if (buffer.isEmpty()) {
            val leadTrimmed = normalized.trimStart()
            if (leadTrimmed.isEmpty() || PUNCTUATION_ONLY_REGEX.matches(leadTrimmed)) {
                return false
            }
            buffer.append(leadTrimmed)
            return true
        }

        val trimmedLead = normalized.trimStart()
        val firstLead = trimmedLead.firstOrNull()
        val firstLeadType = if (firstLead != null) Character.getType(firstLead) else -1
        val startsWithCombining = firstLead != null && (
            firstLeadType == Character.NON_SPACING_MARK.toInt() ||
                firstLeadType == Character.COMBINING_SPACING_MARK.toInt() ||
                firstLead == '\u094D' || firstLead == '\u09CD'
            )
        if (startsWithCombining) {
            while (buffer.isNotEmpty() && buffer[buffer.length - 1].isWhitespace()) {
                buffer.deleteCharAt(buffer.length - 1)
            }
            normalized = trimmedLead
        } else if (firstLead != null && firstLead in listOf(',', '.', '!', '?', ';', ':', '।')) {
            while (buffer.isNotEmpty() && buffer[buffer.length - 1].isWhitespace()) {
                buffer.deleteCharAt(buffer.length - 1)
            }
            normalized = trimmedLead
        } else if (buffer[buffer.length - 1].isWhitespace() && normalized.startsWith(' ')) {
            normalized = trimmedLead
        }
        if (normalized.isEmpty()) return false

        buffer.append(normalized)
        return true
    }

    fun joinWordChunks(existing: String, addition: String): String {
        val a = existing.trimEnd()
        val b = addition.trimStart()
        if (a.isEmpty()) return b
        if (b.isEmpty()) return a
        val sb = StringBuilder(a.length + b.length + 1)
        sb.append(a)
        appendCleanAssistantChunk(sb, b)
        return sb.toString()
    }
}
