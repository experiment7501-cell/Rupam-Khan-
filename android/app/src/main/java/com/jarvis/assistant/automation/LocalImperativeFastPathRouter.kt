package com.jarvis.assistant.automation

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class LocalFastPathAction {
    YOUTUBE_PLAY,
    YOUTUBE_CONTROL,
    OPEN_APP,
    CLOSE_APP,
    CLEAR_RECENTS,
    PHONE_CALL,
    WHATSAPP_VIDEO_CALL,
    SEND_MESSAGE,
    SET_ALARM,
    SET_TIMER,
    SYSTEM_NAV,
    READ_NOTIFICATIONS,
    REEL_SCROLL,
    DEVICE_CONTROL
}

data class LocalFastPathMatch(
    val action: LocalFastPathAction,
    val target: String = "",
    val controlAction: String = "",
    val normalizedSignature: String = "",
    val remainingHeavyTask: String = "",
    val seconds: Double? = null,
    val platform: String = "",
    val messageBody: String = "",
    val numericValue: Int? = null,
    val alarmHour: Int? = null,
    val alarmMinute: Int? = null
) {
    val hasRemainingHeavyTask: Boolean get() = remainingHeavyTask.isNotBlank()
}

/**
 * Zero-API deterministic local imperative router shared by Chat input AND Live Voice
 * transcription/tool routing so local media/YouTube/app/call/message/alarm/device commands
 * execute instantly even during HTTP 429 quota exhaustion — with strict question and
 * conversational/past-tense exclusion guards, phonetic/filler cleanup ("per"/"par"/"pe"),
 * mixed-task splitting, and ~3.5s anti-double-launch dedup guard.
 */
object LocalImperativeFastPathRouter {

    const val DEFAULT_DEDUP_WINDOW_MS = 3_500L

    @Volatile
    var clockMsProvider: () -> Long = { System.currentTimeMillis() }

    private val recentDispatches = ConcurrentHashMap<String, Long>()

    private val PC_TARGET_REGEX = Regex(
        "\\b(?:pc|laptop|computer|desktop)\\s+(?:pe|par|per|mein|me|te)\\b|\\b(?:on|in)\\s+(?:my\\s+)?(?:pc|laptop|computer)\\b",
        RegexOption.IGNORE_CASE
    )

    private val QUESTION_REGEX = Regex(
        "(?:\\?$|^(?:kya|kaise|kyu|kyun|kaun|kab|kahan|kitna|kitni|kitne|what|why|how|who|when|where|which|explain|tell\\s+me\\s+about|meaning\\s+of|who\\s+is|what\\s+is|is\\s+it|can\\s+you\\s+explain)\\b|" +
            "\\b(?:kya\\s+hai|kaise\\s+karu|kaise\\s+kare|matlab\\s+kya|kaun\\s+hai|meaning\\s+kya|news\\s+batao|weather\\s+batao|score\\s+batao|price\\s+batao)\\b)",
        RegexOption.IGNORE_CASE
    )

    // Strict guard for high-impact actions (calls & messaging): never fire on questions,
    // advice-seeking, hypotheticals, or past-tense narration.
    private val NON_IMPERATIVE_COMM_REGEX = Regex(
        "\\b(?:kya|kyun|kyu|kaise|kab|kahan|kaun|karna\\s+chahiye|chahiye|aaya\\s+tha|bheja\\s+tha|kiya\\s+tha|bola\\s+tha|" +
            "call\\s+aaya|message\\s+aaya|msg\\s+aaya|should\\s+i|did\\s+i|have\\s+i|had\\s+sent|yesterday|kal\\s+|parso|" +
            "what\\s+if|agar\\s+main|matlab|explain|karenge|karunga|soch\\s+raha)\\b",
        RegexOption.IGNORE_CASE
    )

    private val MIXED_CONNECTOR_REGEX = Regex(
        "\\s+(?:aur\\s+phir|and\\s+then|phir|then|aur\\s+saath\\s+me(?:in)?|aur\\s+mera|and\\s+also|and\\s+help\\s+me|aur\\s+uske\\s+baad)\\s+",
        RegexOption.IGNORE_CASE
    )

    private val HEAVY_TASK_HINT_REGEX = Regex(
        "\\b(?:code|coding|assignment|essay|email|mail|report|summary|summarize|explain|write|draft|solve|debug|translate|plan|recipe|study|homework|ppt|presentation|pdf|research)\\b",
        RegexOption.IGNORE_CASE
    )

    private val YOUTUBE_PLAY_VERB_REGEX = Regex(
        "\\b(?:play|chalao|chala\\s+do|chala\\s+de|bajao|baja\\s+do|lagao|laga\\s+do|sunao|suna\\s+do|suno|gaana\\s+chalao|song\\s+chalao|video\\s+chalao)\\b",
        RegexOption.IGNORE_CASE
    )

    private val YOUTUBE_EXPLICIT_REGEX = Regex("\\b(?:youtube|yt)\\b", RegexOption.IGNORE_CASE)

    private val MUSIC_INTENT_HINT_REGEX = Regex(
        "\\b(?:song|gaana|gana|music|track|video|bhajan|rap|lofi|lo-fi|mashup|album|playlist|shorts|honey\\s+singh|hani\\s+singh|arijit|arjith|sidhu|atif|jubin|badshah|neha|shreya|diljit|kesharia|kesariya|tum\\s+hi\\s+ho)\\b",
        RegexOption.IGNORE_CASE
    )

    private val OPEN_APP_REGEX = Regex(
        "^(?:open|launch|start|kholo|khol\\s+do)\\s+([a-z0-9\\s.]{2,32})$|^([a-z0-9\\s.]{2,32})\\s+(?:kholo|khol\\s+do|open\\s+karo|launch\\s+karo)$",
        RegexOption.IGNORE_CASE
    )

    private val CLOSE_APP_REGEX = Regex(
        "^(?:close|quit|exit|band\\s+karo)\\s+([a-z0-9\\s.]{2,28})$|^([a-z0-9\\s.]{2,28})\\s+(?:close\\s+karo|band\\s+karo|band\\s+kar\\s+do)$",
        RegexOption.IGNORE_CASE
    )

    private val PHONETIC_REPLACEMENTS: List<Pair<Regex, String>> = listOf(
        Regex("\\bhani\\s+singh\\b", RegexOption.IGNORE_CASE) to "Honey Singh",
        Regex("\\bhoney\\s+sing\\b", RegexOption.IGNORE_CASE) to "Honey Singh",
        Regex("\\bar(?:i)?je+t(?:h)?\\s+sing(?:h)?\\b", RegexOption.IGNORE_CASE) to "Arijit Singh",
        Regex("\\barjit\\b", RegexOption.IGNORE_CASE) to "Arijit",
        Regex("\\bsidhu\\s+muse\\s*wala\\b", RegexOption.IGNORE_CASE) to "Sidhu Moose Wala",
        Regex("\\bkesharia\\b", RegexOption.IGNORE_CASE) to "Kesariya",
        Regex("\\badd\\s+skip\\b", RegexOption.IGNORE_CASE) to "ad skip",
        Regex("\\bskip\\s+add\\b", RegexOption.IGNORE_CASE) to "skip ad"
    )

    private val QUERY_NOISE_REGEX = Regex(
        "\\b(?:jarvis|please|plz|bhai|yaar|dost|zara|ek\\s+baar|thoda|youtube\\s+pe|youtube\\s+par|youtube\\s+per|youtube\\s+me(?:in)?|yt\\s+pe|yt\\s+per|" +
            "on\\s+youtube|in\\s+youtube|youtube|yt|per|search\\s+and\\s+play|play\\s+on|search|open|play|chalao|chala\\s+do|chala\\s+de|" +
            "bajao|baja\\s+do|lagao|laga\\s+do|sunao|suna\\s+do|dikhao|dikha\\s+do|karo|kar\\s+do|de|do|ka|ki|ke|ko|ek|gaana|gana|song|video)\\b",
        RegexOption.IGNORE_CASE
    )

    private val KNOWN_APP_BLOCKLIST_FROM_YOUTUBE = setOf(
        "whatsapp", "instagram", "insta", "facebook", "fb", "telegram", "chrome",
        "brave", "settings", "camera", "gallery", "photos", "files", "calculator",
        "maps", "google maps", "gmail", "spotify", "phone", "dialer", "contacts",
        "calendar", "clock", "alarm", "notes", "keep", "play store", "flipkart", "amazon"
    )

    private val MULTI_WORD_APP_WHITELIST = setOf(
        "google maps", "play store", "youtube music", "google photos", "google chrome",
        "google pay", "google keep", "google drive", "google calendar", "whatsapp business",
        "brave browser", "prime video", "apple music", "my files", "file manager"
    )

    private val NON_APP_CLOSE_WORDS = setOf(
        "torch", "flashlight", "flash", "light", "music", "gaana", "gana", "song",
        "volume", "sound", "brightness", "dnd", "ad", "ads", "alarm", "timer"
    )

    fun normalizePhonetics(raw: String): String {
        var text = raw.trim().replace(Regex("\\s+"), " ")
        for ((pattern, replacement) in PHONETIC_REPLACEMENTS) {
            text = pattern.replace(text, replacement)
        }
        return text
    }

    fun collapseConsecutiveDuplicateWords(raw: String): String {
        val tokens = raw.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.size <= 1) return tokens.joinToString(" ")
        val out = ArrayList<String>(tokens.size)
        for (tok in tokens) {
            val prev = out.lastOrNull()
            if (prev == null || !prev.equals(tok, ignoreCase = true)) {
                out.add(tok)
            }
        }
        return out.joinToString(" ")
    }

    fun cleanYouTubeSearchQuery(rawClause: String): String {
        val normalized = collapseConsecutiveDuplicateWords(normalizePhonetics(rawClause))
        var stripped = QUERY_NOISE_REGEX.replace(normalized, " ")
        stripped = stripped.replace(Regex("[?!।,;:\"]+"), " ")
        stripped = collapseConsecutiveDuplicateWords(stripped).trim(' ', '-', '.')
        return stripped
    }

    fun isQuestionLike(raw: String): Boolean {
        val text = raw.trim()
        if (text.isEmpty()) return false
        return QUESTION_REGEX.containsMatchIn(text)
    }

    private fun isSafeForCommAction(raw: String): Boolean {
        val t = raw.trim()
        if (t.isEmpty() || t.endsWith("?")) return false
        if (isQuestionLike(t)) return false
        return !NON_IMPERATIVE_COMM_REGEX.containsMatchIn(t)
    }

    private fun parseNotificationReadIntent(lower: String): LocalFastPathMatch? {
        if (Regex("\\b(?:read|padho|batao|check|show|dekho)\\b").containsMatchIn(lower) &&
            Regex("\\b(?:notification|notifications|unread\\s+msg|unread\\s+message|messages?)\\b").containsMatchIn(lower) &&
            !lower.contains("send") && !lower.contains("bhejo")
        ) {
            return LocalFastPathMatch(
                action = LocalFastPathAction.READ_NOTIFICATIONS,
                normalizedSignature = "notif:read"
            )
        }
        return null
    }

    private fun parseTimerOrAlarm(lower: String, trailingHeavy: String): LocalFastPathMatch? {
        // Timer: "5 minute ka timer set karo", "set timer for 30 seconds", "2 min timer lagao"
        if (lower.contains("timer")) {
            val durMatch = Regex("(\\d+)\\s*(h|hr|hrs|hours?|ghante?|m|min|mins|minutes?|s|sec|secs|seconds?)").find(lower)
            if (durMatch != null) {
                val n = durMatch.groupValues[1].toIntOrNull() ?: return null
                val unit = durMatch.groupValues[2]
                val totalSec = when {
                    unit.startsWith("h") || unit.startsWith("g") -> n * 3600
                    unit.startsWith("m") -> n * 60
                    else -> n
                }.coerceAtLeast(1)
                return LocalFastPathMatch(
                    action = LocalFastPathAction.SET_TIMER,
                    seconds = totalSec.toDouble(),
                    numericValue = totalSec,
                    normalizedSignature = "timer:$totalSec",
                    remainingHeavyTask = trailingHeavy
                )
            }
        }

        // Alarm: "7 baje ka alarm lagao", "set alarm for 7:30 am", "subah 6:15 alarm"
        if (lower.contains("alarm")) {
            val hmMatch = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|baje)?").find(lower)
            if (hmMatch != null && (lower.contains("set") || lower.contains("laga") || lower.contains("baje") || lower.contains("karo") || lower.contains("for"))) {
                var hour = hmMatch.groupValues[1].toIntOrNull() ?: return null
                val minute = hmMatch.groupValues[2].toIntOrNull() ?: 0
                val meridiem = hmMatch.groupValues[3]
                if (meridiem == "pm" && hour in 1..11) hour += 12
                else if (meridiem == "am" && hour == 12) hour = 0
                else if (meridiem.isBlank() && (lower.contains("shaam") || lower.contains("raat") || lower.contains("evening") || lower.contains("night")) && hour in 1..11) {
                    hour += 12
                }
                if (hour in 0..23 && minute in 0..59) {
                    return LocalFastPathMatch(
                        action = LocalFastPathAction.SET_ALARM,
                        alarmHour = hour,
                        alarmMinute = minute,
                        normalizedSignature = "alarm:$hour:$minute",
                        remainingHeavyTask = trailingHeavy
                    )
                }
            }
        }
        return null
    }

    private fun parseMessagingIntent(normalized: String, lower: String, trailingHeavy: String): LocalFastPathMatch? {
        if (!isSafeForCommAction(normalized)) return null

        val platform = when {
            lower.contains("whatsapp") || Regex("\\bwa\\b").containsMatchIn(lower) -> "whatsapp"
            lower.contains("telegram") || Regex("\\btg\\b").containsMatchIn(lower) -> "telegram"
            lower.contains("instagram") || Regex("\\b(?:insta|ig)\\b").containsMatchIn(lower) -> "instagram"
            Regex("\\bsms\\b").containsMatchIn(lower) -> "sms"
            else -> ""
        }
        if (platform.isEmpty()) return null

        // Pattern A: "send <msg> to <recipient> on whatsapp" / "whatsapp send <msg> to <recipient>"
        val sendEn = Regex(
            "(?:on\\s+(?:whatsapp|wa|telegram|tg|instagram|insta|ig|sms)\\s+)?(?:send|text|dm|message|msg)\\s+(?:a\\s+)?(?:message|msg|dm\\s+)?(.+?)\\s+to\\s+([a-z0-9@_+\\s]{2,28}?)(?:\\s+(?:on|via|in)\\s+(?:whatsapp|wa|telegram|tg|instagram|insta|ig|sms))?$",
            RegexOption.IGNORE_CASE
        ).find(normalized)
        if (sendEn != null) {
            val msg = sendEn.groupValues[1].trim(' ', '"', '\'')
            val recipient = sendEn.groupValues[2].trim(' ', '"', '\'')
            if (msg.isNotBlank() && recipient.isNotBlank()) {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.SEND_MESSAGE,
                    target = recipient,
                    platform = platform,
                    messageBody = msg,
                    normalizedSignature = "msg:$platform:${recipient.lowercase(Locale.ROOT)}:${msg.lowercase(Locale.ROOT).take(24)}",
                    remainingHeavyTask = trailingHeavy
                )
            }
        }

        // Pattern B: "whatsapp pe Rahul ko hi bol do / bhejo" / "Rahul ko whatsapp pe hello send karo"
        val sendHi = Regex(
            "(?:(?:whatsapp|wa|telegram|tg|instagram|insta|ig|sms)\\s+(?:pe|par|per|me|mein)\\s+)?([a-z0-9@_+\\s]{2,26}?)\\s+ko\\s+(?:(?:whatsapp|wa|telegram|tg|instagram|insta|ig|sms)\\s+(?:pe|par|per|me|mein)\\s+)?(?:message|msg|dm)?\\s*(.+?)\\s+(?:bhej\\s*do|bhejo|bhej\\s*de|send\\s+karo|send\\s+kar\\s+do|dm\\s+karo)$",
            RegexOption.IGNORE_CASE
        ).find(normalized)
        if (sendHi != null) {
            val recipient = sendHi.groupValues[1]
                .replace(Regex("^(?:jarvis|please|plz|bhai|yaar|whatsapp|wa|telegram|tg|instagram|insta|ig|sms|pe|par|per)\\s+", RegexOption.IGNORE_CASE), "")
                .trim(' ', '"', '\'')
            val msg = sendHi.groupValues[2].trim(' ', '"', '\'')
            if (recipient.isNotBlank() && msg.isNotBlank()) {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.SEND_MESSAGE,
                    target = recipient,
                    platform = platform,
                    messageBody = msg,
                    normalizedSignature = "msg:$platform:${recipient.lowercase(Locale.ROOT)}:${msg.lowercase(Locale.ROOT).take(24)}",
                    remainingHeavyTask = trailingHeavy
                )
            }
        }

        return null
    }

    private fun parseCallIntent(normalized: String, lower: String, trailingHeavy: String): LocalFastPathMatch? {
        if (!isSafeForCommAction(normalized)) return null

        val isWaVideo = lower.contains("video call") && (lower.contains("whatsapp") || Regex("\\bwa\\b").containsMatchIn(lower))
        if (isWaVideo) {
            val targetEn = Regex("whatsapp\\s+video\\s+call\\s+([a-z0-9+_\\s]{2,28})$", RegexOption.IGNORE_CASE).find(normalized)
                ?: Regex("video\\s+call\\s+([a-z0-9+_\\s]{2,28})\\s+(?:on|via)\\s+whatsapp$", RegexOption.IGNORE_CASE).find(normalized)
                ?: Regex("([a-z0-9+_\\s]{2,28})\\s+ko\\s+whatsapp\\s+(?:pe|par|per)?\\s*video\\s+call", RegexOption.IGNORE_CASE).find(normalized)
            val recipient = targetEn?.groupValues?.get(1)?.trim()
                ?.replace(Regex("^(?:jarvis|please|plz|bhai|to)\\s+", RegexOption.IGNORE_CASE), "")
                ?.trim().orEmpty()
            if (recipient.isNotBlank()) {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.WHATSAPP_VIDEO_CALL,
                    target = recipient,
                    platform = "whatsapp",
                    normalizedSignature = "wa_vcall:${recipient.lowercase(Locale.ROOT)}",
                    remainingHeavyTask = trailingHeavy
                )
            }
        }

        // Standard phone call: "call Mom", "call 9876543210", "Mom ko call karo", "Papa ko phone lagao"
        val callHi = Regex(
            "^(?:jarvis\\s+|please\\s+|plz\\s+|bhai\\s+)?([a-z0-9+_\\s]{2,26}?)\\s+ko\\s+(?:call|phone|dial)\\s+(?:karo|kar\\s+do|lagao|laga\\s+do)$",
            RegexOption.IGNORE_CASE
        ).find(normalized)
        val callEn = Regex(
            "^(?:jarvis\\s+|please\\s+|plz\\s+)?(?:call|dial|phone)\\s+([a-z0-9+_\\s]{2,26})$",
            RegexOption.IGNORE_CASE
        ).find(normalized)
        val rawTarget = (callHi?.groupValues?.get(1) ?: callEn?.groupValues?.get(1))?.trim().orEmpty()
        if (rawTarget.isNotBlank() &&
            !rawTarget.equals("history", ignoreCase = true) &&
            !rawTarget.equals("logs", ignoreCase = true) &&
            !rawTarget.equals("me", ignoreCase = true) &&
            !rawTarget.contains("video", ignoreCase = true) &&
            !rawTarget.contains("back", ignoreCase = true)
        ) {
            return LocalFastPathMatch(
                action = LocalFastPathAction.PHONE_CALL,
                target = rawTarget,
                normalizedSignature = "call:${rawTarget.lowercase(Locale.ROOT)}",
                remainingHeavyTask = trailingHeavy
            )
        }
        return null
    }

    fun parse(rawInput: String): LocalFastPathMatch? {
        val trimmed = rawInput.trim()
        if (trimmed.length < 3) return null
        if (PC_TARGET_REGEX.containsMatchIn(trimmed)) return null

        // Split mixed command + heavy task (e.g. "YouTube pe Honey Singh chalao aur mera coding assignment kar do")
        var primaryClause = trimmed
        var trailingHeavy = ""
        val splitMatch = MIXED_CONNECTOR_REGEX.find(trimmed)
        if (splitMatch != null) {
            val left = trimmed.substring(0, splitMatch.range.first).trim()
            val right = trimmed.substring(splitMatch.range.last + 1).trim()
            if (left.length >= 3 && right.length >= 4 && HEAVY_TASK_HINT_REGEX.containsMatchIn(right)) {
                primaryClause = left
                trailingHeavy = right
            }
        }

        val lowerFull = collapseConsecutiveDuplicateWords(normalizePhonetics(primaryClause)).lowercase(Locale.ROOT)
        parseNotificationReadIntent(lowerFull)?.let { return it }

        if (isQuestionLike(primaryClause)) return null

        val normalized = collapseConsecutiveDuplicateWords(normalizePhonetics(primaryClause))
        val lower = normalized.lowercase(Locale.ROOT)

        // 1. YouTube playback controls (ad skip, next/prev, pause/resume, seek)
        if (Regex("\\b(?:skip\\s+ad|ad\\s+skip|ad\\s+hatao|ad\\s+band\\s+karo)\\b").containsMatchIn(lower)) {
            return LocalFastPathMatch(
                action = LocalFastPathAction.YOUTUBE_CONTROL,
                controlAction = "skip_ad",
                normalizedSignature = "yt_ctrl:skip_ad",
                remainingHeavyTask = trailingHeavy
            )
        }
        if (Regex("\\b(?:next\\s+video|agla\\s+video|next\\s+song|agla\\s+gaana|skip\\s+video)\\b").containsMatchIn(lower)) {
            return LocalFastPathMatch(
                action = LocalFastPathAction.YOUTUBE_CONTROL,
                controlAction = "next_video",
                normalizedSignature = "yt_ctrl:next_video",
                remainingHeavyTask = trailingHeavy
            )
        }
        if (Regex("\\b(?:prev(?:ious)?\\s+video|pichla\\s+video|prev(?:ious)?\\s+song|pichla\\s+gaana)\\b").containsMatchIn(lower)) {
            return LocalFastPathMatch(
                action = LocalFastPathAction.YOUTUBE_CONTROL,
                controlAction = "prev_video",
                normalizedSignature = "yt_ctrl:prev_video",
                remainingHeavyTask = trailingHeavy
            )
        }
        val seekMatch = Regex("(\\d+(?:\\.\\d+)?)\\s*(?:s|sec|seconds?)?\\s*(aage|forward|piche|pichhe|peeche|back|rewind)").find(lower)
        if (seekMatch != null && (lower.contains("youtube") || lower.contains("video") || lower.contains("aage") || lower.contains("pich") || lower.contains("rewind"))) {
            val secs = seekMatch.groupValues[1].toDoubleOrNull() ?: 10.0
            val dir = seekMatch.groupValues[2]
            val back = dir.contains("pich") || dir.contains("peech") || dir.contains("back") || dir.contains("rewind")
            val ctrl = if (back) "seek_backward" else "seek_forward"
            return LocalFastPathMatch(
                action = LocalFastPathAction.YOUTUBE_CONTROL,
                controlAction = ctrl,
                seconds = secs,
                normalizedSignature = "yt_ctrl:$ctrl:${secs.toInt()}",
                remainingHeavyTask = trailingHeavy
            )
        }

        // 2. Reels / Shorts / Scroll reflexes & System navigation
        when {
            Regex("^(?:agla\\s+reel|next\\s+reel|next\\s+short|agla\\s+short)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.REEL_SCROLL,
                    controlAction = "next_reel",
                    normalizedSignature = "reel:next",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("^(?:pichla\\s+reel|prev(?:ious)?\\s+reel|prev(?:ious)?\\s+short)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.REEL_SCROLL,
                    controlAction = "prev_reel",
                    normalizedSignature = "reel:prev",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("^(?:scroll\\s+down|neeche\\s+scroll)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.REEL_SCROLL,
                    controlAction = "scroll_down",
                    normalizedSignature = "scroll:down",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("^(?:scroll\\s+up|upar\\s+scroll)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.REEL_SCROLL,
                    controlAction = "scroll_up",
                    normalizedSignature = "scroll:up",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("^(?:go\\s+home|home\\s+jao|home\\s+screen\\s+pe\\s+jao|home\\s+pe\\s+jao)$").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.SYSTEM_NAV,
                    controlAction = "home",
                    normalizedSignature = "nav:home",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("^(?:go\\s+back|back\\s+jao|peeche\\s+jao|piche\\s+jao)$").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.SYSTEM_NAV,
                    controlAction = "back",
                    normalizedSignature = "nav:back",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("\\b(?:take\\s+(?:a\\s+)?screenshot|screenshot\\s+lo|screenshot\\s+le(?:\\s+lo)?|screenshot\\s+khicho)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.SYSTEM_NAV,
                    controlAction = "screenshot",
                    normalizedSignature = "nav:screenshot",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("\\b(?:clear\\s+(?:all\\s+)?recent(?:s|\\s+apps)?|saare\\s+recent\\s+apps\\s+band\\s+karo|close\\s+all\\s+apps)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.CLEAR_RECENTS,
                    normalizedSignature = "apps:clear_recents",
                    remainingHeavyTask = trailingHeavy
                )
            }
        }

        // 3. Device controls (torch, exact volume/brightness %, DND, media play/pause/mute)
        val volPct = Regex("\\b(?:volume|awaaz|awaz|sound)\\b.*?(\\d{1,3})\\s*%?").find(lower)
            ?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (volPct != null && volPct in 0..100 && !lower.contains("up") && !lower.contains("down")) {
            return LocalFastPathMatch(
                action = LocalFastPathAction.DEVICE_CONTROL,
                controlAction = "volume_set",
                numericValue = volPct,
                normalizedSignature = "dev:volume_set:$volPct",
                remainingHeavyTask = trailingHeavy
            )
        }
        val brightPct = Regex("\\bbrightness\\b.*?(\\d{1,3})\\s*%?").find(lower)
            ?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (brightPct != null && brightPct in 1..100 && !lower.contains("up") && !lower.contains("down")) {
            return LocalFastPathMatch(
                action = LocalFastPathAction.DEVICE_CONTROL,
                controlAction = "brightness_set",
                numericValue = brightPct,
                normalizedSignature = "dev:brightness_set:$brightPct",
                remainingHeavyTask = trailingHeavy
            )
        }

        when {
            Regex("\\b(?:torch\\s+on|flashlight\\s+on|torch\\s+jalao|flash\\s+jalao|light\\s+jalao)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.DEVICE_CONTROL,
                    controlAction = "torch_on",
                    normalizedSignature = "dev:torch_on",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("\\b(?:torch\\s+off|flashlight\\s+off|torch\\s+band|flash\\s+band|light\\s+band)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.DEVICE_CONTROL,
                    controlAction = "torch_off",
                    normalizedSignature = "dev:torch_off",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("\\b(?:dnd\\s+on|do\\s+not\\s+disturb\\s+on|dnd\\s+chalu|dnd\\s+enable)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.DEVICE_CONTROL,
                    controlAction = "dnd_on",
                    normalizedSignature = "dev:dnd_on",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("\\b(?:dnd\\s+off|do\\s+not\\s+disturb\\s+off|dnd\\s+band|dnd\\s+disable)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.DEVICE_CONTROL,
                    controlAction = "dnd_off",
                    normalizedSignature = "dev:dnd_off",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("\\b(?:volume\\s+up|awaaz\\s+badhao|awaz\\s+badhao|sound\\s+badhao)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.DEVICE_CONTROL,
                    controlAction = "volume_up",
                    normalizedSignature = "dev:volume_up",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("\\b(?:volume\\s+down|awaaz\\s+kam|awaz\\s+kam|sound\\s+kam)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.DEVICE_CONTROL,
                    controlAction = "volume_down",
                    normalizedSignature = "dev:volume_down",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("\\b(?:brightness\\s+up|brightness\\s+badhao)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.DEVICE_CONTROL,
                    controlAction = "brightness_up",
                    normalizedSignature = "dev:brightness_up",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("\\b(?:brightness\\s+down|brightness\\s+kam)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.DEVICE_CONTROL,
                    controlAction = "brightness_down",
                    normalizedSignature = "dev:brightness_down",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("\\b(?:pause\\s+music|music\\s+pause|gaana\\s+roko|gaana\\s+band|video\\s+pause|pause\\s+video)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.YOUTUBE_CONTROL,
                    controlAction = "pause",
                    normalizedSignature = "yt_ctrl:pause",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("\\b(?:resume\\s+music|music\\s+resume|gaana\\s+resume|video\\s+resume|resume\\s+video)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.YOUTUBE_CONTROL,
                    controlAction = "play",
                    normalizedSignature = "yt_ctrl:play",
                    remainingHeavyTask = trailingHeavy
                )
            }
            Regex("\\b(?:mute\\s+media|mute\\s+audio|mute\\s+youtube|audio\\s+mute)\\b").containsMatchIn(lower) -> {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.YOUTUBE_CONTROL,
                    controlAction = "toggle_mute",
                    normalizedSignature = "yt_ctrl:toggle_mute",
                    remainingHeavyTask = trailingHeavy
                )
            }
        }

        // 4. Alarms & Timers
        parseTimerOrAlarm(lower, trailingHeavy)?.let { return it }

        // 5. Messaging & Calls (strictly guarded against questions/advice/past-tense)
        parseMessagingIntent(normalized, lower, trailingHeavy)?.let { return it }
        parseCallIntent(normalized, lower, trailingHeavy)?.let { return it }

        // 6. Close single app ("close YouTube", "Instagram band karo") before YouTube play/search
        val strippedAppClause = lower.replace(Regex("\\b(?:jarvis|please|plz|bhai|yaar|zara)\\b"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val closeMatch = CLOSE_APP_REGEX.find(strippedAppClause)
        if (closeMatch != null) {
            val rawClose = (closeMatch.groupValues[1].ifBlank { closeMatch.groupValues[2] }).trim()
            if (rawClose.isNotBlank() && rawClose !in NON_APP_CLOSE_WORDS &&
                (!rawClose.contains(" ") || rawClose in MULTI_WORD_APP_WHITELIST)
            ) {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.CLOSE_APP,
                    target = rawClose,
                    normalizedSignature = "close_app:${rawClose.lowercase(Locale.ROOT)}",
                    remainingHeavyTask = trailingHeavy
                )
            }
        }

        // 7. Whitelisted multi-word app launch ("YouTube Music kholo", "Google Maps open karo")
        val appMatch = OPEN_APP_REGEX.find(strippedAppClause)
        val rawOpenApp = appMatch?.let { (it.groupValues[1].ifBlank { it.groupValues[2] }).trim() }.orEmpty()
        if (rawOpenApp.isNotBlank() && rawOpenApp in MULTI_WORD_APP_WHITELIST) {
            return LocalFastPathMatch(
                action = LocalFastPathAction.OPEN_APP,
                target = rawOpenApp,
                normalizedSignature = "open_app:${rawOpenApp.lowercase(Locale.ROOT)}",
                remainingHeavyTask = trailingHeavy
            )
        }

        // 8. YouTube Play / Search imperative
        val hasYtExplicit = YOUTUBE_EXPLICIT_REGEX.containsMatchIn(lower)
        val hasPlayVerb = YOUTUBE_PLAY_VERB_REGEX.containsMatchIn(lower)
        val hasMusicHint = MUSIC_INTENT_HINT_REGEX.containsMatchIn(lower)
        if ((hasYtExplicit && (hasPlayVerb || lower.contains("khol") || lower.contains("open") || lower.contains("search"))) ||
            (hasPlayVerb && hasMusicHint)
        ) {
            val cleanedQuery = cleanYouTubeSearchQuery(primaryClause)
            if (cleanedQuery.isNotBlank() && cleanedQuery.lowercase(Locale.ROOT) !in KNOWN_APP_BLOCKLIST_FROM_YOUTUBE) {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.YOUTUBE_PLAY,
                    target = cleanedQuery,
                    normalizedSignature = "yt_play:${cleanedQuery.lowercase(Locale.ROOT)}",
                    remainingHeavyTask = trailingHeavy
                )
            }
        }

        // 9. Simple single-word app launch ("open WhatsApp", "YouTube kholo")
        if (rawOpenApp.isNotBlank() && rawOpenApp.length <= 32 && !rawOpenApp.contains(" ")) {
            return LocalFastPathMatch(
                action = LocalFastPathAction.OPEN_APP,
                target = rawOpenApp,
                normalizedSignature = "open_app:${rawOpenApp.lowercase(Locale.ROOT)}",
                remainingHeavyTask = trailingHeavy
            )
        }

        return null
    }

    /**
     * Anti-double-launch dedup guard shared between Live Voice transcription, tool calls, and Chat.
     * Returns `true` if this normalized command should execute now, `false` if it was already
     * dispatched within `windowMs` (default 3.5s).
     */
    fun shouldAllowDispatch(
        normalizedSignature: String,
        nowMs: Long = clockMsProvider(),
        windowMs: Long = DEFAULT_DEDUP_WINDOW_MS
    ): Boolean {
        val key = normalizedSignature.trim().lowercase(Locale.ROOT)
        if (key.isEmpty()) return true
        // Prune stale entries lazily to keep map tiny
        if (recentDispatches.size > 32) {
            val cutoff = nowMs - (windowMs * 4L)
            recentDispatches.entries.removeIf { it.value < cutoff }
        }
        val prev = recentDispatches[key]
        if (prev != null && (nowMs - prev) in 0L until windowMs) {
            return false
        }
        recentDispatches[key] = nowMs
        return true
    }

    fun resetDedupForTesting() {
        recentDispatches.clear()
        clockMsProvider = { System.currentTimeMillis() }
    }
}
