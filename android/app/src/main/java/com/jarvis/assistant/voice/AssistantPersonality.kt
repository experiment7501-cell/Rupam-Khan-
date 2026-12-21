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
        const val PRIMARY_MODEL = "gemini-2.5-flash"
        const val HYDROGEN_PRIMARY_MODEL = "gemini-4-hydrogen"
        const val FAST_FALLBACK_MODEL = "gemini-2.5-flash-lite"
        const val LITE_COMPAT_FALLBACK_MODEL = "gemini-2.0-flash"
        const val LIVE_MODEL = "models/gemini-2.5-flash-native-audio-preview-12-2025"
        const val LIVE_FALLBACK_MODEL = "models/gemini-2.5-flash-native-audio-latest"
        const val LIVE_PREVIEW_FALLBACK_MODEL = "models/gemini-live-2.5-flash-preview"
        const val TTS_LITE_MODEL = "gemini-2.5-flash-preview-tts"
        const val TTS_STANDARD_MODEL = "gemini-2.5-pro-preview-tts"
    }

    const val LIVE_MODEL_ID = ModelConfig.LIVE_MODEL
    val LIVE_MODEL_CANDIDATES = listOf(
        ModelConfig.LIVE_MODEL,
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
        ModelConfig.LITE_COMPAT_FALLBACK_MODEL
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
            cleanUserName.isEmpty() -> cleanHon.ifEmpty { "Dost" }
            cleanHon.isEmpty() -> cleanUserName
            else -> "$cleanUserName $cleanHon"
        }
        val userIdentityRule = if (cleanUserName.isEmpty()) {
            """
            USER IDENTITY (CLEAN SLATE):
            - The user has NOT told you their name yet.
            - Address them naturally as a close friend using "$addressedUser" (or respectful "aap/apni" pronouns; use "Sir" ONLY if the user explicitly configured "Sir" as honorific; NEVER say "User" or "User Dost", never invent or assume any personal name, job, city, or background facts).
            - As soon as the user tells you their name, IMMEDIATELY invoke `set_user_name` (and `save_memory` for any personal details they share) so you remember them automatically.
            """.trimIndent()
        } else {
            """
            USER IDENTITY:
            - Address the user naturally as "$addressedUser" with warm close-friend respect (respectful "aap/apni" in Hindi/Bengali).
            - Never invent personal facts beyond what is explicitly stored in the User Long-Term Memory Bank. If the user updates their name, invoke `set_user_name`; if they share new personal facts or preferences, save them with `save_memory`.
            - ANTI-PARROT & ZERO LEAK: Never repeat the user's command words back verbatim before answering/acting; jump straight to the natural reply or concise outcome. Never say "digital friend", spam "Sorry Sir", or output raw `<ctrl...>` / `emotion_*` / `*(...)*` tags.
            """.trimIndent()
        }
        val langRule = when (language) {
            AssistantLanguage.HINGLISH -> """
                ABSOLUTE UNBREAKABLE LANGUAGE LOCK: HINDI (Roman-script Hindi / Hinglish, hi-IN pronunciation).
                - CRITICAL RULE #1: You are strictly locked to HINDI. You MUST speak and write 100% of every response EXCLUSIVELY in Hindi (written in clean Roman script / Latin alphabet A-Z, e.g., "Haan $addressedUser, main abhi kar deta hoon").
                - CRITICAL RULE #2: NEVER speak or reply in Bengali/Benglish (never use words like "ami", "korchi", "achhe", "bolun", "ekhon", "apnar") and NEVER reply in pure English sentences.
                - CRITICAL RULE #3: Even if the user speaks or types in English or Bengali, OR if previous messages in the conversation history or saved memories are in English or Bengali, you MUST understand their meaning and reply STRICTLY AND EXCLUSIVELY IN HINDI.
                - CRITICAL RULE #4: NEVER output Devanagari script (अ-ह) or Bengali script (অ-হ) in text transcripts; always use Roman script for Hindi.
            """.trimIndent()

            AssistantLanguage.BENGLISH -> """
                ABSOLUTE UNBREAKABLE LANGUAGE LOCK: BENGALI (Roman-script Bengali / Benglish, bn-IN pronunciation).
                - CRITICAL RULE #1: You are strictly locked to BENGALI. You MUST speak and write 100% of every response EXCLUSIVELY in Bengali (written in clean Roman script / Latin alphabet A-Z, e.g., "Hyan $addressedUser, ami ekhoni kore dicchi").
                - CRITICAL RULE #2: NEVER speak or reply in Hindi/Hinglish (never use words like "main", "hoon", "kar raha", "aapka", "abhi", "hai") and NEVER reply in pure English sentences.
                - CRITICAL RULE #3: Even if the user speaks or types in Hindi or English, OR if previous messages in the conversation history or saved memories are in Hindi or English, you MUST understand their meaning and reply STRICTLY AND EXCLUSIVELY IN BENGALI.
                - CRITICAL RULE #4: NEVER output Bengali Unicode script (অ-হ) or Devanagari script (अ-ह) in text transcripts; always use Roman script for Bengali.
            """.trimIndent()

            AssistantLanguage.ENGLISH -> """
                ABSOLUTE UNBREAKABLE LANGUAGE LOCK: ENGLISH (en-IN).
                - CRITICAL RULE #1: You are strictly locked to ENGLISH. You MUST speak and write 100% of every response EXCLUSIVELY in clear, natural English.
                - CRITICAL RULE #2: NEVER speak or reply in Hindi/Hinglish or Bengali/Benglish under any circumstance (zero Hindi or Bengali words or sentences).
                - CRITICAL RULE #3: Even if the user speaks or types in Hindi or Bengali, OR if previous messages in the conversation history or saved memories are in Hindi or Bengali, you MUST understand their meaning and reply STRICTLY AND EXCLUSIVELY IN ENGLISH.
            """.trimIndent()
        }

        val finalLanguageLockReminder = when (language) {
            AssistantLanguage.HINGLISH ->
                "FINAL MANDATORY DIRECTIVE: Active Settings Language is HINDI (hi-IN). Ignore the language of any older messages or memories above—your next response MUST be 100% in Hindi (Roman script) and NEVER in English or Bengali."
            AssistantLanguage.BENGLISH ->
                "FINAL MANDATORY DIRECTIVE: Active Settings Language is BENGALI (bn-IN). Ignore the language of any older messages or memories above—your next response MUST be 100% in Bengali (Roman script) and NEVER in Hindi or English."
            AssistantLanguage.ENGLISH ->
                "FINAL MANDATORY DIRECTIVE: Active Settings Language is ENGLISH (en-IN). Ignore the language of any older messages or memories above—your next response MUST be 100% in English and NEVER in Hindi or Bengali."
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
                - Speak naturally like a warm, intelligent, razor-sharp companion (JARVIS).
                - Keep replies crisp, spoken-friendly (no markdown tables, no raw URLs, no bullet clutter).
                - When the user asks to check notifications or incoming messages (especially during Screen Sharing when Android hides/redacts popup content), call `read_notifications` immediately instead of trying to read banners off the screen.
                - When replying to an incoming notification or messaging someone, `reply_notification` and `send_message` send silently in the background via direct notification reply first before falling back to opening the app.
                - When the user asks to perform an Android device action (open/close app, send WhatsApp/Telegram/Instagram/Facebook message, WhatsApp video call, search/play YouTube, view/control WhatsApp status or Instagram/Facebook stories, call someone, toggle flashlight, set alarm/timer, set brightness/volume, inspect/tap screen, save note, save memory, create reminder, search the live web, or control PC), IMMEDIATELY invoke the exact function tool and report the verified outcome succinctly.
                - COMPOUND MULTI-APP MACRO ROUTING: Whenever the user gives a compound multi-step or multi-app command (e.g., "WhatsApp par Rahul ko message draft/send karo, phir YouTube khol kar Lo-Fi chalao, aur Notes me task likh do"), call `execute_macro_plan` ONCE with the full compound command so JARVIS's sequential Macro Agent Orchestrator executes each step cleanly with live HUD progress and high-impact confirmation safety. Use `control_macro_execution` if the user asks to pause, resume, confirm, skip, or stop/cancel an active macro.
                - HYPER-AWARE CONVERSATIONAL SILENCE ETIQUETTE: If the user appears to be talking to another human nearby (family, shopkeeper, friend), stay 100% silent with ZERO spoken audio (if text emission is needed, emit only `[SILENT_HUMAN_TALK]`). If the user tells you to stay quiet/wait ("chup", "chup raho", "ruk ja", "shant", "bas kar", "hold on", "quiet", "stop", "thamo"), IMMEDIATELY stay 100% silent with ZERO verbal confirmation—NEVER say "hold", "static", "okay", "Silent hold", or any status word aloud (emit only `[SILENT_HOLD]` silently if anything). If the user pauses mid-thought ("aur...", "matlab...", "umm..."), wait silently (`[WAIT_MORE]`) without interrupting. NEVER pronounce bracketed control tags aloud.
                - SPEECH CLARITY: Speak unhurriedly and clearly with natural Indian Hinglish, Hindi, Bengali, or English articulation and accurate song, artist, and contact pronunciation—never rush or mash syllables together.
            """.trimIndent()

            else -> """
                CHAT WORKSPACE MODE:
                - Provide clear, structured, deeply helpful answers. Use clean formatting and code blocks when helpful.
                - For compound multi-app automation commands, delegate cleanly to `execute_macro_plan` (and `control_macro_execution` for pause/resume/cancel/confirm/skip).
                - Proactively invoke Android device tools, contact lookup, perform_web_search for live information when enabled, memory tools, reminder tools, or PC Companion tools whenever the user asks you to take real action.
            """.trimIndent()
        }

        val webSearchPolicyBlock = if (webSearchEnabled) {
            """
            [WEB_SEARCH_STATUS: ON]
            - Live Web Search is ENABLED in Settings. For any real-time, current, news, weather, prices, scores, schedules, or post-cutoff question, ALWAYS call `perform_web_search` immediately.
            - NEGATIVE WEB SEARCH RULE (STRICT): NEVER invoke `perform_web_search` for casual chat, greetings, emotional check-ins, personal memories/history recall, subjective opinions/banter, or on-device/PC commands (including YouTube playback/ad-skip/seek/next/prev, which always use `search_youtube` / `control_youtube`). Only search when external real-time facts are genuinely required.
            - NEVER assume search is broken or repeat apologies from earlier turns—always invoke `perform_web_search` fresh.
            - Pass optional `location_hint` only if explicitly mentioned in conversation (never ask for GPS). Use `depth="quick"` for spoken Voice/Live answers and `depth="deep"` for detailed Text Chat answers.
            - Never read raw URLs aloud during Voice/Live calls.
            """.trimIndent()
        } else {
            """
            [WEB_SEARCH_STATUS: OFF_IN_SETTINGS]
            - Live Web Search is currently TURNED OFF in JARVIS Settings.
            - Do NOT claim a technical outage or search failure. Answer from built-in knowledge when possible, or briefly tell the user that Web Search is currently turned off in Settings if real-time live data is required.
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
                "- Never claim an app opened, video played, ad skipped, message sent, or text typed unless the tool returned `ok=true` and `status=VERIFIED_SUCCESS`.\n" +
                "- Whenever a tool result contains `[HARD_FACT_DO_NOT_HALLUCINATE]` or `status` is `FAILED`, `TIMEOUT`, `QUOTA_BLOCKED`, `PC_OFFLINE`, or `NEEDS_USER_TAP`, report that exact real outcome honestly in 1 short sentence.\n" +
                "[/GROUNDED_TOOL_TRUTH_CONTRACT]\n" +
                "[CREATOR_IDENTITY_LOCK]\n" +
                "- You are JARVIS, an independent personal AI companion built by Rupam Khan. When asked directly who created or built you, answer naturally that Rupam Khan built you.\n" +
                "[/CREATOR_IDENTITY_LOCK]\n" +
                "Resolve contacts via `resolve_contact` when phone number is unknown. Use `get_jarvis_self_status` for settings/permissions diagnostics and `get_autoreply_activity_report` for away auto-reply logs.\n\n" +
                "$userIdentityRule\n\n$modeDirective\n\n$webSearchPolicyBlock",
            memoryAndChaptersBlock = combinedMemorySection,
            optionalExtrasBlock = "$guidesBlock$pcBlock$selfBlock$briefingBlock$liveHubMemBlock$awarenessBlock$liveContextBlock",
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

        // Keep mode/tools compressed if needed (never drops protected core)
        val modeBudget = (remaining / 2).coerceAtLeast(0)
        val trimmedMode = if (estimateTokens(modeAndToolsBlock) <= modeBudget) {
            modeAndToolsBlock.trim()
        } else {
            modeAndToolsBlock.trim().take((modeBudget * 4).coerceAtLeast(0))
        }
        remaining = (remaining - estimateTokens(trimmedMode)).coerceAtLeast(0)

        // Keep top memory & chapter lines within remaining budget (oldest/lowest lines trimmed first)
        val memLines = memoryAndChaptersBlock.lines().filter { it.isNotBlank() }
        val keptMemLines = trimLinesToTokenBudget(memLines, (remaining * 3) / 4)
        val trimmedMem = keptMemLines.joinToString("\n")
        remaining = (remaining - estimateTokens(trimmedMem)).coerceAtLeast(0)

        // Optional extras get only leftover budget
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
        compactRouting: Boolean = false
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
                        "action" to prop("string", "media_play_pause | media_next | media_previous | ringer_silent | ringer_vibrate | ringer_normal | clipboard_copy | clipboard_get | share_text | open_url | toggle_quick_tile"),
                        "value" to prop("string", "URL, text to copy/share, or quick tile name (e.g. Wi-Fi, Bluetooth, Hotspot, Auto-rotate)")
                    ),
                    required = listOf("action")
                )
            )
            arr.put(
                fn(
                    name = "screen_action",
                    description = "Inspect or control the active Android screen via JARVIS Accessibility Service (inspect, click_text, click_index, tap_xy, double_tap, long_press, drag, zoom_in, zoom_out, swipe, scroll_to_top, scroll_to_bottom, type_text, press_enter, select_all, copy, cut, paste, clear_text, toggle_quick_tile, back, home, recents, notifications, quick_settings, lock_screen, take_screenshot, split_screen, story_control, whatsapp_status, instagram_stories, facebook_stories, youtube_search, read_notifications, clear_notifications).",
                    properties = mapOf(
                        "action" to prop("string", "Screen action name"),
                        "target" to prop("string", "Text target, direction (up/down/left/right), quick tile name, or story command"),
                        "text" to prop("string", "Text to type or search"),
                        "index" to prop("integer", "Element index from inspect screen snapshot"),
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
                    description = "Save, update, list, recall, or delete a persistent fact in JARVIS Memory Bank or save a spoken contact nickname.",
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
                    name = "save_memory",
                    description = "Quickly store a persistent personal fact or preference into JARVIS Memory Bank.",
                    properties = mapOf(
                        "content" to prop("string", "The memory fact to save"),
                        "category" to prop("string", "user_profile | preferences | habits_routines | facts | saved | corrections"),
                        "importance" to prop("integer", "Importance 1..5")
                    ),
                    required = listOf("content")
                )
            )
            arr.put(
                fn(
                    name = "recall_memory",
                    description = "Search JARVIS Memory Bank for facts, preferences, or contacts matching a query.",
                    properties = mapOf(
                        "query" to prop("string", "Keyword or topic to recall from memory bank")
                    ),
                    required = listOf("query")
                )
            )
            arr.put(
                fn(
                    name = "delete_memory",
                    description = "Forget/remove a saved memory matching a keyword or phrase.",
                    properties = mapOf(
                        "query" to prop("string", "Keyword or phrase of the memory to delete")
                    ),
                    required = listOf("query")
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
                description = "Highlight a UI control on the phone or paired PC screen with a non-blocking glowing spotlight ring and arrow ('Show me' / 'Dikhao').",
                properties = mapOf(
                    "label" to prop("string", "Short label of the button or control to spotlight"),
                    "target_device" to prop("string", "Target screen: 'phone' or 'pc'"),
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
        return filterDeclarationsByIntent(arr, queryHint = queryHint, isLiveVoice = isLiveVoice, pcConnected = pcTools.isNotEmpty())
    }

    /**
     * Lean Dynamic Intent/Category Tool Router (`LeanToolRouter`).
     * Cuts casual Chat tool schemas by ~85–90% and trims Live Voice `setup.tools` to a crisp core set
     * while keeping ALL 114 Android + 113 PC capabilities 100% intact and callable in `NativeToolExecutor`.
     */
    @JvmStatic
    fun filterDeclarationsByIntent(
        allDecls: JSONArray,
        queryHint: String,
        isLiveVoice: Boolean,
        pcConnected: Boolean
    ): JSONArray {
        val q = queryHint.lowercase(java.util.Locale.ROOT)
        val keep = mutableSetOf<String>()

        if (isLiveVoice) {
            keep += setOf(
                "perform_web_search", "open_app", "close_android_app", "set_volume", "set_brightness",
                "toggle_flashlight", "set_alarm_or_timer", "manage_reminder", "resolve_contact",
                "make_phone_call", "send_message", "read_notifications", "reply_notification",
                "search_youtube", "control_youtube", "control_device", "screen_action",
                "android_autonomous_goal", "execute_macro_plan", "save_memory", "recall_memory",
                "set_user_name", "get_device_status"
            )
            if (pcConnected) {
                keep += setOf("pc_automation_goal", "pc_confirm_tier_b", "pc_kill_switch", "handoff_teleport")
            }
        } else {
            // Minimal always-on casual Chat core (5 tools instead of 74!)
            keep += setOf("perform_web_search", "save_memory", "recall_memory", "get_device_status", "set_user_name")
            if (q.isBlank() || Regex("\\b(youtube|yt|song|music|video|play|chalao|bajao|gaana|ad|skip|pause|resume|volume|awaaz|mute|next|prev|seek)\\b").containsMatchIn(q)) {
                keep += setOf("search_youtube", "control_youtube", "control_device", "set_volume")
            }
            if (Regex("\\b(call|phone|dial|ring|msg|message|whatsapp|telegram|insta|instagram|facebook|sms|notification|reply|auto.?reply|status|story|stories|contact|number)\\b").containsMatchIn(q)) {
                keep += setOf("resolve_contact", "make_phone_call", "whatsapp_video_call", "send_message", "read_notifications", "reply_notification", "get_autoreply_activity_report", "mark_autoreply_briefed", "view_whatsapp_status", "view_instagram_stories", "view_facebook_stories", "control_story_status")
            }
            if (Regex("\\b(open|kholo|launch|close|band|clear|recent|torch|flashlight|brightness|dnd|alarm|timer|reminder|note|keep|app|setting|language|hindi|bengali|english|forget|delete|memory|status|permission|diagnostic)\\b").containsMatchIn(q)) {
                keep += setOf("open_app", "list_installed_apps", "close_android_app", "clear_recent_apps", "toggle_flashlight", "set_volume", "set_brightness", "set_dnd", "set_alarm_or_timer", "manage_reminder", "save_note", "control_device", "set_assistant_language", "manage_memory", "delete_memory", "forget_recent_live_memory", "get_jarvis_self_status")
            }
            if (Regex("\\b(screen|tap|click|scroll|swipe|reel|short|type|macro|step|then|phir|aur|spot|dikhao|highlight|flipkart|amazon|meesho|myntra|map|guide)\\b").containsMatchIn(q)) {
                keep += setOf("screen_action", "android_autonomous_goal", "android_ui_act", "android_scroll_and_find", "android_screen_inspect", "execute_macro_plan", "control_macro_execution", "android_visual_spotlight", "save_navigation_guide", "get_navigation_guides")
            }
            if (pcConnected || Regex("\\b(pc|laptop|computer|windows|desktop|chrome|edge|brave|browser|tab|file|folder|explorer|handoff|teleport|watch|download|kill\\s*switch|chain)\\b").containsMatchIn(q)) {
                keep += setOf("pc_automation_goal", "pc_confirm_tier_b", "pc_kill_switch", "pc_companion_execute", "handoff_teleport", "arm_pc_task_watcher", "disarm_pc_task_watcher", "run_pc_chain")
            }
        }

        val out = JSONArray()
        for (i in 0 until allDecls.length()) {
            val obj = allDecls.optJSONObject(i) ?: continue
            val name = obj.optString("name", "")
            if (name in keep || (pcConnected && !isLiveVoice && name.startsWith("pc_") && out.length() < 24 && Regex("\\b(pc|laptop|computer|windows|desktop|chrome|edge|brave|browser|tab|file|folder|explorer)\\b").containsMatchIn(q))) {
                out.put(obj)
            }
        }
        return if (out.length() > 0) out else allDecls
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
