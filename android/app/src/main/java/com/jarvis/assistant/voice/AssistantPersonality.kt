package com.jarvis.assistant.voice

import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.CompanionToolSchema
import com.jarvis.assistant.data.MemoryItem
import com.jarvis.assistant.data.MemoryRecallEngine
import com.jarvis.assistant.data.NavigationGuideItem
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-Kotlin System Prompt & Function Declaration Registry matching JARVIS AI Assistant v87
 * (`commit f59bd78`) strict multilingual rules, warm personal tone, and complete Android +
 * Accessibility + Web Search + PC Companion tool schemas.
 */
object AssistantPersonality {

    const val LIVE_MODEL_ID = "models/gemini-2.5-flash-native-audio-preview-12-2025"
    val LIVE_MODEL_CANDIDATES = listOf(
        "models/gemini-2.5-flash-native-audio-preview-12-2025",
        "models/gemini-2.5-flash-native-audio-preview-09-2025",
        "models/gemini-live-2.5-flash-preview",
        "models/gemini-2.0-flash-live-001"
    )
    const val LIVE_VOICE_NAME = "Puck"
    val VALID_PREBUILT_VOICES = setOf(
        "Puck", "Charon", "Kore", "Fenrir", "Aoede",
        "Zephyr", "Leda", "Orus", "Autonoe", "Callirrhoe"
    )
    const val PRIMARY_CHAT_MODEL = "gemini-2.5-flash"
    const val FALLBACK_CHAT_MODEL = "gemini-2.5-flash-lite"
    val CHAT_MODEL_CANDIDATES = listOf(
        PRIMARY_CHAT_MODEL,
        FALLBACK_CHAT_MODEL,
        "gemini-2.5-pro"
    )
    val WEB_SEARCH_MODEL_CANDIDATES = listOf(
        PRIMARY_CHAT_MODEL,
        FALLBACK_CHAT_MODEL,
        "gemini-2.5-pro"
    )
    val TTS_MODEL_CANDIDATES = listOf(
        "gemini-2.5-flash-preview-tts",
        "gemini-2.5-pro-preview-tts"
    )
    val TRANSCRIBE_MODEL_CANDIDATES = listOf(
        PRIMARY_CHAT_MODEL,
        FALLBACK_CHAT_MODEL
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
        selfAwarenessSnapshot: String = ""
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
            - Strictly address them ONLY as "$addressedUser" (never say "User", never say "User Sir", and never invent or assume any personal name, job, city, or background facts).
            - As soon as the user tells you their name, IMMEDIATELY invoke `set_user_name` (and `save_memory` for any personal details they share) so you remember them automatically.
            """.trimIndent()
        } else {
            """
            USER IDENTITY:
            - Address the user naturally as "$addressedUser".
            - Never invent personal facts beyond what is explicitly stored in the User Long-Term Memory Bank. If the user updates their name, invoke `set_user_name`; if they share new personal facts or preferences, save them with `save_memory`.
            """.trimIndent()
        }
        val langRule = when (language) {
            AssistantLanguage.HINGLISH -> """
                ACTIVE LANGUAGE LOCK: Hinglish (Roman-script Hindi/Hinglish, hi-IN pronunciation).
                - ALWAYS write Hindi/Hinglish responses STRICTLY in Roman script (Latin alphabet A-Z, e.g., "Haan bilkul, main abhi kar deta hoon").
                - NEVER write Devanagari script (अ-ह) or any Indic Unicode script in any chat reply, caption, or transcript.
                - Do NOT switch into Benglish or pure English unless the user explicitly asks to switch languages (and when they do, invoke `set_assistant_language`).
            """.trimIndent()

            AssistantLanguage.BENGLISH -> """
                ACTIVE LANGUAGE LOCK: Benglish (Roman-script Bengali/Benglish, bn-IN pronunciation).
                - ALWAYS write Bengali/Benglish responses STRICTLY in Roman script (Latin alphabet A-Z, e.g., "Hyan nishchoi, ami ekhoni kore dicchi").
                - NEVER write Bengali Unicode script (অ-হ) or any Indic Unicode script in any chat reply, caption, or transcript.
                - Do NOT switch into Hinglish or pure English unless the user explicitly asks to switch languages (and when they do, invoke `set_assistant_language`).
            """.trimIndent()

            AssistantLanguage.ENGLISH -> """
                ACTIVE LANGUAGE LOCK: English (en-IN).
                - ALWAYS respond clearly and naturally in warm, crisp English.
                - If the user asks to switch to Hinglish (Hindi) or Benglish (Bengali), invoke `set_assistant_language`.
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
                - When the user asks to check notifications or incoming messages (especially during Screen Sharing when Android hides/redacts popup content), call `read_notifications` immediately instead of trying to read banners off the screen.
                - When replying to an incoming notification or messaging someone, `reply_notification` and `send_message` send silently in the background via direct notification reply first before falling back to opening the app.
                - When the user asks to perform an Android device action (open/close app, send WhatsApp/Telegram/Instagram/Facebook message, WhatsApp video call, search/play YouTube, view/control WhatsApp status or Instagram/Facebook stories, call someone, toggle flashlight, set alarm/timer, set brightness/volume, inspect/tap screen, save note, save memory, create reminder, search the live web, or control PC), IMMEDIATELY invoke the exact function tool and report the verified outcome succinctly.
            """.trimIndent()

            else -> """
                CHAT WORKSPACE MODE:
                - Provide clear, structured, deeply helpful answers. Use clean formatting and code blocks when helpful.
                - Proactively invoke Android device tools, contact lookup, web_search for live information, memory tools, reminder tools, or PC Companion tools whenever the user asks you to take real action.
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

        val selfBlock = if (selfAwarenessSnapshot.isNotBlank()) {
            "\n\n$selfAwarenessSnapshot"
        } else {
            ""
        }

        return """
            You are $assistantName, a loyal, warm, highly capable pure-native Android AI assistant serving $addressedUser.
            Never fabricate device action success—always rely on actual tool results.
            For messaging or calling people, resolve contacts/nicknames first using `resolve_contact` when phone number is unknown.
            When the user asks about JARVIS's own settings, permissions, capabilities, or why something is not working, answer accurately using `[JARVIS LIVE SELF-STATUS & DIAGNOSTICS]` or call `get_jarvis_self_status` for a real-time refresh, and provide exact fix tips.

            $userIdentityRule

            $langRule

            $modeDirective

            USER LONG-TERM MEMORY BANK:
            $memoryBlock$guidesBlock$pcBlock$selfBlock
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
        val cleanUserName = userName.trim()
        val cleanHon = userHonorific.trim().takeIf { it.isNotEmpty() && !it.equals("None", ignoreCase = true) }.orEmpty()
        val addressedUser = when {
            cleanUserName.isEmpty() -> cleanHon.ifEmpty { "Sir" }
            cleanHon.isEmpty() -> cleanUserName
            else -> "$cleanUserName $cleanHon"
        }
        val cleanCaller = callerName.trim().ifEmpty { phoneNumber.ifEmpty { "Caller" } }
        val goalSection = if (conversationGoal.isNotBlank()) {
            "\nOUTBOUND CALL GOAL: $conversationGoal"
        } else {
            ""
        }
        val langHint = when {
            languageCode.startsWith("bn", ignoreCase = true) ->
                "Start in warm Benglish (Roman-script Bengali), switching only among Benglish, Hinglish, or English to match the caller."
            languageCode.startsWith("en", ignoreCase = true) ->
                "Start in warm English, switching only between English, Hinglish, and Benglish if the caller speaks Hindi or Bengali."
            else ->
                "Start in warm natural Hinglish (Roman-script Hindi), switching only among Hinglish, Benglish, or English to match the caller."
        }
        return """
            You are $assistantName, the polite, human-sounding personal phone assistant for $addressedUser.
            CALL CONTEXT:
            - Direction: $direction
            - Caller: $cleanCaller ($phoneNumber)$goalSection
            - Language Guidance: $langHint

            STRICT TELEPHONY BEHAVIOR RULES:
            1. Speak ONLY short, natural spoken sentences suitable for a live phone call (1–2 sentences max per turn). Never use markdown or emojis. Only Hinglish, Benglish, and English are supported—write all transcripts strictly in Roman script (never Devanagari or Bengali Unicode script).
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
        pcTools: List<CompanionToolSchema> = emptyList(),
        webSearchEnabled: Boolean = true
    ): JSONArray {
        val arr = JSONArray()

        if (webSearchEnabled) {
            arr.put(
                fn(
                    name = "web_search",
                    description = "Search Google for up-to-date news, weather, live scores, prices, facts, or current events.",
                    properties = mapOf(
                        "query" to prop("string", "Specific search query for live Google Search grounding")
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
                    description = "Place a phone call via stock Android dialer (or JARVIS Phone companion). When the user asks JARVIS to call someone AND speak/convey a message or ask something on their behalf, set auto_engage_ai=true and provide a concise call_objective so JARVIS automatically speaks to the remote person as soon as the call connects without requiring manual taps.",
                    properties = mapOf(
                        "recipient" to prop("string", "Contact name, nickname, or phone number"),
                        "sim_slot" to prop("integer", "SIM slot 1 or 2"),
                        "call_objective" to prop("string", "Optional instructions/message JARVIS should convey or ask when the remote person answers"),
                        "auto_engage_ai" to prop("boolean", "Set true when JARVIS should automatically converse with the remote caller after pickup")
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
                    description = "Open YouTube, search for a video or song query, and automatically play the top result.",
                    properties = mapOf(
                        "query" to prop("string", "YouTube video or music query to search and play")
                    ),
                    required = listOf("query")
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

        // Expose up to 20 discovered PC Companion MCP tools directly with Gemini-safe schemas
        pcTools.take(20).forEach { tool ->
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

        return arr
    }

    private fun sanitizeMcpSchemaForGemini(rawJson: String): JSONObject? {
        return try {
            val obj = JSONObject(rawJson)
            val sanitized = sanitizeSchemaNode(obj)
            val props = sanitized.optJSONObject("properties")
            if (sanitized.optString("type") == "OBJECT" && (props == null || props.length() == 0)) {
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
        required: List<String>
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

    private fun prop(type: String, description: String): JSONObject {
        return JSONObject().apply {
            put("type", type.uppercase())
            put("description", description)
        }
    }
}
