package com.jarvis.assistant.context

import androidx.compose.runtime.Immutable
import com.jarvis.assistant.autoreply.AvailabilityStatus
import com.jarvis.assistant.data.MemoryItem
import com.jarvis.assistant.data.NavigationGuideItem
import org.json.JSONArray
import org.json.JSONObject

/**
 * Real-time user presence classification derived from display/keyguard state,
 * recent Accessibility interaction signals, and foreground chat focus.
 */
enum class UserPresenceState(
    val wireValue: String,
    val displayLabel: String
) {
    ACTIVELY_TYPING_IN_CHAT("actively_typing_in_chat", "Actively Typing in Chat"),
    ACTIVELY_USING_PHONE("actively_using_phone", "Actively Using Phone"),
    PASSIVE_VIEWING("passive_viewing", "Passive Viewing"),
    IDLE_OR_LOCKED("idle_or_locked", "Idle or Locked")
}

/**
 * Snapshot of live hardware & OS telemetry refreshed on-demand without heavy polling.
 */
@Immutable
data class JarvisDeviceState(
    val batteryPercent: Int = -1,
    val isCharging: Boolean = false,
    val isScreenOn: Boolean = true,
    val isDeviceLocked: Boolean = false,
    val isDndActive: Boolean = false,
    val ringerModeLabel: String = "Normal",
    val inVoiceOrMediaCall: Boolean = false,
    val networkType: String = "Unknown"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("batteryPercent", batteryPercent)
        put("isCharging", isCharging)
        put("isScreenOn", isScreenOn)
        put("isDeviceLocked", isDeviceLocked)
        put("isDndActive", isDndActive)
        put("ringerMode", ringerModeLabel)
        put("inVoiceOrMediaCall", inVoiceOrMediaCall)
        put("networkType", networkType)
    }
}

/**
 * Snapshot of JARVIS Autonomous Communication persona & availability rules.
 */
@Immutable
data class JarvisAvailabilityContext(
    val status: AvailabilityStatus = AvailabilityStatus.AVAILABLE,
    val statusLabel: String = AvailabilityStatus.AVAILABLE.displayLabel,
    val customNote: String = "",
    val isQuietHoursActive: Boolean = false,
    val autoReplyEnabled: Boolean = false,
    val effectiveAutoReplyActive: Boolean = false,
    val userName: String = "",
    val userHonorific: String = "Sir"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("status", status.wireValue)
        put("statusLabel", statusLabel)
        put("customNote", customNote)
        put("isQuietHoursActive", isQuietHoursActive)
        put("autoReplyEnabled", autoReplyEnabled)
        put("effectiveAutoReplyActive", effectiveAutoReplyActive)
    }
}

/**
 * Foreground messaging-thread presence metadata used by the Active-Chat Auto-Reply Guard.
 */
@Immutable
data class ActiveChatPresence(
    val packageName: String = "",
    val appName: String = "",
    val chatTitleRaw: String = "",
    val chatTitleNormalized: String = "",
    val isChatAppForeground: Boolean = false,
    val isOpenThreadDetected: Boolean = false,
    val hasFocusedEditableInput: Boolean = false,
    val lastTypedAtMs: Long = 0L,
    val lastInteractionAtMs: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("packageName", packageName)
        put("appName", appName)
        put("chatTitle", chatTitleRaw)
        put("isChatAppForeground", isChatAppForeground)
        put("isOpenThreadDetected", isOpenThreadDetected)
        put("hasFocusedEditableInput", hasFocusedEditableInput)
    }
}

/**
 * Lightweight item extracted from an AccessibilityNodeInfo on a background worker thread.
 */
data class ScreenTextItem(
    val text: String,
    val isPasswordNode: Boolean = false,
    val resourceId: String = "",
    val contentDescription: String = ""
)

/**
 * Lightweight, privacy-pending raw capture produced off the main thread by `JarvisAccessibilityService`.
 */
data class RawScreenCapture(
    val packageName: String,
    val appLabel: String = "",
    val snippets: List<ScreenTextItem> = emptyList(),
    val chatHeaderTitle: String = "",
    val hasFocusedEditableInput: Boolean = false,
    val isOpenChatThread: Boolean = false,
    val capturedAtMs: Long = System.currentTimeMillis()
)

/**
 * Java-friendly functional interface so `JarvisAccessibilityService.java` can supply a
 * background screen capture without Kotlin Function0 interop boilerplate.
 */
fun interface ScreenCaptureProvider {
    fun capture(): RawScreenCapture?
}

/**
 * Unified, immutable live context snapshot exposed by `JarvisContextEngine.contextSnapshot`.
 */
@Immutable
data class JarvisContextSnapshot(
    val activeAppPackage: String = "",
    val activeAppName: String = "",
    val screenSummary: String = "",
    val isSensitiveAppForeground: Boolean = false,
    val isScreenVisionPaused: Boolean = false,
    val accessibilityConnected: Boolean = false,
    val deviceState: JarvisDeviceState = JarvisDeviceState(),
    val availabilityContext: JarvisAvailabilityContext = JarvisAvailabilityContext(),
    val userPresenceState: UserPresenceState = UserPresenceState.IDLE_OR_LOCKED,
    val activeChatPresence: ActiveChatPresence = ActiveChatPresence(),
    val relevantMemories: List<MemoryItem> = emptyList(),
    val relevantGuides: List<NavigationGuideItem> = emptyList(),
    val lastInteractionAtMs: Long = 0L,
    val timestampMs: Long = 0L
) {
    fun toCompactJson(): JSONObject = JSONObject().apply {
        put("activeAppPackage", activeAppPackage)
        put("activeAppName", activeAppName)
        put("screenSummary", screenSummary)
        put("isSensitiveAppForeground", isSensitiveAppForeground)
        put("isScreenVisionPaused", isScreenVisionPaused)
        put("accessibilityConnected", accessibilityConnected)
        put("userPresenceState", userPresenceState.wireValue)
        put("userPresenceLabel", userPresenceState.displayLabel)
        put("deviceState", deviceState.toJson())
        put("availability", availabilityContext.toJson())
        put("activeChat", activeChatPresence.toJson())
        val guidesArr = JSONArray()
        relevantGuides.take(5).forEach { g ->
            guidesArr.put(
                JSONObject()
                    .put("appName", g.appName)
                    .put("trigger", g.trigger)
                    .put("steps", g.steps)
            )
        }
        put("relevantGuides", guidesArr)
        val memArr = JSONArray()
        relevantMemories.take(5).forEach { m ->
            memArr.put(
                JSONObject()
                    .put("category", m.category.wireValue)
                    .put("fact", m.fact)
            )
        }
        put("relevantMemories", memArr)
        put("timestampMs", timestampMs)
    }
}
