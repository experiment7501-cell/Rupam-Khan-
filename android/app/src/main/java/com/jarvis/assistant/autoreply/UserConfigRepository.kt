package com.jarvis.assistant.autoreply

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private val Context.jarvisAutoReplyDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "jarvis_autoreply_user_config_v1"
)

enum class MessagingAutoReplyMode(val wireValue: String) {
    ASK_BEFORE_REPLYING("ask_before_replying"),
    FULL_AUTONOMOUS("full_autonomous");

    companion object {
        fun fromWire(raw: String?): MessagingAutoReplyMode {
            return if (raw.equals("ask_before_replying", ignoreCase = true)) {
                ASK_BEFORE_REPLYING
            } else {
                FULL_AUTONOMOUS
            }
        }
    }
}

enum class AvailabilityStatus(
    val wireValue: String,
    val displayLabel: String,
    val defaultStatusHint: String
) {
    AVAILABLE("available", "Available", "Available and checking messages soon"),
    BUSY("busy", "Busy", "Currently busy and away from the phone"),
    DRIVING("driving", "Driving", "Currently driving on the road and unable to text"),
    SLEEPING("sleeping", "Sleeping", "Currently resting / sleeping and will reply after waking up"),
    GAMING("gaming", "Gaming", "In the middle of a game right now"),
    STUDYING("studying", "Studying", "Currently studying / focused on work"),
    CUSTOM("custom", "Custom", "Away from the phone right now");

    companion object {
        fun fromWire(raw: String?): AvailabilityStatus {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull { it.wireValue.equals(clean, ignoreCase = true) } ?: BUSY
        }
    }
}

enum class MediaReelsHandlingMode(val wireValue: String, val displayLabel: String) {
    IGNORE("ignore", "Ignore Reels/Media"),
    SHORT_ACK_WHEN_BUSY("short_ack_when_busy", "Short Ack when Busy");

    companion object {
        fun fromWire(raw: String?): MediaReelsHandlingMode {
            return if (raw.equals("short_ack_when_busy", ignoreCase = true)) {
                SHORT_ACK_WHEN_BUSY
            } else {
                IGNORE
            }
        }
    }
}

enum class AutonomousCompanionMode(
    val wireValue: String,
    val displayLabel: String,
    val dailySpokenCap: Int?
) {
    OFF("off", "Off", 0),
    WHISPER_CARDS_ONLY("whisper_cards_only", "Whisper", 0),
    BALANCED("balanced", "Balanced", 5),
    ALIVE("alive", "Alive", null);

    val isUnlimitedSpoken: Boolean
        get() = dailySpokenCap == null

    val maxDailySpokenCap: Int
        get() = dailySpokenCap ?: Int.MAX_VALUE

    companion object {
        fun fromWire(raw: String?): AutonomousCompanionMode {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull { it.wireValue.equals(clean, ignoreCase = true) } ?: ALIVE
        }
    }
}

data class MonitoredMessagingAppSpec(
    val packageName: String,
    val displayName: String
)

data class UserPersonalizationConfig(
    val userName: String = "",
    val userHonorific: String = "",
    val assistantName: String = "JARVIS",
    val selfAliases: Set<String> = emptySet(),
    val autoReplyEnabled: Boolean = false,
    val messagingMode: MessagingAutoReplyMode = MessagingAutoReplyMode.FULL_AUTONOMOUS,
    val whitelistedPackages: Set<String> = emptySet(),
    val voiceOverrideActive: Boolean = false,
    val voiceOverrideReason: String = "",
    val voiceOverrideUpdatedAtMs: Long = 0L,
    val quietHoursEnabled: Boolean = false,
    val quietHoursStartHour: Int = 23,
    val quietHoursEndHour: Int = 7,
    val customBusyMessage: String = "",
    val availabilityStatus: AvailabilityStatus = AvailabilityStatus.BUSY,
    val returnTimeNote: String = "",
    val burstDebounceSeconds: Int = 5,
    val naturalDelayEnabled: Boolean = true,
    val confidenceThreshold: Float = 0.78f,
    val proactiveTalkBriefingEnabled: Boolean = true,
    val postReplyNotificationEnabled: Boolean = true,
    val hideReplyTextOnLockscreen: Boolean = true,
    val sensorFusedAwarenessEnabled: Boolean = true,
    val mediaReelsHandlingMode: MediaReelsHandlingMode = MediaReelsHandlingMode.IGNORE,
    val maxTurnsPerSenderWindow: Int = 8,
    val turnCapWindowMinutes: Int = 15,
    val proactiveVoiceRemindersEnabled: Boolean = true,
    val proactiveReminderLeadMinutes: Int = 0,
    // Phase 4: Hyper-Aware Live Voice & Autonomous Companion Brain (Confirmed Decision 1: Alive default)
    val companionMode: AutonomousCompanionMode = AutonomousCompanionMode.ALIVE,
    val publicSpeakerGuardEnabled: Boolean = true,
    val companionIdleWindowMinutes: Int = 90,
    val socialReceptivityScore: Int = DEFAULT_SOCIAL_RECEPTIVITY_SCORE,
    val companionBackoffUntilMs: Long = 0L,
    val companionMutedUntilMs: Long = 0L,
    val dailyProactiveSpokenCount: Int = 0,
    val dailyProactiveCountDate: String = "",
    val liveVoiceHyperAwarenessEnabled: Boolean = true,
    val thinkingPauseExtensionEnabled: Boolean = true,
    val antiSelfEchoShieldEnabled: Boolean = true,
    val ambientWeatherCity: String = "",
    val autoTransferActiveCallToPcOnUnlock: Boolean = false
) {
    /**
     * Formatted user address combining {{USER_NAME}} and {{HONORIFIC}} cleanly.
     * Until the user shares or configures their own name/honorific, resolves to warm
     * close-friend "Dost" (never "User", and "Sir" only if explicitly configured).
     */
    val formattedUserTitle: String
        get() {
            val cleanName = userName.trim()
            val cleanHon = userHonorific.trim()
            val effectiveHon = if (cleanHon.isEmpty() || cleanHon.equals("None", ignoreCase = true)) "" else cleanHon
            if (cleanName.isEmpty()) {
                return effectiveHon.ifEmpty { "Dost" }
            }
            return if (effectiveHon.isEmpty()) {
                cleanName
            } else {
                "$cleanName $effectiveHon"
            }
        }

    /**
     * Romanized title used in Hinglish/Benglish phrases so non-Latin Indic scripts never appear.
     */
    val formattedHindiUserTitle: String
        get() = formattedUserTitle

    val effectiveAutoReplyActive: Boolean
        get() = voiceOverrideActive || autoReplyEnabled

    val effectiveMessagingMode: MessagingAutoReplyMode
        get() = if (voiceOverrideActive) {
            MessagingAutoReplyMode.FULL_AUTONOMOUS
        } else {
            messagingMode
        }

    /**
     * Grounded human status summary combining AvailabilityStatus, Custom Busy Note, and Return Time.
     */
    val groundedStatusSummary: String
        get() {
            val customNote = customBusyMessage.trim()
            val returnNote = returnTimeNote.trim()
            val base = if (customNote.isNotEmpty()) {
                "${availabilityStatus.displayLabel}: $customNote"
            } else {
                "${availabilityStatus.displayLabel} (${availabilityStatus.defaultStatusHint})"
            }
            return if (returnNote.isNotEmpty()) {
                "$base | Expected return/free time: $returnNote"
            } else {
                base
            }
        }

    fun isWithinQuietHours(hourOfDay24: Int): Boolean {
        if (!quietHoursEnabled) return false
        val h = hourOfDay24.coerceIn(0, 23)
        val start = quietHoursStartHour.coerceIn(0, 23)
        val end = quietHoursEndHour.coerceIn(0, 23)
        if (start == end) return false
        return if (start < end) {
            h in start until end
        } else {
            h >= start || h < end
        }
    }

    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("userName", userName)
            put("userHonorific", userHonorific)
            put("assistantName", assistantName)
            put("selfAliases", JSONArray(selfAliases.toList()))
            put("formattedUserTitle", formattedUserTitle)
            put("autoReplyEnabled", autoReplyEnabled)
            put("messagingMode", messagingMode.wireValue)
            put("whitelistedPackages", JSONArray(whitelistedPackages.toList()))
            put("voiceOverrideActive", voiceOverrideActive)
            put("voiceOverrideReason", voiceOverrideReason)
            put("voiceOverrideUpdatedAtMs", voiceOverrideUpdatedAtMs)
            put("quietHoursEnabled", quietHoursEnabled)
            put("quietHoursStartHour", quietHoursStartHour.coerceIn(0, 23))
            put("quietHoursEndHour", quietHoursEndHour.coerceIn(0, 23))
            put("customBusyMessage", customBusyMessage)
            put("availabilityStatus", availabilityStatus.wireValue)
            put("returnTimeNote", returnTimeNote)
            put("burstDebounceSeconds", burstDebounceSeconds.coerceIn(2, 12))
            put("naturalDelayEnabled", naturalDelayEnabled)
            put("confidenceThreshold", confidenceThreshold.toDouble())
            put("proactiveTalkBriefingEnabled", proactiveTalkBriefingEnabled)
            put("postReplyNotificationEnabled", postReplyNotificationEnabled)
            put("hideReplyTextOnLockscreen", hideReplyTextOnLockscreen)
            put("sensorFusedAwarenessEnabled", sensorFusedAwarenessEnabled)
            put("mediaReelsHandlingMode", mediaReelsHandlingMode.wireValue)
            put("maxTurnsPerSenderWindow", maxTurnsPerSenderWindow.coerceIn(1, 8))
            put("turnCapWindowMinutes", turnCapWindowMinutes.coerceIn(5, 60))
            put("proactiveVoiceRemindersEnabled", proactiveVoiceRemindersEnabled)
            put("proactiveReminderLeadMinutes", if (proactiveReminderLeadMinutes >= 5) 5 else 0)
            put("companionMode", companionMode.wireValue)
            put("publicSpeakerGuardEnabled", publicSpeakerGuardEnabled)
            put("companionIdleWindowMinutes", companionIdleWindowMinutes)
            put("socialReceptivityScore", socialReceptivityScore.coerceIn(0, 100))
            put("companionBackoffUntilMs", companionBackoffUntilMs)
            put("companionMutedUntilMs", companionMutedUntilMs)
            put("dailyProactiveSpokenCount", dailyProactiveSpokenCount)
            put("dailyProactiveCountDate", dailyProactiveCountDate)
            put("liveVoiceHyperAwarenessEnabled", liveVoiceHyperAwarenessEnabled)
            put("thinkingPauseExtensionEnabled", thinkingPauseExtensionEnabled)
            put("antiSelfEchoShieldEnabled", antiSelfEchoShieldEnabled)
            put("ambientWeatherCity", ambientWeatherCity)
            put("autoTransferActiveCallToPcOnUnlock", autoTransferActiveCallToPcOnUnlock)
            put("effectiveAutoReplyActive", effectiveAutoReplyActive)
            put("effectiveMessagingMode", effectiveMessagingMode.wireValue)
        }
    }

    companion object {

        val MONITORED_MESSAGING_APP_CATALOG: List<MonitoredMessagingAppSpec> = listOf(
            MonitoredMessagingAppSpec("com.whatsapp", "WhatsApp"),
            MonitoredMessagingAppSpec("com.whatsapp.w4b", "WhatsApp Business"),
            MonitoredMessagingAppSpec("com.instagram.android", "Instagram"),
            MonitoredMessagingAppSpec("com.instagram.lite", "Instagram Lite"),
            MonitoredMessagingAppSpec("com.facebook.katana", "Facebook"),
            MonitoredMessagingAppSpec("com.facebook.orca", "Messenger"),
            MonitoredMessagingAppSpec("com.facebook.mlite", "Messenger Lite"),
            MonitoredMessagingAppSpec("com.facebook.lite", "Facebook Lite"),
            MonitoredMessagingAppSpec("org.telegram.messenger", "Telegram"),
            MonitoredMessagingAppSpec("org.thunderdog.challegram", "Telegram X"),
            MonitoredMessagingAppSpec("org.telegram.plus", "Plus Messenger"),
            MonitoredMessagingAppSpec("org.telegram.messenger.web", "Telegram Web"),
            MonitoredMessagingAppSpec("com.google.android.apps.messaging", "Google Messages"),
            MonitoredMessagingAppSpec("com.samsung.android.messaging", "Samsung Messages"),
            MonitoredMessagingAppSpec("com.android.mms", "Messages"),
            MonitoredMessagingAppSpec("com.motorola.messaging", "Moto Messages"),
            MonitoredMessagingAppSpec("org.thoughtcrime.securesms", "Signal"),
            MonitoredMessagingAppSpec("com.snapchat.android", "Snapchat"),
            MonitoredMessagingAppSpec("com.linkedin.android", "LinkedIn")
        )

        val NEWLY_ADDED_MESSAGING_PACKAGES_V2: Set<String> = setOf(
            "com.instagram.lite",
            "com.facebook.orca",
            "com.facebook.mlite",
            "com.facebook.lite",
            "org.thunderdog.challegram",
            "org.telegram.plus",
            "org.telegram.messenger.web",
            "org.thoughtcrime.securesms",
            "com.snapchat.android",
            "com.linkedin.android"
        )

        const val DEFAULT_SOCIAL_RECEPTIVITY_SCORE = 70

        val DEFAULT_WHITELISTED_PACKAGES: Set<String> = MONITORED_MESSAGING_APP_CATALOG
            .map { it.packageName }
            .toSet()
    }
}

class UserConfigRepository private constructor(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private object Keys {
        val USER_NAME = stringPreferencesKey("user_name")
        val USER_HONORIFIC = stringPreferencesKey("user_honorific")
        val ASSISTANT_NAME = stringPreferencesKey("assistant_name")
        val SELF_ALIASES = stringSetPreferencesKey("self_aliases")
        val AUTO_REPLY_ENABLED = booleanPreferencesKey("auto_reply_enabled")
        val MESSAGING_MODE = stringPreferencesKey("messaging_mode")
        val WHITELISTED_PACKAGES = stringSetPreferencesKey("whitelisted_packages")
        val VOICE_OVERRIDE_ACTIVE = booleanPreferencesKey("voice_override_active")
        val VOICE_OVERRIDE_REASON = stringPreferencesKey("voice_override_reason")
        val VOICE_OVERRIDE_UPDATED_AT = stringPreferencesKey("voice_override_updated_at")
        val QUIET_HOURS_ENABLED = booleanPreferencesKey("quiet_hours_enabled")
        val QUIET_HOURS_START_HOUR = intPreferencesKey("quiet_hours_start_hour")
        val QUIET_HOURS_END_HOUR = intPreferencesKey("quiet_hours_end_hour")
        val CUSTOM_BUSY_MESSAGE = stringPreferencesKey("custom_busy_message")
        val AVAILABILITY_STATUS = stringPreferencesKey("availability_status")
        val RETURN_TIME_NOTE = stringPreferencesKey("return_time_note")
        val BURST_DEBOUNCE_SECONDS = intPreferencesKey("burst_debounce_seconds")
        val NATURAL_DELAY_ENABLED = booleanPreferencesKey("natural_delay_enabled")
        val CONFIDENCE_THRESHOLD = floatPreferencesKey("confidence_threshold")
        val PROACTIVE_TALK_BRIEFING_ENABLED = booleanPreferencesKey("proactive_talk_briefing_enabled")
        val POST_REPLY_NOTIFICATION_ENABLED = booleanPreferencesKey("post_reply_notification_enabled")
        val HIDE_REPLY_TEXT_ON_LOCKSCREEN = booleanPreferencesKey("hide_reply_text_on_lockscreen")
        val SENSOR_FUSED_AWARENESS_ENABLED = booleanPreferencesKey("sensor_fused_awareness_enabled")
        val MEDIA_REELS_HANDLING_MODE = stringPreferencesKey("media_reels_handling_mode")
        val MAX_TURNS_PER_SENDER_WINDOW = intPreferencesKey("max_turns_per_sender_window")
        val TURN_CAP_WINDOW_MINUTES = intPreferencesKey("turn_cap_window_minutes")
        val PROACTIVE_VOICE_REMINDERS_ENABLED = booleanPreferencesKey("proactive_voice_reminders_enabled")
        val PROACTIVE_REMINDER_LEAD_MINUTES = intPreferencesKey("proactive_reminder_lead_minutes")
        val COMPANION_MODE = stringPreferencesKey("phase4_companion_mode")
        val PUBLIC_SPEAKER_GUARD_ENABLED = booleanPreferencesKey("phase4_public_speaker_guard")
        val COMPANION_IDLE_WINDOW_MINUTES = intPreferencesKey("phase4_companion_idle_window_min")
        val SOCIAL_RECEPTIVITY_SCORE = intPreferencesKey("phase4_social_receptivity_score")
        val COMPANION_BACKOFF_UNTIL_MS = longPreferencesKey("phase4_companion_backoff_until_ms")
        val COMPANION_MUTED_UNTIL_MS = longPreferencesKey("phase4_companion_muted_until_ms")
        val DAILY_PROACTIVE_SPOKEN_COUNT = intPreferencesKey("phase4_daily_proactive_spoken_count")
        val DAILY_PROACTIVE_COUNT_DATE = stringPreferencesKey("phase4_daily_proactive_count_date")
        val LIVE_VOICE_HYPER_AWARENESS_ENABLED = booleanPreferencesKey("phase4_live_voice_hyper_awareness")
        val THINKING_PAUSE_EXTENSION_ENABLED = booleanPreferencesKey("phase4_thinking_pause_extension")
        val ANTI_SELF_ECHO_SHIELD_ENABLED = booleanPreferencesKey("phase4_anti_self_echo_shield")
        val AMBIENT_WEATHER_CITY = stringPreferencesKey("v5_ambient_weather_city")
        val AUTO_TRANSFER_ACTIVE_CALL_TO_PC = booleanPreferencesKey("v75_auto_transfer_active_call_to_pc_on_unlock")
    }

    private val stateLock = Any()
    private val persistMutex = Mutex()
    private val pendingWrites = AtomicInteger(0)
    private val hasExplicitMutation = AtomicBoolean(false)
    private val hasEvaluatedZeroReceptivityMigration = AtomicBoolean(false)
    @Volatile
    private var zeroMigratedToScore: Int? = null
    @Volatile
    private var receptivityUpdatedAtOverrideForTesting: Long? = null
    private val syncPrefs by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val _configFlow = MutableStateFlow(UserPersonalizationConfig())
    val configFlow: StateFlow<UserPersonalizationConfig> = _configFlow.asStateFlow()

    val currentConfig: UserPersonalizationConfig
        get() = _configFlow.value

    init {
        scope.launch {
            val initialSnapshot = loadSyncSnapshot()
            var migratedZeroInitial = false
            val checkedInitial = if (initialSnapshot.socialReceptivityScore == 0) {
                val resolved = resolveReceptivityZeroMigration(initialSnapshot.socialReceptivityScore)
                migratedZeroInitial = resolved != initialSnapshot.socialReceptivityScore
                if (migratedZeroInitial) {
                    initialSnapshot.copy(socialReceptivityScore = resolved)
                } else {
                    initialSnapshot
                }
            } else if (initialSnapshot.socialReceptivityScore in 1..39) {
                val resolved = resolveV17LowReceptivityMigration(initialSnapshot.socialReceptivityScore)
                migratedZeroInitial = resolved != initialSnapshot.socialReceptivityScore
                if (migratedZeroInitial) {
                    initialSnapshot.copy(socialReceptivityScore = resolved)
                } else {
                    initialSnapshot
                }
            } else {
                initialSnapshot
            }
            synchronized(stateLock) {
                if (pendingWrites.get() == 0 && !hasExplicitMutation.get()) {
                    _configFlow.value = checkedInitial
                }
            }
            if (migratedZeroInitial) {
                persistMigratedReceptivity(checkedInitial.socialReceptivityScore)
            }
            appContext.jarvisAutoReplyDataStore.data.collectLatest { prefs ->
                val hasDataStoreValues = prefs.asMap().isNotEmpty()
                if (!hasDataStoreValues) {
                    return@collectLatest
                }
                var appliedSnapshot: UserPersonalizationConfig? = null
                var migratedZeroDataStore = false
                val rawStoredScore = prefs[Keys.SOCIAL_RECEPTIVITY_SCORE]
                val resolvedDsScore = if (rawStoredScore == 0 && !hasExplicitMutation.get()) {
                    resolveReceptivityZeroMigration(rawStoredScore)
                } else if (rawStoredScore != null && rawStoredScore in 1..39 && !hasExplicitMutation.get()) {
                    resolveV17LowReceptivityMigration(rawStoredScore)
                } else {
                    null
                }
                migratedZeroDataStore = resolvedDsScore != null && resolvedDsScore != rawStoredScore
                synchronized(stateLock) {
                    if (pendingWrites.get() == 0) {
                        val cur = _configFlow.value
                        val loadedWhitelist = prefs[Keys.WHITELISTED_PACKAGES]
                            ?: cur.whitelistedPackages
                        val loaded = UserPersonalizationConfig(
                            userName = prefs[Keys.USER_NAME]?.trim() ?: cur.userName,
                            userHonorific = prefs[Keys.USER_HONORIFIC]?.trim() ?: cur.userHonorific,
                            assistantName = migrateLegacyAssistantName(prefs[Keys.ASSISTANT_NAME]) ?: cur.assistantName,
                            selfAliases = prefs[Keys.SELF_ALIASES] ?: cur.selfAliases,
                            autoReplyEnabled = prefs[Keys.AUTO_REPLY_ENABLED] ?: cur.autoReplyEnabled,
                            messagingMode = prefs[Keys.MESSAGING_MODE]?.let { MessagingAutoReplyMode.fromWire(it) }
                                ?: cur.messagingMode,
                            whitelistedPackages = loadedWhitelist,
                            voiceOverrideActive = prefs[Keys.VOICE_OVERRIDE_ACTIVE] ?: cur.voiceOverrideActive,
                            voiceOverrideReason = prefs[Keys.VOICE_OVERRIDE_REASON] ?: cur.voiceOverrideReason,
                            voiceOverrideUpdatedAtMs = prefs[Keys.VOICE_OVERRIDE_UPDATED_AT]?.toLongOrNull()
                                ?: cur.voiceOverrideUpdatedAtMs,
                            quietHoursEnabled = prefs[Keys.QUIET_HOURS_ENABLED]
                                ?: cur.quietHoursEnabled,
                            quietHoursStartHour = (prefs[Keys.QUIET_HOURS_START_HOUR]
                                ?: cur.quietHoursStartHour).coerceIn(0, 23),
                            quietHoursEndHour = (prefs[Keys.QUIET_HOURS_END_HOUR]
                                ?: cur.quietHoursEndHour).coerceIn(0, 23),
                            customBusyMessage = prefs[Keys.CUSTOM_BUSY_MESSAGE]
                                ?: cur.customBusyMessage,
                            availabilityStatus = prefs[Keys.AVAILABILITY_STATUS]?.let { AvailabilityStatus.fromWire(it) }
                                ?: cur.availabilityStatus,
                            returnTimeNote = prefs[Keys.RETURN_TIME_NOTE]
                                ?: cur.returnTimeNote,
                            burstDebounceSeconds = (prefs[Keys.BURST_DEBOUNCE_SECONDS]
                                ?: cur.burstDebounceSeconds).coerceIn(2, 12),
                            naturalDelayEnabled = prefs[Keys.NATURAL_DELAY_ENABLED]
                                ?: cur.naturalDelayEnabled,
                            confidenceThreshold = (prefs[Keys.CONFIDENCE_THRESHOLD]
                                ?: cur.confidenceThreshold).coerceIn(0.55f, 0.95f),
                            proactiveTalkBriefingEnabled = prefs[Keys.PROACTIVE_TALK_BRIEFING_ENABLED]
                                ?: cur.proactiveTalkBriefingEnabled,
                            postReplyNotificationEnabled = prefs[Keys.POST_REPLY_NOTIFICATION_ENABLED]
                                ?: cur.postReplyNotificationEnabled,
                            hideReplyTextOnLockscreen = prefs[Keys.HIDE_REPLY_TEXT_ON_LOCKSCREEN]
                                ?: cur.hideReplyTextOnLockscreen,
                            sensorFusedAwarenessEnabled = prefs[Keys.SENSOR_FUSED_AWARENESS_ENABLED]
                                ?: cur.sensorFusedAwarenessEnabled,
                            mediaReelsHandlingMode = prefs[Keys.MEDIA_REELS_HANDLING_MODE]
                                ?.let { MediaReelsHandlingMode.fromWire(it) }
                                ?: cur.mediaReelsHandlingMode,
                            maxTurnsPerSenderWindow = (prefs[Keys.MAX_TURNS_PER_SENDER_WINDOW]
                                ?: cur.maxTurnsPerSenderWindow).coerceIn(1, 8),
                            turnCapWindowMinutes = (prefs[Keys.TURN_CAP_WINDOW_MINUTES]
                                ?: cur.turnCapWindowMinutes).coerceIn(5, 60),
                            proactiveVoiceRemindersEnabled = prefs[Keys.PROACTIVE_VOICE_REMINDERS_ENABLED]
                                ?: cur.proactiveVoiceRemindersEnabled,
                            proactiveReminderLeadMinutes = if ((prefs[Keys.PROACTIVE_REMINDER_LEAD_MINUTES]
                                    ?: cur.proactiveReminderLeadMinutes) >= 5
                            ) 5 else 0,
                            companionMode = prefs[Keys.COMPANION_MODE]?.let { AutonomousCompanionMode.fromWire(it) }
                                ?: cur.companionMode,
                            publicSpeakerGuardEnabled = prefs[Keys.PUBLIC_SPEAKER_GUARD_ENABLED]
                                ?: cur.publicSpeakerGuardEnabled,
                            companionIdleWindowMinutes = (prefs[Keys.COMPANION_IDLE_WINDOW_MINUTES]
                                ?: cur.companionIdleWindowMinutes).coerceIn(15, 360),
                            socialReceptivityScore = (resolvedDsScore
                                ?: prefs[Keys.SOCIAL_RECEPTIVITY_SCORE]
                                ?: cur.socialReceptivityScore).coerceIn(0, 100),
                            companionBackoffUntilMs = prefs[Keys.COMPANION_BACKOFF_UNTIL_MS]
                                ?: cur.companionBackoffUntilMs,
                            companionMutedUntilMs = prefs[Keys.COMPANION_MUTED_UNTIL_MS]
                                ?: cur.companionMutedUntilMs,
                            dailyProactiveSpokenCount = (prefs[Keys.DAILY_PROACTIVE_SPOKEN_COUNT]
                                ?: cur.dailyProactiveSpokenCount).coerceAtLeast(0),
                            dailyProactiveCountDate = prefs[Keys.DAILY_PROACTIVE_COUNT_DATE]
                                ?: cur.dailyProactiveCountDate,
                            liveVoiceHyperAwarenessEnabled = prefs[Keys.LIVE_VOICE_HYPER_AWARENESS_ENABLED]
                                ?: cur.liveVoiceHyperAwarenessEnabled,
                            thinkingPauseExtensionEnabled = prefs[Keys.THINKING_PAUSE_EXTENSION_ENABLED]
                                ?: cur.thinkingPauseExtensionEnabled,
                            antiSelfEchoShieldEnabled = prefs[Keys.ANTI_SELF_ECHO_SHIELD_ENABLED]
                                ?: cur.antiSelfEchoShieldEnabled,
                            ambientWeatherCity = prefs[Keys.AMBIENT_WEATHER_CITY]?.trim()
                                ?: cur.ambientWeatherCity,
                            autoTransferActiveCallToPcOnUnlock = prefs[Keys.AUTO_TRANSFER_ACTIVE_CALL_TO_PC]
                                ?: cur.autoTransferActiveCallToPcOnUnlock
                        )
                        _configFlow.value = loaded
                        appliedSnapshot = loaded
                    }
                }
                appliedSnapshot?.let { snap ->
                    persistSyncSnapshot(snap)
                    if (migratedZeroDataStore) {
                        persistMigratedReceptivity(snap.socialReceptivityScore)
                    }
                }
            }
        }
    }

    private fun resolveReceptivityZeroMigration(loadedScore: Int): Int {
        if (loadedScore != 0 || hasExplicitMutation.get()) return loadedScore
        if (!hasEvaluatedZeroReceptivityMigration.compareAndSet(false, true)) {
            return zeroMigratedToScore ?: loadedScore
        }
        val alreadyMigrated = runCatching {
            syncPrefs.getBoolean(KEY_ZERO_RECEPTIVITY_MIGRATED, false)
        }.getOrDefault(false)
        if (alreadyMigrated) {
            zeroMigratedToScore = loadedScore
            return loadedScore
        }

        val hasDismissals = runCatching {
            JarvisAutonomousDatabase.getInstance(appContext).hasAnyCompanionDismissalHistory()
        }.getOrDefault(true)
        runCatching {
            syncPrefs.edit().putBoolean(KEY_ZERO_RECEPTIVITY_MIGRATED, true).apply()
        }
        val resolved = if (!hasDismissals) {
            UserPersonalizationConfig.DEFAULT_SOCIAL_RECEPTIVITY_SCORE
        } else {
            loadedScore
        }
        zeroMigratedToScore = resolved
        return resolved
    }

    private fun resolveV17LowReceptivityMigration(loadedScore: Int): Int {
        if (loadedScore !in 1..39 || hasExplicitMutation.get()) return loadedScore
        val alreadyRecalibrated = runCatching {
            syncPrefs.getBoolean(KEY_V17_RECEPTIVITY_RECALIBRATED, false)
        }.getOrDefault(false)
        if (alreadyRecalibrated) return loadedScore
        runCatching {
            syncPrefs.edit()
                .putBoolean(KEY_V17_RECEPTIVITY_RECALIBRATED, true)
                .putLong(KEY_RECEPTIVITY_UPDATED_AT_MS, System.currentTimeMillis())
                .apply()
        }
        return UserPersonalizationConfig.DEFAULT_SOCIAL_RECEPTIVITY_SCORE
    }

    private suspend fun persistMigratedReceptivity(score: Int) {
        val safeScore = score.coerceIn(0, 100)
        pendingWrites.incrementAndGet()
        try {
            persistMutex.withLock {
                runCatching {
                    syncPrefs.edit()
                        .putInt("phase4_social_receptivity_score", safeScore)
                        .putBoolean(KEY_ZERO_RECEPTIVITY_MIGRATED, true)
                        .putBoolean(KEY_V17_RECEPTIVITY_RECALIBRATED, true)
                        .putLong(KEY_RECEPTIVITY_UPDATED_AT_MS, System.currentTimeMillis())
                        .apply()
                }
                runCatching {
                    appContext.jarvisAutoReplyDataStore.edit { prefs ->
                        prefs[Keys.SOCIAL_RECEPTIVITY_SCORE] = safeScore
                    }
                }
            }
        } finally {
            pendingWrites.decrementAndGet()
        }
    }

    private fun loadSyncSnapshot(): UserPersonalizationConfig {
        return try {
            val hasExplicitWhitelist = syncPrefs.getBoolean("whitelisted_packages_explicit_v3", false)
            val savedPackages = syncPrefs.getStringSet("whitelisted_packages", null)
            val resolvedPackages: Set<String> = if (hasExplicitWhitelist && savedPackages != null) {
                HashSet(savedPackages)
            } else {
                // Opt-in by default: 0 messaging apps enabled until the user selects apps manually
                emptySet()
            }
            val savedAliases = syncPrefs.getStringSet("self_aliases", null)
            UserPersonalizationConfig(
                userName = syncPrefs.getString("user_name", "")?.trim() ?: "",
                userHonorific = syncPrefs.getString("user_honorific", "")?.trim() ?: "",
                assistantName = migrateLegacyAssistantName(syncPrefs.getString("assistant_name", "Jovin")) ?: "Jovin",
                selfAliases = if (savedAliases != null) HashSet(savedAliases) else emptySet(),
                autoReplyEnabled = syncPrefs.getBoolean("auto_reply_enabled", false),
                messagingMode = MessagingAutoReplyMode.fromWire(syncPrefs.getString("messaging_mode", "full_autonomous")),
                whitelistedPackages = resolvedPackages,
                voiceOverrideActive = syncPrefs.getBoolean("voice_override_active", false),
                voiceOverrideReason = syncPrefs.getString("voice_override_reason", "") ?: "",
                voiceOverrideUpdatedAtMs = syncPrefs.getLong("voice_override_updated_at", 0L),
                quietHoursEnabled = syncPrefs.getBoolean("quiet_hours_enabled", false),
                quietHoursStartHour = syncPrefs.getInt("quiet_hours_start_hour", 23).coerceIn(0, 23),
                quietHoursEndHour = syncPrefs.getInt("quiet_hours_end_hour", 7).coerceIn(0, 23),
                customBusyMessage = syncPrefs.getString("custom_busy_message", "") ?: "",
                availabilityStatus = AvailabilityStatus.fromWire(syncPrefs.getString("availability_status", "busy")),
                returnTimeNote = syncPrefs.getString("return_time_note", "") ?: "",
                burstDebounceSeconds = syncPrefs.getInt("burst_debounce_seconds", 5).coerceIn(2, 12),
                naturalDelayEnabled = syncPrefs.getBoolean("natural_delay_enabled", true),
                confidenceThreshold = syncPrefs.getFloat("confidence_threshold", 0.78f).coerceIn(0.55f, 0.95f),
                proactiveTalkBriefingEnabled = syncPrefs.getBoolean("proactive_talk_briefing_enabled", true),
                postReplyNotificationEnabled = syncPrefs.getBoolean("post_reply_notification_enabled", true),
                hideReplyTextOnLockscreen = syncPrefs.getBoolean("hide_reply_text_on_lockscreen", true),
                sensorFusedAwarenessEnabled = syncPrefs.getBoolean("sensor_fused_awareness_enabled", true),
                mediaReelsHandlingMode = MediaReelsHandlingMode.fromWire(
                    syncPrefs.getString("media_reels_handling_mode", MediaReelsHandlingMode.IGNORE.wireValue)
                ),
                maxTurnsPerSenderWindow = syncPrefs.getInt("max_turns_per_sender_window", 8).coerceIn(1, 8),
                turnCapWindowMinutes = syncPrefs.getInt("turn_cap_window_minutes", 15).coerceIn(5, 60),
                proactiveVoiceRemindersEnabled = syncPrefs.getBoolean("proactive_voice_reminders_enabled", true),
                proactiveReminderLeadMinutes = if (syncPrefs.getInt("proactive_reminder_lead_minutes", 0) >= 5) 5 else 0,
                companionMode = AutonomousCompanionMode.fromWire(
                    syncPrefs.getString("phase4_companion_mode", AutonomousCompanionMode.ALIVE.wireValue)
                ),
                publicSpeakerGuardEnabled = syncPrefs.getBoolean("phase4_public_speaker_guard", true),
                companionIdleWindowMinutes = syncPrefs.getInt("phase4_companion_idle_window_min", 90).coerceIn(15, 360),
                socialReceptivityScore = syncPrefs.getInt(
                    "phase4_social_receptivity_score",
                    UserPersonalizationConfig.DEFAULT_SOCIAL_RECEPTIVITY_SCORE
                ).coerceIn(0, 100),
                companionBackoffUntilMs = syncPrefs.getLong("phase4_companion_backoff_until_ms", 0L),
                companionMutedUntilMs = syncPrefs.getLong("phase4_companion_muted_until_ms", 0L),
                dailyProactiveSpokenCount = syncPrefs.getInt("phase4_daily_proactive_spoken_count", 0).coerceAtLeast(0),
                dailyProactiveCountDate = syncPrefs.getString("phase4_daily_proactive_count_date", "") ?: "",
                liveVoiceHyperAwarenessEnabled = syncPrefs.getBoolean("phase4_live_voice_hyper_awareness", true),
                thinkingPauseExtensionEnabled = syncPrefs.getBoolean("phase4_thinking_pause_extension", true),
                antiSelfEchoShieldEnabled = syncPrefs.getBoolean("phase4_anti_self_echo_shield", true),
                ambientWeatherCity = syncPrefs.getString("v5_ambient_weather_city", "")?.trim() ?: "",
                autoTransferActiveCallToPcOnUnlock = syncPrefs.getBoolean("v75_auto_transfer_active_call_to_pc_on_unlock", false)
            )
        } catch (_: Exception) {
            UserPersonalizationConfig()
        }
    }

    private fun persistSyncSnapshot(cfg: UserPersonalizationConfig, markWhitelistExplicit: Boolean = false) {
        try {
            val editor = syncPrefs.edit()
                .putString("user_name", cfg.userName)
                .putString("user_honorific", cfg.userHonorific)
                .putString("assistant_name", cfg.assistantName)
                .putStringSet("self_aliases", HashSet(cfg.selfAliases))
                .putBoolean("auto_reply_enabled", cfg.autoReplyEnabled)
                .putString("messaging_mode", cfg.messagingMode.wireValue)
                .putStringSet("whitelisted_packages", HashSet(cfg.whitelistedPackages))
                .putBoolean("voice_override_active", cfg.voiceOverrideActive)
                .putString("voice_override_reason", cfg.voiceOverrideReason)
                .putLong("voice_override_updated_at", cfg.voiceOverrideUpdatedAtMs)
                .putBoolean("quiet_hours_enabled", cfg.quietHoursEnabled)
                .putInt("quiet_hours_start_hour", cfg.quietHoursStartHour.coerceIn(0, 23))
                .putInt("quiet_hours_end_hour", cfg.quietHoursEndHour.coerceIn(0, 23))
                .putString("custom_busy_message", cfg.customBusyMessage)
                .putString("availability_status", cfg.availabilityStatus.wireValue)
                .putString("return_time_note", cfg.returnTimeNote)
                .putInt("burst_debounce_seconds", cfg.burstDebounceSeconds.coerceIn(2, 12))
                .putBoolean("natural_delay_enabled", cfg.naturalDelayEnabled)
                .putFloat("confidence_threshold", cfg.confidenceThreshold.coerceIn(0.55f, 0.95f))
                .putBoolean("proactive_talk_briefing_enabled", cfg.proactiveTalkBriefingEnabled)
                .putBoolean("post_reply_notification_enabled", cfg.postReplyNotificationEnabled)
                .putBoolean("hide_reply_text_on_lockscreen", cfg.hideReplyTextOnLockscreen)
                .putBoolean("sensor_fused_awareness_enabled", cfg.sensorFusedAwarenessEnabled)
                .putString("media_reels_handling_mode", cfg.mediaReelsHandlingMode.wireValue)
                .putInt("max_turns_per_sender_window", cfg.maxTurnsPerSenderWindow.coerceIn(1, 8))
                .putInt("turn_cap_window_minutes", cfg.turnCapWindowMinutes.coerceIn(5, 60))
                .putBoolean("proactive_voice_reminders_enabled", cfg.proactiveVoiceRemindersEnabled)
                .putInt("proactive_reminder_lead_minutes", if (cfg.proactiveReminderLeadMinutes >= 5) 5 else 0)
                .putString("phase4_companion_mode", cfg.companionMode.wireValue)
                .putBoolean("phase4_public_speaker_guard", cfg.publicSpeakerGuardEnabled)
                .putInt("phase4_companion_idle_window_min", cfg.companionIdleWindowMinutes.coerceIn(15, 360))
                .putInt("phase4_social_receptivity_score", cfg.socialReceptivityScore.coerceIn(0, 100))
                .putLong("phase4_companion_backoff_until_ms", cfg.companionBackoffUntilMs)
                .putLong("phase4_companion_muted_until_ms", cfg.companionMutedUntilMs)
                .putInt("phase4_daily_proactive_spoken_count", cfg.dailyProactiveSpokenCount.coerceAtLeast(0))
                .putString("phase4_daily_proactive_count_date", cfg.dailyProactiveCountDate)
                .putBoolean("phase4_live_voice_hyper_awareness", cfg.liveVoiceHyperAwarenessEnabled)
                .putBoolean("phase4_thinking_pause_extension", cfg.thinkingPauseExtensionEnabled)
                .putBoolean("phase4_anti_self_echo_shield", cfg.antiSelfEchoShieldEnabled)
                .putString("v5_ambient_weather_city", cfg.ambientWeatherCity)
                .putBoolean("v75_auto_transfer_active_call_to_pc_on_unlock", cfg.autoTransferActiveCallToPcOnUnlock)
            if (markWhitelistExplicit) {
                editor.putBoolean("whitelisted_packages_explicit_v3", true)
            }
            editor.apply()
        } catch (_: Exception) {
        }
    }

    fun updateIdentity(userName: String?, userHonorific: String?, assistantName: String?) {
        val nextCfg = synchronized(stateLock) {
            hasExplicitMutation.set(true)
            pendingWrites.incrementAndGet()
            val cur = _configFlow.value
            val nextName = userName?.trim() ?: cur.userName
            val nextHon = userHonorific?.trim() ?: cur.userHonorific
            val nextAssistant = assistantName?.trim()?.ifEmpty { "Jovin" } ?: cur.assistantName
            cur.copy(
                userName = nextName,
                userHonorific = nextHon,
                assistantName = nextAssistant
            ).also { _configFlow.value = it }
        }
        scope.launch {
            try {
                persistMutex.withLock {
                    persistSyncSnapshot(nextCfg)
                    appContext.jarvisAutoReplyDataStore.edit { prefs ->
                        prefs[Keys.USER_NAME] = nextCfg.userName
                        prefs[Keys.USER_HONORIFIC] = nextCfg.userHonorific
                        prefs[Keys.ASSISTANT_NAME] = nextCfg.assistantName
                    }
                    runCatching {
                        com.jarvis.assistant.hyperawareness.SelfIdentityManifestRepository.syncCreatorFromProfile(
                            appContext,
                            nextCfg.userName
                        )
                    }
                }
            } finally {
                pendingWrites.decrementAndGet()
            }
        }
    }

    fun updateAutoTransferActiveCallToPcOnUnlock(enabled: Boolean) {
        val nextCfg = synchronized(stateLock) {
            hasExplicitMutation.set(true)
            pendingWrites.incrementAndGet()
            _configFlow.value.copy(autoTransferActiveCallToPcOnUnlock = enabled).also { _configFlow.value = it }
        }
        scope.launch {
            try {
                persistMutex.withLock {
                    persistSyncSnapshot(nextCfg)
                    appContext.jarvisAutoReplyDataStore.edit { prefs ->
                        prefs[Keys.AUTO_TRANSFER_ACTIVE_CALL_TO_PC] = enabled
                    }
                }
            } finally {
                pendingWrites.decrementAndGet()
            }
        }
    }

    fun updateAmbientWeatherCity(city: String) {
        val cleanCity = city.trim().take(64)
        val nextCfg = synchronized(stateLock) {
            hasExplicitMutation.set(true)
            pendingWrites.incrementAndGet()
            _configFlow.value.copy(ambientWeatherCity = cleanCity).also { _configFlow.value = it }
        }
        scope.launch {
            try {
                persistMutex.withLock {
                    persistSyncSnapshot(nextCfg)
                    appContext.jarvisAutoReplyDataStore.edit { prefs ->
                        prefs[Keys.AMBIENT_WEATHER_CITY] = cleanCity
                    }
                }
            } finally {
                pendingWrites.decrementAndGet()
            }
        }
    }

    fun updateSelfAliases(aliases: Collection<String>) {
        val cleaned = aliases
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toCollection(LinkedHashSet())
        val nextCfg = synchronized(stateLock) {
            hasExplicitMutation.set(true)
            pendingWrites.incrementAndGet()
            _configFlow.value.copy(selfAliases = cleaned).also { _configFlow.value = it }
        }
        scope.launch {
            try {
                persistMutex.withLock {
                    persistSyncSnapshot(nextCfg)
                    appContext.jarvisAutoReplyDataStore.edit { prefs ->
                        prefs[Keys.SELF_ALIASES] = cleaned
                    }
                }
            } finally {
                pendingWrites.decrementAndGet()
            }
        }
    }

    fun updateAutoReplySettings(
        quietHoursEnabled: Boolean? = null,
        quietHoursStartHour: Int? = null,
        quietHoursEndHour: Int? = null,
        customBusyMessage: String? = null,
        availabilityStatus: AvailabilityStatus? = null,
        returnTimeNote: String? = null,
        burstDebounceSeconds: Int? = null,
        naturalDelayEnabled: Boolean? = null,
        confidenceThreshold: Float? = null,
        proactiveTalkBriefingEnabled: Boolean? = null,
        postReplyNotificationEnabled: Boolean? = null,
        hideReplyTextOnLockscreen: Boolean? = null,
        sensorFusedAwarenessEnabled: Boolean? = null,
        mediaReelsHandlingMode: MediaReelsHandlingMode? = null,
        maxTurnsPerSenderWindow: Int? = null,
        turnCapWindowMinutes: Int? = null,
        proactiveVoiceRemindersEnabled: Boolean? = null,
        proactiveReminderLeadMinutes: Int? = null
    ) {
        var statusChanged = false
        var previousStatusForBriefing: AvailabilityStatus? = null
        val nextCfg = synchronized(stateLock) {
            hasExplicitMutation.set(true)
            pendingWrites.incrementAndGet()
            val cur = _configFlow.value
            previousStatusForBriefing = cur.availabilityStatus
            val nextQuiet = quietHoursEnabled ?: cur.quietHoursEnabled
            val nextStart = (quietHoursStartHour ?: cur.quietHoursStartHour).coerceIn(0, 23)
            val nextEnd = (quietHoursEndHour ?: cur.quietHoursEndHour).coerceIn(0, 23)
            val nextBusy = customBusyMessage?.trim() ?: cur.customBusyMessage
            val nextStatus = availabilityStatus ?: cur.availabilityStatus
            statusChanged = (availabilityStatus != null && availabilityStatus != cur.availabilityStatus)
            val nextReturn = returnTimeNote?.trim() ?: cur.returnTimeNote
            val nextDebounce = (burstDebounceSeconds ?: cur.burstDebounceSeconds).coerceIn(2, 12)
            val nextNaturalDelay = naturalDelayEnabled ?: cur.naturalDelayEnabled
            val nextThreshold = (confidenceThreshold ?: cur.confidenceThreshold).coerceIn(0.55f, 0.95f)
            val nextProactiveBriefing = proactiveTalkBriefingEnabled ?: cur.proactiveTalkBriefingEnabled
            val nextPostReplyNotif = postReplyNotificationEnabled ?: cur.postReplyNotificationEnabled
            val nextHideLockscreen = hideReplyTextOnLockscreen ?: cur.hideReplyTextOnLockscreen
            val nextSensorAware = sensorFusedAwarenessEnabled ?: cur.sensorFusedAwarenessEnabled
            val nextMediaMode = mediaReelsHandlingMode ?: cur.mediaReelsHandlingMode
            val nextMaxTurns = (maxTurnsPerSenderWindow ?: cur.maxTurnsPerSenderWindow).coerceIn(1, 8)
            val nextTurnWindowMin = (turnCapWindowMinutes ?: cur.turnCapWindowMinutes).coerceIn(5, 60)
            val nextProactiveReminders = proactiveVoiceRemindersEnabled ?: cur.proactiveVoiceRemindersEnabled
            val nextLeadMinutes = if ((proactiveReminderLeadMinutes ?: cur.proactiveReminderLeadMinutes) >= 5) 5 else 0

            cur.copy(
                quietHoursEnabled = nextQuiet,
                quietHoursStartHour = nextStart,
                quietHoursEndHour = nextEnd,
                customBusyMessage = nextBusy,
                availabilityStatus = nextStatus,
                returnTimeNote = nextReturn,
                burstDebounceSeconds = nextDebounce,
                naturalDelayEnabled = nextNaturalDelay,
                confidenceThreshold = nextThreshold,
                proactiveTalkBriefingEnabled = nextProactiveBriefing,
                postReplyNotificationEnabled = nextPostReplyNotif,
                hideReplyTextOnLockscreen = nextHideLockscreen,
                sensorFusedAwarenessEnabled = nextSensorAware,
                mediaReelsHandlingMode = nextMediaMode,
                maxTurnsPerSenderWindow = nextMaxTurns,
                turnCapWindowMinutes = nextTurnWindowMin,
                proactiveVoiceRemindersEnabled = nextProactiveReminders,
                proactiveReminderLeadMinutes = nextLeadMinutes
            ).also { _configFlow.value = it }
        }
        if (statusChanged) {
            AutoReplyGuardrailEngine.resetAllTurnCapsForStatusChange()
            val prev = previousStatusForBriefing
            val next = nextCfg.availabilityStatus
            scope.launch {
                runCatching {
                    com.jarvis.assistant.hyperawareness.ProactiveBriefingManager.onAvailabilityTransition(
                        context = appContext,
                        previousStatus = prev,
                        newStatus = next
                    )
                }
            }
        }
        scope.launch {
            try {
                persistMutex.withLock {
                    persistSyncSnapshot(nextCfg)
                    appContext.jarvisAutoReplyDataStore.edit { prefs ->
                        prefs[Keys.QUIET_HOURS_ENABLED] = nextCfg.quietHoursEnabled
                        prefs[Keys.QUIET_HOURS_START_HOUR] = nextCfg.quietHoursStartHour
                        prefs[Keys.QUIET_HOURS_END_HOUR] = nextCfg.quietHoursEndHour
                        prefs[Keys.CUSTOM_BUSY_MESSAGE] = nextCfg.customBusyMessage
                        prefs[Keys.AVAILABILITY_STATUS] = nextCfg.availabilityStatus.wireValue
                        prefs[Keys.RETURN_TIME_NOTE] = nextCfg.returnTimeNote
                        prefs[Keys.BURST_DEBOUNCE_SECONDS] = nextCfg.burstDebounceSeconds
                        prefs[Keys.NATURAL_DELAY_ENABLED] = nextCfg.naturalDelayEnabled
                        prefs[Keys.CONFIDENCE_THRESHOLD] = nextCfg.confidenceThreshold
                        prefs[Keys.PROACTIVE_TALK_BRIEFING_ENABLED] = nextCfg.proactiveTalkBriefingEnabled
                        prefs[Keys.POST_REPLY_NOTIFICATION_ENABLED] = nextCfg.postReplyNotificationEnabled
                        prefs[Keys.HIDE_REPLY_TEXT_ON_LOCKSCREEN] = nextCfg.hideReplyTextOnLockscreen
                        prefs[Keys.SENSOR_FUSED_AWARENESS_ENABLED] = nextCfg.sensorFusedAwarenessEnabled
                        prefs[Keys.MEDIA_REELS_HANDLING_MODE] = nextCfg.mediaReelsHandlingMode.wireValue
                        prefs[Keys.MAX_TURNS_PER_SENDER_WINDOW] = nextCfg.maxTurnsPerSenderWindow
                        prefs[Keys.TURN_CAP_WINDOW_MINUTES] = nextCfg.turnCapWindowMinutes
                        prefs[Keys.PROACTIVE_VOICE_REMINDERS_ENABLED] = nextCfg.proactiveVoiceRemindersEnabled
                        prefs[Keys.PROACTIVE_REMINDER_LEAD_MINUTES] = nextCfg.proactiveReminderLeadMinutes
                    }
                }
            } finally {
                pendingWrites.decrementAndGet()
            }
        }
    }

    fun updateAutoReplyControls(
        autoReplyEnabled: Boolean? = null,
        messagingMode: MessagingAutoReplyMode? = null,
        whitelistedPackages: Set<String>? = null
    ) {
        val shouldClearOverride = (autoReplyEnabled == false)
        val markWhitelistExplicit = whitelistedPackages != null
        val nextCfg = synchronized(stateLock) {
            hasExplicitMutation.set(true)
            pendingWrites.incrementAndGet()
            val cur = _configFlow.value
            val nextAutoReply = autoReplyEnabled ?: cur.autoReplyEnabled
            val nextMode = messagingMode ?: cur.messagingMode
            val nextWhitelist = whitelistedPackages ?: cur.whitelistedPackages
            val nextOverride = if (shouldClearOverride) false else cur.voiceOverrideActive
            cur.copy(
                autoReplyEnabled = nextAutoReply,
                messagingMode = nextMode,
                whitelistedPackages = nextWhitelist,
                voiceOverrideActive = nextOverride
            ).also { _configFlow.value = it }
        }
        scope.launch {
            try {
                persistMutex.withLock {
                    persistSyncSnapshot(nextCfg, markWhitelistExplicit = markWhitelistExplicit)
                    appContext.jarvisAutoReplyDataStore.edit { prefs ->
                        prefs[Keys.AUTO_REPLY_ENABLED] = nextCfg.autoReplyEnabled
                        prefs[Keys.MESSAGING_MODE] = nextCfg.messagingMode.wireValue
                        prefs[Keys.WHITELISTED_PACKAGES] = nextCfg.whitelistedPackages
                        if (shouldClearOverride) {
                            prefs[Keys.VOICE_OVERRIDE_ACTIVE] = false
                            prefs[Keys.VOICE_OVERRIDE_REASON] = ""
                        }
                    }
                }
            } finally {
                pendingWrites.decrementAndGet()
            }
        }
    }

    fun setVoiceOverride(active: Boolean, reason: String = "") {
        val now = System.currentTimeMillis()
        val nextCfg = synchronized(stateLock) {
            hasExplicitMutation.set(true)
            pendingWrites.incrementAndGet()
            _configFlow.value.copy(
                voiceOverrideActive = active,
                voiceOverrideReason = if (active) reason else "",
                voiceOverrideUpdatedAtMs = now
            ).also { _configFlow.value = it }
        }
        scope.launch {
            try {
                persistMutex.withLock {
                    persistSyncSnapshot(nextCfg)
                    appContext.jarvisAutoReplyDataStore.edit { prefs ->
                        prefs[Keys.VOICE_OVERRIDE_ACTIVE] = active
                        prefs[Keys.VOICE_OVERRIDE_REASON] = if (active) reason else ""
                        prefs[Keys.VOICE_OVERRIDE_UPDATED_AT] = now.toString()
                    }
                }
            } finally {
                pendingWrites.decrementAndGet()
            }
        }
    }

    fun updatePhase4CompanionSettings(
        companionMode: AutonomousCompanionMode? = null,
        publicSpeakerGuardEnabled: Boolean? = null,
        companionIdleWindowMinutes: Int? = null,
        socialReceptivityScore: Int? = null,
        companionBackoffUntilMs: Long? = null,
        companionMutedUntilMs: Long? = null,
        dailyProactiveSpokenCount: Int? = null,
        dailyProactiveCountDate: String? = null,
        liveVoiceHyperAwarenessEnabled: Boolean? = null,
        thinkingPauseExtensionEnabled: Boolean? = null,
        antiSelfEchoShieldEnabled: Boolean? = null
    ) {
        val nextCfg = synchronized(stateLock) {
            hasExplicitMutation.set(true)
            pendingWrites.incrementAndGet()
            val cur = _configFlow.value
            cur.copy(
                companionMode = companionMode ?: cur.companionMode,
                publicSpeakerGuardEnabled = publicSpeakerGuardEnabled ?: cur.publicSpeakerGuardEnabled,
                companionIdleWindowMinutes = (companionIdleWindowMinutes ?: cur.companionIdleWindowMinutes).coerceIn(15, 360),
                socialReceptivityScore = (socialReceptivityScore ?: cur.socialReceptivityScore).coerceIn(0, 100),
                companionBackoffUntilMs = companionBackoffUntilMs ?: cur.companionBackoffUntilMs,
                companionMutedUntilMs = companionMutedUntilMs ?: cur.companionMutedUntilMs,
                dailyProactiveSpokenCount = (dailyProactiveSpokenCount ?: cur.dailyProactiveSpokenCount).coerceAtLeast(0),
                dailyProactiveCountDate = dailyProactiveCountDate ?: cur.dailyProactiveCountDate,
                liveVoiceHyperAwarenessEnabled = liveVoiceHyperAwarenessEnabled ?: cur.liveVoiceHyperAwarenessEnabled,
                thinkingPauseExtensionEnabled = thinkingPauseExtensionEnabled ?: cur.thinkingPauseExtensionEnabled,
                antiSelfEchoShieldEnabled = antiSelfEchoShieldEnabled ?: cur.antiSelfEchoShieldEnabled
            ).also { _configFlow.value = it }
        }
        val scoreChanged = socialReceptivityScore != null
        val nowMs = System.currentTimeMillis()
        if (scoreChanged) {
            receptivityUpdatedAtOverrideForTesting = null
        }
        scope.launch {
            try {
                persistMutex.withLock {
                    persistSyncSnapshot(nextCfg)
                    if (scoreChanged) {
                        runCatching {
                            syncPrefs.edit()
                                .putLong(KEY_RECEPTIVITY_UPDATED_AT_MS, nowMs)
                                .putBoolean(KEY_V17_RECEPTIVITY_RECALIBRATED, true)
                                .apply()
                        }
                    }
                    appContext.jarvisAutoReplyDataStore.edit { prefs ->
                        prefs[Keys.COMPANION_MODE] = nextCfg.companionMode.wireValue
                        prefs[Keys.PUBLIC_SPEAKER_GUARD_ENABLED] = nextCfg.publicSpeakerGuardEnabled
                        prefs[Keys.COMPANION_IDLE_WINDOW_MINUTES] = nextCfg.companionIdleWindowMinutes
                        prefs[Keys.SOCIAL_RECEPTIVITY_SCORE] = nextCfg.socialReceptivityScore
                        prefs[Keys.COMPANION_BACKOFF_UNTIL_MS] = nextCfg.companionBackoffUntilMs
                        prefs[Keys.COMPANION_MUTED_UNTIL_MS] = nextCfg.companionMutedUntilMs
                        prefs[Keys.DAILY_PROACTIVE_SPOKEN_COUNT] = nextCfg.dailyProactiveSpokenCount
                        prefs[Keys.DAILY_PROACTIVE_COUNT_DATE] = nextCfg.dailyProactiveCountDate
                        prefs[Keys.LIVE_VOICE_HYPER_AWARENESS_ENABLED] = nextCfg.liveVoiceHyperAwarenessEnabled
                        prefs[Keys.THINKING_PAUSE_EXTENSION_ENABLED] = nextCfg.thinkingPauseExtensionEnabled
                        prefs[Keys.ANTI_SELF_ECHO_SHIELD_ENABLED] = nextCfg.antiSelfEchoShieldEnabled
                    }
                }
            } finally {
                pendingWrites.decrementAndGet()
            }
        }
    }

    /**
     * V3 Live Hotfix #1 — Passive Receptivity Homeostasis Recovery.
     * Gently recovers `socialReceptivityScore` at +5/hour toward baseline 70 when no
     * explicit "chup/stop" backoff is active, preventing permanent starvation after
     * casual passive ignores. Enforces soft floor 25 outside explicit backoff.
     */
    fun applyPassiveReceptivityRecovery(nowMs: Long = System.currentTimeMillis()): Int {
        val cfg = currentConfig
        if (cfg.companionBackoffUntilMs > nowMs) {
            return cfg.socialReceptivityScore
        }
        val lastUpdatedAt = receptivityUpdatedAtOverrideForTesting ?: runCatching {
            syncPrefs.getLong(KEY_RECEPTIVITY_UPDATED_AT_MS, 0L)
        }.getOrDefault(0L)
        if (lastUpdatedAt <= 0L) {
            runCatching {
                syncPrefs.edit().putLong(KEY_RECEPTIVITY_UPDATED_AT_MS, nowMs).apply()
            }
            return cfg.socialReceptivityScore
        }
        if (nowMs <= lastUpdatedAt) {
            return cfg.socialReceptivityScore
        }
        val baseline = UserPersonalizationConfig.DEFAULT_SOCIAL_RECEPTIVITY_SCORE
        if (cfg.socialReceptivityScore >= baseline) {
            return cfg.socialReceptivityScore
        }
        val elapsedHours = (nowMs - lastUpdatedAt).toDouble() / 3_600_000.0
        val gained = (elapsedHours * RECEPTIVITY_RECOVERY_PER_HOUR).toInt()
        val withRecovery = (cfg.socialReceptivityScore + gained).coerceAtMost(baseline)
        val target = if (elapsedHours >= 1.0 && withRecovery < SOFT_RECEPTIVITY_FLOOR) {
            SOFT_RECEPTIVITY_FLOOR
        } else {
            withRecovery
        }
        if (target > cfg.socialReceptivityScore) {
            updatePhase4CompanionSettings(socialReceptivityScore = target)
            receptivityUpdatedAtOverrideForTesting = null
            runCatching {
                syncPrefs.edit().putLong(KEY_RECEPTIVITY_UPDATED_AT_MS, nowMs).apply()
            }
            return target
        }
        return cfg.socialReceptivityScore
    }

    /**
     * V3 Live Hotfix #1 — Resets SocialReceptivityScore back to baseline 70 and clears
     * active companion backoff (invoked by "Reset Emotion State" in Diagnostics).
     */
    fun resetSocialReceptivityToDefault(nowMs: Long = System.currentTimeMillis()) {
        receptivityUpdatedAtOverrideForTesting = null
        updatePhase4CompanionSettings(
            socialReceptivityScore = UserPersonalizationConfig.DEFAULT_SOCIAL_RECEPTIVITY_SCORE,
            companionBackoffUntilMs = 0L
        )
        runCatching {
            syncPrefs.edit()
                .putLong(KEY_RECEPTIVITY_UPDATED_AT_MS, nowMs)
                .putBoolean(KEY_V17_RECEPTIVITY_RECALIBRATED, true)
                .apply()
        }
    }

    fun setReceptivityLastUpdatedAtForTesting(timestampMs: Long) {
        receptivityUpdatedAtOverrideForTesting = timestampMs
        runCatching {
            syncPrefs.edit().putLong(KEY_RECEPTIVITY_UPDATED_AT_MS, timestampMs).apply()
        }
    }

    suspend fun resetToDefaults() {
        val defaults = UserPersonalizationConfig()
        hasEvaluatedZeroReceptivityMigration.set(false)
        zeroMigratedToScore = null
        receptivityUpdatedAtOverrideForTesting = null
        synchronized(stateLock) {
            hasExplicitMutation.set(true)
            pendingWrites.incrementAndGet()
            _configFlow.value = defaults
        }
        withContext(Dispatchers.IO) {
            try {
                persistMutex.withLock {
                    runCatching {
                        syncPrefs.edit()
                            .clear()
                            .putBoolean(KEY_V17_RECEPTIVITY_RECALIBRATED, true)
                            .commit()
                    }
                    runCatching { appContext.jarvisAutoReplyDataStore.edit { it.clear() } }
                }
            } finally {
                pendingWrites.decrementAndGet()
            }
        }
    }

    /**
     * Synchronous Day-0 fresh-start reset used by `JarvisFreshStartWiper`.
     * Immediately resets StateFlow + syncPrefs to clean Day-0 defaults (empty userName,
     * assistantName="JARVIS", socialReceptivity=70) and asynchronously clears DataStore.
     */
    fun resetForFreshDay0Sync() {
        synchronized(stateLock) {
            hasExplicitMutation.set(true)
            _configFlow.value = UserPersonalizationConfig()
            pendingWrites.incrementAndGet()
        }
        runCatching {
            syncPrefs.edit()
                .clear()
                .putBoolean(KEY_V17_RECEPTIVITY_RECALIBRATED, true)
                .putInt("phase4_social_receptivity_score", UserPersonalizationConfig.DEFAULT_SOCIAL_RECEPTIVITY_SCORE)
                .commit()
        }
        scope.launch {
            try {
                persistMutex.withLock {
                    runCatching { appContext.jarvisAutoReplyDataStore.edit { it.clear() } }
                }
            } finally {
                pendingWrites.decrementAndGet()
            }
        }
    }

    companion object {
        private const val SYNC_PREFS_NAME = "jarvis_autoreply_sync_prefs_v1"
        private const val KEY_ZERO_RECEPTIVITY_MIGRATED = "phase4_zero_receptivity_migrated_v1"
        private const val KEY_JOVIN_NAME_MIGRATED = "wave5c2_jovin_name_migrated_v1"
        internal const val KEY_V17_RECEPTIVITY_RECALIBRATED = "v17_receptivity_recalibrated"
        internal const val KEY_RECEPTIVITY_UPDATED_AT_MS = "phase4_social_receptivity_updated_at_ms"
        const val SOFT_RECEPTIVITY_FLOOR = 25
        const val RECEPTIVITY_RECOVERY_PER_HOUR = 5.0

        @Volatile
        private var INSTANCE: UserConfigRepository? = null

        /**
         * Pure JVM-testable migration: converts legacy default `"JARVIS"`/`"Jarvis"` to `"Jovin"`
         * while preserving any other custom user-chosen assistant name untouched.
         */
        @JvmStatic
        fun migrateLegacyAssistantName(rawName: String?): String? {
            val trimmed = rawName?.trim() ?: return null
            if (trimmed.isEmpty()) return "Jovin"
            return if (trimmed.equals("JARVIS", ignoreCase = true)) "Jovin" else trimmed
        }

        /**
         * One-time safe upgrade migration replacing saved `"JARVIS"`/`"Jarvis"` with `"Jovin"`
         * in SharedPreferences while preserving custom user-chosen names.
         */
        @JvmStatic
        fun runOneTimeJovinNameMigration(context: Context): Boolean {
            return runCatching {
                val prefs = context.applicationContext.getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE)
                if (prefs.getBoolean(KEY_JOVIN_NAME_MIGRATED, false)) return@runCatching false
                val existing = prefs.getString("assistant_name", null)
                val migrated = migrateLegacyAssistantName(existing)
                val editor = prefs.edit().putBoolean(KEY_JOVIN_NAME_MIGRATED, true)
                var changed = false
                if (existing != null && migrated != null && existing != migrated) {
                    editor.putString("assistant_name", migrated)
                    changed = true
                }
                editor.apply()
                changed
            }.getOrDefault(false)
        }

        /**
         * One-time SQLite v16 -> v17 upgrade recalibration (Hotfix #1):
         * If an upgraded install was stuck with `socialReceptivityScore < 40`, gently
         * recalibrate it once to 70 and stamp `v17_receptivity_recalibrated = true`.
         */
        @JvmStatic
        fun runOneTimeV17ReceptivityRecalibrationOnUpgrade(context: Context): Boolean {
            val appCtx = context.applicationContext
            return runCatching {
                val prefs = appCtx.getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE)
                if (prefs.getBoolean(KEY_V17_RECEPTIVITY_RECALIBRATED, false)) {
                    return@runCatching false
                }
                val currentScore = prefs.getInt(
                    "phase4_social_receptivity_score",
                    UserPersonalizationConfig.DEFAULT_SOCIAL_RECEPTIVITY_SCORE
                )
                val nowMs = System.currentTimeMillis()
                val editor = prefs.edit()
                    .putBoolean(KEY_V17_RECEPTIVITY_RECALIBRATED, true)
                    .putLong(KEY_RECEPTIVITY_UPDATED_AT_MS, nowMs)
                val recalibrated = if (currentScore < 40) {
                    editor
                        .putInt(
                            "phase4_social_receptivity_score",
                            UserPersonalizationConfig.DEFAULT_SOCIAL_RECEPTIVITY_SCORE
                        )
                        .putLong("phase4_companion_backoff_until_ms", 0L)
                    true
                } else {
                    false
                }
                editor.apply()
                if (recalibrated) {
                    INSTANCE?.updatePhase4CompanionSettings(
                        socialReceptivityScore = UserPersonalizationConfig.DEFAULT_SOCIAL_RECEPTIVITY_SCORE,
                        companionBackoffUntilMs = 0L
                    )
                }
                recalibrated
            }.getOrDefault(false)
        }

        @JvmStatic
        fun getInstance(context: Context): UserConfigRepository {
            val appCtx = context.applicationContext
            val existing = INSTANCE
            if (existing != null && existing.appContext === appCtx) {
                return existing
            }
            return synchronized(this) {
                val cur = INSTANCE
                if (cur != null && cur.appContext === appCtx) {
                    cur
                } else {
                    cur?.scope?.cancel()
                    UserConfigRepository(appCtx).also {
                        INSTANCE = it
                    }
                }
            }
        }
    }
}
