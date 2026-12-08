package com.jarvis.assistant.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.jarvis.assistant.autopilot.CallerIntelligencePipeline
import com.jarvis.assistant.ui.theme.JarvisHaptics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private val Context.jarvisCoreSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "jarvis_native_settings_v1"
)

/**
 * Single source of truth for JARVIS Native Settings backed by Jetpack DataStore.
 * Automatically mirrors Gemini API key & voice settings into `CallerIntelligencePipeline`
 * and updates `JarvisHaptics` runtime intensity without blocking the UI thread.
 */
class JarvisSettingsStore private constructor(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private object Keys {
        val LANGUAGE = stringPreferencesKey("language")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val GEMINI_API_KEY = stringPreferencesKey("gemini_api_key")
        val VOICE_ENGINE = stringPreferencesKey("voice_engine")
        val CALLING_MODE = stringPreferencesKey("calling_mode")
        val KEEP_AWAKE = booleanPreferencesKey("keep_awake")
        val ALL_TIME_BG_VOICE = booleanPreferencesKey("all_time_bg_voice")
        val WEB_SEARCH = booleanPreferencesKey("web_search")
        val HARDWARE_TOOLS = booleanPreferencesKey("hardware_tools")
        val MEMORY_ENABLED = booleanPreferencesKey("memory_enabled")
        val SPOKEN_REPLIES = booleanPreferencesKey("spoken_replies")
        val AUTO_SCREEN_VISION = booleanPreferencesKey("auto_screen_vision")
        val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val HAPTICS_INTENSITY = floatPreferencesKey("haptics_intensity")
        val PC_BRIDGE_URL = stringPreferencesKey("pc_bridge_url")
        val PC_BRIDGE_TOKEN = stringPreferencesKey("pc_bridge_token")
        val PC_BRIDGE_AUTO_CONNECT = booleanPreferencesKey("pc_bridge_auto_connect")
        val CONTACTS_SYNCED_AT = longPreferencesKey("contacts_synced_at")
        val LAST_AUTO_BACKUP_AT = longPreferencesKey("last_auto_backup_at")
        val MIGRATION_COMPLETED = booleanPreferencesKey("first_launch_migration_completed")
    }

    private val _settings = MutableStateFlow(
        JarvisSettings(
            geminiApiKey = CallerIntelligencePipeline.resolveConfiguredGeminiApiKey(appContext)
        )
    )
    val settings: StateFlow<JarvisSettings> = _settings.asStateFlow()

    val current: JarvisSettings
        get() = _settings.value

    init {
        scope.launch {
            appContext.jarvisCoreSettingsDataStore.data.collectLatest { prefs ->
                val storedKey = prefs[Keys.GEMINI_API_KEY]?.trim().orEmpty()
                val legacyKey = CallerIntelligencePipeline.resolveConfiguredGeminiApiKey(appContext)
                val resolvedKey = storedKey.ifEmpty { legacyKey }

                val loaded = JarvisSettings(
                    language = AssistantLanguage.fromWire(prefs[Keys.LANGUAGE]),
                    themeMode = JarvisThemeMode.fromWire(prefs[Keys.THEME_MODE] ?: "light"),
                    geminiApiKey = resolvedKey,
                    voiceEngine = VoiceEnginePreference.fromWire(prefs[Keys.VOICE_ENGINE]),
                    callingMode = CallingMode.fromWire(prefs[Keys.CALLING_MODE]),
                    keepAwake = prefs[Keys.KEEP_AWAKE] ?: true,
                    allTimeBgVoice = prefs[Keys.ALL_TIME_BG_VOICE] ?: true,
                    webSearchEnabled = prefs[Keys.WEB_SEARCH] ?: true,
                    hardwareToolsEnabled = prefs[Keys.HARDWARE_TOOLS] ?: true,
                    memoryEnabled = prefs[Keys.MEMORY_ENABLED] ?: true,
                    spokenRepliesEnabled = prefs[Keys.SPOKEN_REPLIES] ?: true,
                    autoScreenVisionEnabled = prefs[Keys.AUTO_SCREEN_VISION] ?: false,
                    hapticsEnabled = prefs[Keys.HAPTICS_ENABLED] ?: true,
                    hapticsIntensity = (prefs[Keys.HAPTICS_INTENSITY] ?: 0.72f).coerceIn(0.1f, 1.0f),
                    pcBridgeUrl = prefs[Keys.PC_BRIDGE_URL]?.trim()?.ifEmpty { "http://127.0.0.1:8765" }
                        ?: "http://127.0.0.1:8765",
                    pcBridgeToken = prefs[Keys.PC_BRIDGE_TOKEN]?.trim().orEmpty(),
                    pcBridgeAutoConnect = prefs[Keys.PC_BRIDGE_AUTO_CONNECT] ?: true,
                    contactsSyncedAtMs = prefs[Keys.CONTACTS_SYNCED_AT] ?: 0L,
                    lastAutoBackupAtMs = prefs[Keys.LAST_AUTO_BACKUP_AT] ?: 0L,
                    firstLaunchMigrationCompleted = prefs[Keys.MIGRATION_COMPLETED] ?: false
                )
                _settings.value = loaded
                applySideEffects(loaded)
            }
        }
    }

    private fun applySideEffects(s: JarvisSettings) {
        JarvisHaptics.updateConfig(s.hapticsEnabled, s.hapticsIntensity)
        CallerIntelligencePipeline.syncRuntimeCloudConfig(
            context = appContext,
            serverBaseUrl = null,
            geminiApiKey = s.geminiApiKey,
            voiceName = "Puck"
        )
    }

    fun update(transform: (JarvisSettings) -> JarvisSettings) {
        val next = transform(_settings.value).let {
            it.copy(
                geminiApiKey = it.geminiApiKey.trim(),
                hapticsIntensity = it.hapticsIntensity.coerceIn(0.1f, 1.0f),
                pcBridgeUrl = it.pcBridgeUrl.trim().ifEmpty { "http://127.0.0.1:8765" },
                pcBridgeToken = it.pcBridgeToken.trim()
            )
        }
        _settings.value = next
        applySideEffects(next)
        scope.launch {
            persist(next)
        }
    }

    suspend fun updateAndPersist(transform: (JarvisSettings) -> JarvisSettings): JarvisSettings {
        val next = transform(_settings.value).let {
            it.copy(
                geminiApiKey = it.geminiApiKey.trim(),
                hapticsIntensity = it.hapticsIntensity.coerceIn(0.1f, 1.0f),
                pcBridgeUrl = it.pcBridgeUrl.trim().ifEmpty { "http://127.0.0.1:8765" },
                pcBridgeToken = it.pcBridgeToken.trim()
            )
        }
        _settings.value = next
        applySideEffects(next)
        persist(next)
        return next
    }

    private suspend fun persist(s: JarvisSettings) {
        appContext.jarvisCoreSettingsDataStore.edit { prefs ->
            prefs[Keys.LANGUAGE] = s.language.wireValue
            prefs[Keys.THEME_MODE] = s.themeMode.wireValue
            prefs[Keys.GEMINI_API_KEY] = s.geminiApiKey
            prefs[Keys.VOICE_ENGINE] = s.voiceEngine.wireValue
            prefs[Keys.CALLING_MODE] = s.callingMode.wireValue
            prefs[Keys.KEEP_AWAKE] = s.keepAwake
            prefs[Keys.ALL_TIME_BG_VOICE] = s.allTimeBgVoice
            prefs[Keys.WEB_SEARCH] = s.webSearchEnabled
            prefs[Keys.HARDWARE_TOOLS] = s.hardwareToolsEnabled
            prefs[Keys.MEMORY_ENABLED] = s.memoryEnabled
            prefs[Keys.SPOKEN_REPLIES] = s.spokenRepliesEnabled
            prefs[Keys.AUTO_SCREEN_VISION] = s.autoScreenVisionEnabled
            prefs[Keys.HAPTICS_ENABLED] = s.hapticsEnabled
            prefs[Keys.HAPTICS_INTENSITY] = s.hapticsIntensity
            prefs[Keys.PC_BRIDGE_URL] = s.pcBridgeUrl
            prefs[Keys.PC_BRIDGE_TOKEN] = s.pcBridgeToken
            prefs[Keys.PC_BRIDGE_AUTO_CONNECT] = s.pcBridgeAutoConnect
            prefs[Keys.CONTACTS_SYNCED_AT] = s.contactsSyncedAtMs
            prefs[Keys.LAST_AUTO_BACKUP_AT] = s.lastAutoBackupAtMs
            prefs[Keys.MIGRATION_COMPLETED] = s.firstLaunchMigrationCompleted
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: JarvisSettingsStore? = null

        fun getInstance(context: Context): JarvisSettingsStore {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: JarvisSettingsStore(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }
    }
}
