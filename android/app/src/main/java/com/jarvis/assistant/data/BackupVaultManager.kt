package com.jarvis.assistant.data

import android.content.Context
import android.net.Uri
import com.jarvis.assistant.autoreply.CallerIntelligencePipeline
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class BackupPayloadSnapshot(
    val settingsPatch: (JarvisSettings) -> JarvisSettings,
    val memories: List<MemoryItem>,
    val guides: List<NavigationGuideItem>,
    val chats: List<ChatMessageItem>,
    val contacts: List<ContactRecord>,
    val aliases: List<ContactAliasRecord>,
    val reminders: List<ReminderItem>,
    val totalItemsImported: Int,
    val sessions: List<ChatSessionRecord> = emptyList(),
    val v7TablesJson: JSONObject? = null,
    val v7TotalItemsCount: Int = 0,
    val autoTransferActiveCallToPcOnUnlock: Boolean? = null,
    val youTubeAutoAdSkipEnabled: Boolean? = null,
    val hardwareCallAecModeEnabled: Boolean? = null
)

/**
 * 100% Schema-Compatible `JARVIS_AI_ASSISTANT` `version: 2` Backup/Restore Manager & First-Launch
 * In-Place APK Upgrade Auto-Migrator.
 *
 * Preserves full interoperability with the Web/PWA & previous WebView APK backups
 * (`JARVIS_AutoBackup_Vault.json`) and supports Android Storage Access Framework (SAF).
 */
object BackupVaultManager {

    const val BACKUP_APP_ID = "JARVIS_AI_ASSISTANT"
    const val BACKUP_VERSION = 2
    const val AUTO_BACKUP_FILENAME = "JARVIS_AutoBackup_Vault.json"

    fun buildBackupJson(
        settings: JarvisSettings,
        memories: List<MemoryItem>,
        guides: List<NavigationGuideItem>,
        chats: List<ChatMessageItem>,
        contacts: List<ContactRecord>,
        aliases: List<ContactAliasRecord>,
        reminders: List<ReminderItem>,
        sessions: List<ChatSessionRecord> = emptyList(),
        autonomousDb: JarvisAutonomousDatabase? = null,
        includeSecrets: Boolean = false,
        autoTransferActiveCallToPcOnUnlock: Boolean? = null,
        youTubeAutoAdSkipEnabled: Boolean? = null,
        hardwareCallAecModeEnabled: Boolean? = null
    ): String {
        val storage = JSONObject()

        val memArr = JSONArray()
        memories.forEach { m ->
            memArr.put(
                JSONObject().apply {
                    put("id", m.id)
                    put("category", m.category.wireValue)
                    put("content", m.fact) // Primary Web PWA jarvis_memory_bank_v2 field
                    put("fact", m.fact)    // Backwards-compatible native field
                    put("importance", m.importance.coerceIn(1, 5))
                    put("confidence", m.confidence.toDouble())
                    put("createdAt", m.createdAtMs)
                    put("updatedAt", m.updatedAtMs)
                }
            )
        }
        storage.put("jarvis_memory_bank_v2", memArr.toString())

        val guideArr = JSONArray()
        guides.forEach { g ->
            guideArr.put(
                JSONObject().apply {
                    put("id", g.id)
                    put("appName", g.appName)
                    put("trigger", g.trigger)
                    put("steps", g.steps)
                    put("updatedAt", g.updatedAtMs)
                }
            )
        }
        storage.put("jarvis_navigation_guides_v1", guideArr.toString())

        val sessionsArr = JSONArray()
        sessions.forEach { s ->
            sessionsArr.put(
                JSONObject().apply {
                    put("id", s.id)
                    put("title", s.title)
                    put("isTitleCustom", s.isTitleCustom)
                    put("isPinned", s.isPinned)
                    if (s.pinnedAtMs != null) put("pinnedAt", s.pinnedAtMs)
                    put("mode", s.mode.wireValue)
                    put("lastMessagePreview", s.lastMessagePreview)
                    put("messageCount", s.messageCount)
                    put("createdAt", s.createdAtMs)
                    put("updatedAt", s.updatedAtMs)
                }
            )
        }
        if (sessionsArr.length() > 0) {
            storage.put("jarvis_chat_sessions_v2", sessionsArr.toString())
        }

        val chatMessagesV2Arr = JSONArray()
        chats.takeLast(500).forEach { c ->
            chatMessagesV2Arr.put(
                JSONObject().apply {
                    put("id", c.id)
                    if (c.sessionId.isNotBlank()) put("sessionId", c.sessionId)
                    put("role", c.role)
                    put("text", c.text)
                    put("timestamp", c.timestampMs)
                    if (c.isArchivedFromChat) put("archivedFromChat", true)
                    if (!c.metadataJson.isNullOrBlank()) put("metadataJson", c.metadataJson)
                }
            )
        }
        storage.put("jarvis_chat_messages_v2", chatMessagesV2Arr.toString())

        val chatArr = JSONArray()
        chats.takeLast(120).forEach { c ->
            chatArr.put(
                JSONObject().apply {
                    put("id", c.id)
                    if (c.sessionId.isNotBlank()) put("sessionId", c.sessionId)
                    put("role", c.role)
                    put("text", c.text)
                    put("timestamp", c.timestampMs)
                    if (c.isArchivedFromChat) put("archivedFromChat", true)
                }
            )
        }
        storage.put("jarvis_chat_history_v1", chatArr.toString())

        val contactsArr = JSONArray()
        contacts.forEach { ct ->
            contactsArr.put(
                JSONObject().apply {
                    put("id", ct.id)
                    put("name", ct.name)
                    put("phone", ct.phone)
                    put("nickname", ct.nickname)
                    put("notes", ct.notes)
                    if (ct.photoUri.isNotBlank()) put("photoUri", ct.photoUri)
                    if (ct.givenName.isNotBlank()) put("givenName", ct.givenName)
                    if (ct.familyName.isNotBlank()) put("familyName", ct.familyName)
                    if (ct.email.isNotBlank()) put("email", ct.email)
                    if (ct.organization.isNotBlank()) put("organization", ct.organization)
                    if (ct.jobTitle.isNotBlank()) put("jobTitle", ct.jobTitle)
                    put("source", ct.source)
                    put("updatedAt", ct.updatedAtMs)
                }
            )
        }
        storage.put("jarvis_contacts_vault_v1", contactsArr.toString())
        if (settings.contactsSyncedAtMs > 0L) {
            storage.put("jarvis_contacts_synced_v1", "true")
        }

        val aliasesArr = JSONArray()
        aliases.forEach { a ->
            aliasesArr.put(
                JSONObject().apply {
                    put("id", a.id)
                    put("alias", a.alias)
                    put("targetName", a.targetName)
                    put("phone", a.phone)
                    put("updatedAt", a.updatedAtMs)
                }
            )
        }
        storage.put("jarvis_spoken_contact_aliases_v1", aliasesArr.toString())

        val remindersArr = JSONArray()
        reminders.forEach { r ->
            remindersArr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("title", r.title)
                    if (r.dueAtMs != null) put("dueAt", r.dueAtMs)
                    put("completed", r.completed)
                    put("notes", r.notes)
                    put("createdAt", r.createdAtMs)
                    put("localDate", r.localDate)
                    put("localTime", r.localTime)
                    put("zoneId", r.zoneId)
                    put("repeatMode", r.repeatMode.wireValue)
                    put("weekdayMask", r.weekdayMask)
                    put("customIntervalValue", r.customIntervalValue)
                    put("customIntervalUnit", r.customIntervalUnit.wireValue)
                    put("endConditionType", r.endConditionType.wireValue)
                    put("endDateIso", r.endDateIso)
                    put("maxOccurrences", r.maxOccurrences)
                    put("occurrencesFired", r.occurrencesFired)
                    put("priority", r.priority.wireValue)
                    put("urgentDndOverride", r.urgentDndOverride)
                    put("spokenMode", r.spokenMode.wireValue)
                    put("leadAlertMinutes", r.leadAlertMinutes)
                    put("isPaused", r.isPaused)
                    put("isMissed", r.isMissed)
                    put("updatedAt", r.updatedAtMs)
                }
            )
        }
        storage.put("jarvis_reminders_v1", remindersArr.toString())

        val settingsObj = JSONObject().apply {
            put("keepAwake", settings.keepAwake)
            put("allTimeBgVoice", settings.allTimeBgVoice)
            put("webSearch", settings.webSearchEnabled)
            put("hardwareTools", settings.hardwareToolsEnabled)
            put("memoryEnabled", settings.memoryEnabled)
            put("spokenReplies", settings.spokenRepliesEnabled)
            put("voiceEngine", settings.voiceEngine.wireValue)
            put("theme", settings.themeMode.wireValue)
        }
        storage.put("jarvis_settings_v5", settingsObj.toString())
        storage.put("jarvis_assistant_language_v1", settings.language.wireValue)
        storage.put("jarvis_language_mode_v1", settings.languageMode.wireValue)
        storage.put("jarvis_theme_v1", settings.themeMode.wireValue)
        storage.put("jarvis_auto_screen_vision_v1", settings.autoScreenVisionEnabled.toString())
        storage.put("jarvis_haptics_enabled_v1", settings.hapticsEnabled.toString())
        storage.put("jarvis_haptics_intensity_v1", settings.hapticsIntensity.toString())
        // Wave D Secret-Safe Default: exclude Gemini API keys & PC pairing/auth tokens unless explicitly opted in
        if (includeSecrets && settings.geminiApiKey.isNotBlank()) {
            storage.put("jarvis_custom_gemini_api_key", settings.geminiApiKey)
        }
        storage.put("jarvis_pc_daemon_installer_base_url_v56", settings.pcDaemonInstallerBaseUrl)

        val vaultTogglesObj = JSONObject().apply {
            if (autoTransferActiveCallToPcOnUnlock != null) {
                put("autoTransferActiveCallToPcOnUnlock", autoTransferActiveCallToPcOnUnlock)
            }
            if (youTubeAutoAdSkipEnabled != null) {
                put("youTubeAutoAdSkipEnabled", youTubeAutoAdSkipEnabled)
            }
            if (hardwareCallAecModeEnabled != null) {
                put("hardwareCallAecModeEnabled", hardwareCallAecModeEnabled)
            }
        }
        if (vaultTogglesObj.length() > 0) {
            storage.put("jarvis_wave_d_vault_toggles_v1", vaultTogglesObj.toString())
        }
        // Explicitly strip any accidental token/pin secret keys when includeSecrets is false
        if (!includeSecrets) {
            listOf(
                "jarvis_custom_gemini_api_key",
                "pc_auth_token",
                "pcAuthToken",
                "pairingToken",
                "pairing_token",
                "certPin",
                "apiKey",
                "geminiApiKey"
            ).forEach { secretKey -> storage.remove(secretKey) }
        }

        val v7ExportObj = runCatching { autonomousDb?.exportAllV7TablesJson() }.getOrNull()
        val v7Count = if (v7ExportObj != null) {
            storage.put("jarvis_v7_autonomous_tables_v1", v7ExportObj.toString())
            countV7JsonEntries(v7ExportObj)
        } else {
            0
        }

        val nowMs = System.currentTimeMillis()
        val statsObj = JSONObject().apply {
            put("memories", memories.size)
            put("guides", guides.size)
            put("sessions", sessions.size)
            put("chats", chats.takeLast(500).size)
            put("contacts", contacts.size)
            put("aliases", aliases.size)
            put("reminders", reminders.size)
            put("v7Items", v7Count)
            put("storageKeys", storage.length())
            put("secretsExcluded", !includeSecrets)
        }

        val root = JSONObject().apply {
            put("app", BACKUP_APP_ID)
            put("version", BACKUP_VERSION)
            put("exportedAt", formatIsoUtc(nowMs))
            put("exportedAtMs", nowMs)
            put("platform", "android_pure_native")
            put("stats", statsObj)
            put("storage", storage)
        }
        return root.toString(2)
    }

    fun parseBackupJson(rawJson: String): BackupPayloadSnapshot {
        val trimmed = rawJson.trim()
        require(trimmed.startsWith("{") && trimmed.endsWith("}")) {
            "Corrupt backup JSON: expected object payload."
        }
        val root = JSONObject(trimmed)
        val appField = root.optString("app", "")
        if (appField.isNotBlank() && appField != BACKUP_APP_ID) {
            throw IllegalArgumentException("Unsupported backup app identifier: $appField")
        }
        val versionField = if (root.has("version")) root.optInt("version", -1) else BACKUP_VERSION
        if (versionField != -1 && versionField < 1) {
            throw IllegalArgumentException("Unsupported backup schema version: $versionField")
        }
        val storage = root.optJSONObject("storage") ?: root

        val memories = parseMemoriesArray(extractArray(storage, "jarvis_memory_bank_v2"))
        val guides = parseGuidesArray(extractArray(storage, "jarvis_navigation_guides_v1"))
        val sessions = parseSessionsArray(extractArray(storage, "jarvis_chat_sessions_v2"))
        val v2Chats = parseChatsArray(extractArray(storage, "jarvis_chat_messages_v2"))
        val chats = if (v2Chats.isNotEmpty()) {
            v2Chats
        } else {
            parseChatsArray(extractArray(storage, "jarvis_chat_history_v1"))
        }
        val contacts = (
            parseContactsArray(extractArray(storage, "jarvis_contacts_vault_v1")) +
                parseContactsArray(extractArray(storage, "jarvis_local_contacts_v1"))
            ).distinctBy { ContactResolver.normalizeDigits(it.phone).ifEmpty { it.id } }
        val aliases = parseAliasesArray(extractArray(storage, "jarvis_spoken_contact_aliases_v1"))
        val reminders = parseRemindersArray(extractArray(storage, "jarvis_reminders_v1"))

        val settingsObj = extractObject(storage, "jarvis_settings_v5")
        val langRaw = storage.optString("jarvis_assistant_language_v1", "")
        val langModeRaw = storage.optString("jarvis_language_mode_v1", "")
        val themeRaw = storage.optString("jarvis_theme_v1", settingsObj?.optString("theme", "") ?: "")
        val apiKeyRaw = storage.optString("jarvis_custom_gemini_api_key", "").trim()
        val daemonInstallerBaseUrlRaw = storage.optString("jarvis_pc_daemon_installer_base_url_v56", "").trim()
        val autoVisionRaw = storage.optString("jarvis_auto_screen_vision_v1", "")
        val hapticsEnabledRaw = storage.optString("jarvis_haptics_enabled_v1", "")
        val hapticsIntensityRaw = storage.optString("jarvis_haptics_intensity_v1", "")

        val patch: (JarvisSettings) -> JarvisSettings = { cur ->
            val restoredLang = if (langRaw.isNotBlank()) AssistantLanguage.fromWire(langRaw) else cur.language
            val restoredLangMode = when {
                langModeRaw.isNotBlank() -> LanguageMode.fromWire(langModeRaw)
                langRaw.isNotBlank() -> if (cur.languageMode.isStrictLock) LanguageMode.fromLegacyLanguage(restoredLang) else cur.languageMode
                else -> cur.languageMode
            }
            cur.copy(
                language = restoredLang,
                languageMode = restoredLangMode,
                themeMode = if (themeRaw.isNotBlank()) JarvisThemeMode.fromWire(themeRaw) else cur.themeMode,
                geminiApiKey = apiKeyRaw.ifBlank { cur.geminiApiKey },
                voiceEngine = settingsObj?.optString("voiceEngine", "")?.takeIf { it.isNotBlank() }
                    ?.let { VoiceEnginePreference.fromWire(it) } ?: cur.voiceEngine,
                keepAwake = settingsObj?.optBoolean("keepAwake", cur.keepAwake) ?: cur.keepAwake,
                allTimeBgVoice = settingsObj?.optBoolean("allTimeBgVoice", cur.allTimeBgVoice) ?: cur.allTimeBgVoice,
                webSearchEnabled = settingsObj?.optBoolean("webSearch", cur.webSearchEnabled) ?: cur.webSearchEnabled,
                hardwareToolsEnabled = settingsObj?.optBoolean("hardwareTools", cur.hardwareToolsEnabled)
                    ?: cur.hardwareToolsEnabled,
                memoryEnabled = settingsObj?.optBoolean("memoryEnabled", cur.memoryEnabled) ?: cur.memoryEnabled,
                spokenRepliesEnabled = settingsObj?.optBoolean("spokenReplies", cur.spokenRepliesEnabled)
                    ?: cur.spokenRepliesEnabled,
                autoScreenVisionEnabled = autoVisionRaw.toBooleanStrictOrNull() ?: cur.autoScreenVisionEnabled,
                hapticsEnabled = hapticsEnabledRaw.toBooleanStrictOrNull() ?: cur.hapticsEnabled,
                hapticsIntensity = hapticsIntensityRaw.toFloatOrNull()?.coerceIn(0.1f, 1.0f) ?: cur.hapticsIntensity,
                pcDaemonInstallerBaseUrl = daemonInstallerBaseUrlRaw.ifBlank { cur.pcDaemonInstallerBaseUrl }
            )
        }

        val vaultTogglesJson = extractObject(storage, "jarvis_wave_d_vault_toggles_v1")
        val v7TablesJson = extractObject(storage, "jarvis_v7_autonomous_tables_v1")
        val v7Count = v7TablesJson?.let { countV7JsonEntries(it) } ?: 0
        val count = memories.size + guides.size + chats.size + contacts.size + aliases.size + reminders.size + v7Count
        return BackupPayloadSnapshot(
            settingsPatch = patch,
            memories = memories,
            guides = guides,
            chats = chats,
            contacts = contacts,
            aliases = aliases,
            reminders = reminders,
            totalItemsImported = count,
            sessions = sessions,
            v7TablesJson = v7TablesJson,
            v7TotalItemsCount = v7Count,
            autoTransferActiveCallToPcOnUnlock = vaultTogglesJson?.takeIf { it.has("autoTransferActiveCallToPcOnUnlock") }
                ?.optBoolean("autoTransferActiveCallToPcOnUnlock"),
            youTubeAutoAdSkipEnabled = vaultTogglesJson?.takeIf { it.has("youTubeAutoAdSkipEnabled") }
                ?.optBoolean("youTubeAutoAdSkipEnabled"),
            hardwareCallAecModeEnabled = vaultTogglesJson?.takeIf { it.has("hardwareCallAecModeEnabled") }
                ?.optBoolean("hardwareCallAecModeEnabled")
        )
    }

    /**
     * Writes an internal rotating auto-backup snapshot (keeps latest 5 snapshots in app storage)
     * plus mirrors the latest JSON to `getExternalFilesDir(null)/JARVIS_AutoBackup_Vault.json`.
     */
    fun writeAutoBackupSnapshot(
        context: Context,
        settings: JarvisSettings,
        vault: JarvisVaultDatabase
    ): Boolean {
        return try {
            val autoDb = runCatching { JarvisAutonomousDatabase.getInstance(context.applicationContext) }.getOrNull()
            val autoTransfer = runCatching {
                com.jarvis.assistant.autoreply.UserConfigRepository.getInstance(context.applicationContext)
                    .currentConfig.autoTransferActiveCallToPcOnUnlock
            }.getOrNull()
            val ytAutoSkip = runCatching {
                com.jarvis.assistant.youtube.YouTubeSmartPreferences.isAutoAdSkipEnabled(context.applicationContext)
            }.getOrNull()
            val hwAec = runCatching {
                com.jarvis.assistant.voice.NativeAudioEngine.isHardwareCallAecModeEnabled(context.applicationContext)
            }.getOrNull()
            val json = buildBackupJson(
                settings = settings,
                memories = vault.memories.value,
                guides = vault.navigationGuides.value,
                chats = vault.historyMessages.value,
                contacts = vault.contacts.value,
                aliases = vault.contactAliases.value,
                reminders = vault.reminders.value,
                sessions = vault.chatSessions.value,
                autonomousDb = autoDb,
                autoTransferActiveCallToPcOnUnlock = autoTransfer,
                youTubeAutoAdSkipEnabled = ytAutoSkip,
                hardwareCallAecModeEnabled = hwAec
            )
            val internalFile = File(context.filesDir, AUTO_BACKUP_FILENAME)
            internalFile.writeText(json, Charsets.UTF_8)

            // Rotating snapshots (keep latest 5)
            val backupDir = File(context.filesDir, "jarvis_backups").apply { mkdirs() }
            val stamped = File(backupDir, "jarvis_vault_${System.currentTimeMillis()}.json")
            stamped.writeText(json, Charsets.UTF_8)
            val allBackups = backupDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()
            allBackups.drop(5).forEach { runCatching { it.delete() } }

            context.getExternalFilesDir(null)?.let { extDir ->
                runCatching { File(extDir, AUTO_BACKUP_FILENAME).writeText(json, Charsets.UTF_8) }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun listRotatingSnapshots(context: Context): List<BackupSnapshotInfo> {
        val backupDir = File(context.filesDir, "jarvis_backups")
        if (!backupDir.exists()) return emptyList()
        return backupDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?.take(5)
            ?.map { f ->
                BackupSnapshotInfo(
                    fileName = f.name,
                    timestampMs = f.lastModified(),
                    sizeBytes = f.length()
                )
            }
            .orEmpty()
    }

    suspend fun restoreRotatingSnapshot(
        context: Context,
        fileName: String,
        settingsStore: JarvisSettingsStore,
        vault: JarvisVaultDatabase
    ): Int {
        val backupDir = File(context.filesDir, "jarvis_backups")
        val target = File(backupDir, fileName)
        if (!target.exists() || !target.canonicalPath.startsWith(backupDir.canonicalPath)) return -1
        val raw = target.readText(Charsets.UTF_8)
        return importFromRawJson(
            rawJson = raw,
            settingsStore = settingsStore,
            vault = vault,
            autonomousDb = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        )
    }

    private fun formatIsoUtc(epochMs: Long): String {
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US)
        sdf.timeZone = java.util.TimeZone.getTimeZone("UTC")
        return sdf.format(java.util.Date(epochMs))
    }

    fun exportToDocumentUri(
        context: Context,
        uri: Uri,
        settings: JarvisSettings,
        vault: JarvisVaultDatabase
    ): Boolean {
        return try {
            val autoDb = runCatching { JarvisAutonomousDatabase.getInstance(context.applicationContext) }.getOrNull()
            val autoTransfer = runCatching {
                com.jarvis.assistant.autoreply.UserConfigRepository.getInstance(context.applicationContext)
                    .currentConfig.autoTransferActiveCallToPcOnUnlock
            }.getOrNull()
            val ytAutoSkip = runCatching {
                com.jarvis.assistant.youtube.YouTubeSmartPreferences.isAutoAdSkipEnabled(context.applicationContext)
            }.getOrNull()
            val hwAec = runCatching {
                com.jarvis.assistant.voice.NativeAudioEngine.isHardwareCallAecModeEnabled(context.applicationContext)
            }.getOrNull()
            val json = buildBackupJson(
                settings = settings,
                memories = vault.memories.value,
                guides = vault.navigationGuides.value,
                chats = vault.historyMessages.value,
                contacts = vault.contacts.value,
                aliases = vault.contactAliases.value,
                reminders = vault.reminders.value,
                sessions = vault.chatSessions.value,
                autonomousDb = autoDb,
                autoTransferActiveCallToPcOnUnlock = autoTransfer,
                youTubeAutoAdSkipEnabled = ytAutoSkip,
                hardwareCallAecModeEnabled = hwAec
            )
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: return false
            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun importFromDocumentUri(
        context: Context,
        uri: Uri,
        settingsStore: JarvisSettingsStore,
        vault: JarvisVaultDatabase
    ): Int {
        val raw = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)
            ?.use { it.readText() }
            ?: return 0
        return importFromRawJson(
            rawJson = raw,
            settingsStore = settingsStore,
            vault = vault,
            autonomousDb = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        )
    }

    suspend fun importFromRawJson(
        rawJson: String,
        settingsStore: JarvisSettingsStore,
        vault: JarvisVaultDatabase,
        autonomousDb: JarvisAutonomousDatabase? = null
    ): Int {
        // Strict validation BEFORE touching any SQLite table or live StateFlow
        val snapshot = parseBackupJson(rawJson)
        val appCtx = runCatching { vault.applicationContextForBackup() }.getOrNull()

        vault.mergeBulkSnapshot(
            memories = snapshot.memories,
            guides = snapshot.guides,
            chats = snapshot.chats,
            contacts = snapshot.contacts,
            aliases = snapshot.aliases,
            reminders = snapshot.reminders,
            sessions = snapshot.sessions
        )
        val v7Obj = snapshot.v7TablesJson
        if (v7Obj != null) {
            val resolvedAutoDb = autonomousDb
                ?: appCtx?.let { runCatching { JarvisAutonomousDatabase.getInstance(it) }.getOrNull() }
            resolvedAutoDb?.importAllV7TablesJson(v7Obj)
        }
        settingsStore.updateAndPersist(snapshot.settingsPatch)

        // Immediately rehydrate ALL live RAM StateFlows, Vault toggles & pending OS reminder alarms
        if (appCtx != null) {
            snapshot.autoTransferActiveCallToPcOnUnlock?.let { enabled ->
                runCatching {
                    com.jarvis.assistant.autoreply.UserConfigRepository.getInstance(appCtx)
                        .updateAutoTransferActiveCallToPcOnUnlock(enabled)
                    com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appCtx)
                        .setAutoTransferActiveCallToPcOnUnlock(enabled)
                }
            }
            snapshot.youTubeAutoAdSkipEnabled?.let { enabled ->
                runCatching {
                    com.jarvis.assistant.youtube.YouTubeSmartPreferences.setAutoAdSkipEnabled(appCtx, enabled)
                }
            }
            snapshot.hardwareCallAecModeEnabled?.let { enabled ->
                runCatching {
                    com.jarvis.assistant.voice.NativeAudioEngine.setHardwareCallAecModeEnabled(appCtx, enabled)
                }
            }
            runCatching { com.jarvis.assistant.hyperawareness.LivingVaultsSoulBridge.refreshFromDb(appCtx) }
            if (snapshot.reminders.isNotEmpty()) {
                runCatching {
                    com.jarvis.assistant.reminders.ReminderAlarmScheduler.rescheduleAllActiveReminders(
                        context = appCtx,
                        nowMs = System.currentTimeMillis(),
                        recalculateTimeZone = false
                    )
                }
            }
        }
        return snapshot.totalItemsImported
    }

    /**
     * Runs once on first launch after an in-place APK upgrade from the previous WebView build.
     * Checks existing `JARVIS_AutoBackup_Vault.json` locations and legacy SharedPreferences
     * (`CapWebViewSettings`) and non-destructively merges data into the Pure Native vault.
     */
    suspend fun runFirstLaunchMigrationIfNeeded(
        context: Context,
        settingsStore: JarvisSettingsStore,
        vault: JarvisVaultDatabase
    ): Int {
        if (settingsStore.current.firstLaunchMigrationCompleted) return 0
        var imported = 0

        // 1. Preserve legacy API key from CallerIntelligencePipeline (`CapWebViewSettings`)
        val legacyKey = CallerIntelligencePipeline.resolveConfiguredGeminiApiKey(context)
        if (legacyKey.isNotBlank() && settingsStore.current.geminiApiKey.isBlank()) {
            settingsStore.updateAndPersist { it.copy(geminiApiKey = legacyKey) }
        }

        // 2. Scan known previous-APK app-private backup vault files only
        // (Public Downloads auto-import is disabled for privacy on shared devices.)
        val candidateFiles = buildList {
            add(File(context.filesDir, AUTO_BACKUP_FILENAME))
            context.getExternalFilesDir(null)?.let { add(File(it, AUTO_BACKUP_FILENAME)) }
        }

        for (file in candidateFiles) {
            try {
                if (file.exists() && file.canRead() && file.length() > 16L) {
                    val raw = file.readText(Charsets.UTF_8)
                    if (raw.contains("storage") || raw.contains("jarvis_memory_bank_v2")) {
                        imported += importFromRawJson(raw, settingsStore, vault)
                        break
                    }
                }
            } catch (_: Exception) {
            }
        }

        settingsStore.updateAndPersist { it.copy(firstLaunchMigrationCompleted = true) }
        return imported
    }

    fun clearAllBackups(context: Context) {
        runCatching { File(context.filesDir, AUTO_BACKUP_FILENAME).delete() }
        runCatching {
            val backupDir = File(context.filesDir, "jarvis_backups")
            if (backupDir.exists()) {
                backupDir.listFiles()?.forEach { runCatching { it.delete() } }
                backupDir.delete()
            }
        }
        runCatching {
            context.getExternalFilesDir(null)?.let { extDir ->
                File(extDir, AUTO_BACKUP_FILENAME).delete()
            }
        }
    }

    private fun extractArray(storage: JSONObject, key: String): JSONArray {
        val raw = storage.opt(key) ?: return JSONArray()
        return when (raw) {
            is JSONArray -> raw
            is String -> try {
                if (raw.trim().startsWith("[")) JSONArray(raw) else JSONArray()
            } catch (_: Exception) {
                JSONArray()
            }
            else -> JSONArray()
        }
    }

    private fun extractObject(storage: JSONObject, key: String): JSONObject? {
        val raw = storage.opt(key) ?: return null
        return when (raw) {
            is JSONObject -> raw
            is String -> try {
                if (raw.trim().startsWith("{")) JSONObject(raw) else null
            } catch (_: Exception) {
                null
            }
            else -> null
        }
    }

    private fun countV7JsonEntries(v7Obj: JSONObject): Int {
        var total = 0
        listOf(
            JarvisAutonomousDatabase.TABLE_ANTI_REPETITION_LEDGER,
            JarvisAutonomousDatabase.TABLE_INNER_WORLD_REFLECTIONS,
            JarvisAutonomousDatabase.TABLE_INNER_WORLD_DISCOVERIES,
            JarvisAutonomousDatabase.TABLE_FRIENDLY_BETS,
            JarvisAutonomousDatabase.TABLE_LEARNED_RITUALS,
            JarvisAutonomousDatabase.TABLE_LIVING_TASTE_GRAPH,
            JarvisAutonomousDatabase.TABLE_PATTERN_OBSERVATIONS,
            JarvisAutonomousDatabase.TABLE_OPINION_EVOLUTION_DELTAS,
            JarvisAutonomousDatabase.TABLE_FRIENDSHIP_CHAPTERS,
            JarvisAutonomousDatabase.TABLE_PARKED_CONVERSATION_THREADS,
            JarvisAutonomousDatabase.TABLE_COMPANION_OPINIONS_VAULT,
            JarvisAutonomousDatabase.TABLE_ACTIVE_STORY_ARCS,
            JarvisAutonomousDatabase.TABLE_LORE_VAULT,
            JarvisAutonomousDatabase.TABLE_SHARED_SLANG_VAULT
        ).forEach { key ->
            total += v7Obj.optJSONArray(key)?.length() ?: 0
        }
        if (v7Obj.optJSONObject(JarvisAutonomousDatabase.TABLE_COMPANION_BOND_STATE) != null) total++
        if (v7Obj.optJSONObject(JarvisAutonomousDatabase.TABLE_JARVIS_AFFECTIVE_STATE) != null) total++
        return total
    }

    private fun parseMemoriesArray(arr: JSONArray): List<MemoryItem> = buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val fact = o.optString("content", o.optString("fact", "")).trim()
            if (fact.isEmpty()) continue
            val now = System.currentTimeMillis()
            val updated = o.optLong("updatedAt", now).takeIf { it > 0L } ?: now
            val created = o.optLong("createdAt", updated).takeIf { it > 0L } ?: updated
            val importance = o.optInt("importance", 3).coerceIn(1, 5)
            add(
                MemoryItem(
                    id = o.optString("id", "mem_${UUID.randomUUID().toString().take(8)}"),
                    category = MemoryCategory.fromWire(o.optString("category", "facts")),
                    fact = fact,
                    confidence = o.optDouble("confidence", 0.9).toFloat().coerceIn(0.1f, 1.0f),
                    importance = importance,
                    createdAtMs = created,
                    updatedAtMs = updated
                )
            )
        }
    }

    private fun parseGuidesArray(arr: JSONArray): List<NavigationGuideItem> = buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val appName = o.optString("appName", "").trim()
            val steps = o.optString("steps", "").trim()
            if (appName.isEmpty() && steps.isEmpty()) continue
            add(
                NavigationGuideItem(
                    id = o.optString("id", "guide_${UUID.randomUUID().toString().take(8)}"),
                    appName = appName.ifEmpty { "App" },
                    trigger = o.optString("trigger", ""),
                    steps = steps,
                    updatedAtMs = o.optLong("updatedAt", System.currentTimeMillis())
                )
            )
        }
    }

    private fun parseSessionsArray(arr: JSONArray): List<ChatSessionRecord> = buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "").trim()
            if (id.isEmpty()) continue
            val now = System.currentTimeMillis()
            val updated = o.optLong("updatedAt", now).takeIf { it > 0L } ?: now
            val created = o.optLong("createdAt", updated).takeIf { it > 0L } ?: updated
            val pinned = o.optBoolean("isPinned", false)
            val pinnedAtRaw = o.optLong("pinnedAt", -1L)
            add(
                ChatSessionRecord(
                    id = id,
                    title = o.optString("title", "Conversation").trim().ifBlank { "Conversation" },
                    isTitleCustom = o.optBoolean("isTitleCustom", false),
                    isPinned = pinned,
                    pinnedAtMs = if (pinned && pinnedAtRaw > 0L) pinnedAtRaw else if (pinned) updated else null,
                    mode = ChatSessionMode.fromWire(o.optString("mode", "chat")),
                    lastMessagePreview = o.optString("lastMessagePreview", "").trim(),
                    messageCount = o.optInt("messageCount", 0).coerceAtLeast(0),
                    createdAtMs = created,
                    updatedAtMs = updated
                )
            )
        }
    }

    private fun parseChatsArray(arr: JSONArray): List<ChatMessageItem> = buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val text = o.optString("text", o.optString("content", "")).trim()
            if (text.isEmpty()) continue
            val roleRaw = o.optString("role", "assistant").lowercase()
            val role = if (roleRaw == "user") "user" else "assistant"
            val meta = o.optString("metadataJson", "").takeIf { it.isNotBlank() }
            add(
                ChatMessageItem(
                    id = o.optString("id", "chat_${UUID.randomUUID().toString().take(8)}"),
                    role = role,
                    text = text,
                    timestampMs = o.optLong("timestamp", System.currentTimeMillis()),
                    isArchivedFromChat = o.optBoolean("archivedFromChat", false),
                    sessionId = o.optString("sessionId", "").trim(),
                    metadataJson = meta
                )
            )
        }
    }

    private fun parseContactsArray(arr: JSONArray): List<ContactRecord> = buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name", o.optString("displayName", "")).trim()
            val phone = o.optString("phone", o.optString("phoneNumber", "")).trim()
            if (name.isEmpty() && phone.isEmpty()) continue
            add(
                    ContactRecord(
                        id = o.optString("id", "ct_${UUID.randomUUID().toString().take(8)}"),
                        name = name.ifEmpty { phone },
                        phone = phone,
                        nickname = o.optString("nickname", "").trim(),
                        notes = o.optString("notes", "").trim(),
                        photoUri = o.optString("photoUri", "").trim(),
                        source = o.optString("source", "backup"),
                        updatedAtMs = o.optLong("updatedAt", System.currentTimeMillis()),
                        givenName = o.optString("givenName", "").trim(),
                        familyName = o.optString("familyName", "").trim(),
                        email = o.optString("email", "").trim(),
                        organization = o.optString("organization", "").trim(),
                        jobTitle = o.optString("jobTitle", "").trim()
                    )
            )
        }
    }

    private fun parseAliasesArray(arr: JSONArray): List<ContactAliasRecord> = buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val alias = o.optString("alias", "").trim()
            val target = o.optString("targetName", o.optString("contactName", "")).trim()
            if (alias.isEmpty() || target.isEmpty()) continue
            add(
                ContactAliasRecord(
                    id = o.optString("id", "alias_${UUID.randomUUID().toString().take(8)}"),
                    alias = alias,
                    targetName = target,
                    phone = o.optString("phone", "").trim(),
                    updatedAtMs = o.optLong("updatedAt", System.currentTimeMillis())
                )
            )
        }
    }

    private fun parseRemindersArray(arr: JSONArray): List<ReminderItem> = buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val title = o.optString("title", o.optString("text", "")).trim()
            if (title.isEmpty()) continue
            val dueRaw = o.optLong("dueAt", -1L)
            val createdAt = o.optLong("createdAt", System.currentTimeMillis())
            val cleanedNotes = JarvisVaultDatabase.stripLegacyAlarmTimerNotesPrefix(
                o.optString("notes", "").trim()
            )
            add(
                ReminderItem(
                    id = o.optString("id", "rem_${UUID.randomUUID().toString().take(8)}"),
                    title = title,
                    dueAtMs = if (dueRaw > 0L) dueRaw else null,
                    completed = o.optBoolean("completed", false),
                    notes = cleanedNotes,
                    createdAtMs = createdAt,
                    localDate = o.optString("localDate", "").trim(),
                    localTime = o.optString("localTime", "").trim(),
                    zoneId = o.optString("zoneId", "").trim(),
                    repeatMode = ReminderRepeatMode.fromWire(o.optString("repeatMode", "")),
                    weekdayMask = o.optInt("weekdayMask", 0),
                    customIntervalValue = o.optInt("customIntervalValue", 1).coerceAtLeast(1),
                    customIntervalUnit = ReminderIntervalUnit.fromWire(o.optString("customIntervalUnit", "")),
                    endConditionType = ReminderEndConditionType.fromWire(o.optString("endConditionType", "")),
                    endDateIso = o.optString("endDateIso", "").trim(),
                    maxOccurrences = o.optInt("maxOccurrences", 0).coerceAtLeast(0),
                    occurrencesFired = o.optInt("occurrencesFired", 0).coerceAtLeast(0),
                    priority = ReminderPriority.fromWire(o.optString("priority", "")),
                    urgentDndOverride = o.optBoolean("urgentDndOverride", false),
                    spokenMode = ReminderSpokenMode.fromWire(o.optString("spokenMode", "")),
                    leadAlertMinutes = o.optInt("leadAlertMinutes", 0).coerceIn(0, 60),
                    isPaused = o.optBoolean("isPaused", false),
                    isMissed = o.optBoolean("isMissed", false),
                    updatedAtMs = o.optLong("updatedAt", createdAt)
                )
            )
        }
    }
}
