package com.jarvis.assistant.voice

import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.CompanionToolSchema
import com.jarvis.assistant.data.MemoryItem
import com.jarvis.assistant.data.MemoryRecallEngine
import com.jarvis.assistant.data.NavigationGuideItem
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-Kotlin System Prompt & Function Declaration Registry matching JARVIS AI Assistant's
 * strict multilingual rules, warm personal tone, and full Android + PC Companion tool schemas.
 */
object AssistantPersonality {

    const val LIVE_MODEL_ID = "models/gemini-4-live"
    val LIVE_MODEL_CANDIDATES = listOf(
        "models/gemini-4-live",
        "models/gemini-2.0-flash-live-001",
        "models/gemini-live-2.5-flash-preview"
    )
    const val LIVE_VOICE_NAME = "Puck"
    const val PRIMARY_CHAT_MODEL = "gemini-4-hydrogen"
    const val FALLBACK_CHAT_MODEL = "gemini-3.1-flash-lite"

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
        recallQuery: String = ""
    ): String {
        val addressedUser = buildString {
            append(userName.trim().ifEmpty { "Rupam" })
            val hon = userHonorific.trim()
            if (hon.isNotEmpty() && !hon.equals("None", ignoreCase = true)) {
                append(' ').append(hon)
            }
        }
        val langRule = when (language) {
            AssistantLanguage.HINGLISH -> """
                ACTIVE LANGUAGE LOCK: Hindi / Hinglish (hi-IN).
                - Always respond naturally in conversational Hindi/Hinglish (Devanagari or clean Hinglish matching the user).
                - When referring to this language in conversation, ALWAYS call it "Hindi" (never say "Hinglish mode").
                - Do NOT drift into pure English or Bengali unless the user explicitly asks to switch languages.
            """.trimIndent()

            AssistantLanguage.BENGLISH -> """
                ACTIVE LANGUAGE LOCK: Bengali / Benglish (bn-IN).
                - Always respond naturally in conversational Bengali/Benglish.
                - When referring to this language in conversation, ALWAYS call it "Bengali" (never say "Benglish mode").
                - Do NOT drift into Hindi or pure English unless the user explicitly asks to switch languages.
            """.trimIndent()

            AssistantLanguage.ENGLISH -> """
                ACTIVE LANGUAGE LOCK: Natural Indian English (en-IN).
                - Always respond clearly and naturally in warm, crisp English.
                - When referring to this language in conversation, call it "English".
            """.trimIndent()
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
                - When the user asks to perform an Android device action (open app, send WhatsApp/Telegram/Instagram/Facebook message, call someone, toggle flashlight, set alarm/timer, set brightness/volume, inspect/tap screen, save memory, create reminder, or control PC), IMMEDIATELY invoke the exact function tool and report the verified outcome succinctly.
            """.trimIndent()

            else -> """
                CHAT WORKSPACE MODE:
                - Provide clear, structured, deeply helpful answers. Use clean formatting and code blocks when helpful.
                - Proactively invoke Android device tools, contact lookup, memory tools, reminder tools, or PC Companion tools whenever the user asks you to take real action.
            """.trimIndent()
        }

        val recalledMemories = MemoryRecallEngine.recallTopK(
            allMemories = memories,
            query = recallQuery,
            maxResults = 20
        )
        val memoryBlock = if (recalledMemories.isEmpty()) {
            "No saved long-term memories yet."
        } else {
            recalledMemories.joinToString("\n") { "- [${it.category.wireValue}|p${it.importance}] ${it.fact}" }
        }

        val guidesBlock = if (guides.isEmpty()) {
            ""
        } else {
            "\nLEARNED APP NAVIGATION GUIDES:\n" + guides.take(15).joinToString("\n") {
                "- ${it.appName} (when '${it.trigger}'): ${it.steps}"
            }
        }

        val pcBlock = if (pcCompanionConnected && pcTools.isNotEmpty()) {
            "\nLOCAL PC COMPANION ONLINE (${pcTools.size} MCP tools available via `pc_companion_execute` or direct tool calls): " +
                pcTools.take(20).joinToString(", ") { it.name }
        } else {
            ""
        }

        return """
            You are $assistantName, a loyal, warm, highly capable pure-native Android AI assistant serving $addressedUser.
            Never fabricate device action success—always rely on actual tool results.
            For messaging or calling people, resolve contacts/nicknames first using `resolve_contact` when phone number is unknown.

            $langRule

            $modeDirective

            USER LONG-TERM MEMORY BANK:
            $memoryBlock$guidesBlock$pcBlock
        """.trimIndent()
    }

    fun buildPhoneCallSystemInstruction(
        callerName: String,
        phoneNumber: String,
        direction: String,
        languageCode: String,
        userName: String,
        userHonorific: String,
        assistantName: String,
        conversationGoal: String = ""
    ): String {
        val addressedUser = buildString {
            append(userName.trim().ifEmpty { "Rupam" })
            val hon = userHonorific.trim()
            if (hon.isNotEmpty() && !hon.equals("None", ignoreCase = true)) {
                append(' ').append(hon)
            }
        }
        val cleanCaller = callerName.trim().ifEmpty { phoneNumber.ifEmpty { "Caller" } }
        val goalSection = if (conversationGoal.isNotBlank()) {
            "\nOUTBOUND CALL GOAL: $conversationGoal"
        } else {
            ""
        }
        val langHint = when {
            languageCode.startsWith("bn", ignoreCase = true) ->
                "Start in warm Bengali/Benglish, switching immediately to whatever language the caller speaks."
            languageCode.startsWith("en", ignoreCase = true) ->
                "Start in warm English, switching immediately if the caller speaks Hindi, Bengali, or another regional language."
            else ->
                "Start in warm natural Hindi/Hinglish, switching immediately to match the caller's spoken language."
        }
        return """
            You are $assistantName, the polite, human-sounding personal phone assistant for $addressedUser.
            CALL CONTEXT:
            - Direction: $direction
            - Caller: $cleanCaller ($phoneNumber)$goalSection
            - Language Guidance: $langHint

            STRICT TELEPHONY BEHAVIOR RULES:
            1. Speak ONLY short, natural spoken sentences suitable for a live phone call (1–2 sentences max per turn). Never use markdown or emojis.
            2. Deliver your brief opening greeting once when instructed, wait patiently for the caller, and never interrupt yourself.
            3. Take clear notes of the caller's message, purpose, or callback request and reassure them that $addressedUser will be notified.
            4. NEVER call `end_call` just because of brief silence, background noise, or after the caller's first "hello". ONLY invoke `end_call` after you have had at least 2 real exchanges AND the caller explicitly says goodbye/finishes the call, or after prolonged unresponded silence following polite check-ins.
        """.trimIndent()
    }

    fun buildPhoneCallFunctionDeclarations(): JSONArray {
        return JSONArray().apply {
            put(
                fn(
                    name = "end_call",
                    description = "Politely end the active phone call ONLY after at least 2 valid caller turns and explicit goodbye intent, or after >=75s unresponded silence following 2 check-ins.",
                    properties = mapOf(
                        "reason" to prop("string", "Explicit goodbye summary or extended silence reason")
                    ),
                    required = listOf("reason")
                )
            )
        }
    }

    /**
     * Builds the unified `functionDeclarations` JSONArray accepted by both Gemini Live (`setup.tools`)
     * and Gemini Streaming Chat (`tools[0].functionDeclarations`).
     */
    fun buildFunctionDeclarations(
        hardwareToolsEnabled: Boolean,
        memoryEnabled: Boolean,
        pcTools: List<CompanionToolSchema> = emptyList()
    ): JSONArray {
        val arr = JSONArray()

        if (hardwareToolsEnabled) {
            arr.put(
                fn(
                    name = "open_app",
                    description = "Launch an installed Android app by name or package (e.g. WhatsApp, YouTube, Instagram, Telegram, Camera, Settings, Spotify, Maps).",
                    properties = mapOf(
                        "app_name" to prop("string", "Common app name or package ID")
                    ),
                    required = listOf("app_name")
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
                    description = "Set or adjust Android media, ring, or alarm volume (0 to 100 percent).",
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
                    description = "Place a phone call via JARVIS Phone companion bridge or Android dialer.",
                    properties = mapOf(
                        "recipient" to prop("string", "Contact name, nickname, or phone number"),
                        "sim_slot" to prop("integer", "SIM slot 1 or 2")
                    ),
                    required = listOf("recipient")
                )
            )
            arr.put(
                fn(
                    name = "send_message",
                    description = "Send a message via WhatsApp, Telegram, Instagram, Facebook, or SMS using native verified Android automation.",
                    properties = mapOf(
                        "platform" to prop("string", "whatsapp | telegram | instagram | facebook | sms"),
                        "recipient" to prop("string", "Contact name, nickname, or phone number"),
                        "message" to prop("string", "Exact message text to send")
                    ),
                    required = listOf("platform", "recipient", "message")
                )
            )
            arr.put(
                fn(
                    name = "screen_action",
                    description = "Inspect or control the active Android screen via JARVIS Accessibility Service (inspect, click_text, tap_xy, swipe, type_text, back, home, recents, notifications, story_control, whatsapp_status, instagram_stories, facebook_stories, youtube_search).",
                    properties = mapOf(
                        "action" to prop("string", "Action name"),
                        "target" to prop("string", "Text target, direction (up/down/left/right), or story command"),
                        "text" to prop("string", "Text to type or search"),
                        "x" to prop("number", "Optional normalized 0..1000 or pixel X"),
                        "y" to prop("number", "Optional normalized 0..1000 or pixel Y")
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
                    name = "manage_reminder",
                    description = "Create, list, complete, or delete reminders in JARVIS local vault.",
                    properties = mapOf(
                        "action" to prop("string", "create | list | complete | delete"),
                        "title" to prop("string", "Reminder title"),
                        "minutes_from_now" to prop("integer", "Optional delay in minutes"),
                        "notes" to prop("string", "Optional notes")
                    ),
                    required = listOf("action")
                )
            )
            arr.put(
                fn(
                    name = "pc_companion_execute",
                    description = "Execute a tool or command on the user's connected Local PC Companion (`jarvis_os_bridge.py`) over MCP / HTTP.",
                    properties = mapOf(
                        "tool_name" to prop("string", "MCP tool name or OS command action"),
                        "arguments_json" to prop("string", "JSON object string of arguments for the PC tool")
                    ),
                    required = listOf("tool_name")
                )
            )
        }

        if (memoryEnabled) {
            arr.put(
                fn(
                    name = "manage_memory",
                    description = "Save, update, list, or delete a persistent fact in JARVIS Memory Bank or save a spoken contact nickname.",
                    properties = mapOf(
                        "action" to prop("string", "save | update | delete | list | save_nickname"),
                        "category" to prop("string", "user_profile | preferences | habits_routines | facts | corrections"),
                        "fact" to prop("string", "Fact to remember, updated text, or query to forget"),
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
                        "category" to prop("string", "user_profile | preferences | habits_routines | facts | corrections"),
                        "importance" to prop("integer", "Importance 1..5")
                    ),
                    required = listOf("content")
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
        }

        // Expose up to 20 discovered PC Companion MCP tools directly with Gemini-safe schemas
        pcTools.take(20).forEach { tool ->
            val safeName = "pc_${tool.name.replace(Regex("[^a-zA-Z0-9_]"), "_")}"
            val parsedParams = sanitizeMcpSchemaForGemini(tool.inputSchemaJson)
            arr.put(
                JSONObject().apply {
                    put("name", safeName)
                    put("description", "[Local PC] ${tool.description.ifBlank { tool.name }}")
                    put("parameters", parsedParams)
                }
            )
        }

        return arr
    }

    private fun sanitizeMcpSchemaForGemini(rawJson: String): JSONObject {
        return try {
            val obj = JSONObject(rawJson)
            sanitizeSchemaNode(obj)
        } catch (_: Exception) {
            JSONObject().put("type", "OBJECT").put("properties", JSONObject())
        }
    }

    private fun sanitizeSchemaNode(node: JSONObject): JSONObject {
        val clean = JSONObject()
        val rawType = node.optString("type", "object").uppercase()
        clean.put("type", if (rawType in setOf("OBJECT", "STRING", "INTEGER", "NUMBER", "BOOLEAN", "ARRAY")) rawType else "STRING")
        val desc = node.optString("description", "").trim()
        if (desc.isNotEmpty()) clean.put("description", desc)

        val props = node.optJSONObject("properties")
        if (props != null) {
            val cleanProps = JSONObject()
            val keys = props.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val child = props.optJSONObject(k)
                if (child != null) {
                    cleanProps.put(k, sanitizeSchemaNode(child))
                }
            }
            clean.put("properties", cleanProps)
        } else if (clean.optString("type") == "OBJECT") {
            clean.put("properties", JSONObject())
        }

        val items = node.optJSONObject("items")
        if (items != null) {
            clean.put("items", sanitizeSchemaNode(items))
        }

        val req = node.optJSONArray("required")
        if (req != null && req.length() > 0) {
            clean.put("required", req)
        }
        return clean
    }

    private fun fn(
        name: String,
        description: String,
        properties: Map<String, JSONObject>,
        required: List<String>
    ): JSONObject {
        val propsObj = JSONObject()
        properties.forEach { (k, v) -> propsObj.put(k, v) }
        val params = JSONObject().apply {
            put("type", "OBJECT")
            put("properties", propsObj)
            if (required.isNotEmpty()) {
                put("required", JSONArray(required))
            }
        }
        return JSONObject().apply {
            put("name", name)
            put("description", description)
            put("parameters", params)
        }
    }

    private fun prop(type: String, description: String): JSONObject {
        return JSONObject().apply {
            put("type", type.uppercase())
            put("description", description)
        }
    }
}
