package com.jarvis.assistant.autopilot

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.jarvis.assistant.data.CallingMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private val Context.jarvisAutoPilotDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "jarvis_autopilot_user_config_v1"
)

enum class MessagingAutoPilotMode(val wireValue: String) {
    ASK_BEFORE_REPLYING("ask_before_replying"),
    FULL_AUTONOMOUS("full_autonomous");

    companion object {
        fun fromWire(raw: String?): MessagingAutoPilotMode {
            return if (raw.equals("ask_before_replying", ignoreCase = true)) {
                ASK_BEFORE_REPLYING
            } else {
                FULL_AUTONOMOUS
            }
        }
    }
}

enum class CallAudioProfile(
    val wireValue: String,
    val displayLabel: String,
    val shortLabel: String,
    val description: String
) {
    MEDIA_AEC_BYPASS(
        wireValue = "media_aec_bypass",
        displayLabel = "Profile A · AEC Bypass (Media)",
        shortLabel = "AEC Bypass",
        description = "Routes JARVIS speech via Media stream over built-in speakerphone so OEM echo cancellers do not mute JARVIS to the remote caller."
    ),
    ASSISTANT_SPEECH(
        wireValue = "assistant_speech",
        displayLabel = "Profile B · Assistant Speech",
        shortLabel = "Assistant",
        description = "Routes JARVIS speech via Android Assistant usage over built-in speakerphone for devices that throttle Media during calls."
    ),
    VOICE_COMMUNICATION(
        wireValue = "voice_communication",
        displayLabel = "Profile C · Voice Comm",
        shortLabel = "Voice Comm",
        description = "Standard Voice Communication stream for handsets with permissive telephony mixing."
    );

    companion object {
        fun fromWire(raw: String?): CallAudioProfile {
            val clean = raw?.trim()?.lowercase() ?: ""
            return entries.firstOrNull { it.wireValue == clean || it.name.equals(clean, ignoreCase = true) }
                ?: MEDIA_AEC_BYPASS
        }
    }
}

data class MonitoredMessagingAppSpec(
    val packageName: String,
    val displayName: String
)

data class UserPersonalizationConfig(
    val userName: String = "",
    val userHonorific: String = "Sir",
    val assistantName: String = "JARVIS",
    val selfAliases: Set<String> = emptySet(),
    val autoPilotEnabled: Boolean = false,
    val messagingMode: MessagingAutoPilotMode = MessagingAutoPilotMode.FULL_AUTONOMOUS,
    val callAssistantEnabled: Boolean = false,
    val callingMode: CallingMode = CallingMode.FULL_AI_ASSISTANT,
    val pickupDelaySeconds: Int = 6,
    val callFilterMode: String = "all", // "all" | "unknown_only" | "contacts_only" | "vip_exclude"
    val vipExcludedNumbers: Set<String> = emptySet(),
    val companionPackage: String = DEFAULT_COMPANION_PACKAGE,
    val pairingToken: String = DEFAULT_PAIRING_TOKEN,
    val whitelistedPackages: Set<String> = emptySet(),
    val voiceOverrideActive: Boolean = false,
    val voiceOverrideReason: String = "",
    val voiceOverrideUpdatedAtMs: Long = 0L,
    val callAudioProfile: CallAudioProfile = CallAudioProfile.MEDIA_AEC_BYPASS,
    val callSpeakerVolumePercent: Int = 90,
    val forceSpeakerOverBluetooth: Boolean = true,
    val outgoingPickupFallbackSeconds: Int = 8,
    val quietHoursEnabled: Boolean = false,
    val quietHoursStartHour: Int = 23,
    val quietHoursEndHour: Int = 7,
    val customBusyMessage: String = ""
) {
    /**
     * Formatted user address combining {{USER_NAME}} and {{HONORIFIC}} cleanly.
     * Until the user shares or configures their own name, strictly resolves to "Sir" (never "User Sir").
     */
    val formattedUserTitle: String
        get() {
            val cleanName = userName.trim()
            val cleanHon = userHonorific.trim()
            val effectiveHon = if (cleanHon.isEmpty() || cleanHon.equals("None", ignoreCase = true)) "" else cleanHon
            if (cleanName.isEmpty()) {
                return effectiveHon.ifEmpty { "Sir" }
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

    val effectiveAutoPilotActive: Boolean
        get() = voiceOverrideActive || autoPilotEnabled

    val effectiveCallAssistantActive: Boolean
        get() = voiceOverrideActive || callAssistantEnabled

    val effectiveMessagingMode: MessagingAutoPilotMode
        get() = if (voiceOverrideActive) {
            MessagingAutoPilotMode.FULL_AUTONOMOUS
        } else {
            messagingMode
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
            put("autoPilotEnabled", autoPilotEnabled)
            put("messagingMode", messagingMode.wireValue)
            put("callAssistantEnabled", callAssistantEnabled)
            put("callingMode", callingMode.wireValue)
            put("pickupDelaySeconds", pickupDelaySeconds.coerceIn(3, 15))
            put("callFilterMode", callFilterMode)
            put("vipExcludedNumbers", JSONArray(vipExcludedNumbers.toList()))
            put("companionPackage", companionPackage)
            put("pairingToken", pairingToken)
            put("whitelistedPackages", JSONArray(whitelistedPackages.toList()))
            put("voiceOverrideActive", voiceOverrideActive)
            put("voiceOverrideReason", voiceOverrideReason)
            put("voiceOverrideUpdatedAtMs", voiceOverrideUpdatedAtMs)
            put("callAudioProfile", callAudioProfile.wireValue)
            put("callSpeakerVolumePercent", callSpeakerVolumePercent.coerceIn(50, 100))
            put("forceSpeakerOverBluetooth", forceSpeakerOverBluetooth)
            put("outgoingPickupFallbackSeconds", outgoingPickupFallbackSeconds.coerceIn(4, 20))
            put("quietHoursEnabled", quietHoursEnabled)
            put("quietHoursStartHour", quietHoursStartHour.coerceIn(0, 23))
            put("quietHoursEndHour", quietHoursEndHour.coerceIn(0, 23))
            put("customBusyMessage", customBusyMessage)
            put("effectiveAutoPilotActive", effectiveAutoPilotActive)
            put("effectiveCallAssistantActive", effectiveCallAssistantActive)
            put("effectiveMessagingMode", effectiveMessagingMode.wireValue)
            put("sampleOpeningGreeting", buildOpeningCallGreeting("hi-IN"))
            put("sampleClosingMessage", buildPoliteCallClosing("hi-IN"))
        }
    }

    /**
     * Dynamically injects {{USER_NAME}}, {{HONORIFIC}}, and {{ASSISTANT_NAME}} into the initial
     * call greeting in strictly Roman-script Hinglish, Benglish, or English.
     */
    fun buildOpeningCallGreeting(languageCode: String = "hi-IN"): String {
        val lang = languageCode.lowercase()
        val assistantLabel = assistantName.trim().ifEmpty { "JARVIS" }
        return when {
            lang.startsWith("bn") ->
                "Nomoshkar, ami $assistantLabel bolchi, $formattedUserTitle-er personal assistant. Uni ekhon ektu busy achen—bolun, ami ki bhabe shahajjo korte pari?"
            lang.startsWith("en") ->
                "Hello! This is $assistantLabel, $formattedUserTitle's personal assistant. They're unavailable at the moment—how may I help you?"
            else ->
                "Namaste, main $assistantLabel bol raha hoon, $formattedUserTitle ka personal assistant. Woh abhi thoda busy hain—bataiye, main aapki kya madad kar sakta hoon?"
        }
    }

    /**
     * Mandatory polite call wrap-up in strictly Hinglish, Benglish, or English before disconnecting.
     */
    fun buildPoliteCallClosing(languageCode: String = "hi-IN"): String {
        val lang = languageCode.lowercase()
        return when {
            lang.startsWith("bn") ->
                "Nishchoi, ami apnar puro kotha-ta $formattedUserTitle-ke ekhoni janiye dicchi. Uni free holei apnake call back korben. Bhalo thakben!"
            lang.startsWith("en") ->
                "Of course, I'll pass this right along to $formattedUserTitle, and they'll get back to you as soon as they're free. Take care!"
            else ->
                "Ji bilkul, main aapki poori baat abhi $formattedUserTitle tak pahuncha doonga, woh free hote hi aapse sampark kar lenge. Apna dhyan rakhiye, namaste!"
        }
    }

    /**
     * Proactive return briefing announcement in Hinglish (strictly Roman script).
     */
    fun buildReturnBriefingPrompt(callerDisplay: String, unbriefedCount: Int = 1): String {
        val cleanCaller = callerDisplay.trim().ifEmpty { "Unknown Caller" }
        return if (unbriefedCount > 1) {
            "Welcome back $formattedUserTitle, aapki absence mein $cleanCaller sahit $unbriefedCount calls aaye the. Kya main call recording chala doon?"
        } else {
            "Welcome back $formattedUserTitle, aapki absence mein $cleanCaller ka call aaya tha. Kya main call recording chala doon?"
        }
    }

    companion object {
        const val DEFAULT_COMPANION_PACKAGE = "com.rupam.jarvis.phone"
        const val DEFAULT_PAIRING_TOKEN = "JARVIS_RUPAM_BRIDGE_2026"

        val VALID_CALL_FILTER_MODES: Set<String> = setOf(
            "all",
            "unknown_only",
            "contacts_only",
            "vip_exclude"
        )

        fun normalizeCallFilterMode(raw: String?): String {
            val clean = raw?.trim()?.lowercase() ?: "all"
            return if (VALID_CALL_FILTER_MODES.contains(clean)) clean else "all"
        }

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
        val AUTO_PILOT_ENABLED = booleanPreferencesKey("auto_pilot_enabled")
        val MESSAGING_MODE = stringPreferencesKey("messaging_mode")
        val CALL_ASSISTANT_ENABLED = booleanPreferencesKey("call_assistant_enabled")
        val CALLING_MODE = stringPreferencesKey("calling_mode")
        val PICKUP_DELAY_SECONDS = intPreferencesKey("pickup_delay_seconds")
        val CALL_FILTER_MODE = stringPreferencesKey("call_filter_mode")
        val VIP_EXCLUDED_NUMBERS = stringSetPreferencesKey("vip_excluded_numbers")
        val COMPANION_PACKAGE = stringPreferencesKey("companion_package")
        val PAIRING_TOKEN = stringPreferencesKey("pairing_token")
        val WHITELISTED_PACKAGES = stringSetPreferencesKey("whitelisted_packages")
        val VOICE_OVERRIDE_ACTIVE = booleanPreferencesKey("voice_override_active")
        val VOICE_OVERRIDE_REASON = stringPreferencesKey("voice_override_reason")
        val VOICE_OVERRIDE_UPDATED_AT = stringPreferencesKey("voice_override_updated_at")
        val CALL_AUDIO_PROFILE = stringPreferencesKey("call_audio_profile")
        val CALL_SPEAKER_VOLUME_PCT = intPreferencesKey("call_speaker_volume_pct")
        val FORCE_SPEAKER_OVER_BT = booleanPreferencesKey("force_speaker_over_bt")
        val OUTGOING_PICKUP_FALLBACK_SEC = intPreferencesKey("outgoing_pickup_fallback_sec")
        val QUIET_HOURS_ENABLED = booleanPreferencesKey("quiet_hours_enabled")
        val QUIET_HOURS_START_HOUR = intPreferencesKey("quiet_hours_start_hour")
        val QUIET_HOURS_END_HOUR = intPreferencesKey("quiet_hours_end_hour")
        val CUSTOM_BUSY_MESSAGE = stringPreferencesKey("custom_busy_message")
    }

    private val syncPrefs = appContext.getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE)

    private val _configFlow = MutableStateFlow(loadSyncSnapshot())
    val configFlow: StateFlow<UserPersonalizationConfig> = _configFlow.asStateFlow()

    val currentConfig: UserPersonalizationConfig
        get() = _configFlow.value

    init {
        scope.launch {
            appContext.jarvisAutoPilotDataStore.data.collectLatest { prefs ->
                val hasDataStoreValues = prefs.asMap().isNotEmpty()
                if (!hasDataStoreValues) {
                    return@collectLatest
                }
                val loadedWhitelist = prefs[Keys.WHITELISTED_PACKAGES]
                    ?: _configFlow.value.whitelistedPackages
                val loaded = UserPersonalizationConfig(
                    userName = prefs[Keys.USER_NAME]?.trim() ?: _configFlow.value.userName,
                    userHonorific = prefs[Keys.USER_HONORIFIC]?.trim() ?: _configFlow.value.userHonorific,
                    assistantName = prefs[Keys.ASSISTANT_NAME]?.trim()?.ifEmpty { "JARVIS" } ?: _configFlow.value.assistantName,
                    selfAliases = prefs[Keys.SELF_ALIASES] ?: _configFlow.value.selfAliases,
                    autoPilotEnabled = prefs[Keys.AUTO_PILOT_ENABLED] ?: _configFlow.value.autoPilotEnabled,
                    messagingMode = prefs[Keys.MESSAGING_MODE]?.let { MessagingAutoPilotMode.fromWire(it) }
                        ?: _configFlow.value.messagingMode,
                    callAssistantEnabled = prefs[Keys.CALL_ASSISTANT_ENABLED] ?: _configFlow.value.callAssistantEnabled,
                    callingMode = prefs[Keys.CALLING_MODE]?.let { CallingMode.fromWire(it) }
                        ?: _configFlow.value.callingMode,
                    pickupDelaySeconds = (prefs[Keys.PICKUP_DELAY_SECONDS] ?: _configFlow.value.pickupDelaySeconds).coerceIn(3, 15),
                    callFilterMode = UserPersonalizationConfig.normalizeCallFilterMode(
                        prefs[Keys.CALL_FILTER_MODE] ?: _configFlow.value.callFilterMode
                    ),
                    vipExcludedNumbers = prefs[Keys.VIP_EXCLUDED_NUMBERS] ?: _configFlow.value.vipExcludedNumbers,
                    companionPackage = prefs[Keys.COMPANION_PACKAGE]?.trim()?.ifEmpty {
                        UserPersonalizationConfig.DEFAULT_COMPANION_PACKAGE
                    } ?: _configFlow.value.companionPackage,
                    pairingToken = prefs[Keys.PAIRING_TOKEN]?.trim()?.ifEmpty {
                        UserPersonalizationConfig.DEFAULT_PAIRING_TOKEN
                    } ?: _configFlow.value.pairingToken,
                    whitelistedPackages = loadedWhitelist,
                    voiceOverrideActive = prefs[Keys.VOICE_OVERRIDE_ACTIVE] ?: _configFlow.value.voiceOverrideActive,
                    voiceOverrideReason = prefs[Keys.VOICE_OVERRIDE_REASON] ?: _configFlow.value.voiceOverrideReason,
                    voiceOverrideUpdatedAtMs = prefs[Keys.VOICE_OVERRIDE_UPDATED_AT]?.toLongOrNull()
                        ?: _configFlow.value.voiceOverrideUpdatedAtMs,
                    callAudioProfile = prefs[Keys.CALL_AUDIO_PROFILE]?.let { CallAudioProfile.fromWire(it) }
                        ?: _configFlow.value.callAudioProfile,
                    callSpeakerVolumePercent = (prefs[Keys.CALL_SPEAKER_VOLUME_PCT]
                        ?: _configFlow.value.callSpeakerVolumePercent).coerceIn(50, 100),
                    forceSpeakerOverBluetooth = prefs[Keys.FORCE_SPEAKER_OVER_BT]
                        ?: _configFlow.value.forceSpeakerOverBluetooth,
                    outgoingPickupFallbackSeconds = (prefs[Keys.OUTGOING_PICKUP_FALLBACK_SEC]
                        ?: _configFlow.value.outgoingPickupFallbackSeconds).coerceIn(4, 20),
                    quietHoursEnabled = prefs[Keys.QUIET_HOURS_ENABLED]
                        ?: _configFlow.value.quietHoursEnabled,
                    quietHoursStartHour = (prefs[Keys.QUIET_HOURS_START_HOUR]
                        ?: _configFlow.value.quietHoursStartHour).coerceIn(0, 23),
                    quietHoursEndHour = (prefs[Keys.QUIET_HOURS_END_HOUR]
                        ?: _configFlow.value.quietHoursEndHour).coerceIn(0, 23),
                    customBusyMessage = prefs[Keys.CUSTOM_BUSY_MESSAGE]
                        ?: _configFlow.value.customBusyMessage
                )
                _configFlow.value = loaded
                persistSyncSnapshot(loaded)
            }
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
            val savedVip = syncPrefs.getStringSet("vip_excluded_numbers", null)
            val savedAliases = syncPrefs.getStringSet("self_aliases", null)
            UserPersonalizationConfig(
                userName = syncPrefs.getString("user_name", "")?.trim() ?: "",
                userHonorific = syncPrefs.getString("user_honorific", "Sir")?.trim() ?: "Sir",
                assistantName = syncPrefs.getString("assistant_name", "JARVIS")?.trim()?.ifEmpty { "JARVIS" } ?: "JARVIS",
                selfAliases = if (savedAliases != null) HashSet(savedAliases) else emptySet(),
                autoPilotEnabled = syncPrefs.getBoolean("auto_pilot_enabled", false),
                messagingMode = MessagingAutoPilotMode.fromWire(syncPrefs.getString("messaging_mode", "full_autonomous")),
                callAssistantEnabled = syncPrefs.getBoolean("call_assistant_enabled", false),
                callingMode = CallingMode.fromWire(syncPrefs.getString("calling_mode", "full_ai_assistant")),
                pickupDelaySeconds = syncPrefs.getInt("pickup_delay_seconds", 6).coerceIn(3, 15),
                callFilterMode = UserPersonalizationConfig.normalizeCallFilterMode(
                    syncPrefs.getString("call_filter_mode", "all")
                ),
                vipExcludedNumbers = if (savedVip != null) HashSet(savedVip) else emptySet(),
                companionPackage = syncPrefs.getString(
                    "companion_package",
                    UserPersonalizationConfig.DEFAULT_COMPANION_PACKAGE
                )?.trim()?.ifEmpty { UserPersonalizationConfig.DEFAULT_COMPANION_PACKAGE }
                    ?: UserPersonalizationConfig.DEFAULT_COMPANION_PACKAGE,
                pairingToken = syncPrefs.getString(
                    "pairing_token",
                    UserPersonalizationConfig.DEFAULT_PAIRING_TOKEN
                )?.trim()?.ifEmpty { UserPersonalizationConfig.DEFAULT_PAIRING_TOKEN }
                    ?: UserPersonalizationConfig.DEFAULT_PAIRING_TOKEN,
                whitelistedPackages = resolvedPackages,
                voiceOverrideActive = syncPrefs.getBoolean("voice_override_active", false),
                voiceOverrideReason = syncPrefs.getString("voice_override_reason", "") ?: "",
                voiceOverrideUpdatedAtMs = syncPrefs.getLong("voice_override_updated_at", 0L),
                callAudioProfile = CallAudioProfile.fromWire(syncPrefs.getString("call_audio_profile", null)),
                callSpeakerVolumePercent = syncPrefs.getInt("call_speaker_volume_pct", 90).coerceIn(50, 100),
                forceSpeakerOverBluetooth = syncPrefs.getBoolean("force_speaker_over_bt", true),
                outgoingPickupFallbackSeconds = syncPrefs.getInt("outgoing_pickup_fallback_sec", 8).coerceIn(4, 20),
                quietHoursEnabled = syncPrefs.getBoolean("quiet_hours_enabled", false),
                quietHoursStartHour = syncPrefs.getInt("quiet_hours_start_hour", 23).coerceIn(0, 23),
                quietHoursEndHour = syncPrefs.getInt("quiet_hours_end_hour", 7).coerceIn(0, 23),
                customBusyMessage = syncPrefs.getString("custom_busy_message", "") ?: ""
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
                .putBoolean("auto_pilot_enabled", cfg.autoPilotEnabled)
                .putString("messaging_mode", cfg.messagingMode.wireValue)
                .putBoolean("call_assistant_enabled", cfg.callAssistantEnabled)
                .putString("calling_mode", cfg.callingMode.wireValue)
                .putInt("pickup_delay_seconds", cfg.pickupDelaySeconds.coerceIn(3, 15))
                .putString("call_filter_mode", cfg.callFilterMode)
                .putStringSet("vip_excluded_numbers", HashSet(cfg.vipExcludedNumbers))
                .putString("companion_package", cfg.companionPackage)
                .putString("pairing_token", cfg.pairingToken)
                .putStringSet("whitelisted_packages", HashSet(cfg.whitelistedPackages))
                .putBoolean("voice_override_active", cfg.voiceOverrideActive)
                .putString("voice_override_reason", cfg.voiceOverrideReason)
                .putLong("voice_override_updated_at", cfg.voiceOverrideUpdatedAtMs)
                .putString("call_audio_profile", cfg.callAudioProfile.wireValue)
                .putInt("call_speaker_volume_pct", cfg.callSpeakerVolumePercent.coerceIn(50, 100))
                .putBoolean("force_speaker_over_bt", cfg.forceSpeakerOverBluetooth)
                .putInt("outgoing_pickup_fallback_sec", cfg.outgoingPickupFallbackSeconds.coerceIn(4, 20))
                .putBoolean("quiet_hours_enabled", cfg.quietHoursEnabled)
                .putInt("quiet_hours_start_hour", cfg.quietHoursStartHour.coerceIn(0, 23))
                .putInt("quiet_hours_end_hour", cfg.quietHoursEndHour.coerceIn(0, 23))
                .putString("custom_busy_message", cfg.customBusyMessage)
            if (markWhitelistExplicit) {
                editor.putBoolean("whitelisted_packages_explicit_v3", true)
            }
            editor.apply()
        } catch (_: Exception) {
        }
    }

    fun updateIdentity(userName: String?, userHonorific: String?, assistantName: String?) {
        val nextName = userName?.trim() ?: _configFlow.value.userName
        val nextHon = userHonorific?.trim() ?: _configFlow.value.userHonorific
        val nextAssistant = assistantName?.trim()?.ifEmpty { "JARVIS" } ?: _configFlow.value.assistantName
        val nextCfg = _configFlow.value.copy(
            userName = nextName,
            userHonorific = nextHon,
            assistantName = nextAssistant
        )
        _configFlow.value = nextCfg
        persistSyncSnapshot(nextCfg)
        scope.launch {
            appContext.jarvisAutoPilotDataStore.edit { prefs ->
                prefs[Keys.USER_NAME] = nextName
                prefs[Keys.USER_HONORIFIC] = nextHon
                prefs[Keys.ASSISTANT_NAME] = nextAssistant
            }
        }
    }

    fun updateSelfAliases(aliases: Collection<String>) {
        val cleaned = aliases
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toCollection(LinkedHashSet())
        val nextCfg = _configFlow.value.copy(selfAliases = cleaned)
        _configFlow.value = nextCfg
        persistSyncSnapshot(nextCfg)
        scope.launch {
            appContext.jarvisAutoPilotDataStore.edit { prefs ->
                prefs[Keys.SELF_ALIASES] = cleaned
            }
        }
    }

    /**
     * Java-friendly 5-argument overload used by Capacitor plugins (`JarvisAndroidAutomationPlugin`, `JarvisPhoneBridgePlugin`).
     */
    fun updateAutoPilotControls(
        autoPilotEnabled: Boolean?,
        messagingMode: MessagingAutoPilotMode?,
        callAssistantEnabled: Boolean?,
        pickupDelaySeconds: Int?,
        whitelistedPackages: Set<String>?
    ) {
        updateAutoPilotControls(
            autoPilotEnabled = autoPilotEnabled,
            messagingMode = messagingMode,
            callAssistantEnabled = callAssistantEnabled,
            pickupDelaySeconds = pickupDelaySeconds,
            callFilterMode = null,
            vipExcludedNumbers = null,
            companionPackage = null,
            pairingToken = null,
            whitelistedPackages = whitelistedPackages
        )
    }

    /**
     * Updates JARVIS Phone bridge & call auto-answer filter settings (used by Capacitor plugins).
     */
    fun updateCallBridgeSettings(
        callFilterMode: String?,
        vipExcludedNumbers: Collection<String>?,
        companionPackage: String?,
        pairingToken: String?
    ) {
        updateAutoPilotControls(
            callFilterMode = callFilterMode,
            vipExcludedNumbers = vipExcludedNumbers?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet(),
            companionPackage = companionPackage,
            pairingToken = pairingToken
        )
    }

    fun setCallingMode(mode: CallingMode) {
        updateAutoPilotControls(callingMode = mode)
    }

    fun updateCallAudioSettings(
        callAudioProfile: CallAudioProfile? = null,
        callSpeakerVolumePercent: Int? = null,
        forceSpeakerOverBluetooth: Boolean? = null,
        outgoingPickupFallbackSeconds: Int? = null
    ) {
        val cur = _configFlow.value
        val nextProfile = callAudioProfile ?: cur.callAudioProfile
        val nextVol = (callSpeakerVolumePercent ?: cur.callSpeakerVolumePercent).coerceIn(50, 100)
        val nextForceBt = forceSpeakerOverBluetooth ?: cur.forceSpeakerOverBluetooth
        val nextFallbackSec = (outgoingPickupFallbackSeconds ?: cur.outgoingPickupFallbackSeconds).coerceIn(4, 20)
        val nextCfg = cur.copy(
            callAudioProfile = nextProfile,
            callSpeakerVolumePercent = nextVol,
            forceSpeakerOverBluetooth = nextForceBt,
            outgoingPickupFallbackSeconds = nextFallbackSec
        )
        _configFlow.value = nextCfg
        persistSyncSnapshot(nextCfg)
        scope.launch {
            appContext.jarvisAutoPilotDataStore.edit { prefs ->
                prefs[Keys.CALL_AUDIO_PROFILE] = nextProfile.wireValue
                prefs[Keys.CALL_SPEAKER_VOLUME_PCT] = nextVol
                prefs[Keys.FORCE_SPEAKER_OVER_BT] = nextForceBt
                prefs[Keys.OUTGOING_PICKUP_FALLBACK_SEC] = nextFallbackSec
            }
        }
    }

    fun updateAutoReplySettings(
        quietHoursEnabled: Boolean? = null,
        quietHoursStartHour: Int? = null,
        quietHoursEndHour: Int? = null,
        customBusyMessage: String? = null
    ) {
        val cur = _configFlow.value
        val nextQuiet = quietHoursEnabled ?: cur.quietHoursEnabled
        val nextStart = (quietHoursStartHour ?: cur.quietHoursStartHour).coerceIn(0, 23)
        val nextEnd = (quietHoursEndHour ?: cur.quietHoursEndHour).coerceIn(0, 23)
        val nextBusy = customBusyMessage?.trim() ?: cur.customBusyMessage
        val nextCfg = cur.copy(
            quietHoursEnabled = nextQuiet,
            quietHoursStartHour = nextStart,
            quietHoursEndHour = nextEnd,
            customBusyMessage = nextBusy
        )
        _configFlow.value = nextCfg
        persistSyncSnapshot(nextCfg)
        scope.launch {
            appContext.jarvisAutoPilotDataStore.edit { prefs ->
                prefs[Keys.QUIET_HOURS_ENABLED] = nextQuiet
                prefs[Keys.QUIET_HOURS_START_HOUR] = nextStart
                prefs[Keys.QUIET_HOURS_END_HOUR] = nextEnd
                prefs[Keys.CUSTOM_BUSY_MESSAGE] = nextBusy
            }
        }
    }

    fun updateAutoPilotControls(
        autoPilotEnabled: Boolean? = null,
        messagingMode: MessagingAutoPilotMode? = null,
        callAssistantEnabled: Boolean? = null,
        callingMode: CallingMode? = null,
        pickupDelaySeconds: Int? = null,
        callFilterMode: String? = null,
        vipExcludedNumbers: Set<String>? = null,
        companionPackage: String? = null,
        pairingToken: String? = null,
        whitelistedPackages: Set<String>? = null
    ) {
        val cur = _configFlow.value
        val nextAutoPilot = autoPilotEnabled ?: cur.autoPilotEnabled
        val nextMode = messagingMode ?: cur.messagingMode
        val nextCall = callAssistantEnabled ?: cur.callAssistantEnabled
        val nextCallingMode = callingMode ?: cur.callingMode
        val nextDelay = (pickupDelaySeconds ?: cur.pickupDelaySeconds).coerceIn(3, 15)
        val nextFilter = callFilterMode?.let { UserPersonalizationConfig.normalizeCallFilterMode(it) }
            ?: cur.callFilterMode
        val nextVip = vipExcludedNumbers ?: cur.vipExcludedNumbers
        val nextCompanionPkg = companionPackage?.trim()?.ifEmpty {
            UserPersonalizationConfig.DEFAULT_COMPANION_PACKAGE
        } ?: cur.companionPackage
        val nextToken = pairingToken?.trim()?.ifEmpty {
            UserPersonalizationConfig.DEFAULT_PAIRING_TOKEN
        } ?: cur.pairingToken
        val nextWhitelist = whitelistedPackages ?: cur.whitelistedPackages

        // If user explicitly toggles both OFF manually in UI, also clear active voice override
        val shouldClearOverride = (autoPilotEnabled == false && callAssistantEnabled == false)
        val nextOverride = if (shouldClearOverride) false else cur.voiceOverrideActive

        val nextCfg = cur.copy(
            autoPilotEnabled = nextAutoPilot,
            messagingMode = nextMode,
            callAssistantEnabled = nextCall,
            callingMode = nextCallingMode,
            pickupDelaySeconds = nextDelay,
            callFilterMode = nextFilter,
            vipExcludedNumbers = nextVip,
            companionPackage = nextCompanionPkg,
            pairingToken = nextToken,
            whitelistedPackages = nextWhitelist,
            voiceOverrideActive = nextOverride
        )
        _configFlow.value = nextCfg
        persistSyncSnapshot(nextCfg, markWhitelistExplicit = whitelistedPackages != null)

        scope.launch {
            appContext.jarvisAutoPilotDataStore.edit { prefs ->
                prefs[Keys.AUTO_PILOT_ENABLED] = nextAutoPilot
                prefs[Keys.MESSAGING_MODE] = nextMode.wireValue
                prefs[Keys.CALL_ASSISTANT_ENABLED] = nextCall
                prefs[Keys.CALLING_MODE] = nextCallingMode.wireValue
                prefs[Keys.PICKUP_DELAY_SECONDS] = nextDelay
                prefs[Keys.CALL_FILTER_MODE] = nextFilter
                prefs[Keys.VIP_EXCLUDED_NUMBERS] = nextVip
                prefs[Keys.COMPANION_PACKAGE] = nextCompanionPkg
                prefs[Keys.PAIRING_TOKEN] = nextToken
                prefs[Keys.WHITELISTED_PACKAGES] = nextWhitelist
                if (shouldClearOverride) {
                    prefs[Keys.VOICE_OVERRIDE_ACTIVE] = false
                    prefs[Keys.VOICE_OVERRIDE_REASON] = ""
                }
            }
        }
    }

    fun setVoiceOverride(active: Boolean, reason: String = "") {
        val now = System.currentTimeMillis()
        val cur = _configFlow.value
        val nextCfg = cur.copy(
            voiceOverrideActive = active,
            voiceOverrideReason = if (active) reason else "",
            voiceOverrideUpdatedAtMs = now
        )
        _configFlow.value = nextCfg
        persistSyncSnapshot(nextCfg)
        scope.launch {
            appContext.jarvisAutoPilotDataStore.edit { prefs ->
                prefs[Keys.VOICE_OVERRIDE_ACTIVE] = active
                prefs[Keys.VOICE_OVERRIDE_REASON] = if (active) reason else ""
                prefs[Keys.VOICE_OVERRIDE_UPDATED_AT] = now.toString()
            }
        }
    }

    suspend fun resetToDefaults() {
        val defaults = UserPersonalizationConfig()
        _configFlow.value = defaults
        try {
            syncPrefs.edit().clear().commit()
        } catch (_: Exception) {
        }
        try {
            appContext.jarvisAutoPilotDataStore.edit { it.clear() }
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val SYNC_PREFS_NAME = "jarvis_autopilot_sync_prefs_v1"
        @Volatile
        private var INSTANCE: UserConfigRepository? = null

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
