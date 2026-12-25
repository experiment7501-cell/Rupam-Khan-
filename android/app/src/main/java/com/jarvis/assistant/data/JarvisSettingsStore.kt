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
import com.jarvis.assistant.autoreply.CallerIntelligencePipeline
import com.jarvis.assistant.ui.theme.JarvisHaptics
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
    private val stateLock = Any()
    private val persistMutex = Mutex()
    private val pendingWrites = AtomicInteger(0)
    private val hasExplicitMutation = AtomicBoolean(false)
    private val syncPrefs by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE)
    }

    private object Keys {
        val LANGUAGE = stringPreferencesKey("language")
        val LANGUAGE_MODE = stringPreferencesKey("language_mode")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val GEMINI_API_KEY = stringPreferencesKey("gemini_api_key")
        val VOICE_ENGINE = stringPreferencesKey("voice_engine")
        val KEEP_AWAKE = booleanPreferencesKey("keep_awake")
        val ALL_TIME_BG_VOICE = booleanPreferencesKey("all_time_bg_voice")
        val WEB_SEARCH = booleanPreferencesKey("web_search")
        val HARDWARE_TOOLS = booleanPreferencesKey("hardware_tools")
        val MEMORY_ENABLED = booleanPreferencesKey("memory_enabled")
        val SPOKEN_REPLIES = booleanPreferencesKey("spoken_replies")
        val AUTO_SCREEN_VISION = booleanPreferencesKey("auto_screen_vision")
        val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val HAPTICS_INTENSITY = floatPreferencesKey("haptics_intensity")
        val PC_DAEMON_INSTALLER_BASE_URL = stringPreferencesKey("pc_daemon_installer_base_url")
        val PC_WAKE_ON_LAN_MAC = stringPreferencesKey("pc_wake_on_lan_mac")
        val CONTACTS_SYNCED_AT = longPreferencesKey("contacts_synced_at")
        val LAST_AUTO_BACKUP_AT = longPreferencesKey("last_auto_backup_at")
        val MIGRATION_COMPLETED = booleanPreferencesKey("first_launch_migration_completed")
    }

    private val _settings = MutableStateFlow(JarvisSettings())
    val settings: StateFlow<JarvisSettings> = _settings.asStateFlow()

    private val _webSearchEnabled = MutableStateFlow(_settings.value.webSearchEnabled)
    val webSearchEnabled: StateFlow<Boolean> = _webSearchEnabled.asStateFlow()

    val current: JarvisSettings
        get() = _settings.value

    private fun readLegacyCloudMirrorGeminiKey(): String {
        return try {
            val legacyPrefs = appContext.getSharedPreferences(LEGACY_CLOUD_PREFS_NAME, Context.MODE_PRIVATE)
            JarvisSettings.sanitizeGeminiApiKey(
                legacyPrefs.getString(LEGACY_KEY_GEMINI_API_KEY, "") ?: ""
            )
        } catch (_: Exception) {
            ""
        }
    }

    private fun resolveInitialGeminiApiKey(): String {
        val explicit = syncPrefs.getBoolean(SYNC_KEY_EXPLICIT, false)
        val syncKey = JarvisSettings.sanitizeGeminiApiKey(
            syncPrefs.getString(SYNC_KEY_GEMINI_API_KEY, "") ?: ""
        )
        if (explicit) return syncKey
        if (syncKey.isNotEmpty()) return syncKey
        return readLegacyCloudMirrorGeminiKey()
    }

    init {
        scope.launch {
            val initialKey = runCatching { resolveInitialGeminiApiKey() }.getOrDefault("")
            if (initialKey.isNotEmpty()) {
                var hydrated: JarvisSettings? = null
                synchronized(stateLock) {
                    if (pendingWrites.get() == 0 && !hasExplicitMutation.get()) {
                        val updated = _settings.value.copy(geminiApiKey = initialKey)
                        _settings.value = updated
                        _webSearchEnabled.value = updated.webSearchEnabled
                        hydrated = updated
                    }
                }
                hydrated?.let { applySideEffects(it) }
            }
            appContext.jarvisCoreSettingsDataStore.data.collectLatest { prefs ->
                val storedRaw = prefs[Keys.GEMINI_API_KEY]
                val storedKey = JarvisSettings.sanitizeGeminiApiKey(storedRaw.orEmpty())
                val legacyKey = readLegacyCloudMirrorGeminiKey()
                val explicit = storedRaw != null || syncPrefs.getBoolean(SYNC_KEY_EXPLICIT, false)
                val resolvedKey = if (explicit) storedKey else legacyKey

                val rawStoredPcUrl = prefs[Keys.PC_DAEMON_INSTALLER_BASE_URL]
                val migratedPcUrl = JarvisSettings.migrateLegacyPcDaemonBaseUrl(rawStoredPcUrl)
                val needsSilentUrlMigration = rawStoredPcUrl != null &&
                    rawStoredPcUrl.trim().trimEnd('/') != migratedPcUrl
                val storedLangMode = LanguageMode.fromWire(prefs[Keys.LANGUAGE_MODE])
                val storedLang = storedLangMode.lockedLanguage ?: AssistantLanguage.fromWire(prefs[Keys.LANGUAGE])

                val loaded = JarvisSettings(
                    language = storedLang,
                    languageMode = storedLangMode,
                    themeMode = JarvisThemeMode.fromWire(prefs[Keys.THEME_MODE] ?: "light"),
                    geminiApiKey = resolvedKey,
                    voiceEngine = VoiceEnginePreference.GEMINI_AI,
                    keepAwake = prefs[Keys.KEEP_AWAKE] ?: true,
                    allTimeBgVoice = prefs[Keys.ALL_TIME_BG_VOICE] ?: false,
                    webSearchEnabled = prefs[Keys.WEB_SEARCH] ?: true,
                    hardwareToolsEnabled = prefs[Keys.HARDWARE_TOOLS] ?: true,
                    memoryEnabled = prefs[Keys.MEMORY_ENABLED] ?: true,
                    spokenRepliesEnabled = prefs[Keys.SPOKEN_REPLIES] ?: true,
                    autoScreenVisionEnabled = prefs[Keys.AUTO_SCREEN_VISION] ?: false,
                    hapticsEnabled = prefs[Keys.HAPTICS_ENABLED] ?: true,
                    hapticsIntensity = (prefs[Keys.HAPTICS_INTENSITY] ?: 0.70f).coerceIn(0.1f, 1.0f),
                    pcDaemonInstallerBaseUrl = migratedPcUrl,
                    pcWakeOnLanMac = prefs[Keys.PC_WAKE_ON_LAN_MAC].orEmpty().trim(),
                    contactsSyncedAtMs = prefs[Keys.CONTACTS_SYNCED_AT] ?: 0L,
                    lastAutoBackupAtMs = prefs[Keys.LAST_AUTO_BACKUP_AT] ?: 0L,
                    firstLaunchMigrationCompleted = prefs[Keys.MIGRATION_COMPLETED] ?: false
                )
                val applied = synchronized(stateLock) {
                    if (pendingWrites.get() == 0 && !hasExplicitMutation.get()) {
                        _settings.value = loaded
                        _webSearchEnabled.value = loaded.webSearchEnabled
                        true
                    } else {
                        false
                    }
                }
                if (applied) {
                    applySideEffects(loaded)
                    if (needsSilentUrlMigration) {
                        runCatching {
                            appContext.jarvisCoreSettingsDataStore.edit { p ->
                                p[Keys.PC_DAEMON_INSTALLER_BASE_URL] = migratedPcUrl
                            }
                        }
                    }
                }
            }
        }
    }

    private fun normalize(s: JarvisSettings): JarvisSettings = s.copy(
        language = s.languageMode.lockedLanguage ?: s.language,
        geminiApiKey = JarvisSettings.sanitizeGeminiApiKey(s.geminiApiKey),
        voiceEngine = VoiceEnginePreference.GEMINI_AI,
        hapticsIntensity = s.hapticsIntensity.coerceIn(0.1f, 1.0f),
        pcDaemonInstallerBaseUrl = JarvisSettings.migrateLegacyPcDaemonBaseUrl(s.pcDaemonInstallerBaseUrl),
        pcWakeOnLanMac = s.pcWakeOnLanMac.trim().uppercase()
    )

    private fun writeSyncGeminiKey(cleanKey: String) {
        try {
            syncPrefs.edit()
                .putString(SYNC_KEY_GEMINI_API_KEY, cleanKey)
                .putBoolean(SYNC_KEY_EXPLICIT, true)
                .commit()
        } catch (_: Exception) {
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
        val next = synchronized(stateLock) {
            hasExplicitMutation.set(true)
            val updated = normalize(transform(_settings.value))
            _settings.value = updated
            _webSearchEnabled.value = updated.webSearchEnabled
            pendingWrites.incrementAndGet()
            updated
        }
        JarvisHaptics.updateConfig(next.hapticsEnabled, next.hapticsIntensity)
        scope.launch {
            try {
                persistMutex.withLock {
                    val latest = synchronized(stateLock) { _settings.value }
                    writeSyncGeminiKey(latest.geminiApiKey)
                    applySideEffects(latest)
                    persist(latest)
                }
            } finally {
                pendingWrites.decrementAndGet()
            }
        }
    }

    suspend fun updateAndPersist(transform: (JarvisSettings) -> JarvisSettings): JarvisSettings {
        val next = synchronized(stateLock) {
            hasExplicitMutation.set(true)
            val updated = normalize(transform(_settings.value))
            _settings.value = updated
            _webSearchEnabled.value = updated.webSearchEnabled
            pendingWrites.incrementAndGet()
            updated
        }
        JarvisHaptics.updateConfig(next.hapticsEnabled, next.hapticsIntensity)
        withContext(Dispatchers.IO) {
            try {
                persistMutex.withLock {
                    val latest = synchronized(stateLock) { _settings.value }
                    writeSyncGeminiKey(latest.geminiApiKey)
                    applySideEffects(latest)
                    persist(latest)
                }
            } finally {
                pendingWrites.decrementAndGet()
            }
        }
        return next
    }

    private suspend fun persist(s: JarvisSettings) {
        appContext.jarvisCoreSettingsDataStore.edit { prefs ->
            prefs[Keys.LANGUAGE] = s.language.wireValue
            prefs[Keys.LANGUAGE_MODE] = s.languageMode.wireValue
            prefs[Keys.THEME_MODE] = s.themeMode.wireValue
            prefs[Keys.GEMINI_API_KEY] = s.geminiApiKey
            prefs[Keys.VOICE_ENGINE] = s.voiceEngine.wireValue
            prefs[Keys.KEEP_AWAKE] = s.keepAwake
            prefs[Keys.ALL_TIME_BG_VOICE] = s.allTimeBgVoice
            prefs[Keys.WEB_SEARCH] = s.webSearchEnabled
            prefs[Keys.HARDWARE_TOOLS] = s.hardwareToolsEnabled
            prefs[Keys.MEMORY_ENABLED] = s.memoryEnabled
            prefs[Keys.SPOKEN_REPLIES] = s.spokenRepliesEnabled
            prefs[Keys.AUTO_SCREEN_VISION] = s.autoScreenVisionEnabled
            prefs[Keys.HAPTICS_ENABLED] = s.hapticsEnabled
            prefs[Keys.HAPTICS_INTENSITY] = s.hapticsIntensity
            prefs[Keys.PC_DAEMON_INSTALLER_BASE_URL] = s.pcDaemonInstallerBaseUrl
            prefs[Keys.PC_WAKE_ON_LAN_MAC] = s.pcWakeOnLanMac
            prefs[Keys.CONTACTS_SYNCED_AT] = s.contactsSyncedAtMs
            prefs[Keys.LAST_AUTO_BACKUP_AT] = s.lastAutoBackupAtMs
            prefs[Keys.MIGRATION_COMPLETED] = s.firstLaunchMigrationCompleted
        }
    }

    suspend fun resetToDefaults(): JarvisSettings {
        val cleanDefaults = JarvisSettings(firstLaunchMigrationCompleted = true)
        synchronized(stateLock) {
            hasExplicitMutation.set(true)
            pendingWrites.incrementAndGet()
            _settings.value = cleanDefaults
            _webSearchEnabled.value = cleanDefaults.webSearchEnabled
        }
        withContext(Dispatchers.IO) {
            try {
                persistMutex.withLock {
                    appContext.jarvisCoreSettingsDataStore.edit { it.clear() }
                    writeSyncGeminiKey("")
                    persist(cleanDefaults)
                    applySideEffects(cleanDefaults)
                }
            } finally {
                pendingWrites.decrementAndGet()
            }
        }
        return cleanDefaults
    }

    companion object {
        private const val SYNC_PREFS_NAME = "jarvis_native_sync_prefs"
        private const val SYNC_KEY_GEMINI_API_KEY = "gemini_api_key"
        private const val SYNC_KEY_EXPLICIT = "api_key_explicitly_set"
        private const val LEGACY_CLOUD_PREFS_NAME = "CapWebViewSettings"
        private const val LEGACY_KEY_GEMINI_API_KEY = "jarvis_custom_gemini_api_key"

        @Volatile
        private var INSTANCE: JarvisSettingsStore? = null

        fun getInstance(context: Context): JarvisSettingsStore {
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
                    JarvisSettingsStore(appCtx).also {
                        INSTANCE = it
                    }
                }
            }
        }
    }
}
