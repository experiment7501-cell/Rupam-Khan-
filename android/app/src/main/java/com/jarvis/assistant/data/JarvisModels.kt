package com.jarvis.assistant.data

import androidx.compose.runtime.Immutable
import com.jarvis.assistant.automation.AccessibilityHealthState

enum class AssistantLanguage(
    val wireValue: String,
    val displayLabel: String,
    val nativeLabel: String,
    val bcp47: String
) {
    HINGLISH("hinglish", "Hindi", "Hindi", "hi-IN"),
    BENGLISH("benglish", "Bengali", "Bengali", "bn-IN"),
    ENGLISH("english", "English", "English", "en-IN");

    companion object {
        fun fromWire(raw: String?): AssistantLanguage {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return when {
                clean.startsWith("bn") || clean.contains("beng") || clean.contains("bangla") -> BENGLISH
                clean.startsWith("en") -> ENGLISH
                clean.startsWith("hi") || clean.contains("hind") || clean.contains("hing") -> HINGLISH
                else -> HINGLISH
            }
        }
    }
}

/**
 * JARVIS V6 Ultimate — Hybrid 3-Language Control Mode (`Auto` + `Strict Lock`).
 * - `AUTO`: Dynamically switches across Hinglish, Banglish, and English per turn (default Hinglish),
 *   ignoring 2–3 borrowed English technical terms so mid-sentence mixing never triggers false flips.
 * - `HINGLISH_LOCK` / `BANGLISH_LOCK` / `ENGLISH_LOCK`: Stays 100% locked to that register unless
 *   Settings changes or the user explicitly asks JARVIS to switch.
 */
enum class LanguageMode(
    val wireValue: String,
    val displayLabel: String,
    val subtitle: String,
    val lockedLanguage: AssistantLanguage?
) {
    AUTO("auto", "Auto", "Adapts to Hinglish, Banglish & English (Hinglish default)", null),
    HINGLISH_LOCK("hinglish_lock", "Hinglish", "Strict Lock · Hinglish unless you ask to switch", AssistantLanguage.HINGLISH),
    BANGLISH_LOCK("banglish_lock", "Banglish", "Strict Lock · Banglish unless you ask to switch", AssistantLanguage.BENGLISH),
    ENGLISH_LOCK("english_lock", "English", "Strict Lock · English unless you ask to switch", AssistantLanguage.ENGLISH);

    val isStrictLock: Boolean
        get() = lockedLanguage != null

    companion object {
        fun fromWire(raw: String?): LanguageMode {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return when (clean) {
                "auto" -> AUTO
                "hinglish_lock", "hinglish" -> HINGLISH_LOCK
                "banglish_lock", "benglish_lock", "banglish", "benglish" -> BANGLISH_LOCK
                "english_lock", "english" -> ENGLISH_LOCK
                else -> AUTO
            }
        }

        fun fromLegacyLanguage(language: AssistantLanguage): LanguageMode = when (language) {
            AssistantLanguage.HINGLISH -> HINGLISH_LOCK
            AssistantLanguage.BENGLISH -> BANGLISH_LOCK
            AssistantLanguage.ENGLISH -> ENGLISH_LOCK
        }
    }
}

enum class JarvisThemeMode(val wireValue: String, val label: String) {
    SYSTEM("system", "System"),
    LIGHT("light", "Warm Cotton"),
    DARK("dark", "Warm Espresso");

    companion object {
        fun fromWire(raw: String?): JarvisThemeMode {
            return when (raw?.trim()?.lowercase()) {
                "light" -> LIGHT
                "dark" -> DARK
                else -> SYSTEM
            }
        }
    }
}

enum class VoiceEnginePreference(val wireValue: String, val label: String, val subtitle: String) {
    GEMINI_AI("gemini", "JARVIS Original", "Authentic JARVIS studio voice · Default"),
    OFFLINE_NEURAL("offline_neural", "Offline Neural", "Runs on device · No API usage"),
    DEVICE_TTS("device", "System Voice", "Built-in speech · Instant");

    companion object {
        fun fromWire(raw: String?): VoiceEnginePreference {
            return when (raw?.trim()?.lowercase()) {
                "device", "system" -> DEVICE_TTS
                "offline_neural", "neural" -> OFFLINE_NEURAL
                else -> GEMINI_AI
            }
        }
    }
}

enum class MemoryCategory(val wireValue: String, val label: String) {
    USER_PROFILE("user_profile", "Profile"),
    PREFERENCES("preferences", "Preferences"),
    HABITS_ROUTINES("habits_routines", "Routines"),
    FACTS("facts", "Facts"),
    SAVED("saved", "Saved"),
    CORRECTIONS("corrections", "Corrections");

    companion object {
        fun fromWire(raw: String?): MemoryCategory {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: FACTS
        }
    }
}

enum class LiveConnectionState {
    IDLE,
    CONNECTING,
    CONNECTED,
    LISTENING,
    SPEAKING,
    THINKING,
    RECONNECTING,
    OFFLINE_FALLBACK,
    AUTH_ERROR,
    QUOTA_ERROR,
    NETWORK_ERROR,
    ERROR;

    val isTerminalError: Boolean
        get() = this == AUTH_ERROR || this == QUOTA_ERROR || this == NETWORK_ERROR || this == ERROR
}

enum class MainTab(val route: String, val label: String) {
    HOME("home", "Home"),
    CHAT("chat", "Chat"),
    CALL("call", "Call"),
    CAMERA("camera", "Camera")
}

@Immutable
data class JarvisSettings(
    val language: AssistantLanguage = AssistantLanguage.HINGLISH,
    val languageMode: LanguageMode = LanguageMode.AUTO,
    val themeMode: JarvisThemeMode = JarvisThemeMode.LIGHT,
    val geminiApiKey: String = "",
    val voiceEngine: VoiceEnginePreference = VoiceEnginePreference.GEMINI_AI,
    val keepAwake: Boolean = true,
    val allTimeBgVoice: Boolean = false,
    val webSearchEnabled: Boolean = true,
    val hardwareToolsEnabled: Boolean = true,
    val memoryEnabled: Boolean = true,
    val spokenRepliesEnabled: Boolean = true,
    val autoScreenVisionEnabled: Boolean = false,
    val hapticsEnabled: Boolean = true,
    val hapticsIntensity: Float = 0.70f,
    val pcDaemonInstallerBaseUrl: String = DEFAULT_PC_DAEMON_INSTALLER_BASE_URL,
    val pcWakeOnLanMac: String = "",
    val contactsSyncedAtMs: Long = 0L,
    val lastAutoBackupAtMs: Long = 0L,
    val firstLaunchMigrationCompleted: Boolean = false
) {
    val hasGeminiApiKey: Boolean
        get() = isValidGeminiApiKeyFormat(geminiApiKey)

    companion object {
        /**
         * Single authoritative canonical GitHub Raw root for V6 PC Daemon setup & offline exports.
         */
        const val DEFAULT_PC_DAEMON_INSTALLER_BASE_URL: String =
            "https://raw.githubusercontent.com/experiment7501-cell/Rupam-Khan-/main/pc_daemon"

        private val RETIRED_REPO_SEGMENT = "experiment7501-cell/" + "jarvis-" + "chat-bot-"
        private val RETIRED_VERCEL_HOST = "vercel" + ".app"

        /**
         * Silently migrates retired legacy repository URLs, retired serverless hosts, blank, or
         * non-HTTPS placeholders to the canonical `Rupam-Khan-` URL while preserving intentional custom URLs.
         */
        fun migrateLegacyPcDaemonBaseUrl(raw: String?): String {
            val clean = raw.orEmpty().trim().trimEnd('/')
            if (clean.isBlank()) return DEFAULT_PC_DAEMON_INSTALLER_BASE_URL
            if (!clean.startsWith("https://", ignoreCase = true)) {
                return DEFAULT_PC_DAEMON_INSTALLER_BASE_URL
            }
            val lower = clean.lowercase()
            if (lower.contains(RETIRED_REPO_SEGMENT.lowercase()) ||
                lower.contains(RETIRED_VERCEL_HOST) ||
                lower.contains("example.com") ||
                lower.contains("<your")
            ) {
                return DEFAULT_PC_DAEMON_INSTALLER_BASE_URL
            }
            return clean
        }

        fun isLegacyPcDaemonBaseUrl(raw: String?): Boolean {
            val clean = raw.orEmpty().trim().trimEnd('/')
            if (clean.isBlank()) return true
            val lower = clean.lowercase()
            return !lower.startsWith("https://") ||
                lower.contains(RETIRED_REPO_SEGMENT.lowercase()) ||
                lower.contains(RETIRED_VERCEL_HOST) ||
                lower.contains("example.com")
        }

        fun sanitizeGeminiApiKey(raw: String): String {
            var clean = raw.trim()
            while (clean.isNotEmpty() && (
                    clean.startsWith('"') || clean.startsWith('\'') ||
                        clean.endsWith('"') || clean.endsWith('\'') ||
                        clean.first().isWhitespace() || clean.last().isWhitespace()
                    )
            ) {
                clean = clean.trim().trim('"', '\'').trim()
            }
            return clean
        }

        fun isValidGeminiApiKeyFormat(raw: String): Boolean {
            val clean = sanitizeGeminiApiKey(raw)
            return clean.length >= 10 && !clean.any { it.isWhitespace() }
        }
    }
}

@Immutable
data class ToolLogEntry(
    val name: String,
    val summary: String,
    val success: Boolean = true,
    val timestampMs: Long = System.currentTimeMillis()
)

@Immutable
data class GroundingSource(
    val title: String,
    val url: String
)

enum class ChatSessionMode(val wireValue: String, val label: String) {
    CHAT("chat", "Chat"),
    VOICE("voice", "Voice"),
    LIVE_CALL("live_call", "Live Call"),
    LIVE_VISION("live_vision", "Live Vision");

    companion object {
        fun fromWire(raw: String?): ChatSessionMode {
            return when (raw?.trim()?.lowercase()) {
                "voice" -> VOICE
                "live_call", "call", "live" -> LIVE_CALL
                "live_vision", "vision", "camera" -> LIVE_VISION
                else -> CHAT
            }
        }
    }
}

enum class HistoryTimeBucket(val label: String) {
    PINNED("Pinned"),
    TODAY("Today"),
    YESTERDAY("Yesterday"),
    PREVIOUS_7_DAYS("Previous 7 Days"),
    OLDER("Older")
}

enum class LiveHubMode(
    val wireValue: String,
    val label: String,
    val shortLabel: String
) {
    VOICE("VOICE", "Live Voice", "Voice"),
    CAMERA("CAMERA", "Live Camera", "Camera"),
    SCREEN("SCREEN", "Screen Share", "Screen");

    companion object {
        fun fromWire(raw: String?): LiveHubMode {
            return when (raw?.trim()?.uppercase(java.util.Locale.ROOT)) {
                "CAMERA", "LIVE_VISION", "VISION" -> CAMERA
                "SCREEN", "SCREEN_SHARE" -> SCREEN
                else -> VOICE
            }
        }
    }
}

enum class EntryTrigger(val wireValue: String) {
    FIRST_OF_DAY("FIRST_OF_DAY"),
    USER_REENTRY("USER_REENTRY"),
    NETWORK_AUTO_RECOVERY("NETWORK_AUTO_RECOVERY");

    companion object {
        fun fromWire(raw: String?): EntryTrigger {
            return when (raw?.trim()?.uppercase(java.util.Locale.ROOT)) {
                "FIRST_OF_DAY" -> FIRST_OF_DAY
                "NETWORK_AUTO_RECOVERY" -> NETWORK_AUTO_RECOVERY
                else -> USER_REENTRY
            }
        }
    }
}

enum class TimeOfDayBucket(val wireValue: String, val label: String) {
    MORNING("MORNING", "Morning"),
    AFTERNOON("AFTERNOON", "Afternoon"),
    EVENING("EVENING", "Evening"),
    LATE_NIGHT("LATE_NIGHT", "Late Night");

    companion object {
        fun fromHourOfDay(hour24: Int): TimeOfDayBucket {
            return when (hour24) {
                in 5..11 -> MORNING
                in 12..16 -> AFTERNOON
                in 17..21 -> EVENING
                else -> LATE_NIGHT
            }
        }
    }
}

enum class LongTermFactCategory(val wireValue: String, val label: String) {
    PROJECT("PROJECT", "Project"),
    PREFERENCE("PREFERENCE", "Preference"),
    PERSON("PERSON", "Person"),
    OPEN_LOOP("OPEN_LOOP", "Open Loop"),
    FACT("FACT", "Fact");

    companion object {
        fun fromWire(raw: String?): LongTermFactCategory {
            val clean = raw?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: FACT
        }
    }
}

@Immutable
data class DailyLiveHubRecord(
    val dayKey: String,
    val hubSessionId: String,
    val createdAtMs: Long,
    val lastActiveAtMs: Long,
    val lastSpokenLanguage: String = AssistantLanguage.HINGLISH.wireValue,
    val activeModesUsed: List<LiveHubMode> = emptyList(),
    val sessionCount: Int = 0,
    val lastBriefedAutoReplyTs: Long = 0L,
    val rolledOver: Boolean = false
)

@Immutable
data class LiveSessionSegmentRecord(
    val segmentId: String,
    val dayKey: String,
    val mode: LiveHubMode,
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val lastHeartbeatAtMs: Long,
    val entryTrigger: EntryTrigger = EntryTrigger.USER_REENTRY,
    val closingReason: String = "",
    val awayDurationMs: Long = 0L,
    val briefedAutoReplyCount: Int = 0
)

@Immutable
data class DailyMemoryState(
    val dayKey: String,
    val version: Int = 1,
    val summaryBullets: List<String> = emptyList(),
    val openLoops: List<String> = emptyList(),
    val visualNotes: List<String> = emptyList(),
    val lastClosingContext: String = "",
    val turnsSinceCompaction: Int = 0,
    val compactedTurnCount: Int = 0,
    val updatedAtMs: Long = 0L,
    val isDirty: Boolean = false
)

@Immutable
data class LongTermMemoryFactRecord(
    val factId: String,
    val category: LongTermFactCategory = LongTermFactCategory.FACT,
    val content: String,
    val confidence: Float = 0.85f,
    val sourceDayKey: String = "",
    val updatedAtMs: Long = System.currentTimeMillis(),
    val isActive: Boolean = true
)

@Immutable
data class AwayAutoReplyDetail(
    val senderName: String,
    val appLabel: String,
    val status: String,
    val messageText: String,
    val replyText: String,
    val timestampMs: Long
)

@Immutable
data class AwayAutoReplyDelta(
    val autoSentCount: Int = 0,
    val pendingDraftCount: Int = 0,
    val latestItemTs: Long = 0L,
    val highlights: List<AwayAutoReplyDetail> = emptyList()
) {
    val totalCount: Int
        get() = autoSentCount + pendingDraftCount
}

@Immutable
data class ReturnContextPayload(
    val dayKey: String,
    val entryTrigger: EntryTrigger,
    val awayDurationMs: Long,
    val timeOfDay: TimeOfDayBucket,
    val previousMode: LiveHubMode?,
    val activeMode: LiveHubMode,
    val previousClosingReason: String,
    val wasUnexpectedExit: Boolean,
    val batteryPercent: Int?,
    val isCharging: Boolean?,
    val isLowBatteryWarning: Boolean,
    val isOnline: Boolean,
    val resolvedLanguage: AssistantLanguage,
    val autoReplyDelta: AwayAutoReplyDelta,
    val openLoops: List<String>,
    val visualNotes: List<String>,
    val lastClosingContext: String,
    val shouldTriggerGreeting: Boolean,
    val sessionResumedInstruction: String
)

@Immutable
data class ChatSessionRecord(
    val id: String,
    val title: String,
    val isTitleCustom: Boolean = false,
    val isPinned: Boolean = false,
    val pinnedAtMs: Long? = null,
    val mode: ChatSessionMode = ChatSessionMode.CHAT,
    val lastMessagePreview: String = "",
    val messageCount: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val isDailyLiveHub: Boolean = false,
    val dayKey: String = "",
    val hubModesUsed: List<LiveHubMode> = emptyList(),
    val hubSessionCount: Int = 0,
    val hubSummaryPreview: String = ""
)

@Immutable
data class PendingSessionDelete(
    val session: ChatSessionRecord,
    val requestedAtMs: Long = System.currentTimeMillis()
)

@Immutable
data class PendingChatAttachment(
    val id: String = java.util.UUID.randomUUID().toString(),
    val kind: String, // "image" | "video"
    val mimeType: String, // "image/jpeg" | "video/mp4"
    val localFilePath: String = "",
    val base64Data: String? = null,
    val thumbnailFilePath: String? = null,
    val fileName: String = "",
    val sizeBytes: Long = 0L,
    val durationSec: Int = 0
) {
    val isVideo: Boolean
        get() = kind == "video" || mimeType.startsWith("video/", ignoreCase = true)
}

@Immutable
data class ChatMessageItem(
    val id: String,
    val role: String, // "user" | "assistant" | "system"
    val text: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val isStreaming: Boolean = false,
    val attachmentBase64: String? = null,
    val toolLogs: List<ToolLogEntry> = emptyList(),
    val groundingSources: List<GroundingSource> = emptyList(),
    val webSearchQueries: List<String> = emptyList(),
    val isArchivedFromChat: Boolean = false,
    val sessionId: String = "",
    val mediaUri: String? = null,
    val metadataJson: String? = null
) {
    private fun metadataObject(): org.json.JSONObject? {
        val raw = metadataJson?.trim().orEmpty()
        if (!raw.startsWith("{")) return null
        return runCatching { org.json.JSONObject(raw) }.getOrNull()
    }

    fun resolvedMediaMimeType(): String {
        val fromMeta = metadataObject()?.optString("attachmentMimeType", "")?.trim().orEmpty()
        if (fromMeta.isNotEmpty()) return fromMeta
        val path = mediaUri.orEmpty().lowercase()
        return if (path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mov") || path.endsWith(".mkv")) {
            "video/mp4"
        } else {
            "image/jpeg"
        }
    }

    fun isVideoAttachment(): Boolean =
        resolvedMediaMimeType().startsWith("video/", ignoreCase = true)

    fun resolvedVideoDurationSec(): Int =
        metadataObject()?.optInt("durationSec", 0)?.coerceAtLeast(0) ?: 0

    fun resolvedMediaSizeBytes(): Long =
        metadataObject()?.optLong("sizeBytes", 0L)?.coerceAtLeast(0L) ?: 0L

    fun resolvedThumbnailPath(): String? =
        metadataObject()?.optString("thumbnailPath", "")?.trim()?.takeIf { it.isNotEmpty() }

    fun hubSegmentId(): String? =
        metadataObject()?.optString("segment_id", "")?.trim()?.takeIf { it.isNotEmpty() }

    fun hubModeWire(): String? =
        metadataObject()?.optString("hub_mode", "")?.trim()?.takeIf { it.isNotEmpty() }
}

@Immutable
data class MemoryItem(
    val id: String,
    val category: MemoryCategory = MemoryCategory.FACTS,
    val fact: String,
    val confidence: Float = 0.9f,
    val importance: Int = 3, // 1..5 matching Web PWA jarvis_memory_bank_v2
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Immutable
data class NavigationGuideItem(
    val id: String,
    val appName: String,
    val trigger: String,
    val steps: String,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Immutable
data class ContactRecord(
    val id: String,
    val name: String,
    val phone: String,
    val nickname: String = "",
    val notes: String = "",
    val photoUri: String = "",
    val source: String = "local", // "device_sync" | "local" | "vcf_import" | "csv_import" | "backup"
    val updatedAtMs: Long = System.currentTimeMillis(),
    val givenName: String = "",
    val familyName: String = "",
    val email: String = "",
    val organization: String = "",
    val jobTitle: String = ""
) {
    fun nicknameList(): List<String> = nickname
        .split(',', ';')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
}

@Immutable
data class ContactAliasRecord(
    val id: String,
    val alias: String,
    val targetName: String,
    val phone: String = "",
    val updatedAtMs: Long = System.currentTimeMillis()
)

enum class ReminderRepeatMode(val wireValue: String, val displayLabel: String) {
    ONE_TIME("one_time", "One-time"),
    DAILY("daily", "Daily"),
    WEEKLY_CUSTOM("weekly_custom", "Weekly (Custom Days)"),
    MONTHLY("monthly", "Monthly"),
    CUSTOM_INTERVAL("custom_interval", "Custom Interval");

    companion object {
        fun fromWire(raw: String?): ReminderRepeatMode {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: when (clean) {
                "weekly", "weekdays", "weekends" -> WEEKLY_CUSTOM
                "custom", "interval" -> CUSTOM_INTERVAL
                else -> ONE_TIME
            }
        }
    }
}

enum class ReminderIntervalUnit(val wireValue: String, val displayLabel: String, val shortLabel: String) {
    HOURS("hours", "Hours", "h"),
    DAYS("days", "Days", "d"),
    WEEKS("weeks", "Weeks", "w");

    companion object {
        fun fromWire(raw: String?): ReminderIntervalUnit {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: HOURS
        }
    }
}

enum class ReminderEndConditionType(val wireValue: String, val displayLabel: String) {
    NONE("none", "Never"),
    UNTIL_DATE("until_date", "On specific date"),
    AFTER_OCCURRENCES("after_occurrences", "After N times");

    companion object {
        fun fromWire(raw: String?): ReminderEndConditionType {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: NONE
        }
    }
}

enum class ReminderPriority(val wireValue: String, val displayLabel: String) {
    NORMAL("normal", "Normal"),
    URGENT("urgent", "Urgent");

    companion object {
        fun fromWire(raw: String?): ReminderPriority {
            return if (raw?.trim().equals("urgent", ignoreCase = true)) URGENT else NORMAL
        }
    }
}

enum class ReminderSpokenMode(val wireValue: String, val displayLabel: String, val subtitle: String) {
    ALWAYS_SPEAK(
        "always_speak",
        "Always Speak (JARVIS Voice)",
        "Speaks even when closed or screen off (except active call)"
    ),
    SMART_QUIET(
        "smart_quiet",
        "Smart Quiet",
        "Speaks aloud unless muted, in DND, or on a call"
    ),
    NOTIFICATION_ONLY(
        "notification_only",
        "Notification Only",
        "Silent visual notification only"
    );

    companion object {
        fun fromWire(raw: String?): ReminderSpokenMode {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.wireValue == clean } ?: SMART_QUIET
        }
    }
}

@Immutable
data class ReminderItem(
    val id: String,
    val title: String,
    val dueAtMs: Long? = null,
    val completed: Boolean = false,
    val notes: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val localDate: String = "",
    val localTime: String = "",
    val zoneId: String = "",
    val repeatMode: ReminderRepeatMode = ReminderRepeatMode.ONE_TIME,
    val weekdayMask: Int = 0,
    val customIntervalValue: Int = 1,
    val customIntervalUnit: ReminderIntervalUnit = ReminderIntervalUnit.HOURS,
    val endConditionType: ReminderEndConditionType = ReminderEndConditionType.NONE,
    val endDateIso: String = "",
    val maxOccurrences: Int = 0,
    val occurrencesFired: Int = 0,
    val priority: ReminderPriority = ReminderPriority.NORMAL,
    val urgentDndOverride: Boolean = false,
    val spokenMode: ReminderSpokenMode = ReminderSpokenMode.SMART_QUIET,
    val leadAlertMinutes: Int = 0,
    val isPaused: Boolean = false,
    val isMissed: Boolean = false,
    val voiceCachePath: String = "",
    val voiceCacheHash: String = "",
    val lastTriggeredEpochMs: Long = 0L,
    val lastAudioFallbackReason: String = "",
    val updatedAtMs: Long = createdAtMs
) {
    val isRepeating: Boolean
        get() = repeatMode != ReminderRepeatMode.ONE_TIME

    fun isCurrentlyMissed(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (completed || isPaused) return false
        if (isMissed) return true
        val due = dueAtMs ?: return false
        return due in 1L until nowMs
    }
}

@Immutable
data class BackupSnapshotInfo(
    val fileName: String,
    val timestampMs: Long,
    val sizeBytes: Long
)

@Immutable
data class CompanionToolSchema(
    val name: String,
    val description: String,
    val inputSchemaJson: String = "{}"
)

@Immutable
data class CompanionStatus(
    val connected: Boolean = false,
    val checking: Boolean = false,
    val url: String = "",
    val version: String = "",
    val platform: String = "",
    val hostname: String = "",
    val latencyMs: Long = 0L,
    val toolCount: Int = 0,
    val tools: List<CompanionToolSchema> = emptyList(),
    val autoConnectActive: Boolean = false,
    val activeToolName: String = "",
    val lastHeartbeatMs: Long = 0L,
    val lastError: String = "",
    val lanMode: Boolean = false,
    val universalUrl: String = "",
    val routeMode: String = "e2ee_local_lan",
    val capabilities: Map<String, Boolean> = emptyMap(),
    val mcpEnabled: Boolean = false
)

@Immutable
data class LiveSessionUiState(
    val connectionState: LiveConnectionState = LiveConnectionState.IDLE,
    val isMuted: Boolean = false,
    val captionsVisible: Boolean = true,
    val screenVisionActive: Boolean = false,
    val cameraVisionActive: Boolean = false,
    val isOfflineFallback: Boolean = false,
    val offlineLocaleTag: String = "",
    val liveUserTranscript: String = "",
    val liveAssistantTranscript: String = "",
    val activeToolStatus: String = "",
    val errorMessage: String = "",
    val reconnectAttempt: Int = 0,
    val reconnectMaxAttempts: Int = 4,
    val sessionStartedAtMs: Long = 0L,
    val isIncognitoLive: Boolean = false,
    val activeSegmentId: String = "",
    val activeDayKey: String = ""
) {
    val isActive: Boolean
        get() = connectionState != LiveConnectionState.IDLE && !connectionState.isTerminalError

    val isConnected: Boolean
        get() = connectionState == LiveConnectionState.CONNECTED ||
            connectionState == LiveConnectionState.LISTENING ||
            connectionState == LiveConnectionState.SPEAKING ||
            connectionState == LiveConnectionState.THINKING
}

@Immutable
data class DevicePermissionsHealth(
    val recordAudio: Boolean = false,
    val camera: Boolean = false,
    val contacts: Boolean = false,
    val callPhone: Boolean = false,
    val notifications: Boolean = true,
    val accessibilityEnabled: Boolean = false,
    val notificationListenerEnabled: Boolean = false,
    val overlayAllowed: Boolean = false,
    val writeSettingsAllowed: Boolean = false,
    val batteryOptimizationIgnored: Boolean = false,
    val dndPolicyAccess: Boolean = false,
    val screenShareRunning: Boolean = false,
    val oemSkin: String = "Stock Android",
    val accessibilityState: AccessibilityHealthState = if (accessibilityEnabled) {
        AccessibilityHealthState.ACTIVE
    } else {
        AccessibilityHealthState.DISABLED
    },
    val accessibilityLastError: String = "",
    val lastWebSearchStatusCode: String = "NONE",
    val likelySideloadedRestricted: Boolean = false,
    val isNotificationListenerBound: Boolean = false
) {
    val coreGrantedCount: Int
        get() = listOf(
            accessibilityEnabled,
            overlayAllowed,
            writeSettingsAllowed,
            batteryOptimizationIgnored
        ).count { it }

    val grantedCount: Int
        get() = listOf(
            recordAudio,
            camera,
            contacts,
            callPhone,
            notifications,
            accessibilityEnabled,
            notificationListenerEnabled,
            overlayAllowed,
            writeSettingsAllowed,
            batteryOptimizationIgnored,
            dndPolicyAccess
        ).count { it }

    val totalCount: Int
        get() = 11
}

@Immutable
data class GreetingSessionStateRecord(
    val lastSessionEndTs: Long = 0L,
    val lastSessionModality: String = "HOME",
    val lastTopicHint: String = "",
    val lastGreetingMode: String = "",
    val greetedDayKey: String = "",
    val recentOpenings: List<String> = emptyList(),
    val updatedAtMs: Long = 0L
)
