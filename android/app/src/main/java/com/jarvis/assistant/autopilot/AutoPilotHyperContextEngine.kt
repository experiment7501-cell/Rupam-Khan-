package com.jarvis.assistant.autopilot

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
import com.jarvis.assistant.data.ContactResolver
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.MemoryRecallEngine
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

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
    val derivedSituationHint: String = ""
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
    val contactRuleMode: ContactAutoPilotRuleMode? = null,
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

data class AutoPilotHyperContext(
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
            if (safeLiveCues.isNotEmpty()) {
                append("- Live Device Situation: ${safeLiveCues.joinToString("; ")}\n")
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
            if (contactProfile.contactRuleMode == ContactAutoPilotRuleMode.ALWAYS_ALLOW) {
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
 * Local Auto-Reply Engine for JARVIS Android Message Auto-Pilot.
 */
object AutoPilotHyperContextEngine {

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

    private val STOP_WORDS = setOf(
        "the", "and", "for", "are", "you", "your", "this", "that", "with", "have", "from", "what",
        "when", "where", "will", "just", "like", "know", "about", "there", "here", "bhai", "yaar",
        "bro", "dude", "sir", "mam", "haan", "nahi", "kya", "hai", "hain", "hoon", "kar", "karo",
        "raha", "rahe", "rahi", "tum", "aap", "main", "mera", "tera", "apna", "ekhon", "tumi", "tui",
        "ami", "amar", "tomar", "tor", "kore", "korcho", "kemon", "acho", "achis", "bhalo", "bol",
        "bolo", "batao", "abhi", "thoda", "bahut", "please", "pls", "plz", "hey", "hello", "hi",
        "hii", "hiii", "hlo", "ok", "okay", "hmm", "accha", "acha", "theek", "thik"
    )

    /**
     * Strictly detects pure emoji messages (e.g. "😂😂", "👍", "❤️🔥") and emoji-only replies
     * (e.g. "Replied to your message: 😂", "\"ok\" 👍") so Auto-Pilot ignores them cleanly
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
            cp in 0x2600..0x27BF ||
            cp in 0x2300..0x23FF ||
            cp in 0x2B00..0x2BFF ||
            cp == 0x2764 ||
            cp == 0x2665 ||
            cp == 0x203C ||
            cp == 0x2049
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
        nowMs: Long = System.currentTimeMillis()
    ): AutoPilotHyperContext {
        val deviceSituation = captureLiveDeviceSituation(context, nowMs)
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
        return AutoPilotHyperContext(
            deviceSituation = deviceSituation,
            scheduleAndDirectives = scheduleAndDirectives,
            contactProfile = contactProfile,
            threadArc = threadArc
        )
    }

    private fun captureLiveDeviceSituation(context: Context?, nowMs: Long): LiveDeviceSituation {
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
                circadianPhase = circadianPhase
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
            JarvisAccessibilityService.getInstance()?.foregroundPackageName.orEmpty().trim()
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
            derivedSituationHint = hint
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
                ContactResolver.resolve(senderName, contacts, aliases).firstOrNull()?.contact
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
            matchedContact != null && (nicks.isNotEmpty() || notes.isNotEmpty() || rule?.ruleMode == ContactAutoPilotRuleMode.ALWAYS_ALLOW) ->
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
     * auto-sends a genuinely context-aware, Roman-script, non-repetitive assistant reply immediately.
     */
    @JvmStatic
    fun buildHyperAwareLocalReply(
        config: UserPersonalizationConfig,
        senderName: String,
        incomingMessage: String,
        detectedLanguage: String,
        hyperContext: AutoPilotHyperContext,
        previousJarvisReplies: List<String> = emptyList()
    ): Pair<String, String> {
        val cleanSender = senderName.trim().ifEmpty { "friend" }
        val lower = incomingMessage.lowercase(Locale.ROOT)
        val tier = hyperContext.contactProfile.relationshipTier
        val isCasual = tier == RelationshipTier.CLOSE_FRIEND ||
            tier == RelationshipTier.CLOSE_FAMILY ||
            hyperContext.contactProfile.pronounRegister == PronounRegister.INFORMAL_TU_TUI
        val skipIntro = hyperContext.threadArc.shouldSkipAssistantIntro
        val userTitle = if (isCasual && config.userName.isNotBlank()) config.userName.trim() else config.formattedUserTitle
        val assistant = config.assistantName.trim().ifEmpty { "JARVIS" }

        // Determine safe live status phrase based on Privacy Firewall
        val allowPersonalLive = tier == RelationshipTier.CLOSE_FAMILY ||
            tier == RelationshipTier.CLOSE_FRIEND ||
            tier == RelationshipTier.ACQUAINTANCE
        val liveStatus = when {
            config.customBusyMessage.trim().isNotEmpty() -> config.customBusyMessage.trim()
            hyperContext.deviceSituation.isInVoiceOrVoipCall -> when (detectedLanguage) {
                "benglish" -> "ekhon ekta call-e achen"
                "english" -> "on a phone call right now"
                else -> "abhi ek call pe hain"
            }
            allowPersonalLive && hyperContext.deviceSituation.foregroundActivityCategory == "driving_navigation" -> when (detectedLanguage) {
                "benglish" -> "ekhon drive korchen"
                "english" -> "driving right now"
                else -> "abhi drive kar rahe hain"
            }
            allowPersonalLive && hyperContext.deviceSituation.foregroundActivityCategory == "gaming" -> when (detectedLanguage) {
                "benglish" -> "ekhon game khelche"
                "english" -> "in the middle of a game right now"
                else -> "abhi game mein busy hai"
            }
            config.availabilityStatus == AvailabilityStatus.DRIVING -> when (detectedLanguage) {
                "benglish" -> "ekhon drive korchen"
                "english" -> "driving right now"
                else -> "abhi drive kar rahe hain"
            }
            config.availabilityStatus == AvailabilityStatus.SLEEPING -> when (detectedLanguage) {
                "benglish" -> "ekhon rest nicchen"
                "english" -> "resting right now"
                else -> "abhi aaram kar rahe hain"
            }
            config.availabilityStatus == AvailabilityStatus.GAMING -> when (detectedLanguage) {
                "benglish" -> "ekhon game khelchen"
                "english" -> "in the middle of a game right now"
                else -> "abhi game mein busy hain"
            }
            config.availabilityStatus == AvailabilityStatus.STUDYING -> when (detectedLanguage) {
                "benglish" -> "ekhon porashonay busy achen"
                "english" -> "focused on studying right now"
                else -> "abhi padhai mein busy hain"
            }
            else -> when (detectedLanguage) {
                "benglish" -> "ekhon phone theke ektu dure achen"
                "english" -> "away from the phone right now"
                else -> "abhi phone se thoda door hain"
            }
        }
        val returnSuffix = config.returnTimeNote.trim().takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()
        val topicHint = extractTopicKeyword(incomingMessage)

        // Classify message intent accurately
        val intent = when {
            Regex("\\b(call me|call kar|call koro|call kor|phone utha|pick up|ring|missed call|call back)\\b").containsMatchIn(lower) -> "call_request"
            Regex("\\b(kahan|kaha|where are you|kothay|kidhar|location|reached|pohcha|pahunche)\\b").containsMatchIn(lower) -> "location_check"
            Regex("\\b(free ho|free hai|free acho|free achis|are you free|time hai|baat karni|talk)\\b").containsMatchIn(lower) -> "availability_check"
            Regex("\\b(milte|meet|plan|chalega|chaloge|aaj shaam|kal|tomorrow|tonight|dinner|lunch|movie|party|kab aana|kobe)\\b").containsMatchIn(lower) -> "meetup_plan"
            Regex("\\b(file|pdf|link|send|bhej|bhejo|pathao|report|update|project|code|notes|assignment|document|mail)\\b").containsMatchIn(lower) -> "work_or_file_request"
            Regex("\\b(urgent|jaldi|asap|taratari|fast|important|zaroori)\\b").containsMatchIn(lower) -> "urgent_ping"
            Regex("\\b(thanks|thank you|thx|shukriya|dhonnobad|ok|okay|theek hai|thik ache|accha|done|got it|cool)\\b").containsMatchIn(lower) && incomingMessage.length <= 40 -> "acknowledgment"
            Regex("\\b(good night|gn|bye|tata|see you|subho ratri|chalta hoon)\\b").containsMatchIn(lower) -> "goodbye"
            Regex("\\b(kemon acho|kemon achis|kaise ho|kaisa hai|how are you|kya haal|ki khobor|wassup|what's up|hey|hello|hi|good morning|good evening|namaste)\\b").containsMatchIn(lower) -> "greeting_checkin"
            incomingMessage.contains("?") || Regex("\\b(kya|kab|kaise|kyun|ki|kokhon|keno|what|when|why|how|can you|will you)\\b").containsMatchIn(lower) -> "specific_question"
            else -> "general_message"
        }

        val candidates = buildIntentCandidates(
            lang = detectedLanguage,
            intent = intent,
            sender = cleanSender,
            userTitle = userTitle,
            assistant = assistant,
            liveStatus = liveStatus,
            returnSuffix = returnSuffix,
            topicHint = topicHint,
            isCasual = isCasual,
            skipIntro = skipIntro
        )

        val prevNorms = previousJarvisReplies.map { it.lowercase(Locale.ROOT).take(42) }.toSet()
        val chosen = candidates.firstOrNull { cand ->
            val prefix = cand.lowercase(Locale.ROOT).take(42)
            prevNorms.none { it == prefix }
        } ?: candidates.first()

        return chosen to intent
    }

    private fun extractTopicKeyword(message: String): String {
        val tokens = message
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 4 && it !in STOP_WORDS && !it.all { ch -> ch.isDigit() } }
        return tokens.firstOrNull().orEmpty()
    }

    private fun buildIntentCandidates(
        lang: String,
        intent: String,
        sender: String,
        userTitle: String,
        assistant: String,
        liveStatus: String,
        returnSuffix: String,
        topicHint: String,
        isCasual: Boolean,
        skipIntro: Boolean
    ): List<String> {
        val introHi = if (skipIntro) "" else "Main $assistant bol raha hoon — "
        val introBn = if (skipIntro) "" else "Ami $assistant bolchi — "
        val introEn = if (skipIntro) "" else "This is $assistant — "
        val topicTagHi = if (topicHint.isNotEmpty()) " ($topicHint ke baare mein)" else ""
        val topicTagBn = if (topicHint.isNotEmpty()) " ($topicHint niye)" else ""
        val topicTagEn = if (topicHint.isNotEmpty()) " about $topicHint" else ""

        return when (lang) {
            "benglish" -> when (intent) {
                "call_request" -> listOf(
                    "${introBn}$userTitle $liveStatus$returnSuffix, tai ekhon call dhorben na. Free holei tomake call back korar kotha bole dicchi!",
                    "Note kore nilam $sender — $userTitle $liveStatus$returnSuffix, uni free holei call back korben."
                )
                "location_check" -> listOf(
                    "${introBn}$userTitle $liveStatus$returnSuffix. Uni free holei nijer update tomake janaben!",
                    "$userTitle $liveStatus$returnSuffix — ami tomar message ta dekhe nilam, ektu por reply korben."
                )
                "availability_check" -> listOf(
                    "${introBn}$userTitle $liveStatus$returnSuffix, tai ekhon kotha bola mushkil. Free holei tomake ping korben!",
                    "Ekhon $userTitle $liveStatus$returnSuffix — free howar sathe sathei tomake janaben."
                )
                "meetup_plan" -> listOf(
                    "${introBn}plan-er kotha ta note kore nilam$topicTagBn! $userTitle $liveStatus$returnSuffix, free holei nije confirm korben.",
                    "Tomar plan-er message ta peye gechi$topicTagBn — $userTitle $liveStatus$returnSuffix, free holei confirm korben."
                )
                "work_or_file_request" -> listOf(
                    "${introBn}tomar request ta note kore rakhlam$topicTagBn. $userTitle $liveStatus$returnSuffix, free holei pathiye deben.",
                    "Dekhe nilam $sender$topicTagBn — $userTitle $liveStatus$returnSuffix, free holei update deben."
                )
                "urgent_ping" -> listOf(
                    "${introBn}eta urgent hisebe mark kore nilam! $userTitle $liveStatus$returnSuffix, uni free holei sobar aage dekhe reply korben.",
                    "Urgent note kore rakhlam $sender — $userTitle $liveStatus$returnSuffix, taratari jogajog korben."
                )
                "acknowledgment" -> listOf(
                    if (isCasual) "Thik ache $sender, note kore rakhlam!" else "Dhonnobad $sender, ami $userTitle-ke janiye rakhbo.",
                    "Got it $sender, sob update note kora ache!"
                )
                "goodbye" -> listOf(
                    if (isCasual) "Take care $sender! $userTitle free holei kotha hobe." else "Bhalo thakben $sender! $userTitle pore jogajog korben.",
                    "Bye $sender, $userTitle-ke janiye rakhbo!"
                )
                "greeting_checkin" -> listOf(
                    "Hey $sender! ${introBn}$userTitle $liveStatus$returnSuffix, tobe sob bhalo ache. Tomar message ta janiye rakhbo!",
                    "Hi $sender, ${introBn}$userTitle $liveStatus$returnSuffix. Free holei tomar sathe kotha bolben!"
                )
                else -> listOf(
                    "${introBn}tomar message ta porlam$topicTagBn. $userTitle $liveStatus$returnSuffix, free holei nije clear reply deben.",
                    "Note kore nilam $sender$topicTagBn — $userTitle $liveStatus$returnSuffix, uni ektu porei reply korben."
                )
            }

            "english" -> when (intent) {
                "call_request" -> listOf(
                    "${introEn}$userTitle is $liveStatus$returnSuffix so they can't pick up right now. I've flagged your call request so they ring you back as soon as free!",
                    "Noted, $sender — $userTitle is $liveStatus$returnSuffix, and I'll remind them to call you back right away."
                )
                "location_check" -> listOf(
                    "${introEn}$userTitle is $liveStatus$returnSuffix. They'll share their exact update with you as soon as they're free!",
                    "Got your check-in, $sender — $userTitle is $liveStatus$returnSuffix and will message you back shortly."
                )
                "availability_check" -> listOf(
                    "${introEn}$userTitle is $liveStatus$returnSuffix, so they aren't free right this minute. I'll have them ping you once available!",
                    "$userTitle is $liveStatus$returnSuffix — I've noted your check-in and they'll reach out as soon as they free up."
                )
                "meetup_plan" -> listOf(
                    "${introEn}I've noted your plan$topicTagEn! $userTitle is $liveStatus$returnSuffix and will confirm with you personally once free.",
                    "Got your plan message$topicTagEn, $sender — $userTitle is $liveStatus$returnSuffix and will confirm shortly."
                )
                "work_or_file_request" -> listOf(
                    "${introEn}I've logged your request$topicTagEn. $userTitle is $liveStatus$returnSuffix and will send the update as soon as they're back.",
                    "Noted your request$topicTagEn, $sender — $userTitle is $liveStatus$returnSuffix and will follow up shortly."
                )
                "urgent_ping" -> listOf(
                    "${introEn}I've marked this as urgent! $userTitle is $liveStatus$returnSuffix and I'll make sure they see this first once free.",
                    "Flagged as high priority, $sender — $userTitle is $liveStatus$returnSuffix and will respond as quickly as possible."
                )
                "acknowledgment" -> listOf(
                    "Got it, $sender — I'll pass that along to $userTitle!",
                    "Sounds good, $sender — all noted for $userTitle."
                )
                "goodbye" -> listOf(
                    "Take care, $sender! I'll let $userTitle know you reached out.",
                    "Talk soon, $sender — I've kept $userTitle updated!"
                )
                "greeting_checkin" -> listOf(
                    "Hey $sender! ${introEn}$userTitle is $liveStatus$returnSuffix, all good otherwise. I'll let them know you pinged!",
                    "Hi $sender, ${introEn}$userTitle is $liveStatus$returnSuffix and will catch up with you once free."
                )
                else -> listOf(
                    "${introEn}I saw your message$topicTagEn. $userTitle is $liveStatus$returnSuffix and will get back to you personally once free.",
                    "Noted your message$topicTagEn, $sender — $userTitle is $liveStatus$returnSuffix and will reply shortly."
                )
            }

            else -> when (intent) {
                "call_request" -> listOf(
                    "${introHi}$userTitle $liveStatus$returnSuffix, isliye abhi call pick nahi kar pa rahe. Free hote hi callback karne ka reminder de dunga!",
                    "Note kar liya $sender — $userTitle $liveStatus$returnSuffix, jaise hi free hote hain aapko call back kar lenge."
                )
                "location_check" -> listOf(
                    "${introHi}$userTitle $liveStatus$returnSuffix. Free hote hi woh khud apna update bata denge!",
                    "$userTitle $liveStatus$returnSuffix — aapka message dekh liya hai, thodi der mein update kar denge."
                )
                "availability_check" -> listOf(
                    "${introHi}$userTitle $liveStatus$returnSuffix, toh abhi free nahi hain. Jaise hi free hote hain aapko ping kar denge!",
                    "Abhi $userTitle $liveStatus$returnSuffix — free hote hi woh khud baat kar lenge."
                )
                "meetup_plan" -> listOf(
                    "${introHi}plan ka message note kar liya hai$topicTagHi! $userTitle $liveStatus$returnSuffix, free hote hi khud confirm kar denge.",
                    "Aapka plan dekh liya $sender$topicTagHi — $userTitle $liveStatus$returnSuffix, free hote hi final bata denge."
                )
                "work_or_file_request" -> listOf(
                    "${introHi}aapki request note kar li hai$topicTagHi. $userTitle $liveStatus$returnSuffix, free hote hi bhej denge.",
                    "Dekh liya $sender$topicTagHi — $userTitle $liveStatus$returnSuffix, free hote hi update de denge."
                )
                "urgent_ping" -> listOf(
                    "${introHi}isko urgent mark kar diya hai! $userTitle $liveStatus$returnSuffix, free hote hi sabse pehle aapko reply karenge.",
                    "Urgent note kar liya $sender — $userTitle $liveStatus$returnSuffix, jaldi hi aapse contact karenge."
                )
                "acknowledgment" -> listOf(
                    if (isCasual) "Done $sender, note kar liya hai!" else "Ji $sender, maine $userTitle ke liye note kar liya hai.",
                    "Theek hai $sender, $userTitle ko update de dunga!"
                )
                "goodbye" -> listOf(
                    if (isCasual) "Take care $sender! $userTitle free hote hi baat karenge." else "Take care $sender, $userTitle baad mein aapse contact karenge.",
                    "Bye $sender, $userTitle ko bata dunga!"
                )
                "greeting_checkin" -> listOf(
                    "Hey $sender! ${introHi}$userTitle $liveStatus$returnSuffix, baaki sab badhiya hai. Free hote hi aapse baat karenge!",
                    "Hi $sender, ${introHi}$userTitle $liveStatus$returnSuffix — aapka message unhe bata dunga."
                )
                else -> listOf(
                    "${introHi}aapka message padh liya$topicTagHi. $userTitle $liveStatus$returnSuffix, free hote hi khud proper reply denge.",
                    "Note kar liya $sender$topicTagHi — $userTitle $liveStatus$returnSuffix, thodi der mein reply kar denge."
                )
            }
        }
    }
}
