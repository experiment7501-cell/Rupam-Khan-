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
     * Returns `true` when [raw] contains ONLY noise/inaudible tags or empty punctuation.
     */
    fun shouldDropNoiseOnlyTranscript(raw: String): Boolean {
        return sanitizeCaptionChunk(raw).isEmpty()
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
    ): String {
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
        // Heuristic: if incoming already contains >= 3 words and looks like a fresh utterance or updated hypothesis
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
        // Incremental sub-chunk append
        return joinWordChunks(prevClean, cleanIncoming)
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
        val needsSpace = !prevChar.isWhitespace() &&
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
     *   inter-token spaces, so subword splits join seamlessly without spurious mid-word spaces.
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

        if (buffer[buffer.length - 1].isWhitespace() && normalized.startsWith(' ')) {
            normalized = normalized.trimStart()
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
