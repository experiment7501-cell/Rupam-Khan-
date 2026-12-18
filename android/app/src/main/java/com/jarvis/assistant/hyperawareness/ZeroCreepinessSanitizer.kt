package com.jarvis.assistant.hyperawareness

import androidx.annotation.Keep

@Keep
data class CreepinessAuditResult(
    val safe: Boolean,
    val leakedTokens: List<String> = emptyList(),
    val sanitizedText: String
)

/**
 * JARVIS V7 Wave 4 (Lock 5) — Outbound Zero-Creepiness Friend-in-the-Room Sanitizer.
 *
 * Strictly prevents literal sensor, database, internal timing, or telemetry terminology from
 * leaking into LLM instructions or spoken/chat companion lines.
 */
object ZeroCreepinessSanitizer {

    private val FORBIDDEN_TELEMETRY_RULES: List<Pair<String, Regex>> = listOf(
        "camera" to Regex("\\bcamera\\b", RegexOption.IGNORE_CASE),
        "detected" to Regex("\\bdetected\\b", RegexOption.IGNORE_CASE),
        "luma" to Regex("\\bluma\\b", RegexOption.IGNORE_CASE),
        "facepalm" to Regex("\\bfacepalm\\b", RegexOption.IGNORE_CASE),
        "slump" to Regex("\\bslump\\b", RegexOption.IGNORE_CASE),
        "gaze" to Regex("\\bgaze\\b", RegexOption.IGNORE_CASE),
        "450ms" to Regex("\\b450\\s*ms\\b", RegexOption.IGNORE_CASE),
        "90 minutes" to Regex("\\b90\\s+minutes\\b", RegexOption.IGNORE_CASE),
        "90-minute" to Regex("\\b90-minute\\b", RegexOption.IGNORE_CASE),
        "tier " to Regex("\\btier\\s*[0-6]?\\b", RegexOption.IGNORE_CASE),
        "telemetry" to Regex("\\btelemetry\\b", RegexOption.IGNORE_CASE),
        "accelerometer" to Regex("\\baccelerometer\\b", RegexOption.IGNORE_CASE),
        "SQLite" to Regex("\\bsqlite\\b", RegexOption.IGNORE_CASE),
        "bet_id" to Regex("\\bbet_id\\b", RegexOption.IGNORE_CASE),
        "check_after_ms" to Regex("\\bcheck_after_ms\\b", RegexOption.IGNORE_CASE),
        "PROPOSED" to Regex("\\bPROPOSED\\b"),
        "WON_BY_JARVIS" to Regex("\\bWON_BY_JARVIS\\b", RegexOption.IGNORE_CASE),
        "WON_BY_USER" to Regex("\\bWON_BY_USER\\b", RegexOption.IGNORE_CASE),
        "TOT_RECALL" to Regex("\\bTOT_RECALL\\b", RegexOption.IGNORE_CASE),
        "SELF_CORRECTION" to Regex("\\bSELF_CORRECTION\\b", RegexOption.IGNORE_CASE),
        "EXACT_RECALL_OVERRIDE" to Regex("\\bEXACT_RECALL_OVERRIDE\\b", RegexOption.IGNORE_CASE),
        "12% cap" to Regex("\\b12\\s*%\\s*cap\\b", RegexOption.IGNORE_CASE),
        "15% cap" to Regex("\\b15\\s*%\\s*cap\\b", RegexOption.IGNORE_CASE),
        "AUTO_SMART" to Regex("\\bAUTO_SMART\\b"),
        "ModelLane" to Regex("\\bModelLane(?:\\.[A-Z_]+)?\\b"),
        "living_taste_graph" to Regex("\\bliving_taste_graph\\b", RegexOption.IGNORE_CASE),
        "learned_rituals" to Regex("\\blearned_rituals\\b", RegexOption.IGNORE_CASE),
        "pattern_observations" to Regex("\\bpattern_observations\\b", RegexOption.IGNORE_CASE),
        "pattern_signature" to Regex("\\bpattern_signature\\b", RegexOption.IGNORE_CASE),
        "pc_audio_busy" to Regex("\\bpc_audio_busy\\b", RegexOption.IGNORE_CASE),
        "half_life" to Regex("\\bhalf_life(?:_days)?\\b", RegexOption.IGNORE_CASE),
        "confidence metric" to Regex("\\bconfidence\\s*[=:]\\s*[0-9.]+\\b", RegexOption.IGNORE_CASE),
        "gemini model ID" to Regex("\\bgemini-(?:1\\.[0-5]|2\\.[0-5]|3\\.[0-9]|4\\.[0-9]|ultra|pro|flash|live|chat|exp)[a-zA-Z0-9.-]*\\b", RegexOption.IGNORE_CASE),
        "GEMINI_API_KEY" to Regex("\\bGEMINI_API_KEY\\b", RegexOption.IGNORE_CASE)
    )

    private val SCRUB_REPLACEMENTS: List<Pair<Regex, String>> = listOf(
        Regex("\\b(?:via|on|through)\\s+camera\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bcamera\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bdetected\\b", RegexOption.IGNORE_CASE) to "noticed",
        Regex("\\bluma\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bfacepalm\\b", RegexOption.IGNORE_CASE) to "frustration",
        Regex("\\bslump\\b", RegexOption.IGNORE_CASE) to "tiredness",
        Regex("\\bgaze\\b", RegexOption.IGNORE_CASE) to "attention",
        Regex("\\b450\\s*ms\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\b90\\s*-?\\s*minutes?\\b", RegexOption.IGNORE_CASE) to "a while",
        Regex("\\btier\\s*[0-6]?\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\btelemetry\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\baccelerometer\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bsqlite\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bbet_id\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bcheck_after_ms\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bPROPOSED\\b") to "",
        Regex("\\bWON_BY_JARVIS\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bWON_BY_USER\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bTOT_RECALL\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bSELF_CORRECTION\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bEXACT_RECALL_OVERRIDE\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\b12\\s*%\\s*cap\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\b15\\s*%\\s*cap\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bAUTO_SMART\\b") to "",
        Regex("\\bModelLane(?:\\.[A-Z_]+)?\\b") to "",
        Regex("\\bliving_taste_graph\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\blearned_rituals\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bpattern_observations\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bpattern_signature\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bpc_audio_busy\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bhalf_life(?:_days)?\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bconfidence\\s*[=:]\\s*[0-9.]+\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bgemini-(?:1\\.[0-5]|2\\.[0-5]|3\\.[0-9]|4\\.[0-9]|ultra|pro|flash|live|chat|exp)[a-zA-Z0-9.-]*\\b", RegexOption.IGNORE_CASE) to "",
        Regex("\\bGEMINI_API_KEY\\b", RegexOption.IGNORE_CASE) to ""
    )

    fun findForbiddenLeaks(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val found = ArrayList<String>(4)
        for ((label, regex) in FORBIDDEN_TELEMETRY_RULES) {
            if (regex.containsMatchIn(text)) {
                found.add(label)
            }
        }
        return found
    }

    fun containsForbiddenTelemetryLeak(text: String): Boolean = findForbiddenLeaks(text).isNotEmpty()

    /**
     * Audits and scrubs any literal sensor/telemetry wording, control tags, and tech jargon so
     * JARVIS always speaks like a natural human friend rather than a surveillance dashboard.
     */
    fun sanitize(rawText: String, fallbackIfUnsafe: String = ""): String {
        var clean = DirectedSpeechGate.stripControlTags(rawText)
            .replace(Regex("\\s+"), " ")
            .trim()
        if (clean.isEmpty()) return ""

        for ((pattern, replacement) in SCRUB_REPLACEMENTS) {
            clean = pattern.replace(clean, replacement)
        }
        clean = clean
            .replace(Regex("\\s+"), " ")
            .replace(Regex("\\s+([,.!?—-])"), "$1")
            .trim()

        if (clean.isEmpty() ||
            containsForbiddenTelemetryLeak(clean) ||
            RealLifeHabitObserver.containsTechJargon(clean) ||
            UnifiedMemoryRepository.containsBlockedPrivateSecret(clean)
        ) {
            return if (fallbackIfUnsafe.isNotBlank() && !containsForbiddenTelemetryLeak(fallbackIfUnsafe)) {
                fallbackIfUnsafe.trim()
            } else {
                ""
            }
        }
        return clean
    }

    fun audit(rawText: String): CreepinessAuditResult {
        val leaks = findForbiddenLeaks(rawText)
        val clean = sanitize(rawText)
        return CreepinessAuditResult(
            safe = leaks.isEmpty() && !RealLifeHabitObserver.containsTechJargon(rawText),
            leakedTokens = leaks,
            sanitizedText = clean
        )
    }
}
