package com.jarvis.assistant.voice

import java.util.Locale

/**
 * Centralized plain-language spoken response & voice-confirmation layer designed for
 * hands-free, elderly, and visually impaired users across Hinglish, Benglish, and English.
 *
 * Guarantees:
 * - Zero technical jargon or error codes ever leak into user-facing spoken messages
 *   (no `HTTP 429`, `503`, `API key`, `quota`, `UIA_`, `TIMEOUT`, `multi-step screen agent`).
 * - Natural voice confirmation & spoken choice parsing (`pehla/first/1`, `doosra/second/2`).
 */
object HumanSpokenErrorFormatter {

    private const val WB_START = "(?<![\\p{L}\\p{N}_])"
    private const val WB_END = "(?![\\p{L}\\p{N}_])"

    private val AFFIRMATIVE_PATTERNS = listOf(
        Regex("${WB_START}(?:yes|yeah|yep|yup|sure|ok|okay|allow|confirm|confirmed|approve|approved|proceed|do\\s+it|go\\s+ahead|send\\s+it|delete\\s+it)${WB_END}", RegexOption.IGNORE_CASE),
        Regex("${WB_START}(?:haan|han|ha|ji|kar\\s+do|kar\\s+de|karo|bhej\\s+do|bhej\\s+de|pakka|theek\\s+hai|thik\\s+hai|chalo|bilkul|aage\\s+badho|हां|हाँ|हां\\s+कर\\s+दो|हाँ\\s+कर\\s+दो|ठीक\\s+है|कर\\s+दो|भेज\\s+दो|अलाउ|कन्फर्म)${WB_END}", RegexOption.IGNORE_CASE),
        Regex("${WB_START}(?:hya|hyan|hae|kore\\s+dao|pathiye\\s+dao|thik\\s+ache|egolo|korun|হ্যাঁ|করে\\s+দাও|পাঠিয়ে\\s+দাও|ঠিক\\s+আছে)${WB_END}", RegexOption.IGNORE_CASE)
    )

    private val NEGATIVE_PATTERNS = listOf(
        Regex("${WB_START}(?:no|not|nope|never|cancel|stop|abort|don'?t|won'?t|skip|wait|hold\\s+on|leave\\s+it|never\\s+mind)${WB_END}", RegexOption.IGNORE_CASE),
        Regex("${WB_START}(?:mat|nahi|nahin|naa|na|ruko|ruk\\s+ja|band|band\\s+karo|rehne\\s+do|chhodo|chhod\\s+do|skip\\s+karo|मत|नहीं|रुको|रुक\\s+जाओ|बंद|बंद\\s+करो|रहने\\s+दो|छोड़ो|कैंसिल)${WB_END}", RegexOption.IGNORE_CASE),
        Regex("${WB_START}(?:korona|koro\\s+na|koris\\s+na|pathio\\s+na|pathiyo\\s+na|lagbe\\s+na|bad\\s+dao|thamo|bondho\\s+koro|না|করো\\s+না|করিস\\s+না|পাঠিও\\s+না|লাগবে\\s+না|বাদ\\s+দাও|থামো|বন্ধ\\s+করো)${WB_END}", RegexOption.IGNORE_CASE)
    )

    private val FIRST_CHOICE_REGEX = Regex("\\b(?:1|one|first|pehla|pehle|pahla|ek|prothom|1st)\\b", RegexOption.IGNORE_CASE)
    private val SECOND_CHOICE_REGEX = Regex("\\b(?:2|two|second|doosra|dusra|doosre|do|ditiyo|2nd)\\b", RegexOption.IGNORE_CASE)
    private val THIRD_CHOICE_REGEX = Regex("\\b(?:3|three|third|teesra|tisra|teesre|teen|tritiyo|3rd)\\b", RegexOption.IGNORE_CASE)

    private val HARD_SECURITY_WALL_REGEX = Regex(
        "\\b(?:otp|pin|password|passcode|biometric|fingerprint|face\\s*unlock|bank|banking|upi|netbanking|payment\\s*pin|uac|elevated|admin\\s*window|protected\\s*screen|drm)\\b",
        RegexOption.IGNORE_CASE
    )

    /**
     * Negation ALWAYS overrides confirmation (Law 6).
     * Uses strict Unicode word boundaries so substrings inside normal words
     * (`"note"`, `"notify"`, `"format"`, `"broadband"`) never falsely trigger rejection.
     */
    fun isAffirmativeVoiceConfirmation(utterance: String): Boolean {
        val clean = utterance.trim().replace(Regex("[,.!?।]+$"), "").trim()
        if (clean.isEmpty()) return false
        if (isNegativeVoiceConfirmation(clean)) return false
        return AFFIRMATIVE_PATTERNS.any { it.containsMatchIn(clean) }
    }

    fun isNegativeVoiceConfirmation(utterance: String): Boolean {
        val clean = utterance.trim().replace(Regex("[,.!?।]+$"), "").trim()
        if (clean.isEmpty()) return false
        return NEGATIVE_PATTERNS.any { it.containsMatchIn(clean) }
    }

    fun parseSpokenChoiceIndex(utterance: String, maxOptions: Int): Int? {
        if (maxOptions <= 0) return null
        val clean = utterance.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return null
        val matched = when {
            THIRD_CHOICE_REGEX.containsMatchIn(clean) -> 2
            SECOND_CHOICE_REGEX.containsMatchIn(clean) -> 1
            FIRST_CHOICE_REGEX.containsMatchIn(clean) -> 0
            else -> null
        }
        return matched?.takeIf { it < maxOptions }
    }

    fun isHardSecurityWall(reason: String): Boolean {
        return HARD_SECURITY_WALL_REGEX.containsMatchIn(reason)
    }

    fun formatSpokenChoices(
        options: List<String>,
        language: String = "hinglish",
        maxChoices: Int = 3
    ): String {
        val trimmed = options.map { it.trim() }.filter { it.isNotEmpty() }.take(maxChoices.coerceIn(1, 3))
        if (trimmed.isEmpty()) return ""
        val lang = language.trim().lowercase(Locale.ROOT)
        return when {
            lang.startsWith("eng") -> {
                val ordinals = listOf("first", "second", "third")
                val parts = trimmed.mapIndexed { i, opt -> "${ordinals[i]} $opt" }.joinToString(", ")
                "I found ${trimmed.size} options: $parts. Which one would you like?"
            }
            lang.startsWith("beng") -> {
                val ordinals = listOf("prothom", "ditiyo", "tritiyo")
                val parts = trimmed.mapIndexed { i, opt -> "${ordinals[i]} $opt" }.joinToString(", ")
                "Ami ${trimmed.size} ti option peyechi: $parts. Konta korbo bolun?"
            }
            else -> {
                val ordinals = listOf("pehla", "doosra", "teesra")
                val parts = trimmed.mapIndexed { i, opt -> "${ordinals[i]} $opt" }.joinToString(", ")
                "Mujhe ${trimmed.size} options mile: $parts. Kaunsa wala chahiye?"
            }
        }
    }

    fun toPlainSpokenMessage(
        rawCodeOrError: String,
        language: String = "hinglish",
        retryQueued: Boolean = false,
        waitSec: Int = 0
    ): String {
        val raw = rawCodeOrError.trim()
        val lower = raw.lowercase(Locale.ROOT)
        val lang = language.trim().lowercase(Locale.ROOT)

        fun pick(hi: String, bn: String, en: String): String = when {
            lang.startsWith("eng") -> en
            lang.startsWith("beng") -> bn
            else -> hi
        }

        return when {
            isHardSecurityWall(lower) -> pick(
                "Suraksha ke liye yeh private screen hai — kripya yahan aap khud verify ya tap kar dijiye.",
                "Surakshai jonno eta private screen — doya kore apni nije ekhane verify ba tap kore nin.",
                "For your safety, this is a protected screen. Please verify or tap this step yourself."
            )
            lower.contains("offline") || lower.contains("no internet") || lower.contains("unreachable") || lower.contains("network_offline") -> {
                if (retryQueued) {
                    pick(
                        "Abhi internet nahi chal raha hai. Jaise hi internet wapas aayega, main ek baar khud check karke aapko bata dunga.",
                        "Ekhon internet nei. Internet fire elei ami ekbar nije check kore apnake janiye debo.",
                        "The internet is offline right now. As soon as it comes back, I will check once and let you know."
                    )
                } else {
                    pick(
                        "Abhi internet connect nahi hai. Internet chalu hone par phir se boliye.",
                        "Ekhon internet connect nei. Internet chalu hole abar bolun.",
                        "You are offline right now. Please try again once you are connected to the internet."
                    )
                }
            }
            lower.contains("429") || lower.contains("quota") || lower.contains("rate limit") || lower.contains("busy") || lower.contains("503") -> {
                if (retryQueued) {
                    val secText = if (waitSec > 0) "lagbhag $waitSec second baad" else "thodi der baad"
                    val bnSec = if (waitSec > 0) "pray $waitSec second por" else "kichukhon por"
                    val enSec = if (waitSec > 0) "in about $waitSec seconds" else "in a moment"
                    pick(
                        "Abhi seva thodi busy hai. Main $secText ek baar khud check karke aapko bata dunga.",
                        "Ekhon seva ektu busy ache. Ami $bnSec ekbar nije check kore apnake janiye debo.",
                        "The service is briefly busy right now. I will check once automatically $enSec and let you know."
                    )
                } else {
                    pick(
                        "Abhi seva thodi busy hai. Kripya ek minute baad phir se boliye.",
                        "Ekhon seva ektu busy ache. Doya kore ek minute por abar bolun.",
                        "The service is briefly busy right now. Please ask again in about a minute."
                    )
                }
            }
            lower.contains("api key") || lower.contains("401") || lower.contains("403") || lower.contains("invalid_api_key") || lower.contains("missing_api_key") -> pick(
                "Abhi smart madad tayar nahi hai. Kripya apni Settings mein setup check karwaiye.",
                "Ekhon smart sahajyo prostut noy. Doya kore Settings-e setup ta dekhe nin.",
                "Smart help is not set up right now. Please check your setup in Settings."
            )
            lower.contains("accessibility") -> pick(
                "App ke andar kaam karne ke liye mujhe Settings mein screen madad chalu karne ki permission chahiye.",
                "App-er bhetore kaj korar jonno Settings-e screen sahajyo on korte hobe.",
                "To tap inside apps for you, please turn on screen assistance in Settings."
            )
            lower.contains("lock") && lower.contains("screen") || lower.contains("device_locked") || lower.contains("keyguard") -> pick(
                "Abhi phone lock hai. Ek baar unlock kar dijiye, phir main kar deta hoon.",
                "Ekhon phone lock ache. Ekbar unlock kore din, tarpor ami kore dichhi.",
                "Your phone is locked right now. Please unlock it once and I will handle it."
            )
            lower.contains("bal_block") || lower.contains("launch_blocked") || lower.contains("background activity") -> pick(
                "Phone ne is app ko peeche se kholne nahi diya. Ek baar screen par app khol dijiye, phir main aage kar dunga.",
                "Phone ei app-ta pichon theke khulte dicche na. Ekbar app-ta khule din, tarpor ami baki kore debo.",
                "The phone paused opening that app automatically. Please open it once and I will continue."
            )
            lower.contains("404") || lower.contains("not_found") || lower.contains("not found") -> pick(
                "Main ek behtar connection laga raha hoon, kripya ek second baad phir se boliye.",
                "Ami ektu notun connection set korchi, doya kore ek second por abar bolun.",
                "I am switching to a fresh connection right now. Please ask again in a second."
            )
            lower.contains("timeout") || lower.contains("timed out") -> pick(
                "Is kaam mein zyada samay lag raha tha, isliye maine suraksha se rok diya.",
                "Ei kaje beshi somoy lagchilo, tai ami surakshai theme gechi.",
                "This took longer than expected, so I paused safely."
            )
            else -> pick(
                "Maaf kijiye, yeh kaam abhi poora nahi ho saka. Kya aap thoda aur bata sakte hain ki aap kya chahte hain?",
                "Dukhito, ei kajta ekhono shesh hoyni. Apni ki ektu bole deben thik ki korte hobe?",
                "Sorry, I could not finish that just yet. Could you tell me a bit more about what you need?"
            )
        }
    }
}
