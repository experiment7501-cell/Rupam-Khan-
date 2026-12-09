package com.jarvis.assistant.automation

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.jarvis.assistant.autopilot.JarvisNotificationListenerService
import com.jarvis.assistant.autopilot.NotificationListenerHealth
import com.jarvis.assistant.bridge.JarvisPhoneBridgeClient
import com.jarvis.assistant.companion.PcCompanionClient
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.vision.ScreenVisionGate
import com.jarvis.assistant.voice.AssistantAudioFocusController
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Generates live self-awareness diagnostics for JARVIS:
 * - Current settings & language/voice/ducking/haptic configuration
 * - Runtime permission health (GRANTED vs MISSING)
 * - Notification Listener binder + screen-share redaction bypass readiness
 * - ScreenVisionGate pause lock telemetry & connected companion bridges
 * - Actionable fix tips for any missing permission or common issue
 *
 * Privacy-safe: exposes NO personal identity strings (names come strictly from Memories).
 */
object JarvisSelfAwareness {

    fun buildPromptSnapshot(
        appContext: Context,
        settingsStore: JarvisSettingsStore,
        vault: JarvisVaultDatabase,
        deviceController: NativeDeviceController,
        pcCompanionClient: PcCompanionClient,
        isLiveActive: Boolean = false,
        cameraVisionActive: Boolean = false,
        screenVisionActive: Boolean = false
    ): String {
        val s = settingsStore.current
        val perms = deviceController.inspectPermissionsHealth()
        val notifHealth = JarvisNotificationListenerService.getHealthSnapshot(appContext)
        val gateState = ScreenVisionGate.state.value
        val phoneBridge = runCatching { JarvisPhoneBridgeClient.getInstance(appContext) }.getOrNull()
        val pcStatus = pcCompanionClient.status.value
        val online = isInternetValidated(appContext)
        val phoneCompanionInstalled = phoneBridge?.isCompanionAppInstalled() == true
        val phoneCompanionBound = phoneBridge?.isConnected() == true

        val pendingReminders = vault.reminders.value.count { !it.completed }
        val memCount = vault.memories.value.size
        val guideCount = vault.navigationGuides.value.size
        val contactCount = vault.contacts.value.size
        val chatCount = vault.historyMessages.value.size
        val duckingNow = AssistantAudioFocusController.getInstance(appContext).isDuckingActive()

        val notifLabel = when {
            !notifHealth.permissionGranted -> "MISSING"
            notifHealth.listenerConnected -> "GRANTED (BOUND, ${notifHealth.activeCount} active)"
            else -> "GRANTED_NOT_BOUND"
        }

        val permLines = listOf(
            "Microphone" to (if (perms.recordAudio) "GRANTED" else "MISSING"),
            "Camera" to (if (perms.camera) "GRANTED" else "MISSING"),
            "Contacts" to (if (perms.contacts) "GRANTED" else "MISSING"),
            "Call Phone" to (if (perms.callPhone) "GRANTED" else "MISSING"),
            "Notifications" to (if (perms.notifications) "GRANTED" else "MISSING"),
            "Accessibility (JARVIS Screen Control)" to (if (perms.accessibilityEnabled) "GRANTED" else "MISSING"),
            "Notification Listener" to notifLabel,
            "Display Over Other Apps" to (if (perms.overlayAllowed) "GRANTED" else "MISSING"),
            "Modify System Settings (Brightness)" to (if (perms.writeSettingsAllowed) "GRANTED" else "MISSING"),
            "Battery Optimization Exempt" to (if (perms.batteryOptimizationIgnored) "GRANTED" else "MISSING"),
            "Do Not Disturb Policy Access" to (if (perms.dndPolicyAccess) "GRANTED" else "MISSING")
        ).joinToString(", ") { (label, status) -> "$label=$status" }

        val fixTips = buildFixTips(
            perms = perms,
            notifHealth = notifHealth,
            hasApiKey = s.hasGeminiApiKey,
            online = online,
            phoneInstalled = phoneCompanionInstalled,
            phoneBound = phoneCompanionBound
        )

        return buildString {
            appendLine("[JARVIS LIVE SELF-STATUS & DIAGNOSTICS]")
            appendLine("App: JARVIS AI Assistant (Native Android Compose | Device OEM: ${perms.oemSkin})")
            appendLine(
                "Live Settings: language=${s.language.displayLabel} (${s.language.bcp47}, Roman-script Hinglish/Benglish enforced), " +
                    "voiceEngine=${s.voiceEngine.label}, spokenReplies=${onOff(s.spokenRepliesEnabled)}, " +
                    "autoScreenVision=${onOff(s.autoScreenVisionEnabled)}, memory=${onOff(s.memoryEnabled)}, " +
                    "hardwareTools=${onOff(s.hardwareToolsEnabled)}, webSearch=${onOff(s.webSearchEnabled)}, " +
                    "bgVoiceStandby=${onOff(s.allTimeBgVoice)}, keepAwake=${onOff(s.keepAwake)}, " +
                    "theme=${s.themeMode.name}, hapticsEnabled=${onOff(s.hapticsEnabled)}, hapticsIntensity=${(s.hapticsIntensity * 100f).roundToInt()}%, " +
                    "geminiApiKey=${if (s.hasGeminiApiKey) "CONFIGURED" else "MISSING"}"
            )
            appendLine(
                "Runtime State: network=${if (online) "ONLINE" else "OFFLINE"}, liveVoiceActive=${onOff(isLiveActive)}, " +
                    "cameraVision=${onOff(cameraVisionActive)}, screenVision=${onOff(screenVisionActive || perms.screenShareRunning)}, " +
                    "visionGatePaused=${onOff(gateState.isPaused)}, " +
                    "notifRedactionBypass=${if (notifHealth.redactionBypassReady) "READY (active=${notifHealth.activeCount}, replyable=${notifHealth.replyableActiveCount})" else "NOT_READY"}, " +
                    "autoDuckingPolicy=BOTH_SPEAKING_AND_LISTENING (activeNow=$duckingNow)"
            )
            appendLine(
                "Vault & Bridges: memories=$memCount, guides=$guideCount, pendingReminders=$pendingReminders, " +
                    "contacts=$contactCount, historyMsgs=$chatCount, " +
                    "pcCompanion=${if (pcStatus.connected) "CONNECTED (${pcStatus.tools.size} tools)" else "OFFLINE"}, " +
                    "phoneBridge=${if (phoneCompanionBound) "CONNECTED" else if (phoneCompanionInstalled) "INSTALLED_NOT_BOUND" else "NOT_INSTALLED"}"
            )
            appendLine("Permissions Health (${perms.grantedCount}/${perms.totalCount}): $permLines")
            if (fixTips.isNotEmpty()) {
                appendLine("Troubleshooting Fix Tips:")
                fixTips.forEach { tip -> appendLine("- $tip") }
            }
            appendLine(
                "Core Capabilities: Gemini Live Voice/Camera/Screen Vision (kept internal to live HUD, never pollutes Chat), " +
                    "Screen-Share Redaction-Safe Notification Registry & Direct RemoteInput Reply, " +
                    "Streaming Chat with separate History archive, Autonomous Phone Call & Message Auto-Pilot, " +
                    "Smart Fuzzy App Discovery & Launcher, Hardware Controls (Torch/Volume/Brightness/DND/Alarms/Timers), " +
                    "Offline Speech/TTS Fallback, Local PC Companion MCP."
            )
        }.trim()
    }

    fun buildStatusJson(
        appContext: Context,
        settingsStore: JarvisSettingsStore,
        vault: JarvisVaultDatabase,
        deviceController: NativeDeviceController,
        pcCompanionClient: PcCompanionClient
    ): JSONObject {
        val s = settingsStore.current
        val perms = deviceController.inspectPermissionsHealth()
        val notifHealth = JarvisNotificationListenerService.getHealthSnapshot(appContext)
        val gateState = ScreenVisionGate.state.value
        val phoneBridge = runCatching { JarvisPhoneBridgeClient.getInstance(appContext) }.getOrNull()
        val pcStatus = pcCompanionClient.status.value
        val online = isInternetValidated(appContext)
        val phoneInstalled = phoneBridge?.isCompanionAppInstalled() == true
        val phoneBound = phoneBridge?.isConnected() == true
        val fixTips = buildFixTips(
            perms = perms,
            notifHealth = notifHealth,
            hasApiKey = s.hasGeminiApiKey,
            online = online,
            phoneInstalled = phoneInstalled,
            phoneBound = phoneBound
        )

        val settingsJson = JSONObject().apply {
            put("language", s.language.displayLabel)
            put("languageBcp47", s.language.bcp47)
            put("voiceEngine", s.voiceEngine.label)
            put("spokenReplies", s.spokenRepliesEnabled)
            put("autoScreenVision", s.autoScreenVisionEnabled)
            put("memoryEnabled", s.memoryEnabled)
            put("hardwareToolsEnabled", s.hardwareToolsEnabled)
            put("webSearchEnabled", s.webSearchEnabled)
            put("allTimeBgVoice", s.allTimeBgVoice)
            put("keepAwake", s.keepAwake)
            put("themeMode", s.themeMode.name)
            put("hapticsEnabled", s.hapticsEnabled)
            put("hapticPercent", (s.hapticsIntensity * 100f).roundToInt())
            put("geminiApiKeyConfigured", s.hasGeminiApiKey)
            put("autoDucking", "speaking_and_listening")
        }

        val permissionsJson = JSONObject().apply {
            put("recordAudio", perms.recordAudio)
            put("camera", perms.camera)
            put("contacts", perms.contacts)
            put("callPhone", perms.callPhone)
            put("notifications", perms.notifications)
            put("accessibilityService", perms.accessibilityEnabled)
            put("notificationListenerPermission", notifHealth.permissionGranted)
            put("notificationListener", notifHealth.listenerConnected)
            put("notificationRedactionBypassReady", notifHealth.redactionBypassReady)
            put("activeNotificationsCount", notifHealth.activeCount)
            put("replyableNotificationsCount", notifHealth.replyableActiveCount)
            put("displayOverApps", perms.overlayAllowed)
            put("writeSettings", perms.writeSettingsAllowed)
            put("batteryOptimizationExempt", perms.batteryOptimizationIgnored)
            put("dndPolicyAccess", perms.dndPolicyAccess)
            put("screenShareRunning", perms.screenShareRunning)
            put("screenVisionGatePaused", gateState.isPaused)
            put("oemSkin", perms.oemSkin)
            put("grantedCount", perms.grantedCount)
            put("totalCount", perms.totalCount)
        }

        val tipsArr = JSONArray().apply { fixTips.forEach { put(it) } }
        val summary = buildPromptSnapshot(
            appContext = appContext,
            settingsStore = settingsStore,
            vault = vault,
            deviceController = deviceController,
            pcCompanionClient = pcCompanionClient
        )

        return JSONObject().apply {
            put("ok", true)
            put("online", online)
            put("settings", settingsJson)
            put("permissions", permissionsJson)
            put("pcCompanionConnected", pcStatus.connected)
            put("pcCompanionTools", pcStatus.tools.size)
            put("phoneBridgeInstalled", phoneInstalled)
            put("phoneBridgeBound", phoneBound)
            put("fixTips", tipsArr)
            put("message", summary)
        }
    }

    private fun buildFixTips(
        perms: com.jarvis.assistant.data.DevicePermissionsHealth,
        notifHealth: NotificationListenerHealth,
        hasApiKey: Boolean,
        online: Boolean,
        phoneInstalled: Boolean,
        phoneBound: Boolean
    ): List<String> {
        val tips = mutableListOf<String>()
        if (!hasApiKey) {
            tips += "Gemini API Key missing: open Settings -> System & API -> paste your Gemini API key and tap Save Key."
        }
        if (!online) {
            tips += "Internet is offline: local device tools (torch, apps, volume, reminders, battery) still work offline; for online Gemini chat/live voice check Wi-Fi or mobile data."
        }
        if (!perms.recordAudio) {
            tips += "Voice/Live Call not hearing you: grant Microphone permission in Settings -> System & API -> Permissions."
        }
        if (!perms.accessibilityEnabled) {
            tips += "Screen taps, closing recent apps, WhatsApp/Telegram auto-send, or reading screen elements require Accessibility: enable 'JARVIS Screen Control' in Settings -> System & API -> Permissions -> Accessibility."
        }
        if (!notifHealth.permissionGranted) {
            tips += "Notification reading & silent reply during Screen Sharing is disabled: enable Notification Listener in Settings -> System & API -> Permissions -> Notif Access."
        } else if (!notifHealth.listenerConnected) {
            tips += "Notification Listener permission is granted, but Android hasn't bound the service yet: toggle Notif Access OFF and back ON in Settings -> System & API -> Permissions."
        }
        if (!perms.writeSettingsAllowed) {
            tips += "Screen brightness changes fail without Modify System Settings: grant it in Settings -> System & API -> Permissions -> Write Sys."
        }
        if (!perms.dndPolicyAccess) {
            tips += "Do Not Disturb / silent ringer requires DND Policy access: grant it in Settings -> System & API -> Permissions -> DND Policy."
        }
        if (!perms.batteryOptimizationIgnored) {
            tips += "Background voice/call service may sleep on ${perms.oemSkin}: disable Battery Optimization and enable OEM Autostart in Settings -> System & API -> Permissions."
        }
        if (phoneInstalled && !phoneBound) {
            tips += "JARVIS Phone companion is installed but not bound yet: open JARVIS Phone once or set it as default Phone/Dialer app."
        }
        return tips
    }

    private fun isInternetValidated(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun onOff(v: Boolean): String = if (v) "ON" else "OFF"
}
