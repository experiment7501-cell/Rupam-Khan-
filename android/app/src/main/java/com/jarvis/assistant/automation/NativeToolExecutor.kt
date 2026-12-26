package com.jarvis.assistant.automation

import android.content.Context
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.autoreply.AutoReplyBriefingCoordinator
import com.jarvis.assistant.autoreply.JarvisNotificationListenerService
import com.jarvis.assistant.context.JarvisContextEngine
import com.jarvis.assistant.pcautomation.PcAutomationOrchestrator
import com.jarvis.assistant.pcautomation.PcCapabilityRegistry
import com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.ContactResolver
import com.jarvis.assistant.data.JarvisAutoBackupWorker
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.data.MemoryRecallEngine
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.macro.MacroAgentOrchestrator
import com.jarvis.assistant.macro.MacroConfirmationDecision
import com.jarvis.assistant.vision.AutomationLeaseOutcome
import com.jarvis.assistant.vision.HardwareTorchController
import com.jarvis.assistant.vision.ScreenVisionGate
import com.jarvis.assistant.vision.VisionFrameArbitrator
import com.jarvis.assistant.voice.LiveWebSearchEngine
import com.jarvis.assistant.voice.SearchDepth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Direct Zero-Hop Native Tool Executor shared by `GeminiLiveClient` and `GeminiChatClient`.
 * Dispatches Android hardware tools, Accessibility automation, Smart Contact resolution,
 * Memory Bank CRUD, App Navigation Guides, Reminders, Web Search, and Local PC Companion MCP tools.
 */
class NativeToolExecutor(
    private val appContext: Context,
    private val settingsStore: JarvisSettingsStore,
    private val vault: JarvisVaultDatabase,
    private val deviceController: NativeDeviceController,
    private val torchController: HardwareTorchController,
    private val getLatestBriefingBatchIds: () -> List<String> = { emptyList() },
    private val onBriefingMarked: () -> Unit = {},
    private val onForgetRecentLiveMemory: (suspend (query: String, lastTurnCount: Int) -> JSONObject)? = null,
    private val liveWebSearchEngine: LiveWebSearchEngine = LiveWebSearchEngine(appContext = appContext)
) {
    private val automationExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "JarvisAutomationWorker").apply { isDaemon = true }
    }
    private val automationDispatcher = automationExecutor.asCoroutineDispatcher()
    private val asyncAgentScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + automationDispatcher
    )
    @Volatile
    private var activeGoalJob: kotlinx.coroutines.Job? = null

    /** Delivers async goal milestones, Tier-C prompts, FLAG_SECURE pauses, and final verified outcomes to Gemini Live (`Puck`). */
    @Volatile
    var onAsyncGoalEvent: ((status: String, message: String, confirmationPrompt: String?) -> Unit)? = null

    private val mutatingDedupGuard = MutatingToolDedupGuard()

    private val persistentAutonomousAgent: AndroidAutonomousAgent by lazy {
        val skillFile = java.io.File(appContext.filesDir, "jarvis_android_skills.json")
        AndroidAutonomousAgent(
            gestureEngine = sharedGestureEngine,
            planner = GeminiAgentActionPlanner(appContext = appContext),
            skillCache = ProceduralSkillCache(persistenceFile = skillFile),
            proceduralMemory = AndroidSqliteProceduralMemoryDb.getInstance(appContext),
            semanticMemory = com.jarvis.assistant.memory.ProceduralMemoryStore.getInstance(appContext),
            isCallOrLockActive = {
                val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
                val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                val locked = runCatching { km?.isKeyguardLocked == true }.getOrDefault(false)
                val mode = runCatching { am?.mode ?: android.media.AudioManager.MODE_NORMAL }
                    .getOrDefault(android.media.AudioManager.MODE_NORMAL)
                locked || mode == android.media.AudioManager.MODE_IN_CALL || mode == android.media.AudioManager.MODE_RINGTONE
            }
        )
    }

    companion object {
        const val ASYNC_GOAL_WAKELOCK_MAX_MS: Long = 180_000L
        val sharedGestureEngine: UniversalGestureEngine by lazy { UniversalGestureEngine() }
        val sharedAutonomousAgent: AndroidAutonomousAgent by lazy {
            AndroidAutonomousAgent(gestureEngine = sharedGestureEngine)
        }
    }

    suspend fun execute(toolName: String, args: JSONObject): JSONObject {
        val cleanLower = toolName.trim().lowercase(Locale.ROOT)
        if (!mutatingDedupGuard.shouldAllow(cleanLower, args.toString())) {
            return GroundedToolResult.wrapToolJsonIfNeeded(
                toolName,
                JSONObject()
                    .put("ok", false)
                    .put("status", "FAILED")
                    .put("errorCode", "DUPLICATE_MUTATING_CALL_BLOCKED")
                    .put("message", "Duplicate '$toolName' call ignored within safety window.")
            )
        }
        val rawResult = executeInternal(toolName, args)
        return GroundedToolResult.wrapToolJsonIfNeeded(toolName, rawResult)
    }

    private suspend fun executeInternal(toolName: String, args: JSONObject): JSONObject {
        val cleanName = toolName.trim()

        // Direct prefixed PC capability calls (e.g. `pc_sys_health_snapshot`) route cleanly through
        // V5.6 PcAutomationOrchestrator -> ZeroTouchPcTunnel, NEVER intercepting top-level V5.6 tools!
        val reservedPcTools = setOf(
            "pc_automation_goal",
            "pc_confirm_tier_b",
            "pc_kill_switch",
            "pc_companion_execute",
            "pc_job_status",
            "pc_job_list",
            "pc_job_approve",
            "pc_job_resume",
            "pc_job_cancel"
        )
        if (cleanName.startsWith("pc_") && cleanName.lowercase() !in reservedPcTools) {
            val rawCap = cleanName.removePrefix("pc_")
            val argMap = linkedMapOf<String, String>()
            val keys = args.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                argMap[k] = args.optString(k, "")
            }
            return PcAutomationOrchestrator.executeGoal(
                context = appContext,
                goalText = rawCap,
                explicitCapabilityIdOrCode = rawCap,
                explicitArguments = argMap,
                transport = ZeroTouchPcTunnel.getInstance(appContext)
            ).toToolResponseJson()
        }

        val lowerName = cleanName.lowercase()
        val normalizedName = when (lowerName) {
            "open_android_app" -> "open_app"
            "make_call" -> "make_phone_call"
            "send_whatsapp", "send_telegram", "send_instagram", "send_facebook", "send_sms" -> "send_message"
            "read_notification", "get_notifications", "check_notifications", "list_notifications" -> "read_notifications"
            "reply_to_notification", "send_notification_reply" -> "reply_notification"
            "set_brightness", "brightness" -> "set_brightness"
            "set_volume", "adjust_volume" -> "set_volume"
            "set_alarm", "set_timer_alarm" -> "set_alarm_or_timer"
            "create_reminder", "list_reminders", "update_reminder", "complete_or_delete_reminder" -> "manage_reminder"
            "search_contacts", "list_contacts" -> "resolve_contact"
            "android_inspect_screen", "android_ui_automation" -> "screen_action"
            "android_system_control" -> "control_device"
            "autoreply_activity_report", "get_autoreply_report", "check_autoreply_replies" -> "get_autoreply_activity_report"
            "mark_briefing_seen", "clear_autoreply_briefing" -> "mark_autoreply_briefed"
            "inspect_jarvis_status", "self_diagnostics", "jarvis_status" -> "get_jarvis_self_status"
            "discover_apps", "installed_apps" -> "list_installed_apps"
            "forget_that", "forget_live_memory" -> "forget_recent_live_memory"
            "web_search", "google_search" -> "perform_web_search"
            "run_macro", "multi_step_macro", "macro_plan" -> "execute_macro_plan"
            "stop_macro", "cancel_macro", "pause_macro", "resume_macro" -> "control_macro_execution"
            else -> lowerName
        }

        return when (normalizedName) {
            "perform_web_search" -> {
                val query = args.optString("query", "").trim()
                val locationHint = args.optString("location_hint", "").trim()
                val depth = SearchDepth.fromWire(args.optString("depth", ""), default = SearchDepth.QUICK)
                val result = liveWebSearchEngine.search(
                    query = query,
                    apiKey = settingsStore.current.geminiApiKey,
                    isEnabled = settingsStore.webSearchEnabled.value,
                    locationHint = locationHint,
                    depth = depth
                )
                result.toToolJson(query)
            }

            "open_app" -> {
                val targetApp = args.optString("app_name", args.optString("app", args.optString("target", "")))
                ScreenVisionGate.withAutomationGate("Opening $targetApp") {
                    withContext(automationDispatcher) {
                        val (ok, msg) = deviceController.launchApp(targetApp)
                        JSONObject().put("ok", ok).put("message", msg)
                    }
                }
            }

            "list_installed_apps" -> {
                val filter = args.optString("filter", args.optString("query", "")).trim()
                val apps = deviceController.listInstalledApps(filter.ifBlank { null }, limit = 60)
                val arr = JSONArray()
                apps.forEach { entry ->
                    arr.put(
                        JSONObject()
                            .put("name", entry.label)
                            .put("package", entry.packageName)
                            .put("workProfile", entry.isWorkProfile)
                    )
                }
                JSONObject()
                    .put("ok", true)
                    .put("count", apps.size)
                    .put("apps", arr)
                    .put(
                        "message",
                        if (apps.isEmpty()) "No launchable apps matched '$filter'."
                        else "Found ${apps.size} installed app(s): ${apps.take(15).joinToString(", ") { it.label }}."
                    )
            }

            "close_android_app" -> {
                val targetApp = args.optString("app_name", args.optString("app", ""))
                ScreenVisionGate.withAutomationGate("Closing app") {
                    withContext(automationDispatcher) {
                        val (ok, msg) = deviceController.closeAppFromRecents(targetApp)
                        JSONObject().put("ok", ok).put("message", msg)
                    }
                }
            }

            "clear_recent_apps" -> {
                ScreenVisionGate.withAutomationGate("Clearing recent apps") {
                    withContext(automationDispatcher) {
                        val (ok, msg) = deviceController.clearAllRecentApps()
                        JSONObject().put("ok", ok).put("message", msg)
                    }
                }
            }

            "toggle_flashlight" -> {
                val enabled = args.optBoolean("enabled", true)
                val (ok, msg) = torchController.setTorch(enabled)
                JSONObject().put("ok", ok).put("enabled", enabled).put("message", msg)
            }

            "set_volume" -> {
                val stream = args.optString("stream", "media")
                val pct = args.optInt("level_percent", args.optInt("level", 60))
                val (ok, msg) = deviceController.setVolume(stream, pct)
                JSONObject().put("ok", ok).put("message", msg)
            }

            "set_brightness" -> {
                val pct = args.optInt("level_percent", args.optInt("level", 65))
                val (ok, msg) = deviceController.setBrightness(pct)
                JSONObject().put("ok", ok).put("message", msg)
            }

            "set_dnd" -> {
                val enabled = args.optBoolean("enabled", true)
                val (ok, msg) = deviceController.setDoNotDisturb(enabled)
                JSONObject().put("ok", ok).put("message", msg)
            }

            "set_alarm_or_timer" -> {
                val defaultMode = if (lowerName == "set_alarm") "alarm" else "timer"
                val mode = args.optString("mode", defaultMode)
                val hour = args.optInt("hour", 7)
                val minute = args.optInt("minute", 0)
                val durationSec = args.optInt("duration_seconds", args.optInt("seconds", 0))
                val label = args.optString("label", "")
                val (ok, msg) = deviceController.setAlarmOrTimer(
                    mode = mode,
                    hour = hour,
                    minute = minute,
                    durationSeconds = durationSec,
                    label = label
                )
                JSONObject().put("ok", ok).put("message", msg)
            }

            "resolve_contact" -> {
                val query = args.optString("query", "").trim()
                if (lowerName == "list_contacts" && query.isEmpty()) {
                    val arr = JSONArray()
                    vault.contacts.value.take(25).forEach { c ->
                        arr.put(
                            JSONObject().apply {
                                put("name", c.name)
                                put("phone", c.phone)
                                put("nickname", c.nickname)
                            }
                        )
                    }
                    JSONObject()
                        .put("ok", true)
                        .put("matches", arr)
                        .put("message", "Listed ${arr.length()} contacts from vault.")
                } else {
                    val matches = ContactResolver.resolve(
                        query = query,
                        contacts = vault.contacts.value,
                        aliases = vault.contactAliases.value
                    )
                    val arr = JSONArray()
                    matches.take(5).forEach { m ->
                        arr.put(
                            JSONObject().apply {
                                put("name", m.contact.name)
                                put("phone", m.contact.phone)
                                put("nickname", m.contact.nickname)
                                put("score", m.score)
                                put("reason", m.reason)
                            }
                        )
                    }
                    JSONObject().apply {
                        put("ok", matches.isNotEmpty())
                        put("matches", arr)
                        put(
                            "message",
                            if (matches.isNotEmpty()) {
                                "Matched ${matches.first().contact.name} (${matches.first().contact.phone})."
                            } else {
                                "No contact matched '$query' in vault. Ask user to sync contacts or share number."
                            }
                        )
                    }
                }
            }

            "make_phone_call" -> {
                val recipient = args.optString("recipient", args.optString("target", args.optString("phone", ""))).trim()
                val simSlot = args.optInt("sim_slot", 1).coerceIn(1, 2)
                val matches = ContactResolver.resolve(recipient, vault.contacts.value, vault.contactAliases.value)
                val bestContact = matches.firstOrNull()?.contact
                val resolvedPhone = bestContact?.phone?.takeIf { it.isNotBlank() } ?: resolvePhoneOrRaw(recipient)
                val displayName = bestContact?.name?.takeIf { it.isNotBlank() } ?: recipient
                val isRemotePc = args.optBoolean("remote_pc_origin", false)
                when {
                    resolvedPhone.isEmpty() -> JSONObject().put("ok", false).put("error", "Could not find phone number for '$recipient'.")
                    isRemotePc && com.jarvis.assistant.pcautomation.ReversePhoneCapabilityBridge.isEmergencyNumber(resolvedPhone) ->
                        JSONObject()
                            .put("ok", false)
                            .put("error", "EMERGENCY_NUMBER_BLOCKED")
                            .put("message", "Remote call to emergency number is blocked.")
                    isRemotePc && deviceController.isDeviceKeyguardLocked() ->
                        JSONObject()
                            .put("ok", false)
                            .put("error", "NEEDS_USER_TAP")
                            .put("status", "NEEDS_USER_TAP")
                            .put("message", "Phone is locked — unlock phone to place the call.")
                    else -> {
                        val (ok, msg) = deviceController.placePhoneCall(resolvedPhone, simSlot)
                        val lowerMsg = msg.lowercase(Locale.ROOT)
                        val blockedByOs = !ok && ("background" in lowerMsg || "security" in lowerMsg || "bal" in lowerMsg || "lock" in lowerMsg)
                        JSONObject()
                            .put("ok", ok)
                            .put("phone", resolvedPhone)
                            .put("recipient", displayName)
                            .apply {
                                if (blockedByOs) {
                                    put("error", "NEEDS_USER_TAP")
                                    put("status", "NEEDS_USER_TAP")
                                }
                            }
                            .put("message", msg)
                    }
                }
            }

            "whatsapp_video_call" -> {
                val recipient = args.optString("recipient", args.optString("target", "")).trim()
                val matches = ContactResolver.resolve(recipient, vault.contacts.value, vault.contactAliases.value)
                val best = matches.firstOrNull()?.contact
                val targetName = best?.name ?: recipient
                val targetPhone = best?.phone ?: resolvePhoneOrRaw(recipient)
                ScreenVisionGate.withAutomationGate("WhatsApp video call") {
                    withContext(automationDispatcher) {
                        val (ok, msg) = deviceController.placeWhatsAppVideoCall(targetName, targetPhone)
                        JSONObject().put("ok", ok).put("recipient", targetName).put("message", msg)
                    }
                }
            }

            "read_notifications" -> {
                val query = args.optString("query", args.optString("sender", "")).trim()
                val platform = args.optString("platform", args.optString("app", "")).trim()
                val activeOnly = args.optBoolean("active_only", true)
                withContext(Dispatchers.IO) {
                    deviceController.readNotificationsBypassingRedaction(
                        query = query,
                        platform = platform,
                        activeOnly = activeOnly,
                        limit = 15
                    )
                }
            }

            "reply_notification" -> {
                val recipient = args.optString("recipient", args.optString("sender", args.optString("target", ""))).trim()
                val message = args.optString("message", args.optString("text", "")).trim()
                val platform = args.optString("platform", args.optString("app", "")).trim()
                if (message.isEmpty()) {
                    JSONObject().put("ok", false).put("error", "Please provide a reply message.")
                } else {
                    val matches = if (recipient.isNotEmpty()) {
                        ContactResolver.resolve(recipient, vault.contacts.value, vault.contactAliases.value)
                    } else {
                        emptyList()
                    }
                    val best = matches.firstOrNull()?.contact
                    val targetName = best?.name ?: recipient
                    val altNames = buildList {
                        if (recipient.isNotEmpty()) add(recipient)
                        best?.let {
                            if (it.name.isNotBlank()) add(it.name)
                            if (it.nickname.isNotBlank()) add(it.nickname)
                        }
                    }.distinct()

                    val directOutcome = withContext(Dispatchers.IO) {
                        JarvisNotificationListenerService.replyToActiveNotification(
                            context = appContext,
                            recipientQuery = targetName,
                            message = message,
                            platformOrApp = platform.ifBlank { null },
                            alternateNames = altNames
                        )
                    }
                    if (directOutcome.success) {
                        JSONObject()
                            .put("ok", true)
                            .put("method", "direct_remote_input")
                            .put("platform", directOutcome.appLabel)
                            .put("recipient", directOutcome.senderName)
                            .put("message", directOutcome.message)
                    } else if (platform.isNotBlank() && targetName.isNotBlank()) {
                        val targetPhone = best?.phone ?: recipient.filter { it.isDigit() || it == '+' }
                        ScreenVisionGate.withAutomationGate("Replying via $platform") {
                            withContext(automationDispatcher) {
                                val grounded = deviceController.sendPlatformMessageGrounded(
                                    platform = platform,
                                    recipientName = targetName,
                                    phoneNumber = targetPhone,
                                    message = message,
                                    mode = "auto"
                                )
                                grounded.toJson().put("method", "app_ui_fallback")
                            }
                        }
                    } else {
                        JSONObject()
                            .put("ok", false)
                            .put("error", directOutcome.fallbackReason.ifBlank { "No matching active replyable notification found." })
                    }
                }
            }

            "send_message" -> {
                val inferredPlatform = when (lowerName) {
                    "send_whatsapp" -> "whatsapp"
                    "send_telegram" -> "telegram"
                    "send_instagram" -> "instagram"
                    "send_facebook" -> "facebook"
                    "send_sms" -> "sms"
                    else -> "whatsapp"
                }
                val platform = args.optString("platform", inferredPlatform).ifBlank { inferredPlatform }
                val recipient = args.optString("recipient", args.optString("target", "")).trim()
                val message = args.optString("message", args.optString("text", "")).trim()
                val mode = args.optString("mode", "auto").trim()
                val draftOnly = args.optBoolean("draft_only", false)
                val matches = if (recipient.isNotEmpty()) {
                    ContactResolver.resolve(recipient, vault.contacts.value, vault.contactAliases.value)
                } else {
                    emptyList()
                }
                val best = matches.firstOrNull()?.contact
                val targetName = best?.name ?: recipient
                val targetPhone = best?.phone ?: recipient.filter { it.isDigit() || it == '+' }
                val altNames = buildList {
                    if (recipient.isNotEmpty()) add(recipient)
                    best?.let {
                        if (it.name.isNotBlank()) add(it.name)
                        if (it.nickname.isNotBlank()) add(it.nickname)
                    }
                    matches.take(3).forEach { m ->
                        if (m.contact.name.isNotBlank()) add(m.contact.name)
                        if (m.contact.nickname.isNotBlank()) add(m.contact.nickname)
                    }
                }.distinct()

                if (draftOnly) {
                    val draftRes = deviceController.openMessageDraftOnly(
                        platform = platform,
                        recipientName = targetName,
                        phoneNumber = targetPhone,
                        message = message
                    )
                    draftRes
                } else {
                    // Phase 1 confirmed priority: silent RemoteInput notification reply first, then app UI fallback
                    val directOutcome = if (!mode.equals("open_chat", ignoreCase = true) && message.isNotBlank()) {
                        withContext(Dispatchers.IO) {
                            JarvisNotificationListenerService.replyToActiveNotification(
                                context = appContext,
                                recipientQuery = targetName,
                                message = message,
                                platformOrApp = platform.ifBlank { null },
                                alternateNames = altNames
                            )
                        }
                    } else {
                        null
                    }

                    if (directOutcome != null && directOutcome.success) {
                        JSONObject()
                            .put("ok", true)
                            .put("method", "direct_remote_input")
                            .put("recipient", directOutcome.senderName.ifBlank { targetName })
                            .put("message", directOutcome.message)
                    } else {
                        ScreenVisionGate.withAutomationGate("Sending via $platform") {
                            withContext(automationDispatcher) {
                                deviceController.sendPlatformMessageGrounded(
                                    platform = platform,
                                    recipientName = targetName,
                                    phoneNumber = targetPhone,
                                    message = message,
                                    mode = mode
                                ).toJson()
                            }
                        }
                    }
                }
            }

            "search_youtube" -> {
                val query = args.optString("query", args.optString("text", "")).trim()
                val browser = args.optString("browser", "").ifBlank { null }
                val target = args.optString("target", "").trim().lowercase()
                val startTs = if (args.has("start_timestamp_sec")) args.optInt("start_timestamp_sec", 0) else null
                val pcCmd = if (target == "pc") {
                    com.jarvis.assistant.youtube.ParsedPcYouTubeCommand(
                        rpcMethod = "sky_youtube_play",
                        query = query,
                        browser = browser.orEmpty(),
                        startTimestampSec = startTs
                    )
                } else {
                    com.jarvis.assistant.youtube.YouTubeSmartResolver.parsePcYouTubeCommand(query)
                }
                if (pcCmd != null) {
                    com.jarvis.assistant.youtube.YouTubeSmartController.routePcYouTubeCommand(appContext, pcCmd)
                } else {
                    ScreenVisionGate.withAutomationGate("Opening YouTube") {
                        withContext(automationDispatcher) {
                            com.jarvis.assistant.youtube.YouTubeSmartController.playSmart(
                                context = appContext,
                                rawQuery = query,
                                preferredBrowser = browser,
                                startTimestampSec = startTs
                            ).toToolJson()
                        }
                    }
                }
            }

            "control_youtube" -> {
                val action = args.optString("action", "skip_ad").trim()
                val target = args.optString("target", "android").trim().lowercase()
                val seconds = if (args.has("seconds")) args.optDouble("seconds", 10.0) else null
                val timestampSec = if (args.has("timestamp_sec")) args.optInt("timestamp_sec", 0) else null
                if (target == "pc") {
                    val rpcMethod = if (action.equals("state", ignoreCase = true)) "sky_youtube_state" else "sky_youtube_control"
                    val pcCmd = com.jarvis.assistant.youtube.ParsedPcYouTubeCommand(
                        rpcMethod = rpcMethod,
                        controlAction = action,
                        seconds = seconds,
                        startTimestampSec = timestampSec
                    )
                    com.jarvis.assistant.youtube.YouTubeSmartController.routePcYouTubeCommand(appContext, pcCmd)
                } else if (action.equals("state", ignoreCase = true)) {
                    com.jarvis.assistant.youtube.YouTubeSmartController.extractActiveYouTubeState(appContext).toJson()
                } else {
                    withContext(automationDispatcher) {
                        com.jarvis.assistant.youtube.YouTubeSmartController.controlActivePlayback(
                            context = appContext,
                            action = action,
                            seconds = seconds,
                            timestampSec = timestampSec
                        ).toToolJson()
                    }
                }
            }

            "view_whatsapp_status" -> {
                val contactName = args.optString("contact_name", args.optString("recipient", "")).trim()
                ScreenVisionGate.withAutomationGate("Viewing WhatsApp Status") {
                    withContext(automationDispatcher) {
                        val (ok, msg) = deviceController.openWhatsAppStatus(contactName.ifBlank { null })
                        JSONObject().put("ok", ok).put("message", msg)
                    }
                }
            }

            "view_instagram_stories" -> {
                val username = args.optString("username", args.optString("contact_name", "")).trim()
                ScreenVisionGate.withAutomationGate("Viewing Instagram Stories") {
                    withContext(automationDispatcher) {
                        val (ok, msg) = deviceController.openInstagramStories(username.ifBlank { null })
                        JSONObject().put("ok", ok).put("message", msg)
                    }
                }
            }

            "view_facebook_stories" -> {
                val name = args.optString("name", args.optString("contact_name", "")).trim()
                ScreenVisionGate.withAutomationGate("Viewing Facebook Stories") {
                    withContext(automationDispatcher) {
                        val (ok, msg) = deviceController.openFacebookStories(name.ifBlank { null })
                        JSONObject().put("ok", ok).put("message", msg)
                    }
                }
            }

            "control_story_status" -> {
                val action = args.optString("action", "next")
                val count = args.optInt("count", 1)
                val platform = args.optString("platform", "").ifBlank { null }
                ScreenVisionGate.withAutomationGate("Controlling story") {
                    withContext(automationDispatcher) {
                        val (ok, msg) = deviceController.controlStoryOrStatus(action, count, platform)
                        JSONObject().put("ok", ok).put("message", msg)
                    }
                }
            }

            "save_note" -> {
                val title = args.optString("title", "").trim()
                val content = args.optString("content", args.optString("text", "")).trim()
                val preferredApp = args.optString("app_name", "").trim()
                if (content.isEmpty()) {
                    JSONObject().put("ok", false).put("error", "Missing note content.")
                } else {
                    val (ok, msg) = ScreenVisionGate.withAutomationGate("Saving note") {
                        withContext(automationDispatcher) {
                            deviceController.saveExternalNote(title, content, preferredApp)
                        }
                    }
                    val fact = if (title.isNotBlank()) "$title: $content" else content
                    vault.upsertMemory(fact = fact, category = MemoryCategory.SAVED, importance = 3)
                    JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                    JSONObject().put("ok", ok).put("message", msg)
                }
            }

            "control_device" -> {
                val act = args.optString("action", "").trim()
                val valStr = args.optString("value", args.optString("target", ""))
                val numLevel = args.optInt("level_percent", args.optInt("level", -1))
                when (act.lowercase()) {
                    "volume", "set_volume" -> {
                        val (ok, msg) = deviceController.setVolume(
                            valStr.ifBlank { "media" },
                            if (numLevel >= 0) numLevel else valStr.toIntOrNull() ?: 60
                        )
                        JSONObject().put("ok", ok).put("message", msg)
                    }
                    "brightness", "set_brightness" -> {
                        val (ok, msg) = deviceController.setBrightness(
                            if (numLevel >= 0) numLevel else valStr.toIntOrNull() ?: 65
                        )
                        JSONObject().put("ok", ok).put("message", msg)
                    }
                    "dnd", "set_dnd" -> {
                        val enabled = if (args.has("enabled")) args.optBoolean("enabled", true)
                        else valStr.equals("true", ignoreCase = true) || valStr.equals("on", ignoreCase = true)
                        val (ok, msg) = deviceController.setDoNotDisturb(enabled)
                        JSONObject().put("ok", ok).put("message", msg)
                    }
                    "toggle_quick_tile" -> {
                        ScreenVisionGate.withAutomationGate("Toggling quick tile") {
                            withContext(automationDispatcher) {
                                val (ok, msg) = deviceController.executeSystemControl(act, valStr)
                                JSONObject().put("ok", ok).put("message", msg)
                            }
                        }
                    }
                    else -> {
                        val (ok, msg) = deviceController.executeSystemControl(act, valStr)
                        JSONObject().put("ok", ok).put("message", msg)
                    }
                }
            }

            "set_assistant_language" -> {
                val rawLang = args.optString("language", "").trim()
                if (rawLang.isEmpty()) {
                    JSONObject().put("ok", false).put("error", "Missing language.")
                } else {
                    val nextLang = AssistantLanguage.fromWire(rawLang)
                    settingsStore.update { it.copy(language = nextLang) }
                    JSONObject()
                        .put("ok", true)
                        .put("language", nextLang.wireValue)
                        .put("message", "Language switched to ${nextLang.displayLabel}.")
                }
            }

            "screen_action" -> {
                val defaultAction = if (lowerName == "android_inspect_screen") "inspect" else "inspect"
                val screenAct = args.optString("action", defaultAction).trim()
                val targetArg = args.optString("target", "")
                val textArg = args.optString("text", "")
                if (screenAct.equals("read_notifications", ignoreCase = true)) {
                    withContext(Dispatchers.IO) {
                        deviceController.readNotificationsBypassingRedaction(
                            query = targetArg.ifBlank { textArg },
                            platform = "",
                            activeOnly = true,
                            limit = 15
                        )
                    }
                } else if (VisionFrameArbitrator.isFastScrollOrReelCommand(screenAct)) {
                    // Fast hands-free Reels/Shorts/feed scroll shortcut (<300ms): bypass screenshot/LLM roundtrip
                    val res = when (screenAct.lowercase()) {
                        "scroll_up" -> sharedGestureEngine.smartScroll("up")
                        "scroll_down" -> sharedGestureEngine.smartScroll("down")
                        "swipe_left" -> sharedGestureEngine.smartScroll("left")
                        "swipe_right" -> sharedGestureEngine.smartScroll("right")
                        "next_reel" -> sharedGestureEngine.flickReelOrShort(next = true)
                        "prev_reel" -> sharedGestureEngine.flickReelOrShort(next = false)
                        else -> sharedGestureEngine.smartScroll(args.optString("direction", targetArg.ifBlank { "down" }))
                    }
                    JSONObject()
                        .put("ok", res.ok)
                        .put("method", res.method)
                        .put("changed", res.changed)
                        .put("fastPath", true)
                        .put("message", res.message)
                } else {
                    when (
                        val leased = VisionFrameArbitrator.withAutomationLease(
                            reason = "UI action: $screenAct"
                        ) {
                            withContext(automationDispatcher) {
                                deviceController.executeScreenAction(
                                    action = screenAct,
                                    target = targetArg,
                                    text = textArg,
                                    x = args.optDouble("x", -1.0),
                                    y = args.optDouble("y", -1.0),
                                    index = args.optInt("index", -1),
                                    endX = args.optDouble("end_x", args.optDouble("endX", -1.0)),
                                    endY = args.optDouble("end_y", args.optDouble("endY", -1.0))
                                )
                            }
                        }
                    ) {
                        is AutomationLeaseOutcome.Completed -> {
                            val actionResult = leased.value
                            if (screenAct.equals("inspect", ignoreCase = true)) {
                                runCatching {
                                    actionResult.put(
                                        "unifiedContext",
                                        JarvisContextEngine.getInstance(appContext)
                                            .getCompactContextJson(queryHint = targetArg.ifBlank { textArg })
                                    )
                                }
                            }
                            actionResult
                        }
                        is AutomationLeaseOutcome.Blocked -> JSONObject()
                            .put("ok", false)
                            .put("error", leased.code)
                            .put("message", leased.message)
                            .put("openAccessibilitySettings", leased.openAccessibilitySettingsRecommended)
                        AutomationLeaseOutcome.TimedOut -> JSONObject()
                            .put("ok", false)
                            .put("error", "AUTOMATION_TIMEOUT")
                            .put("message", "UI action timed out after 45 seconds.")
                        AutomationLeaseOutcome.CancelledByReplacement -> JSONObject()
                            .put("ok", false)
                            .put("error", "AUTOMATION_REPLACED")
                            .put("message", "Cancelled by a newer automation command.")
                    }
                }
            }

            "android_autonomous_goal" -> {
                val goal = args.optString("goal", "").trim()
                val appHint = args.optString("app_hint", "").trim()
                val taskEpoch = args.optLong("task_epoch", TaskEpochCoordinator.beginNewEpoch())
                val goalId = UUID.randomUUID().toString()
                val resolvedApiKey = com.jarvis.assistant.autoreply.CallerIntelligencePipeline
                    .resolveConfiguredGeminiApiKey(appContext)
                    .ifBlank { settingsStore.current.geminiApiKey }
                val goalLower = goal.lowercase(Locale.ROOT)
                val appHintLower = appHint.lowercase(Locale.ROOT)
                val optionalHints = vault.navigationGuides.value
                    .filter { g ->
                        (appHintLower.isNotBlank() && g.appName.lowercase(Locale.ROOT).contains(appHintLower)) ||
                            (g.trigger.isNotBlank() && goalLower.contains(g.trigger.lowercase(Locale.ROOT)))
                    }
                    .take(3)
                    .map { "${it.appName}: ${it.steps}" }
                val expectedPkg = if (appHint.isNotBlank()) {
                    val res = deviceController.dynamicDirectory.resolveAppOrIntentDynamic(appHint)
                    res.selectedApp?.packageName.orEmpty().ifBlank {
                        if (appHint.contains('.')) appHint else ""
                    }
                } else {
                    ""
                }
                // Check lock-screen safety before attempting app-control launch
                val keyguardLocked = runCatching {
                    val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
                    km?.isKeyguardLocked == true
                }.getOrDefault(false)
                val lockedPrompt = com.jarvis.assistant.voice.AssistTriggerActivity.resolveLockedActionMessage(
                    isKeyguardLocked = keyguardLocked,
                    isAppControlAction = true
                )
                if (lockedPrompt != null) {
                    return JSONObject()
                        .put("ok", false)
                        .put("status", "DEVICE_LOCKED")
                        .put("stepsExecuted", 0)
                        .put("message", lockedPrompt)
                }
                // Check if user already has a pending confirmation on screen
                val existingPending = persistentAutonomousAgent.currentPendingConfirmation()
                if (existingPending != null && args.optBoolean("resume_only", false)) {
                    return JSONObject()
                        .put("ok", true)
                        .put("status", "AWAITING_CONFIRMATION")
                        .put("goal_id", goalId)
                        .put("confirmation_id", existingPending.confirmationId)
                        .put("question", existingPending.prompt)
                        .put("message", existingPending.prompt)
                }

                val isClearRecents = persistentAutonomousAgent.isClearRecentsGoal(goal)
                com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateState(
                    isAgentActive = true,
                    statusLabel = if (appHint.isNotBlank()) "Opening $appHint..." else "Working..."
                )
                ActiveGoalSession.update(
                    goalId = goalId,
                    goalText = goal,
                    status = "RUNNING",
                    currentStep = if (appHint.isNotBlank()) "Opening $appHint" else "Starting",
                    stepsExecuted = 0,
                    confirmationId = "",
                    lastOutcomeMessage = ""
                )

                val allowExtended = args.optBoolean("allow_extended_steps", true)
                activeGoalJob?.cancel()
                activeGoalJob = asyncAgentScope.launch {
                    val pm = appContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                    val wakeLock = runCatching {
                        pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "jovin:agent_goal_wl")?.apply {
                            setReferenceCounted(false)
                            acquire(ASYNC_GOAL_WAKELOCK_MAX_MS)
                        }
                    }.getOrNull()
                    try {
                        if (isClearRecents) {
                            runCatching {
                                JarvisAccessibilityService.getInstance()
                                    ?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS)
                            }
                            kotlinx.coroutines.delay(500L)
                        }
                        // Root-cause fix: autonomously launch and verify target app FIRST when specified
                        if (expectedPkg.isNotBlank()) {
                            val currentFg = JarvisAccessibilityService.getInstance()?.foregroundPackageName.orEmpty()
                            if (!currentFg.equals(expectedPkg, ignoreCase = true)) {
                                val launchRes = deviceController.dynamicDirectory.launchAndVerify(
                                    expectedPackage = expectedPkg,
                                    verifyTimeoutMs = 3_000L
                                )
                                if (!launchRes.verified) {
                                    com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateState(
                                        isAgentActive = false,
                                        pendingConfirmationPrompt = null
                                    )
                                    ActiveGoalSession.update(
                                        goalId = goalId,
                                        goalText = goal,
                                        status = "FAILED",
                                        currentStep = launchRes.errorCode,
                                        lastOutcomeMessage = launchRes.message
                                    )
                                    onAsyncGoalEvent?.invoke(launchRes.errorCode, launchRes.message, null)
                                    return@launch
                                }
                            }
                        }

                        when (
                            val leased = VisionFrameArbitrator.withAutomationLease(
                                reason = "Autonomous goal: ${goal.take(40)}"
                            ) {
                                persistentAutonomousAgent.runGoal(
                                    goal = goal,
                                    appHint = appHint,
                                    apiKey = resolvedApiKey,
                                    maxSteps = AndroidAutonomousAgent.MAX_GOAL_STEPS,
                                    taskEpoch = taskEpoch,
                                    allowExtendedSteps = allowExtended,
                                    optionalGuideHints = optionalHints,
                                    expectedPackage = expectedPkg
                                )
                            }
                        ) {
                            is AutomationLeaseOutcome.Completed -> {
                                val outcome = leased.value
                                val pending = outcome.pendingConfirmation ?: persistentAutonomousAgent.currentPendingConfirmation()
                                if (pending != null) {
                                    com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateState(
                                        isAgentActive = true,
                                        statusLabel = pending.prompt,
                                        pendingConfirmationPrompt = pending.prompt
                                    )
                                    onAsyncGoalEvent?.invoke("AWAITING_CONFIRMATION", outcome.message, pending.prompt)
                                } else {
                                    com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateState(
                                        isAgentActive = false,
                                        pendingConfirmationPrompt = null
                                    )
                                    onAsyncGoalEvent?.invoke(outcome.status, outcome.message, null)
                                }
                            }
                            is AutomationLeaseOutcome.Blocked -> {
                                com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateState(
                                    isAgentActive = false,
                                    pendingConfirmationPrompt = null
                                )
                                onAsyncGoalEvent?.invoke(leased.code, leased.message, null)
                            }
                            AutomationLeaseOutcome.TimedOut -> {
                                com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateState(
                                    isAgentActive = false,
                                    pendingConfirmationPrompt = null
                                )
                                onAsyncGoalEvent?.invoke("AUTOMATION_TIMEOUT", "Kaam mein zyada time lag gaya, isliye main ruk gaya hoon.", null)
                            }
                            AutomationLeaseOutcome.CancelledByReplacement -> {
                                com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateState(
                                    isAgentActive = false,
                                    pendingConfirmationPrompt = null
                                )
                            }
                        }
                    } finally {
                        runCatching {
                            if (wakeLock != null && wakeLock.isHeld) {
                                wakeLock.release()
                            }
                        }
                    }
                }

                // Return fast structured STARTED response (<= 1.5s) so Gemini Live NEVER times out or emits tool_call_cancelled!
                JSONObject()
                    .put("ok", true)
                    .put("status", "STARTED")
                    .put("goal_id", goalId)
                    .put("taskEpoch", taskEpoch)
                    .put("message", if (appHint.isNotBlank()) "Theek hai, $appHint par yeh kaam start kar diya hai." else "Theek hai, yeh kaam start kar diya hai.")
            }

            "android_ui_act" -> {
                val reqEpoch = args.optLong("task_epoch", 0L)
                if (reqEpoch > 0L && !TaskEpochCoordinator.isCurrent(reqEpoch)) {
                    return JSONObject()
                        .put("ok", false)
                        .put("error", "ABORTED_BY_EPOCH")
                        .put("message", "Skipped stale action from an interrupted task.")
                }
                val act = args.optString("action", "scroll").trim().lowercase()
                val dir = args.optString("direction", "down").trim().lowercase()
                val targetText = args.optString("target_text", "").trim()
                val textVal = args.optString("text", "")
                val xPct = args.optDouble("x_pct", 50.0).toFloat()
                val yPct = args.optDouble("y_pct", 50.0).toFloat()
                val zoomIn = args.optBoolean("zoom_in", true)
                if (VisionFrameArbitrator.isFastScrollOrReelCommand(act)) {
                    // Fast hands-free Reels/Shorts/scroll shortcut (<300ms): no screenshot/LLM roundtrip
                    val res = withContext(automationDispatcher) {
                        when (act) {
                            "scroll", "swipe" -> sharedGestureEngine.smartScroll(dir)
                            "scroll_up" -> sharedGestureEngine.smartScroll("up")
                            "scroll_down" -> sharedGestureEngine.smartScroll("down")
                            "swipe_left" -> sharedGestureEngine.smartScroll("left")
                            "swipe_right" -> sharedGestureEngine.smartScroll("right")
                            "next_reel" -> sharedGestureEngine.flickReelOrShort(next = true)
                            "prev_reel" -> sharedGestureEngine.flickReelOrShort(next = false)
                            else -> GestureExecutionResult(false, act, "Unsupported fast scroll action.")
                        }
                    }
                    JSONObject()
                        .put("ok", res.ok)
                        .put("method", res.method)
                        .put("changed", res.changed)
                        .put("fastPath", true)
                        .put("message", res.message)
                } else {
                    when (
                        val leased = VisionFrameArbitrator.withAutomationLease(
                            reason = "UI act: $act"
                        ) {
                            withContext(automationDispatcher) {
                                when (act) {
                                    "tap" -> {
                                        val snap = UniversalScreenGrounder.captureCurrentScreen()
                                        val hit = if (targetText.isNotEmpty()) snap.findByQuery(targetText) else null
                                        if (hit != null) {
                                            sharedGestureEngine.tapNormalized(
                                                (hit.centerX.toFloat() / snap.widthPx.coerceAtLeast(1)) * 100f,
                                                (hit.centerY.toFloat() / snap.heightPx.coerceAtLeast(1)) * 100f
                                            )
                                        } else {
                                            sharedGestureEngine.tapNormalized(xPct, yPct)
                                        }
                                    }
                                    "double_tap" -> sharedGestureEngine.doubleTapNormalized(xPct, yPct)
                                    "long_press" -> sharedGestureEngine.longPressNormalized(xPct, yPct)
                                    "pinch_zoom" -> sharedGestureEngine.pinchZoom(zoomIn)
                                    "clear_and_type" -> sharedGestureEngine.smartTypeText(textVal, targetText)
                                    "back" -> sharedGestureEngine.performBack()
                                    "home" -> sharedGestureEngine.performHome()
                                    else -> GestureExecutionResult(false, act, "Unsupported action.")
                                }
                            }
                        }
                    ) {
                        is AutomationLeaseOutcome.Completed -> {
                            val res = leased.value
                            JSONObject()
                                .put("ok", res.ok)
                                .put("method", res.method)
                                .put("changed", res.changed)
                                .put("message", res.message)
                        }
                        is AutomationLeaseOutcome.Blocked -> JSONObject()
                            .put("ok", false)
                            .put("error", leased.code)
                            .put("openAccessibilitySettings", leased.openAccessibilitySettingsRecommended)
                            .put("message", leased.message)
                        AutomationLeaseOutcome.TimedOut -> JSONObject()
                            .put("ok", false)
                            .put("error", "AUTOMATION_TIMEOUT")
                            .put("message", "UI action timed out after 45 seconds.")
                        AutomationLeaseOutcome.CancelledByReplacement -> JSONObject()
                            .put("ok", false)
                            .put("error", "AUTOMATION_REPLACED")
                            .put("message", "Cancelled by a newer automation command.")
                    }
                }
            }

            "android_scroll_and_find" -> {
                val query = args.optString("query", "").trim()
                val direction = args.optString("direction", "down").trim()
                val tapOnFound = args.optBoolean("tap_on_found", false)
                val maxScrolls = args.optInt("max_scrolls", 5)
                when (
                    val leased = VisionFrameArbitrator.withAutomationLease(
                        reason = "Scroll and find: ${query.take(32)}"
                    ) {
                        withContext(automationDispatcher) {
                            sharedGestureEngine.boundedScrollAndFind(
                                query = query,
                                direction = direction,
                                tapOnFound = tapOnFound,
                                maxScrolls = maxScrolls
                            )
                        }
                    }
                ) {
                    is AutomationLeaseOutcome.Completed -> {
                        val res = leased.value
                        JSONObject()
                            .put("ok", res.ok)
                            .put("method", res.method)
                            .put("changed", res.changed)
                            .put("message", res.message)
                    }
                    is AutomationLeaseOutcome.Blocked -> JSONObject()
                        .put("ok", false)
                        .put("error", leased.code)
                        .put("message", leased.message)
                    AutomationLeaseOutcome.TimedOut -> JSONObject()
                        .put("ok", false)
                        .put("error", "AUTOMATION_TIMEOUT")
                        .put("message", com.jarvis.assistant.voice.HumanSpokenErrorFormatter.toPlainSpokenMessage("TIMEOUT", "hinglish"))
                    AutomationLeaseOutcome.CancelledByReplacement -> JSONObject()
                        .put("ok", false)
                        .put("error", "AUTOMATION_REPLACED")
                        .put("message", "Naye command ke liye pichla kaam rok diya.")
                }
            }

            "android_screen_inspect" -> {
                val snap = withContext(automationDispatcher) {
                    UniversalScreenGrounder.captureCurrentScreen()
                }
                JSONObject()
                    .put("ok", !snap.privacyBlocked)
                    .put("packageName", snap.packageName)
                    .put("elementCount", snap.elements.size)
                    .put("privacyBlocked", snap.privacyBlocked)
                    .put("tree", snap.toPromptTree())
            }

            "describe_screen" -> {
                val svc = com.jarvis.assistant.JarvisAccessibilityService.getInstance()
                if (svc == null) {
                    JSONObject()
                        .put("ok", false)
                        .put("status", "ACCESSIBILITY_OFFLINE")
                        .put("message", com.jarvis.assistant.voice.HumanSpokenErrorFormatter.toPlainSpokenMessage("ACCESSIBILITY_OFFLINE", "hinglish"))
                } else {
                    val obs = withContext(automationDispatcher) {
                        UniversalScreenGrounder.captureMultiWindowObservation(svc)
                    }
                    val desc = AndroidOodaRuntime.describeScreenForHuman(obs)
                    val blocked = obs.activeAppWindow?.isDataSensitiveStripped == true ||
                        obs.allNodes.any { it.isPassword } ||
                        AndroidOodaRuntime.orientSituation(obs).type == SituationType.SENSITIVE_OR_SECURE_SCREEN
                    JSONObject()
                        .put("ok", !blocked)
                        .put("verified", true)
                        .put("privacyBlocked", blocked)
                        .put("packageName", obs.activePackageName)
                        .put("description", desc)
                        .put("message", desc)
                }
            }

            "handoff_teleport" -> {
                val runtime = com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
                val direction = args.optString("direction", "phone_to_pc").trim().lowercase()
                val kind = args.optString("kind", "auto").trim().lowercase()
                if (direction == "pc_to_phone") {
                    val ok = runtime.requestPullFromPc(kind = kind)
                    JSONObject()
                        .put("ok", ok)
                        .put("direction", "pc_to_phone")
                        .put("kind", kind)
                        .put("message", if (ok) "PC se pull request bhej diya." else "PC tunnel connected nahi hai.")
                } else {
                    val ok = runtime.sendTeleportToPc(
                        kind = kind,
                        url = args.optString("url", ""),
                        text = args.optString("text", "")
                    )
                    JSONObject()
                        .put("ok", ok)
                        .put("direction", "phone_to_pc")
                        .put("kind", kind)
                        .put("message", if (ok) "PC pe teleport bhej diya." else "PC tunnel connected nahi hai.")
                }
            }

            "arm_pc_task_watcher" -> {
                val runtime = com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
                val mode = args.optString("mode", "download_dir").trim().lowercase()
                val target = args.optString("target", "").trim()
                val label = args.optString("label", mode).trim()
                val ok = runtime.armPcTaskWatcher(mode = mode, target = target, label = label)
                JSONObject()
                    .put("ok", ok)
                    .put("mode", mode)
                    .put("label", label)
                    .put("message", if (ok) "PC task watcher set kar diya — finish hote hi bata dunga." else "PC tunnel connected nahi hai.")
            }

            "disarm_pc_task_watcher" -> {
                val runtime = com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
                val watcherId = args.optString("watcher_id", "*").trim().ifBlank { "*" }
                val ok = runtime.disarmPcTaskWatcher(watcherId)
                JSONObject()
                    .put("ok", ok)
                    .put("watcher_id", watcherId)
                    .put("message", if (ok) "PC task watcher band kar diya." else "PC tunnel connected nahi hai.")
            }

            "run_pc_chain" -> {
                val runtime = com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
                val goal = args.optString("goal", "").trim()
                val rawSteps = args.optString("steps_json", "[]").trim()
                val stepsArr = runCatching { org.json.JSONArray(rawSteps) }.getOrDefault(org.json.JSONArray())
                val chainPayload = JSONObject()
                    .put("chainId", "mob_ch_${System.currentTimeMillis()}")
                    .put("goal", goal)
                    .put("steps", stepsArr)
                val ok = runtime.runPcChain(chainPayload)
                JSONObject()
                    .put("ok", ok)
                    .put("goal", goal)
                    .put("message", if (ok) "PC pe multi-step workflow start kar diya." else "PC tunnel connected nahi hai.")
            }

            "android_visual_spotlight" -> {
                val label = args.optString("label", "Here").trim().ifBlank { "Here" }
                val targetDevice = args.optString("target_device", "pc").trim().lowercase(Locale.ROOT)
                val hasExplicitBounds = args.has("left") && args.has("top") && args.has("right") && args.has("bottom")
                if (targetDevice != "pc") {
                    JSONObject()
                        .put("ok", false)
                        .put("target_device", targetDevice)
                        .put("label", label)
                        .put("error", "PC_ONLY_HUD")
                        .put("message", "Visual spotlight HUD is Windows PC-only; Android automation runs cleanly with zero screen overlays.")
                } else if (!hasExplicitBounds) {
                    JSONObject()
                        .put("ok", false)
                        .put("target_device", "pc")
                        .put("label", label)
                        .put("error", "MISSING_SPOTLIGHT_BOUNDS")
                        .put("message", "PC screen par highlight karne ke liye exact element location nahi mili.")
                } else {
                    val left = args.optInt("left", 0)
                    val top = args.optInt("top", 0)
                    val right = args.optInt("right", 0)
                    val bottom = args.optInt("bottom", 0)
                    val payload = com.jarvis.assistant.sky.SkyVisualSpotlightPayload(
                        spotlightId = "sp_${System.currentTimeMillis()}",
                        left = left,
                        top = top,
                        right = right,
                        bottom = bottom,
                        label = label,
                        arrowDir = "down",
                        ttlMs = 6_000L
                    )
                    val env = payload.toJson()
                        .put("type", "rpc_request")
                        .put("method", "sky_visual_spotlight")
                    val ok = com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel.getInstance(appContext).sendPushEnvelope(env)
                    JSONObject()
                        .put("ok", ok)
                        .put("target_device", "pc")
                        .put("label", label)
                        .put("message", if (ok) "PC screen pe '$label' highlight kar diya." else "PC offline hai — spotlight bhejne ke liye PC connect kijiye.")
                }
            }

            "execute_macro_plan" -> {
                val cmd = args.optString("command", args.optString("goal", "")).trim()
                val summary = args.optString("summary", "").trim()
                val prestructured = args.optJSONArray("steps")
                MacroAgentOrchestrator.getInstance(appContext).startCommand(
                    command = cmd,
                    prestructuredSteps = prestructured,
                    summary = summary
                )
            }

            "control_macro_execution" -> {
                val orchestrator = MacroAgentOrchestrator.getInstance(appContext)
                val inferred = when (lowerName) {
                    "stop_macro", "cancel_macro" -> "cancel"
                    "pause_macro" -> "pause"
                    "resume_macro" -> "resume"
                    else -> args.optString("action", "cancel").trim().lowercase()
                }
                val editedPayload = args.optString("edited_payload", args.optString("payload", "")).trim()
                when (inferred) {
                    "cancel", "stop", "abort", "cancel_all" -> {
                        val pendingAgent = persistentAutonomousAgent.currentPendingConfirmation()
                        val agentCancelled = if (pendingAgent != null) {
                            persistentAutonomousAgent.resolvePendingConfirmation(approved = false).ok
                        } else {
                            false
                        }
                        val cancelled = orchestrator.cancelActiveMacro("Cancelled by assistant tool") || agentCancelled
                        JSONObject()
                            .put("ok", true)
                            .put("cancelled", cancelled)
                            .put("message", if (cancelled) "Theek hai, turant rok diya." else "Abhi koi kaam nahi chal raha tha.")
                    }

                    "pause" -> {
                        orchestrator.pause()
                        JSONObject().put("ok", true).put("message", "Theek hai, pause kar diya.")
                    }

                    "resume", "continue" -> {
                        orchestrator.resume()
                        JSONObject().put("ok", true).put("message", "Aage badh raha hoon.")
                    }

                    "confirm", "approve" -> {
                        val pendingAgent = persistentAutonomousAgent.currentPendingConfirmation()
                        if (pendingAgent != null) {
                            val res = persistentAutonomousAgent.resolvePendingConfirmation(approved = true)
                            JSONObject()
                                .put("ok", res.ok)
                                .put("status", res.status)
                                .put("message", res.message)
                        } else {
                            val submitted = orchestrator.submitConfirmation(
                                decision = MacroConfirmationDecision.CONFIRM,
                                editedPayload = editedPayload.takeIf { it.isNotEmpty() }
                            )
                            JSONObject()
                                .put("ok", submitted)
                                .put("message", if (submitted) "Confirm ho gaya, aage kar raha hoon." else "Abhi kuch confirm karne ke liye nahi tha.")
                        }
                    }

                    "skip" -> {
                        val submitted = orchestrator.submitConfirmation(MacroConfirmationDecision.SKIP)
                        JSONObject()
                            .put("ok", submitted)
                            .put("message", if (submitted) "Is step ko skip kar diya." else "Abhi kuch skip karne ke liye nahi tha.")
                    }

                    else -> JSONObject().put("ok", false).put("error", "Unknown control_macro_execution action: $inferred")
                }
            }

            "get_device_live_context" -> {
                withContext(Dispatchers.IO) {
                    deviceController.getDeviceLiveContextJson()
                }
            }

            "resolve_contact_dynamic" -> {
                val query = args.optString("query", args.optString("name", "")).trim()
                withContext(Dispatchers.IO) {
                    deviceController.resolveContactDynamicJson(query, vault.contactAliases.value)
                }
            }

            "resolve_app_or_intent_dynamic" -> {
                val query = args.optString("query", args.optString("app_name", args.optString("goal", ""))).trim()
                withContext(Dispatchers.IO) {
                    deviceController.resolveAppOrIntentDynamicJson(query)
                }
            }

            "get_device_status" -> {
                val base = deviceController.getDeviceStatusJson()
                runCatching {
                    val unified = JarvisContextEngine.getInstance(appContext).getCompactContextJson()
                    base.put("unifiedContext", unified)
                    base.put("userPresenceState", unified.optString("userPresenceState", ""))
                    base.put("activeAppName", unified.optString("activeAppName", ""))
                    base.put("liveContext", deviceController.getDeviceLiveContextJson())
                }
                base
            }

            "get_jarvis_self_status" -> {
                val statusJson = JarvisSelfAwareness.buildStatusJson(
                    appContext = appContext,
                    settingsStore = settingsStore,
                    vault = vault,
                    deviceController = deviceController
                )
                val timelineArr = JSONArray()
                runCatching {
                    val page = com.jarvis.assistant.memory.UnifiedTimelineRepository
                        .getInstance(appContext)
                        .loadPage(limit = 10)
                    page.items.forEach { ev ->
                        timelineArr.put(
                            JSONObject()
                                .put("surface", ev.surface)
                                .put("role", ev.role)
                                .put("content", ev.content.take(240))
                                .put("timestamp_ms", ev.createdAtMs)
                        )
                    }
                }
                statusJson.put("recent_unified_timeline", timelineArr)
                statusJson.put("unified_timeline_count", timelineArr.length())
                statusJson
            }

            "manage_reminder" -> handleReminderTool(args, lowerName)

            "manage_memory" -> handleMemoryTool(args)

            "set_user_name" -> {
                val rawName = args.optString("name", args.optString("user_name", "")).trim()
                if (rawName.isEmpty()) {
                    return JSONObject().put("ok", false).put("error", "Missing user name.")
                }
                val rawHon = args.optString("honorific", "").trim()
                val updatedHon = when {
                    rawHon.isEmpty() -> null
                    rawHon.equals("none", ignoreCase = true) -> ""
                    else -> rawHon
                }
                val cfgRepo = com.jarvis.assistant.autoreply.UserConfigRepository.getInstance(appContext)
                cfgRepo.updateIdentity(
                    userName = rawName,
                    userHonorific = updatedHon,
                    assistantName = null
                )
                val updated = cfgRepo.currentConfig
                vault.upsertMemory(
                    fact = "User's name is $rawName",
                    category = MemoryCategory.USER_PROFILE,
                    importance = 5
                )
                JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                JSONObject()
                    .put("ok", true)
                    .put("userName", updated.userName)
                    .put("addressedAs", updated.formattedUserTitle)
                    .put("message", "Saved user name: ${updated.formattedUserTitle}")
            }

            "save_memory" -> {
                val content = args.optString("content", args.optString("fact", "")).trim()
                if (content.isEmpty()) return JSONObject().put("ok", false).put("error", "Missing content.")
                val cat = MemoryCategory.fromWire(args.optString("category", "facts"))
                val imp = args.optInt("importance", 3).coerceIn(1, 5)
                vault.upsertMemory(fact = content, category = cat, importance = imp)
                JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                JSONObject().put("ok", true).put("message", "Remembered: $content")
            }

            "recall_memory" -> {
                val query = args.optString("query", "").trim()
                val hits = MemoryRecallEngine.recallTopK(vault.memories.value, query, 12)
                val arr = JSONArray()
                hits.forEach { m ->
                    arr.put(
                        JSONObject()
                            .put("category", m.category.wireValue)
                            .put("content", m.fact)
                            .put("importance", m.importance)
                    )
                }
                JSONObject()
                    .put("ok", true)
                    .put("memories", arr)
                    .put("message", if (hits.isNotEmpty()) "Recalled ${hits.size} relevant memories." else "No matching memories found.")
            }

            "delete_memory" -> {
                val query = args.optString("query", args.optString("fact", "")).trim()
                val deleted = vault.deleteMemoryByQuery(query)
                if (deleted > 0) {
                    JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                }
                JSONObject().put("ok", deleted > 0).put("message", "Removed $deleted matching memories.")
            }

            "save_navigation_guide" -> {
                val appName = args.optString("app_name", args.optString("app", "")).trim()
                val trigger = args.optString("trigger", args.optString("task_title", "")).trim()
                val rawSteps = args.opt("steps")
                val stepsStr = when (rawSteps) {
                    is JSONArray -> (0 until rawSteps.length())
                        .mapNotNull { idx -> rawSteps.optString(idx, "").trim().takeIf { it.isNotEmpty() } }
                        .joinToString(" -> ")
                    else -> args.optString("steps", "").trim()
                }
                if (appName.isEmpty() || stepsStr.isEmpty()) {
                    JSONObject().put("ok", false).put("error", "Provide both app_name and steps.")
                } else {
                    val saved = vault.upsertNavigationGuide(
                        appName = appName,
                        trigger = trigger.ifBlank { "default flow" },
                        steps = stepsStr
                    )
                    JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                    JSONObject()
                        .put("ok", true)
                        .put("id", saved.id)
                        .put("message", "Saved navigation guide for ${saved.appName} (${saved.trigger}).")
                }
            }

            "get_navigation_guides" -> {
                val filterApp = args.optString("app_name", args.optString("app", "")).trim().lowercase()
                val list = vault.navigationGuides.value.let { all ->
                    if (filterApp.isEmpty()) all
                    else all.filter {
                        it.appName.lowercase().contains(filterApp) || it.trigger.lowercase().contains(filterApp)
                    }
                }
                val arr = JSONArray()
                list.take(20).forEach { g ->
                    arr.put(
                        JSONObject()
                            .put("id", g.id)
                            .put("app_name", g.appName)
                            .put("trigger", g.trigger)
                            .put("steps", g.steps)
                    )
                }
                JSONObject()
                    .put("ok", true)
                    .put("guides", arr)
                    .put("message", "Found ${arr.length()} navigation guide(s).")
            }

            "get_autoreply_activity_report" -> {
                val scope = args.optString("scope", "recent").trim()
                val filter = args.optString("contact_or_app_filter", args.optString("filter", "")).trim()
                withContext(Dispatchers.IO) {
                    AutoReplyBriefingCoordinator.executeActivityReportTool(
                        context = appContext,
                        scope = scope,
                        contactOrAppFilter = filter
                    )
                }
            }

            "mark_autoreply_briefed" -> {
                val scope = args.optString("scope", "all_unbriefed").trim()
                val batchIds = getLatestBriefingBatchIds()
                val res = withContext(Dispatchers.IO) {
                    AutoReplyBriefingCoordinator.executeMarkBriefedTool(
                        context = appContext,
                        scope = scope,
                        latestBatchIds = batchIds
                    )
                }
                onBriefingMarked()
                res
            }

            "forget_recent_live_memory" -> {
                val query = args.optString("query", "").trim()
                val turnCount = args.optInt("last_turn_count", 2).coerceIn(1, 6)
                onForgetRecentLiveMemory?.invoke(query, turnCount) ?: run {
                    val todayKey = JarvisVaultDatabase.formatDayKey()
                    val removed = vault.softDeleteRecentHubTurnsAndMarkDirty(todayKey, turnCount, query)
                    val deactivated = if (query.isNotBlank()) vault.deactivateLongTermFactByQuery(query) else 0
                    JSONObject()
                        .put("ok", true)
                        .put("removed_turns", removed)
                        .put("deactivated_facts", deactivated)
                        .put("message", "Erased $removed recent turn(s) and $deactivated matching fact(s) from today's memory.")
                }
            }

            "pc_automation_goal" -> {
                val goal = args.optString("goal", args.optString("command", "")).trim()
                val capCode = args.optString("capability", "").trim().ifBlank { null }
                val screenCtx = args.optString("screen_context", "").trim()
                val argMap = linkedMapOf<String, String>()
                val keys = args.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k !in setOf("goal", "command", "capability", "screen_context")) {
                        argMap[k] = args.optString(k, "")
                    }
                }
                val outcome = PcAutomationOrchestrator.executeGoal(
                    context = appContext,
                    goalText = goal.ifBlank { capCode.orEmpty() },
                    explicitCapabilityIdOrCode = capCode,
                    explicitArguments = argMap,
                    observedScreenContext = screenCtx,
                    transport = ZeroTouchPcTunnel.getInstance(appContext)
                )
                outcome.toToolResponseJson()
            }

            "pc_confirm_tier_b" -> {
                val utterance = args.optString("utterance", "yes").trim()
                val outcome = PcAutomationOrchestrator.confirmPendingTierBByVoice(
                    context = appContext,
                    utterance = utterance,
                    transport = ZeroTouchPcTunnel.getInstance(appContext)
                )
                outcome?.toToolResponseJson()
                    ?: JSONObject()
                        .put("ok", false)
                        .put("error", "No active unexpired Tier-B PC confirmation token.")
            }

            "pc_kill_switch" -> {
                val engage = args.optBoolean("engage", true)
                if (engage) {
                    PcAutomationOrchestrator.engageKillSwitch(
                        context = appContext,
                        sendRemoteKill = true,
                        reason = "REMOTE_PHONE_KILL",
                        transport = ZeroTouchPcTunnel.getInstance(appContext)
                    )
                    JSONObject().put("ok", true).put("message", "PC Automation Emergency Kill-Switch engaged over E2EE tunnel.")
                } else {
                    PcAutomationOrchestrator.releaseKillSwitch(appContext)
                    JSONObject().put("ok", true).put("message", "PC Automation Kill-Switch released.")
                }
            }

            "pc_job_status", "job_status" -> {
                val jobId = args.optString("job_id", args.optString("jobId", "")).trim()
                val rt = com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
                if (jobId.isEmpty()) {
                    JSONObject().put("ok", false).put("errorCode", "MISSING_JOB_ID").put("message", "Job ID nahi mila.")
                } else {
                    val sent = rt.requestPcJobStatus(jobId)
                    JSONObject()
                        .put("ok", sent)
                        .put("jobId", jobId)
                        .apply {
                            rt.state.value.lastPcJobEvent?.takeIf { it.jobId == jobId }?.let { ev ->
                                put("lastKnownStatus", ev.status)
                                put("lastKnownSummary", ev.summary)
                            }
                        }
                        .put("message", if (sent) "PC se job '$jobId' ka status manga hai." else "PC tunnel abhi offline hai.")
                }
            }

            "pc_job_list", "job_list" -> {
                val status = args.optString("status", "").trim()
                val rt = com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
                val sent = rt.requestPcJobList(status)
                JSONObject()
                    .put("ok", sent)
                    .put("message", if (sent) "PC se jobs ki list mangi hai." else "PC tunnel abhi offline hai.")
            }

            "pc_job_approve", "job_approve" -> {
                val jobId = args.optString("job_id", args.optString("jobId", "")).trim()
                val approvalId = args.optString("approval_id", args.optString("approvalId", "")).trim()
                val decision = args.optString("decision", "APPROVED").trim().uppercase(Locale.ROOT)
                val rt = com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
                val sent = jobId.isNotEmpty() && rt.requestPcJobApprove(jobId, approvalId, decision)
                JSONObject()
                    .put("ok", sent)
                    .put("jobId", jobId)
                    .put("decision", decision)
                    .put("message", if (sent) "PC job '$jobId' ke liye $decision bhej diya." else "PC tunnel offline hai ya job ID missing hai.")
            }

            "pc_job_resume", "job_resume" -> {
                val jobId = args.optString("job_id", args.optString("jobId", "")).trim()
                val rt = com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
                val sent = jobId.isNotEmpty() && rt.requestPcJobResume(jobId)
                JSONObject()
                    .put("ok", sent)
                    .put("jobId", jobId)
                    .put("message", if (sent) "PC job '$jobId' resume bhej diya." else "PC tunnel offline hai ya job ID missing hai.")
            }

            "pc_job_cancel", "job_cancel" -> {
                val jobId = args.optString("job_id", args.optString("jobId", "")).trim()
                val reason = args.optString("reason", "USER_CANCEL").trim()
                val rt = com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appContext)
                val sent = jobId.isNotEmpty() && rt.requestPcJobCancel(jobId, reason)
                JSONObject()
                    .put("ok", sent)
                    .put("jobId", jobId)
                    .put("message", if (sent) "PC job '$jobId' cancel karne bhej diya." else "PC tunnel offline hai ya job ID missing hai.")
            }

            "pc_companion_execute" -> {
                val pcTool = args.optString("tool_name", "").trim()
                val rawArgs = args.optString("arguments_json", "{}")
                val parsedArgs = try {
                    JSONObject(rawArgs.ifBlank { "{}" })
                } catch (_: Exception) {
                    JSONObject()
                }
                val argMap = linkedMapOf<String, String>()
                val keys = parsedArgs.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    argMap[k] = parsedArgs.optString(k, "")
                }
                val matched = PcCapabilityRegistry.findByCodeName(pcTool)
                    ?: PcCapabilityRegistry.findById(pcTool)
                PcAutomationOrchestrator.executeGoal(
                    context = appContext,
                    goalText = matched?.title ?: pcTool,
                    explicitCapabilityIdOrCode = matched?.id ?: pcTool.ifBlank { null },
                    explicitArguments = argMap,
                    transport = ZeroTouchPcTunnel.getInstance(appContext)
                ).toToolResponseJson()
            }

            else -> JSONObject().put("ok", false).put("error", "Unknown tool: $cleanName")
        }
    }

    private fun resolvePhoneOrRaw(recipient: String): String {
        val digits = recipient.filter { it.isDigit() || it == '+' }
        if (digits.count { it.isDigit() } >= 7) return digits
        val match = ContactResolver.resolve(recipient, vault.contacts.value, vault.contactAliases.value)
            .firstOrNull()
        return match?.contact?.phone.orEmpty()
    }

    private fun handleReminderTool(args: JSONObject, rawToolLower: String = "manage_reminder"): JSONObject {
        val inferredAction = when (rawToolLower) {
            "create_reminder" -> "create"
            "list_reminders" -> "list"
            "update_reminder" -> "update"
            "complete_or_delete_reminder" -> if (args.optBoolean("delete", false)) "delete" else "complete"
            else -> "list"
        }
        val zone = java.time.ZoneId.systemDefault()
        return when (args.optString("action", inferredAction).lowercase()) {
            "create", "add" -> {
                val title = args.optString("title", "").trim()
                if (title.isEmpty()) return JSONObject().put("ok", false).put("error", "Missing reminder title.")
                val nowMs = System.currentTimeMillis()
                val mins = args.optInt("minutes_from_now", 0)
                val parsedDate = com.jarvis.assistant.reminders.ReminderRecurrenceEngine
                    .parseLocalDateOrNull(args.optString("local_date", ""))
                val parsedTime = com.jarvis.assistant.reminders.ReminderRecurrenceEngine
                    .parseLocalTimeOrNull(args.optString("local_time", ""))
                val repeatMode = com.jarvis.assistant.data.ReminderRepeatMode
                    .fromWire(args.optString("repeat_mode", "one_time"))
                val weekdayMask = parseWeekdaysMaskArg(args.optString("weekdays", ""))
                val priority = com.jarvis.assistant.data.ReminderPriority
                    .fromWire(args.optString("priority", "normal"))
                val spokenMode = com.jarvis.assistant.data.ReminderSpokenMode
                    .fromWire(args.optString("spoken_mode", "smart_quiet"))
                val leadAlertMinutes = args.optInt("lead_alert_minutes", 0).let {
                    if (it in setOf(0, 5, 15)) it else 0
                }

                val targetZdt = when {
                    parsedDate != null && parsedTime != null ->
                        java.time.ZonedDateTime.of(parsedDate, parsedTime, zone)
                    parsedTime != null -> {
                        val today = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
                        val candidate = java.time.ZonedDateTime.of(today, parsedTime, zone)
                        if (candidate.toInstant().toEpochMilli() <= nowMs) candidate.plusDays(1) else candidate
                    }
                    mins > 0 -> java.time.Instant.ofEpochMilli(nowMs + mins * 60_000L).atZone(zone)
                    else -> null
                }

                val occurrence = targetZdt?.let { zdt ->
                    com.jarvis.assistant.reminders.ReminderRecurrenceEngine.computeInitialOccurrence(
                        localDate = zdt.toLocalDate(),
                        localTime = zdt.toLocalTime().withSecond(0).withNano(0),
                        zoneId = zone,
                        repeatMode = repeatMode,
                        weekdayMask = weekdayMask,
                        nowMs = nowMs
                    )
                }

                val item = vault.upsertReminder(
                    ReminderItem(
                        id = "rem_${UUID.randomUUID().toString().take(8)}",
                        title = title,
                        dueAtMs = occurrence?.triggerEpochMs,
                        notes = args.optString("notes", ""),
                        localDate = occurrence?.localDateIso.orEmpty(),
                        localTime = occurrence?.localTime24.orEmpty(),
                        zoneId = occurrence?.zoneId ?: zone.id,
                        repeatMode = repeatMode,
                        weekdayMask = if (repeatMode == com.jarvis.assistant.data.ReminderRepeatMode.WEEKLY_CUSTOM) weekdayMask else 0,
                        priority = priority,
                        spokenMode = spokenMode,
                        leadAlertMinutes = leadAlertMinutes
                    )
                )
                com.jarvis.assistant.reminders.ReminderAlarmScheduler.scheduleReminder(appContext, item)
                com.jarvis.assistant.reminders.ReminderVoiceCacheManager.preSynthesizeOrEnqueueBackfill(appContext, item)
                JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                JSONObject()
                    .put("ok", true)
                    .put("id", item.id)
                    .put("dueAtMs", item.dueAtMs ?: JSONObject.NULL)
                    .put("spokenMode", item.spokenMode.wireValue)
                    .put("message", "Reminder scheduled: ${item.title}")
            }

            "update" -> {
                val title = args.optString("title", "").trim()
                val match = vault.reminders.value.firstOrNull {
                    it.id == args.optString("id") || (title.isNotEmpty() && it.title.lowercase().contains(title.lowercase()))
                }
                if (match != null) {
                    val mins = args.optInt("minutes_from_now", -1)
                    val nextDue = if (mins > 0) System.currentTimeMillis() + mins * 60_000L else match.dueAtMs
                    val zdt = nextDue?.let { java.time.Instant.ofEpochMilli(it).atZone(zone) }
                    val updated = vault.upsertReminder(
                        match.copy(
                            title = args.optString("new_title", "").ifBlank { title.ifBlank { match.title } },
                            notes = args.optString("notes", match.notes),
                            dueAtMs = nextDue,
                            localDate = zdt?.let { com.jarvis.assistant.reminders.ReminderRecurrenceEngine.formatLocalDateIso(it.toLocalDate()) } ?: match.localDate,
                            localTime = zdt?.let { com.jarvis.assistant.reminders.ReminderRecurrenceEngine.formatLocalTime24(it.toLocalTime()) } ?: match.localTime,
                            zoneId = zone.id,
                            isMissed = false,
                            lastTriggeredEpochMs = 0L
                        )
                    )
                    com.jarvis.assistant.reminders.ReminderAlarmScheduler.scheduleReminder(appContext, updated)
                    com.jarvis.assistant.reminders.ReminderVoiceCacheManager.preSynthesizeOrEnqueueBackfill(appContext, updated)
                    JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                    JSONObject().put("ok", true).put("id", updated.id).put("message", "Updated reminder '${updated.title}'.")
                } else {
                    JSONObject().put("ok", false).put("error", "No matching reminder found to update.")
                }
            }

            "complete" -> {
                val title = args.optString("title", "").trim().lowercase()
                val match = vault.reminders.value.firstOrNull {
                    !it.completed && it.title.lowercase().contains(title)
                }
                if (match != null) {
                    vault.toggleReminderCompleted(match.id)
                    com.jarvis.assistant.reminders.ReminderAlarmScheduler.cancelReminder(appContext, match.id)
                    com.jarvis.assistant.reminders.ReminderNotificationHelper.cancelReminderNotification(appContext, match.id)
                    com.jarvis.assistant.reminders.ReminderVoiceCacheManager.deleteCacheForReminder(appContext, match.id)
                    JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                    JSONObject().put("ok", true).put("message", "Marked '${match.title}' complete.")
                } else {
                    JSONObject().put("ok", false).put("error", "No pending reminder matched '$title'.")
                }
            }

            "delete" -> {
                val title = args.optString("title", "").trim().lowercase()
                val match = vault.reminders.value.firstOrNull { it.title.lowercase().contains(title) }
                if (match != null) {
                    vault.deleteReminder(match.id)
                    com.jarvis.assistant.reminders.ReminderAlarmScheduler.cancelReminder(appContext, match.id)
                    com.jarvis.assistant.reminders.ReminderNotificationHelper.cancelReminderNotification(appContext, match.id)
                    com.jarvis.assistant.reminders.ReminderVoiceCacheManager.deleteCacheForReminder(appContext, match.id)
                    JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                    JSONObject().put("ok", true).put("message", "Deleted reminder '${match.title}'.")
                } else {
                    JSONObject().put("ok", false).put("error", "No reminder matched '$title'.")
                }
            }

            else -> {
                val arr = JSONArray()
                vault.reminders.value.take(20).forEach { r ->
                    arr.put(
                        JSONObject()
                            .put("id", r.id)
                            .put("title", r.title)
                            .put("completed", r.completed)
                            .put("dueAtMs", r.dueAtMs ?: JSONObject.NULL)
                            .put("repeatMode", r.repeatMode.wireValue)
                            .put("priority", r.priority.wireValue)
                            .put("spokenMode", r.spokenMode.wireValue)
                    )
                }
                JSONObject()
                    .put("ok", true)
                    .put("reminders", arr)
                    .put("message", "Found ${vault.reminders.value.count { !it.completed }} pending reminders.")
            }
        }
    }

    private fun parseWeekdaysMaskArg(raw: String): Int {
        val clean = raw.trim().lowercase()
        if (clean.isEmpty()) return 0
        if (clean == "weekdays") return com.jarvis.assistant.reminders.ReminderRecurrenceEngine.WEEKDAYS_MASK
        if (clean == "weekends") return com.jarvis.assistant.reminders.ReminderRecurrenceEngine.WEEKENDS_MASK
        var mask = 0
        clean.split(',', ' ', ';').map { it.trim() }.forEach { tok ->
            val day = when {
                tok.startsWith("mon") -> java.time.DayOfWeek.MONDAY
                tok.startsWith("tue") -> java.time.DayOfWeek.TUESDAY
                tok.startsWith("wed") -> java.time.DayOfWeek.WEDNESDAY
                tok.startsWith("thu") -> java.time.DayOfWeek.THURSDAY
                tok.startsWith("fri") -> java.time.DayOfWeek.FRIDAY
                tok.startsWith("sat") -> java.time.DayOfWeek.SATURDAY
                tok.startsWith("sun") -> java.time.DayOfWeek.SUNDAY
                else -> null
            }
            if (day != null) {
                mask = mask or com.jarvis.assistant.reminders.ReminderRecurrenceEngine.dayOfWeekToBit(day)
            }
        }
        return mask
    }

    private fun handleMemoryTool(args: JSONObject): JSONObject {
        return when (args.optString("action", "list").lowercase()) {
            "save", "remember" -> {
                val fact = args.optString("fact", args.optString("content", "")).trim()
                if (fact.isEmpty()) return JSONObject().put("ok", false).put("error", "Missing fact.")
                if (com.jarvis.assistant.hyperawareness.UnifiedMemoryRepository.containsBlockedPrivateSecret(fact) ||
                    com.jarvis.assistant.hyperawareness.Turn1UserMemoryExtractor.scrubSensitiveContent(fact) == null
                ) {
                    return JSONObject()
                        .put("ok", false)
                        .put("blockedByPrivacy", true)
                        .put("error", "SECRET_BLOCKED")
                        .put("message", "Security ke liye OTP, PIN, password, ya API key memory mein save nahi karta.")
                }
                val cat = MemoryCategory.fromWire(args.optString("category", "facts"))
                val imp = args.optInt("importance", 3).coerceIn(1, 5)
                vault.upsertMemory(fact = fact, category = cat, importance = imp)
                JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                JSONObject().put("ok", true).put("message", "Remembered: $fact")
            }

            "recall", "search" -> {
                val query = args.optString("fact", args.optString("query", "")).trim()
                val hits = MemoryRecallEngine.recallTopK(vault.memories.value, query, 12)
                val arr = JSONArray()
                hits.forEach { m ->
                    arr.put(
                        JSONObject()
                            .put("category", m.category.wireValue)
                            .put("content", m.fact)
                            .put("importance", m.importance)
                    )
                }
                JSONObject()
                    .put("ok", true)
                    .put("memories", arr)
                    .put("message", "Recalled ${hits.size} memories.")
            }

            "update" -> {
                val matchQuery = args.optString("match_query", "").trim().lowercase()
                val newFact = args.optString("fact", args.optString("content", "")).trim()
                if (newFact.isEmpty()) return JSONObject().put("ok", false).put("error", "Missing updated fact.")
                if (com.jarvis.assistant.hyperawareness.UnifiedMemoryRepository.containsBlockedPrivateSecret(newFact) ||
                    com.jarvis.assistant.hyperawareness.Turn1UserMemoryExtractor.scrubSensitiveContent(newFact) == null
                ) {
                    return JSONObject()
                        .put("ok", false)
                        .put("blockedByPrivacy", true)
                        .put("error", "SECRET_BLOCKED")
                        .put("message", "Security ke liye OTP, PIN, password, ya API key memory mein save nahi karta.")
                }
                val existing = if (matchQuery.isNotEmpty()) {
                    vault.memories.value.firstOrNull { it.fact.lowercase().contains(matchQuery) }
                } else null
                val cat = if (args.has("category")) {
                    MemoryCategory.fromWire(args.optString("category"))
                } else {
                    existing?.category ?: MemoryCategory.FACTS
                }
                val imp = args.optInt("importance", existing?.importance ?: 3).coerceIn(1, 5)
                vault.upsertMemory(fact = newFact, category = cat, id = existing?.id, importance = imp)
                JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                JSONObject().put("ok", true).put("message", "Updated memory: $newFact")
            }

            "delete", "forget" -> {
                val query = args.optString("fact", args.optString("query", "")).trim()
                val deleted = vault.deleteMemoryByQuery(query)
                if (deleted > 0) {
                    JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                }
                JSONObject().put("ok", deleted > 0).put("message", "Removed $deleted matching memories.")
            }

            "save_nickname" -> {
                val alias = args.optString("alias", "").trim()
                val targetName = args.optString("target_name", "").trim()
                val phone = args.optString("phone", "").trim()
                if (alias.isEmpty() || targetName.isEmpty()) {
                    return JSONObject().put("ok", false).put("error", "Provide both alias and target_name.")
                }
                vault.upsertAlias(alias = alias, targetName = targetName, phone = phone)
                JarvisAutoBackupWorker.triggerDebouncedEditBackup(appContext, settingsStore, vault)
                JSONObject().put("ok", true).put("message", "Saved nickname '$alias' -> '$targetName'.")
            }

            else -> {
                val arr = JSONArray()
                vault.memories.value.take(25).forEach { m ->
                    arr.put(
                        JSONObject()
                            .put("category", m.category.wireValue)
                            .put("content", m.fact)
                            .put("importance", m.importance)
                    )
                }
                JSONObject()
                    .put("ok", true)
                    .put("memories", arr)
                    .put("message", "Loaded ${vault.memories.value.size} memories.")
            }
        }
    }

    /** Routes mid-task incoming live user speech directly to AndroidAutonomousAgent steering mailbox. */
    fun handleLiveSteeringUtterance(utterance: String): SteeringUtteranceResult =
        persistentAutonomousAgent.handleLiveSteeringUtterance(utterance)

    fun hasPendingAgentConfirmation(): Boolean =
        persistentAutonomousAgent.currentPendingConfirmation() != null

    /** Immediately resolves any pending Tier-C agent confirmation via live multilingual speech. */
    suspend fun resolvePendingAgentConfirmationByVoice(utterance: String): AutonomousAgentOutcome? {
        if (persistentAutonomousAgent.currentPendingConfirmation() == null) return null
        return withContext(automationDispatcher) {
            val outcome = persistentAutonomousAgent.resolvePendingConfirmationByVoice(utterance)
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.CONFIRMATION,
                severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                event = "TIER_C_RESOLVED",
                message = "TierC resolved by voice -> status=${outcome?.status ?: "null"}"
            )
            outcome
        }
    }

    /** Resolves any pending Tier-C agent confirmation tapped from the system-wide top micro-pill. */
    suspend fun resolvePendingAgentConfirmation(approved: Boolean): AutonomousAgentOutcome? {
        if (persistentAutonomousAgent.currentPendingConfirmation() == null) return null
        return withContext(automationDispatcher) {
            val outcome = persistentAutonomousAgent.resolvePendingConfirmation(approved = approved)
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.CONFIRMATION,
                severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                event = "TIER_C_RESOLVED",
                message = "TierC resolved by tap (approved=$approved) -> status=${outcome?.status ?: "null"}"
            )
            outcome
        }
    }

    /** Safe navigation undo ("Wapas jao" / "Go back") backed by the 10-step breadcrumb stack. */
    suspend fun performSafeBackUndo(): AutonomousAgentOutcome = withContext(automationDispatcher) {
        persistentAutonomousAgent.performSafeBackUndo()
    }

    /** Plain-human 2-3 sentence summary of the current live screen for Eye-Free / elderly users. */
    suspend fun explainCurrentScreenSimply(): String = withContext(automationDispatcher) {
        persistentAutonomousAgent.explainCurrentScreenSimply()
    }

    fun clearLearnedAppHints(): Int =
        com.jarvis.assistant.memory.ProceduralMemoryStore.getInstance(appContext).clearAll()

    fun learnedAppHintCount(): Int =
        com.jarvis.assistant.memory.ProceduralMemoryStore.getInstance(appContext).count()
}
