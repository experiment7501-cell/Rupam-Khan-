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

data class UserPersonalizationConfig(
    val userName: String = "Rupam",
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
    val whitelistedPackages: Set<String> = DEFAULT_WHITELISTED_PACKAGES,
    val voiceOverrideActive: Boolean = false,
    val voiceOverrideReason: String = "",
    val voiceOverrideUpdatedAtMs: Long = 0L
) {
    /**
     * Formatted user address combining {{USER_NAME}} and {{HONORIFIC}} cleanly.
     * E.g. "Rupam Sir", "Rupam Bhai", or "Rupam" if honorific is empty/None.
     */
    val formattedUserTitle: String
        get() {
            val cleanName = userName.trim().ifEmpty { "User" }
            val cleanHon = userHonorific.trim()
            return if (cleanHon.isEmpty() || cleanHon.equals("None", ignoreCase = true)) {
                cleanName
            } else {
                "$cleanName $cleanHon"
            }
        }

    /**
     * Hindi transliteration of common default names/honorifics for natural Devanagari TTS output.
     */
    val formattedHindiUserTitle: String
        get() {
            val cleanName = userName.trim().ifEmpty { "यूज़र" }
            val hindiName = if (cleanName.equals("Rupam", ignoreCase = true)) "रुपम" else cleanName
            val cleanHon = userHonorific.trim()
            val hindiHon = when {
                cleanHon.isEmpty() || cleanHon.equals("None", ignoreCase = true) -> ""
                cleanHon.equals("Sir", ignoreCase = true) -> "सर"
                cleanHon.equals("Ma'am", ignoreCase = true) || cleanHon.equals("Mam", ignoreCase = true) -> "मैम"
                cleanHon.equals("Bhai", ignoreCase = true) -> "भाई"
                else -> cleanHon
            }
            return if (hindiHon.isEmpty()) hindiName else "$hindiName $hindiHon"
        }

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
            put("effectiveAutoPilotActive", effectiveAutoPilotActive)
            put("effectiveCallAssistantActive", effectiveCallAssistantActive)
            put("effectiveMessagingMode", effectiveMessagingMode.wireValue)
            put("sampleOpeningGreeting", buildOpeningCallGreeting("hi-IN"))
            put("sampleClosingMessage", buildPoliteCallClosing("hi-IN"))
        }
    }

    /**
     * Dynamically injects {{USER_NAME}}, {{HONORIFIC}}, and {{ASSISTANT_NAME}} into the initial
     * call greeting. By default starts in Hindi/Hinglish as configured by the user, then auto-switches
     * on the caller's first utterance.
     */
    fun buildOpeningCallGreeting(languageCode: String = "hi-IN"): String {
        val lang = languageCode.lowercase()
        val assistantLabel = assistantName.trim().ifEmpty { "JARVIS" }
        val hindiAssistant = if (assistantLabel.equals("JARVIS", ignoreCase = true)) "जार्विस" else assistantLabel
        val bengaliAssistant = if (assistantLabel.equals("JARVIS", ignoreCase = true)) "জার্ভিস" else assistantLabel
        return when {
            lang.startsWith("bn") ->
                "নমস্কার, আমি $bengaliAssistant বলছি, $formattedUserTitle-এর পার্সোনাল অ্যাসিস্ট্যান্ট। উনি এখন একটু ব্যস্ত আছেন—বলুন, আমি কীভাবে সাহায্য করতে পারি?"
            lang.startsWith("en") ->
                "Hello! This is $assistantLabel, $formattedUserTitle's personal assistant. They're unavailable at the moment—how may I help you?"
            else ->
                "नमस्ते, मैं $hindiAssistant बोल रहा हूँ, $formattedHindiUserTitle का पर्सनल असिस्टेंट। वे अभी थोड़ा व्यस्त हैं—बताइए, मैं आपकी क्या मदद कर सकता हूँ?"
        }
    }

    /**
     * Mandatory polite call wrap-up in the caller's detected language before disconnecting.
     */
    fun buildPoliteCallClosing(languageCode: String = "hi-IN"): String {
        val lang = languageCode.lowercase()
        return when {
            lang.startsWith("bn") ->
                "নিশ্চয়ই, আমি আপনার পুরো কথাটা $formattedUserTitle-কে এক্ষুনি জানিয়ে দিচ্ছি। উনি ফ্রি হলেই আপনাকে কল ব্যাক করবেন। ভালো থাকবেন!"
            lang.startsWith("mr") ->
                "नक्कीच, मी तुमचा निरोप $formattedUserTitle यांना लगेच कळवतो, ते मोकळे होताच तुम्हाला कॉल करतील. धन्यवाद!"
            lang.startsWith("ta") ->
                "நிச்சயமாக, $formattedUserTitle வந்ததும் நான் உடனடியாகத் தெரிவிக்கிறேன், அவர் உங்களைத் திரும்ப அழைத்துப் பேசுவார். நன்றி!"
            lang.startsWith("te") ->
                "తప్పకుండా, $formattedUserTitle రాగానే నేను వెంటనే తెలియజేస్తాను, వారు మీకు తిరిగి కాల్ చేసి మాట్లాడతారు. ధన్యవాదాలు!"
            lang.startsWith("en") ->
                "Of course, I'll pass this right along to $formattedUserTitle, and they'll get back to you as soon as they're free. Take care!"
            else ->
                "जी बिल्कुल, मैं आपकी पूरी बात अभी $formattedHindiUserTitle तक पहुँचा दूँगा, वे फ्री होते ही आपसे संपर्क कर लेंगे। अपना ध्यान रखिए, नमस्कार!"
        }
    }

    /**
     * Proactive return briefing announcement (strictly zero text summary; direct audio playback offer).
     */
    fun buildReturnBriefingPrompt(callerDisplay: String, unbriefedCount: Int = 1): String {
        val cleanCaller = callerDisplay.trim().ifEmpty { "Unknown Caller" }
        return if (unbriefedCount > 1) {
            "वेलकम बैक $formattedHindiUserTitle, आपकी अनुपस्थिति में $cleanCaller सहित $unbriefedCount कॉल आए थे। क्या मैं कॉल रिकॉर्डिंग चला दूँ?"
        } else {
            "वेलकम बैक $formattedHindiUserTitle, आपकी अनुपस्थिति में $cleanCaller का कॉल आया था। क्या मैं कॉल रिकॉर्डिंग चला दूँ?"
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

        val DEFAULT_WHITELISTED_PACKAGES: Set<String> = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.instagram.android",
            "com.instagram.lite",
            "com.facebook.katana",
            "com.facebook.orca",
            "com.facebook.mlite",
            "com.facebook.lite",
            "org.telegram.messenger",
            "org.thunderdog.challegram",
            "org.telegram.plus",
            "org.telegram.messenger.web",
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "org.thoughtcrime.securesms",
            "com.snapchat.android",
            "com.linkedin.android"
        )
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
                val rawWhitelist = prefs[Keys.WHITELISTED_PACKAGES]
                    ?: _configFlow.value.whitelistedPackages
                val migratedWhitelist = migrateMessagingPackagesIfNeeded(rawWhitelist)
                val loaded = UserPersonalizationConfig(
                    userName = prefs[Keys.USER_NAME]?.trim()?.ifEmpty { "Rupam" } ?: _configFlow.value.userName,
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
                    whitelistedPackages = migratedWhitelist,
                    voiceOverrideActive = prefs[Keys.VOICE_OVERRIDE_ACTIVE] ?: _configFlow.value.voiceOverrideActive,
                    voiceOverrideReason = prefs[Keys.VOICE_OVERRIDE_REASON] ?: _configFlow.value.voiceOverrideReason,
                    voiceOverrideUpdatedAtMs = prefs[Keys.VOICE_OVERRIDE_UPDATED_AT]?.toLongOrNull()
                        ?: _configFlow.value.voiceOverrideUpdatedAtMs
                )
                _configFlow.value = loaded
                persistSyncSnapshot(loaded)
                if (migratedWhitelist != rawWhitelist) {
                    appContext.jarvisAutoPilotDataStore.edit { editPrefs ->
                        editPrefs[Keys.WHITELISTED_PACKAGES] = migratedWhitelist
                    }
                }
            }
        }
    }

    private fun migrateMessagingPackagesIfNeeded(existing: Set<String>): Set<String> {
        if (syncPrefs.getBoolean("migrated_messaging_apps_v2", false)) {
            return existing
        }
        val merged = HashSet(existing)
        merged.addAll(UserPersonalizationConfig.NEWLY_ADDED_MESSAGING_PACKAGES_V2)
        syncPrefs.edit().putBoolean("migrated_messaging_apps_v2", true).apply()
        return merged
    }

    private fun loadSyncSnapshot(): UserPersonalizationConfig {
        return try {
            val savedPackages = syncPrefs.getStringSet("whitelisted_packages", null)
            val resolvedPackages = if (savedPackages != null && savedPackages.isNotEmpty()) {
                migrateMessagingPackagesIfNeeded(HashSet(savedPackages))
            } else {
                UserPersonalizationConfig.DEFAULT_WHITELISTED_PACKAGES
            }
            val savedVip = syncPrefs.getStringSet("vip_excluded_numbers", null)
            val savedAliases = syncPrefs.getStringSet("self_aliases", null)
            UserPersonalizationConfig(
                userName = syncPrefs.getString("user_name", "Rupam")?.trim()?.ifEmpty { "Rupam" } ?: "Rupam",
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
                voiceOverrideUpdatedAtMs = syncPrefs.getLong("voice_override_updated_at", 0L)
            )
        } catch (_: Exception) {
            UserPersonalizationConfig()
        }
    }

    private fun persistSyncSnapshot(cfg: UserPersonalizationConfig) {
        try {
            syncPrefs.edit()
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
                .apply()
        } catch (_: Exception) {
        }
    }

    fun updateIdentity(userName: String?, userHonorific: String?, assistantName: String?) {
        val nextName = userName?.trim()?.ifEmpty { "Rupam" } ?: _configFlow.value.userName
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
        persistSyncSnapshot(nextCfg)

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
