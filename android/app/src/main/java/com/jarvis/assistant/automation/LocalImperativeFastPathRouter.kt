package com.jarvis.assistant.automation

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class LocalFastPathAction {
    YOUTUBE_PLAY,
    YOUTUBE_CONTROL,
    OPEN_APP,
    REEL_SCROLL,
    DEVICE_CONTROL
}

data class LocalFastPathMatch(
    val action: LocalFastPathAction,
    val target: String = "",
    val controlAction: String = "",
    val normalizedSignature: String = "",
    val remainingHeavyTask: String = "",
    val seconds: Double? = null
) {
    val hasRemainingHeavyTask: Boolean get() = remainingHeavyTask.isNotBlank()
}

/**
 * Zero-API deterministic local imperative router shared by Chat input AND Live Voice
 * transcription/tool routing so local media/YouTube/app/device commands execute instantly
 * even during HTTP 429 quota exhaustion — with strict question guard, phonetic/filler cleanup,
 * mixed-task splitting, and ~3.5s anti-double-launch dedup guard.
 */
object LocalImperativeFastPathRouter {

    const val DEFAULT_DEDUP_WINDOW_MS = 3_500L

    @Volatile
    var clockMsProvider: () -> Long = { System.currentTimeMillis() }

    private val recentDispatches = ConcurrentHashMap<String, Long>()

    private val PC_TARGET_REGEX = Regex(
        "\\b(?:pc|laptop|computer|desktop)\\s+(?:pe|par|mein|me|te)\\b|\\b(?:on|in)\\s+(?:my\\s+)?(?:pc|laptop|computer)\\b",
        RegexOption.IGNORE_CASE
    )

    private val QUESTION_REGEX = Regex(
        "(?:\\?$|^(?:kya|kaise|kyu|kyun|kaun|kab|kahan|kitna|kitni|kitne|what|why|how|who|when|where|which|explain|tell\\s+me\\s+about|meaning\\s+of|who\\s+is|what\\s+is|is\\s+it|can\\s+you\\s+explain)\\b|" +
            "\\b(?:kya\\s+hai|kaise\\s+karu|kaise\\s+kare|matlab\\s+kya|kaun\\s+hai|meaning\\s+kya|news\\s+batao|weather\\s+batao|score\\s+batao|price\\s+batao)\\b)",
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
        "^(?:open|launch|start|kholo|khol\\s+do)\\s+([a-z0-9\\s.]{2,28})$|^([a-z0-9\\s.]{2,28})\\s+(?:kholo|khol\\s+do|open\\s+karo|launch\\s+karo)$",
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
        "\\b(?:jarvis|please|plz|bhai|yaar|dost|zara|ek\\s+baar|thoda|youtube\\s+pe|youtube\\s+par|youtube\\s+me(?:in)?|yt\\s+pe|" +
            "on\\s+youtube|in\\s+youtube|youtube|yt|search\\s+and\\s+play|play\\s+on|search|open|play|chalao|chala\\s+do|chala\\s+de|" +
            "bajao|baja\\s+do|lagao|laga\\s+do|sunao|suna\\s+do|dikhao|dikha\\s+do|karo|kar\\s+do|de|do|ka|ki|ke|ko|ek|gaana|gana|song|video)\\b",
        RegexOption.IGNORE_CASE
    )

    private val KNOWN_APP_BLOCKLIST_FROM_YOUTUBE = setOf(
        "whatsapp", "instagram", "insta", "facebook", "fb", "telegram", "chrome",
        "brave", "settings", "camera", "gallery", "photos", "files", "calculator",
        "maps", "google maps", "gmail", "spotify", "phone", "dialer", "contacts",
        "calendar", "clock", "alarm", "notes", "keep", "play store", "flipkart", "amazon"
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

        // 2. Reels / Shorts / Scroll reflexes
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
        }

        // 3. Device controls (torch, volume, brightness, media play/pause)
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

        // 4. YouTube Play / Search imperative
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

        // 5. Simple app launch ("open WhatsApp", "Instagram kholo")
        val strippedAppClause = lower.replace(Regex("\\b(?:jarvis|please|plz|bhai|yaar|zara)\\b"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val appMatch = OPEN_APP_REGEX.find(strippedAppClause)
        if (appMatch != null) {
            val rawApp = (appMatch.groupValues[1].ifBlank { appMatch.groupValues[2] }).trim()
            if (rawApp.isNotBlank() && rawApp.length <= 28 && !rawApp.contains(" ")) {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.OPEN_APP,
                    target = rawApp,
                    normalizedSignature = "open_app:${rawApp.lowercase(Locale.ROOT)}",
                    remainingHeavyTask = trailingHeavy
                )
            } else if (rawApp.equals("google maps", ignoreCase = true) ||
                rawApp.equals("play store", ignoreCase = true)
            ) {
                return LocalFastPathMatch(
                    action = LocalFastPathAction.OPEN_APP,
                    target = rawApp,
                    normalizedSignature = "open_app:${rawApp.lowercase(Locale.ROOT)}",
                    remainingHeavyTask = trailingHeavy
                )
            }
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
