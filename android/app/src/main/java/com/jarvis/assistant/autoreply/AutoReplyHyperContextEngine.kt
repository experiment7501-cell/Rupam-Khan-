package com.jarvis.assistant.autoreply

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.data.ContactAliasRecord
import com.jarvis.assistant.data.ContactMatchKind
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.ContactResolver
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.MemoryRecallEngine
import com.jarvis.assistant.data.UnicodeFancyFontNormalizer
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

enum class InferredSenderGender(val wireValue: String) {
    MALE("male"),
    FEMALE("female"),
    UNKNOWN_OR_UNISEX("unknown_or_unisex")
}

data class SanitizedSenderIdentity(
    val cleanFirstName: String = "",
    val inferredGender: InferredSenderGender = InferredSenderGender.UNKNOWN_OR_UNISEX,
    val preferredAddressRoman: String = "",
    val preferredAddressBangla: String = ""
)

enum class RelationshipTier(val wireValue: String, val legacyValue: String) {
    CLOSE_FAMILY("close_family", "family"),
    CLOSE_FRIEND("close_friend", "friend"),
    COLLEAGUE_WORK("colleague_work", "work"),
    ACQUAINTANCE("acquaintance", "friend"),
    UNKNOWN("unknown", "unknown")
}

enum class PronounRegister(val wireValue: String) {
    INFORMAL_TU_TUI("informal_tu_tui"),
    CASUAL_TUM_TUMI("casual_tum_tumi"),
    FORMAL_AAP_APNI("formal_aap_apni"),
    ENGLISH_CASUAL("english_casual"),
    ENGLISH_FORMAL("english_formal")
}

enum class ConversationStage(val wireValue: String) {
    FRESH_OPENING("fresh_opening"),
    ACTIVE_FOLLOWUP("active_followup"),
    ONGOING_MULTITURN("ongoing_multiturn")
}

data class LiveDeviceSituation(
    val isScreenOn: Boolean = false,
    val isDeviceLocked: Boolean = true,
    val isInVoiceOrVoipCall: Boolean = false,
    val isMediaPlaying: Boolean = false,
    val isDndOrSilent: Boolean = false,
    val batteryPercent: Int = -1,
    val isCharging: Boolean = false,
    val foregroundActivityCategory: String = "idle",
    val localTimeLabel: String = "",
    val circadianPhase: String = "daytime",
    val derivedSituationHint: String = "",
    val sensorContext: SensorContextSnapshot? = null
)

data class PersonalScheduleAndDirectives(
    val upcomingReminders: List<String> = emptyList(),
    val recentUserDirectives: List<String> = emptyList(),
    val recalledMemories: List<String> = emptyList()
)

data class ContactAndStyleProfile(
    val matchedContactName: String = "",
    val matchedNicknames: List<String> = emptyList(),
    val organization: String = "",
    val jobTitle: String = "",
    val contactNotes: String = "",
    val relationshipTier: RelationshipTier = RelationshipTier.UNKNOWN,
    val contactRuleMode: ContactAutoReplyRuleMode? = null,
    val pronounRegister: PronounRegister = PronounRegister.CASUAL_TUM_TUMI,
    val senderEmotion: String = "neutral"
) {
    val legacyRelationship: String get() = relationshipTier.legacyValue
}

data class ThreadArcSnapshot(
    val conversationStage: ConversationStage = ConversationStage.FRESH_OPENING,
    val consecutiveJarvisTurns: Int = 0,
    val minutesSinceLastTurn: Long = -1L,
    val shouldSkipAssistantIntro: Boolean = false,
    val timestampedHistory: List<String> = emptyList(),
    val crossAppSignals: List<String> = emptyList()
)

data class AutoReplyHyperContext(
    val deviceSituation: LiveDeviceSituation = LiveDeviceSituation(),
    val scheduleAndDirectives: PersonalScheduleAndDirectives = PersonalScheduleAndDirectives(),
    val contactProfile: ContactAndStyleProfile = ContactAndStyleProfile(),
    val threadArc: ThreadArcSnapshot = ThreadArcSnapshot()
) {
    /**
     * Builds a privacy-scoped, grounded context dossier for Gemini reasoning.
     * Enforces Relationship-Tier Privacy Firewall: unknown senders NEVER receive private
     * reminders, personal chat directives, private memories, or foreground app details.
     */
    fun buildPrivacyScopedPromptDossier(config: UserPersonalizationConfig): String {
        val tier = contactProfile.relationshipTier
        val allowPersonalContext = tier == RelationshipTier.CLOSE_FAMILY ||
            tier == RelationshipTier.CLOSE_FRIEND ||
            tier == RelationshipTier.ACQUAINTANCE
        val allowWorkSafeContext = allowPersonalContext || tier == RelationshipTier.COLLEAGUE_WORK

        return buildString {
            append("HYPER-AWARENESS CONTEXT DOSSIER (100% GROUNDED — NEVER INVENT FACTS OUTSIDE THIS BLOCK):\n")
            append("- Local Time & Circadian Phase: ${deviceSituation.localTimeLabel} (${deviceSituation.circadianPhase})\n")
            append("- Configured User Availability: ${config.groundedStatusSummary}\n")

            // Layer 1: Live Device Situation (privacy-scoped)
            val safeLiveCues = mutableListOf<String>()
            if (deviceSituation.isInVoiceOrVoipCall) {
                safeLiveCues.add("User is currently on an active phone/VoIP call")
            }
            if (deviceSituation.isDndOrSilent) {
                safeLiveCues.add("Phone is in Do Not Disturb / Silent mode")
            }
            if (allowPersonalContext) {
                when (deviceSituation.foregroundActivityCategory) {
                    "driving_navigation" -> safeLiveCues.add("User is actively using navigation/maps (likely driving or commuting)")
                    "gaming" -> safeLiveCues.add("User is currently playing a game on phone")
                    "video_streaming" -> safeLiveCues.add("User is watching a video/stream")
                    "camera" -> safeLiveCues.add("User is currently using the camera")
                    "work_productivity" -> safeLiveCues.add("User is focused inside a work/study app")
                }
                if (deviceSituation.isDeviceLocked) {
                    safeLiveCues.add("Phone screen is locked / away")
                }
                if (deviceSituation.batteryPercent in 1..15 && !deviceSituation.isCharging) {
                    safeLiveCues.add("Phone battery is very low (${deviceSituation.batteryPercent}%)")
                } else if (deviceSituation.isCharging && deviceSituation.isDeviceLocked) {
                    safeLiveCues.add("Phone is plugged in charging while locked")
                }
            } else if (deviceSituation.isDeviceLocked) {
                safeLiveCues.add("User is currently away from phone")
            }
            val sensorHint = if (allowPersonalContext) {
                deviceSituation.sensorContext?.toSoftPromptHint().orEmpty()
            } else {
                val snap = deviceSituation.sensorContext
                if (snap != null &&
                    snap.enabled &&
                    snap.deviceAudioState == SensorDeviceAudioState.ON_VOICE_OR_VOIP_CALL
                ) {
                    "Soft hardware telemetry (unconfirmed hint only; NEVER overrides configured AvailabilityStatus): Phone/VoIP call audio active"
                } else {
                    ""
                }
            }
            if (sensorHint.isNotBlank()) {
                safeLiveCues.add(sensorHint)
            }
            if (safeLiveCues.isNotEmpty()) {
                append("- Live Device Situation: ${safeLiveCues.joinToString("; ")}\n")
            }
            if (config.availabilityStatus == AvailabilityStatus.CUSTOM) {
                if (config.customBusyMessage.isBlank()) {
                    append("- Custom Mode Neutrality Rule: Custom status note is empty — keep status neutral ('away from the phone') and NEVER invent meetings, sleeping, or driving.\n")
                } else {
                    append("- Custom Mode Neutrality Rule: Keep strictly to the user's custom status note ('${config.customBusyMessage.trim()}') and NEVER invent or override it with meetings, sleeping, or driving.\n")
                }
            }

            // Layer 3: Contact Relationship & Linguistic Style Profile
            val contactDesc = buildString {
                if (contactProfile.matchedContactName.isNotBlank()) {
                    append(contactProfile.matchedContactName)
                    if (contactProfile.matchedNicknames.isNotEmpty()) {
                        append(" (Nicknames: ${contactProfile.matchedNicknames.joinToString(", ")})")
                    }
                    if (contactProfile.jobTitle.isNotBlank() || contactProfile.organization.isNotBlank()) {
                        val roleStr = listOf(contactProfile.jobTitle, contactProfile.organization)
                            .filter { it.isNotBlank() }
                            .joinToString(" @ ")
                        append(" [$roleStr]")
                    }
                } else {
                    append("Not matched in Vault Contacts")
                }
            }
            append("- Sender Profile: $contactDesc | Relationship Tier: ${tier.wireValue} | Pronoun/Formality Register: ${contactProfile.pronounRegister.wireValue} | Detected Sender Emotion: ${contactProfile.senderEmotion}\n")
            if (contactProfile.contactRuleMode == ContactAutoReplyRuleMode.ALWAYS_ALLOW) {
                append("- Contact Priority: VIP Always-Reply Contact\n")
            }
            if (contactProfile.contactNotes.isNotBlank() && allowWorkSafeContext) {
                append("- Saved Contact Notes: ${contactProfile.contactNotes.take(180)}\n")
            }

            // Layer 4: Multi-Turn Conversation Stage & Cross-App Signals
            append("- Conversation Stage: ${threadArc.conversationStage.wireValue}")
            if (threadArc.minutesSinceLastTurn >= 0L) {
                append(" (last turn ${threadArc.minutesSinceLastTurn}m ago)")
            }
            append(" | Consecutive JARVIS Replies Already Sent Here: ${threadArc.consecutiveJarvisTurns}\n")
            if (threadArc.shouldSkipAssistantIntro) {
                append("- CONTINUITY RULE (CRITICAL): You ALREADY introduced yourself as ${config.assistantName} earlier in this active chat! DO NOT re-introduce yourself again ('Main unka assistant JARVIS bol raha hoon'). Continue the conversation naturally and directly.\n")
            } else {
                append("- INTRO RULE: Briefly and naturally introduce yourself as ${config.assistantName} (assistant for ${config.formattedUserTitle}) while directly answering their specific message.\n")
            }
            if (threadArc.crossAppSignals.isNotEmpty() && allowWorkSafeContext) {
                append("- Cross-App Signals from Same Sender: ${threadArc.crossAppSignals.joinToString("; ")}\n")
            }

            // Layer 2: Personal Schedule, Recent User Directives & Semantic Memories (Privacy-Scoped)
            if (allowPersonalContext && scheduleAndDirectives.recentUserDirectives.isNotEmpty()) {
                append("- User's Recent Live Directives to ${config.assistantName} (last 2h):\n")
                scheduleAndDirectives.recentUserDirectives.forEach { d ->
                    append("  * $d\n")
                }
            }
            if (allowWorkSafeContext && scheduleAndDirectives.upcomingReminders.isNotEmpty()) {
                append("- User's Upcoming Schedule / Reminders (next 12h — share only high-level availability unless sender is close family/friend asking about timing):\n")
                scheduleAndDirectives.upcomingReminders.forEach { r ->
                    append("  * $r\n")
                }
            }
            if (allowWorkSafeContext && scheduleAndDirectives.recalledMemories.isNotEmpty()) {
                append("- Grounded User Memories:\n")
                scheduleAndDirectives.recalledMemories.forEach { m ->
                    append("  * $m\n")
                }
            }
            if (!allowWorkSafeContext) {
                append("- PRIVACY FIREWALL ACTIVE (Unknown Sender): Share ONLY safe general availability. NEVER disclose personal reminders, specific location, private memories, or phone activity.\n")
            }
        }.trimEnd()
    }
}

/**
 * 6-Layer Context Hyper-Awareness Assembler, Pure-Emoji Filter, and Resilient Multi-Intent
 * Local Auto-Reply Engine for JARVIS Android Message Auto-Reply.
 */
object AutoReplyHyperContextEngine {

    private val PURE_EMOJI_WRAPPER_REGEX = Regex(
        "^(?:(?:.{1,45}?\\s+)?replied\\s+to\\s+(?:your|the|a)\\s+(?:message|story|status(?:\\s+update)?)\\s*[:\\-–—]\\s*|[\"“][^\"”]{1,120}[\"”]\\s*[:\\-–—]?\\s*|↩️?\\s*)",
        RegexOption.IGNORE_CASE
    )

    private val NAVIGATION_PACKAGES = setOf(
        "com.google.android.apps.maps",
        "com.waze",
        "com.ubercab.driver",
        "com.olacabs.oladriver"
    )

    private val GAMING_KEYWORDS = listOf(
        "pubg", "bgmi", "imobile", "freefire", "codm", "callofduty", "minecraft",
        "roblox", "clash", "brawlstars", "genshin", "valorant", "ea.gp", "supercell", "gameloft"
    )

    private val VIDEO_PACKAGES = setOf(
        "com.google.android.youtube",
        "com.netflix.mediaclient",
        "com.amazon.avod.thirdpartyclient",
        "in.startv.hotstar",
        "com.jio.media.ondemand",
        "com.mxtech.videoplayer.ad",
        "org.videolan.vlc"
    )

    private val WORK_PACKAGES = setOf(
        "com.microsoft.teams",
        "us.zoom.videomeetings",
        "com.google.android.apps.meetings",
        "com.Slack",
        "com.google.android.apps.docs",
        "com.google.android.apps.docs.editors.docs",
        "com.google.android.apps.docs.editors.sheets",
        "com.notion.id",
        "com.github.android",
        "com.google.android.gm"
    )

    private val threadLanguageMemory = ConcurrentHashMap<String, String>()

    @JvmStatic
    fun normalizeThreadLanguageKey(threadKey: String?): String =
        threadKey?.trim()?.lowercase(Locale.ROOT)?.replace(Regex("\\s+"), " ").orEmpty()

    @JvmStatic
    fun rememberThreadLanguage(threadKey: String?, language: String) {
        val cleanKey = normalizeThreadLanguageKey(threadKey)
        val cleanLang = language.trim().lowercase(Locale.ROOT)
        if (cleanKey.isNotEmpty() && cleanLang in setOf("bangla", "benglish", "hinglish", "english")) {
            threadLanguageMemory[cleanKey] = cleanLang
            if (threadLanguageMemory.size > 300) {
                val oldestKey = threadLanguageMemory.keys.firstOrNull()
                if (oldestKey != null) threadLanguageMemory.remove(oldestKey)
            }
        }
    }

    @JvmStatic
    fun getRememberedThreadLanguage(threadKey: String?): String? {
        val cleanKey = normalizeThreadLanguageKey(threadKey)
        return if (cleanKey.isEmpty()) null else threadLanguageMemory[cleanKey]
    }

    @JvmStatic
    fun clearThreadLanguageCache() {
        threadLanguageMemory.clear()
    }

    // -------------------------------------------------------------------------
    // Bot / AI / Official System Account Guard
    // -------------------------------------------------------------------------

    private val BLOCKED_BOT_OR_OFFICIAL_EXACT = setOf(
        "meta ai", "whatsapp", "whatsapp business", "instagram", "google", "google messages",
        "myjio", "jio", "airtel", "airtel thanks", "vi", "bsnl", "paytm", "phonepe",
        "google pay", "gpay", "amazon", "amazon pay", "flipkart", "swiggy", "zomato",
        "hdfc", "hdfc bank", "sbi", "state bank of india", "icici", "icici bank",
        "axis", "axis bank", "kotak", "kotak bank", "telegram", "snap ai", "my ai",
        "chatgpt", "openai", "copilot", "microsoft copilot", "gemini", "perplexity",
        "claude", "truecaller", "uber", "ola", "irctc", "myntra", "meesho", "cred",
        "zerodha", "groww", "facebook", "messenger", "linkedin", "twitter", "snapchat",
        "youtube", "netflix", "spotify", "blinkit", "zepto", "instamart", "bigbasket",
        "dominos", "bookmyshow", "makemytrip", "redbus", "rapido", "porter", "delhivery",
        "bluedart", "ekart", "nykaa", "ajio", "bajaj finserv", "lic", "epfo", "uidai"
    )

    private val BLOCKED_BOT_OR_OFFICIAL_SUFFIX_REGEX = Regex(
        "(?:^|\\s)(?:ai|bot|support|official|care|helpdesk|alerts?|updates?|team|services?|bank|notifications?|noreply|no-reply|info|concierge)$",
        RegexOption.IGNORE_CASE
    )

    /**
     * Strictly blocks AI assistants, chatbots, platform accounts, telecom/bank/delivery senders,
     * and official/support accounts (e.g. `Meta AI`, `WhatsApp`, `Instagram`, `Google`, `MyJio`,
     * `Airtel`, or names ending with ` AI` / ` Bot` / ` Support` / ` Official`).
     */
    @JvmStatic
    fun isBotOrOfficialSystemAccount(senderName: String?): Boolean {
        val raw = senderName?.trim().orEmpty()
        if (raw.isEmpty()) return false
        val nfkc = runCatching { Normalizer.normalize(raw, Normalizer.Form.NFKC) }.getOrDefault(raw).trim()
        if (AUTOMATED_SENDER_ID_REGEX.matches(nfkc)) return true

        val lowerRaw = nfkc.lowercase(Locale.ROOT)
        if (lowerRaw.contains("noreply") || lowerRaw.contains("no-reply")) return true

        // Strip decorative emojis/checkmarks/symbols to normalize e.g. "Meta AI ✨" or "WhatsApp ✅"
        val normalized = buildString(nfkc.length) {
            var i = 0
            while (i < nfkc.length) {
                val cp = nfkc.codePointAt(i)
                val charCount = Character.charCount(cp)
                when {
                    (cp in 'A'.code..'Z'.code) || (cp in 'a'.code..'z'.code) ||
                        (cp in '0'.code..'9'.code) || cp == '-'.code -> appendCodePoint(cp)
                    Character.isWhitespace(cp) || cp == '_'.code -> append(' ')
                    else -> append(' ')
                }
                i += charCount
            }
        }.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

        if (normalized.isEmpty()) return false
        if (normalized in BLOCKED_BOT_OR_OFFICIAL_EXACT) return true
        if (BLOCKED_BOT_OR_OFFICIAL_SUFFIX_REGEX.containsMatchIn(normalized)) return true
        if (normalized.startsWith("meta ai ") || normalized.startsWith("whatsapp ") ||
            normalized.startsWith("instagram ") || normalized.startsWith("google ") ||
            normalized.startsWith("myjio ") || normalized.startsWith("airtel ")
        ) {
            return true
        }
        return false
    }

    /**
     * Strictly detects pure emoji messages (e.g. "😂😂", "👍", "❤️🔥") and emoji-only replies
     * (e.g. "Replied to your message: 😂", "\"ok\" 👍") so Auto-Reply ignores them cleanly
     * with ZERO reply and ZERO draft.
     * Any message containing at least one meaningful letter or digit returns false.
     */
    @JvmStatic
    fun isPureEmojiOrEmojiOnlyReply(rawMessage: String?): Boolean {
        val trimmed = rawMessage?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        val lines = trimmed.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return false
        return lines.all { isSingleLinePureEmoji(it) }
    }

    private fun isSingleLinePureEmoji(line: String): Boolean {
        var stripped = line
            .replace(Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFE0E\\uFE0F\\uFEFF\\u20E3]"), "")
            .trim()
        if (stripped.isEmpty()) return false

        // Strip common notification reply/quote prefixes like `Replied to your message: 😂` or `"hi" 👍`
        val withoutWrapper = PURE_EMOJI_WRAPPER_REGEX.replace(stripped, "").trim()
        if (withoutWrapper.isNotEmpty() && withoutWrapper != stripped) {
            stripped = withoutWrapper
        }

        // Check if there is any alphanumeric letter or digit (except keycap digits paired with emoji)
        var hasLetterOrDigit = false
        var hasEmojiOrSymbol = false
        var i = 0
        while (i < stripped.length) {
            val cp = stripped.codePointAt(i)
            val charCount = Character.charCount(cp)
            val type = Character.getType(cp)
            when {
                // Skip emoji modifier skin tones & flag/tag sequences (not letters/digits)
                cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F -> hasEmojiOrSymbol = true
                Character.isLetterOrDigit(cp) -> hasLetterOrDigit = true
                isEmojiCodePoint(cp, type) -> hasEmojiOrSymbol = true
            }
            i += charCount
        }
        if (hasLetterOrDigit) return false
        return hasEmojiOrSymbol
    }

    private fun isEmojiCodePoint(cp: Int, type: Int): Boolean {
        if (type == Character.OTHER_SYMBOL.toInt()) return true
        return cp in 0x1F000..0x1FAFF ||
            cp in 0x1F3FB..0x1F3FF ||
            cp in 0x2600..0x27BF ||
            cp in 0x2300..0x23FF ||
            cp in 0x2B00..0x2BFF ||
            cp == 0x2764 ||
            cp == 0x2665 ||
            cp == 0x203C ||
            cp == 0x2049
    }

    // -------------------------------------------------------------------------
    // NFKC Unicode Sender Name Sanitizer & Gender-Aware Respectful Honorifics
    // -------------------------------------------------------------------------

    private val AUTOMATED_SENDER_ID_REGEX = Regex("^[A-Za-z]{2}-[A-Za-z0-9]{3,}$")
    private val HONORIFIC_PREFIX_WORDS = setOf(
        "mr", "mrs", "ms", "miss", "dr", "er", "prof", "sir", "madam", "maam", "shri", "smt", "sk", "md"
    )
    private val NON_HUMAN_HANDLE_TOKENS = setOf(
        "official", "real", "gamer", "gaming", "yt", "youtube", "insta", "king", "queen", "boss",
        "admin", "bot", "info", "team", "support", "help", "service", "dark", "rider", "shadow",
        "killer", "devil", "angel", "lover", "memes", "meme", "status", "editz", "edits", "xx",
        "xxx", "pro", "noob", "cool", "crazy", "toxic", "lonely", "broken", "silent", "mystic",
        "cyber", "tech", "store", "shop", "mart", "news", "studio", "media", "club", "squad",
        "gang", "clan", "legend", "master", "alpha", "beta", "sigma", "wolf", "tiger", "lion",
        "dragon", "phoenix", "ghost", "ninja", "hacker", "coder", "dev", "user", "guest",
        "unknown", "anonymous", "noreply", "bank", "alert", "alerts", "delivery", "courier",
        "updates", "promo", "offers", "boy", "girl", "bro", "sis", "bhai", "dada", "didi"
    )

    private val UNISEX_OR_AMBIGUOUS_NAMES = setOf(
        "kiran", "alex", "sam", "sunny", "rinku", "bittu", "sona", "robin", "jordan", "taylor",
        "casey", "morgan", "riley", "jamie", "jesse", "jessie", "charlie", "chris", "pat", "lee",
        "kai", "sky", "avery", "quinn", "harper", "parker", "rowan", "sage", "blake", "devon",
        "drew", "sasha", "nikki", "nicky", "bobby", "monty", "lucky", "chintu", "mintu", "pintu",
        "babu", "bubai", "babai", "tubai", "pupai", "golu", "sonu", "monu", "ricky", "vicky",
        "honey", "baby", "jaan", "jyoti", "santosh", "shashi", "kamal", "harpreet", "gurpreet",
        "manpreet", "jaspreet", "sukhpreet", "navjot", "harjot", "prabhjot", "parminder",
        "rajinder", "ravinder", "satinder", "amrit", "simran", "gagan", "soumya", "sudipta",
        "suman", "saroj", "riju", "tirtha", "titas", "harsha", "deep", "krishn", "mannu", "tannu"
    )

    private val KNOWN_MALE_NAMES = setOf(
        // Common Bengali & Indian male names (including -a ending male names)
        "kuntal", "rahul", "pritam", "abhishek", "arjun", "subham", "shubham", "rohan", "rohit",
        "amit", "sumit", "ankit", "anirban", "souvik", "sourav", "saurabh", "saurav", "sagnik",
        "sayan", "sayantan", "aritro", "aritra", "arnab", "avik", "ayan", "debanjan", "debayan",
        "deepak", "dipak", "dipankar", "gourab", "gaurav", "indranil", "joydeep", "kaustav",
        "koushik", "kaushik", "mainak", "manish", "mayank", "niladri", "nilanjan", "pankaj",
        "partha", "parth", "piyush", "prabir", "pradeep", "prakash", "pranab", "pranav",
        "prashant", "pratik", "prateek", "prosenjit", "prasenjit", "raj", "rajesh", "rajiv",
        "rajeev", "rakesh", "ramesh", "ranajit", "ranjit", "ravi", "rishabh", "rishav", "ritwik",
        "rupam", "sagar", "sahil", "saikat", "samir", "sameer", "sandeep", "sandip", "sanjay",
        "sanjit", "sanket", "saptarshi", "sarthak", "satyam", "shantanu", "shashank", "shivam",
        "siddharth", "siddhartha", "somnath", "soumen", "subhajit", "subhankar", "subhasis",
        "subho", "subhojit", "subrata", "subroto", "sudip", "sujay", "sujoy", "sukanta", "sumon",
        "sundeep", "sunil", "suprit", "suraj", "sushant", "suvendu", "swagat", "swapnil",
        "tanmay", "tanmoy", "tapan", "tarun", "tathagata", "tushar", "uday", "ujjwal", "utkarsh",
        "utpal", "vaibhav", "varun", "vedant", "vikas", "vikash", "vikram", "vinay", "vineet",
        "vishal", "vivek", "yash", "yogesh", "aarav", "advait", "aditya", "surya", "krishna",
        "raja", "shiva", "rudra", "chandra", "indra", "aniruddha", "akash", "akshay", "alok",
        "aman", "amar", "amitesh", "anand", "aniket", "animesh", "anish", "ansh", "anshuman",
        "anurag", "anupam", "apurba", "arindam", "arkadeep", "arman", "aryan", "ashish", "ashok",
        "ashutosh", "atanu", "avijit", "avinash", "ayush", "bapi", "bharat", "bhaskar", "bibek",
        "bikram", "bipin", "biswajit", "chandan", "chirag", "darshan", "debjit", "dev", "dhruv",
        "dinesh", "divyansh", "ganesh", "gautam", "girish", "gopal", "govind", "gobinda", "harsh",
        "harshit", "hemant", "himanshu", "hrithik", "imran", "ishaan", "ishan", "jagdish", "jai",
        "jay", "jayanta", "jaydeep", "jeet", "jit", "jitendra", "kabir", "kailash", "kalyan",
        "kapil", "karan", "kartik", "keshav", "kishore", "krish", "krishnendu", "kuldeep", "kunal",
        "kushal", "lakshya", "lalit", "lokesh", "madhav", "mahesh", "mahendra", "manas", "manoj",
        "mohan", "mohit", "mukesh", "mustafa", "nabin", "nagesh", "nakul", "naman", "narayan",
        "narendra", "naresh", "naveen", "navin", "neeraj", "nikhil", "nikunj", "nilesh", "niraj",
        "nirmal", "nishant", "nitin", "nitish", "om", "omkar", "palash", "pawan", "prabhat",
        "prabhakar", "pramod", "prem", "puneet", "pushkar", "raghav", "raghu", "rajan", "rajat",
        "rajdeep", "rajendra", "rajkumar", "raju", "ram", "raman", "rana", "ranbir", "randhir",
        "ranveer", "rashid", "ratan", "raunak", "rishi", "rishikesh", "ritesh", "ritik", "roshan",
        "rupesh", "sachin", "salman", "samarth", "sambit", "samrat", "sanatan", "sanjeev",
        "sankalp", "sankar", "satish", "satyajit", "shahrukh", "shailesh", "shankar", "sharad",
        "shaurya", "shekhar", "shiv", "shubh", "shyam", "shyamal", "siddhesh", "sohail", "soham",
        "som", "somesh", "soumik", "srijan", "srikant", "srinivas", "subhash", "subodh",
        "sudhanshu", "sudhir", "suhail", "suhas", "sujit", "sukumar", "surajit", "suresh",
        "surendra", "sushil", "suvro", "swapan", "swarup", "tapash", "tarak", "tejas", "tridib",
        "umesh", "uttam", "vasu", "venkat", "vidit", "vijay", "vinod", "vipin", "vipul", "viraj",
        "virat", "vishnu", "vishwajit", "vishwas", "yuvraj", "zaid", "zain", "hamza", "musa",
        // Common English male names
        "david", "john", "james", "michael", "robert", "william", "richard", "joseph", "thomas",
        "daniel", "matthew", "anthony", "mark", "donald", "steven", "paul", "andrew", "joshua",
        "kenneth", "kevin", "brian", "george", "timothy", "ronald", "edward", "jason", "jeffrey",
        "ryan", "jacob", "gary", "nicholas", "eric", "jonathan", "stephen", "larry", "justin",
        "scott", "brandon", "benjamin", "samuel", "frank", "gregory", "raymond", "alexander",
        "patrick", "jack", "dennis", "jerry", "tyler", "aaron", "adam", "nathan", "henry",
        "douglas", "zachary", "peter", "kyle", "ethan", "noah", "liam", "oliver", "lucas",
        "mason", "logan", "aiden", "sebastian", "jackson", "mateo", "leo", "luke", "gabriel",
        "julian", "isaac", "owen", "caleb", "wyatt", "carter", "dylan", "connor", "evan", "max"
    )

    private val KNOWN_FEMALE_NAMES = setOf(
        // Common Bengali & Indian female names
        "brishti", "sanchari", "priya", "ananya", "riya", "diya", "shreya", "sneha", "puja",
        "pooja", "neha", "nisha", "aisha", "ayesha", "aditi", "aishwarya", "akanksha", "akshara",
        "alisha", "amrita", "anamika", "anchal", "anjali", "anjana", "ankita", "anshika",
        "anushka", "aparna", "arpita", "arushi", "arundhati", "asha", "ashmita", "asmita",
        "atreyee", "avantika", "ayushi", "barnali", "basabi", "bhavna", "bhumika", "bidisha",
        "bipasha", "chaitali", "chandni", "chandrima", "charu", "chitra", "damini", "debjani",
        "debolina", "debashree", "debasree", "deboshree", "deepa", "deepika", "devika",
        "dipanwita", "dipika", "disha", "divya", "dolon", "drishti", "durga", "ekta", "esha",
        "eshani", "fatima", "gargi", "gauri", "gayatri", "geeta", "gita", "gitanjali", "gunjan",
        "harshita", "hema", "himani", "hridita", "indira", "indrani", "ipsita", "ira", "isha",
        "ishani", "ishita", "jahnvi", "janhvi", "jaya", "jayashree", "jayita", "jhilmil",
        "jhumur", "juhi", "kaberi", "kabita", "kajal", "kajol", "kakoli", "kalpana", "kalyani",
        "kamini", "kanika", "kankana", "karishma", "kasturi", "kavita", "kavya", "keya", "khushi",
        "kirti", "koel", "komal", "koyel", "kriti", "kritika", "kumkum", "laboni", "lakshmi",
        "lalita", "lata", "lavanya", "lekha", "lipi", "lipika", "lopamudra", "madhabi", "madhu",
        "madhumita", "madhuri", "mahima", "mahua", "maithili", "maitreyee", "mala", "malabika",
        "malini", "mallika", "mamata", "mamta", "manali", "manasi", "mandira", "manisha", "manju",
        "manjula", "manorama", "mansi", "mausumi", "maya", "mayuri", "medha", "meena", "meenakshi",
        "meera", "megha", "meghna", "meher", "minakshi", "mira", "mishti", "mita", "mitali",
        "mithila", "mohini", "mohua", "moitreyee", "mona", "monalisa", "monica", "monika", "mou",
        "moumita", "mousumi", "mridula", "mrinmoyee", "mukta", "munmun", "muskan", "nabamita",
        "nabanita", "nadia", "naina", "namita", "namrata", "nandini", "nandita", "natasha",
        "navya", "nayana", "neelam", "neelima", "neetu", "nibedita", "nidhi", "niharika", "nikita",
        "nilanjana", "nirmala", "nishita", "nita", "nitasha", "nitya", "nivedita", "oindrila",
        "oishani", "padma", "padmini", "pallabi", "pallavi", "pamela", "papiya", "paramita",
        "paridhi", "parinita", "parmita", "parna", "paromita", "parul", "parvati", "paulomi",
        "payal", "payel", "piali", "pihu", "pinki", "pinky", "piya", "piyali", "poulami",
        "poulomi", "prachi", "pragati", "pragya", "prakriti", "pramita", "pranati", "prarthana",
        "pratibha", "pratiksha", "pratima", "preeti", "prema", "prerana", "prerna", "pritha",
        "priti", "priyanka", "proma", "purnima", "purabi", "purba", "pushpa", "rachana", "rachna",
        "radha", "radhika", "ragini", "raima", "rajashree", "rajeswari", "rajlakshmi",
        "rajnandini", "rakhi", "rakshita", "rama", "ramya", "rani", "ranjana", "ranjita",
        "rashmi", "rasika", "ratna", "raveena", "reema", "reena", "rekha", "renu", "renuka",
        "reshmi", "reva", "revati", "rhea", "richa", "riddhi", "ridhi", "rima", "rimi", "rimjhim",
        "rimpa", "rina", "rini", "rishika", "rishita", "rita", "ritika", "ritu", "rituparna",
        "riyanka", "rohini", "roma", "roshni", "rubina", "ruby", "rucha", "ruchi", "ruchika",
        "ruchira", "ruhi", "rukmini", "ruma", "rumi", "rupa", "rupali", "rupashi", "rupkatha",
        "sabina", "sabita", "sachi", "sadhana", "sagorika", "sahana", "saheli", "sakshi",
        "saloni", "samiksha", "sampriti", "samriddhi", "sana", "sanchita", "sandhya", "sangeeta",
        "sanghamitra", "sangita", "sanjana", "sanjukta", "sanskriti", "santana", "sapna",
        "saptaparni", "sara", "sarah", "sarala", "sarani", "saraswati", "sarbani", "sarika",
        "sarita", "sarmila", "sarmistha", "sarojini", "saswati", "satabdi", "satarupa", "savita",
        "savitri", "sayani", "sayantani", "sayantika", "seema", "shabnam", "shailaja", "shaila",
        "shakuntala", "shalini", "shamita", "shampa", "shanta", "shanti", "sharmila", "sharmistha",
        "shaswati", "sheela", "sheetal", "shefali", "shikha", "shilpa", "shilpi", "shipra",
        "shirsha", "shivangi", "shivani", "shobha", "shrabani", "shraddha", "shravani",
        "shreemoyee", "shreosi", "shrestha", "shreyashi", "shreyasi", "shrijita", "shristi",
        "shriti", "shruti", "shubhangi", "shubhra", "shuchi", "shukla", "shweta", "shyamali",
        "siya", "smita", "smriti", "snehal", "snehalata", "snigdha", "sohini", "soma", "sonali",
        "sonam", "sonia", "soniya", "soumita", "souravi", "sradha", "srabani", "srabanti",
        "sreeja", "sreejita", "sreelekha", "sreemoyee", "sreeparna", "srijani", "srijita",
        "srimoyee", "srishti", "sruti", "stuti", "subhadra", "subhalakshmi", "subhashree",
        "subhra", "suchandra", "sucharita", "sucheta", "suchismita", "suchita", "suchitra",
        "sudakshina", "sudeshna", "sudha", "sudipa", "sugandha", "suhana", "sujata", "sukhada",
        "sukla", "sulagna", "sulakshana", "sulata", "sulekha", "sulochana", "sumana", "sumedha",
        "sumi", "sumita", "sumitra", "sunaina", "sunanda", "sunayana", "sunetra", "sunidhi",
        "sunita", "supriya", "suparna", "surabhi", "suranjana", "surekha", "suruchi", "sushama",
        "sushma", "sushmita", "susmita", "sutapa", "suvarna", "swagata", "swapna", "swarnali",
        "swati", "sweta", "tamanna", "tamasi", "tanaya", "tani", "tania", "tanima", "tanisha",
        "tanishka", "tanushree", "tanusree", "tanvi", "tanya", "tapasi", "tara", "tarana",
        "tarini", "taslima", "tina", "tisha", "titli", "tiyasha", "trina", "trisha", "trishita",
        "tripti", "tulika", "tulsi", "tumpa", "twinkle", "udita", "ujani", "ujjaini", "uma",
        "unnati", "upasana", "urbi", "urmila", "urvashi", "urvi", "usha", "ushashi", "uttara",
        "vaidehi", "vaishali", "vaishnavi", "vamika", "vandana", "vani", "vanita", "varsha",
        "vasudha", "vasundhara", "vedika", "veena", "vibha", "vidhi", "vidya", "vijaya", "vinita",
        "vishakha", "vrinda", "yamini", "yashika", "yashoda", "yasmin", "yukta", "zara", "zoya",
        // Common English female names
        "emily", "emma", "olivia", "sophia", "ava", "isabella", "mia", "charlotte", "amelia",
        "evelyn", "abigail", "ella", "elizabeth", "camila", "luna", "sofia", "scarlett",
        "victoria", "aria", "grace", "chloe", "penelope", "layla", "zoey", "nora", "lily",
        "eleanor", "hannah", "lillian", "addison", "aubrey", "ellie", "stella", "natalie", "zoe",
        "leah", "hazel", "violet", "aurora", "savannah", "audrey", "brooklyn", "bella", "claire",
        "lucy", "anna", "caroline", "emilia", "samantha", "naomi", "elena", "ariana", "allison",
        "gabriella", "alice", "madelyn", "cora", "eva", "autumn", "adeline", "hailey", "gianna",
        "valentina", "isla", "eliana", "ivy", "sadie", "piper", "lydia", "alexa", "josephine",
        "clara", "vivian", "madeline", "julia", "melanie", "katherine", "rachel", "jessica",
        "ashley", "amanda", "stephanie", "jennifer", "lauren", "megan", "nicole", "heather",
        "michelle", "kimberly", "rebecca", "maria", "susan", "margaret", "dorothy", "lisa",
        "nancy", "karen", "betty", "helen", "sandra", "donna", "carol", "ruth", "sharon",
        "laura", "cynthia", "kathleen", "amy", "angela", "shirley", "brenda", "christine",
        "debra", "catherine", "carolyn", "janet", "marie", "diane", "julie", "joyce", "kelly",
        "christina", "joan", "judith", "cheryl", "andrea", "martha", "frances", "gloria", "ann",
        "teresa", "kathryn", "janice", "jean", "judy", "madison", "beverly", "denise", "tammy",
        "irene", "jane", "lori", "marilyn", "danielle", "brittany", "diana", "amber", "kayla",
        "rose", "sophie"
    )

    private val ROMAN_TO_BANGLA_NAME_MAP = mapOf(
        "kuntal" to "কুন্তল",
        "rahul" to "রাহুল",
        "pritam" to "প্রীতম",
        "abhishek" to "অভিষেক",
        "arjun" to "অর্জুন",
        "subham" to "শুভম",
        "shubham" to "শুভম",
        "rohan" to "রোহন",
        "rohit" to "রোহিত",
        "amit" to "অমিত",
        "sumit" to "সুমিত",
        "ankit" to "অঙ্কিত",
        "anirban" to "অনির্বাণ",
        "souvik" to "সৌভিক",
        "sourav" to "সৌরভ",
        "saurabh" to "সৌরভ",
        "sayan" to "সায়ন",
        "arnab" to "অর্ণব",
        "ayan" to "অয়ন",
        "brishti" to "বৃষ্টি",
        "sanchari" to "সঞ্চারী",
        "priya" to "প্রিয়া",
        "ananya" to "অনন্যা",
        "riya" to "রিয়া",
        "diya" to "দিয়া",
        "shreya" to "শ্রেয়া",
        "sneha" to "স্নেহা",
        "puja" to "পূজা",
        "pooja" to "পূজা",
        "neha" to "নেহা",
        "anjali" to "অঞ্জলি",
        "arpita" to "অর্পিতা",
        "moumita" to "মৌমিতা",
        "payel" to "পায়েল",
        "payal" to "পায়েল",
        "sayani" to "সায়নী",
        "ritika" to "ঋতিকা",
        "ishita" to "ঈশিতা",
        "susmita" to "সুস্মিতা",
        "kiran" to "কিরণ",
        "aditya" to "আদিত্য",
        "surya" to "সূর্য",
        "krishna" to "কৃষ্ণ",
        "raja" to "রাজা",
        "shiva" to "শিব"
    )

    private val BANGLA_TO_ROMAN_NAME_MAP = ROMAN_TO_BANGLA_NAME_MAP.entries
        .associate { (roman, bangla) -> bangla to roman } + mapOf(
        "প্রিয়া" to "priya",
        "রিয়া" to "riya",
        "দিয়া" to "diya",
        "শ্রেয়া" to "shreya",
        "সায়ন" to "sayan",
        "অয়ন" to "ayan",
        "সায়নী" to "sayani",
        "পায়েল" to "payel"
    )

    /**
     * Unicode NFKD + Instagram fancy-font sender display name sanitizer:
     * 1. Cross-checks saved Contacts & aliases FIRST (when [matchedContactName] or [context] is available)
     *    so matching contacts greet using the saved contact's first clean word only.
     * 2. Runs non-NFKD Instagram fancy-font transliteration (small-caps, boxed/squared/circled letters,
     *    stylized homoglyphs) + `Normalizer.Form.NFKD` FIRST so stylized letters (e.g. `𝐏𝐑𝐚𝐯𝐚𝐭`,
     *    `𝓟𝓻𝓪𝓿𝓪𝓽`, `𝙿𝚁𝚊𝚟𝚊𝚝`, `❖PRaᴠat❖`, `ᴘʀᴀᴠᴀᴛ`, `🅿🆁🅰🆅🅰🆃`) convert cleanly to standard ASCII.
     * 3. Strips non-Indic combining diacritical marks (`\p{M}`) and decorative symbols/emojis/punctuation
     *    (`[^\p{L}\p{N}\s'-]`) ONLY AFTER normalization, while preserving native Bengali (`\u0980-\u09FF`).
     * 4. Collapses whitespace, extracts the first clean readable word (> 2 chars preferred), normalizes
     *    weird casing (`PRavat` -> `Pravat`, `ROHIT` -> `Rohit`), and returns `""` when empty, purely
     *    numeric, < 2 characters, a sender ID, a non-human handle, or gibberish.
     */
    @JvmStatic
    @JvmOverloads
    fun sanitizeSenderDisplayName(
        rawName: String?,
        context: Context? = null,
        matchedContactName: String? = null
    ): String {
        val raw = rawName?.trim().orEmpty()
        if (raw.isEmpty()) return ""

        // Cross-check saved Contacts / aliases first (always greet with first clean word only)
        val explicitContactFirst = sanitizeRawSenderNameOnly(matchedContactName)
        if (explicitContactFirst.isNotEmpty()) {
            return explicitContactFirst
        }
        if (context != null) {
            val resolvedContact = runCatching {
                val vault = JarvisVaultDatabase.getInstance(context)
                resolveTrustedContactForSender(raw, vault.getAllContacts(), vault.getAllContactAliases())
            }.getOrNull()
            val contactFirst = sanitizeRawSenderNameOnly(resolvedContact?.name)
            if (contactFirst.isNotEmpty()) {
                return contactFirst
            }
        }

        return sanitizeRawSenderNameOnly(raw)
    }

    /**
     * Pure-Kotlin sender sanitizer that cross-checks provided saved [contacts] and [aliases] first
     * and extracts the matched contact's first clean word before falling back to raw sanitization.
     */
    @JvmStatic
    @JvmOverloads
    fun sanitizeSenderDisplayNameWithContacts(
        rawName: String?,
        contacts: List<ContactRecord>,
        aliases: List<ContactAliasRecord> = emptyList()
    ): String {
        val raw = rawName?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val resolvedContact = resolveTrustedContactForSender(raw, contacts, aliases)
        val contactFirst = sanitizeRawSenderNameOnly(resolvedContact?.name)
        if (contactFirst.isNotEmpty()) {
            return contactFirst
        }
        return sanitizeRawSenderNameOnly(raw)
    }

    internal fun resolveTrustedContactForSender(
        rawSender: String,
        contacts: List<ContactRecord>,
        aliases: List<ContactAliasRecord>
    ): ContactRecord? {
        if (rawSender.isBlank() || (contacts.isEmpty() && aliases.isEmpty())) return null

        val cleanQuery = ContactResolver.normalizeText(rawSender)
        val digits = ContactResolver.normalizeDigits(rawSender)
        val isPhoneQuery = digits.length >= 7
        val letterCount = cleanQuery.count { it in 'a'..'z' || it in '\u0900'..'\u09FF' }

        // Prevent 1-char names ("A") or emoji-only senders ("😎🔥") from accidentally matching contacts
        if (!isPhoneQuery && letterCount < 2) return null

        val best = ContactResolver.resolve(rawSender, contacts, aliases).firstOrNull() ?: return null
        val strippedQuery = ContactResolver.stripHonorifics(cleanQuery)
        val strippedLetters = strippedQuery.count { it in 'a'..'z' || it in '\u0900'..'\u09FF' }
        if (!isPhoneQuery && strippedLetters < 2) return null
        val contact = best.contact
        val nameNorm = ContactResolver.normalizeText(contact.name)
        val nickNorms = contact.nicknameList().map { ContactResolver.normalizeText(it) }.filter { it.isNotEmpty() }

        val trusted = when (best.matchKind) {
            ContactMatchKind.PHONE -> isPhoneQuery
            ContactMatchKind.ALIAS -> if (letterCount >= 3) best.score >= 0.90 else best.score >= 0.98
            ContactMatchKind.EXACT -> best.score >= 0.87
            ContactMatchKind.PREFIX -> {
                // Require word-boundary match (e.g. "pravat" -> "pravat das", never "raj" -> "rajesh")
                letterCount >= 3 && best.score >= 0.88 && (
                    nameNorm == strippedQuery ||
                        nameNorm.startsWith("$strippedQuery ") ||
                        nameNorm.split(" ").any { it == strippedQuery } ||
                        nickNorms.any { it == strippedQuery || it.startsWith("$strippedQuery ") }
                    )
            }
            ContactMatchKind.PHONETIC -> letterCount >= 3 && best.score >= 0.89
            ContactMatchKind.FUZZY -> false
        }
        return if (trusted) contact else null
    }

    private fun sanitizeRawSenderNameOnly(rawName: String?): String {
        val raw = rawName?.trim().orEmpty()
        if (raw.isEmpty()) return ""

        // Step 1: Unicode compatibility (NFKD) + Instagram small-caps / boxed fancy-font normalization FIRST
        val nfkd = UnicodeFancyFontNormalizer.normalizeCompatibilityAndFancyFonts(raw)
        // Step 2a: Strip non-Indic combining diacritical marks (\p{M}) & invisible format chars without splitting
        val noMarks = UnicodeFancyFontNormalizer.stripNonIndicCombiningAndInvisibleMarks(nfkd).trim()
        if (noMarks.isEmpty()) return ""
        if (AUTOMATED_SENDER_ID_REGEX.matches(noMarks)) return ""

        // Reject phone numbers, purely numeric strings, or labels with < 2 readable letters
        val digitCount = noMarks.count { it.isDigit() }
        val letterCount = noMarks.count { it in 'A'..'Z' || it in 'a'..'z' || it in '\u0980'..'\u09FF' }
        if (letterCount < 2 || (digitCount >= 5 && digitCount >= letterCount)) return ""

        val hasHandleSyntax = noMarks.contains('_') || digitCount > 0

        // Step 2b: Strip decorative symbols/emojis/punctuation ([^\p{L}\p{N}\s'-]) ONLY AFTER normalization
        val collapsed = UnicodeFancyFontNormalizer.stripDecorativeSymbolsAndCollapseWhitespace(noMarks)
        if (collapsed.isEmpty()) return ""

        val rawTokens = collapsed
            .split(Regex("\\s+"))
            .map { it.trim('\'', '-') }
            .filter { it.isNotEmpty() }
        if (rawTokens.isEmpty()) return ""

        // Skip leading honorific title prefixes (Dr., Mr., Ms., Er.) when followed by a name
        val filteredTokens = rawTokens.dropWhile { tok ->
            tok.lowercase(Locale.ROOT) in HONORIFIC_PREFIX_WORDS && rawTokens.size > 1
        }.ifEmpty { rawTokens }

        if (hasHandleSyntax && filteredTokens.any { tok ->
                val alphaStem = tok.filter { it in 'A'..'Z' || it in 'a'..'z' }.lowercase(Locale.ROOT)
                alphaStem in NON_HUMAN_HANDLE_TOKENS
            }
        ) {
            return ""
        }

        val cleanCandidates = filteredTokens.mapNotNull { token ->
            // Native Bengali first name path (preserves vowel matras in \u0980-\u09FF)
            if (token.any { it in '\u0980'..'\u09FF' }) {
                val bengaliOnly = token.filter { it in '\u0980'..'\u09FF' }
                val normalizedBn = runCatching {
                    Normalizer.normalize(bengaliOnly, Normalizer.Form.NFC)
                }.getOrDefault(bengaliOnly)
                val bengaliLetters = normalizedBn.count { it in '\u0985'..'\u09B9' || it in '\u09DC'..'\u09DF' }
                if (bengaliLetters >= 2 && normalizedBn.length <= 24) {
                    normalizedBn to bengaliLetters
                } else {
                    null
                }
            } else {
                // Latin first name validation: reject purely numeric or digit-mixed handle tokens
                if (token.any { it.isDigit() }) return@mapNotNull null
                if (!token.all { it in 'A'..'Z' || it in 'a'..'z' || it == '\'' || it == '-' }) return@mapNotNull null
                val asciiLetters = token.count { it in 'A'..'Z' || it in 'a'..'z' }
                if (asciiLetters < 2 || token.length > 24) return@mapNotNull null
                val lower = token.lowercase(Locale.ROOT)
                if (lower in NON_HUMAN_HANDLE_TOKENS) return@mapNotNull null
                val alphaOnly = lower.filter { it in 'a'..'z' }
                if (isLikelyGibberishLatinToken(alphaOnly)) return@mapNotNull null
                normalizeWeirdLatinCasing(token) to asciiLetters
            }
        }
        if (cleanCandidates.isEmpty()) return ""

        // Step 3: Extract first clean readable word (> 2 chars preferred), falling back to a valid 2-char name
        val selected = cleanCandidates.firstOrNull { (_, letterLen) -> letterLen > 2 }
            ?: cleanCandidates.firstOrNull { (_, letterLen) -> letterLen >= 2 }
            ?: return ""

        return selected.first
    }

    private fun normalizeWeirdLatinCasing(token: String): String {
        val sb = StringBuilder(token.length)
        var capitalizeNext = true
        for (ch in token) {
            if (ch == '\'' || ch == '-') {
                sb.append(ch)
                capitalizeNext = true
            } else if (capitalizeNext) {
                sb.append(ch.uppercaseChar())
                capitalizeNext = false
            } else {
                sb.append(ch.lowercaseChar())
            }
        }
        return sb.toString()
    }

    private fun isLikelyGibberishLatinToken(lower: String): Boolean {
        if (lower.length < 2) return true
        // All identical characters (e.g. "xxxx", "aaaa")
        if (lower.toSet().size == 1) return true
        // 4+ identical consecutive chars (e.g. "baaaad")
        if (Regex("(.)\\1{3,}").containsMatchIn(lower)) return true
        // Must contain at least one vowel (a, e, i, o, u, y)
        if (lower.none { it in "aeiouy" }) return true
        // 5+ consecutive consonants indicates random keyboard mash (e.g. "xqztpr")
        if (Regex("[bcdfghjklmnpqrstvwxz]{5,}").containsMatchIn(lower)) return true
        return false
    }

    /**
     * Resolves a sanitized first name (cross-checking saved Contacts/aliases first when provided)
     * into a gender-aware respectful address with a strict zero-misgendering fallback:
     * - Clearly male names -> "<FirstName> Sir" / "<BanglaName> স্যার"
     * - Clearly female names -> "<FirstName> Ma'am" / "<BanglaName> ম্যাম"
     * - Unisex, ambiguous, handle, or empty names -> NEVER guesses gender (bare name or "").
     */
    @JvmStatic
    @JvmOverloads
    fun resolveRespectfulSenderIdentity(
        rawName: String?,
        context: Context? = null,
        matchedContactName: String? = null
    ): SanitizedSenderIdentity {
        val cleanFirst = sanitizeSenderDisplayName(
            rawName = rawName,
            context = context,
            matchedContactName = matchedContactName
        )
        if (cleanFirst.isEmpty()) {
            return SanitizedSenderIdentity()
        }

        val isBengaliScript = cleanFirst.any { it in '\u0980'..'\u09FF' }
        val lookupKey = if (isBengaliScript) {
            BANGLA_TO_ROMAN_NAME_MAP[cleanFirst] ?: ""
        } else {
            cleanFirst.lowercase(Locale.ROOT)
        }

        val gender = when {
            lookupKey.isEmpty() -> InferredSenderGender.UNKNOWN_OR_UNISEX
            lookupKey in UNISEX_OR_AMBIGUOUS_NAMES -> InferredSenderGender.UNKNOWN_OR_UNISEX
            lookupKey in KNOWN_MALE_NAMES -> InferredSenderGender.MALE
            lookupKey in KNOWN_FEMALE_NAMES -> InferredSenderGender.FEMALE
            else -> InferredSenderGender.UNKNOWN_OR_UNISEX
        }

        val romanName = if (isBengaliScript) {
            lookupKey.takeIf { it.isNotEmpty() }?.replaceFirstChar { it.titlecase(Locale.ROOT) } ?: cleanFirst
        } else {
            cleanFirst
        }
        val banglaName = if (isBengaliScript) {
            cleanFirst
        } else {
            ROMAN_TO_BANGLA_NAME_MAP[lookupKey] ?: cleanFirst
        }

        val preferredRoman = when (gender) {
            InferredSenderGender.MALE -> "$romanName Sir"
            InferredSenderGender.FEMALE -> "$romanName Ma'am"
            InferredSenderGender.UNKNOWN_OR_UNISEX -> romanName
        }
        val preferredBangla = when (gender) {
            InferredSenderGender.MALE -> "$banglaName স্যার"
            InferredSenderGender.FEMALE -> "$banglaName ম্যাম"
            InferredSenderGender.UNKNOWN_OR_UNISEX -> banglaName
        }

        return SanitizedSenderIdentity(
            cleanFirstName = cleanFirst,
            inferredGender = gender,
            preferredAddressRoman = preferredRoman,
            preferredAddressBangla = preferredBangla
        )
    }

    // -------------------------------------------------------------------------
    // Weighted 4-Way Language & Script Detector (Bangla / Benglish / Hinglish / English)
    // -------------------------------------------------------------------------

    private val STRONG_BENGLISH_TOKENS = setOf(
        "korchis", "korcho", "korchi", "korbo", "korben", "korechi", "korechis", "koreche",
        "bolli", "bolcho", "bolchi", "bolbo", "bolben", "achis", "acho", "ache", "achhe", "achen",
        "acchis", "bhalo", "valo", "lekha", "dekechis", "dekhechis", "dekhechi", "dekhchis",
        "dekhcho", "kothay", "kokhon", "kobe", "hoyeche", "hoyechhe", "hobe", "hobena", "parbo",
        "parchi", "parcho", "parchis", "jabo", "jacchi", "jacchis", "ekhon", "ekhoni", "kemon",
        "kamon", "khobor", "bujhlam", "bujhli", "bujhechi", "bujhcho", "janis", "janina", "jani",
        "lagche", "lagchhe", "pathao", "pathiye", "pathano", "bondhu", "keno", "kano", "tui",
        "tor", "toke", "tumi", "tomar", "tomake", "amar", "amake", "amader", "tomader", "apni",
        "apnar", "apnake", "ektu", "onar", "uni", "tader", "tara", "oder", "kichu", "kichhu",
        "kotha", "bolar", "khawa", "kheyechis", "kheyecho", "kheyechi", "ghum", "ghumacchi",
        "ghumochis", "aschis", "ascho", "asbo", "eshechi", "esheche", "dhonnobad", "nomoshkar",
        "shubho", "subho", "darun", "taratari", "cholo", "cholche", "cholchhe", "porei", "sobar",
        "shob", "notun", "purono", "bari", "barite", "rastay", "bikal", "bikele", "sokal",
        "sokale", "dupur", "dupure", "sondhe", "shondhe", "brishti", "gorom", "bhabchi",
        "bhabchis", "hoyto", "bodhoy", "naki", "nishchoy", "obosshoi", "byasto", "porashona",
        "porikkha", "chuti", "dada", "didi", "mashi", "pishi", "kaka", "boudi", "thakbo",
        "thakben", "thakis", "thako", "theke", "diye", "niye", "hoye", "gele", "gechi", "gelam",
        "gechis", "geche", "gache", "esho", "asho", "eshe", "bolechi", "bolechis", "boleche",
        "shon", "shuno", "shunechi", "bolte", "korte", "jete", "aste", "khete", "dekhte",
        "likhe", "likhchis", "likhcho", "porchi", "porcho", "porchis", "khelchi", "khelchis",
        "khelcho", "khelbo", "kalke", "ajke", "aajke", "porshu", "hyang", "hyan", "thikache",
        "thikase", "nilam", "rakhlam", "janaben", "deben", "rakhbo"
    )

    private val MEDIUM_BENGLISH_TOKENS = setOf(
        "ki", "kore", "ami", "tai", "tobe", "eta", "ota", "seta", "sheta", "jodi", "tahole",
        "tobuo", "kintu", "nijer", "nije", "sathe", "shathe", "shonge", "songe", "moddhe",
        "upore", "pashe", "samne", "shamne", "bochor", "mash", "abar", "aabar", "sob", "pore",
        "aage", "baje", "kaj", "kaje", "mone", "hoy", "bole", "hya"
    )

    private val STRONG_HINGLISH_TOKENS = setOf(
        "kya", "kahan", "kaha", "kaise", "kaisa", "kaisi", "kyun", "kyu", "kab", "kidhar",
        "kitna", "kitne", "kaun", "kisko", "kiska", "kiski", "hain", "hoon", "hun", "raha",
        "rahe", "rahi", "karna", "karo", "karoge", "karunga", "karungi", "kiya", "kiye", "karle",
        "karlo", "batao", "batana", "bolo", "bolna", "bola", "boli", "suno", "dekho", "dekha",
        "dekhi", "dekhte", "bhejo", "bhej", "bhejna", "bheja", "aao", "aana", "aaya", "aayi",
        "aayega", "jao", "jaana", "gaya", "gayi", "jayega", "jaunga", "abhi", "phir", "fir",
        "lekin", "magar", "kyunki", "isliye", "mujhe", "mujhko", "mera", "meri", "mere", "tujhe",
        "tera", "teri", "tere", "tumhe", "tumhara", "tumhari", "aapko", "aapka", "aapki", "aapke",
        "aap", "tum", "hum", "hamara", "hamari", "woh", "voh", "yeh", "yahan", "wahan", "idhar",
        "udhar", "thoda", "bahut", "bohot", "zyada", "jyada", "jaldi", "turant", "theek",
        "accha", "achha", "badhiya", "badiya", "shaam", "subah", "dopahar", "ghar", "kaam",
        "padhai", "khana", "milte", "milna", "milega", "milenge", "chalega", "chaloge", "chalo",
        "rehna", "rehta", "hoga", "hogi", "honge", "hua", "hui", "hue", "nahi", "nhi", "nai",
        "zaroor", "zaroori", "shayad", "bilkul", "sach", "jhooth", "yaad", "baat", "baatein",
        "samajh", "pata", "lagta", "lagti", "chahiye", "sakta", "sakte", "sakti", "paise",
        "paisa", "udhar", "dunga", "dungi", "denge", "lena", "dena", "lijiye", "dijiye",
        "kijiye", "shukriya", "dhanyawad", "namaste", "hai", "kar"
    )

    private val SHARED_INDIC_TOKENS = setOf(
        "bhai", "yaar", "haan", "ha", "na", "ji", "kal", "aaj", "din", "raat", "arey", "arre", "abe", "abey"
    )

    /**
     * Weighted 4-way language & script detector returning one of:
     * `"bangla"` (native Bengali Unicode), `"benglish"` (Romanized Bengali), `"hinglish"`, or `"english"`.
     * Shared words like `bhai`, `yaar`, `ha`, `na` NEVER force Hinglish when Benglish markers are present.
     */
    @JvmStatic
    @JvmOverloads
    fun detectLanguageAndScript(incomingMessage: String, modelHint: String = ""): String {
        val text = incomingMessage.trim()
        // 1. Native Bengali script always maps to native Bangla script replies
        if (text.any { it in '\u0980'..'\u09FF' }) {
            return "bangla"
        }
        // 2. Native Devanagari script maps to Hinglish (Romanized Hindi)
        if (text.any { it in '\u0900'..'\u097F' }) {
            return "hinglish"
        }

        val tokens = text.lowercase(Locale.ROOT)
            .split(Regex("[^a-z]+"))
            .filter { it.isNotEmpty() }

        var benglishScore = 0
        var hinglishScore = 0
        var sharedIndicCount = 0

        for (token in tokens) {
            when {
                token in STRONG_BENGLISH_TOKENS -> benglishScore += 3
                token in MEDIUM_BENGLISH_TOKENS -> benglishScore += 2
                token in STRONG_HINGLISH_TOKENS -> hinglishScore += 3
                token in SHARED_INDIC_TOKENS -> sharedIndicCount += 1
            }
        }

        // High-confidence multi-word Benglish phrases get an extra boost
        val lowerText = text.lowercase(Locale.ROOT)
        if (Regex("\\b(ki\\s+korchis|ki\\s+korcho|ki\\s+bolli|ki\\s+khobor|kemon\\s+achis|kemon\\s+acho|thik\\s+ache|thik\\s+achhe|valo\\s+ache|bhalo\\s+ache|ki\\s+hobe|kothay\\s+achis|kothay\\s+acho)\\b")
                .containsMatchIn(lowerText)
        ) {
            benglishScore += 4
        }

        if (benglishScore > 0 && benglishScore >= hinglishScore) {
            return "benglish"
        }
        if (hinglishScore > benglishScore && hinglishScore > 0) {
            return "hinglish"
        }

        val hint = modelHint.trim().lowercase(Locale.ROOT)
        if (sharedIndicCount > 0) {
            return when {
                hint.contains("beng") || hint == "bn" -> "benglish"
                else -> "hinglish"
            }
        }

        // Pure English fallback (ignore spurious model Hinglish guesses when zero Indic tokens exist)
        return when {
            hint == "bangla" -> "english" // No Bengali script was present in input
            hint.contains("eng") || hint.startsWith("en") -> "english"
            else -> "english"
        }
    }

    /**
     * Thread-aware language & script detector: remembers the last established language per conversation
     * thread (`threadKey`) so short or ambiguous follow-ups (e.g. `"5 mins"`, `"later"`, `"sure"`,
     * `"phone charge"`) NEVER randomly flip a Hinglish/Benglish/Bangla chat into English.
     */
    @JvmStatic
    @JvmOverloads
    fun detectLanguageWithThreadContinuity(
        incomingMessage: String,
        threadKey: String? = null,
        modelHint: String = "",
        threadTurns: List<ThreadConversationTurn> = emptyList(),
        previousJarvisReplies: List<String> = emptyList()
    ): String {
        val text = incomingMessage.trim()
        // 1. Explicit Unicode scripts always win and update thread memory
        if (text.any { it in '\u0980'..'\u09FF' }) {
            rememberThreadLanguage(threadKey, "bangla")
            return "bangla"
        }
        if (text.any { it in '\u0900'..'\u097F' }) {
            rememberThreadLanguage(threadKey, "hinglish")
            return "hinglish"
        }

        val tokens = text.lowercase(Locale.ROOT)
            .split(Regex("[^a-z]+"))
            .filter { it.isNotEmpty() }

        var benglishScore = 0
        var hinglishScore = 0
        var sharedIndicCount = 0
        for (token in tokens) {
            when {
                token in STRONG_BENGLISH_TOKENS -> benglishScore += 3
                token in MEDIUM_BENGLISH_TOKENS -> benglishScore += 2
                token in STRONG_HINGLISH_TOKENS -> hinglishScore += 3
                token in SHARED_INDIC_TOKENS -> sharedIndicCount += 1
            }
        }
        val lowerText = text.lowercase(Locale.ROOT)
        if (Regex("\\b(ki\\s+korchis|ki\\s+korcho|ki\\s+bolli|ki\\s+khobor|kemon\\s+achis|kemon\\s+acho|thik\\s+ache|thik\\s+achhe|valo\\s+ache|bhalo\\s+ache|ki\\s+hobe|kothay\\s+achis|kothay\\s+acho)\\b")
                .containsMatchIn(lowerText)
        ) {
            benglishScore += 4
        }

        if (benglishScore > 0 && benglishScore >= hinglishScore) {
            rememberThreadLanguage(threadKey, "benglish")
            return "benglish"
        }
        if (hinglishScore > benglishScore && hinglishScore > 0) {
            rememberThreadLanguage(threadKey, "hinglish")
            return "hinglish"
        }

        // Resolve prior established language from cache or recent thread turns
        val priorLang = getRememberedThreadLanguage(threadKey)
            ?: inferPriorThreadLanguage(threadTurns, previousJarvisReplies)

        if (sharedIndicCount > 0) {
            val resolved = when {
                priorLang == "benglish" || priorLang == "bangla" -> "benglish"
                priorLang == "hinglish" -> "hinglish"
                modelHint.trim().lowercase(Locale.ROOT).contains("beng") -> "benglish"
                else -> "hinglish"
            }
            rememberThreadLanguage(threadKey, resolved)
            return resolved
        }

        // Short / ambiguous follow-up (<= 4 alphabetic tokens without clear full English sentence):
        // preserve the established thread language so chats never randomly flip to English!
        val isSubstantialEnglishSentence = tokens.size >= 5 ||
            (tokens.size >= 3 && tokens.any {
                it in setOf("are", "were", "have", "has", "will", "would", "could", "should", "please", "what", "when", "where", "why", "how", "because", "about", "going", "coming", "meeting", "tomorrow", "today", "calling")
            })

        if (!isSubstantialEnglishSentence && priorLang != null) {
            rememberThreadLanguage(threadKey, priorLang)
            return priorLang
        }

        val hint = modelHint.trim().lowercase(Locale.ROOT)
        val resolved = when {
            hint == "benglish" || hint == "hinglish" -> if (isSubstantialEnglishSentence) "english" else hint
            else -> "english"
        }
        if (isSubstantialEnglishSentence || priorLang == null) {
            rememberThreadLanguage(threadKey, resolved)
        }
        return resolved
    }

    private fun inferPriorThreadLanguage(
        threadTurns: List<ThreadConversationTurn>,
        previousJarvisReplies: List<String>
    ): String? {
        val recentSenderTexts = threadTurns
            .filter { it.senderRole != "jarvis" }
            .takeLast(6)
            .map { it.messageText }
            .reversed()
        for (msg in recentSenderTexts) {
            val detected = detectLanguageAndScript(msg)
            if (detected == "bangla" || detected == "benglish" || detected == "hinglish") {
                return detected
            }
        }
        for (reply in previousJarvisReplies.takeLast(4).reversed()) {
            val detected = detectLanguageAndScript(reply)
            if (detected == "bangla" || detected == "benglish" || detected == "hinglish") {
                return detected
            }
        }
        return null
    }

    // -------------------------------------------------------------------------
    // Short Low-Signal Acknowledgement, Post-Away Closing, Media/Sticker & Group Filters
    // -------------------------------------------------------------------------

    private val SHORT_LOW_SIGNAL_ACKS = setOf(
        "ok", "okk", "okay", "okey", "okie", "oky", "k", "kk", "hm", "hmm", "hmmm",
        "achha", "achhaa", "accha", "acchaa", "acha", "achaa",
        "thik", "thik ache", "thik achhe", "thik ase", "thikache", "thikase", "thik aache",
        "theek", "theek hai", "thik hai", "theek ache", "thk", "thk hai",
        "done", "noted", "cool", "nice", "fine", "alright", "aight", "all right",
        "got it", "all good", "no rush", "no worries", "no issue", "no issues",
        "np", "no problem", "no prob", "sounds good", "fair enough", "understood",
        "yup", "yep", "yeah", "ya", "yes", "haan", "ha", "han", "hyan", "hya", "hyang",
        "ji", "ji sir", "ok sir", "ok bhai", "ok bro", "ok dada", "ok yaar", "okay bro", "okay bhai",
        "sure", "welcome", "wc", "youre welcome", "your welcome",
        "thanks", "thank you", "thank u", "thx", "ty", "tnx", "tx", "shukriya", "dhonnobad", "thanks a lot", "thank you so much",
        "lol", "lmao", "haha", "hehe", "hihi", "xd", "great", "awesome", "perfect",
        "sahi", "sahi hai", "bhalo", "valo", "besh", "oh", "ohh", "oho", "bye", "ok bye", "good night", "gn",
        "acha thik ache", "acha thik hai", "acha theek hai", "acha theek ache",
        "accha thik ache", "accha thik hai", "accha theek hai", "accha theek ache",
        "achha thik hai", "achha thik ache", "achha theek hai", "achha theek ache",
        "theek hai bhai", "thik hai bhai", "theek hai bro", "thik hai bro", "theek hai ji", "thik hai ji",
        "theek hai yaar", "thik hai yaar", "theek hai sir", "thik hai sir",
        "thik ache dada", "thik ache bhai", "thik ache bro", "acha bhai", "accha bhai", "achha bhai",
        "acha bro", "accha bro", "achha bro", "acha ji", "accha ji", "achha ji", "acha yaar", "accha yaar",
        "acha theek hai bhai", "acha thik hai bhai", "accha theek hai bhai", "accha thik hai bhai",
        "achha theek hai bhai", "achha thik hai bhai", "acha theek hai bro", "acha thik hai bro",
        "acha thik ache dada", "accha thik ache dada", "acha thik ache bhai", "accha thik ache bhai",
        "chalo theek hai", "chalo thik hai", "chalo theek hai bhai", "chalo thik hai bhai",
        "acha ok", "accha ok", "achha ok", "ok done", "ok noted", "kk done", "okk done",
        "hmm ok", "hmm thik ache", "hmm theek hai", "hmm thik hai", "ok cool", "ok fine",
        "ok thanks", "okay thanks", "ok thank you", "all good thanks", "all good thank you",
        "got it thanks", "got it thank you", "no rush thanks", "no worries thanks", "cool thanks", "nice thanks",
        "ok jarvis", "okay jarvis", "got it jarvis", "thanks jarvis", "thank you jarvis",
        "all good jarvis", "no rush jarvis", "cool jarvis", "alright jarvis",
        "acha jarvis", "accha jarvis", "achha jarvis", "thik hai jarvis", "theek hai jarvis", "thik ache jarvis",
        // Native Bengali short acks
        "ওকে", "ঠিক আছে", "আচ্ছা", "হুঁ", "হুম", "হ্যাঁ", "ধন্যবাদ", "বেশ", "ভালো", "দারুণ", "ডান", "বুঝলাম"
    )

    private val TRAILING_ACK_VOCATIVES = setOf(
        "bhai", "bro", "ji", "yaar", "sir", "maam", "madam", "dada", "didi",
        "boss", "buddy", "broo", "bhaiya", "dost", "bondhu", "jarvis"
    )

    private val AWAY_NOTICE_MARKERS = listOf(
        "away from the phone", "phone se thoda door", "phone theke ektu dure",
        "ফোন থেকে একটু দূরে", "busy", "ব্যস্ত", "drive", "driving", "ড্রাইভ",
        "call pe hain", "call-e achen", "কলে আছেন", "resting", "বিশ্রাম",
        "padhai", "studying", "পড়াশোনায়", "game", "গেম",
        "i'm jarvis", "this is jarvis", "main jarvis", "ami jarvis", "আমি jarvis",
        "free hote hi", "free holei", "once free", "when he's free", "as soon as free", "ফ্রি হলেই"
    )

    private val CLOSING_LOOP_PATTERNS = listOf(
        Regex("^(?:ok|okay|okk|k|kk|acha|accha|achha|achhaa|thik|theek|thik hai|theek hai|thik ache|theek ache|chalo|alright|cool|sure|haan|ha|ji|hm|hmm)?[\\s,]*(?:got it|all good|no rush|no worries|no problem|np|sounds good|take your time|whenever (?:he is|hes|he's|free)|tell him i said hi|say hi to him|convey my regards|pass it on|let him know|bata dena|bol dena|janiye dio|janiye diyo|pore kotha hobe|baad mein baat karenge|talk later|catch up later|thanks|thank you|thx|ty|shukriya|dhonnobad|bye|take care|thik hai|theek hai|thik ache|theek ache|sahi hai|done|noted|fine|alright|cool|okay|ok)[\\s,!.]*(?:jarvis|bro|bhai|bhaiya|yaar|ji|sir|ma'?am|madam|dada|didi|boss|buddy|bondhu|thanks|thank you|thx|ok|okay|too)*[\\s!.]*$", RegexOption.IGNORE_CASE),
        Regex("^(?:thanks|thank you|thx|ty|got it|ok|okay|alright|cool|all good|no rush|no worries|bye|take care|acha|accha|achha|thik hai|theek hai|thik ache|theek ache|shukriya|dhonnobad)[\\s,!.]*(?:jarvis|assistant|bhai|bro|ji|yaar|sir|dada|didi)[\\s,!.]*(?:thanks|thank you|no rush|all good|take care|bye|bro|bhai|ji|yaar|sir)?[\\s!.]*$", RegexOption.IGNORE_CASE)
    )

    @JvmStatic
    fun hasRecentAwayNoticeFromJarvis(
        previousJarvisReplies: List<String> = emptyList(),
        threadTurns: List<ThreadConversationTurn> = emptyList(),
        assistantName: String = "JARVIS"
    ): Boolean {
        val jarvisTexts = buildList {
            previousJarvisReplies.takeLast(6).forEach { add(it) }
            threadTurns.filter { it.senderRole == "jarvis" }.takeLast(6).forEach { add(it.messageText) }
        }
        if (jarvisTexts.isEmpty()) return false
        val lowerAssistant = assistantName.trim().lowercase(Locale.ROOT).ifEmpty { "jarvis" }
        return jarvisTexts.any { txt ->
            val lower = txt.lowercase(Locale.ROOT)
            lower.contains(lowerAssistant) || AWAY_NOTICE_MARKERS.any { lower.contains(it) }
        }
    }

    /**
     * Zero-cost loop-closing guard: once JARVIS has already delivered an away notice in the active thread,
     * blocks follow-ups that simply thank/acknowledge JARVIS or close the conversation loop
     * (e.g. `"Got it, JARVIS"`, `"All good, thanks"`, `"No rush"`, `"Tell him I said hi"`, `"Acha theek hai bhai"`).
     * Never blocks genuine new questions (messages with `?` or interrogative words).
     */
    @JvmStatic
    @JvmOverloads
    fun isPostAwayClosingOrThanksForJarvis(
        rawMessage: String?,
        assistantName: String = "JARVIS",
        previousJarvisReplies: List<String> = emptyList(),
        threadTurns: List<ThreadConversationTurn> = emptyList()
    ): Boolean {
        val trimmed = rawMessage?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        if (trimmed.contains('?')) return false
        if (!hasRecentAwayNoticeFromJarvis(previousJarvisReplies, threadTurns, assistantName)) {
            return false
        }
        if (isShortLowSignalAcknowledgement(trimmed)) return true

        val normalized = trimmed
            .replace(Regex("[\\u200B-\\u200F\\uFE0E\\uFE0F]"), "")
            .replace(Regex("[^\\p{L}\\p{N}\\s,'!.]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (normalized.length > 90) return false

        val lower = normalized.lowercase(Locale.ROOT)
        // Never treat messages containing question keywords as closing acknowledgements
        if (Regex("\\b(kya|kab|kahan|kidhar|kyu|kyun|kaise|kitna|kitne|kaun|kobe|kothay|keno|kemon|ki|when|where|why|how|what|who|which|can you|could you|will he|is he)\\b")
                .containsMatchIn(lower)
        ) {
            return false
        }
        val cleanAssistant = assistantName.trim().lowercase(Locale.ROOT).ifEmpty { "jarvis" }
        val replacedAssistant = if (cleanAssistant != "jarvis") {
            lower.replace(cleanAssistant, "jarvis")
        } else {
            lower
        }
        if (CLOSING_LOOP_PATTERNS.any { it.matches(replacedAssistant) }) {
            return true
        }
        // Directly thanking or acknowledging JARVIS in a short closing message
        val mentionsJarvis = replacedAssistant.contains("jarvis")
        val hasClosingWord = Regex("\\b(thanks|thank you|thx|ty|got it|all good|no rush|no worries|ok|okay|alright|cool|sure|noted|bye|take care|acha|accha|achha|thik|theek|shukriya|dhonnobad|tell him|let him know|bata dena|bol dena)\\b")
            .containsMatchIn(replacedAssistant)
        return mentionsJarvis && hasClosingWord && replacedAssistant.split(' ').size <= 10
    }

    private val MEDIA_STICKER_CALL_PLACEHOLDER_PATTERNS = listOf(
        Regex("^(?:photo|image|picture|video|gif|sticker|audio|voice\\s+message|voice\\s+note|document|file|contact|location|live\\s+location|poll|reel|story)(?:\\s*\\(\\d+:\\d+\\))?\\.?$", RegexOption.IGNORE_CASE),
        Regex("^(?:sent|shared|forwarded)\\s+(?:a\\s+|an\\s+|you\\s+a\\s+|you\\s+an\\s+)?(?:photo|image|picture|video|gif|sticker|audio|voice\\s+message|voice\\s+note|reel|post|story|clip|attachment|file|document|contact|location|link)(?:\\s+with\\s+you)?\\.?$", RegexOption.IGNORE_CASE),
        Regex("^(?:missed\\s+(?:voice|video|group)?\\s*call|incoming\\s+(?:voice|video)\\s+call|ongoing\\s+(?:voice|video)\\s+call|call\\s+ended|video\\s+call|voice\\s+call)\\.?$", RegexOption.IGNORE_CASE),
        Regex("^(?:reacted|liked|loved|laughed\\s+at|emphasized|disliked|questioned)\\b.*$", RegexOption.IGNORE_CASE),
        Regex("^(?:this\\s+message\\s+was\\s+deleted|you\\s+deleted\\s+this\\s+message|message\\s+deleted|waiting\\s+for\\s+this\\s+message)\\.?$", RegexOption.IGNORE_CASE),
        Regex("^\\d+\\s+(?:photos|videos|images|stickers|messages|new\\s+messages)\\.?$", RegexOption.IGNORE_CASE),
        Regex("^(?:sent\\s+a\\s+snap|new\\s+snap|opened\\s+your\\s+snap|replayed\\s+your\\s+snap|took\\s+a\\s+screenshot)\\.?$", RegexOption.IGNORE_CASE)
    )

    /**
     * Strictly ignores low-signal short acknowledgements (`ok`, `okay`, `k`, `kk`, `hmm`, `achha`,
     * `thik ache`, `Acha theek hai bhai`, `theek hai bhai`, `ok bro`, `done`, `thanks`, `ওকে`, `ঠিক আছে`,
     * pure punctuation) while preserving substantive messages or questions
     * (e.g. `"ok bhai kal 5 baje milte hai kya?"`).
     */
    @JvmStatic
    fun isShortLowSignalAcknowledgement(rawMessage: String?): Boolean {
        val trimmed = rawMessage?.trim().orEmpty()
        if (trimmed.isEmpty()) return true
        // Preserve genuine questions (except bare punctuation like "???")
        val hasLettersOrDigits = trimmed.any { Character.isLetterOrDigit(it) }
        if (!hasLettersOrDigits) return true
        if (trimmed.contains('?')) return false

        val lines = trimmed.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return true
        return lines.all { line -> isSingleLineLowSignalAck(line) }
    }

    private fun isSingleLineLowSignalAck(line: String): Boolean {
        if (isPureEmojiOrEmojiOnlyReply(line)) return true
        if (line.contains('?')) return false

        // Strip emojis, variation selectors, and surrounding punctuation while preserving Latin & Bengali letters
        val cleaned = buildString(line.length) {
            var i = 0
            while (i < line.length) {
                val cp = line.codePointAt(i)
                val charCount = Character.charCount(cp)
                when {
                    (cp in 'A'.code..'Z'.code) || (cp in 'a'.code..'z'.code) ||
                        (cp in '0'.code..'9'.code) || (cp in 0x0980..0x09FF) -> appendCodePoint(cp)
                    Character.isWhitespace(cp) -> append(' ')
                    else -> Unit
                }
                i += charCount
            }
        }.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

        if (cleaned.isEmpty()) return true
        if (cleaned.length > 42) return false

        val words = cleaned.split(' ').filter { it.isNotEmpty() }
        if (words.size > 5) return false

        if (matchesLowSignalAckSet(cleaned)) return true

        // Strip trailing vocatives/honorifics ("bhai", "bro", "ji", "yaar", "sir", "dada", "didi", "jarvis")
        // so multi-word phrases like "acha theek hai bhai", "theek hai bhai", "ok bro", "thik ache dada"
        // resolve cleanly to their core acknowledgement without matching longer substantive sentences.
        val strippedWords = words.toMutableList()
        while (strippedWords.size > 1 && strippedWords.last() in TRAILING_ACK_VOCATIVES) {
            strippedWords.removeAt(strippedWords.lastIndex)
        }
        if (strippedWords.size != words.size && strippedWords.size <= 4) {
            val corePhrase = strippedWords.joinToString(" ")
            if (matchesLowSignalAckSet(corePhrase)) return true
        }
        return false
    }

    private fun matchesLowSignalAckSet(phrase: String): Boolean {
        val collapsed2 = phrase.replace(Regex("([a-z])\\1{2,}"), "$1$1")
        val collapsed1 = phrase.replace(Regex("([a-z])\\1+"), "$1")
        return phrase in SHORT_LOW_SIGNAL_ACKS ||
            collapsed2 in SHORT_LOW_SIGNAL_ACKS ||
            collapsed1 in SHORT_LOW_SIGNAL_ACKS
    }

    /**
     * Detects media-only alerts, stickers, GIFs, reactions, deleted placeholders, and missed-call
     * notifications (`📷 Photo`, `Sticker`, `GIF`, `Sent a reel`, `Voice message (0:14)`, etc.)
     * while preserving media notifications that carry real user captions.
     */
    @JvmStatic
    fun isMediaStickerOrCallPlaceholder(rawMessage: String?): Boolean {
        val trimmed = rawMessage?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        val lines = trimmed.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return false
        return lines.all { line ->
            isPureEmojiOrEmojiOnlyReply(line) || isSingleLineMediaPlaceholder(line)
        }
    }

    private fun isSingleLineMediaPlaceholder(line: String): Boolean {
        // Strip leading emojis, symbols, and bullets (e.g. "📷 Photo", "🎥 Video", "🎤 Voice message (0:12)")
        val stripped = line
            .replace(Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFE0E\\uFE0F\\uFEFF]"), "")
            .trim()
        val withoutLeadingMediaGlyphs = stripped.dropWhile { ch ->
            !Character.isLetterOrDigit(ch)
        }.trim()
        if (withoutLeadingMediaGlyphs.isEmpty()) return true
        return MEDIA_STICKER_CALL_PLACEHOLDER_PATTERNS.any { it.matches(withoutLeadingMediaGlyphs) }
    }

    /**
     * Group chat mention gate: returns true ONLY when a group message explicitly mentions or
     * addresses the user (full name, first name, or `@mention`) or the assistant (`JARVIS`).
     */
    @JvmStatic
    fun isGroupMessageAddressingUser(message: String, config: UserPersonalizationConfig): Boolean {
        val text = message.trim()
        if (text.isEmpty()) return false

        val aliases = LinkedHashSet<String>()
        val cleanUserName = config.userName.trim()
        if (cleanUserName.length >= 2) {
            aliases.add(cleanUserName)
            val firstToken = cleanUserName.split(Regex("\\s+")).firstOrNull().orEmpty().trim()
            if (firstToken.length >= 3) {
                aliases.add(firstToken)
            }
            val compactHandle = cleanUserName.replace(Regex("\\s+"), "")
            if (compactHandle.length >= 3) {
                aliases.add(compactHandle)
            }
        }
        val assistant = config.assistantName.trim().ifEmpty { "JARVIS" }
        aliases.add(assistant)
        aliases.add("jarvis")

        return aliases.any { alias ->
            val pattern = Regex(
                "(?i)(?:^|[^\\p{L}\\p{N}_])@?${Regex.escape(alias)}(?:$|[^\\p{L}\\p{N}_])"
            )
            pattern.containsMatchIn(text)
        }
    }

    /**
     * Assembles all 6 real-time on-device Hyper-Awareness layers safely (zero-crash, sub-50ms).
     */
    @JvmStatic
    @JvmOverloads
    fun assemble(
        context: Context?,
        senderName: String,
        incomingMessage: String,
        appPackage: String,
        conversationHistory: List<String> = emptyList(),
        previousJarvisReplies: List<String> = emptyList(),
        threadTurns: List<ThreadConversationTurn> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        sensorContext: SensorContextSnapshot? = null
    ): AutoReplyHyperContext {
        val deviceSituation = captureLiveDeviceSituation(context, nowMs, sensorContext)
        val scheduleAndDirectives = captureScheduleDirectivesAndMemories(
            context = context,
            senderName = senderName,
            incomingMessage = incomingMessage,
            conversationHistory = conversationHistory,
            nowMs = nowMs
        )
        val contactProfile = buildContactAndStyleProfile(
            context = context,
            senderName = senderName,
            incomingMessage = incomingMessage,
            conversationHistory = conversationHistory
        )
        val threadArc = buildThreadArcSnapshot(
            context = context,
            senderName = senderName,
            appPackage = appPackage,
            conversationHistory = conversationHistory,
            previousJarvisReplies = previousJarvisReplies,
            threadTurns = threadTurns,
            nowMs = nowMs
        )
        return AutoReplyHyperContext(
            deviceSituation = deviceSituation,
            scheduleAndDirectives = scheduleAndDirectives,
            contactProfile = contactProfile,
            threadArc = threadArc
        )
    }

    private fun captureLiveDeviceSituation(
        context: Context?,
        nowMs: Long,
        sensorContext: SensorContextSnapshot? = null
    ): LiveDeviceSituation {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val circadianPhase = when (hour) {
            in 4..6 -> "early_morning"
            in 7..11 -> "morning"
            in 12..16 -> "afternoon"
            in 17..20 -> "evening"
            else -> "late_night"
        }
        val localTimeLabel = SimpleDateFormat("EEE, MMM d, h:mm a", Locale.US).format(Date(nowMs))

        if (context == null) {
            return LiveDeviceSituation(
                localTimeLabel = localTimeLabel,
                circadianPhase = circadianPhase,
                sensorContext = sensorContext
            )
        }

        val isScreenOn = runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isInteractive ?: false
        }.getOrDefault(false)

        val isLocked = runCatching {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.isKeyguardLocked ?: !isScreenOn
        }.getOrDefault(!isScreenOn)

        val audioManager = runCatching {
            context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }.getOrNull()
        val audioMode = runCatching { audioManager?.mode ?: AudioManager.MODE_NORMAL }.getOrDefault(AudioManager.MODE_NORMAL)
        val isInCall = audioMode == AudioManager.MODE_IN_CALL ||
            audioMode == AudioManager.MODE_IN_COMMUNICATION ||
            audioMode == AudioManager.MODE_RINGTONE
        val isMediaPlaying = runCatching { audioManager?.isMusicActive ?: false }.getOrDefault(false)
        val isSilentRinger = runCatching {
            val rm = audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
            rm == AudioManager.RINGER_MODE_SILENT || rm == AudioManager.RINGER_MODE_VIBRATE
        }.getOrDefault(false)

        val isDnd = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
                filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                    filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            } else {
                false
            }
        }.getOrDefault(false)

        var batteryPct = -1
        var isCharging = false
        runCatching {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            if (pct in 0..100) batteryPct = pct
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (intent != null) {
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
                if (batteryPct < 0) {
                    val lvl = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    if (lvl >= 0 && scale > 0) batteryPct = ((lvl * 100f) / scale).toInt().coerceIn(0, 100)
                }
            }
        }

        val fgPkg = runCatching {
            val livePkg = JarvisAccessibilityService.getInstance()?.foregroundPackageName.orEmpty().trim()
            if (livePkg.isNotEmpty()) {
                livePkg
            } else {
                com.jarvis.assistant.context.JarvisContextEngine.getInstance(context)
                    .contextSnapshot.value.activeAppPackage.trim()
            }
        }.getOrDefault("")

        val fgCategory = classifyForegroundActivity(fgPkg, isScreenOn, isLocked)
        val hint = when {
            isInCall -> "on a phone call"
            fgCategory == "driving_navigation" -> "driving / navigating"
            fgCategory == "gaming" -> "in a game"
            fgCategory == "work_productivity" -> "focused on work"
            isDnd -> "on Do Not Disturb"
            isLocked && isCharging -> "away from the phone (charging)"
            isLocked -> "away from the phone"
            else -> ""
        }

        return LiveDeviceSituation(
            isScreenOn = isScreenOn,
            isDeviceLocked = isLocked,
            isInVoiceOrVoipCall = isInCall,
            isMediaPlaying = isMediaPlaying,
            isDndOrSilent = isDnd || isSilentRinger,
            batteryPercent = batteryPct,
            isCharging = isCharging,
            foregroundActivityCategory = fgCategory,
            localTimeLabel = localTimeLabel,
            circadianPhase = circadianPhase,
            derivedSituationHint = hint,
            sensorContext = sensorContext
        )
    }

    private fun classifyForegroundActivity(fgPkg: String, isScreenOn: Boolean, isLocked: Boolean): String {
        if (!isScreenOn || isLocked || fgPkg.isBlank()) return "idle"
        val lower = fgPkg.lowercase(Locale.ROOT)
        return when {
            NAVIGATION_PACKAGES.contains(fgPkg) -> "driving_navigation"
            VIDEO_PACKAGES.contains(fgPkg) -> "video_streaming"
            WORK_PACKAGES.contains(fgPkg) -> "work_productivity"
            lower.contains("camera") -> "camera"
            GAMING_KEYWORDS.any { lower.contains(it) } -> "gaming"
            lower.contains("whatsapp") || lower.contains("telegram") || lower.contains("instagram") -> "messaging"
            else -> "active_other"
        }
    }

    private fun captureScheduleDirectivesAndMemories(
        context: Context?,
        senderName: String,
        incomingMessage: String,
        conversationHistory: List<String>,
        nowMs: Long
    ): PersonalScheduleAndDirectives {
        if (context == null) return PersonalScheduleAndDirectives()
        return runCatching {
            val vault = JarvisVaultDatabase.getInstance(context)

            // 1. Upcoming or active reminders within [-2h, +12h]
            val reminders = runCatching {
                vault.reminders.value.ifEmpty { vault.queryReminders() }
            }.getOrDefault(emptyList())
            val timeFmt = SimpleDateFormat("h:mm a", Locale.US)
            val upcomingReminders = reminders
                .filter { !it.completed }
                .filter { rem ->
                    val due = rem.dueAtMs ?: 0L
                    due in (nowMs - 2L * 3600_000L)..(nowMs + 12L * 3600_000L)
                }
                .sortedBy { it.dueAtMs ?: Long.MAX_VALUE }
                .take(4)
                .map { rem ->
                    val dueStr = rem.dueAtMs?.let { timeFmt.format(Date(it)) }.orEmpty()
                    val noteSuffix = rem.notes.trim().takeIf { it.isNotEmpty() }?.let { " (${it.take(60)})" }.orEmpty()
                    if (dueStr.isNotEmpty()) "${rem.title.trim()} at $dueStr$noteSuffix" else "${rem.title.trim()}$noteSuffix"
                }

            // 2. Recent user directives told to JARVIS in the last 2 hours (e.g., "main gym ja raha hoon")
            val chatHistory = runCatching {
                vault.historyMessages.value.ifEmpty { vault.chatMessages.value }
            }.getOrDefault(emptyList())
            val directiveCutoff = nowMs - 2L * 3600_000L
            val statusKeywordRegex = Regex(
                "\\b(busy|meeting|class|gym|driving|drive|sleeping|sleep|so raha|so ja|studying|padh|exam|office|work|kaam|coding|game|gaming|free|baje|ghante|minute|minutes|bahar|travel|train|flight|hospital|doctor|dinner|lunch|khana|disturb|auto[- ]?reply|message|bata dena|bol dena)\\b",
                RegexOption.IGNORE_CASE
            )
            val recentDirectives = chatHistory
                .filter { it.role == "user" && it.timestampMs >= directiveCutoff && it.text.isNotBlank() }
                .filter { statusKeywordRegex.containsMatchIn(it.text) }
                .sortedByDescending { it.timestampMs }
                .take(3)
                .map { msg ->
                    val minsAgo = ((nowMs - msg.timestampMs) / 60_000L).coerceAtLeast(0L)
                    "[${minsAgo}m ago] User told JARVIS: \"${msg.text.trim().take(140)}\""
                }

            // 3. Multi-query Semantic Memory Recall (sender-focused + topic-focused + high-importance facts)
            val allMemories = runCatching { vault.getAllMemories() }.getOrDefault(emptyList())
            val mergedMemories = LinkedHashSet<String>()
            val recentTopicText = conversationHistory.takeLast(4).joinToString(" ")
            MemoryRecallEngine.recallTopK(
                allMemories = allMemories,
                query = "$senderName $incomingMessage $recentTopicText",
                maxResults = 6
            ).forEach { m ->
                val f = m.fact.trim()
                if (f.isNotEmpty()) mergedMemories.add(f)
            }
            allMemories
                .filter { it.importance >= 4 }
                .sortedByDescending { it.importance * 10L + (it.updatedAtMs / 1_000_000L) }
                .take(3)
                .forEach { m ->
                    val f = m.fact.trim()
                    if (f.isNotEmpty() && mergedMemories.size < 8) mergedMemories.add(f)
                }

            PersonalScheduleAndDirectives(
                upcomingReminders = upcomingReminders,
                recentUserDirectives = recentDirectives,
                recalledMemories = mergedMemories.toList()
            )
        }.getOrDefault(PersonalScheduleAndDirectives())
    }

    private fun buildContactAndStyleProfile(
        context: Context?,
        senderName: String,
        incomingMessage: String,
        conversationHistory: List<String>
    ): ContactAndStyleProfile {
        val rule = if (context != null) {
            runCatching { JarvisAutonomousDatabase.getInstance(context).getRuleForSender(senderName) }.getOrNull()
        } else {
            null
        }
        val matchedContact = if (context != null) {
            runCatching {
                val vault = JarvisVaultDatabase.getInstance(context)
                val contacts = vault.getAllContacts()
                val aliases = vault.getAllContactAliases()
                resolveTrustedContactForSender(senderName, contacts, aliases)
            }.getOrNull()
        } else {
            null
        }

        val nicks = matchedContact?.nicknameList().orEmpty()
        val org = matchedContact?.organization.orEmpty().trim()
        val jobTitle = matchedContact?.jobTitle.orEmpty().trim()
        val notes = matchedContact?.notes.orEmpty().trim()
        val combinedProfile = "$senderName $notes ${nicks.joinToString(" ")} $org $jobTitle ${conversationHistory.takeLast(4).joinToString(" ")} $incomingMessage"
            .lowercase(Locale.ROOT)
        val msgLower = incomingMessage.lowercase(Locale.ROOT)

        val tier = when {
            Regex("\\b(mom|maa|ma|mummy|baba|papa|dad|dada|didi|bhai|bhaiya|behen|sister|brother|wife|husband|boudi|dadu|dida|kaka|mama|mashi|pishi|chacha|family|home|ghar)\\b")
                .containsMatchIn("$senderName $notes ${nicks.joinToString(" ")}".lowercase(Locale.ROOT)) -> RelationshipTier.CLOSE_FAMILY
            org.isNotEmpty() || jobTitle.isNotEmpty() ||
                Regex("\\b(sir|ma'am|madam|boss|manager|client|hr|office|work|colleague|lead|director|professor|teacher|mentor|recruiter|team)\\b")
                    .containsMatchIn(combinedProfile) -> RelationshipTier.COLLEAGUE_WORK
            Regex("\\b(bhai|yaar|bro|dude|bestie|dost|bondhu|tui|tu|abe|abey|bc|pagal|jaan|babe|baby)\\b")
                .containsMatchIn(msgLower) -> RelationshipTier.CLOSE_FRIEND
            matchedContact != null && (nicks.isNotEmpty() || notes.isNotEmpty() || rule?.ruleMode == ContactAutoReplyRuleMode.ALWAYS_ALLOW) ->
                RelationshipTier.CLOSE_FRIEND
            matchedContact != null -> RelationshipTier.ACQUAINTANCE
            else -> RelationshipTier.UNKNOWN
        }

        val pronounRegister = detectPronounRegister(incomingMessage, tier)
        val emotion = detectSenderEmotion(incomingMessage)

        return ContactAndStyleProfile(
            matchedContactName = matchedContact?.name.orEmpty(),
            matchedNicknames = nicks,
            organization = org,
            jobTitle = jobTitle,
            contactNotes = notes,
            relationshipTier = tier,
            contactRuleMode = rule?.ruleMode,
            pronounRegister = pronounRegister,
            senderEmotion = emotion
        )
    }

    @JvmStatic
    fun detectPronounRegister(incomingMessage: String, tier: RelationshipTier): PronounRegister {
        val lower = incomingMessage.lowercase(Locale.ROOT)
        return when {
            Regex("\\b(aap|aapka|aapko|apni|apnar|apnake|sir|ma'am|madam|ji)\\b").containsMatchIn(lower) ->
                PronounRegister.FORMAL_AAP_APNI
            Regex("\\b(tu|tera|tujhe|tui|tor|toke|abe|abey|bro|bhai|yaar|dude)\\b").containsMatchIn(lower) ->
                PronounRegister.INFORMAL_TU_TUI
            Regex("\\b(tum|tumhara|tumi|tomar|tomake|kemon acho|kaise ho|kahan ho)\\b").containsMatchIn(lower) ->
                PronounRegister.CASUAL_TUM_TUMI
            tier == RelationshipTier.COLLEAGUE_WORK || tier == RelationshipTier.UNKNOWN ->
                PronounRegister.FORMAL_AAP_APNI
            tier == RelationshipTier.CLOSE_FRIEND -> PronounRegister.INFORMAL_TU_TUI
            else -> PronounRegister.CASUAL_TUM_TUMI
        }
    }

    private fun detectSenderEmotion(incomingMessage: String): String {
        val lower = incomingMessage.lowercase(Locale.ROOT)
        return when {
            Regex("\\b(urgent|jaldi|fast|asap|taratari|emergency|please call|call utha|pick up|help)\\b").containsMatchIn(lower) ->
                "stressed_urgent"
            Regex("\\b(haha|hehe|lol|lmao|mast|awesome|congrats|party|yay|super|maza|darun)\\b").containsMatchIn(lower) ->
                "excited_playful"
            Regex("\\b(kahan mar gaya|reply kyun nahi|reply de|seen|ignore|gussa|angry|late|wait kar raha)\\b").containsMatchIn(lower) ->
                "frustrated"
            Regex("\\b(miss you|take care|khayal|bhalo theko|love|thanks|thank you|shukriya|dhonnobad|sorry)\\b").containsMatchIn(lower) ->
                "warm_caring"
            incomingMessage.contains("?") || Regex("\\b(kya|kahan|kab|kaise|kyun|ki|kothay|kokhon|where|when|how|why|can you|are you)\\b").containsMatchIn(lower) ->
                "curious_question"
            else -> "neutral"
        }
    }

    private fun buildThreadArcSnapshot(
        context: Context?,
        senderName: String,
        appPackage: String,
        conversationHistory: List<String>,
        previousJarvisReplies: List<String>,
        threadTurns: List<ThreadConversationTurn>,
        nowMs: Long
    ): ThreadArcSnapshot {
        val recentTurns = threadTurns.takeLast(20)
        val timestampedHistory = if (recentTurns.isNotEmpty()) {
            recentTurns.map { turn ->
                val rel = formatRelativeAge(nowMs, turn.timestampMs)
                "[$rel] ${turn.senderName}: ${turn.messageText}"
            }
        } else {
            conversationHistory.takeLast(20)
        }

        // Count how many JARVIS replies occurred in the last 45 minutes in this thread
        val recentCutoff = nowMs - 45L * 60_000L
        val recentJarvisTurnCount = if (recentTurns.isNotEmpty()) {
            recentTurns.count { it.senderRole == "jarvis" && it.timestampMs >= recentCutoff }
        } else {
            previousJarvisReplies.size
        }

        val lastPriorTurnMs = recentTurns
            .dropLast(1)
            .lastOrNull()
            ?.timestampMs
            ?: -1L
        val minsSinceLast = if (lastPriorTurnMs > 0L) {
            ((nowMs - lastPriorTurnMs) / 60_000L).coerceAtLeast(0L)
        } else {
            -1L
        }

        val stage = when {
            recentJarvisTurnCount >= 2 -> ConversationStage.ONGOING_MULTITURN
            recentJarvisTurnCount == 1 || (minsSinceLast in 0L..30L && timestampedHistory.size >= 2) ->
                ConversationStage.ACTIVE_FOLLOWUP
            else -> ConversationStage.FRESH_OPENING
        }

        // Cross-app awareness: check if the same sender pinged or called on another app recently
        val crossAppSignals = if (context != null && senderName.isNotBlank()) {
            runCatching {
                val active = JarvisNotificationListenerService.getNotificationsSnapshot(
                    context = context,
                    query = senderName,
                    activeOnly = true,
                    limit = 5
                )
                active
                    .filter { it.packageName != appPackage && abs(nowMs - it.timestampMs) <= 30L * 60_000L }
                    .take(2)
                    .map { entry ->
                        val age = formatRelativeAge(nowMs, entry.timestampMs)
                        "${entry.appLabel} ($age): ${entry.messageText.take(80)}"
                    }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        return ThreadArcSnapshot(
            conversationStage = stage,
            consecutiveJarvisTurns = recentJarvisTurnCount,
            minutesSinceLastTurn = minsSinceLast,
            shouldSkipAssistantIntro = recentJarvisTurnCount >= 1,
            timestampedHistory = timestampedHistory,
            crossAppSignals = crossAppSignals
        )
    }

    private fun formatRelativeAge(nowMs: Long, tsMs: Long): String {
        val diffMin = ((nowMs - tsMs) / 60_000L).coerceAtLeast(0L)
        return when {
            diffMin < 1L -> "just now"
            diffMin < 60L -> "${diffMin}m ago"
            diffMin < 24L * 60L -> "${diffMin / 60L}h ago"
            else -> "${diffMin / (24L * 60L)}d ago"
        }
    }

    /**
     * Hyper-Aware Multi-Intent Local Auto-Reply Engine:
     * Used whenever cloud AI is momentarily unreachable or timed out so Full Auto-Reply still
     * auto-sends a genuinely context-aware, script-matched, respectfully addressed assistant reply immediately.
     */
    @JvmStatic
    fun buildHyperAwareLocalReply(
        config: UserPersonalizationConfig,
        senderName: String,
        incomingMessage: String,
        detectedLanguage: String,
        hyperContext: AutoReplyHyperContext,
        previousJarvisReplies: List<String> = emptyList()
    ): Pair<String, String> {
        val senderIdentity = resolveRespectfulSenderIdentity(
            rawName = senderName,
            matchedContactName = hyperContext.contactProfile.matchedContactName
        )
        val effectiveLang = when (detectedLanguage.trim().lowercase(Locale.ROOT)) {
            "bangla", "benglish", "hinglish", "english" -> detectedLanguage.trim().lowercase(Locale.ROOT)
            else -> detectLanguageAndScript(incomingMessage)
        }
        val cleanSender = if (effectiveLang == "bangla") {
            senderIdentity.preferredAddressBangla
        } else {
            senderIdentity.preferredAddressRoman
        }
        val lower = incomingMessage.lowercase(Locale.ROOT)
        val tier = hyperContext.contactProfile.relationshipTier
        val isCasual = tier == RelationshipTier.CLOSE_FRIEND ||
            tier == RelationshipTier.CLOSE_FAMILY ||
            hyperContext.contactProfile.pronounRegister == PronounRegister.INFORMAL_TU_TUI
        val skipIntro = hyperContext.threadArc.shouldSkipAssistantIntro
        val userTitle = if (isCasual && config.userName.isNotBlank()) config.userName.trim() else config.formattedUserTitle
        val banglaUserTitle = when {
            config.userName.isNotBlank() && isCasual -> {
                val first = config.userName.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
                ROMAN_TO_BANGLA_NAME_MAP[first.lowercase(Locale.ROOT)] ?: first
            }
            config.userHonorific.equals("Ma'am", ignoreCase = true) || config.userHonorific.equals("Madam", ignoreCase = true) -> "ম্যাম"
            else -> "স্যার"
        }
        val assistant = config.assistantName.trim().ifEmpty { "JARVIS" }

        // Determine safe live status phrase based on Privacy Firewall
        val allowPersonalLive = tier == RelationshipTier.CLOSE_FAMILY ||
            tier == RelationshipTier.CLOSE_FRIEND ||
            tier == RelationshipTier.ACQUAINTANCE
        val liveStatus = when {
            config.customBusyMessage.trim().isNotEmpty() && effectiveLang != "bangla" -> config.customBusyMessage.trim()
            hyperContext.deviceSituation.isInVoiceOrVoipCall -> when (effectiveLang) {
                "bangla" -> "এখন একটা কলে আছেন"
                "benglish" -> "ekhon ekta call-e achen"
                "english" -> "on a phone call right now"
                else -> "abhi ek call pe hain"
            }
            allowPersonalLive && hyperContext.deviceSituation.foregroundActivityCategory == "driving_navigation" -> when (effectiveLang) {
                "bangla" -> "এখন ড্রাইভ করছেন"
                "benglish" -> "ekhon drive korchen"
                "english" -> "driving right now"
                else -> "abhi drive kar rahe hain"
            }
            allowPersonalLive && hyperContext.deviceSituation.foregroundActivityCategory == "gaming" -> when (effectiveLang) {
                "bangla" -> "এখন গেম খেলছেন"
                "benglish" -> "ekhon game khelchen"
                "english" -> "in the middle of a game right now"
                else -> "abhi game mein busy hain"
            }
            config.availabilityStatus == AvailabilityStatus.DRIVING -> when (effectiveLang) {
                "bangla" -> "এখন ড্রাইভ করছেন"
                "benglish" -> "ekhon drive korchen"
                "english" -> "driving right now"
                else -> "abhi drive kar rahe hain"
            }
            config.availabilityStatus == AvailabilityStatus.SLEEPING -> when (effectiveLang) {
                "bangla" -> "এখন বিশ্রাম নিচ্ছেন"
                "benglish" -> "ekhon rest nicchen"
                "english" -> "resting right now"
                else -> "abhi aaram kar rahe hain"
            }
            config.availabilityStatus == AvailabilityStatus.GAMING -> when (effectiveLang) {
                "bangla" -> "এখন গেম খেলছেন"
                "benglish" -> "ekhon game khelchen"
                "english" -> "in the middle of a game right now"
                else -> "abhi game mein busy hain"
            }
            config.availabilityStatus == AvailabilityStatus.STUDYING -> when (effectiveLang) {
                "bangla" -> "এখন পড়াশোনায় ব্যস্ত আছেন"
                "benglish" -> "ekhon porashonay busy achen"
                "english" -> "focused on studying right now"
                else -> "abhi padhai mein busy hain"
            }
            else -> when (effectiveLang) {
                "bangla" -> "এখন ফোন থেকে একটু দূরে আছেন"
                "benglish" -> "ekhon phone theke ektu dure achen"
                "english" -> "away from the phone right now"
                else -> "abhi phone se thoda door hain"
            }
        }
        val returnSuffix = config.returnTimeNote.trim().takeIf { it.isNotEmpty() && effectiveLang != "bangla" }?.let { " ($it)" }.orEmpty()
        val isFemaleUser = config.userHonorific.equals("Ma'am", ignoreCase = true) ||
            config.userHonorific.equals("Madam", ignoreCase = true) ||
            config.userHonorific.equals("Ms", ignoreCase = true) ||
            config.userHonorific.equals("Mrs", ignoreCase = true)

        // Classify message intent accurately (including native Bengali keywords)
        val intent = when {
            Regex("\\b(call me|call kar|call koro|call kor|phone utha|pick up|ring|missed call|call back)\\b").containsMatchIn(lower) ||
                incomingMessage.contains("কল") || incomingMessage.contains("ফোন") -> "call_request"
            Regex("\\b(kahan|kaha|where are you|kothay|kidhar|location|reached|pohcha|pahunche)\\b").containsMatchIn(lower) ||
                incomingMessage.contains("কোথায়") || incomingMessage.contains("কোথায়") -> "location_check"
            Regex("\\b(free ho|free hai|free acho|free achis|are you free|time hai|baat karni|talk)\\b").containsMatchIn(lower) ||
                incomingMessage.contains("ফ্রি") -> "availability_check"
            Regex("\\b(milte|meet|plan|chalega|chaloge|aaj shaam|kal|tomorrow|tonight|dinner|lunch|movie|party|kab aana|kobe)\\b").containsMatchIn(lower) ||
                incomingMessage.contains("দেখা") || incomingMessage.contains("প্ল্যান") || incomingMessage.contains("কবে") -> "meetup_plan"
            Regex("\\b(file|pdf|link|send|bhej|bhejo|pathao|report|update|project|code|notes|assignment|document|mail)\\b").containsMatchIn(lower) ||
                incomingMessage.contains("পাঠাও") || incomingMessage.contains("ফাইল") -> "work_or_file_request"
            Regex("\\b(urgent|jaldi|asap|taratari|fast|important|zaroori)\\b").containsMatchIn(lower) ||
                incomingMessage.contains("জরুরি") || incomingMessage.contains("তাড়াতাড়ি") -> "urgent_ping"
            Regex("\\b(thanks|thank you|thx|shukriya|dhonnobad|ok|okay|theek hai|thik ache|accha|done|got it|cool)\\b").containsMatchIn(lower) && incomingMessage.length <= 40 -> "acknowledgment"
            Regex("\\b(good night|gn|bye|tata|see you|subho ratri|chalta hoon)\\b").containsMatchIn(lower) ||
                incomingMessage.contains("শুভ রাত্রি") -> "goodbye"
            Regex("\\b(kemon acho|kemon achis|kaise ho|kaisa hai|how are you|kya haal|ki khobor|wassup|what's up|hey|hello|hi|good morning|good evening|namaste)\\b").containsMatchIn(lower) ||
                incomingMessage.contains("কেমন আছ") || incomingMessage.contains("কি খবর") || incomingMessage.contains("কী খবর") -> "greeting_checkin"
            incomingMessage.contains("?") || Regex("\\b(kya|kab|kaise|kyun|ki|kokhon|keno|what|when|why|how|can you|will you)\\b").containsMatchIn(lower) -> "specific_question"
            else -> "general_message"
        }

        val candidates = buildIntentCandidates(
            lang = effectiveLang,
            intent = intent,
            sender = cleanSender,
            userTitle = if (effectiveLang == "bangla") banglaUserTitle else userTitle,
            assistant = assistant,
            liveStatus = liveStatus,
            returnSuffix = returnSuffix,
            isCasual = isCasual,
            skipIntro = skipIntro,
            isFemaleUser = isFemaleUser
        )

        val prevNorms = previousJarvisReplies.map { it.lowercase(Locale.ROOT).take(42) }.toSet()
        val rawChosen = candidates.firstOrNull { cand ->
            val prefix = cand.lowercase(Locale.ROOT).take(42)
            prevNorms.none { it == prefix }
        } ?: candidates.first()

        val chosen = rawChosen
            .replace(Regex("\\s{2,}"), " ")
            .trim()
            .replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString() }

        return chosen to intent
    }

    private fun withCommaAddress(sender: String): String =
        if (sender.isNotBlank()) ", $sender" else ""

    private fun withSpaceAddress(sender: String): String =
        if (sender.isNotBlank()) " $sender" else ""

    private fun withGreetingPrefix(greeting: String, sender: String, sep: String = ", "): String =
        if (sender.isNotBlank()) "$greeting $sender$sep" else "$greeting$sep"

    private fun buildIntentCandidates(
        lang: String,
        intent: String,
        sender: String,
        userTitle: String,
        assistant: String,
        liveStatus: String,
        returnSuffix: String,
        isCasual: Boolean,
        skipIntro: Boolean,
        isFemaleUser: Boolean
    ): List<String> {
        val introHi = if (skipIntro) "" else "Main $assistant bol raha hoon — "
        val introBn = if (skipIntro) "" else "Ami $assistant bolchi — "
        val introBangla = if (skipIntro) "" else "আমি $assistant বলছি — "
        val introEn = if (skipIntro) "" else "This is $assistant — "
        val commaAddr = withCommaAddress(sender)
        val spaceAddr = withSpaceAddress(sender)
        val leadAddr = if (sender.isNotBlank()) "$sender, " else ""
        val leadIntroEn = when {
            skipIntro -> leadAddr
            sender.isNotBlank() -> "$sender, this is $assistant — "
            else -> "Hey, this is $assistant — "
        }

        // Natural English pronouns (strictly he/him/his for Rupam Sir / default male user; never "they/them")
        val subj = if (isFemaleUser) "she" else "he"
        val subjCap = if (isFemaleUser) "She" else "He"
        val obj = if (isFemaleUser) "her" else "him"
        val poss = if (isFemaleUser) "her" else "his"
        val subjIs = if (isFemaleUser) "she's" else "he's"

        // Follow-up turns when JARVIS already delivered an away notice: keep it warm and brief without repeating away boilerplate
        if (skipIntro && intent in setOf("general_message", "specific_question", "meetup_plan", "work_or_file_request")) {
            return when (lang) {
                "bangla" -> listOf(
                    "নোট করে রাখলাম$commaAddr — $userTitle ফ্রি হলেই আপনার এই মেসেজটা দেখবেন।",
                    "বুঝেছি$commaAddr, $userTitle-কে জানিয়ে রাখছি।"
                )
                "benglish" -> listOf(
                    "Note kore rakhlam$commaAddr — $userTitle free holei eta dekhe reply deben.",
                    "Bujhechi$commaAddr, $userTitle-ke janiye rakhbo."
                )
                "english" -> listOf(
                    "Noted$commaAddr — I'll pass this along to $userTitle so $subj sees it right away.",
                    "Got that$commaAddr — I'll make sure $userTitle catches up on this as soon as $subjIs back."
                )
                else -> listOf(
                    "Note kar liya$spaceAddr — $userTitle free hote hi yeh dekh kar reply denge.",
                    "Samajh gaya$commaAddr, $userTitle ko bata dunga."
                )
            }
        }

        return when (lang) {
            "bangla" -> when (intent) {
                "call_request" -> listOf(
                    "${leadAddr}${introBangla}$userTitle $liveStatus, তাই এখন কল ধরতে পারছেন না। ফ্রি হলেই আপনাকে কল ব্যাক করতে বলে দিচ্ছি।",
                    "নোট করে রাখলাম$commaAddr — $userTitle $liveStatus, ফ্রি হলেই কল ব্যাক করবেন।"
                )
                "location_check" -> listOf(
                    "${leadAddr}${introBangla}$userTitle $liveStatus। ফ্রি হলেই উনি নিজে আপডেট জানিয়ে দেবেন।",
                    "$userTitle $liveStatus — আপনার মেসেজটা দেখে নিয়েছি$commaAddr, একটু পরেই রিপ্লাই দেবেন।"
                )
                "availability_check" -> listOf(
                    "${leadAddr}${introBangla}$userTitle $liveStatus, তাই এখন কথা বলা সম্ভব নয়। ফ্রি হলেই নিজে মেসেজ করবেন।",
                    "এখন $userTitle $liveStatus — ফ্রি হওয়ার সাথে সাথেই আপনাকে জানাবেন$commaAddr।"
                )
                "meetup_plan" -> listOf(
                    "${leadAddr}${introBangla}প্ল্যানের কথাটা নোট করে রাখলাম। $userTitle $liveStatus, ফ্রি হলেই নিজে কনফার্ম করবেন।",
                    "আপনার প্ল্যানের মেসেজটা পেয়েছি$commaAddr — $userTitle $liveStatus, ফ্রি হলেই জানাবেন।"
                )
                "work_or_file_request" -> listOf(
                    "${leadAddr}${introBangla}আপনার রিকোয়েস্টটা নোট করে রাখলাম। $userTitle $liveStatus, ফ্রি হলেই পাঠিয়ে দেবেন।",
                    "দেখে নিয়েছি$commaAddr — $userTitle $liveStatus, ফ্রি হলেই আপডেট দেবেন।"
                )
                "urgent_ping" -> listOf(
                    "${leadAddr}${introBangla}এটা জরুরি হিসেবে মার্ক করে রাখলাম। $userTitle $liveStatus, ফ্রি হলেই সবার আগে রিপ্লাই দেবেন।",
                    "জরুরি হিসেবে নোট করেছি$commaAddr — $userTitle $liveStatus, তাড়াতাড়ি যোগাযোগ করবেন।"
                )
                "goodbye" -> listOf(
                    "ভালো থাকবেন$commaAddr। $userTitle ফ্রি হলেই কথা বলবেন।",
                    "বাই$commaAddr, $userTitle-কে জানিয়ে রাখব।"
                )
                "greeting_checkin" -> listOf(
                    "${withGreetingPrefix("নমস্কার", sender)}${introBangla}$userTitle $liveStatus, বাকি সব ভালো আছে। ফ্রি হলেই আপনার সাথে কথা বলবেন।",
                    "${leadAddr}${introBangla}$userTitle $liveStatus। আপনার মেসেজটা জানিয়ে রাখছি।"
                )
                else -> listOf(
                    "${leadAddr}${introBangla}আপনার মেসেজটা দেখেছি। $userTitle $liveStatus, ফ্রি হলেই নিজে রিপ্লাই দেবেন।",
                    "নোট করে রাখলাম$commaAddr — $userTitle $liveStatus, উনি একটু পরেই নিজে রিপ্লাই দেবেন।"
                )
            }

            "benglish" -> when (intent) {
                "call_request" -> listOf(
                    "${leadAddr}${introBn}$userTitle $liveStatus$returnSuffix, tai ekhon call dhorben na. Free holei call back korar kotha bole dicchi!",
                    "Note kore nilam$commaAddr — $userTitle $liveStatus$returnSuffix, uni free holei call back korben."
                )
                "location_check" -> listOf(
                    "${leadAddr}${introBn}$userTitle $liveStatus$returnSuffix. Uni free holei nijer update janaben!",
                    "$userTitle $liveStatus$returnSuffix — tomar message ta dekhe nilam$commaAddr, ektu por reply deben."
                )
                "availability_check" -> listOf(
                    "${leadAddr}${introBn}$userTitle $liveStatus$returnSuffix, tai ekhon kotha bola mushkil. Free holei nije ping korben!",
                    "Ekhon $userTitle $liveStatus$returnSuffix — free howar sathe sathei janaben$commaAddr."
                )
                "meetup_plan" -> listOf(
                    "${leadAddr}${introBn}plan-er kotha ta note kore nilam! $userTitle $liveStatus$returnSuffix, free holei nije confirm korben.",
                    "Tomar plan-er message ta peye gechi$commaAddr — $userTitle $liveStatus$returnSuffix, free holei confirm korben."
                )
                "work_or_file_request" -> listOf(
                    "${leadAddr}${introBn}tomar request ta note kore rakhlam. $userTitle $liveStatus$returnSuffix, free holei pathiye deben.",
                    "Dekhe nilam$commaAddr — $userTitle $liveStatus$returnSuffix, free holei update deben."
                )
                "urgent_ping" -> listOf(
                    "${leadAddr}${introBn}eta urgent hisebe mark kore nilam! $userTitle $liveStatus$returnSuffix, uni free holei sobar aage dekhe reply korben.",
                    "Urgent note kore rakhlam$commaAddr — $userTitle $liveStatus$returnSuffix, taratari jogajog korben."
                )
                "acknowledgment" -> listOf(
                    if (isCasual) "Thik ache$commaAddr, note kore rakhlam!" else "Dhonnobad$commaAddr, ami $userTitle-ke janiye rakhbo.",
                    "Noted$commaAddr, sob update note kora ache!"
                )
                "goodbye" -> listOf(
                    if (isCasual) "Take care$commaAddr! $userTitle free holei kotha hobe." else "Bhalo thakben$commaAddr! $userTitle pore jogajog korben.",
                    "Bye$commaAddr, $userTitle-ke janiye rakhbo!"
                )
                "greeting_checkin" -> listOf(
                    "${withGreetingPrefix("Hey", sender, "! ")}${introBn}$userTitle $liveStatus$returnSuffix, tobe sob bhalo ache. Tomar message ta janiye rakhbo!",
                    "${withGreetingPrefix("Hi", sender)}${introBn}$userTitle $liveStatus$returnSuffix. Free holei tomar sathe kotha bolben!"
                )
                else -> listOf(
                    "${leadAddr}${introBn}tomar message ta dekhechi. $userTitle $liveStatus$returnSuffix, free holei nije reply deben.",
                    "Note kore nilam$commaAddr — $userTitle $liveStatus$returnSuffix, uni ektu porei reply korben."
                )
            }

            "english" -> when (intent) {
                "call_request" -> listOf(
                    "${leadIntroEn}$userTitle is $liveStatus$returnSuffix so $subj can't pick up right now. I've flagged your call request so $subj rings you back as soon as $subjIs free!",
                    "Noted$commaAddr — $userTitle is $liveStatus$returnSuffix, and I'll remind $obj to call you back right away."
                )
                "location_check" -> listOf(
                    "${leadIntroEn}$userTitle is $liveStatus$returnSuffix. $subjCap'll share $poss update with you as soon as $subjIs free!",
                    "Got your check-in$commaAddr — $userTitle is $liveStatus$returnSuffix and will message you back shortly."
                )
                "availability_check" -> listOf(
                    "${leadIntroEn}$userTitle is $liveStatus$returnSuffix, so $subj isn't free right this minute. I'll have $obj ping you once available!",
                    "$userTitle is $liveStatus$returnSuffix — I've noted your check-in$commaAddr and $subj'll reach out as soon as $subjIs free."
                )
                "meetup_plan" -> listOf(
                    "${leadIntroEn}I've noted your plan! $userTitle is $liveStatus$returnSuffix and will confirm with you personally once $subjIs free.",
                    "Got your plan message$commaAddr — $userTitle is $liveStatus$returnSuffix and will confirm with you shortly."
                )
                "work_or_file_request" -> listOf(
                    "${leadIntroEn}I've logged your request. $userTitle is $liveStatus$returnSuffix and will send the update as soon as $subjIs back.",
                    "Noted your request$commaAddr — $userTitle is $liveStatus$returnSuffix and will follow up shortly."
                )
                "urgent_ping" -> listOf(
                    "${leadIntroEn}I've marked this as urgent! $userTitle is $liveStatus$returnSuffix and I'll make sure $subj sees this first once $subjIs free.",
                    "Flagged as high priority$commaAddr — $userTitle is $liveStatus$returnSuffix and will respond as quickly as possible."
                )
                "acknowledgment" -> listOf(
                    "Got it$commaAddr — I'll pass that along to $userTitle!",
                    "Sounds good$commaAddr — all noted for $userTitle."
                )
                "goodbye" -> listOf(
                    "Take care$commaAddr! I'll let $userTitle know you reached out.",
                    "Talk soon$commaAddr — I've kept $userTitle updated!"
                )
                "greeting_checkin" -> listOf(
                    "${withGreetingPrefix("Hey", sender, "! ")}${introEn}$userTitle is $liveStatus$returnSuffix, all good otherwise. I'll let $obj know you pinged!",
                    "${withGreetingPrefix("Hi", sender)}${introEn}$userTitle is $liveStatus$returnSuffix and will catch up with you once $subjIs free."
                )
                else -> listOf(
                    "${leadIntroEn}I saw your message. $userTitle is $liveStatus$returnSuffix and will get back to you personally once $subjIs free.",
                    "Noted your message$commaAddr — $userTitle is $liveStatus$returnSuffix and will reply shortly."
                )
            }

            else -> when (intent) {
                "call_request" -> listOf(
                    "${leadAddr}${introHi}$userTitle $liveStatus$returnSuffix, isliye abhi call pick nahi kar pa rahe. Free hote hi callback karne ka reminder de dunga!",
                    "Note kar liya$spaceAddr — $userTitle $liveStatus$returnSuffix, jaise hi free hote hain aapko call back kar lenge."
                )
                "location_check" -> listOf(
                    "${leadAddr}${introHi}$userTitle $liveStatus$returnSuffix. Free hote hi woh khud apna update bata denge!",
                    "$userTitle $liveStatus$returnSuffix — aapka message dekh liya hai$commaAddr, thodi der mein update kar denge."
                )
                "availability_check" -> listOf(
                    "${leadAddr}${introHi}$userTitle $liveStatus$returnSuffix, toh abhi free nahi hain. Jaise hi free hote hain aapko ping kar denge!",
                    "Abhi $userTitle $liveStatus$returnSuffix — free hote hi woh khud baat kar lenge$commaAddr."
                )
                "meetup_plan" -> listOf(
                    "${leadAddr}${introHi}plan ka message note kar liya hai! $userTitle $liveStatus$returnSuffix, free hote hi khud confirm kar denge.",
                    "Aapka plan dekh liya$spaceAddr — $userTitle $liveStatus$returnSuffix, free hote hi final bata denge."
                )
                "work_or_file_request" -> listOf(
                    "${leadAddr}${introHi}aapki request note kar li hai. $userTitle $liveStatus$returnSuffix, free hote hi bhej denge.",
                    "Dekh liya$spaceAddr — $userTitle $liveStatus$returnSuffix, free hote hi update de denge."
                )
                "urgent_ping" -> listOf(
                    "${leadAddr}${introHi}isko urgent mark kar diya hai! $userTitle $liveStatus$returnSuffix, free hote hi sabse pehle aapko reply karenge.",
                    "Urgent note kar liya$spaceAddr — $userTitle $liveStatus$returnSuffix, jaldi hi aapse contact karenge."
                )
                "acknowledgment" -> listOf(
                    if (isCasual) "Done$commaAddr, note kar liya hai!" else "Ji$spaceAddr, maine $userTitle ke liye note kar liya hai.",
                    "Theek hai$commaAddr, $userTitle ko update de dunga!"
                )
                "goodbye" -> listOf(
                    if (isCasual) "Take care$commaAddr! $userTitle free hote hi baat karenge." else "Take care$commaAddr, $userTitle baad mein aapse contact karenge.",
                    "Bye$commaAddr, $userTitle ko bata dunga!"
                )
                "greeting_checkin" -> listOf(
                    "${withGreetingPrefix("Hey", sender, "! ")}${introHi}$userTitle $liveStatus$returnSuffix, baaki sab badhiya hai. Free hote hi aapse baat karenge!",
                    "${withGreetingPrefix("Hi", sender)}${introHi}$userTitle $liveStatus$returnSuffix — aapka message unhe bata dunga."
                )
                else -> listOf(
                    "${leadAddr}${introHi}aapka message padh liya. $userTitle $liveStatus$returnSuffix, free hote hi khud proper reply denge.",
                    "Note kar liya$spaceAddr — $userTitle $liveStatus$returnSuffix, thodi der mein reply kar denge."
                )
            }
        }
    }
}
