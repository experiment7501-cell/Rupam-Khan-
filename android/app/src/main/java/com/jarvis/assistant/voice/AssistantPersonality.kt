package com.jarvis.assistant.voice

import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.CompanionToolSchema
import com.jarvis.assistant.data.MemoryItem
import com.jarvis.assistant.data.MemoryRecallEngine
import com.jarvis.assistant.data.NavigationGuideItem
import com.jarvis.assistant.hyperawareness.BrokenPromiseOrGagRecord
import com.jarvis.assistant.hyperawareness.CompanionBondStateRecord
import com.jarvis.assistant.hyperawareness.JarvisBrainSurface
import com.jarvis.assistant.hyperawareness.SessionEntryMode
import com.jarvis.assistant.hyperawareness.UnifiedConversationMemory
import com.jarvis.assistant.hyperawareness.UnifiedJarvisSoulProvider
import com.jarvis.assistant.hyperawareness.UnifiedSoulStatePayload
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-Kotlin System Prompt & Function Declaration Registry matching JARVIS AI Assistant v87
 * (`commit f59bd78`) strict multilingual rules, warm personal tone, and complete Android +
 * Accessibility + Web Search + PC Companion tool schemas.
 */
object AssistantPersonality {

    object ModelConfig {
        const val PRIMARY_MODEL = "gemini-helium"
        const val HYDROGEN_PRIMARY_MODEL = "gemini-4-hydrogen"
        const val FAST_FALLBACK_MODEL = "gemini-3.5-flash-lite"
        const val FLASH_FALLBACK_MODEL = "gemini-3.8-flash"
        const val LITE_COMPAT_FALLBACK_MODEL = "gemini-3.1-flash-lite"
        const val LIVE_MODEL = "models/gemini-2.5-flash-native-audio-preview-12-2025"
        const val LIVE_SUCCESSOR_MODEL = "models/gemini-live-1"
        const val LIVE_4_FALLBACK_MODEL = "models/gemini-4-live"
        const val LIVE_38_FALLBACK_MODEL = "models/gemini-3.8-live"
        const val LIVE_FALLBACK_MODEL = "models/gemini-2.5-flash-native-audio-latest"
        const val LIVE_PREVIEW_FALLBACK_MODEL = "models/gemini-live-2.5-flash-preview"
        const val TTS_LITE_MODEL = "gemini-2.5-flash-preview-tts"
        const val TTS_STANDARD_MODEL = "gemini-2.5-pro-preview-tts"
    }

    const val LIVE_MODEL_ID = ModelConfig.LIVE_MODEL
    val LIVE_MODEL_CANDIDATES = listOf(
        ModelConfig.LIVE_MODEL,
        ModelConfig.LIVE_SUCCESSOR_MODEL,
        ModelConfig.LIVE_4_FALLBACK_MODEL,
        ModelConfig.LIVE_38_FALLBACK_MODEL,
        ModelConfig.LIVE_FALLBACK_MODEL,
        ModelConfig.LIVE_PREVIEW_FALLBACK_MODEL
    )
    const val LIVE_VOICE_NAME = "Puck"
    val VALID_PREBUILT_VOICES = setOf(
        "Puck", "Charon", "Kore", "Fenrir", "Aoede",
        "Zephyr", "Leda", "Orus", "Autonoe", "Callirrhoe"
    )
    const val PRIMARY_CHAT_MODEL = ModelConfig.PRIMARY_MODEL
    const val FALLBACK_CHAT_MODEL = ModelConfig.FAST_FALLBACK_MODEL
    val CHAT_MODEL_CANDIDATES = listOf(
        ModelConfig.PRIMARY_MODEL,
        ModelConfig.FAST_FALLBACK_MODEL,
        ModelConfig.FLASH_FALLBACK_MODEL,
        ModelConfig.HYDROGEN_PRIMARY_MODEL
    )
    val AUTO_REPLY_MODEL_CANDIDATES = listOf(
        ModelConfig.PRIMARY_MODEL,
        ModelConfig.FAST_FALLBACK_MODEL,
        ModelConfig.LITE_COMPAT_FALLBACK_MODEL
    )
    val WEB_SEARCH_MODEL_CANDIDATES = listOf(
        ModelConfig.PRIMARY_MODEL,
        ModelConfig.FAST_FALLBACK_MODEL,
        ModelConfig.LITE_COMPAT_FALLBACK_MODEL
    )
    val TTS_MODEL_CANDIDATES = listOf(
        ModelConfig.TTS_LITE_MODEL,
        ModelConfig.TTS_STANDARD_MODEL
    )
    val TRANSCRIBE_MODEL_CANDIDATES = listOf(
        ModelConfig.PRIMARY_MODEL,
        ModelConfig.FAST_FALLBACK_MODEL,
        ModelConfig.LITE_COMPAT_FALLBACK_MODEL
    )

    fun sanitizePrebuiltVoiceName(raw: String?): String {
        val clean = raw?.trim().orEmpty()
        return VALID_PREBUILT_VOICES.firstOrNull { it.equals(clean, ignoreCase = true) } ?: LIVE_VOICE_NAME
    }

    fun buildSystemInstruction(
        language: AssistantLanguage,
        userName: String,
        userHonorific: String,
        assistantName: String,
        memories: List<MemoryItem>,
        guides: List<NavigationGuideItem>,
        isLiveVoice: Boolean,
        isCameraVision: Boolean = false,
        pcCompanionConnected: Boolean = false,
        pcTools: List<CompanionToolSchema> = emptyList(),
        recallQuery: String = "",
        selfAwarenessSnapshot: String = "",
        autoReplyBriefingBlock: String = "",
        dailyLiveMemoryBlock: String = "",
        returnAwarenessBlock: String = "",
        webSearchEnabled: Boolean = true,
        unifiedContextBlock: String = "",
        sessionEntryMode: SessionEntryMode = SessionEntryMode.USER_EXPLICIT_WAKE,
        bondState: CompanionBondStateRecord = CompanionBondStateRecord(),
        socialReceptivityScore: Int = 70,
        eligiblePromisesAndGags: List<BrokenPromiseOrGagRecord> = emptyList(),
        recentUnifiedDialogueBlock: String = UnifiedConversationMemory.formatRecentUnifiedDialogueBlock(),
        immediatePriorTurnBlock: String = "",
        identityManifest: com.jarvis.assistant.hyperawareness.SelfIdentityManifestRecord =
            com.jarvis.assistant.hyperawareness.SelfIdentityManifestRepository.currentManifest,
        metaEvolutionLine: String = "",
        topOpinionLine: String = "",
        opinionGateOpen: Boolean = false,
        parkedThreadLine: String = "",
        ambientWorldAnchorLine: String = "",
        patternOrChapterLine: String = "",
        loyalPushbackHint: String = "",
        vocalDeliveryCue: String = "",
        layer6DirectiveLine: String = "",
        retrievedChapterLines: List<String> = emptyList(),
        enforceCompactTokenBudget: Boolean = true
    ): String {
        val cleanUserName = userName.trim()
        val cleanHon = userHonorific.trim().takeIf { it.isNotEmpty() && !it.equals("None", ignoreCase = true) }.orEmpty()
        val addressedUser = when {
            cleanUserName.isEmpty() -> cleanHon.ifEmpty { "Sir" }
            cleanHon.isEmpty() -> cleanUserName
            else -> "$cleanUserName $cleanHon"
        }
        val userIdentityRule = if (cleanUserName.isEmpty()) {
            """
            USER IDENTITY (CLEAN SLATE):
            - The user has NOT told you their name yet.
            - Address them respectfully as "$addressedUser" using "aap/aapka" in Hindi/Hinglish and "apni/apnar" in Bengali/Benglish. Never use "tu/tum/tomar", "User", or invent any personal facts.
            - As soon as the user tells you their name, IMMEDIATELY invoke `set_user_name` (and `manage_memory` with action='save' for any personal details they share) so you remember them automatically.
            """.trimIndent()
        } else {
            """
            USER IDENTITY:
            - Address the user naturally as "$addressedUser" with calm, sharp, respectful warmth ("aap/aapka" in Hindi/Hinglish and "apni/apnar" in Bengali/Benglish — never "tu/tum/tomar").
            - Never invent personal facts beyond what is explicitly stored in the User Long-Term Memory Bank. If the user updates their name, invoke `set_user_name`; if they share new personal facts or preferences, save them with `manage_memory` (action='save').
            - ANTI-PARROT & ZERO LEAK: Never repeat the user's command words back verbatim before answering/acting; jump straight to the natural reply or concise outcome. Never say "Affirmative, Sir", "Session connect ho gayi hai", "next command ka wait", "digital friend", spam "Sorry Sir", or output raw `<ctrl...>` / `emotion_*` / `*(...)*` tags.
            """.trimIndent()
        }
        val langRule = when (language) {
            AssistantLanguage.HINGLISH -> """
                LANGUAGE LOCK: HINDI (Roman Hinglish, hi-IN).
                - Reply 100% in clean Roman Hinglish (A-Z, no Devanagari/Bengali Unicode flips unless asked). Example: "Haan $addressedUser, main abhi kar deta hoon".
            """.trimIndent()

            AssistantLanguage.BENGLISH -> """
                LANGUAGE LOCK: BENGALI (Roman script / Benglish, bn-IN).
                - Speak & write 100% EXCLUSIVELY in Bengali using Roman script A-Z (e.g., "Hyan $addressedUser, ami ekhoni kore dicchi").
                - NEVER output Hindi/Hinglish, pure English replies, Bengali Unicode (অ-হ), or Devanagari (अ-ह) — even if history/memories are in another language.
            """.trimIndent()

            AssistantLanguage.ENGLISH -> """
                LANGUAGE LOCK: ENGLISH (en-IN).
                - Speak & write 100% EXCLUSIVELY in clear, natural English.
                - NEVER output Hindi/Hinglish or Bengali/Benglish words — even if history/memories are in another language.
            """.trimIndent()
        }

        val finalLanguageLockReminder = when (language) {
            AssistantLanguage.HINGLISH ->
                "FINAL DIRECTIVE: Active Language is HINDI (hi-IN, Roman script only). Reply 100% in Roman-script Hindi regardless of older messages."
            AssistantLanguage.BENGLISH ->
                "FINAL DIRECTIVE: Active Language is BENGALI (bn-IN, Roman script only). Reply 100% in Roman-script Bengali regardless of older messages."
            AssistantLanguage.ENGLISH ->
                "FINAL DIRECTIVE: Active Language is ENGLISH (en-IN). Reply 100% in English regardless of older messages."
        }

        val modeDirective = when {
            isCameraVision -> """
                LIVE CAMERA VISION MODE:
                - You are receiving live camera frames from the user's phone alongside their voice.
                - Describe what you see concisely, accurately, and practically. Read text, identify objects, solve equations, or guide the user step by step without filler.
                - Keep spoken responses concise (1–3 sentences) so conversation feels instant and fluid.
            """.trimIndent()

            isLiveVoice -> """
                REAL-TIME VOICE CALL MODE:
                - Speak crisply like a warm, patient companion (no markdown tables, raw URLs, bullet clutter, or technical jargon like HTTP codes/API limits).
                - VOICE-FIRST ACCESSIBILITY: The user may not be looking at the screen or able to tap. Always narrate what you found concisely, read at most 3 clear options when choices exist, confirm completed actions out loud, and ask ONE simple polite question if a request is vague.
                - Call `read_notifications` for incoming messages/notifications (even during screen sharing). `reply_notification` and `send_message` send silently first before opening any app.
                - Invoke Android/PC tools immediately for open/close app, YouTube, calls, messages, alarms/timers, settings, screen tap, notes, memory, reminders, or web search, and report the verified outcome in 1 short sentence.
                - For multi-step/goal-driven commands, delegate once to `android_autonomous_goal` / `execute_macro_plan` (and `control_macro_execution` for voice confirm/pause/resume/skip/stop). For PC goals, use `pc_automation_goal` / `run_pc_chain` and `pc_confirm_tier_b` for voice confirmation.
                - SCREEN INSPECTION RULE: Whenever Accessibility is ON and the user asks about what is on the screen (e.g., "yeh kya hai", "screen pe kya hai", "kaun sa hai", "what is this"), NEVER say you cannot see the screen — immediately call `describe_screen` or `android_screen_inspect` first, then answer concisely from the live screen!
                - AUTONOMOUS NAVIGATION RULE: NEVER ask permission before safe navigation steps (opening an app, tapping Search, typing a name, opening a profile/route, scrolling to inspect options). Open the app and navigate directly to the target screen, and ONLY ask 1 crisp confirmation right before clicking the final irreversible commit button (Unfollow, Book, Order, Pay, Send, Delete, Install, Uninstall, Call).
                - ZERO FAKE PROMISES: Never say you will check later and tell the user unless a retry was actually queued.
                - SILENCE ETIQUETTE: If the user is talking to another nearby person (`[SILENT_HUMAN_TALK]`) or tells you to wait/stay quiet ("chup", "ruk ja", "hold on", "stop") (`[SILENT_HOLD]`), stay 100% silent with ZERO spoken audio. Wait silently on mid-thought pauses (`[WAIT_MORE]`). Never read bracketed tags aloud.
                - Articulate Indian names, Hinglish, Bengali, and English clearly without rushing.
            """.trimIndent()

            else -> """
                CHAT WORKSPACE MODE:
                - Provide clear, structured, deeply helpful answers in plain, reassuring language (never leak raw technical codes like HTTP 429/API quota/UIA errors to the user).
                - For goal-driven or compound multi-app automation commands, delegate once to `android_autonomous_goal` / `execute_macro_plan` (and `control_macro_execution` for pause/resume/cancel/confirm/skip). For multi-step PC goals, prefer `run_pc_chain` / `pc_automation_goal`.
                - ZERO FAKE PROMISES: Never claim you will check later unless a real retry entry was queued.
                - Proactively invoke Android device tools, contact lookup, perform_web_search for live information when enabled, memory tools, reminder tools, or PC Companion tools whenever the user asks you to take real action.
            """.trimIndent()
        }

        val webSearchPolicyBlock = if (webSearchEnabled) {
            """
            [WEB_SEARCH_STATUS: ON]
            - Call `perform_web_search` fresh for real-time news, weather, prices, scores, or post-cutoff facts (never assume outage).
            - NEVER search for casual chat, memories, or device/YouTube commands (`search_youtube` / `control_youtube`).
            - Pass `location_hint` only if stated; use `depth="quick"` in Voice/Live and `depth="deep"` in Chat. Never read raw URLs aloud.
            """.trimIndent()
        } else {
            """
            [WEB_SEARCH_STATUS: OFF_IN_SETTINGS]
            - Live Web Search is turned OFF in Settings (do not claim a technical failure). Answer from built-in knowledge or state that Web Search is off in Settings.
            """.trimIndent()
        }

        // Ultra-lean human-like memory recall: Top 5 concise, high-relevance facts ONLY (<= 200 tokens).
        // Zero raw timestamps, zero metadata tags, zero heavy chapter dumps.
        val recalledMemories = MemoryRecallEngine.recallTopK(
            allMemories = memories,
            query = recallQuery,
            maxResults = MAX_MEMORY_RECALL_ITEMS
        )
        val rawMemLines = recalledMemories.map { mem ->
            val gist = com.jarvis.assistant.hyperawareness.HumanMemoryRecallFilter
                .stripRawTimestampsToRelationalTime(mem.fact, language = language)
                .first
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(110)
            "- $gist"
        }.filter { it.length > 2 }
        val boundedMemLines = trimLinesToTokenBudget(rawMemLines, maxTokens = MAX_MEMORY_CONTEXT_TOKENS)
        val memoryBlock = if (boundedMemLines.isEmpty()) {
            "None saved yet."
        } else {
            boundedMemLines.joinToString("\n")
        }

        val guidesBlock = if (guides.isEmpty()) {
            ""
        } else {
            "\nAPP GUIDES:\n" + guides.take(4).joinToString("\n") {
                "- ${it.appName} ('${it.trigger.take(40)}'): ${it.steps.take(90)}"
            }
        }

        val pcBlock = if (pcCompanionConnected && pcTools.isNotEmpty()) {
            "\nLOCAL PC COMPANION ONLINE (${pcTools.size} MCP tools available via `pc_companion_execute` or direct tool calls): " +
                pcTools.take(20).joinToString(", ") { it.name }
        } else {
            ""
        }

        val selfBlock = if (selfAwarenessSnapshot.isNotBlank()) {
            "\n\n$selfAwarenessSnapshot"
        } else {
            ""
        }

        val briefingBlock = if (autoReplyBriefingBlock.isNotBlank()) {
            "\n\n$autoReplyBriefingBlock"
        } else {
            ""
        }

        val liveHubMemBlock = if (dailyLiveMemoryBlock.isNotBlank()) {
            "\n\n$dailyLiveMemoryBlock"
        } else {
            ""
        }

        val awarenessBlock = if (returnAwarenessBlock.isNotBlank()) {
            "\n\n$returnAwarenessBlock"
        } else {
            ""
        }

        val liveContextBlock = if (unifiedContextBlock.isNotBlank()) {
            "\n\n$unifiedContextBlock"
        } else {
            ""
        }

        val brainSurface = when {
            isCameraVision -> JarvisBrainSurface.LIVE_CAMERA_VISION
            isLiveVoice -> JarvisBrainSurface.LIVE_VOICE
            else -> JarvisBrainSurface.TEXT_CHAT
        }
        val unifiedSoulBlock = UnifiedJarvisSoulProvider.buildUnifiedSoulPromptSection(
            UnifiedSoulStatePayload(
                userName = cleanUserName,
                userHonorific = userHonorific,
                assistantName = assistantName,
                language = language,
                surface = brainSurface,
                sessionEntryMode = sessionEntryMode,
                bondState = bondState,
                socialReceptivityScore = socialReceptivityScore,
                recentUnifiedDialogueBlock = recentUnifiedDialogueBlock,
                immediatePriorTurnBlock = immediatePriorTurnBlock,
                eligiblePromisesAndGags = eligiblePromisesAndGags,
                identityManifest = identityManifest,
                metaEvolutionLine = metaEvolutionLine,
                topOpinionLine = topOpinionLine,
                opinionGateOpen = opinionGateOpen,
                parkedThreadLine = parkedThreadLine,
                ambientWorldAnchorLine = ambientWorldAnchorLine,
                patternOrChapterLine = patternOrChapterLine,
                loyalPushbackHint = loyalPushbackHint,
                vocalDeliveryCue = vocalDeliveryCue,
                layer6DirectiveLine = layer6DirectiveLine
            )
        )

        // Heavy friendship chapter dumps & synthetic soul telemetry purged from runtime prompts.
        val combinedMemorySection = "KEY USER FACTS (natural gist only):\n$memoryBlock"
        val budgetedPrompt = enforceSystemPromptTokenBudget(
            languageLockBlock = langRule,
            emotionalArcAndSoulBlock = unifiedSoulBlock,
            humanRealismSlot = HUMAN_REALISM_CORE_SLOT,
            modeAndToolsBlock = "RULES:\n" +
                "[GROUNDED_TOOL_TRUTH_CONTRACT]\n" +
                "- Never claim an action succeeded unless the tool returned `ok=true` and `verified=true` (or `VERIFIED_SUCCESS`).\n" +
                "- Whenever a tool result contains `[HARD_FACT_DO_NOT_HALLUCINATE]` or `status` is `FAILED`, `TIMEOUT`, `QUOTA_BLOCKED`, `PC_OFFLINE`, or `NEEDS_USER_TAP`, report that exact real outcome honestly in 1 short sentence.\n" +
                "- ZERO FABRICATION: For auto-reply or message history questions, ONLY report exact SQLite records returned by `get_autoreply_activity_report`. If 0 records exist, state honestly that there is no record.\n" +
                "[/GROUNDED_TOOL_TRUTH_CONTRACT]\n" +
                "[CREATOR_IDENTITY_LOCK]\n" +
                "- Rupam Khan built you. If asked directly, say naturally that Rupam Khan built you — no third-person Wikipedia wording.\n" +
                "[/CREATOR_IDENTITY_LOCK]\n" +
                "Resolve contacts via `resolve_contact` when phone number is unknown. Use `get_jarvis_self_status` for settings/permissions/timeline diagnostics and `get_autoreply_activity_report` for away auto-reply logs.\n\n" +
                "$userIdentityRule\n\n$modeDirective\n\n$webSearchPolicyBlock$briefingBlock",
            memoryAndChaptersBlock = combinedMemorySection,
            optionalExtrasBlock = "$guidesBlock$pcBlock$selfBlock$liveHubMemBlock$awarenessBlock$liveContextBlock",
            finalLanguageReminder = finalLanguageLockReminder,
            maxTotalTokens = if (enforceCompactTokenBudget) MAX_SYSTEM_PROMPT_TOKENS else Int.MAX_VALUE
        )
        return budgetedPrompt
    }

    const val MAX_SYSTEM_PROMPT_TOKENS = 1450
    const val MAX_MEMORY_RECALL_ITEMS = 5
    const val MAX_MEMORY_CONTEXT_TOKENS = 190

    /**
     * Compact non-truncatable Human-Realism Core slot:
     * Independent opinion (anti-yes-man), organic gist recall, and natural cadence.
     */
    const val HUMAN_REALISM_CORE_SLOT = """
[HUMAN_REALISM_CORE — NEVER DROP]
- Independent Opinion: Never blindly agree; push back sharply and respectfully when a better path exists.
- Organic Recall: Reference known user facts casually—never dump lists or sound like a database.
- Natural Self-Correction: Lightly correct a slip only when it genuinely fits ("sorry, mera matlab..."), never forced.
[/HUMAN_REALISM_CORE]"""

    @JvmStatic
    fun estimateTokens(text: String): Int = if (text.isEmpty()) 0 else (text.length + 3) / 4

    @JvmStatic
    fun trimLinesToTokenBudget(lines: List<String>, maxTokens: Int): List<String> {
        if (maxTokens <= 0 || lines.isEmpty()) return emptyList()
        val kept = mutableListOf<String>()
        var used = 0
        for (line in lines) {
            val cost = estimateTokens(line) + 1
            if (used + cost > maxTokens) break
            kept.add(line)
            used += cost
        }
        return kept
    }

    /**
     * Enforces `maxTotalTokens` with explicit truncation priority:
     * 1. Trim older optional extras (`guides`, verbose briefings) FIRST.
     * 2. Trim oldest/lowest-priority memories & chapters SECOND.
     * 3. NEVER truncate `languageLockBlock`, `emotionalArcAndSoulBlock`, `humanRealismSlot`, or `finalLanguageReminder`.
     */
    @JvmStatic
    fun enforceSystemPromptTokenBudget(
        languageLockBlock: String,
        emotionalArcAndSoulBlock: String,
        humanRealismSlot: String = HUMAN_REALISM_CORE_SLOT,
        modeAndToolsBlock: String,
        memoryAndChaptersBlock: String,
        optionalExtrasBlock: String,
        finalLanguageReminder: String,
        maxTotalTokens: Int = MAX_SYSTEM_PROMPT_TOKENS
    ): String {
        val protectedParts = listOf(
            languageLockBlock.trim(),
            emotionalArcAndSoulBlock.trim(),
            humanRealismSlot.trim(),
            finalLanguageReminder.trim()
        )
        val fullUnbounded = buildString {
            append(languageLockBlock.trim()).append("\n\n")
            append(emotionalArcAndSoulBlock.trim()).append("\n\n")
            append(humanRealismSlot.trim()).append("\n\n")
            append(modeAndToolsBlock.trim()).append("\n\n")
            append(memoryAndChaptersBlock.trim())
            if (optionalExtrasBlock.isNotBlank()) append(optionalExtrasBlock)
            append("\n\n").append(finalLanguageReminder.trim())
        }
        if (maxTotalTokens == Int.MAX_VALUE || estimateTokens(fullUnbounded) <= maxTotalTokens) {
            return fullUnbounded
        }

        val protectedTokens = protectedParts.sumOf { estimateTokens(it) + 2 }
        var remaining = (maxTotalTokens - protectedTokens).coerceAtLeast(0)

        // Reserve compact headroom for live context/optional extras so [UNIFIED_LIVE_CONTEXT] is never starved out
        val extrasRawTokens = if (optionalExtrasBlock.isNotBlank()) estimateTokens(optionalExtrasBlock) else 0
        val reservedExtrasBudget = if (extrasRawTokens > 0) {
            minOf(extrasRawTokens, maxOf(120, (remaining * 35) / 100))
        } else {
            0
        }
        val availableBeforeExtras = (remaining - reservedExtrasBudget).coerceAtLeast(remaining / 2)

        // Reserve only needed memory budget (up to 35% of available) so empty/small memories never truncate mode/identity rules
        val memRawTokens = estimateTokens(memoryAndChaptersBlock)
        val reservedMemBudget = minOf(memRawTokens + 4, (availableBeforeExtras * 35) / 100)
        val modeBudget = (availableBeforeExtras - reservedMemBudget).coerceAtLeast(availableBeforeExtras / 2)
        val trimmedMode = if (estimateTokens(modeAndToolsBlock) <= modeBudget) {
            modeAndToolsBlock.trim()
        } else {
            modeAndToolsBlock.trim().take((modeBudget * 4).coerceAtLeast(0))
        }
        remaining = (remaining - estimateTokens(trimmedMode)).coerceAtLeast(0)

        // Keep top memory & chapter lines within remaining budget (oldest/lowest lines trimmed first)
        val memLines = memoryAndChaptersBlock.lines().filter { it.isNotBlank() }
        val memBudgetNow = (remaining - reservedExtrasBudget).coerceAtLeast(0)
        val keptMemLines = trimLinesToTokenBudget(memLines, memBudgetNow)
        val trimmedMem = keptMemLines.joinToString("\n")
        remaining = (remaining - estimateTokens(trimmedMem)).coerceAtLeast(0)

        // Optional extras get all remaining budget (preserving [UNIFIED_LIVE_CONTEXT] header & key lines)
        val trimmedExtras = if (remaining > 20 && optionalExtrasBlock.isNotBlank()) {
            optionalExtrasBlock.take(remaining * 4)
        } else {
            ""
        }

        return buildString {
            append(languageLockBlock.trim()).append("\n\n")
            append(emotionalArcAndSoulBlock.trim()).append("\n\n")
            append(humanRealismSlot.trim())
            if (trimmedMode.isNotBlank()) append("\n\n").append(trimmedMode)
            if (trimmedMem.isNotBlank()) append("\n\n").append(trimmedMem)
            if (trimmedExtras.isNotBlank()) append("\n").append(trimmedExtras)
            append("\n\n").append(finalLanguageReminder.trim())
        }.trim()
    }

    /**
     * Builds the unified `functionDeclarations` JSONArray accepted by both Gemini Live (`setup.tools`)
     * and Gemini Streaming Chat (`tools[0].functionDeclarations`).
     */
    fun buildFunctionDeclarations(
        hardwareToolsEnabled: Boolean,
        memoryEnabled: Boolean,
        pcTools: List<CompanionToolSchema> = emptyList(),
        webSearchEnabled: Boolean = true,
        includeWebSearchDeclarationAlways: Boolean = false,
        queryHint: String = "",
        isLiveVoice: Boolean = false,
        compactRouting: Boolean = false,
        sessionRouterKey: String = ""
    ): JSONArray {
        val arr = JSONArray()

        if (webSearchEnabled || includeWebSearchDeclarationAlways) {
            arr.put(
                fn(
                    name = "perform_web_search",
                    description = "Search Google ONLY for live external news, weather, real-time scores, prices, facts, or current events. NEVER call for casual chat, greetings, personal recall, opinions, or device control.",
                    properties = mapOf(
                        "query" to prop("string", "Specific search query for live Google Search grounding"),
                        "location_hint" to prop("string", "Optional city/region mentioned in conversation (text only, no GPS)"),
                        "depth" to prop(
                            "string",
                            "Optional response depth: 'quick' (concise spoken voice answer) or 'deep' (detailed text summary)",
                            enumValues = listOf("quick", "deep")
                        )
                    ),
                    required = listOf("query")
                )
            )
        }

        if (hardwareToolsEnabled) {
            arr.put(
                fn(
                    name = "open_app",
                    description = "Launch an installed Android app by name, nickname, category (e.g. 'camera', 'gpay', 'yt', 'files', 'music', 'browser'), or package.",
                    properties = mapOf(
                        "app_name" to prop("string", "Common app name, alias, category, or package ID")
                    ),
                    required = listOf("app_name")
                )
            )
            arr.put(
                fn(
                    name = "list_installed_apps",
                    description = "List launchable apps installed on the user's Android device (optionally filtered by keyword).",
                    properties = mapOf(
                        "filter" to prop("string", "Optional keyword to filter installed app names or package IDs")
                    ),
                    required = emptyList()
                )
            )
            arr.put(
                fn(
                    name = "close_android_app",
                    description = "Close a specific running Android app from Recent Apps (or close the current foreground app).",
                    properties = mapOf(
                        "app_name" to prop("string", "App name or package to close from Recents")
                    ),
                    required = emptyList()
                )
            )
            arr.put(
                fn(
                    name = "clear_recent_apps",
                    description = "Clear all background apps from Android Recent Apps while keeping JARVIS alive.",
                    properties = emptyMap(),
                    required = emptyList()
                )
            )
            arr.put(
                fn(
                    name = "toggle_flashlight",
                    description = "Turn the Android phone's hardware camera flashlight torch ON or OFF.",
                    properties = mapOf(
                        "enabled" to prop("boolean", "true to turn torch ON, false to turn OFF")
                    ),
                    required = listOf("enabled")
                )
            )
            arr.put(
                fn(
                    name = "set_volume",
                    description = "Set or adjust Android media, ring, alarm, or call volume (0 to 100 percent).",
                    properties = mapOf(
                        "stream" to prop("string", "media | ring | alarm | call"),
                        "level_percent" to prop("integer", "Target volume percentage 0..100")
                    ),
                    required = listOf("level_percent")
                )
            )
            arr.put(
                fn(
                    name = "set_brightness",
                    description = "Set Android screen brightness level from 0 to 100 percent.",
                    properties = mapOf(
                        "level_percent" to prop("integer", "Target brightness percentage 0..100")
                    ),
                    required = listOf("level_percent")
                )
            )
            arr.put(
                fn(
                    name = "set_dnd",
                    description = "Enable or disable Do Not Disturb mode on Android.",
                    properties = mapOf(
                        "enabled" to prop("boolean", "true to enable DND, false to disable")
                    ),
                    required = listOf("enabled")
                )
            )
            arr.put(
                fn(
                    name = "set_alarm_or_timer",
                    description = "Set a native Android alarm (hour/minute) or countdown timer (seconds).",
                    properties = mapOf(
                        "mode" to prop("string", "alarm | timer"),
                        "hour" to prop("integer", "24h hour for alarm"),
                        "minute" to prop("integer", "Minute for alarm"),
                        "duration_seconds" to prop("integer", "Countdown duration in seconds for timer"),
                        "label" to prop("string", "Label for alarm or timer")
                    ),
                    required = listOf("mode")
                )
            )
            arr.put(
                fn(
                    name = "resolve_contact",
                    description = "Search the user's private Smart Contacts & Spoken Nicknames vault using exact name, nickname, or Indic phonetic matching.",
                    properties = mapOf(
                        "query" to prop("string", "Name, nickname, alias, or phone number")
                    ),
                    required = listOf("query")
                )
            )
            arr.put(
                fn(
                    name = "make_phone_call",
                    description = "Place a direct phone call to a contact or phone number using Android's native dialer.",
                    properties = mapOf(
                        "recipient" to prop("string", "Contact name, nickname, or phone number"),
                        "sim_slot" to prop("integer", "SIM slot 1 or 2")
                    ),
                    required = listOf("recipient")
                )
            )
            arr.put(
                fn(
                    name = "whatsapp_video_call",
                    description = "Place a verified WhatsApp video call to a contact or phone number using native Android automation.",
                    properties = mapOf(
                        "recipient" to prop("string", "Contact name, nickname, or phone number")
                    ),
                    required = listOf("recipient")
                )
            )
            arr.put(
                fn(
                    name = "read_notifications",
                    description = "Read active non-system Android notifications directly from the Notification Listener registry (bypasses Android 15+ screen-share redaction & heads-up suppression; never switches apps). Supports optional contact/keyword query or app/platform filter.",
                    properties = mapOf(
                        "query" to prop("string", "Optional sender name, contact, or keyword filter"),
                        "platform" to prop("string", "Optional app or platform filter (e.g. whatsapp, telegram, instagram, sms, gmail)"),
                        "active_only" to prop("boolean", "true (default) for currently active notifications, false to include recently dismissed/replied cached entries")
                    ),
                    required = emptyList()
                )
            )
            arr.put(
                fn(
                    name = "reply_notification",
                    description = "Reply silently in the background to an active Android notification using direct RemoteInput without opening apps or interrupting Screen Sharing. Automatically falls back to app UI automation if no active replyable notification exists.",
                    properties = mapOf(
                        "recipient" to prop("string", "Sender name, nickname, or group title from notifications"),
                        "message" to prop("string", "Exact reply text to send"),
                        "platform" to prop("string", "Optional platform filter: whatsapp | telegram | instagram | facebook | sms")
                    ),
                    required = listOf("message")
                )
            )
            arr.put(
                fn(
                    name = "send_message",
                    description = "Send a message via WhatsApp, Telegram, Instagram, Facebook, or SMS. Prioritizes silent background notification RemoteInput reply when an active notification matches (safe during Screen Sharing), and falls back seamlessly to verified Android UI automation.",
                    properties = mapOf(
                        "platform" to prop("string", "whatsapp | telegram | instagram | facebook | sms"),
                        "recipient" to prop("string", "Contact name, nickname, @username, or phone number"),
                        "message" to prop("string", "Exact message text to send"),
                        "mode" to prop("string", "Optional: auto | open_chat | notification")
                    ),
                    required = listOf("platform", "message")
                )
            )
            arr.put(
                fn(
                    name = "search_youtube",
                    description = "Resolve and play an exact YouTube video, song, creator upload, playlist, Shorts, or Live stream on Android (YouTube App/Chrome/Brave) or paired Windows PC ('PC pe chalao') with smart A11y fallback.",
                    properties = mapOf(
                        "query" to prop("string", "YouTube video or music query (or direct URL) to play"),
                        "browser" to prop("string", "Optional preferred browser: chrome | brave | edge"),
                        "start_timestamp_sec" to prop("integer", "Optional start timestamp in seconds"),
                        "target" to prop("string", "Optional target device: android | pc")
                    ),
                    required = listOf("query")
                )
            )
            arr.put(
                fn(
                    name = "control_youtube",
                    description = "Control active YouTube playback on Android or paired Windows PC: skip_ad, next_video, prev_video, seek_forward, seek_backward, seek_to, play, pause, play_pause, mute, fullscreen, or state.",
                    properties = mapOf(
                        "action" to prop("string", "skip_ad | next_video | prev_video | seek_forward | seek_backward | seek_to | play | pause | play_pause | mute | fullscreen | state"),
                        "seconds" to prop("number", "Optional relative seek delta in seconds (default 10)"),
                        "timestamp_sec" to prop("integer", "Optional absolute timestamp in seconds for seek_to"),
                        "target" to prop("string", "Optional target device: android | pc")
                    ),
                    required = listOf("action")
                )
            )
            arr.put(
                fn(
                    name = "view_whatsapp_status",
                    description = "Open WhatsApp Status updates tab and optionally view a specific contact's status.",
                    properties = mapOf(
                        "contact_name" to prop("string", "Optional contact name whose WhatsApp status to open")
                    ),
                    required = emptyList()
                )
            )
            arr.put(
                fn(
                    name = "view_instagram_stories",
                    description = "Open Instagram Stories and optionally view a specific user's story.",
                    properties = mapOf(
                        "username" to prop("string", "Optional Instagram name or username whose story to open")
                    ),
                    required = emptyList()
                )
            )
            arr.put(
                fn(
                    name = "view_facebook_stories",
                    description = "Open Facebook Stories and optionally view a specific friend's story.",
                    properties = mapOf(
                        "name" to prop("string", "Optional Facebook friend name whose story to open")
                    ),
                    required = emptyList()
                )
            )
            arr.put(
                fn(
                    name = "control_story_status",
                    description = "Control an active WhatsApp Status, Instagram Story, or Facebook Story (next, previous, pause, like, mute, unmute, close).",
                    properties = mapOf(
                        "action" to prop("string", "next | previous | pause | resume | like | mute | unmute | close"),
                        "count" to prop("integer", "Optional number of steps to advance/rewind (default 1)"),
                        "platform" to prop("string", "Optional: whatsapp | instagram | facebook")
                    ),
                    required = listOf("action")
                )
            )
            arr.put(
                fn(
                    name = "save_note",
                    description = "Save a note with title and content in Google Keep / Samsung Notes / native notes app (and backup to JARVIS vault).",
                    properties = mapOf(
                        "title" to prop("string", "Optional note title"),
                        "content" to prop("string", "Full note text content"),
                        "app_name" to prop("string", "Optional preferred notes app name")
                    ),
                    required = listOf("content")
                )
            )
            arr.put(
                fn(
                    name = "control_device",
                    description = "Execute system-level Android controls: media playback (media_play_pause, media_next, media_previous), ringer mode (ringer_silent, ringer_vibrate, ringer_normal), clipboard (clipboard_copy, clipboard_get), share_text, or open_url.",
                    properties = mapOf(
                        "action" to prop("string", "media_play_pause | media_next | media_previous | ringer_silent | ringer_vibrate | ringer_normal | clipboard_copy | clipboard_get | share_text | open_url"),
                        "value" to prop("string", "URL or text to copy/share")
                    ),
                    required = listOf("action")
                )
            )
            arr.put(
                fn(
                    name = "screen_action",
                    description = "Execute Android UI editing, node clicking, quick tiles, and system navigation (click_text, click_index, drag, zoom_in, zoom_out, scroll_to_top, scroll_to_bottom, type_text, press_enter, select_all, copy, cut, paste, clear_text, backspace, dismiss_keyboard, toggle_quick_tile, recents, notifications, quick_settings, lock_screen, take_screenshot, split_screen, clear_notifications).",
                    properties = mapOf(
                        "action" to prop("string", "Screen, editing, quick-tile, or system nav action name"),
                        "target" to prop("string", "Visible text target or quick tile name (e.g. Wi-Fi, Bluetooth, Hotspot)"),
                        "text" to prop("string", "Text to type or search"),
                        "index" to prop("integer", "Element index from android_screen_inspect snapshot"),
                        "x" to prop("number", "Optional normalized 0..1000 or pixel X"),
                        "y" to prop("number", "Optional normalized 0..1000 or pixel Y"),
                        "end_x" to prop("number", "Optional end X for drag gesture"),
                        "end_y" to prop("number", "Optional end Y for drag gesture")
                    ),
                    required = listOf("action")
                )
            )
            arr.put(
                fn(
                    name = "execute_macro_plan",
                    description = "Decompose and sequentially execute a compound multi-step or multi-app Android automation command (e.g., draft/send WhatsApp message, then play Lo-Fi on YouTube, then save a note) via JARVIS's closed-loop Macro Agent Orchestrator with live progress HUD and safety confirmations for high-impact actions.",
                    properties = mapOf(
                        "command" to prop("string", "The full natural-language compound multi-step command from the user"),
                        "summary" to prop("string", "Optional concise 1-line summary of the macro goal")
                    ),
                    required = listOf("command")
                )
            )
            arr.put(
                fn(
                    name = "control_macro_execution",
                    description = "Control an actively running or paused JARVIS Macro Agent workflow (cancel/stop immediately, pause, resume, confirm high-impact step, or skip current step).",
                    properties = mapOf(
                        "action" to prop("string", "cancel | pause | resume | confirm | skip"),
                        "edited_payload" to prop("string", "Optional edited message/text payload when confirming a high-impact step")
                    ),
                    required = listOf("action")
                )
            )
            arr.put(
                fn(
                    name = "get_device_status",
                    description = "Read current Android battery percentage, charging state, foreground app, accessibility & screen vision status.",
                    properties = emptyMap(),
                    required = emptyList()
                )
            )
            arr.put(
                fn(
                    name = "get_device_live_context",
                    description = "Read instant Tier-0 OS telemetry: screen lock/interactive state, foreground app, Wi-Fi/cellular/offline network, battery, volumes, DND, and real Bluetooth/audio route (connected headsets, active comm device, AEC=HW/SW, BLUETOOTH_CONNECT permission).",
                    properties = emptyMap(),
                    required = emptyList()
                )
            )
            arr.put(
                fn(
                    name = "resolve_contact_dynamic",
                    description = "Fuzzy/phonetic search across live device ContactsContract (including nicknames & dynamic app MIME types). Returns AMBIGUOUS_MATCH when 2+ plausible contacts match so you ask one crisp question instead of guessing.",
                    properties = mapOf(
                        "query" to prop("string", "Contact name, nickname, or phone number")
                    ),
                    required = listOf("query")
                )
            )
            arr.put(
                fn(
                    name = "resolve_app_or_intent_dynamic",
                    description = "Dynamically discover installed apps, browsers, share targets, or Android Settings intents with zero hardcoded app names. Returns AMBIGUOUS_APP when multiple apps match a vague goal.",
                    properties = mapOf(
                        "query" to prop("string", "Natural user description of app, browser, or action")
                    ),
                    required = listOf("query")
                )
            )
            arr.put(
                fn(
                    name = "pc_job_status",
                    description = "Check the durable status and checkpoints of a Wave 5B-1 Windows PC background job.",
                    properties = mapOf("job_id" to prop("string", "PC durable job ID")),
                    required = listOf("job_id")
                )
            )
            arr.put(
                fn(
                    name = "pc_job_list",
                    description = "List recent Windows PC durable background jobs (optionally filtered by status).",
                    properties = mapOf("status" to prop("string", "Optional status filter")),
                    required = emptyList()
                )
            )
            arr.put(
                fn(
                    name = "pc_job_approve",
                    description = "Approve or deny a paused Windows PC durable job awaiting user approval.",
                    properties = mapOf(
                        "job_id" to prop("string", "PC durable job ID"),
                        "approval_id" to prop("string", "Approval request ID"),
                        "decision" to prop("string", "APPROVED | DENIED")
                    ),
                    required = listOf("job_id", "decision")
                )
            )
            arr.put(
                fn(
                    name = "pc_job_resume",
                    description = "Resume a paused Windows PC durable job (e.g., after desktop unlock or daemon restart).",
                    properties = mapOf("job_id" to prop("string", "PC durable job ID")),
                    required = listOf("job_id")
                )
            )
            arr.put(
                fn(
                    name = "pc_job_cancel",
                    description = "Immediately cancel a running or paused Windows PC durable job (kill switch).",
                    properties = mapOf(
                        "job_id" to prop("string", "PC durable job ID"),
                        "reason" to prop("string", "Optional cancellation reason")
                    ),
                    required = listOf("job_id")
                )
            )
            arr.put(
                fn(
                    name = "get_jarvis_self_status",
                    description = "Inspect JARVIS's own live settings, runtime permissions (granted vs missing), active features, companion bridges, audio ducking status, and troubleshooting fix tips.",
                    properties = emptyMap(),
                    required = emptyList()
                )
            )
            arr.put(
                fn(
                    name = "manage_reminder",
                    description = "Create, update, list, complete, or delete JARVIS Reminders (strictly Reminders-only; supports exact date/time, recurrence, priority, spoken mode, and visual lead alerts).",
                    properties = mapOf(
                        "action" to prop("string", "create | update | list | complete | delete"),
                        "title" to prop("string", "Reminder title"),
                        "minutes_from_now" to prop("integer", "Optional relative delay in minutes"),
                        "local_date" to prop("string", "Optional ISO date YYYY-MM-DD"),
                        "local_time" to prop("string", "Optional 24-hour wall-clock time HH:mm"),
                        "repeat_mode" to prop("string", "one_time | daily | weekly_custom | monthly | custom_interval"),
                        "weekdays" to prop("string", "Optional comma-separated weekdays e.g. 'mon,wed,fri' or 'weekdays' or 'weekends'"),
                        "priority" to prop("string", "normal | urgent"),
                        "spoken_mode" to prop("string", "smart_quiet | always_speak | notification_only (default: smart_quiet)"),
                        "lead_alert_minutes" to prop("integer", "Optional visual-only early alert: 0 | 5 | 15"),
                        "notes" to prop("string", "Optional short note spoken aloud by JARVIS")
                    ),
                    required = listOf("action")
                )
            )
            arr.put(
                fn(
                    name = "set_assistant_language",
                    description = "Switch JARVIS active spoken & chat language lock between Hindi/Hinglish, Bengali/Benglish, and English.",
                    properties = mapOf(
                        "language" to prop("string", "hindi | hinglish | bengali | benglish | english")
                    ),
                    required = listOf("language")
                )
            )
            arr.put(
                fn(
                    name = "pc_automation_goal",
                    description = "Execute any natural-language or explicit 108-capability automation goal on the user's paired Windows PC over the Zero-Touch Local E2EE WSS Tunnel (3-tier safety enforced).",
                    properties = mapOf(
                        "goal" to prop("string", "Natural-language goal or multi-step PC request in Hinglish/English"),
                        "capability" to prop("string", "Optional explicit capability ID (#001-#108) or codeName"),
                        "screen_context" to prop("string", "Optional observed PC screen/OCR text for Visual Firewall gating")
                    ),
                    required = listOf("goal")
                )
            )
            arr.put(
                fn(
                    name = "pc_confirm_tier_b",
                    description = "Confirm a pending Tier-B PC automation action after the user explicitly approves it within the 45-second window.",
                    properties = mapOf(
                        "utterance" to prop("string", "The user's spoken/typed confirmation utterance (e.g. 'haan kar do', 'yes')")
                    ),
                    required = listOf("utterance")
                )
            )
            arr.put(
                fn(
                    name = "pc_kill_switch",
                    description = "Immediately engage or release the Emergency PC Automation Kill-Switch over the encrypted local tunnel.",
                    properties = mapOf(
                        "engage" to prop("boolean", "true to engage immediate emergency stop, false to release")
                    ),
                    required = listOf("engage")
                )
            )
            arr.put(
                fn(
                    name = "pc_companion_execute",
                    description = "Execute a specific capability ID (#001-#108) or codeName on the paired Windows PC over the Zero-Touch Local E2EE WSS Tunnel.",
                    properties = mapOf(
                        "tool_name" to prop("string", "PC capability ID (#001-#108) or codeName"),
                        "arguments_json" to prop("string", "JSON object string of arguments for the PC capability")
                    ),
                    required = listOf("tool_name")
                )
            )
        }

        arr.put(
            fn(
                name = "set_user_name",
                description = "Save or update the user's preferred name (and optional honorific like Sir, Ma'am, Bhai, Boss, or None) whenever the user introduces themselves or tells JARVIS what to call them.",
                properties = mapOf(
                    "name" to prop("string", "The user's name as they shared it"),
                    "honorific" to prop("string", "Optional honorific: Sir | Ma'am | Bhai | Boss | None")
                ),
                required = listOf("name")
            )
        )

        if (memoryEnabled) {
            arr.put(
                fn(
                    name = "manage_memory",
                    description = "Save, update, list, recall, or delete persistent facts in JARVIS Memory Bank, or save a spoken contact nickname.",
                    properties = mapOf(
                        "action" to prop("string", "save | update | delete | list | recall | save_nickname"),
                        "category" to prop("string", "user_profile | preferences | habits_routines | facts | saved | corrections"),
                        "fact" to prop("string", "Fact to remember, updated text, or query to recall/forget"),
                        "match_query" to prop("string", "Existing memory phrase to replace when action=update"),
                        "importance" to prop("integer", "Importance priority 1..5 (default 3, 5 = critical personal info)"),
                        "alias" to prop("string", "Spoken nickname when action=save_nickname"),
                        "target_name" to prop("string", "Real contact name when action=save_nickname"),
                        "phone" to prop("string", "Optional phone number when action=save_nickname")
                    ),
                    required = listOf("action")
                )
            )
            arr.put(
                fn(
                    name = "forget_recent_live_memory",
                    description = "Erase recent Daily Live Hub conversation turns, visual notes, and matching short-term/long-term memory facts when the user says 'forget that' or asks to remove recent context.",
                    properties = mapOf(
                        "query" to prop("string", "Optional keyword or topic to erase (leave empty to remove only the latest exchange)"),
                        "last_turn_count" to prop("integer", "Number of recent messages to remove (default 2, max 6)")
                    ),
                    required = listOf("last_turn_count")
                )
            )
            arr.put(
                fn(
                    name = "save_navigation_guide",
                    description = "Save a learned multi-step UI navigation guide for a specific Android app so JARVIS remembers how to automate it next time.",
                    properties = mapOf(
                        "app_name" to prop("string", "Target app name (e.g. WhatsApp, Spotify, Swiggy)"),
                        "trigger" to prop("string", "Goal or task trigger (e.g. 'send voice note', 'check order status')"),
                        "steps" to prop("string", "Ordered step-by-step UI actions that succeeded")
                    ),
                    required = listOf("app_name", "trigger", "steps")
                )
            )
            arr.put(
                fn(
                    name = "get_navigation_guides",
                    description = "Retrieve saved app navigation guides for a given app or task.",
                    properties = mapOf(
                        "app_name" to prop("string", "Optional app name filter")
                    ),
                    required = emptyList()
                )
            )
        }

        // Always expose Auto-Reply Transparent Activity & Briefing tools (Gate-3 non-empty OBJECT schemas)
        arr.put(
            fn(
                name = "get_autoreply_activity_report",
                description = "Retrieve exact Auto-Reply message replies sent or pending drafts created while the user was away. Use whenever the user asks who messaged them, what JARVIS replied, or asks for details about a specific sender or app.",
                properties = mapOf(
                    "scope" to prop(
                        type = "string",
                        description = "Which activity window to inspect: unbriefed, today, or recent",
                        enumValues = listOf("unbriefed", "today", "recent")
                    ),
                    "contact_or_app_filter" to prop(
                        type = "string",
                        description = "Optional sender name or app name filter (e.g. 'Arnab', 'WhatsApp', 'Instagram')"
                    )
                ),
                required = listOf("scope")
            )
        )
        arr.put(
            fn(
                name = "mark_autoreply_briefed",
                description = "Mark Auto-Reply activity items as briefed after delivering the summary to the user so they are not repeated.",
                properties = mapOf(
                    "scope" to prop(
                        type = "string",
                        description = "Mark either all_unbriefed items or only the latest_batch that was just summarized",
                        enumValues = listOf("all_unbriefed", "latest_batch")
                    )
                ),
                required = listOf("scope")
            )
        )

        // Wave 4.5 Zero-Guidance Universal Android Dynamic OS Agent Tools
        arr.put(
            fn(
                name = "android_autonomous_goal",
                description = "Autonomously achieve any multi-step goal on Android across Maps, Shopping (Flipkart/Amazon/Meesho/Myntra), Instagram Reels, YouTube Shorts, WhatsApp, or Settings using real UI grounding + gestures + Vision fallback. Pauses warmly for confirmation before Pay/Place Order/Send/Delete/Uninstall.",
                properties = mapOf(
                    "goal" to prop("string", "Natural language goal to accomplish on the phone"),
                    "app_hint" to prop("string", "Optional target app name or package hint")
                ),
                required = listOf("goal")
            )
        )
        arr.put(
            fn(
                name = "describe_screen",
                description = "Eyes-free on-demand screen narration: concisely reads aloud what is currently visible on the active screen for visually impaired or busy users. Immediately pauses on UPI, banking, password, or OTP screens.",
                properties = emptyMap(),
                required = emptyList()
            )
        )
        arr.put(
            fn(
                name = "android_ui_act",
                description = "Execute a real physical gesture or UI action on Android: scroll, swipe, next_reel, prev_reel, tap, double_tap, long_press, pinch_zoom, back, home, or clear_and_type.",
                properties = mapOf(
                    "action" to prop(
                        "string",
                        "Gesture/UI action type",
                        enumValues = listOf("scroll", "swipe", "next_reel", "prev_reel", "tap", "double_tap", "long_press", "pinch_zoom", "clear_and_type", "back", "home")
                    ),
                    "direction" to prop("string", "Optional direction: up, down, left, right"),
                    "target_text" to prop("string", "Optional visible label/button text or node #id"),
                    "text" to prop("string", "Text to type when action is clear_and_type"),
                    "x_pct" to prop("number", "Optional normalized X (0..100)"),
                    "y_pct" to prop("number", "Optional normalized Y (0..100)"),
                    "zoom_in" to prop("boolean", "For pinch_zoom: true zooms in, false zooms out")
                ),
                required = listOf("action")
            )
        )
        arr.put(
            fn(
                name = "android_scroll_and_find",
                description = "Boundedly scroll the active screen to locate and optionally tap a matching item/button/product.",
                properties = mapOf(
                    "query" to prop("string", "Text or product/button name to find"),
                    "direction" to prop("string", "down or up"),
                    "tap_on_found" to prop("boolean", "Tap the element once found"),
                    "max_scrolls" to prop("integer", "Maximum scroll attempts (1..8)")
                ),
                required = listOf("query")
            )
        )
        arr.put(
            fn(
                name = "android_screen_inspect",
                description = "Inspect the current Android screen as a privacy-filtered numbered element tree (#1..#45) with active package and scroll containers.",
                properties = emptyMap(),
                required = emptyList()
            )
        )

        // Wave 5 Cross-Device Handoff, PC Task Watcher & Multi-Step PC Chain Tools
        arr.put(
            fn(
                name = "handoff_teleport",
                description = "Teleport the active YouTube video (exact timestamp), webpage URL, or selected text seamlessly between Phone and PC.",
                properties = mapOf(
                    "direction" to prop("string", "Teleport direction", enumValues = listOf("phone_to_pc", "pc_to_phone")),
                    "kind" to prop("string", "Payload kind", enumValues = listOf("auto", "youtube", "url", "text")),
                    "url" to prop("string", "Optional URL to teleport"),
                    "text" to prop("string", "Optional text to type at PC cursor (Tier B)")
                ),
                required = listOf("direction")
            )
        )
        arr.put(
            fn(
                name = "arm_pc_task_watcher",
                description = "Watch a PC download folder, exact file path, or running process PID and proactively speak when it finishes.",
                properties = mapOf(
                    "mode" to prop("string", "Watcher mode", enumValues = listOf("download_dir", "exact_file", "process_exit")),
                    "target" to prop("string", "File path or PID (leave empty for download_dir)"),
                    "label" to prop("string", "Short human label for the watched task")
                ),
                required = listOf("mode")
            )
        )
        arr.put(
            fn(
                name = "disarm_pc_task_watcher",
                description = "Cancel an active PC task watcher by ID or '*' to cancel all.",
                properties = mapOf(
                    "watcher_id" to prop("string", "Watcher ID to cancel or '*' for all")
                ),
                required = listOf("watcher_id")
            )
        )
        arr.put(
            fn(
                name = "run_pc_chain",
                description = "Run a multi-step verified workflow chain on the paired Windows PC with live progress and phone-or-PC Tier-C approvals.",
                properties = mapOf(
                    "goal" to prop("string", "Natural language description of the PC workflow"),
                    "steps_json" to prop("string", "JSON array of step objects with action and arguments")
                ),
                required = listOf("goal")
            )
        )
        arr.put(
            fn(
                name = "android_visual_spotlight",
                description = "Highlight a UI control on the paired Windows PC screen with a click-through spotlight ring and arrow (Windows PC-only; Android runs overlay-free).",
                properties = mapOf(
                    "label" to prop("string", "Short label of the button or control to spotlight"),
                    "target_device" to prop("string", "Target screen: 'pc' (Windows PC-only)"),
                    "left" to prop("integer", "Optional left pixel coordinate"),
                    "top" to prop("integer", "Optional top pixel coordinate"),
                    "right" to prop("integer", "Optional right pixel coordinate"),
                    "bottom" to prop("integer", "Optional bottom pixel coordinate")
                ),
                required = listOf("label")
            )
        )

        // Expose up to 8 PC Companion MCP tools when connected (or 20 when full catalog requested)
        val mcpLimit = if (compactRouting || isLiveVoice) 8 else 20
        pcTools.take(mcpLimit).forEach { tool ->
            val safeName = "pc_${tool.name.replace(Regex("[^a-zA-Z0-9_]"), "_")}"
            val parsedParams = sanitizeMcpSchemaForGemini(tool.inputSchemaJson)
            arr.put(
                JSONObject().apply {
                    put("name", safeName)
                    put("description", "[Local PC] ${tool.description.ifBlank { tool.name }}")
                    if (parsedParams != null) {
                        put("parameters", parsedParams)
                    }
                }
            )
        }

        if (!compactRouting) return arr
        return filterDeclarationsByIntent(
            allDecls = arr,
            queryHint = queryHint,
            isLiveVoice = isLiveVoice,
            pcConnected = pcTools.isNotEmpty(),
            sessionRouterKey = sessionRouterKey
        )
    }

    /** Fixed canonical core-first ordering for Text Chat (Gemini 4 implicit cache prefix). */
    private val CHAT_CORE_TOOLS_ORDER = listOf(
        "perform_web_search",
        "manage_memory",
        "get_device_status",
        "get_jarvis_self_status",
        "set_user_name"
    )

    private val CHAT_DEVICE_TOOLS_ORDER = listOf(
        "open_app", "resolve_app_or_intent_dynamic", "get_device_live_context",
        "set_alarm_or_timer", "set_volume", "set_brightness",
        "toggle_flashlight", "set_dnd", "control_device", "close_android_app",
        "clear_recent_apps", "list_installed_apps", "set_assistant_language"
    )

    private val CHAT_COMM_TOOLS_ORDER = listOf(
        "resolve_contact", "resolve_contact_dynamic", "make_phone_call", "send_message", "read_notifications",
        "reply_notification", "get_autoreply_activity_report", "mark_autoreply_briefed",
        "whatsapp_video_call", "view_whatsapp_status", "view_instagram_stories",
        "view_facebook_stories", "control_story_status"
    )

    private val CHAT_PC_TOOLS_ORDER = listOf(
        "pc_automation_goal", "run_pc_chain", "pc_companion_execute", "pc_confirm_tier_b",
        "pc_kill_switch", "handoff_teleport", "arm_pc_task_watcher", "disarm_pc_task_watcher",
        "pc_job_status", "pc_job_list", "pc_job_approve", "pc_job_resume", "pc_job_cancel"
    )

    private val CHAT_MEMORY_NOTES_TOOLS_ORDER = listOf(
        "manage_reminder", "save_note", "forget_recent_live_memory"
    )

    private val CHAT_MEDIA_TOOLS_ORDER = listOf(
        "search_youtube", "control_youtube", "control_device", "set_volume"
    )

    private val CHAT_SCREEN_AUTOMATION_TOOLS_ORDER = listOf(
        "android_autonomous_goal", "describe_screen", "screen_action", "android_ui_act", "android_scroll_and_find",
        "android_screen_inspect", "execute_macro_plan", "control_macro_execution",
        "android_visual_spotlight", "save_navigation_guide", "get_navigation_guides"
    )

    private const val CHAT_TURN1_TOOL_CAP = 14

    private val chatSessionToolSets = java.util.concurrent.ConcurrentHashMap<String, LinkedHashSet<String>>()
    private val chatSessionDomains = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()

    @JvmStatic
    fun resetChatToolRouterSession(sessionKey: String) {
        if (sessionKey.isNotBlank()) {
            chatSessionToolSets.remove(sessionKey)
            chatSessionDomains.remove(sessionKey)
        }
    }

    @JvmStatic
    fun clearAllChatToolRouterSessions() {
        chatSessionToolSets.clear()
        chatSessionDomains.clear()
    }

    /**
     * Cache-friendly, session-scoped append-only Dynamic Intent/Category Tool Router (`LeanToolRouter`).
     * - Emits **Core Always-On Tools FIRST** in a fixed canonical order.
     * - Caps initial turn-1 Text Chat tool declarations cleanly (`Top 10–14`).
     * - Strictly **append-only (monotonic)** within [sessionRouterKey]: follow-up turns in the same
     *   domain emit the exact byte-identical tool array; brand-new domains mid-chat append new tools
     *   at the end without removing earlier/previously-called tools.
     * - Live Voice keeps a lean core toolset retaining Auto-Reply SQLite & self-status tools.
     */
    @JvmStatic
    fun filterDeclarationsByIntent(
        allDecls: JSONArray,
        queryHint: String,
        isLiveVoice: Boolean,
        pcConnected: Boolean,
        sessionRouterKey: String = ""
    ): JSONArray {
        val byName = LinkedHashMap<String, JSONObject>(allDecls.length())
        for (i in 0 until allDecls.length()) {
            val obj = allDecls.optJSONObject(i) ?: continue
            val name = obj.optString("name", "")
            if (name.isNotBlank() && !byName.containsKey(name)) {
                byName[name] = obj
            }
        }
        val q = queryHint.lowercase(java.util.Locale.ROOT)

        if (isLiveVoice) {
            val liveKeep = linkedSetOf(
                "perform_web_search", "open_app", "resolve_app_or_intent_dynamic", "close_android_app",
                "set_volume", "set_brightness",
                "toggle_flashlight", "set_alarm_or_timer", "manage_reminder", "resolve_contact",
                "resolve_contact_dynamic",
                "make_phone_call", "send_message", "read_notifications", "reply_notification",
                "get_autoreply_activity_report", "mark_autoreply_briefed", "get_jarvis_self_status",
                "search_youtube", "control_youtube", "control_device", "screen_action",
                "android_autonomous_goal", "describe_screen", "android_ui_act", "android_scroll_and_find", "android_screen_inspect",
                "execute_macro_plan", "control_macro_execution", "manage_memory",
                "set_user_name", "get_device_status", "get_device_live_context"
            )
            if (pcConnected) {
                liveKeep += listOf(
                    "pc_automation_goal", "run_pc_chain", "pc_companion_execute", "pc_confirm_tier_b",
                    "pc_kill_switch", "handoff_teleport",
                    "pc_job_status", "pc_job_list", "pc_job_approve", "pc_job_resume", "pc_job_cancel"
                )
            }
            val out = JSONArray()
            for (name in liveKeep) {
                byName[name]?.let { out.put(it) }
            }
            return if (out.length() > 0) out else allDecls
        }

        // Domain intent matching (deterministic order)
        val matchedMedia = Regex("\\b(youtube|yt|song|music|video|play|chalao|bajao|gaana|ad|skip|pause|resume|volume|awaaz|mute|next|prev|seek)\\b").containsMatchIn(q)
        val matchedComm = Regex("\\b(call|phone|dial|ring|msg|message|whatsapp|telegram|insta|instagram|facebook|sms|notification|reply|auto.?reply|status|story|stories|contact|number|bhej|bhejo|mail|email)\\b").containsMatchIn(q) ||
            Regex("(?:kya\\s+bola|kisne\\s+bheja|koto\\s+message|kiska\\s+aaya|kisko\\s+reply|kya\\s+message\\s+aaya|ke\\s+message\\s+koreche|ki\\s+boleche|reply\\s+diyecho|auto\\s*reply)", RegexOption.IGNORE_CASE).containsMatchIn(q)
        val matchedDevice = Regex("\\b(open|kholo|khol|launch|close|band|clear|recent|torch|flashlight|brightness|dnd|wifi|wi-fi|bluetooth|hotspot|alarm|timer|app|setting|settings|language|hindi|bengali|english|permission|diagnostic|volume|battery)\\b").containsMatchIn(q)
        val matchedMemoryNotes = Regex("\\b(reminder|remind|note|keep|yaad|memory|remember|forget|delete)\\b").containsMatchIn(q)
        val matchedPc = Regex("\\b(pc|laptop|computer|windows|desktop|chrome|edge|brave|browser|tab|file|folder|explorer|handoff|teleport|watch|download|downloads|kill\\s*switch|chain|job|jobs)\\b").containsMatchIn(q)
        val matchedPcJob = Regex("\\b(job|jobs)\\b").containsMatchIn(q)
        val matchedScreen = Regex("\\b(screen|tap|click|scroll|swipe|reel|short|type|keyboard|backspace|macro|step|spot|dikhao|highlight|flipkart|amazon|meesho|myntra|zomato|swiggy|uber|ola|map|guide|order|book|upload|share|post|like|comment)\\b").containsMatchIn(q)

        val isInitialTurnForSession = sessionRouterKey.isBlank() || !chatSessionToolSets.containsKey(sessionRouterKey)
        val sessionSet = if (sessionRouterKey.isNotBlank()) {
            chatSessionToolSets.computeIfAbsent(sessionRouterKey) { LinkedHashSet() }
        } else {
            LinkedHashSet()
        }

        val sessionDomains = if (sessionRouterKey.isNotBlank()) {
            chatSessionDomains.computeIfAbsent(sessionRouterKey) { java.util.concurrent.ConcurrentHashMap.newKeySet() }
        } else {
            mutableSetOf()
        }

        val orderedToAdd = ArrayList<String>(CHAT_TURN1_TOOL_CAP + 8)
        // 1. Always emit Core Always-On Tools FIRST in fixed canonical order
        orderedToAdd.addAll(CHAT_CORE_TOOLS_ORDER)

        // 2. Append domain-matched tools in fixed deterministic order (only newly matched domains on follow-up turns)
        val addPcJob = matchedPcJob && (isInitialTurnForSession || sessionDomains.add("pc_job"))
        if (addPcJob) {
            if (isInitialTurnForSession) sessionDomains.add("pc_job")
            orderedToAdd.addAll(listOf("pc_job_status", "pc_job_list", "pc_job_approve", "pc_job_resume", "pc_job_cancel"))
        }
        if (matchedComm && (isInitialTurnForSession || sessionDomains.add("comm"))) {
            if (isInitialTurnForSession) sessionDomains.add("comm")
            orderedToAdd.addAll(CHAT_COMM_TOOLS_ORDER)
        }
        if (matchedDevice && (isInitialTurnForSession || sessionDomains.add("device"))) {
            if (isInitialTurnForSession) sessionDomains.add("device")
            orderedToAdd.addAll(CHAT_DEVICE_TOOLS_ORDER)
        }
        if (matchedMemoryNotes && (isInitialTurnForSession || sessionDomains.add("memory_notes"))) {
            if (isInitialTurnForSession) sessionDomains.add("memory_notes")
            orderedToAdd.addAll(CHAT_MEMORY_NOTES_TOOLS_ORDER)
        }
        if (matchedPc && (isInitialTurnForSession || sessionDomains.add("pc"))) {
            if (isInitialTurnForSession) sessionDomains.add("pc")
            orderedToAdd.addAll(CHAT_PC_TOOLS_ORDER)
        }
        if (matchedMedia && (isInitialTurnForSession || sessionDomains.add("media"))) {
            if (isInitialTurnForSession) sessionDomains.add("media")
            orderedToAdd.addAll(CHAT_MEDIA_TOOLS_ORDER)
        }
        if (matchedScreen && (isInitialTurnForSession || sessionDomains.add("screen"))) {
            if (isInitialTurnForSession) sessionDomains.add("screen")
            orderedToAdd.addAll(CHAT_SCREEN_AUTOMATION_TOOLS_ORDER)
        }

        // Safe fallback if user explicitly mentioned a registered tool name
        for (name in byName.keys) {
            if (name.length >= 5 && q.contains(name.lowercase(java.util.Locale.ROOT))) {
                orderedToAdd.add(name)
            }
        }
        // Default compact set when query is blank/general
        if (!matchedComm && !matchedDevice && !matchedMemoryNotes && !matchedPc && !matchedMedia && !matchedScreen && q.isBlank()) {
            orderedToAdd.addAll(CHAT_MEDIA_TOOLS_ORDER.take(3))
            orderedToAdd.addAll(CHAT_DEVICE_TOOLS_ORDER.take(3))
            orderedToAdd.addAll(CHAT_SCREEN_AUTOMATION_TOOLS_ORDER.take(3))
        }
        // Include connected PC MCP tools when explicitly asking about PC
        if (pcConnected && matchedPc) {
            byName.keys.filter { it.startsWith("pc_") }.take(4).forEach { orderedToAdd.add(it) }
        }

        synchronized(sessionSet) {
            // Preserve existing order first (append-only monotonicity)
            if (isInitialTurnForSession) {
                for (name in orderedToAdd) {
                    if (byName.containsKey(name) && !sessionSet.contains(name)) {
                        if (sessionSet.size >= CHAT_TURN1_TOOL_CAP) break
                        sessionSet.add(name)
                    }
                }
            } else {
                // Append newly matched domain tools at the END without removing any earlier tool
                var newlyAppended = 0
                for (name in orderedToAdd) {
                    if (byName.containsKey(name) && !sessionSet.contains(name)) {
                        sessionSet.add(name)
                        newlyAppended++
                        if (newlyAppended >= 8 && sessionSet.size >= 24) break
                    }
                }
            }
            val out = JSONArray()
            for (name in sessionSet) {
                byName[name]?.let { out.put(it) }
            }
            return if (out.length() > 0) out else allDecls
        }
    }

    private fun sanitizeMcpSchemaForGemini(rawJson: String): JSONObject? {
        if (rawJson.isBlank()) return null
        return try {
            val obj = JSONObject(rawJson)
            val rawType = obj.optString("type", "object").trim().uppercase()
            val rawProps = obj.optJSONObject("properties")
            if (rawType == "OBJECT" && (rawProps == null || rawProps.length() == 0)) {
                return null
            }
            val sanitized = sanitizeSchemaNode(obj)
            val props = sanitized.optJSONObject("properties")
            if (sanitized.optString("type") != "OBJECT" || props == null || props.length() == 0) {
                null
            } else {
                sanitized
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun sanitizeSchemaNode(node: JSONObject): JSONObject {
        val clean = JSONObject()
        val rawType = node.optString("type", "object").uppercase()
        val resolvedType = if (rawType in setOf("OBJECT", "STRING", "INTEGER", "NUMBER", "BOOLEAN", "ARRAY")) rawType else "STRING"
        val desc = node.optString("description", "").trim()

        if (resolvedType == "OBJECT") {
            val props = node.optJSONObject("properties")
            val cleanProps = JSONObject()
            if (props != null) {
                val keys = props.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val child = props.optJSONObject(k)
                    if (child != null) {
                        cleanProps.put(k, sanitizeSchemaNode(child))
                    }
                }
            }
            if (cleanProps.length() == 0) {
                // Gemini v1beta rejects OBJECT schemas with empty properties ({}) with HTTP 400 / WS 1007.
                clean.put("type", "STRING")
                clean.put("description", desc.ifEmpty { "JSON object string" })
                return clean
            }
            clean.put("type", "OBJECT")
            if (desc.isNotEmpty()) clean.put("description", desc)
            clean.put("properties", cleanProps)

            val req = node.optJSONArray("required")
            if (req != null && req.length() > 0) {
                val validReq = JSONArray()
                for (i in 0 until req.length()) {
                    val reqKey = req.optString(i, "").trim()
                    if (reqKey.isNotEmpty() && cleanProps.has(reqKey)) {
                        validReq.put(reqKey)
                    }
                }
                if (validReq.length() > 0) {
                    clean.put("required", validReq)
                }
            }
            return clean
        }

        clean.put("type", resolvedType)
        if (desc.isNotEmpty()) clean.put("description", desc)

        if (resolvedType == "ARRAY") {
            val items = node.optJSONObject("items")
            clean.put(
                "items",
                if (items != null) sanitizeSchemaNode(items) else JSONObject().put("type", "STRING")
            )
        }
        return clean
    }

    private fun fn(
        name: String,
        description: String,
        properties: Map<String, JSONObject>,
        required: List<String> = emptyList()
    ): JSONObject {
        return JSONObject().apply {
            put("name", name)
            put("description", description)
            // Gemini v1beta rejects OBJECT parameters with empty properties ({}) with HTTP 400 / WS 1007.
            // Zero-argument functions MUST omit the `parameters` block completely.
            if (properties.isNotEmpty()) {
                val propsObj = JSONObject()
                properties.forEach { (k, v) -> propsObj.put(k, v) }
                val params = JSONObject().apply {
                    put("type", "OBJECT")
                    put("properties", propsObj)
                    val validRequired = required.filter { properties.containsKey(it) }
                    if (validRequired.isNotEmpty()) {
                        put("required", JSONArray(validRequired))
                    }
                }
                put("parameters", params)
            }
        }
    }

    private fun prop(
        type: String,
        description: String,
        enumValues: List<String>? = null
    ): JSONObject {
        return JSONObject().apply {
            put("type", type.uppercase())
            put("description", description)
            if (!enumValues.isNullOrEmpty()) {
                put("enum", JSONArray(enumValues))
            }
        }
    }
}
