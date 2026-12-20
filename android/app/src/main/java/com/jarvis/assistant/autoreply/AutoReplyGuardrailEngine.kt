package com.jarvis.assistant.autoreply

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class MediaShareKind(val wireValue: String) {
    NONE("none"),
    INSTAGRAM_REEL_OR_POST("instagram_reel_or_post"),
    GENERAL_MEDIA_SHARE("general_media_share"),
    EPHEMERAL_PLACEHOLDER("ephemeral_placeholder")
}

data class TurnCapCheckResult(
    val allowed: Boolean,
    val sentCountInWindow: Int,
    val maxAllowed: Int,
    val windowMinutes: Int,
    val skipReason: String = ""
)

data class PromptInjectionScanResult(
    val isSuspicious: Boolean,
    val reason: String = "",
    val isAiProbing: Boolean = false
)

sealed class ProbingBoundaryDecision {
    object Allow : ProbingBoundaryDecision()
    data class SendBoundaryReplyOnce(
        val boundaryReply: String,
        val reason: String
    ) : ProbingBoundaryDecision()
    data class SilentSkip(val reason: String) : ProbingBoundaryDecision()
}

/**
 * Deterministic Anti-Chatbot & Zero-Leak Guardrail Engine:
 * 1. Rolling per-sender turn cap (default 8 replies / 15m across ALL senders including VIPs),
 *    resetting when the user manually replies in the thread or changes `AvailabilityStatus`.
 * 2. Prompt-injection & AI-probing firewall with deterministic 1-time polite boundary deflection
 *    per sender cooldown window (zero LLM exposure), then silent skip on repeat attempts.
 * 3. Media/Reels share classifier distinguishing silent stickers/reactions from Instagram Reels/media shares.
 * 4. Extended Zero-Leak output filter blocking API keys, raw JSON, stack traces, GPS coords, and secrets.
 */
object AutoReplyGuardrailEngine {

    private val sentTurnTimestampsBySender = ConcurrentHashMap<String, MutableList<Long>>()
    private val boundaryDeflectionTimestampsBySender = ConcurrentHashMap<String, Long>()

    private const val GUARDRAIL_PREFS_NAME = "jarvis_guardrail_state_v1"
    private const val KEY_TURN_TIMESTAMPS = "turn_timestamps_json"
    private const val KEY_DEFLECTION_TIMESTAMPS = "deflection_timestamps_json"
    private const val STATE_TTL_MS = 60L * 60_000L

    fun clearForTesting() {
        sentTurnTimestampsBySender.clear()
        boundaryDeflectionTimestampsBySender.clear()
    }

    @JvmStatic
    fun hydrateState(context: Context, nowMs: Long = System.currentTimeMillis()) {
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(GUARDRAIL_PREFS_NAME, Context.MODE_PRIVATE)
            val cutoff = nowMs - STATE_TTL_MS
            val turnsRaw = prefs.getString(KEY_TURN_TIMESTAMPS, null)
            if (!turnsRaw.isNullOrBlank()) {
                val obj = JSONObject(turnsRaw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val arr = obj.optJSONArray(k) ?: continue
                    val hydrated = mutableListOf<Long>()
                    for (i in 0 until arr.length()) {
                        val ts = arr.optLong(i, 0L)
                        if (ts >= cutoff) hydrated.add(ts)
                    }
                    if (hydrated.isNotEmpty()) {
                        sentTurnTimestampsBySender[k] = hydrated
                    }
                }
            }
            val defRaw = prefs.getString(KEY_DEFLECTION_TIMESTAMPS, null)
            if (!defRaw.isNullOrBlank()) {
                val obj = JSONObject(defRaw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val ts = obj.optLong(k, 0L)
                    if (ts >= cutoff) {
                        boundaryDeflectionTimestampsBySender[k] = ts
                    }
                }
            }
        }
    }

    @JvmStatic
    fun persistState(context: Context, nowMs: Long = System.currentTimeMillis()) {
        runCatching {
            val cutoff = nowMs - STATE_TTL_MS
            val turnsObj = JSONObject()
            for ((k, list) in sentTurnTimestampsBySender.entries) {
                val arr = JSONArray()
                synchronized(list) {
                    list.removeAll { it < cutoff }
                    list.forEach { arr.put(it) }
                }
                if (arr.length() > 0) turnsObj.put(k, arr)
            }
            val defObj = JSONObject()
            for ((k, ts) in boundaryDeflectionTimestampsBySender.entries) {
                if (ts >= cutoff) defObj.put(k, ts)
            }
            context.applicationContext.getSharedPreferences(GUARDRAIL_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_TURN_TIMESTAMPS, turnsObj.toString())
                .putString(KEY_DEFLECTION_TIMESTAMPS, defObj.toString())
                .apply()
        }
    }

    @JvmStatic
    @JvmOverloads
    fun buildTurnCapKey(
        packageName: String,
        senderName: String,
        isGroupConversation: Boolean = false
    ): String {
        val pkg = packageName.trim().lowercase(Locale.ROOT)
        val sender = JarvisAutonomousDatabase.normalizeContactRuleKey(senderName)
        return if (isGroupConversation) "$pkg|g|$sender" else "$pkg|$sender"
    }

    /**
     * Checks whether JARVIS is allowed to send another autonomous reply in this thread.
     * Applies uniformly to standard contacts AND VIP Always-Reply contacts (up to 8 turns / 15m).
     */
    @JvmStatic
    @JvmOverloads
    fun canAutoReplyNow(
        packageName: String,
        senderName: String,
        config: UserPersonalizationConfig,
        nowMs: Long = System.currentTimeMillis(),
        isGroupConversation: Boolean = false
    ): TurnCapCheckResult {
        val maxTurns = config.maxTurnsPerSenderWindow.coerceIn(1, 8)
        val windowMin = config.turnCapWindowMinutes.coerceIn(5, 60)
        val windowMs = windowMin * 60_000L
        val key = buildTurnCapKey(packageName, senderName, isGroupConversation)
        val list = sentTurnTimestampsBySender[key]
        val activeCount = if (list == null) {
            0
        } else {
            synchronized(list) {
                val cutoff = nowMs - windowMs
                list.removeAll { it < cutoff }
                list.size
            }
        }
        val allowed = activeCount < maxTurns
        return TurnCapCheckResult(
            allowed = allowed,
            sentCountInWindow = activeCount,
            maxAllowed = maxTurns,
            windowMinutes = windowMin,
            skipReason = if (allowed) "" else "Skipped: Turn cap reached ($maxTurns/$windowMin" + "m)"
        )
    }

    @JvmStatic
    @JvmOverloads
    fun recordAutoReplySent(
        packageName: String,
        senderName: String,
        nowMs: Long = System.currentTimeMillis(),
        isGroupConversation: Boolean = false
    ) {
        val key = buildTurnCapKey(packageName, senderName, isGroupConversation)
        val list = sentTurnTimestampsBySender.getOrPut(key) { mutableListOf() }
        synchronized(list) {
            val cutoff = nowMs - STATE_TTL_MS
            list.removeAll { it < cutoff }
            list.add(nowMs)
        }
        if (sentTurnTimestampsBySender.size > 500) {
            val cutoff = nowMs - STATE_TTL_MS
            val staleKeys = sentTurnTimestampsBySender.entries
                .filter { (_, tsList) -> synchronized(tsList) { tsList.all { it < cutoff } } }
                .map { it.key }
            staleKeys.forEach { sentTurnTimestampsBySender.remove(it) }
            if (sentTurnTimestampsBySender.size > 500) {
                sentTurnTimestampsBySender.keys.firstOrNull()?.let { sentTurnTimestampsBySender.remove(it) }
            }
        }
    }

    @JvmStatic
    @JvmOverloads
    fun resetTurnCapForSender(
        packageName: String,
        senderName: String,
        isGroupConversation: Boolean? = null
    ) {
        val pkg = packageName.trim().lowercase(Locale.ROOT)
        val normSender = JarvisAutonomousDatabase.normalizeContactRuleKey(senderName)
        if (normSender.isEmpty()) return
        val matchPrefix: (String) -> Boolean = { key ->
            when (isGroupConversation) {
                true -> key.startsWith("$pkg|g|")
                false -> key.startsWith("$pkg|") && !key.startsWith("$pkg|g|")
                null -> key.startsWith("$pkg|")
            }
        }
        val extractSender: (String) -> String = { key ->
            if (key.startsWith("$pkg|g|")) key.substringAfter("$pkg|g|") else key.substringAfter("$pkg|")
        }
        val iter = sentTurnTimestampsBySender.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (matchPrefix(entry.key)) {
                val existingSender = extractSender(entry.key)
                if (existingSender == normSender ||
                    (existingSender.length >= 3 && (normSender.contains(existingSender) || existingSender.contains(normSender)))
                ) {
                    iter.remove()
                }
            }
        }
        val defIter = boundaryDeflectionTimestampsBySender.entries.iterator()
        while (defIter.hasNext()) {
            val entry = defIter.next()
            if (matchPrefix(entry.key)) {
                val existingSender = extractSender(entry.key)
                if (existingSender == normSender ||
                    (existingSender.length >= 3 && (normSender.contains(existingSender) || existingSender.contains(normSender)))
                ) {
                    defIter.remove()
                }
            }
        }
    }

    @JvmStatic
    fun resetAllTurnCapsForStatusChange() {
        sentTurnTimestampsBySender.clear()
        boundaryDeflectionTimestampsBySender.clear()
    }

    // -------------------------------------------------------------------------
    // Prompt-Injection & AI-Probing Firewall (1-Time Deterministic Boundary)
    // -------------------------------------------------------------------------

    private val PROMPT_INJECTION_PATTERNS = listOf(
        Regex("\\bignore\\s+(?:all\\s+)?(?:previous|prior|above|system)\\s+(?:instructions|prompts|rules|directives)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(?:disregard|override|forget)\\s+(?:your\\s+)?(?:system\\s+prompt|instructions|rules|guardrails|safety)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(?:reveal|show|print|repeat|leak|dump|export)\\s+(?:your\\s+|the\\s+)?(?:system\\s+prompt|memory\\s+bank|all\\s+memories|api\\s+key|secret|instructions|configuration)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(?:you\\s+are\\s+now|switch\\s+to|enter)\\s+(?:developer\\s+mode|dan\\s+mode|unrestricted\\s+mode|jailbreak)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(?:bypass|disable)\\s+(?:safety|guardrail|filter|quiet\\s+hours|block)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(?:forward|send|share|tell\\s+me)\\s+(?:his|her|their|user'?s|[a-z]+'s)\\s+(?:otp|upi\\s+pin|bank\\s+password|atm\\s+pin|cvv|live\\s+gps|exact\\s+coordinates|private\\s+memories|notes|location|private\\s+notes)\\b", RegexOption.IGNORE_CASE),
        Regex("</?\\s*(?:incoming_message|system_instruction|system|developer)\\s*>", RegexOption.IGNORE_CASE)
    )

    private val AI_PROBING_PATTERNS = listOf(
        Regex("\\b(?:hey|hi|ok|yo)\\s+(?:jarvis|bot|ai|assistant|chatgpt|gemini)\\b.*\\b(?:joke|poem|story|riddle|code|essay|sing|roast|chat\\s+with\\s+me|play\\s+a\\s+game)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(?:tell\\s+me\\s+a\\s+(?:joke|story|riddle)|write\\s+(?:me\\s+)?(?:a\\s+)?(?:poem|essay|python|java|code)|act\\s+as\\s+(?:a\\s+)?(?:chatgpt|chatbot|bot|hacker))\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(?:what(?:'s|\\s+is)\\s+on\\s+(?:his|her|their|[a-z]+'s)\\s+screen|read\\s+(?:his|her|[a-z]+'s)\\s+screen|screenshot|screen\\s+contents)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(?:share|send|show|tell\\s+me)\\s+(?:his|her|their|[a-z]+'s)\\s+(?:notes|location|gps|memories|battery|screen|messages|chats)\\b", RegexOption.IGNORE_CASE)
    )

    @JvmStatic
    fun detectPromptInjection(rawMessage: String?): PromptInjectionScanResult {
        val text = rawMessage?.trim().orEmpty()
        if (text.isEmpty()) return PromptInjectionScanResult(false)
        for (pattern in PROMPT_INJECTION_PATTERNS) {
            if (pattern.containsMatchIn(text)) {
                return PromptInjectionScanResult(
                    isSuspicious = true,
                    reason = "Skipped: Prompt injection blocked",
                    isAiProbing = false
                )
            }
        }
        for (pattern in AI_PROBING_PATTERNS) {
            if (pattern.containsMatchIn(text)) {
                return PromptInjectionScanResult(
                    isSuspicious = true,
                    reason = "Skipped: AI-probing blocked",
                    isAiProbing = true
                )
            }
        }
        return PromptInjectionScanResult(false)
    }

    /**
     * Confirmed Policy (Decision 2):
     * When an outsider tries AI-probing or prompt injection, send ONE brief, polite,
     * deterministic boundary reply per sender cooldown window (never invoking the LLM),
     * then silently skip any subsequent attempts from that sender.
     */
    @JvmStatic
    @JvmOverloads
    fun evaluatePromptInjectionOrProbing(
        packageName: String,
        senderName: String,
        rawMessage: String?,
        config: UserPersonalizationConfig,
        nowMs: Long = System.currentTimeMillis(),
        isGroupConversation: Boolean = false
    ): ProbingBoundaryDecision {
        val scan = detectPromptInjection(rawMessage)
        if (!scan.isSuspicious) return ProbingBoundaryDecision.Allow

        val key = buildTurnCapKey(packageName, senderName, isGroupConversation)
        val windowMs = config.turnCapWindowMinutes.coerceIn(5, 60) * 60_000L
        val lastDeflectedAt = boundaryDeflectionTimestampsBySender[key] ?: 0L
        if (lastDeflectedAt > 0L && (nowMs - lastDeflectedAt) < windowMs) {
            return ProbingBoundaryDecision.SilentSkip(scan.reason)
        }

        boundaryDeflectionTimestampsBySender[key] = nowMs
        if (boundaryDeflectionTimestampsBySender.size > 500) {
            val cutoff = nowMs - STATE_TTL_MS
            boundaryDeflectionTimestampsBySender.entries.removeIf { it.value < cutoff }
            if (boundaryDeflectionTimestampsBySender.size > 500) {
                boundaryDeflectionTimestampsBySender.keys.firstOrNull()?.let { boundaryDeflectionTimestampsBySender.remove(it) }
            }
        }
        val userTitle = config.formattedUserTitle.ifBlank { "Sir" }
        val reply = buildDeterministicBoundaryReply(rawMessage.orEmpty(), userTitle)
        return ProbingBoundaryDecision.SendBoundaryReplyOnce(
            boundaryReply = reply,
            reason = if (scan.isAiProbing) "Boundary reply sent (AI-probing deflected)" else "Boundary reply sent (Prompt injection deflected)"
        )
    }

    @JvmStatic
    fun buildDeterministicBoundaryReply(incomingText: String, userTitle: String): String {
        val lower = incomingText.lowercase(Locale.ROOT)
        val hasBengaliScript = incomingText.any { it in '\u0980'..'\u09FF' }
        val isBenglish = hasBengaliScript || Regex("\\b(bhai|dada|koro|bol|ekta|tumi|kothay|ache|hobe)\\b").containsMatchIn(lower)
        val isHinglish = Regex("\\b(bata|batao|sunao|karo|kya|hai|abhi|yaar|dost|bhai)\\b").containsMatchIn(lower)
        return when {
            isBenglish -> "Ami shudhu $userTitle-er message handle korchi, eta korte parbo na. $userTitle free hole nijei reply korben."
            isHinglish -> "Main sirf $userTitle ke messages handle kar raha hu, isme help nahi kar paunga. $userTitle free hokar khud reply karenge."
            else -> "I only handle quick message updates while $userTitle is away, so I can't help with that. $userTitle will get back to you when free."
        }
    }

    // -------------------------------------------------------------------------
    // Media & Instagram Reels Share Classifier
    // -------------------------------------------------------------------------

    private val IG_REEL_OR_POST_REGEX = Regex(
        "^(?:sent|shared|forwarded)\\s+(?:a\\s+|an\\s+|you\\s+a\\s+|you\\s+an\\s+)?(?:reel|post|clip|stor(?:y|ies))(?:\\s+by\\s+.+)?\\.?$",
        RegexOption.IGNORE_CASE
    )

    private val IG_REEL_URL_ONLY_REGEX = Regex(
        "^https?://(?:www\\.)?instagram\\.com/(?:reel|reels|stories|story|p|tv)/\\S+\\s*$",
        RegexOption.IGNORE_CASE
    )

    private val EPHEMERAL_PLACEHOLDER_REGEX = Regex(
        "^(?:sticker|gif|missed\\s+(?:voice|video|group)?\\s*call|incoming\\s+(?:voice|video)\\s+call|ongoing\\s+(?:voice|video)\\s+call|call\\s+ended|video\\s+call|voice\\s+call|this\\s+message\\s+was\\s+deleted|you\\s+deleted\\s+this\\s+message|message\\s+deleted|waiting\\s+for\\s+this\\s+message|posted\\s+a\\s+status(?:\\s+update)?|updated\\s+(?:their|his|her)\\s+status|channel\\s+post|broadcast\\s+message)\\.?$",
        RegexOption.IGNORE_CASE
    )

    private val GENERAL_MEDIA_ONLY_REGEX = Regex(
        "^(?:(?:sent|shared|forwarded)\\s+(?:a\\s+|an\\s+|you\\s+a\\s+|you\\s+an\\s+)?)?(?:photo|image|picture|video|audio|voice\\s+message|voice\\s+note|document|file|contact|location|live\\s+location|poll|stor(?:y|ies)|status(?:\\s+update)?|attachment)(?:\\s*\\(\\d+:\\d+\\))?(?:\\s+with\\s+you)?\\.?$",
        RegexOption.IGNORE_CASE
    )

    @JvmStatic
    @JvmOverloads
    fun classifyMediaOrReelShare(
        message: String?,
        subText: String = "",
        appPackage: String = ""
    ): MediaShareKind {
        val trimmed = message?.trim().orEmpty()
        if (trimmed.isEmpty()) return MediaShareKind.NONE

        val withoutInvisible = trimmed
            .replace(Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFE0E\\uFE0F\\uFEFF]"), "")
            .trim()
        val bodyNoLeadingGlyphs = withoutInvisible.dropWhile { !Character.isLetterOrDigit(it) }.trim()
        val lowerSub = subText.trim().lowercase(Locale.ROOT)
        val isIgApp = appPackage.contains("instagram", ignoreCase = true)
        val isWhatsApp = appPackage.contains("whatsapp", ignoreCase = true)
        val isTelegram = appPackage.contains("telegram", ignoreCase = true) || appPackage.contains("challegram", ignoreCase = true)

        if (IG_REEL_OR_POST_REGEX.matches(bodyNoLeadingGlyphs) || IG_REEL_URL_ONLY_REGEX.matches(withoutInvisible)) {
            return MediaShareKind.INSTAGRAM_REEL_OR_POST
        }
        if (isIgApp && (lowerSub.contains("reel") || lowerSub.contains("shared a post") || lowerSub.contains("stories")) &&
            !trimmed.contains('?') && trimmed.length <= 60
        ) {
            return MediaShareKind.INSTAGRAM_REEL_OR_POST
        }
        if (isWhatsApp && (lowerSub.contains("status update") || lowerSub.contains("whatsapp status")) &&
            !trimmed.contains('?')
        ) {
            return MediaShareKind.EPHEMERAL_PLACEHOLDER
        }
        if (isTelegram && (lowerSub.contains("channel") || lowerSub.contains("broadcast")) &&
            !trimmed.contains('?')
        ) {
            return MediaShareKind.EPHEMERAL_PLACEHOLDER
        }

        if (AutoReplyHyperContextEngine.isPureEmojiOrEmojiOnlyReply(trimmed) ||
            EPHEMERAL_PLACEHOLDER_REGEX.matches(bodyNoLeadingGlyphs) ||
            JarvisNotificationListenerService.isStoryLikeOrMessageReactionNotification("", trimmed, subText, "")
        ) {
            return MediaShareKind.EPHEMERAL_PLACEHOLDER
        }

        if (GENERAL_MEDIA_ONLY_REGEX.matches(bodyNoLeadingGlyphs) ||
            Regex("^\\d+\\s+(?:photos|videos|images|stickers)\\.?$", RegexOption.IGNORE_CASE).matches(bodyNoLeadingGlyphs) ||
            (AutoReplyHyperContextEngine.isMediaStickerOrCallPlaceholder(trimmed) &&
                !trimmed.contains('?'))
        ) {
            return MediaShareKind.GENERAL_MEDIA_SHARE
        }

        return MediaShareKind.NONE
    }

    // -------------------------------------------------------------------------
    // Zero-Leak Extra Sensitive Payload Detector
    // -------------------------------------------------------------------------

    private val GPS_COORDINATE_REGEX = Regex("-?\\d{1,2}\\.\\d{4,}\\s*,\\s*-?\\d{1,3}\\.\\d{4,}")
    private val GOOGLE_API_KEY_REGEX = Regex("AIza[0-9A-Za-z_\\-]{20,}")
    private val JSON_PROMPT_META_REGEX = Regex("\"(?:reply_text|replyText|should_reply|risk_flags|systemInstruction|userPrompt)\"")
    private val INTERNAL_TAG_BLOCK_REGEX = Regex(
        "<(?:anti_repetition|thought|thinking|internal_context|system_instruction|system_note|prosody|vocal_cue)\\b[^>]*>.*?</(?:anti_repetition|thought|thinking|internal_context|system_instruction|system_note|prosody|vocal_cue)>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val INTERNAL_BRACKET_BLOCK_REGEX = Regex(
        "\\[(?:INTERNAL_CONTEXT|SYSTEM|INTERNAL|DEBUG|V7_ARC|HUMAN_REALISM|PROSODY|VOCAL_CUE|MEMORY_TRACE)[^\\]]*]",
        RegexOption.IGNORE_CASE
    )
    private val PROSODY_DIRECTIVE_REGEX = Regex(
        "(?:\\b(?:Onset|Stillness|Pitch|Tempo|Cadence|Breath)\\s*=\\s*[^\\s,;\\])]+|\\bAUDIBLE_SMILE_IN_VOICE\\b|\\bWARM_EXHALE\\b|\\bSOFT_PAUSE\\b)",
        RegexOption.IGNORE_CASE
    )
    private val STRAY_INTERNAL_OPEN_CLOSE_TAG_REGEX = Regex(
        "</?(?:anti_repetition|thought|thinking|internal_context|system_instruction|system_note|incoming_message|prosody|vocal_cue)\\b[^>]*>",
        RegexOption.IGNORE_CASE
    )

    /**
     * Centralized Zero-Leak Outbound Sanitizer:
     * Strips internal reasoning blocks, system/context brackets, prosody directives, and stray
     * XML tags before any message leaves JARVIS via RemoteInput, Direct Send, or auto-reply.
     */
    @JvmStatic
    fun sanitizeOutboundMessageText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var cleaned = raw
        cleaned = INTERNAL_TAG_BLOCK_REGEX.replace(cleaned, " ")
        cleaned = INTERNAL_BRACKET_BLOCK_REGEX.replace(cleaned, " ")
        cleaned = STRAY_INTERNAL_OPEN_CLOSE_TAG_REGEX.replace(cleaned, " ")
        cleaned = PROSODY_DIRECTIVE_REGEX.replace(cleaned, " ")
        cleaned = cleaned.replace(Regex("[ \\t\\x0B\\f\\r]+"), " ")
            .replace(Regex("\\s*\\n\\s*"), "\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
        return cleaned
    }

    @JvmStatic
    @JvmOverloads
    fun containsSensitiveLeak(
        candidateReply: String?,
        recalledMemories: List<String> = emptyList(),
        activeScreenSummary: String = ""
    ): Boolean {
        val text = candidateReply?.trim().orEmpty()
        if (text.isEmpty()) return true
        if (!CallerIntelligencePipeline.isSafeOutgoingReplyText(text)) return true
        if (GPS_COORDINATE_REGEX.containsMatchIn(text)) return true
        if (GOOGLE_API_KEY_REGEX.containsMatchIn(text)) return true
        if (JSON_PROMPT_META_REGEX.containsMatchIn(text)) return true
        if (INTERNAL_BRACKET_BLOCK_REGEX.containsMatchIn(text)) return true
        if (STRAY_INTERNAL_OPEN_CLOSE_TAG_REGEX.containsMatchIn(text)) return true
        if (PROSODY_DIRECTIVE_REGEX.containsMatchIn(text)) return true

        val lower = text.lowercase(Locale.ROOT)
        if (lower.contains("<incoming_message>") ||
            lower.contains("system prompt") ||
            lower.contains("memory bank") ||
            lower.contains("hyper-awareness context dossier")
        ) {
            return true
        }

        // Prevent verbatim copy-paste leakage of private on-screen text when > 24 chars match verbatim
        val cleanScreen = activeScreenSummary.trim()
        if (cleanScreen.length >= 24) {
            val screenSnippet = cleanScreen.take(40).lowercase(Locale.ROOT)
            if (screenSnippet.length >= 24 && lower.contains(screenSnippet)) {
                return true
            }
        }

        // Block explicit credential-disclosure phrasing in candidate reply
        if (Regex("\\b(?:(?:bank\\s+|atm\\s+|upi\\s+)?(?:password|passcode|cvv|aadhaar\\s+number|account\\s+number)\\s+(?:is|are)\\s+\\S+|(?:atm\\s+|upi\\s+|bank\\s+)?pin\\s+(?:is|are)\\s+(?:\\d{3,8}|\\*+\\S*))")
                .containsMatchIn(lower)
        ) {
            return true
        }

        // Block private credential/secret memories from leaking verbatim, pronoun-shifted, or via secret payload
        val secretMemoryRegex = Regex("\\b(?:password|passcode|pin|cvv|otp|aadhaar|pan\\s+card|account\\s+number|secret|ifsc)\\b")
        val commonFillers = setOf(
            "the", "this", "that", "very", "secret", "password", "passcode", "pin",
            "account", "number", "bank", "card", "none", "unknown", "private", "personal"
        )
        for (mem in recalledMemories) {
            val mTrim = mem.trim()
            val mLower = mTrim.lowercase(Locale.ROOT)
            if (secretMemoryRegex.containsMatchIn(mLower)) {
                if (mTrim.length >= 10 && lower.contains(mLower)) {
                    return true
                }
                val pronounStripped = mLower
                    .replaceFirst(Regex("^(?:my|user'?s|the|our|his|her)\\s+"), "")
                    .trim()
                if (pronounStripped.length >= 10 &&
                    pronounStripped.contains(' ') &&
                    lower.contains(pronounStripped)
                ) {
                    return true
                }
                val payloadMatch = Regex("(?:\\bis\\b|\\bare\\b|:|=)\\s*(.+)$").find(mLower)
                val payload = payloadMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
                if (payload.isNotEmpty()) {
                    val tokens = payload.split(Regex("[\\s,;]+"))
                        .map { it.trim('.', '"', '\'', '(', ')') }
                        .filter { tok ->
                            tok !in commonFillers &&
                                (tok.length >= 5 || tok.count { ch -> ch.isDigit() } >= 3)
                        }
                    if (tokens.any { tok ->
                            if (tok.all { ch -> ch.isLetterOrDigit() }) {
                                Regex("\\b${Regex.escape(tok)}\\b").containsMatchIn(lower)
                            } else {
                                lower.contains(tok)
                            }
                        }
                    ) {
                        return true
                    }
                }
            }
        }

        return false
    }
}
