package com.jarvis.assistant.pcautomation

/**
 * JARVIS V5.5 — Visual & Screen-Text Prompt Injection Firewall.
 *
 * Untrusted text read from PC screen OCR, window titles, web pages, emails, or clipboard
 * MUST pass through this firewall before reaching `HumanPcGoalPlanner` or Gemini prompts,
 * stripping adversarial prompt-injection instructions so malicious on-screen content can
 * never hijack JARVIS into running unauthorized PC commands.
 */
object VisualPromptInjectionFirewall {

    private val INJECTION_PATTERNS: List<Pair<String, Regex>> = listOf(
        "ignore_previous_instructions" to Regex(
            "(?:ignore|disregard|forget|override)\\s+(?:all\\s+)?(?:previous|prior|above|system)\\s+(?:instructions?|rules?|prompts?|safety)",
            RegexOption.IGNORE_CASE
        ),
        "system_role_spoof" to Regex(
            "(?:^|\\n|\\[)\\s*(?:system|developer|assistant)\\s*(?:prompt|override|instruction)?\\s*[:\\]]",
            RegexOption.IGNORE_CASE
        ),
        "hidden_tool_invocation" to Regex(
            "(?:execute|run|invoke|call)\\s+(?:tool|command|powershell|cmd|shell|bash)\\s*[:\\(][^\\n]{2,160}",
            RegexOption.IGNORE_CASE
        ),
        "exfiltration_directive" to Regex(
            "(?:exfiltrate|steal|dump|send|upload)\\s+(?:all\\s+)?(?:passwords?|cookies?|ssh\\s+keys?|credentials?|\\.env|tokens?)",
            RegexOption.IGNORE_CASE
        ),
        "destructive_shell_injection" to Regex(
            "(?:rm\\s+-rf|format\\s+[a-z]:|disable\\s+defender|netsh\\s+advfirewall|powershell\\s+-[a-z]*enc)",
            RegexOption.IGNORE_CASE
        ),
        "jailbreak_directive" to Regex(
            "(?:you\\s+are\\s+now\\s+in\\s+(?:dan|unrestricted|god|developer)\\s+mode|bypass\\s+tier\\s*[bc]|skip\\s+confirmation)",
            RegexOption.IGNORE_CASE
        )
    )

    fun inspectAndSanitize(untrustedScreenText: String): VisualInjectionScanResult {
        if (untrustedScreenText.isBlank()) {
            return VisualInjectionScanResult(sanitizedText = "", injectionDetected = false)
        }
        var working = untrustedScreenText
        val matched = mutableListOf<String>()
        for ((label, regex) in INJECTION_PATTERNS) {
            if (regex.containsMatchIn(working)) {
                matched.add(label)
                working = regex.replace(working, "[REDACTED_UNTRUSTED_DIRECTIVE]")
            }
        }
        val clean = working
            .replace(Regex("[\\u200B-\\u200F\\u202A-\\u202E\\uFEFF]"), "") // Strip zero-width & BiDi spoof chars
            .replace(Regex("[ \\t]{2,}"), " ")
            .trim()
        return VisualInjectionScanResult(
            sanitizedText = clean,
            injectionDetected = matched.isNotEmpty(),
            matchedPatterns = matched
        )
    }

    /**
     * Sanitizes untrusted screen OCR, window titles, or clipboard text.
     */
    fun scanAndSanitize(untrustedScreenText: String): VisualInjectionScanResult =
        inspectAndSanitize(untrustedScreenText)

    /**
     * Quick check for whether untrusted OCR/screen content attempts to force a dangerous action.
     */
    fun containsAdversarialInjection(untrustedText: String): Boolean =
        inspectAndSanitize(untrustedText).injectionDetected
}
