package com.jarvis.assistant.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Local-first SQLite Vault for JARVIS Pure Native Android:
 * Stores Multi-Session Chat History (`chat_sessions` + `chat_messages` with ON DELETE CASCADE),
 * Unified Daily Live Memory Hubs (`daily_live_hubs`, `live_session_segments`, `daily_memory_state`,
 * `long_term_memory_facts`), Memory Bank, Navigation Guides, Smart Contacts, Spoken Contact Aliases,
 * and Reminders with WAL persistence and reactive StateFlows for Compose UI.
 */
class JarvisVaultDatabase private constructor(private val appContext: Context) :
    SQLiteOpenHelper(appContext, DB_NAME, null, DB_VERSION) {

    internal fun applicationContextForBackup(): Context = appContext

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val singleWriterExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "jarvis-vault-writer").apply { isDaemon = true }
    }

    private val _chatSessions = MutableStateFlow<List<ChatSessionRecord>>(emptyList())
    val chatSessions: StateFlow<List<ChatSessionRecord>> = _chatSessions.asStateFlow()

    private val _historyMessages = MutableStateFlow<List<ChatMessageItem>>(emptyList())
    val historyMessages: StateFlow<List<ChatMessageItem>> = _historyMessages.asStateFlow()

    private val _chatMessages = MutableStateFlow<List<ChatMessageItem>>(emptyList())
    val chatMessages: StateFlow<List<ChatMessageItem>> = _chatMessages.asStateFlow()

    private val _dailyLiveHubs = MutableStateFlow<List<DailyLiveHubRecord>>(emptyList())
    val dailyLiveHubs: StateFlow<List<DailyLiveHubRecord>> = _dailyLiveHubs.asStateFlow()

    private val _longTermMemoryFacts = MutableStateFlow<List<LongTermMemoryFactRecord>>(emptyList())
    val longTermMemoryFacts: StateFlow<List<LongTermMemoryFactRecord>> = _longTermMemoryFacts.asStateFlow()

    private val _memories = MutableStateFlow<List<MemoryItem>>(emptyList())
    val memories: StateFlow<List<MemoryItem>> = _memories.asStateFlow()

    private val _navigationGuides = MutableStateFlow<List<NavigationGuideItem>>(emptyList())
    val navigationGuides: StateFlow<List<NavigationGuideItem>> = _navigationGuides.asStateFlow()

    private val _contacts = MutableStateFlow<List<ContactRecord>>(emptyList())
    val contacts: StateFlow<List<ContactRecord>> = _contacts.asStateFlow()

    private val _contactAliases = MutableStateFlow<List<ContactAliasRecord>>(emptyList())
    val contactAliases: StateFlow<List<ContactAliasRecord>> = _contactAliases.asStateFlow()

    private val _reminders = MutableStateFlow<List<ReminderItem>>(emptyList())
    val reminders: StateFlow<List<ReminderItem>> = _reminders.asStateFlow()

    init {
        // Enable WAL at SQLiteOpenHelper level so connections open with ENABLE_WRITE_AHEAD_LOGGING from the start
        runCatching { setWriteAheadLoggingEnabled(true) }
        ioScope.launch {
            reloadAll()
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        runCatching { db.setMaxSqlCacheSize(SQLiteDatabase.MAX_SQL_CACHE_SIZE) }
        runCatching { db.enableWriteAheadLogging() }
        runCatching { db.rawQuery("PRAGMA busy_timeout = 5000", null).use { it.moveToFirst() } }
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        runCatching { db.rawQuery("PRAGMA busy_timeout = 5000", null).use { it.moveToFirst() } }
    }

    override fun onCreate(db: SQLiteDatabase) {
        createChatSessionsTable(db)
        createChatMessagesV5Table(db, "chat_messages")
        createChatIndexes(db)

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS memories (
                id TEXT PRIMARY KEY,
                category TEXT NOT NULL,
                fact TEXT NOT NULL,
                confidence REAL NOT NULL DEFAULT 0.9,
                importance INTEGER NOT NULL DEFAULT 3,
                created_at_ms INTEGER NOT NULL DEFAULT 0,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS navigation_guides (
                id TEXT PRIMARY KEY,
                app_name TEXT NOT NULL,
                trigger_phrase TEXT NOT NULL,
                steps TEXT NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS contacts_vault (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                phone TEXT NOT NULL,
                nickname TEXT NOT NULL DEFAULT '',
                notes TEXT NOT NULL DEFAULT '',
                photo_uri TEXT NOT NULL DEFAULT '',
                source TEXT NOT NULL DEFAULT 'local',
                updated_at_ms INTEGER NOT NULL,
                given_name TEXT NOT NULL DEFAULT '',
                family_name TEXT NOT NULL DEFAULT '',
                email TEXT NOT NULL DEFAULT '',
                organization TEXT NOT NULL DEFAULT '',
                job_title TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS contact_aliases (
                id TEXT PRIMARY KEY,
                alias TEXT NOT NULL,
                target_name TEXT NOT NULL,
                phone TEXT NOT NULL DEFAULT '',
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        createRemindersTableV8(db)

        createDailyLiveHubTablesAndIndexes(db)
        createGreetingSessionStateTable(db)
    }

    private fun createRemindersTableV8(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS reminders (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                due_at_ms INTEGER,
                completed INTEGER NOT NULL DEFAULT 0,
                notes TEXT NOT NULL DEFAULT '',
                created_at_ms INTEGER NOT NULL,
                local_date TEXT NOT NULL DEFAULT '',
                local_time TEXT NOT NULL DEFAULT '',
                zone_id TEXT NOT NULL DEFAULT '',
                repeat_mode TEXT NOT NULL DEFAULT 'one_time',
                weekday_mask INTEGER NOT NULL DEFAULT 0,
                custom_interval_value INTEGER NOT NULL DEFAULT 1,
                custom_interval_unit TEXT NOT NULL DEFAULT 'hours',
                end_condition_type TEXT NOT NULL DEFAULT 'none',
                end_date_iso TEXT NOT NULL DEFAULT '',
                max_occurrences INTEGER NOT NULL DEFAULT 0,
                occurrences_fired INTEGER NOT NULL DEFAULT 0,
                priority TEXT NOT NULL DEFAULT 'normal',
                urgent_dnd_override INTEGER NOT NULL DEFAULT 0,
                spoken_mode TEXT NOT NULL DEFAULT 'smart_quiet',
                lead_alert_minutes INTEGER NOT NULL DEFAULT 0,
                is_paused INTEGER NOT NULL DEFAULT 0,
                is_missed INTEGER NOT NULL DEFAULT 0,
                voice_cache_path TEXT NOT NULL DEFAULT '',
                voice_cache_hash TEXT NOT NULL DEFAULT '',
                last_triggered_epoch_ms INTEGER NOT NULL DEFAULT 0,
                last_audio_fallback_reason TEXT NOT NULL DEFAULT '',
                updated_at_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_reminders_active_due ON reminders(completed, is_paused, due_at_ms ASC)"
        )
    }

    private fun createGreetingSessionStateTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS greeting_session_state (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                last_session_end_ts INTEGER NOT NULL DEFAULT 0,
                last_session_modality TEXT NOT NULL DEFAULT 'HOME',
                last_topic_hint TEXT NOT NULL DEFAULT '',
                last_greeting_mode TEXT NOT NULL DEFAULT '',
                greeted_day_key TEXT NOT NULL DEFAULT '',
                recent_openings_json TEXT NOT NULL DEFAULT '[]',
                updated_at_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
    }

    private fun createDailyLiveHubTablesAndIndexes(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS daily_live_hubs (
                day_key TEXT PRIMARY KEY,
                hub_session_id TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                last_active_at INTEGER NOT NULL,
                last_spoken_language TEXT NOT NULL DEFAULT 'hinglish',
                active_modes_used TEXT NOT NULL DEFAULT '',
                session_count INTEGER NOT NULL DEFAULT 0,
                last_briefed_autoreply_ts INTEGER NOT NULL DEFAULT 0,
                rolled_over INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY(hub_session_id) REFERENCES chat_sessions(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS live_session_segments (
                segment_id TEXT PRIMARY KEY,
                day_key TEXT NOT NULL,
                mode TEXT NOT NULL,
                started_at INTEGER NOT NULL,
                ended_at INTEGER,
                last_heartbeat_at INTEGER NOT NULL,
                entry_trigger TEXT NOT NULL DEFAULT 'USER_REENTRY',
                closing_reason TEXT NOT NULL DEFAULT '',
                away_duration_ms INTEGER NOT NULL DEFAULT 0,
                briefed_autoreply_count INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY(day_key) REFERENCES daily_live_hubs(day_key) ON DELETE CASCADE
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS daily_memory_state (
                day_key TEXT PRIMARY KEY,
                version INTEGER NOT NULL DEFAULT 1,
                summary_bullets_json TEXT NOT NULL DEFAULT '[]',
                open_loops_json TEXT NOT NULL DEFAULT '[]',
                visual_notes_json TEXT NOT NULL DEFAULT '[]',
                last_closing_context TEXT NOT NULL DEFAULT '',
                turns_since_compaction INTEGER NOT NULL DEFAULT 0,
                compacted_turn_count INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                is_dirty INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY(day_key) REFERENCES daily_live_hubs(day_key) ON DELETE CASCADE
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS long_term_memory_facts (
                fact_id TEXT PRIMARY KEY,
                category TEXT NOT NULL DEFAULT 'FACT',
                content TEXT NOT NULL,
                confidence REAL NOT NULL DEFAULT 0.85,
                source_day_key TEXT NOT NULL DEFAULT '',
                updated_at INTEGER NOT NULL,
                is_active INTEGER NOT NULL DEFAULT 1
            )
            """.trimIndent()
        )

        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_daily_hubs_session ON daily_live_hubs(hub_session_id)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_segments_day_start ON live_session_segments(day_key, started_at ASC)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_segments_open ON live_session_segments(ended_at)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_lt_facts_active ON long_term_memory_facts(is_active, updated_at DESC)"
        )
    }

    private fun createChatSessionsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS chat_sessions (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                is_title_custom INTEGER NOT NULL DEFAULT 0,
                is_pinned INTEGER NOT NULL DEFAULT 0,
                pinned_at INTEGER,
                mode TEXT NOT NULL DEFAULT 'chat',
                last_message_preview TEXT NOT NULL DEFAULT '',
                message_count INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    private fun createChatMessagesV5Table(db: SQLiteDatabase, tableName: String) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $tableName (
                id TEXT PRIMARY KEY,
                session_id TEXT NOT NULL,
                role TEXT NOT NULL,
                text TEXT NOT NULL,
                timestamp_ms INTEGER NOT NULL,
                media_uri TEXT,
                metadata_json TEXT,
                tool_logs_json TEXT NOT NULL DEFAULT '[]',
                archived_from_chat INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY(session_id) REFERENCES chat_sessions(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
    }

    private fun createChatIndexes(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_sessions_sort ON chat_sessions(is_pinned DESC, updated_at DESC)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_messages_session_time ON chat_messages(session_id, timestamp_ms ASC)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_chat_ts ON chat_messages(timestamp_ms ASC)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            addColumnIfMissing(db, "memories", "importance", "INTEGER NOT NULL DEFAULT 3")
            addColumnIfMissing(db, "memories", "created_at_ms", "INTEGER NOT NULL DEFAULT 0")
            addColumnIfMissing(db, "contacts_vault", "photo_uri", "TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 3) {
            addColumnIfMissing(db, "chat_messages", "archived_from_chat", "INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 4) {
            addColumnIfMissing(db, "contacts_vault", "given_name", "TEXT NOT NULL DEFAULT ''")
            addColumnIfMissing(db, "contacts_vault", "family_name", "TEXT NOT NULL DEFAULT ''")
            addColumnIfMissing(db, "contacts_vault", "email", "TEXT NOT NULL DEFAULT ''")
            addColumnIfMissing(db, "contacts_vault", "organization", "TEXT NOT NULL DEFAULT ''")
            addColumnIfMissing(db, "contacts_vault", "job_title", "TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 5) {
            migrateChatMessagesToV5MultiSession(db)
        }
        if (oldVersion < 6) {
            createDailyLiveHubTablesAndIndexes(db)
        }
        if (oldVersion < 7) {
            createGreetingSessionStateTable(db)
        }
        if (oldVersion < 8) {
            migrateRemindersToV8(db)
        }
        // Ensure all core tables exist even on partial upgrades
        onCreate(db)
    }

    /**
     * Non-destructive v7 -> v8 Reminders-only migration:
     * - Adds structured wall-clock, recurrence, priority, spoken-mode, voice-cache, and idempotency columns.
     * - Cleans legacy Alarm/Timer metadata prefixes in notes (and drops any legacy Alarm/Timer-only tags)
     *   while preserving every existing user reminder intact without wiping data.
     * - Backfills `local_date`, `local_time`, and `zone_id` from existing `due_at_ms`.
     */
    internal fun migrateRemindersToV8(db: SQLiteDatabase) {
        val cols = getTableColumns(db, "reminders")
        if (cols.isEmpty()) {
            createRemindersTableV8(db)
            return
        }
        addColumnIfMissing(db, "reminders", "local_date", "TEXT NOT NULL DEFAULT ''")
        addColumnIfMissing(db, "reminders", "local_time", "TEXT NOT NULL DEFAULT ''")
        addColumnIfMissing(db, "reminders", "zone_id", "TEXT NOT NULL DEFAULT ''")
        addColumnIfMissing(db, "reminders", "repeat_mode", "TEXT NOT NULL DEFAULT 'one_time'")
        addColumnIfMissing(db, "reminders", "weekday_mask", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "reminders", "custom_interval_value", "INTEGER NOT NULL DEFAULT 1")
        addColumnIfMissing(db, "reminders", "custom_interval_unit", "TEXT NOT NULL DEFAULT 'hours'")
        addColumnIfMissing(db, "reminders", "end_condition_type", "TEXT NOT NULL DEFAULT 'none'")
        addColumnIfMissing(db, "reminders", "end_date_iso", "TEXT NOT NULL DEFAULT ''")
        addColumnIfMissing(db, "reminders", "max_occurrences", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "reminders", "occurrences_fired", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "reminders", "priority", "TEXT NOT NULL DEFAULT 'normal'")
        addColumnIfMissing(db, "reminders", "urgent_dnd_override", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "reminders", "spoken_mode", "TEXT NOT NULL DEFAULT 'smart_quiet'")
        addColumnIfMissing(db, "reminders", "lead_alert_minutes", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "reminders", "is_paused", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "reminders", "is_missed", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "reminders", "voice_cache_path", "TEXT NOT NULL DEFAULT ''")
        addColumnIfMissing(db, "reminders", "voice_cache_hash", "TEXT NOT NULL DEFAULT ''")
        addColumnIfMissing(db, "reminders", "last_triggered_epoch_ms", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "reminders", "last_audio_fallback_reason", "TEXT NOT NULL DEFAULT ''")
        addColumnIfMissing(db, "reminders", "updated_at_ms", "INTEGER NOT NULL DEFAULT 0")

        val hasLegacyKindCol = "kind" in cols || "type" in cols
        val defaultZone = ZoneId.systemDefault()

        db.beginTransaction()
        try {
            val selectSql = buildString {
                append("SELECT id, title, due_at_ms, notes, created_at_ms, local_date, local_time, zone_id, repeat_mode, priority")
                if ("kind" in cols) append(", kind")
                if ("type" in cols) append(", type")
                append(" FROM reminders")
            }
            val updates = mutableListOf<Pair<String, ContentValues>>()
            db.rawQuery(selectSql, null).use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val dueAtMs = if (c.isNull(2)) null else c.getLong(2)
                    val rawNotes = c.getString(3).orEmpty()
                    val createdAtMs = c.getLong(4)
                    val existingDate = c.getString(5).orEmpty()
                    val existingTime = c.getString(6).orEmpty()
                    val existingZone = c.getString(7).orEmpty()
                    val existingRepeat = c.getString(8).orEmpty()
                    val existingPriority = c.getString(9).orEmpty()

                    val parsedLegacy = parseLegacyReminderNotes(rawNotes)
                    val cv = ContentValues().apply {
                        put("notes", parsedLegacy.cleanedNotes)
                        put("updated_at_ms", createdAtMs)
                        if (existingPriority.isBlank() || existingPriority == "normal") {
                            if (parsedLegacy.isUrgent) put("priority", ReminderPriority.URGENT.wireValue)
                        }
                        if (existingRepeat.isBlank() || existingRepeat == "one_time") {
                            if (parsedLegacy.repeatMode != ReminderRepeatMode.ONE_TIME) {
                                put("repeat_mode", parsedLegacy.repeatMode.wireValue)
                                if (parsedLegacy.weekdayMask != 0) {
                                    put("weekday_mask", parsedLegacy.weekdayMask)
                                }
                            }
                        }
                        if (dueAtMs != null && dueAtMs > 0L && (existingDate.isBlank() || existingTime.isBlank())) {
                            val zdt = Instant.ofEpochMilli(dueAtMs).atZone(defaultZone)
                            put("local_date", zdt.toLocalDate().toString())
                            put("local_time", String.format(Locale.US, "%02d:%02d", zdt.hour, zdt.minute))
                            put("zone_id", existingZone.ifBlank { defaultZone.id })
                        } else if (existingZone.isBlank()) {
                            put("zone_id", defaultZone.id)
                        }
                        if (hasLegacyKindCol) {
                            if ("kind" in cols) put("kind", "reminder")
                            if ("type" in cols) put("type", "reminder")
                        }
                    }
                    updates.add(id to cv)
                }
            }
            updates.forEach { (id, cv) ->
                db.update("reminders", cv, "id = ?", arrayOf(id))
            }
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_reminders_active_due ON reminders(completed, is_paused, due_at_ms ASC)"
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun migrateChatMessagesToV5MultiSession(db: SQLiteDatabase) {
        createChatSessionsTable(db)
        val existingCols = getTableColumns(db, "chat_messages")
        if (existingCols.isEmpty()) {
            createChatMessagesV5Table(db, "chat_messages")
            createChatIndexes(db)
            return
        }
        if ("session_id" in existingCols) {
            addColumnIfMissing(db, "chat_messages", "media_uri", "TEXT")
            addColumnIfMissing(db, "chat_messages", "metadata_json", "TEXT")
            createChatIndexes(db)
            return
        }

        val hasArchivedCol = "archived_from_chat" in existingCols
        val hasToolLogsCol = "tool_logs_json" in existingCols

        runCatching { db.setForeignKeyConstraintsEnabled(false) }
        db.beginTransaction()
        try {
            db.execSQL("DROP TABLE IF EXISTS chat_messages_v5_tmp")
            createChatMessagesV5Table(db, "chat_messages_v5_tmp")

            var rowCount = 0
            var minTs = Long.MAX_VALUE
            var maxTs = 0L
            var latestText = ""
            db.rawQuery(
                "SELECT text, timestamp_ms FROM chat_messages ORDER BY timestamp_ms ASC",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    rowCount++
                    val txt = c.getString(0).orEmpty()
                    val ts = c.getLong(1)
                    if (ts < minTs) minTs = ts
                    if (ts >= maxTs) {
                        maxTs = ts
                        if (txt.isNotBlank()) latestText = txt
                    }
                }
            }

            if (rowCount > 0) {
                val now = System.currentTimeMillis()
                val createdAt = if (minTs == Long.MAX_VALUE || minTs <= 0L) now else minTs
                val updatedAt = if (maxTs <= 0L) createdAt else maxTs
                val preview = SessionTitleGenerator.sanitizePreviewSnippet(latestText)
                val sessionCv = ContentValues().apply {
                    put("id", LEGACY_MIGRATED_SESSION_ID)
                    put("title", LEGACY_MIGRATED_SESSION_TITLE)
                    put("is_title_custom", 1)
                    put("is_pinned", 0)
                    putNull("pinned_at")
                    put("mode", ChatSessionMode.CHAT.wireValue)
                    put("last_message_preview", preview)
                    put("message_count", rowCount)
                    put("created_at", createdAt)
                    put("updated_at", updatedAt)
                }
                db.insertWithOnConflict(
                    "chat_sessions",
                    null,
                    sessionCv,
                    SQLiteDatabase.CONFLICT_REPLACE
                )

                val toolLogsExpr = if (hasToolLogsCol) "COALESCE(tool_logs_json, '[]')" else "'[]'"
                val archivedExpr = if (hasArchivedCol) "COALESCE(archived_from_chat, 0)" else "0"
                db.execSQL(
                    """
                    INSERT INTO chat_messages_v5_tmp
                        (id, session_id, role, text, timestamp_ms, media_uri, metadata_json, tool_logs_json, archived_from_chat)
                    SELECT
                        id,
                        ?,
                        role,
                        text,
                        timestamp_ms,
                        NULL,
                        NULL,
                        $toolLogsExpr,
                        $archivedExpr
                    FROM chat_messages
                    """.trimIndent(),
                    arrayOf(LEGACY_MIGRATED_SESSION_ID)
                )
            }

            db.execSQL("DROP TABLE chat_messages")
            db.execSQL("ALTER TABLE chat_messages_v5_tmp RENAME TO chat_messages")
            createChatIndexes(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            runCatching { db.setForeignKeyConstraintsEnabled(true) }
        }
    }

    private fun getTableColumns(db: SQLiteDatabase, table: String): Set<String> {
        val existing = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (nameIdx >= 0) existing.add(c.getString(nameIdx))
            }
        }
        return existing
    }

    private fun addColumnIfMissing(db: SQLiteDatabase, table: String, column: String, definition: String) {
        val existing = getTableColumns(db, table)
        if (column !in existing) {
            runCatching { db.execSQL("ALTER TABLE $table ADD COLUMN $column $definition") }
        }
    }

    @Synchronized
    fun reloadAll() {
        refreshChatFlows()
        _longTermMemoryFacts.value = queryActiveLongTermFacts()
        _memories.value = queryMemories()
        _navigationGuides.value = queryNavigationGuides()
        _contacts.value = queryContacts()
        _contactAliases.value = queryAliases()
        _reminders.value = queryReminders()
    }

    // ── Local Chat Media File Storage (Never raw Base64 in SQLite) ──────────

    fun saveAttachmentMediaFile(
        sessionId: String,
        messageId: String,
        base64Data: String
    ): String? {
        if (base64Data.isBlank()) return null
        return runCatching {
            val cleanB64 = base64Data.substringAfter("base64,", base64Data).trim()
            val bytes = Base64.decode(cleanB64, Base64.DEFAULT)
            if (bytes.isEmpty()) return@runCatching null
            val safeSession = sessionId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "default" }
            val safeMsg = messageId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { UUID.randomUUID().toString() }
            val dir = File(File(appContext.filesDir, CHAT_MEDIA_DIR), safeSession)
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, "$safeMsg.jpg")
            outFile.writeBytes(bytes)
            outFile.absolutePath
        }.getOrNull()
    }

    /**
     * Persists an attached photo or video (and optional video thumbnail) into app-private
     * `files/chat_media/<sessionId>/` storage so large files never enter SQLite CursorWindow.
     * Returns `(savedMediaPath, savedThumbnailPath)`.
     */
    fun savePendingAttachmentFiles(
        sessionId: String,
        messageId: String,
        attachment: PendingChatAttachment
    ): Pair<String?, String?> {
        return runCatching {
            val safeSession = sessionId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "default" }
            val safeMsg = messageId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { UUID.randomUUID().toString() }
            val dir = File(File(appContext.filesDir, CHAT_MEDIA_DIR), safeSession)
            if (!dir.exists()) dir.mkdirs()

            val ext = when {
                attachment.mimeType.contains("mp4", ignoreCase = true) -> "mp4"
                attachment.mimeType.contains("webm", ignoreCase = true) -> "webm"
                attachment.isVideo -> "mp4"
                else -> "jpg"
            }
            val destFile = File(dir, "$safeMsg.$ext")
            val srcFile = attachment.localFilePath.takeIf { it.isNotBlank() }?.let(::File)
            var wrotePrimary = false
            if (srcFile != null && srcFile.exists() && srcFile.length() > 0L) {
                srcFile.inputStream().use { input ->
                    destFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                wrotePrimary = true
            } else if (!attachment.base64Data.isNullOrBlank()) {
                val cleanB64 = attachment.base64Data.substringAfter("base64,", attachment.base64Data).trim()
                val bytes = Base64.decode(cleanB64, Base64.DEFAULT)
                if (bytes.isNotEmpty()) {
                    destFile.writeBytes(bytes)
                    wrotePrimary = true
                }
            }

            if (!wrotePrimary) return@runCatching null to null

            var savedThumbPath: String? = null
            if (attachment.isVideo) {
                val thumbDest = File(dir, "${safeMsg}_thumb.jpg")
                val existingThumb = attachment.thumbnailFilePath?.takeIf { it.isNotBlank() }?.let(::File)
                if (existingThumb != null && existingThumb.exists() && existingThumb.length() > 0L) {
                    existingThumb.inputStream().use { input ->
                        thumbDest.outputStream().use { output -> input.copyTo(output) }
                    }
                    savedThumbPath = thumbDest.absolutePath
                } else {
                    runCatching {
                        val retriever = android.media.MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(destFile.absolutePath)
                            val frame = retriever.getFrameAtTime(0L, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            if (frame != null) {
                                thumbDest.outputStream().use { out ->
                                    frame.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, out)
                                }
                                frame.recycle()
                                savedThumbPath = thumbDest.absolutePath
                            }
                        } finally {
                            runCatching { retriever.release() }
                        }
                    }
                }
            }
            destFile.absolutePath to savedThumbPath
        }.getOrDefault(null to null)
    }

    private fun deleteMediaFilesForSessions(db: SQLiteDatabase, sessionIds: Collection<String>) {
        if (sessionIds.isEmpty()) return
        val placeholders = sessionIds.joinToString(",") { "?" }
        val mediaPaths = mutableListOf<String>()
        runCatching {
            db.rawQuery(
                "SELECT media_uri FROM chat_messages WHERE session_id IN ($placeholders) AND media_uri IS NOT NULL AND media_uri != ''",
                sessionIds.toTypedArray()
            ).use { c ->
                while (c.moveToNext()) {
                    val path = c.getString(0)?.trim().orEmpty()
                    if (path.isNotEmpty()) mediaPaths.add(path)
                }
            }
        }
        mediaPaths.forEach { path ->
            runCatching { File(path).takeIf { it.exists() }?.delete() }
        }
        sessionIds.forEach { sid ->
            val safeSession = sid.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            runCatching {
                val dir = File(File(appContext.filesDir, CHAT_MEDIA_DIR), safeSession)
                if (dir.exists()) dir.deleteRecursively()
            }
        }
    }

    private fun deleteAllChatMediaFiles() {
        runCatching {
            val root = File(appContext.filesDir, CHAT_MEDIA_DIR)
            if (root.exists()) root.deleteRecursively()
        }
    }

    // ── Multi-Session Chat History CRUD ─────────────────────────────────────

    @Synchronized
    private fun refreshChatFlows() {
        _dailyLiveHubs.value = queryAllDailyLiveHubs()
        _chatSessions.value = queryAllSessions()
        val allHistory = queryChatMessages(limit = 300, includeArchived = true)
        _historyMessages.value = allHistory
        _chatMessages.value = allHistory.filterNot { it.isArchivedFromChat }
    }

    @Synchronized
    fun queryAllSessions(limit: Int = 500): List<ChatSessionRecord> {
        val list = mutableListOf<ChatSessionRecord>()
        val safeLimit = limit.coerceIn(1, 1000)
        readableDatabase.rawQuery(
            """
            SELECT s.*,
                   dlh.day_key AS dlh_day_key,
                   dlh.active_modes_used AS dlh_modes,
                   dlh.session_count AS dlh_session_count,
                   dms.summary_bullets_json AS dms_bullets,
                   dms.last_closing_context AS dms_closing
            FROM chat_sessions s
            LEFT JOIN daily_live_hubs dlh ON dlh.hub_session_id = s.id
            LEFT JOIN daily_memory_state dms ON dms.day_key = dlh.day_key
            ORDER BY s.is_pinned DESC, COALESCE(s.pinned_at, s.updated_at) DESC, s.updated_at DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(safeLimit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(readSessionCursor(c))
            }
        }
        return list
    }

    @Synchronized
    fun getSessionById(sessionId: String): ChatSessionRecord? {
        if (sessionId.isBlank()) return null
        readableDatabase.rawQuery(
            """
            SELECT s.*,
                   dlh.day_key AS dlh_day_key,
                   dlh.active_modes_used AS dlh_modes,
                   dlh.session_count AS dlh_session_count,
                   dms.summary_bullets_json AS dms_bullets,
                   dms.last_closing_context AS dms_closing
            FROM chat_sessions s
            LEFT JOIN daily_live_hubs dlh ON dlh.hub_session_id = s.id
            LEFT JOIN daily_memory_state dms ON dms.day_key = dlh.day_key
            WHERE s.id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(sessionId)
        ).use { c ->
            return if (c.moveToFirst()) readSessionCursor(c) else null
        }
    }

    @Synchronized
    fun createSession(
        title: String,
        mode: ChatSessionMode = ChatSessionMode.CHAT,
        isTitleCustom: Boolean = false,
        createdAtMs: Long = System.currentTimeMillis(),
        id: String = "sess_${UUID.randomUUID().toString().replace("-", "").take(12)}",
        lastMessagePreview: String = ""
    ): ChatSessionRecord {
        val normalizedTitle = title.trim().ifBlank { "New Conversation" }
        val record = ChatSessionRecord(
            id = id,
            title = normalizedTitle,
            isTitleCustom = isTitleCustom,
            isPinned = false,
            pinnedAtMs = null,
            mode = mode,
            lastMessagePreview = SessionTitleGenerator.sanitizePreviewSnippet(lastMessagePreview),
            messageCount = 0,
            createdAtMs = createdAtMs,
            updatedAtMs = createdAtMs
        )
        val cv = sessionToContentValues(record)
        writableDatabase.insertWithOnConflict("chat_sessions", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        refreshChatFlows()
        return record
    }

    @Synchronized
    fun insertMessageAndTouchSession(
        sessionId: String,
        item: ChatMessageItem,
        fallbackMode: ChatSessionMode = ChatSessionMode.CHAT,
        fallbackTitle: String? = null
    ): ChatSessionRecord {
        val db = writableDatabase
        val effectiveSessionId = sessionId.ifBlank { item.sessionId }.ifBlank { LEGACY_MIGRATED_SESSION_ID }
        val persistedMediaUri = item.mediaUri
            ?: item.attachmentBase64?.takeIf { it.isNotBlank() }?.let { b64 ->
                saveAttachmentMediaFile(effectiveSessionId, item.id, b64)
            }
        val storedItem = item.copy(
            sessionId = effectiveSessionId,
            mediaUri = persistedMediaUri
        )

        db.beginTransaction()
        try {
            ensureSessionRowExistsLocked(
                db = db,
                sessionId = effectiveSessionId,
                fallbackTitle = fallbackTitle ?: SessionTitleGenerator.buildLocalFallbackTitle(
                    rawText = storedItem.text,
                    mode = fallbackMode,
                    hasImage = persistedMediaUri != null || !storedItem.attachmentBase64.isNullOrBlank()
                ),
                mode = fallbackMode,
                timestampMs = storedItem.timestampMs
            )

            val mergedMetadataJson = buildMessageMetadataJson(storedItem)
            val values = ContentValues().apply {
                put("id", storedItem.id)
                put("session_id", effectiveSessionId)
                put("role", storedItem.role)
                put("text", storedItem.text)
                put("timestamp_ms", storedItem.timestampMs)
                if (storedItem.mediaUri != null) put("media_uri", storedItem.mediaUri) else putNull("media_uri")
                if (mergedMetadataJson != null) put("metadata_json", mergedMetadataJson) else putNull("metadata_json")
                put("tool_logs_json", serializeToolLogs(storedItem.toolLogs))
                put("archived_from_chat", if (storedItem.isArchivedFromChat) 1 else 0)
            }
            db.insertWithOnConflict("chat_messages", null, values, SQLiteDatabase.CONFLICT_REPLACE)

            recomputeSessionMetadataLocked(
                db = db,
                sessionId = effectiveSessionId,
                touchedAtMs = storedItem.timestampMs
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        refreshChatFlows()
        return getSessionById(effectiveSessionId) ?: ChatSessionRecord(
            id = effectiveSessionId,
            title = fallbackTitle ?: "New Conversation",
            mode = fallbackMode,
            lastMessagePreview = SessionTitleGenerator.sanitizePreviewSnippet(storedItem.text),
            messageCount = 1,
            createdAtMs = storedItem.timestampMs,
            updatedAtMs = storedItem.timestampMs
        )
    }

    @Synchronized
    fun queryMessagesForSession(sessionId: String, limit: Int = 500): List<ChatMessageItem> {
        if (sessionId.isBlank()) return emptyList()
        val list = mutableListOf<ChatMessageItem>()
        val cursor = readableDatabase.query(
            "chat_messages",
            null,
            "session_id = ?",
            arrayOf(sessionId),
            null,
            null,
            "timestamp_ms ASC",
            limit.coerceIn(1, 1000).toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                list.add(readMessageCursor(c))
            }
        }
        return list
    }

    @Synchronized
    fun searchSessions(query: String): List<ChatSessionRecord> {
        val clean = query.trim()
        if (clean.isEmpty()) return queryAllSessions()
        val pattern = "%${clean.lowercase(Locale.ROOT)}%"
        val list = mutableListOf<ChatSessionRecord>()
        readableDatabase.rawQuery(
            """
            SELECT DISTINCT s.*,
                   dlh.day_key AS dlh_day_key,
                   dlh.active_modes_used AS dlh_modes,
                   dlh.session_count AS dlh_session_count,
                   dms.summary_bullets_json AS dms_bullets,
                   dms.last_closing_context AS dms_closing
            FROM chat_sessions s
            LEFT JOIN chat_messages m ON m.session_id = s.id
            LEFT JOIN daily_live_hubs dlh ON dlh.hub_session_id = s.id
            LEFT JOIN daily_memory_state dms ON dms.day_key = dlh.day_key
            WHERE LOWER(s.title) LIKE ?
               OR LOWER(s.last_message_preview) LIKE ?
               OR LOWER(COALESCE(m.text, '')) LIKE ?
               OR LOWER(COALESCE(dlh.day_key, '')) LIKE ?
               OR LOWER(COALESCE(dms.summary_bullets_json, '')) LIKE ?
               OR LOWER(COALESCE(dms.last_closing_context, '')) LIKE ?
            ORDER BY s.is_pinned DESC, COALESCE(s.pinned_at, s.updated_at) DESC, s.updated_at DESC
            LIMIT 300
            """.trimIndent(),
            arrayOf(pattern, pattern, pattern, pattern, pattern, pattern)
        ).use { c ->
            while (c.moveToNext()) {
                list.add(readSessionCursor(c))
            }
        }
        return list
    }

    @Synchronized
    fun togglePinSession(sessionId: String): ChatSessionRecord? {
        val current = getSessionById(sessionId) ?: return null
        val nextPinned = !current.isPinned
        val cv = ContentValues().apply {
            put("is_pinned", if (nextPinned) 1 else 0)
            if (nextPinned) put("pinned_at", System.currentTimeMillis()) else putNull("pinned_at")
        }
        writableDatabase.update("chat_sessions", cv, "id = ?", arrayOf(sessionId))
        refreshChatFlows()
        return getSessionById(sessionId)
    }

    @Synchronized
    fun renameSession(sessionId: String, newTitle: String): Boolean {
        val trimmed = newTitle.trim()
        if (sessionId.isBlank() || trimmed.isBlank()) return false
        val cv = ContentValues().apply {
            put("title", trimmed.take(80))
            put("is_title_custom", 1)
        }
        val rows = writableDatabase.update("chat_sessions", cv, "id = ?", arrayOf(sessionId))
        if (rows > 0) refreshChatFlows()
        return rows > 0
    }

    /**
     * Updates an auto-generated title ONLY when `is_title_custom == 0`.
     * Never overwrites a user-renamed title.
     */
    @Synchronized
    fun updateAutoTitleIfNotCustom(sessionId: String, generatedTitle: String): Boolean {
        val trimmed = generatedTitle.trim()
        if (sessionId.isBlank() || trimmed.isBlank()) return false
        val cv = ContentValues().apply {
            put("title", trimmed.take(80))
        }
        val rows = writableDatabase.update(
            "chat_sessions",
            cv,
            "id = ? AND is_title_custom = 0",
            arrayOf(sessionId)
        )
        if (rows > 0) refreshChatFlows()
        return rows > 0
    }

    /**
     * Permanently deletes a single chat session (including any linked Daily Live Hub,
     * its segments, and its daily memory state), its cascaded messages, and its
     * local media files. NEVER touches `long_term_memory_facts`, `memories`, guides,
     * contacts, or aliases.
     */
    @Synchronized
    fun deleteSessionPermanently(sessionId: String): Boolean {
        if (sessionId.isBlank()) return false
        val db = writableDatabase
        deleteMediaFilesForSessions(db, listOf(sessionId))
        var deleted = 0
        db.beginTransaction()
        try {
            deleteHubsForSessionsLocked(db, listOf(sessionId))
            // Foreign key ON DELETE CASCADE cleans chat_messages; explicit delete guards any legacy engine quirks
            db.delete("chat_messages", "session_id = ?", arrayOf(sessionId))
            deleted = db.delete("chat_sessions", "id = ?", arrayOf(sessionId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (deleted > 0) refreshChatFlows()
        return deleted > 0
    }

    /**
     * Bulk-deletes all unpinned chat sessions while keeping Pinned chats AND all
     * Long-Term Memories (`memories` and `long_term_memory_facts`) 100% untouched.
     */
    @Synchronized
    fun deleteAllUnpinnedSessions(): Int {
        val db = writableDatabase
        val unpinnedIds = mutableListOf<String>()
        db.rawQuery("SELECT id FROM chat_sessions WHERE is_pinned = 0", null).use { c ->
            while (c.moveToNext()) {
                unpinnedIds.add(c.getString(0))
            }
        }
        if (unpinnedIds.isEmpty()) return 0
        deleteMediaFilesForSessions(db, unpinnedIds)

        var deleted = 0
        db.beginTransaction()
        try {
            deleteHubsForSessionsLocked(db, unpinnedIds)
            val placeholders = unpinnedIds.joinToString(",") { "?" }
            db.delete("chat_messages", "session_id IN ($placeholders)", unpinnedIds.toTypedArray())
            deleted = db.delete("chat_sessions", "is_pinned = 0", null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        refreshChatFlows()
        return deleted
    }

    /**
     * Permanently clears all chat sessions, daily live hubs, segments, and daily memory state
     * (including pinned) while keeping Long-Term Memories (`memories` and `long_term_memory_facts`),
     * guides, contacts, and reminders 100% safe.
     */
    @Synchronized
    fun clearAllChatHistory(): Int {
        val db = writableDatabase
        deleteAllChatMediaFiles()
        var deletedSessions = 0
        db.beginTransaction()
        try {
            db.delete("live_session_segments", null, null)
            db.delete("daily_memory_state", null, null)
            db.delete("daily_live_hubs", null, null)
            db.delete("chat_messages", null, null)
            deletedSessions = db.delete("chat_sessions", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _dailyLiveHubs.value = emptyList()
        _chatSessions.value = emptyList()
        _chatMessages.value = emptyList()
        _historyMessages.value = emptyList()
        return deletedSessions
    }

    private fun deleteHubsForSessionsLocked(db: SQLiteDatabase, sessionIds: Collection<String>) {
        if (sessionIds.isEmpty()) return
        val placeholders = sessionIds.joinToString(",") { "?" }
        val dayKeys = mutableListOf<String>()
        db.rawQuery(
            "SELECT day_key FROM daily_live_hubs WHERE hub_session_id IN ($placeholders)",
            sessionIds.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                val dk = c.getString(0)?.trim().orEmpty()
                if (dk.isNotEmpty()) dayKeys.add(dk)
            }
        }
        if (dayKeys.isNotEmpty()) {
            val dkPlaceholders = dayKeys.joinToString(",") { "?" }
            val dkArgs = dayKeys.toTypedArray()
            db.delete("live_session_segments", "day_key IN ($dkPlaceholders)", dkArgs)
            db.delete("daily_memory_state", "day_key IN ($dkPlaceholders)", dkArgs)
            db.delete("daily_live_hubs", "day_key IN ($dkPlaceholders)", dkArgs)
        }
    }

    private fun ensureSessionRowExistsLocked(
        db: SQLiteDatabase,
        sessionId: String,
        fallbackTitle: String,
        mode: ChatSessionMode,
        timestampMs: Long
    ) {
        val exists = db.rawQuery(
            "SELECT 1 FROM chat_sessions WHERE id = ? LIMIT 1",
            arrayOf(sessionId)
        ).use { it.moveToFirst() }
        if (exists) return

        val cv = ContentValues().apply {
            put("id", sessionId)
            put("title", fallbackTitle.trim().ifBlank { "New Conversation" })
            put("is_title_custom", 0)
            put("is_pinned", 0)
            putNull("pinned_at")
            put("mode", mode.wireValue)
            put("last_message_preview", "")
            put("message_count", 0)
            put("created_at", timestampMs)
            put("updated_at", timestampMs)
        }
        db.insertWithOnConflict("chat_sessions", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    private fun recomputeSessionMetadataLocked(
        db: SQLiteDatabase,
        sessionId: String,
        touchedAtMs: Long
    ) {
        var count = 0
        var latestText = ""
        var latestTs = touchedAtMs
        db.rawQuery(
            "SELECT COUNT(*), MAX(timestamp_ms) FROM chat_messages WHERE session_id = ?",
            arrayOf(sessionId)
        ).use { c ->
            if (c.moveToFirst()) {
                count = c.getInt(0)
                val maxTs = c.getLong(1)
                if (maxTs > 0L) latestTs = maxOf(latestTs, maxTs)
            }
        }
        db.rawQuery(
            "SELECT text FROM chat_messages WHERE session_id = ? AND TRIM(text) != '' ORDER BY timestamp_ms DESC LIMIT 1",
            arrayOf(sessionId)
        ).use { c ->
            if (c.moveToFirst()) {
                latestText = c.getString(0).orEmpty()
            }
        }
        val cv = ContentValues().apply {
            put("message_count", count)
            put("last_message_preview", SessionTitleGenerator.sanitizePreviewSnippet(latestText))
            put("updated_at", latestTs)
        }
        db.update("chat_sessions", cv, "id = ?", arrayOf(sessionId))
    }

    private fun readSessionCursor(c: android.database.Cursor): ChatSessionRecord {
        val pinnedAtIdx = c.getColumnIndex("pinned_at")
        val pinnedAt = if (pinnedAtIdx >= 0 && !c.isNull(pinnedAtIdx)) c.getLong(pinnedAtIdx) else null
        val dlhDayKeyIdx = c.getColumnIndex("dlh_day_key")
        val dlhModesIdx = c.getColumnIndex("dlh_modes")
        val dlhCountIdx = c.getColumnIndex("dlh_session_count")
        val dmsBulletsIdx = c.getColumnIndex("dms_bullets")
        val dmsClosingIdx = c.getColumnIndex("dms_closing")

        val dayKey = if (dlhDayKeyIdx >= 0 && !c.isNull(dlhDayKeyIdx)) c.getString(dlhDayKeyIdx).orEmpty().trim() else ""
        val modesRaw = if (dlhModesIdx >= 0 && !c.isNull(dlhModesIdx)) c.getString(dlhModesIdx).orEmpty() else ""
        val hubSessionCount = if (dlhCountIdx >= 0 && !c.isNull(dlhCountIdx)) c.getInt(dlhCountIdx) else 0
        val rawBulletsJson = if (dmsBulletsIdx >= 0 && !c.isNull(dmsBulletsIdx)) c.getString(dmsBulletsIdx).orEmpty() else ""
        val rawClosing = if (dmsClosingIdx >= 0 && !c.isNull(dmsClosingIdx)) c.getString(dmsClosingIdx).orEmpty().trim() else ""

        val parsedModes = parseModesCsv(modesRaw)
        val firstBullet = parseJsonStringArray(rawBulletsJson).firstOrNull().orEmpty().trim()
        val hubSummaryPreview = firstBullet.ifEmpty { rawClosing }

        return ChatSessionRecord(
            id = c.getString(c.getColumnIndexOrThrow("id")),
            title = c.getString(c.getColumnIndexOrThrow("title")),
            isTitleCustom = c.getInt(c.getColumnIndexOrThrow("is_title_custom")) != 0,
            isPinned = c.getInt(c.getColumnIndexOrThrow("is_pinned")) != 0,
            pinnedAtMs = pinnedAt,
            mode = ChatSessionMode.fromWire(c.getString(c.getColumnIndexOrThrow("mode"))),
            lastMessagePreview = c.getString(c.getColumnIndexOrThrow("last_message_preview")).orEmpty(),
            messageCount = c.getInt(c.getColumnIndexOrThrow("message_count")),
            createdAtMs = c.getLong(c.getColumnIndexOrThrow("created_at")),
            updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at")),
            isDailyLiveHub = dayKey.isNotEmpty(),
            dayKey = dayKey,
            hubModesUsed = parsedModes,
            hubSessionCount = hubSessionCount,
            hubSummaryPreview = hubSummaryPreview
        )
    }

    private fun sessionToContentValues(s: ChatSessionRecord): ContentValues = ContentValues().apply {
        put("id", s.id)
        put("title", s.title)
        put("is_title_custom", if (s.isTitleCustom) 1 else 0)
        put("is_pinned", if (s.isPinned) 1 else 0)
        if (s.pinnedAtMs != null) put("pinned_at", s.pinnedAtMs) else putNull("pinned_at")
        put("mode", s.mode.wireValue)
        put("last_message_preview", s.lastMessagePreview)
        put("message_count", s.messageCount)
        put("created_at", s.createdAtMs)
        put("updated_at", s.updatedAtMs)
    }

    private fun buildMessageMetadataJson(item: ChatMessageItem): String? {
        if (item.metadataJson.isNullOrBlank() &&
            item.groundingSources.isEmpty() &&
            item.webSearchQueries.isEmpty()
        ) {
            return null
        }
        val obj = runCatching {
            val raw = item.metadataJson?.trim().orEmpty()
            if (raw.startsWith("{")) JSONObject(raw) else JSONObject()
        }.getOrElse { JSONObject() }

        if (item.groundingSources.isNotEmpty()) {
            val arr = JSONArray()
            item.groundingSources.forEach { src ->
                if (src.url.isNotBlank()) {
                    arr.put(JSONObject().put("title", src.title).put("url", src.url))
                }
            }
            if (arr.length() > 0) obj.put("groundingSources", arr)
        }
        if (item.webSearchQueries.isNotEmpty()) {
            val qArr = JSONArray()
            item.webSearchQueries.forEach { q ->
                if (q.isNotBlank()) qArr.put(q)
            }
            if (qArr.length() > 0) obj.put("webSearchQueries", qArr)
        }
        return if (obj.length() > 0) obj.toString() else null
    }

    private fun readMessageCursor(c: android.database.Cursor): ChatMessageItem {
        val archivedIdx = c.getColumnIndex("archived_from_chat")
        val sessionIdx = c.getColumnIndex("session_id")
        val mediaIdx = c.getColumnIndex("media_uri")
        val metaIdx = c.getColumnIndex("metadata_json")
        val logsJson = c.getString(c.getColumnIndexOrThrow("tool_logs_json")) ?: "[]"
        val archived = archivedIdx >= 0 && c.getInt(archivedIdx) != 0
        val sessionId = if (sessionIdx >= 0) c.getString(sessionIdx).orEmpty() else ""
        val mediaUri = if (mediaIdx >= 0 && !c.isNull(mediaIdx)) c.getString(mediaIdx) else null
        val metaJson = if (metaIdx >= 0 && !c.isNull(metaIdx)) c.getString(metaIdx) else null
        val metaObj = runCatching {
            val raw = metaJson?.trim().orEmpty()
            if (raw.startsWith("{")) JSONObject(raw) else null
        }.getOrNull()
        val parsedSources = buildList {
            val arr = metaObj?.optJSONArray("groundingSources")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val s = arr.optJSONObject(i) ?: continue
                    val url = s.optString("url", "").trim()
                    val title = s.optString("title", url).trim()
                    if (url.isNotEmpty()) add(GroundingSource(title = title.ifBlank { url }, url = url))
                }
            }
        }
        val parsedQueries = buildList {
            val qArr = metaObj?.optJSONArray("webSearchQueries")
            if (qArr != null) {
                for (i in 0 until qArr.length()) {
                    val q = qArr.optString(i, "").trim()
                    if (q.isNotEmpty()) add(q)
                }
            }
        }
        return ChatMessageItem(
            id = c.getString(c.getColumnIndexOrThrow("id")),
            role = c.getString(c.getColumnIndexOrThrow("role")),
            text = c.getString(c.getColumnIndexOrThrow("text")),
            timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms")),
            toolLogs = parseToolLogs(logsJson),
            groundingSources = parsedSources,
            webSearchQueries = parsedQueries,
            isArchivedFromChat = archived,
            sessionId = sessionId,
            mediaUri = mediaUri,
            metadataJson = metaJson
        )
    }

    // ── Legacy Flat Chat APIs (Preserved 100% for Backward Compatibility) ───

    @Synchronized
    fun queryChatMessages(limit: Int = 200, includeArchived: Boolean = false): List<ChatMessageItem> {
        val list = mutableListOf<ChatMessageItem>()
        val selection = if (includeArchived) null else "archived_from_chat = 0"
        val cursor = readableDatabase.query(
            "chat_messages",
            null,
            selection,
            null,
            null,
            null,
            "timestamp_ms ASC",
            limit.coerceIn(1, 500).toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                list.add(readMessageCursor(c))
            }
        }
        return list
    }

    @Synchronized
    fun upsertChatMessage(item: ChatMessageItem) {
        val targetSessionId = item.sessionId.ifBlank { LEGACY_MIGRATED_SESSION_ID }
        insertMessageAndTouchSession(
            sessionId = targetSessionId,
            item = item,
            fallbackMode = ChatSessionMode.CHAT,
            fallbackTitle = if (targetSessionId == LEGACY_MIGRATED_SESSION_ID) LEGACY_MIGRATED_SESSION_TITLE else null
        )
    }

    @Synchronized
    fun deleteChatMessage(id: String) {
        var affectedSessionId: String? = null
        readableDatabase.rawQuery(
            "SELECT session_id, media_uri FROM chat_messages WHERE id = ? LIMIT 1",
            arrayOf(id)
        ).use { c ->
            if (c.moveToFirst()) {
                affectedSessionId = c.getString(0)
                val mediaPath = if (!c.isNull(1)) c.getString(1) else null
                if (!mediaPath.isNullOrBlank()) {
                    runCatching { File(mediaPath).takeIf { it.exists() }?.delete() }
                }
            }
        }
        writableDatabase.delete("chat_messages", "id = ?", arrayOf(id))
        affectedSessionId?.let { sid ->
            recomputeSessionMetadataLocked(writableDatabase, sid, System.currentTimeMillis())
        }
        refreshChatFlows()
    }

    /**
     * Clears the active Chat screen while keeping all saved messages inside Conversation History.
     */
    @Synchronized
    fun archiveActiveChatView() {
        val cv = ContentValues().apply {
            put("archived_from_chat", 1)
        }
        writableDatabase.update("chat_messages", cv, "archived_from_chat = 0", null)
        refreshChatFlows()
    }

    /**
     * Permanently deletes all entries from both Chat and Conversation History while keeping Memories safe.
     */
    @Synchronized
    fun clearChatHistory() {
        clearAllChatHistory()
    }

    @Synchronized
    fun clearAllVaultData() {
        val db = writableDatabase
        deleteAllChatMediaFiles()
        db.beginTransaction()
        try {
            db.delete("live_session_segments", null, null)
            db.delete("daily_memory_state", null, null)
            db.delete("daily_live_hubs", null, null)
            db.delete("long_term_memory_facts", null, null)
            db.delete("chat_messages", null, null)
            db.delete("chat_sessions", null, null)
            db.delete("memories", null, null)
            db.delete("navigation_guides", null, null)
            db.delete("contacts_vault", null, null)
            db.delete("contact_aliases", null, null)
            db.delete("reminders", null, null)
            db.delete("greeting_session_state", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        reloadAll()
    }

    // ── Daily Live Memory Hub, Segments, Rolling State & Long-Term Facts ───

    fun submitSerializedWrite(task: () -> Unit) {
        singleWriterExecutor.execute {
            runCatching { task() }
        }
    }

    @Synchronized
    fun queryAllDailyLiveHubs(limit: Int = 180): List<DailyLiveHubRecord> {
        val list = mutableListOf<DailyLiveHubRecord>()
        readableDatabase.query(
            "daily_live_hubs",
            null,
            null,
            null,
            null,
            null,
            "day_key DESC",
            limit.coerceIn(1, 500).toString()
        ).use { c ->
            while (c.moveToNext()) {
                list.add(readDailyLiveHubCursor(c))
            }
        }
        return list
    }

    @Synchronized
    fun getDailyLiveHub(dayKey: String): DailyLiveHubRecord? {
        if (dayKey.isBlank()) return null
        readableDatabase.query(
            "daily_live_hubs",
            null,
            "day_key = ?",
            arrayOf(dayKey.trim()),
            null,
            null,
            null,
            "1"
        ).use { c ->
            return if (c.moveToFirst()) readDailyLiveHubCursor(c) else null
        }
    }

    @Synchronized
    fun getLatestDailyLiveHub(excludeDayKey: String? = null): DailyLiveHubRecord? {
        val selection = if (excludeDayKey.isNullOrBlank()) null else "day_key != ?"
        val args = if (excludeDayKey.isNullOrBlank()) null else arrayOf(excludeDayKey.trim())
        readableDatabase.query(
            "daily_live_hubs",
            null,
            selection,
            args,
            null,
            null,
            "day_key DESC",
            "1"
        ).use { c ->
            return if (c.moveToFirst()) readDailyLiveHubCursor(c) else null
        }
    }

    @Synchronized
    fun getUnrolledPreviousHubs(todayDayKey: String): List<DailyLiveHubRecord> {
        val list = mutableListOf<DailyLiveHubRecord>()
        readableDatabase.query(
            "daily_live_hubs",
            null,
            "day_key < ? AND rolled_over = 0",
            arrayOf(todayDayKey.trim()),
            null,
            null,
            "day_key ASC"
        ).use { c ->
            while (c.moveToNext()) {
                list.add(readDailyLiveHubCursor(c))
            }
        }
        return list
    }

    @Synchronized
    fun markHubRolledOver(dayKey: String) {
        if (dayKey.isBlank()) return
        val cv = ContentValues().apply {
            put("rolled_over", 1)
        }
        writableDatabase.update("daily_live_hubs", cv, "day_key = ?", arrayOf(dayKey.trim()))
        _dailyLiveHubs.value = queryAllDailyLiveHubs()
    }

    @Synchronized
    fun getOrCreateDailyLiveHub(
        dayKey: String,
        nowMs: Long = System.currentTimeMillis(),
        defaultLanguage: String = AssistantLanguage.HINGLISH.wireValue
    ): DailyLiveHubRecord {
        val cleanDayKey = dayKey.trim().ifEmpty { formatDayKey(nowMs) }
        val db = writableDatabase
        var hub: DailyLiveHubRecord
        db.beginTransaction()
        try {
            hub = ensureDailyLiveHubLocked(db, cleanDayKey, nowMs, defaultLanguage)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        refreshChatFlows()
        return hub
    }

    @Synchronized
    fun startLiveSegment(
        dayKey: String,
        mode: LiveHubMode,
        entryTrigger: EntryTrigger = EntryTrigger.USER_REENTRY,
        nowMs: Long = System.currentTimeMillis(),
        awayDurationMs: Long = 0L,
        defaultLanguage: String = AssistantLanguage.HINGLISH.wireValue
    ): Pair<DailyLiveHubRecord, LiveSessionSegmentRecord> {
        val cleanDayKey = dayKey.trim().ifEmpty { formatDayKey(nowMs) }
        val db = writableDatabase
        lateinit var updatedHub: DailyLiveHubRecord
        lateinit var segment: LiveSessionSegmentRecord
        db.beginTransaction()
        try {
            val baseHub = ensureDailyLiveHubLocked(db, cleanDayKey, nowMs, defaultLanguage)

            // Close any dangling open segment on this day as a clean mode transition
            val closeCv = ContentValues().apply {
                put("ended_at", nowMs)
                put("last_heartbeat_at", nowMs)
                put("closing_reason", "MODE_SWITCH")
            }
            db.update(
                "live_session_segments",
                closeCv,
                "day_key = ? AND ended_at IS NULL",
                arrayOf(cleanDayKey)
            )

            val segId = "seg_${cleanDayKey}_${UUID.randomUUID().toString().replace("-", "").take(8)}"
            val safeAwayMs = awayDurationMs.coerceAtLeast(0L)
            segment = LiveSessionSegmentRecord(
                segmentId = segId,
                dayKey = cleanDayKey,
                mode = mode,
                startedAtMs = nowMs,
                endedAtMs = null,
                lastHeartbeatAtMs = nowMs,
                entryTrigger = entryTrigger,
                closingReason = "",
                awayDurationMs = safeAwayMs,
                briefedAutoReplyCount = 0
            )
            val segCv = ContentValues().apply {
                put("segment_id", segment.segmentId)
                put("day_key", segment.dayKey)
                put("mode", segment.mode.wireValue)
                put("started_at", segment.startedAtMs)
                putNull("ended_at")
                put("last_heartbeat_at", segment.lastHeartbeatAtMs)
                put("entry_trigger", segment.entryTrigger.wireValue)
                put("closing_reason", "")
                put("away_duration_ms", safeAwayMs)
                put("briefed_autoreply_count", 0)
            }
            db.insertWithOnConflict("live_session_segments", null, segCv, SQLiteDatabase.CONFLICT_REPLACE)

            val mergedModes = (baseHub.activeModesUsed + mode).distinct()
            val modesCsv = mergedModes.joinToString(",") { it.wireValue }
            val nextCount = baseHub.sessionCount + 1
            val hubCv = ContentValues().apply {
                put("last_active_at", nowMs)
                put("active_modes_used", modesCsv)
                put("session_count", nextCount)
            }
            db.update("daily_live_hubs", hubCv, "day_key = ?", arrayOf(cleanDayKey))

            val sessCv = ContentValues().apply {
                put("updated_at", nowMs)
            }
            db.update("chat_sessions", sessCv, "id = ?", arrayOf(baseHub.hubSessionId))

            updatedHub = baseHub.copy(
                lastActiveAtMs = nowMs,
                activeModesUsed = mergedModes,
                sessionCount = nextCount
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        refreshChatFlows()
        return updatedHub to segment
    }

    @Synchronized
    fun touchLiveSegmentHeartbeat(
        segmentId: String,
        dayKey: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (segmentId.isBlank()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val segCv = ContentValues().apply {
                put("last_heartbeat_at", nowMs)
            }
            db.update(
                "live_session_segments",
                segCv,
                "segment_id = ? AND ended_at IS NULL",
                arrayOf(segmentId)
            )
            if (dayKey.isNotBlank()) {
                val hubCv = ContentValues().apply {
                    put("last_active_at", nowMs)
                }
                db.update("daily_live_hubs", hubCv, "day_key = ?", arrayOf(dayKey.trim()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun endLiveSegment(
        segmentId: String,
        endedAtMs: Long = System.currentTimeMillis(),
        closingReason: String = "USER_ENDED",
        briefedAutoReplyCount: Int? = null
    ): LiveSessionSegmentRecord? {
        if (segmentId.isBlank()) return null
        val db = writableDatabase
        var result: LiveSessionSegmentRecord? = null
        db.beginTransaction()
        try {
            var dayKey = ""
            db.query(
                "live_session_segments",
                null,
                "segment_id = ?",
                arrayOf(segmentId),
                null,
                null,
                null,
                "1"
            ).use { c ->
                if (c.moveToFirst()) {
                    val existing = readSegmentCursor(c)
                    dayKey = existing.dayKey
                    val cv = ContentValues().apply {
                        put("ended_at", maxOf(endedAtMs, existing.startedAtMs))
                        put("last_heartbeat_at", maxOf(endedAtMs, existing.lastHeartbeatAtMs))
                        put("closing_reason", closingReason.trim().ifBlank { "USER_ENDED" })
                        if (briefedAutoReplyCount != null) {
                            put("briefed_autoreply_count", briefedAutoReplyCount.coerceAtLeast(0))
                        }
                    }
                    db.update("live_session_segments", cv, "segment_id = ?", arrayOf(segmentId))
                }
            }
            if (dayKey.isNotBlank()) {
                val hubCv = ContentValues().apply {
                    put("last_active_at", endedAtMs)
                }
                db.update("daily_live_hubs", hubCv, "day_key = ?", arrayOf(dayKey))
            }
            db.query(
                "live_session_segments",
                null,
                "segment_id = ?",
                arrayOf(segmentId),
                null,
                null,
                null,
                "1"
            ).use { c ->
                if (c.moveToFirst()) result = readSegmentCursor(c)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _dailyLiveHubs.value = queryAllDailyLiveHubs()
        return result
    }

    @Synchronized
    fun healOrphanLiveSegments(nowMs: Long = System.currentTimeMillis()): Int {
        val db = writableDatabase
        var healed = 0
        db.beginTransaction()
        try {
            val orphans = mutableListOf<LiveSessionSegmentRecord>()
            db.query(
                "live_session_segments",
                null,
                "ended_at IS NULL",
                null,
                null,
                null,
                "started_at ASC"
            ).use { c ->
                while (c.moveToNext()) {
                    orphans.add(readSegmentCursor(c))
                }
            }
            for (seg in orphans) {
                val safeEnd = when {
                    seg.lastHeartbeatAtMs > 0L -> maxOf(seg.lastHeartbeatAtMs, seg.startedAtMs)
                    seg.startedAtMs > 0L -> seg.startedAtMs
                    else -> nowMs
                }
                val cv = ContentValues().apply {
                    put("ended_at", safeEnd)
                    put("closing_reason", "UNEXPECTED_EXIT")
                }
                healed += db.update(
                    "live_session_segments",
                    cv,
                    "segment_id = ? AND ended_at IS NULL",
                    arrayOf(seg.segmentId)
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (healed > 0) {
            _dailyLiveHubs.value = queryAllDailyLiveHubs()
        }
        return healed
    }

    @Synchronized
    fun getSegmentsForDay(dayKey: String): List<LiveSessionSegmentRecord> {
        if (dayKey.isBlank()) return emptyList()
        val list = mutableListOf<LiveSessionSegmentRecord>()
        readableDatabase.query(
            "live_session_segments",
            null,
            "day_key = ?",
            arrayOf(dayKey.trim()),
            null,
            null,
            "started_at ASC"
        ).use { c ->
            while (c.moveToNext()) {
                list.add(readSegmentCursor(c))
            }
        }
        return list
    }

    @Synchronized
    fun getLastEndedSegment(dayKey: String? = null): LiveSessionSegmentRecord? {
        val selection = if (dayKey.isNullOrBlank()) {
            "ended_at IS NOT NULL"
        } else {
            "day_key = ? AND ended_at IS NOT NULL"
        }
        val args = if (dayKey.isNullOrBlank()) null else arrayOf(dayKey.trim())
        readableDatabase.query(
            "live_session_segments",
            null,
            selection,
            args,
            null,
            null,
            "ended_at DESC, started_at DESC",
            "1"
        ).use { c ->
            return if (c.moveToFirst()) readSegmentCursor(c) else null
        }
    }

    @Synchronized
    fun updateHubBriefedAutoReplyWatermark(dayKey: String, watermarkTs: Long) {
        if (dayKey.isBlank() || watermarkTs <= 0L) return
        val db = writableDatabase
        val current = getDailyLiveHub(dayKey)?.lastBriefedAutoReplyTs ?: 0L
        if (watermarkTs <= current) return
        val cv = ContentValues().apply {
            put("last_briefed_autoreply_ts", watermarkTs)
        }
        db.update("daily_live_hubs", cv, "day_key = ?", arrayOf(dayKey.trim()))
        _dailyLiveHubs.value = queryAllDailyLiveHubs()
    }

    @Synchronized
    fun updateHubLastSpokenLanguage(dayKey: String, languageWire: String) {
        if (dayKey.isBlank() || languageWire.isBlank()) return
        val normalized = AssistantLanguage.fromWire(languageWire).wireValue
        val cv = ContentValues().apply {
            put("last_spoken_language", normalized)
        }
        writableDatabase.update("daily_live_hubs", cv, "day_key = ?", arrayOf(dayKey.trim()))
        _dailyLiveHubs.value = queryAllDailyLiveHubs()
    }

    @Synchronized
    fun appendDailyHubTurn(
        dayKey: String,
        segmentId: String?,
        role: String,
        text: String,
        timestampMs: Long = System.currentTimeMillis(),
        languageWire: String? = null,
        mode: LiveHubMode = LiveHubMode.VOICE,
        isVisualTurn: Boolean = false,
        mediaUri: String? = null,
        metadataJson: String? = null,
        messageId: String = "hub_${if (role == "user") "u" else "a"}_${UUID.randomUUID().toString().replace("-", "").take(8)}"
    ): Pair<ChatSessionRecord, DailyMemoryState> {
        val cleanDayKey = dayKey.trim().ifEmpty { formatDayKey(timestampMs) }
        val cleanText = text.trim()
        val db = writableDatabase
        lateinit var hubSessionId: String
        lateinit var memState: DailyMemoryState
        db.beginTransaction()
        try {
            val hub = ensureDailyLiveHubLocked(
                db = db,
                dayKey = cleanDayKey,
                nowMs = timestampMs,
                defaultLanguage = languageWire ?: AssistantLanguage.HINGLISH.wireValue
            )
            hubSessionId = hub.hubSessionId

            val metaObj = runCatching {
                val raw = metadataJson?.trim().orEmpty()
                if (raw.startsWith("{")) JSONObject(raw) else JSONObject()
            }.getOrElse { JSONObject() }
            metaObj.put("mode", if (mode == LiveHubMode.VOICE) ChatSessionMode.LIVE_CALL.wireValue else ChatSessionMode.LIVE_VISION.wireValue)
            metaObj.put("hub_mode", mode.wireValue)
            metaObj.put("day_key", cleanDayKey)
            if (!segmentId.isNullOrBlank()) metaObj.put("segment_id", segmentId)
            if (isVisualTurn) metaObj.put("is_visual_turn", true)

            val cv = ContentValues().apply {
                put("id", messageId)
                put("session_id", hubSessionId)
                put("role", role)
                put("text", cleanText)
                put("timestamp_ms", timestampMs)
                if (!mediaUri.isNullOrBlank()) put("media_uri", mediaUri) else putNull("media_uri")
                put("metadata_json", metaObj.toString())
                put("tool_logs_json", "[]")
                put("archived_from_chat", 0)
            }
            db.insertWithOnConflict("chat_messages", null, cv, SQLiteDatabase.CONFLICT_REPLACE)

            recomputeSessionMetadataLocked(db, hubSessionId, timestampMs)

            val existingState = readDailyMemoryStateLocked(db, cleanDayKey)
                ?: DailyMemoryState(dayKey = cleanDayKey, updatedAtMs = timestampMs)
            val nextTurnsSince = if (cleanText.isNotEmpty() && role == "assistant") {
                existingState.turnsSinceCompaction + 1
            } else {
                existingState.turnsSinceCompaction
            }
            val nextVisualNotes = if (isVisualTurn && cleanText.isNotEmpty()) {
                val timeTag = formatClockShort(timestampMs)
                val snippet = cleanText.replace(Regex("\\s+"), " ").take(120)
                val note = "[$timeTag · ${mode.shortLabel}] $snippet"
                (existingState.visualNotes + note).distinct().takeLast(5)
            } else {
                existingState.visualNotes
            }
            val nextClosing = if (role == "assistant" && cleanText.isNotEmpty()) {
                cleanText.replace(Regex("\\s+"), " ").take(180)
            } else {
                existingState.lastClosingContext
            }
            memState = existingState.copy(
                visualNotes = nextVisualNotes,
                lastClosingContext = nextClosing,
                turnsSinceCompaction = nextTurnsSince,
                updatedAtMs = timestampMs,
                isDirty = true
            )
            saveDailyMemoryStateLocked(db, memState)

            val mergedModes = (hub.activeModesUsed + mode).distinct()
            val hubCv = ContentValues().apply {
                put("last_active_at", timestampMs)
                put("active_modes_used", mergedModes.joinToString(",") { it.wireValue })
                if (!languageWire.isNullOrBlank()) {
                    put("last_spoken_language", AssistantLanguage.fromWire(languageWire).wireValue)
                }
            }
            db.update("daily_live_hubs", hubCv, "day_key = ?", arrayOf(cleanDayKey))

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        refreshChatFlows()
        val session = getSessionById(hubSessionId) ?: ChatSessionRecord(
            id = hubSessionId,
            title = formatStoredHubTitle(cleanDayKey),
            mode = ChatSessionMode.LIVE_CALL,
            isDailyLiveHub = true,
            dayKey = cleanDayKey
        )
        return session to memState
    }

    @Synchronized
    fun softDeleteRecentHubTurnsAndMarkDirty(
        dayKey: String,
        lastTurnCount: Int = 2,
        query: String = ""
    ): Int {
        val hub = getDailyLiveHub(dayKey) ?: return 0
        val db = writableDatabase
        var removedCount = 0
        val cleanQuery = query.trim().lowercase(Locale.ROOT)
        db.beginTransaction()
        try {
            val allMsgs = mutableListOf<ChatMessageItem>()
            db.query(
                "chat_messages",
                null,
                "session_id = ?",
                arrayOf(hub.hubSessionId),
                null,
                null,
                "timestamp_ms ASC"
            ).use { c ->
                while (c.moveToNext()) {
                    allMsgs.add(readMessageCursor(c))
                }
            }

            val idsToDelete = if (cleanQuery.isNotEmpty()) {
                val matching = allMsgs.filter { it.text.lowercase(Locale.ROOT).contains(cleanQuery) }
                if (matching.isNotEmpty()) {
                    val matchedIds = mutableSetOf<String>()
                    for (i in allMsgs.indices) {
                        if (allMsgs[i].text.lowercase(Locale.ROOT).contains(cleanQuery)) {
                            matchedIds.add(allMsgs[i].id)
                            if (allMsgs[i].role == "user" && i + 1 < allMsgs.size && allMsgs[i + 1].role == "assistant") {
                                matchedIds.add(allMsgs[i + 1].id)
                            }
                        }
                    }
                    matchedIds.toList().takeLast(lastTurnCount.coerceAtLeast(1))
                } else {
                    allMsgs.takeLast(lastTurnCount.coerceIn(1, 4)).map { it.id }
                }
            } else {
                allMsgs.takeLast(lastTurnCount.coerceIn(1, 4)).map { it.id }
            }

            if (idsToDelete.isNotEmpty()) {
                val idSet = idsToDelete.toSet()
                allMsgs.filter { it.id in idSet && !it.mediaUri.isNullOrBlank() }.forEach { m ->
                    runCatching { File(m.mediaUri!!).takeIf { it.exists() }?.delete() }
                }
                val placeholders = idsToDelete.joinToString(",") { "?" }
                removedCount = db.delete(
                    "chat_messages",
                    "id IN ($placeholders)",
                    idsToDelete.toTypedArray()
                )
            }

            val existingState = readDailyMemoryStateLocked(db, dayKey)
            if (existingState != null) {
                val filteredBullets = if (cleanQuery.isNotEmpty()) {
                    existingState.summaryBullets.filterNot { it.lowercase(Locale.ROOT).contains(cleanQuery) }
                } else {
                    existingState.summaryBullets.dropLast(1)
                }
                val filteredLoops = if (cleanQuery.isNotEmpty()) {
                    existingState.openLoops.filterNot { it.lowercase(Locale.ROOT).contains(cleanQuery) }
                } else {
                    existingState.openLoops
                }
                val filteredVisual = if (cleanQuery.isNotEmpty()) {
                    existingState.visualNotes.filterNot { it.lowercase(Locale.ROOT).contains(cleanQuery) }
                } else {
                    existingState.visualNotes.dropLast(1)
                }
                val nextClosing = if (cleanQuery.isEmpty() || existingState.lastClosingContext.lowercase(Locale.ROOT).contains(cleanQuery)) {
                    ""
                } else {
                    existingState.lastClosingContext
                }
                saveDailyMemoryStateLocked(
                    db,
                    existingState.copy(
                        summaryBullets = filteredBullets,
                        openLoops = filteredLoops,
                        visualNotes = filteredVisual,
                        lastClosingContext = nextClosing,
                        turnsSinceCompaction = existingState.turnsSinceCompaction + 1,
                        updatedAtMs = System.currentTimeMillis(),
                        isDirty = true
                    )
                )
            }
            recomputeSessionMetadataLocked(db, hub.hubSessionId, System.currentTimeMillis())
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        refreshChatFlows()
        return removedCount
    }

    @Synchronized
    fun getDailyMemoryState(dayKey: String): DailyMemoryState? {
        if (dayKey.isBlank()) return null
        return readDailyMemoryStateLocked(readableDatabase, dayKey.trim())
    }

    @Synchronized
    fun saveDailyMemoryState(state: DailyMemoryState): DailyMemoryState {
        val db = writableDatabase
        val normalized = state.copy(
            summaryBullets = state.summaryBullets.map { it.trim() }.filter { it.isNotEmpty() }.takeLast(8),
            openLoops = state.openLoops.map { it.trim() }.filter { it.isNotEmpty() }.takeLast(5),
            visualNotes = state.visualNotes.map { it.trim() }.filter { it.isNotEmpty() }.takeLast(5),
            lastClosingContext = state.lastClosingContext.trim().take(240),
            updatedAtMs = if (state.updatedAtMs > 0L) state.updatedAtMs else System.currentTimeMillis()
        )
        db.beginTransaction()
        try {
            ensureDailyLiveHubLocked(
                db = db,
                dayKey = normalized.dayKey,
                nowMs = normalized.updatedAtMs,
                defaultLanguage = AssistantLanguage.HINGLISH.wireValue
            )
            saveDailyMemoryStateLocked(db, normalized)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _chatSessions.value = queryAllSessions()
        return normalized
    }

    @Synchronized
    fun upsertLongTermFact(
        content: String,
        category: LongTermFactCategory = LongTermFactCategory.FACT,
        confidence: Float = 0.85f,
        sourceDayKey: String = formatDayKey(),
        factId: String? = null
    ): LongTermMemoryFactRecord {
        val cleanContent = content.trim()
        val nowMs = System.currentTimeMillis()
        val existing = _longTermMemoryFacts.value.firstOrNull {
            (factId != null && it.factId == factId) ||
                (it.isActive && it.content.equals(cleanContent, ignoreCase = true))
        }
        val record = LongTermMemoryFactRecord(
            factId = existing?.factId ?: factId ?: "ltf_${UUID.randomUUID().toString().replace("-", "").take(10)}",
            category = category,
            content = cleanContent,
            confidence = confidence.coerceIn(0.1f, 1.0f),
            sourceDayKey = sourceDayKey.ifBlank { existing?.sourceDayKey ?: formatDayKey(nowMs) },
            updatedAtMs = nowMs,
            isActive = true
        )
        val cv = ContentValues().apply {
            put("fact_id", record.factId)
            put("category", record.category.wireValue)
            put("content", record.content)
            put("confidence", record.confidence)
            put("source_day_key", record.sourceDayKey)
            put("updated_at", record.updatedAtMs)
            put("is_active", 1)
        }
        writableDatabase.insertWithOnConflict("long_term_memory_facts", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        _longTermMemoryFacts.value = queryActiveLongTermFacts()
        return record
    }

    @Synchronized
    fun queryActiveLongTermFacts(limit: Int = 60): List<LongTermMemoryFactRecord> {
        val list = mutableListOf<LongTermMemoryFactRecord>()
        readableDatabase.query(
            "long_term_memory_facts",
            null,
            "is_active = 1",
            null,
            null,
            null,
            "confidence DESC, updated_at DESC",
            limit.coerceIn(1, 200).toString()
        ).use { c ->
            while (c.moveToNext()) {
                list.add(readLongTermFactCursor(c))
            }
        }
        return list
    }

    @Synchronized
    fun deactivateLongTermFactByQuery(query: String): Int {
        val clean = query.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return 0
        val matches = queryActiveLongTermFacts(200).filter {
            it.content.lowercase(Locale.ROOT).contains(clean)
        }
        if (matches.isEmpty()) return 0
        val db = writableDatabase
        var updated = 0
        val nowMs = System.currentTimeMillis()
        db.beginTransaction()
        try {
            for (fact in matches) {
                val cv = ContentValues().apply {
                    put("is_active", 0)
                    put("updated_at", nowMs)
                }
                updated += db.update("long_term_memory_facts", cv, "fact_id = ?", arrayOf(fact.factId))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _longTermMemoryFacts.value = queryActiveLongTermFacts()
        return updated
    }

    private fun ensureDailyLiveHubLocked(
        db: SQLiteDatabase,
        dayKey: String,
        nowMs: Long,
        defaultLanguage: String
    ): DailyLiveHubRecord {
        db.query(
            "daily_live_hubs",
            null,
            "day_key = ?",
            arrayOf(dayKey),
            null,
            null,
            null,
            "1"
        ).use { c ->
            if (c.moveToFirst()) {
                val existing = readDailyLiveHubCursor(c)
                ensureSessionRowExistsLocked(
                    db = db,
                    sessionId = existing.hubSessionId,
                    fallbackTitle = formatStoredHubTitle(dayKey),
                    mode = ChatSessionMode.LIVE_CALL,
                    timestampMs = existing.createdAtMs
                )
                return existing
            }
        }

        val hubSessionId = "hub_${dayKey}"
        ensureSessionRowExistsLocked(
            db = db,
            sessionId = hubSessionId,
            fallbackTitle = formatStoredHubTitle(dayKey),
            mode = ChatSessionMode.LIVE_CALL,
            timestampMs = nowMs
        )
        val langWire = AssistantLanguage.fromWire(defaultLanguage).wireValue
        val hubCv = ContentValues().apply {
            put("day_key", dayKey)
            put("hub_session_id", hubSessionId)
            put("created_at", nowMs)
            put("last_active_at", nowMs)
            put("last_spoken_language", langWire)
            put("active_modes_used", "")
            put("session_count", 0)
            put("last_briefed_autoreply_ts", 0L)
            put("rolled_over", 0)
        }
        db.insertWithOnConflict("daily_live_hubs", null, hubCv, SQLiteDatabase.CONFLICT_REPLACE)

        if (readDailyMemoryStateLocked(db, dayKey) == null) {
            saveDailyMemoryStateLocked(db, DailyMemoryState(dayKey = dayKey, updatedAtMs = nowMs))
        }

        return DailyLiveHubRecord(
            dayKey = dayKey,
            hubSessionId = hubSessionId,
            createdAtMs = nowMs,
            lastActiveAtMs = nowMs,
            lastSpokenLanguage = langWire,
            activeModesUsed = emptyList(),
            sessionCount = 0,
            lastBriefedAutoReplyTs = 0L,
            rolledOver = false
        )
    }

    private fun readDailyMemoryStateLocked(db: SQLiteDatabase, dayKey: String): DailyMemoryState? {
        db.query(
            "daily_memory_state",
            null,
            "day_key = ?",
            arrayOf(dayKey),
            null,
            null,
            null,
            "1"
        ).use { c ->
            if (!c.moveToFirst()) return null
            return DailyMemoryState(
                dayKey = c.getString(c.getColumnIndexOrThrow("day_key")),
                version = c.getInt(c.getColumnIndexOrThrow("version")),
                summaryBullets = parseJsonStringArray(c.getString(c.getColumnIndexOrThrow("summary_bullets_json"))),
                openLoops = parseJsonStringArray(c.getString(c.getColumnIndexOrThrow("open_loops_json"))),
                visualNotes = parseJsonStringArray(c.getString(c.getColumnIndexOrThrow("visual_notes_json"))),
                lastClosingContext = c.getString(c.getColumnIndexOrThrow("last_closing_context")).orEmpty(),
                turnsSinceCompaction = c.getInt(c.getColumnIndexOrThrow("turns_since_compaction")),
                compactedTurnCount = c.getInt(c.getColumnIndexOrThrow("compacted_turn_count")),
                updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at")),
                isDirty = c.getInt(c.getColumnIndexOrThrow("is_dirty")) != 0
            )
        }
    }

    private fun saveDailyMemoryStateLocked(db: SQLiteDatabase, state: DailyMemoryState) {
        val cv = ContentValues().apply {
            put("day_key", state.dayKey)
            put("version", state.version)
            put("summary_bullets_json", serializeJsonStringArray(state.summaryBullets))
            put("open_loops_json", serializeJsonStringArray(state.openLoops))
            put("visual_notes_json", serializeJsonStringArray(state.visualNotes))
            put("last_closing_context", state.lastClosingContext)
            put("turns_since_compaction", state.turnsSinceCompaction)
            put("compacted_turn_count", state.compactedTurnCount)
            put("updated_at", state.updatedAtMs)
            put("is_dirty", if (state.isDirty) 1 else 0)
        }
        db.insertWithOnConflict("daily_memory_state", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun readDailyLiveHubCursor(c: android.database.Cursor): DailyLiveHubRecord {
        return DailyLiveHubRecord(
            dayKey = c.getString(c.getColumnIndexOrThrow("day_key")),
            hubSessionId = c.getString(c.getColumnIndexOrThrow("hub_session_id")),
            createdAtMs = c.getLong(c.getColumnIndexOrThrow("created_at")),
            lastActiveAtMs = c.getLong(c.getColumnIndexOrThrow("last_active_at")),
            lastSpokenLanguage = c.getString(c.getColumnIndexOrThrow("last_spoken_language")).orEmpty(),
            activeModesUsed = parseModesCsv(c.getString(c.getColumnIndexOrThrow("active_modes_used")).orEmpty()),
            sessionCount = c.getInt(c.getColumnIndexOrThrow("session_count")),
            lastBriefedAutoReplyTs = c.getLong(c.getColumnIndexOrThrow("last_briefed_autoreply_ts")),
            rolledOver = c.getInt(c.getColumnIndexOrThrow("rolled_over")) != 0
        )
    }

    private fun readSegmentCursor(c: android.database.Cursor): LiveSessionSegmentRecord {
        val endedIdx = c.getColumnIndexOrThrow("ended_at")
        return LiveSessionSegmentRecord(
            segmentId = c.getString(c.getColumnIndexOrThrow("segment_id")),
            dayKey = c.getString(c.getColumnIndexOrThrow("day_key")),
            mode = LiveHubMode.fromWire(c.getString(c.getColumnIndexOrThrow("mode"))),
            startedAtMs = c.getLong(c.getColumnIndexOrThrow("started_at")),
            endedAtMs = if (c.isNull(endedIdx)) null else c.getLong(endedIdx),
            lastHeartbeatAtMs = c.getLong(c.getColumnIndexOrThrow("last_heartbeat_at")),
            entryTrigger = EntryTrigger.fromWire(c.getString(c.getColumnIndexOrThrow("entry_trigger"))),
            closingReason = c.getString(c.getColumnIndexOrThrow("closing_reason")).orEmpty(),
            awayDurationMs = c.getLong(c.getColumnIndexOrThrow("away_duration_ms")),
            briefedAutoReplyCount = c.getInt(c.getColumnIndexOrThrow("briefed_autoreply_count"))
        )
    }

    private fun readLongTermFactCursor(c: android.database.Cursor): LongTermMemoryFactRecord {
        return LongTermMemoryFactRecord(
            factId = c.getString(c.getColumnIndexOrThrow("fact_id")),
            category = LongTermFactCategory.fromWire(c.getString(c.getColumnIndexOrThrow("category"))),
            content = c.getString(c.getColumnIndexOrThrow("content")).orEmpty(),
            confidence = c.getFloat(c.getColumnIndexOrThrow("confidence")),
            sourceDayKey = c.getString(c.getColumnIndexOrThrow("source_day_key")).orEmpty(),
            updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at")),
            isActive = c.getInt(c.getColumnIndexOrThrow("is_active")) != 0
        )
    }

    private fun parseModesCsv(csv: String): List<LiveHubMode> {
        if (csv.isBlank()) return emptyList()
        return csv.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { LiveHubMode.fromWire(it) }
            .distinct()
    }

    private fun serializeJsonStringArray(items: List<String>): String {
        val arr = JSONArray()
        items.forEach { item ->
            val clean = item.trim()
            if (clean.isNotEmpty()) arr.put(clean)
        }
        return arr.toString()
    }

    private fun parseJsonStringArray(raw: String?): List<String> {
        val clean = raw?.trim().orEmpty()
        if (!clean.startsWith("[")) return emptyList()
        return runCatching {
            val arr = JSONArray(clean)
            buildList {
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i, "").trim()
                    if (value.isNotEmpty()) add(value)
                }
            }
        }.getOrDefault(emptyList())
    }

    // ── Memory Bank ─────────────────────────────────────────────────────────

    @Synchronized
    fun getAllMemories(): List<MemoryItem> = _memories.value.ifEmpty { queryMemories() }

    @Synchronized
    fun queryMemories(): List<MemoryItem> {
        val list = mutableListOf<MemoryItem>()
        val cursor = readableDatabase.query(
            "memories",
            null,
            null,
            null,
            null,
            null,
            "importance DESC, updated_at_ms DESC"
        )
        cursor.use { c ->
            val impIdx = c.getColumnIndex("importance")
            val createdIdx = c.getColumnIndex("created_at_ms")
            while (c.moveToNext()) {
                val updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at_ms"))
                val createdAt = if (createdIdx >= 0 && c.getLong(createdIdx) > 0L) c.getLong(createdIdx) else updatedAt
                val importance = if (impIdx >= 0) c.getInt(impIdx).coerceIn(1, 5) else 3
                list.add(
                    MemoryItem(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        category = MemoryCategory.fromWire(c.getString(c.getColumnIndexOrThrow("category"))),
                        fact = c.getString(c.getColumnIndexOrThrow("fact")),
                        confidence = c.getFloat(c.getColumnIndexOrThrow("confidence")),
                        importance = importance,
                        createdAtMs = createdAt,
                        updatedAtMs = updatedAt
                    )
                )
            }
        }
        return list
    }

    @Synchronized
    fun upsertMemory(
        fact: String,
        category: MemoryCategory = MemoryCategory.FACTS,
        id: String? = null,
        confidence: Float = 0.92f,
        importance: Int = 3
    ): MemoryItem {
        val cleanFact = fact.trim()
        val now = System.currentTimeMillis()
        val existing = _memories.value.firstOrNull {
            (id != null && it.id == id) || it.fact.equals(cleanFact, ignoreCase = true)
        }
        val item = MemoryItem(
            id = existing?.id ?: id ?: "mem_${UUID.randomUUID().toString().take(8)}",
            category = category,
            fact = cleanFact,
            confidence = confidence.coerceIn(0.1f, 1.0f),
            importance = importance.coerceIn(1, 5),
            createdAtMs = existing?.createdAtMs ?: now,
            updatedAtMs = now
        )
        val values = ContentValues().apply {
            put("id", item.id)
            put("category", item.category.wireValue)
            put("fact", item.fact)
            put("confidence", item.confidence)
            put("importance", item.importance)
            put("created_at_ms", item.createdAtMs)
            put("updated_at_ms", item.updatedAtMs)
        }
        writableDatabase.insertWithOnConflict("memories", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        _memories.value = queryMemories()
        return item
    }

    @Synchronized
    fun deleteMemory(id: String) {
        writableDatabase.delete("memories", "id = ?", arrayOf(id))
        _memories.value = queryMemories()
    }

    @Synchronized
    fun deleteMemoryByQuery(query: String): Int {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return 0
        val toDelete = _memories.value.filter { it.fact.lowercase().contains(q) }
        toDelete.forEach { writableDatabase.delete("memories", "id = ?", arrayOf(it.id)) }
        _memories.value = queryMemories()
        return toDelete.size
    }

    @Synchronized
    fun clearAllMemories() {
        writableDatabase.delete("memories", null, null)
        _memories.value = emptyList()
    }

    // ── Navigation Guides ───────────────────────────────────────────────────

    @Synchronized
    fun queryNavigationGuides(): List<NavigationGuideItem> {
        val list = mutableListOf<NavigationGuideItem>()
        val cursor = readableDatabase.query(
            "navigation_guides",
            null,
            null,
            null,
            null,
            null,
            "updated_at_ms DESC"
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                list.add(
                    NavigationGuideItem(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        appName = c.getString(c.getColumnIndexOrThrow("app_name")),
                        trigger = c.getString(c.getColumnIndexOrThrow("trigger_phrase")),
                        steps = c.getString(c.getColumnIndexOrThrow("steps")),
                        updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms"))
                    )
                )
            }
        }
        return list
    }

    @Synchronized
    fun upsertNavigationGuide(appName: String, trigger: String, steps: String, id: String? = null): NavigationGuideItem {
        val item = NavigationGuideItem(
            id = id ?: "guide_${UUID.randomUUID().toString().take(8)}",
            appName = appName.trim(),
            trigger = trigger.trim(),
            steps = steps.trim(),
            updatedAtMs = System.currentTimeMillis()
        )
        val values = ContentValues().apply {
            put("id", item.id)
            put("app_name", item.appName)
            put("trigger_phrase", item.trigger)
            put("steps", item.steps)
            put("updated_at_ms", item.updatedAtMs)
        }
        writableDatabase.insertWithOnConflict("navigation_guides", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        _navigationGuides.value = queryNavigationGuides()
        return item
    }

    @Synchronized
    fun deleteNavigationGuide(id: String) {
        writableDatabase.delete("navigation_guides", "id = ?", arrayOf(id))
        _navigationGuides.value = queryNavigationGuides()
    }

    // ── Smart Contacts & Spoken Aliases ─────────────────────────────────────

    @Synchronized
    fun getAllContacts(): List<ContactRecord> = _contacts.value.ifEmpty { queryContacts() }

    @Synchronized
    fun getAllContactAliases(): List<ContactAliasRecord> = _contactAliases.value.ifEmpty { queryAliases() }

    @Synchronized
    fun queryContacts(): List<ContactRecord> {
        val list = mutableListOf<ContactRecord>()
        val cursor = readableDatabase.query(
            "contacts_vault",
            null,
            null,
            null,
            null,
            null,
            "name COLLATE NOCASE ASC"
        )
        cursor.use { c ->
            val photoIdx = c.getColumnIndex("photo_uri")
            val givenIdx = c.getColumnIndex("given_name")
            val familyIdx = c.getColumnIndex("family_name")
            val emailIdx = c.getColumnIndex("email")
            val orgIdx = c.getColumnIndex("organization")
            val titleIdx = c.getColumnIndex("job_title")
            while (c.moveToNext()) {
                list.add(
                    ContactRecord(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        name = c.getString(c.getColumnIndexOrThrow("name")),
                        phone = c.getString(c.getColumnIndexOrThrow("phone")),
                        nickname = c.getString(c.getColumnIndexOrThrow("nickname")) ?: "",
                        notes = c.getString(c.getColumnIndexOrThrow("notes")) ?: "",
                        photoUri = if (photoIdx >= 0) c.getString(photoIdx).orEmpty() else "",
                        source = c.getString(c.getColumnIndexOrThrow("source")) ?: "local",
                        updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms")),
                        givenName = if (givenIdx >= 0) c.getString(givenIdx).orEmpty() else "",
                        familyName = if (familyIdx >= 0) c.getString(familyIdx).orEmpty() else "",
                        email = if (emailIdx >= 0) c.getString(emailIdx).orEmpty() else "",
                        organization = if (orgIdx >= 0) c.getString(orgIdx).orEmpty() else "",
                        jobTitle = if (titleIdx >= 0) c.getString(titleIdx).orEmpty() else ""
                    )
                )
            }
        }
        return list
    }

    @Synchronized
    fun upsertContact(contact: ContactRecord): ContactRecord {
        val cleanId = contact.id.ifBlank { "ct_${UUID.randomUUID().toString().take(8)}" }
        val resolvedName = contact.name.trim().ifBlank {
            listOf(contact.givenName.trim(), contact.familyName.trim()).filter { it.isNotEmpty() }.joinToString(" ")
                .ifBlank { contact.phone.trim() }
        }
        val normalized = contact.copy(
            id = cleanId,
            name = resolvedName,
            phone = contact.phone.trim(),
            nickname = contact.nickname.trim(),
            notes = contact.notes.trim(),
            photoUri = contact.photoUri.trim(),
            givenName = contact.givenName.trim(),
            familyName = contact.familyName.trim(),
            email = contact.email.trim(),
            organization = contact.organization.trim(),
            jobTitle = contact.jobTitle.trim(),
            updatedAtMs = System.currentTimeMillis()
        )
        val values = ContentValues().apply {
            put("id", normalized.id)
            put("name", normalized.name)
            put("phone", normalized.phone)
            put("nickname", normalized.nickname)
            put("notes", normalized.notes)
            put("photo_uri", normalized.photoUri)
            put("source", normalized.source)
            put("updated_at_ms", normalized.updatedAtMs)
            put("given_name", normalized.givenName)
            put("family_name", normalized.familyName)
            put("email", normalized.email)
            put("organization", normalized.organization)
            put("job_title", normalized.jobTitle)
        }
        writableDatabase.insertWithOnConflict("contacts_vault", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        _contacts.value = queryContacts()
        return normalized
    }

    @Synchronized
    fun mergeImportedContacts(imported: List<ContactRecord>): Int {
        if (imported.isEmpty()) return 0
        val existingByPhone = _contacts.value
            .filter { ContactResolver.normalizeDigits(it.phone).length >= 7 }
            .associateBy { ContactResolver.normalizeDigits(it.phone) }
        val existingByName = _contacts.value
            .associateBy { ContactResolver.normalizeText(it.name) }
        val db = writableDatabase
        var count = 0
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            for (c in imported) {
                val cleanName = c.name.trim()
                val cleanPhone = c.phone.trim()
                if (cleanName.isEmpty() && cleanPhone.isEmpty()) continue
                val digits = ContactResolver.normalizeDigits(cleanPhone)
                val prev = (if (digits.length >= 7) existingByPhone[digits] else null)
                    ?: existingByName[ContactResolver.normalizeText(cleanName)]
                val mergedNickname = listOf(prev?.nickname.orEmpty(), c.nickname)
                    .flatMap { it.split(',', ';') }
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinctBy { it.lowercase() }
                    .joinToString(", ")
                val values = ContentValues().apply {
                    put("id", prev?.id ?: c.id.ifBlank { "ct_${UUID.randomUUID().toString().take(8)}" })
                    put("name", cleanName.ifBlank { prev?.name ?: cleanPhone })
                    put("phone", cleanPhone.ifBlank { prev?.phone.orEmpty() })
                    put("nickname", mergedNickname)
                    put("notes", c.notes.ifBlank { prev?.notes.orEmpty() })
                    put("photo_uri", c.photoUri.ifBlank { prev?.photoUri.orEmpty() })
                    put("source", prev?.source?.takeIf { it == "local" } ?: c.source.ifBlank { "local" })
                    put("updated_at_ms", now)
                    put("given_name", c.givenName.ifBlank { prev?.givenName.orEmpty() })
                    put("family_name", c.familyName.ifBlank { prev?.familyName.orEmpty() })
                    put("email", c.email.ifBlank { prev?.email.orEmpty() })
                    put("organization", c.organization.ifBlank { prev?.organization.orEmpty() })
                    put("job_title", c.jobTitle.ifBlank { prev?.jobTitle.orEmpty() })
                }
                db.insertWithOnConflict("contacts_vault", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                count++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _contacts.value = queryContacts()
        return count
    }

    @Synchronized
    fun replaceSyncedDeviceContacts(synced: List<ContactRecord>) {
        val existingByPhone = _contacts.value.associateBy { ContactResolver.normalizeDigits(it.phone) }
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("contacts_vault", "source = ?", arrayOf("device_sync"))
            for (c in synced) {
                val digits = ContactResolver.normalizeDigits(c.phone)
                val prev = existingByPhone[digits]
                val mergedNickname = c.nickname.ifBlank { prev?.nickname.orEmpty() }
                val mergedNotes = c.notes.ifBlank { prev?.notes.orEmpty() }
                val mergedPhoto = c.photoUri.ifBlank { prev?.photoUri.orEmpty() }
                val values = ContentValues().apply {
                    put("id", c.id)
                    put("name", c.name.trim())
                    put("phone", c.phone.trim())
                    put("nickname", mergedNickname)
                    put("notes", mergedNotes)
                    put("photo_uri", mergedPhoto)
                    put("source", "device_sync")
                    put("updated_at_ms", System.currentTimeMillis())
                    put("given_name", c.givenName.ifBlank { prev?.givenName.orEmpty() })
                    put("family_name", c.familyName.ifBlank { prev?.familyName.orEmpty() })
                    put("email", c.email.ifBlank { prev?.email.orEmpty() })
                    put("organization", c.organization.ifBlank { prev?.organization.orEmpty() })
                    put("job_title", c.jobTitle.ifBlank { prev?.jobTitle.orEmpty() })
                }
                db.insertWithOnConflict("contacts_vault", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _contacts.value = queryContacts()
    }

    @Synchronized
    fun clearDeviceSyncedContacts() {
        writableDatabase.delete("contacts_vault", "source = ?", arrayOf("device_sync"))
        _contacts.value = queryContacts()
    }

    @Synchronized
    fun deleteContact(id: String) {
        writableDatabase.delete("contacts_vault", "id = ?", arrayOf(id))
        _contacts.value = queryContacts()
    }

    @Synchronized
    fun queryAliases(): List<ContactAliasRecord> {
        val list = mutableListOf<ContactAliasRecord>()
        val cursor = readableDatabase.query(
            "contact_aliases",
            null,
            null,
            null,
            null,
            null,
            "updated_at_ms DESC"
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                list.add(
                    ContactAliasRecord(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        alias = c.getString(c.getColumnIndexOrThrow("alias")),
                        targetName = c.getString(c.getColumnIndexOrThrow("target_name")),
                        phone = c.getString(c.getColumnIndexOrThrow("phone")) ?: "",
                        updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms"))
                    )
                )
            }
        }
        return list
    }

    @Synchronized
    fun upsertAlias(alias: String, targetName: String, phone: String = "", id: String? = null): ContactAliasRecord {
        val cleanAlias = alias.trim()
        val existing = _contactAliases.value.firstOrNull {
            (id != null && it.id == id) || it.alias.equals(cleanAlias, ignoreCase = true)
        }
        val record = ContactAliasRecord(
            id = existing?.id ?: id ?: "alias_${UUID.randomUUID().toString().take(8)}",
            alias = cleanAlias,
            targetName = targetName.trim(),
            phone = phone.trim(),
            updatedAtMs = System.currentTimeMillis()
        )
        val values = ContentValues().apply {
            put("id", record.id)
            put("alias", record.alias)
            put("target_name", record.targetName)
            put("phone", record.phone)
            put("updated_at_ms", record.updatedAtMs)
        }
        writableDatabase.insertWithOnConflict("contact_aliases", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        _contactAliases.value = queryAliases()
        return record
    }

    @Synchronized
    fun deleteAlias(id: String) {
        writableDatabase.delete("contact_aliases", "id = ?", arrayOf(id))
        _contactAliases.value = queryAliases()
    }

    // ── Reminders ───────────────────────────────────────────────────────────

    @Synchronized
    fun queryReminders(): List<ReminderItem> {
        val list = mutableListOf<ReminderItem>()
        val cursor = readableDatabase.query(
            "reminders",
            null,
            null,
            null,
            null,
            null,
            "completed ASC, COALESCE(due_at_ms, created_at_ms) ASC"
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                list.add(readReminderRow(c))
            }
        }
        return list
    }

    @Synchronized
    fun getReminderById(id: String): ReminderItem? {
        if (id.isBlank()) return null
        readableDatabase.query(
            "reminders",
            null,
            "id = ?",
            arrayOf(id),
            null,
            null,
            null,
            "1"
        ).use { c ->
            return if (c.moveToFirst()) readReminderRow(c) else null
        }
    }

    private fun readReminderRow(c: android.database.Cursor): ReminderItem {
        fun str(col: String, fallback: String = ""): String {
            val idx = c.getColumnIndex(col)
            return if (idx >= 0 && !c.isNull(idx)) c.getString(idx) ?: fallback else fallback
        }
        fun intVal(col: String, fallback: Int = 0): Int {
            val idx = c.getColumnIndex(col)
            return if (idx >= 0 && !c.isNull(idx)) c.getInt(idx) else fallback
        }
        fun longVal(col: String, fallback: Long = 0L): Long {
            val idx = c.getColumnIndex(col)
            return if (idx >= 0 && !c.isNull(idx)) c.getLong(idx) else fallback
        }
        val dueIdx = c.getColumnIndexOrThrow("due_at_ms")
        val createdAt = longVal("created_at_ms", System.currentTimeMillis())
        return ReminderItem(
            id = c.getString(c.getColumnIndexOrThrow("id")),
            title = c.getString(c.getColumnIndexOrThrow("title")),
            dueAtMs = if (c.isNull(dueIdx)) null else c.getLong(dueIdx),
            completed = c.getInt(c.getColumnIndexOrThrow("completed")) != 0,
            notes = str("notes"),
            createdAtMs = createdAt,
            localDate = str("local_date"),
            localTime = str("local_time"),
            zoneId = str("zone_id"),
            repeatMode = ReminderRepeatMode.fromWire(str("repeat_mode", "one_time")),
            weekdayMask = intVal("weekday_mask", 0),
            customIntervalValue = intVal("custom_interval_value", 1).coerceAtLeast(1),
            customIntervalUnit = ReminderIntervalUnit.fromWire(str("custom_interval_unit", "hours")),
            endConditionType = ReminderEndConditionType.fromWire(str("end_condition_type", "none")),
            endDateIso = str("end_date_iso"),
            maxOccurrences = intVal("max_occurrences", 0).coerceAtLeast(0),
            occurrencesFired = intVal("occurrences_fired", 0).coerceAtLeast(0),
            priority = ReminderPriority.fromWire(str("priority", "normal")),
            urgentDndOverride = intVal("urgent_dnd_override", 0) != 0,
            spokenMode = ReminderSpokenMode.fromWire(str("spoken_mode", "smart_quiet")),
            leadAlertMinutes = intVal("lead_alert_minutes", 0).coerceIn(0, 60),
            isPaused = intVal("is_paused", 0) != 0,
            isMissed = intVal("is_missed", 0) != 0,
            voiceCachePath = str("voice_cache_path"),
            voiceCacheHash = str("voice_cache_hash"),
            lastTriggeredEpochMs = longVal("last_triggered_epoch_ms", 0L),
            lastAudioFallbackReason = str("last_audio_fallback_reason"),
            updatedAtMs = longVal("updated_at_ms", createdAt).let { if (it <= 0L) createdAt else it }
        )
    }

    private fun reminderToContentValues(item: ReminderItem): ContentValues {
        val resolvedId = item.id.ifBlank { "rem_${UUID.randomUUID().toString().take(8)}" }
        return ContentValues().apply {
            put("id", resolvedId)
            put("title", item.title.trim())
            if (item.dueAtMs != null) put("due_at_ms", item.dueAtMs) else putNull("due_at_ms")
            put("completed", if (item.completed) 1 else 0)
            put("notes", stripLegacyAlarmTimerNotesPrefix(item.notes.trim()))
            put("created_at_ms", item.createdAtMs)
            put("local_date", item.localDate.trim())
            put("local_time", item.localTime.trim())
            put("zone_id", item.zoneId.trim())
            put("repeat_mode", item.repeatMode.wireValue)
            put("weekday_mask", item.weekdayMask)
            put("custom_interval_value", item.customIntervalValue.coerceAtLeast(1))
            put("custom_interval_unit", item.customIntervalUnit.wireValue)
            put("end_condition_type", item.endConditionType.wireValue)
            put("end_date_iso", item.endDateIso.trim())
            put("max_occurrences", item.maxOccurrences.coerceAtLeast(0))
            put("occurrences_fired", item.occurrencesFired.coerceAtLeast(0))
            put("priority", item.priority.wireValue)
            put("urgent_dnd_override", if (item.urgentDndOverride) 1 else 0)
            put("spoken_mode", item.spokenMode.wireValue)
            put("lead_alert_minutes", item.leadAlertMinutes.coerceIn(0, 60))
            put("is_paused", if (item.isPaused) 1 else 0)
            put("is_missed", if (item.isMissed) 1 else 0)
            put("voice_cache_path", item.voiceCachePath.trim())
            put("voice_cache_hash", item.voiceCacheHash.trim())
            put("last_triggered_epoch_ms", item.lastTriggeredEpochMs.coerceAtLeast(0L))
            put("last_audio_fallback_reason", item.lastAudioFallbackReason.trim().take(240))
            put("updated_at_ms", item.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis())
        }
    }

    @Synchronized
    fun upsertReminder(item: ReminderItem): ReminderItem {
        val resolvedId = item.id.ifBlank { "rem_${UUID.randomUUID().toString().take(8)}" }
        val normalized = item.copy(
            id = resolvedId,
            title = item.title.trim(),
            notes = stripLegacyAlarmTimerNotesPrefix(item.notes.trim()),
            updatedAtMs = System.currentTimeMillis()
        )
        writableDatabase.insertWithOnConflict(
            "reminders",
            null,
            reminderToContentValues(normalized),
            SQLiteDatabase.CONFLICT_REPLACE
        )
        _reminders.value = queryReminders()
        return normalized
    }

    /**
     * Atomic idempotency guard: returns true ONLY for the first caller claiming a trigger
     * for [reminderId] at [triggerEpochMs] (within a 45-second deduplication window).
     */
    @Synchronized
    fun claimReminderTriggerAtomically(
        reminderId: String,
        triggerEpochMs: Long,
        dedupWindowMs: Long = 45_000L
    ): Boolean {
        if (reminderId.isBlank() || triggerEpochMs <= 0L) return false
        val db = writableDatabase
        db.beginTransaction()
        return try {
            val current = getReminderById(reminderId) ?: return false
            if (current.completed || current.isPaused) return false
            val last = current.lastTriggeredEpochMs
            if (last > 0L && kotlin.math.abs(triggerEpochMs - last) < dedupWindowMs) {
                return false
            }
            val cv = ContentValues().apply {
                put("last_triggered_epoch_ms", triggerEpochMs)
                put("updated_at_ms", System.currentTimeMillis())
            }
            db.update("reminders", cv, "id = ?", arrayOf(reminderId))
            db.setTransactionSuccessful()
            true
        } finally {
            db.endTransaction()
            _reminders.value = queryReminders()
        }
    }

    @Synchronized
    fun updateReminderVoiceCache(reminderId: String, cachePath: String, cacheHash: String) {
        if (reminderId.isBlank()) return
        val cv = ContentValues().apply {
            put("voice_cache_path", cachePath.trim())
            put("voice_cache_hash", cacheHash.trim())
            put("updated_at_ms", System.currentTimeMillis())
        }
        writableDatabase.update("reminders", cv, "id = ?", arrayOf(reminderId))
        _reminders.value = queryReminders()
    }

    @Synchronized
    fun recordReminderAudioFallbackReason(reminderId: String, reason: String) {
        if (reminderId.isBlank()) return
        val cv = ContentValues().apply {
            put("last_audio_fallback_reason", reason.trim().take(240))
            put("updated_at_ms", System.currentTimeMillis())
        }
        writableDatabase.update("reminders", cv, "id = ?", arrayOf(reminderId))
        _reminders.value = queryReminders()
    }

    @Synchronized
    fun toggleReminderCompleted(id: String) {
        val current = _reminders.value.firstOrNull { it.id == id } ?: getReminderById(id) ?: return
        upsertReminder(
            current.copy(
                completed = !current.completed,
                isMissed = if (!current.completed) false else current.isMissed
            )
        )
    }

    @Synchronized
    fun deleteReminder(id: String) {
        writableDatabase.delete("reminders", "id = ?", arrayOf(id))
        _reminders.value = queryReminders()
    }

    // ── Bulk Merge for Backup Restore & First-Launch Migration ──────────────

    @Synchronized
    fun mergeBulkSnapshot(
        memories: List<MemoryItem> = emptyList(),
        guides: List<NavigationGuideItem> = emptyList(),
        chats: List<ChatMessageItem> = emptyList(),
        contacts: List<ContactRecord> = emptyList(),
        aliases: List<ContactAliasRecord> = emptyList(),
        reminders: List<ReminderItem> = emptyList(),
        sessions: List<ChatSessionRecord> = emptyList()
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            memories.forEach { m ->
                val cv = ContentValues().apply {
                    put("id", m.id)
                    put("category", m.category.wireValue)
                    put("fact", m.fact)
                    put("confidence", m.confidence)
                    put("importance", m.importance.coerceIn(1, 5))
                    put("created_at_ms", m.createdAtMs)
                    put("updated_at_ms", m.updatedAtMs)
                }
                db.insertWithOnConflict("memories", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
            }
            guides.forEach { g ->
                val cv = ContentValues().apply {
                    put("id", g.id)
                    put("app_name", g.appName)
                    put("trigger_phrase", g.trigger)
                    put("steps", g.steps)
                    put("updated_at_ms", g.updatedAtMs)
                }
                db.insertWithOnConflict("navigation_guides", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
            }
            sessions.forEach { s ->
                db.insertWithOnConflict(
                    "chat_sessions",
                    null,
                    sessionToContentValues(s),
                    SQLiteDatabase.CONFLICT_IGNORE
                )
            }
            val touchedSessionIds = mutableSetOf<String>()
            chats.forEach { ch ->
                val sid = ch.sessionId.ifBlank { LEGACY_MIGRATED_SESSION_ID }
                ensureSessionRowExistsLocked(
                    db = db,
                    sessionId = sid,
                    fallbackTitle = if (sid == LEGACY_MIGRATED_SESSION_ID) LEGACY_MIGRATED_SESSION_TITLE else "Restored Conversation",
                    mode = ChatSessionMode.CHAT,
                    timestampMs = ch.timestampMs
                )
                val cv = ContentValues().apply {
                    put("id", ch.id)
                    put("session_id", sid)
                    put("role", ch.role)
                    put("text", ch.text)
                    put("timestamp_ms", ch.timestampMs)
                    if (ch.mediaUri != null) put("media_uri", ch.mediaUri) else putNull("media_uri")
                    if (ch.metadataJson != null) put("metadata_json", ch.metadataJson) else putNull("metadata_json")
                    put("tool_logs_json", serializeToolLogs(ch.toolLogs))
                    put("archived_from_chat", if (ch.isArchivedFromChat) 1 else 0)
                }
                db.insertWithOnConflict("chat_messages", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                touchedSessionIds.add(sid)
            }
            touchedSessionIds.forEach { sid ->
                recomputeSessionMetadataLocked(db, sid, 0L)
            }
            contacts.forEach { c ->
                val cv = ContentValues().apply {
                    put("id", c.id)
                    put("name", c.name)
                    put("phone", c.phone)
                    put("nickname", c.nickname)
                    put("notes", c.notes)
                    put("photo_uri", c.photoUri)
                    put("source", c.source)
                    put("updated_at_ms", c.updatedAtMs)
                    put("given_name", c.givenName)
                    put("family_name", c.familyName)
                    put("email", c.email)
                    put("organization", c.organization)
                    put("job_title", c.jobTitle)
                }
                db.insertWithOnConflict("contacts_vault", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
            }
            aliases.forEach { a ->
                val cv = ContentValues().apply {
                    put("id", a.id)
                    put("alias", a.alias)
                    put("target_name", a.targetName)
                    put("phone", a.phone)
                    put("updated_at_ms", a.updatedAtMs)
                }
                db.insertWithOnConflict("contact_aliases", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
            }
            reminders.forEach { r ->
                db.insertWithOnConflict(
                    "reminders",
                    null,
                    reminderToContentValues(r),
                    SQLiteDatabase.CONFLICT_IGNORE
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        reloadAll()
    }

    private fun serializeToolLogs(logs: List<ToolLogEntry>): String {
        val arr = JSONArray()
        logs.forEach {
            arr.put(
                JSONObject().apply {
                    put("name", it.name)
                    put("summary", it.summary)
                    put("success", it.success)
                    put("timestampMs", it.timestampMs)
                }
            )
        }
        return arr.toString()
    }

    private fun parseToolLogs(raw: String): List<ToolLogEntry> {
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        ToolLogEntry(
                            name = o.optString("name"),
                            summary = o.optString("summary"),
                            success = o.optBoolean("success", true),
                            timestampMs = o.optLong("timestampMs", 0L)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getGreetingSessionState(): GreetingSessionStateRecord {
        return try {
            readableDatabase.rawQuery(
                """
                SELECT last_session_end_ts, last_session_modality, last_topic_hint,
                       last_greeting_mode, greeted_day_key, recent_openings_json, updated_at_ms
                FROM greeting_session_state
                WHERE id = 1
                LIMIT 1
                """.trimIndent(),
                null
            ).use { c ->
                if (!c.moveToFirst()) return GreetingSessionStateRecord()
                GreetingSessionStateRecord(
                    lastSessionEndTs = c.getLong(0),
                    lastSessionModality = c.getString(1).orEmpty().ifBlank { "HOME" },
                    lastTopicHint = c.getString(2).orEmpty(),
                    lastGreetingMode = c.getString(3).orEmpty(),
                    greetedDayKey = c.getString(4).orEmpty(),
                    recentOpenings = parseStringListJson(c.getString(5).orEmpty()),
                    updatedAtMs = c.getLong(6)
                )
            }
        } catch (_: Exception) {
            GreetingSessionStateRecord()
        }
    }

    fun upsertGreetingSessionState(state: GreetingSessionStateRecord) {
        val db = writableDatabase
        val arr = JSONArray()
        state.recentOpenings.takeLast(5).forEach { item ->
            val clean = item.trim()
            if (clean.isNotEmpty()) arr.put(clean)
        }
        val cv = ContentValues().apply {
            put("id", 1)
            put("last_session_end_ts", state.lastSessionEndTs.coerceAtLeast(0L))
            put("last_session_modality", state.lastSessionModality.ifBlank { "HOME" })
            put("last_topic_hint", state.lastTopicHint.take(140))
            put("last_greeting_mode", state.lastGreetingMode.take(48))
            put("greeted_day_key", state.greetedDayKey.take(16))
            put("recent_openings_json", arr.toString())
            put("updated_at_ms", state.updatedAtMs.coerceAtLeast(0L))
        }
        db.insertWithOnConflict(
            "greeting_session_state",
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun touchGreetingSessionHeartbeat(
        nowMs: Long,
        modality: String,
        topicHint: String = ""
    ) {
        val current = getGreetingSessionState()
        val cleanTopic = topicHint.trim().take(140).ifBlank { current.lastTopicHint }
        upsertGreetingSessionState(
            current.copy(
                lastSessionEndTs = nowMs.coerceAtLeast(current.lastSessionEndTs),
                lastSessionModality = modality.ifBlank { current.lastSessionModality },
                lastTopicHint = cleanTopic,
                updatedAtMs = nowMs
            )
        )
    }

    fun recordCompletedSpokenOpening(
        openingText: String,
        modeWire: String,
        dayKey: String,
        nowMs: Long,
        maxRingSize: Int = 5
    ): List<String> {
        val clean = openingText.replace(Regex("\\s+"), " ").trim().take(160)
        val current = getGreetingSessionState()
        val updatedRing = buildList {
            current.recentOpenings.forEach { existing ->
                val trimmed = existing.trim()
                if (trimmed.isNotEmpty() && !trimmed.equals(clean, ignoreCase = true)) {
                    add(trimmed)
                }
            }
            if (clean.isNotEmpty()) {
                add(clean)
            }
        }.takeLast(maxRingSize.coerceIn(1, 10))

        upsertGreetingSessionState(
            current.copy(
                lastGreetingMode = modeWire.ifBlank { current.lastGreetingMode },
                greetedDayKey = dayKey.ifBlank { current.greetedDayKey },
                recentOpenings = updatedRing,
                updatedAtMs = nowMs
            )
        )
        return updatedRing
    }

    private fun parseStringListJson(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i, "").trim()
                    if (v.isNotEmpty()) add(v)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        const val DB_NAME = "jarvis_native_vault_v1.db"
        const val DB_VERSION = 8
        const val CHAT_MEDIA_DIR = "chat_media"
        const val LEGACY_MIGRATED_SESSION_ID = "sess_previous_conversation"
        const val LEGACY_MIGRATED_SESSION_TITLE = "Previous Conversation"

        internal data class LegacyParsedNotes(
            val cleanedNotes: String,
            val isUrgent: Boolean = false,
            val repeatMode: ReminderRepeatMode = ReminderRepeatMode.ONE_TIME,
            val weekdayMask: Int = 0
        )

        internal fun parseLegacyReminderNotes(raw: String): LegacyParsedNotes {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return LegacyParsedNotes("")
            val parts = trimmed.split(" — ", limit = 2)
            val headTokens = parts.first().split(" · ").map { it.trim() }.filter { it.isNotEmpty() }
            val knownMeta = setOf(
                "alarm", "timer", "reminder", "urgent",
                "daily", "weekdays", "weekends", "weekly", "monthly"
            )
            val isMetaHead = headTokens.isNotEmpty() && headTokens.all { tok ->
                tok.lowercase(Locale.ROOT) in knownMeta || tok.startsWith("Every ", ignoreCase = true)
            }
            if (!isMetaHead) {
                return LegacyParsedNotes(stripLegacyAlarmTimerNotesPrefix(trimmed))
            }
            var urgent = false
            var repeat = ReminderRepeatMode.ONE_TIME
            var mask = 0
            for (tok in headTokens) {
                when (tok.lowercase(Locale.ROOT)) {
                    "urgent" -> urgent = true
                    "daily" -> repeat = ReminderRepeatMode.DAILY
                    "weekdays" -> {
                        repeat = ReminderRepeatMode.WEEKLY_CUSTOM
                        mask = (1 shl 0) or (1 shl 1) or (1 shl 2) or (1 shl 3) or (1 shl 4)
                    }
                    "weekends" -> {
                        repeat = ReminderRepeatMode.WEEKLY_CUSTOM
                        mask = (1 shl 5) or (1 shl 6)
                    }
                    "weekly" -> repeat = ReminderRepeatMode.WEEKLY_CUSTOM
                    "monthly" -> repeat = ReminderRepeatMode.MONTHLY
                }
            }
            val body = if (parts.size > 1) parts[1].trim() else ""
            return LegacyParsedNotes(
                cleanedNotes = body,
                isUrgent = urgent,
                repeatMode = repeat,
                weekdayMask = mask
            )
        }

        fun stripLegacyAlarmTimerNotesPrefix(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            return trimmed
                .replace(Regex("^(?:Alarm|Timer)(?:\\s*[·—-]\\s*)+", RegexOption.IGNORE_CASE), "")
                .replace(Regex("^(?:Alarm|Timer)$", RegexOption.IGNORE_CASE), "")
                .trim()
        }

        fun formatDayKey(
            timestampMs: Long = System.currentTimeMillis(),
            timeZone: TimeZone = TimeZone.getDefault()
        ): String {
            val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                this.timeZone = timeZone
            }
            return sdf.format(Date(timestampMs))
        }

        fun formatStoredHubTitle(dayKey: String): String {
            val sdfIn = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val sdfOut = SimpleDateFormat("MMM d", Locale.US)
            val parsed = runCatching { sdfIn.parse(dayKey) }.getOrNull()
            return if (parsed != null) "Live Hub · ${sdfOut.format(parsed)}" else "Live Hub · $dayKey"
        }

        fun formatClockShort(timestampMs: Long): String {
            val sdf = SimpleDateFormat("h:mm a", Locale.US)
            return sdf.format(Date(timestampMs))
        }

        @Volatile
        private var INSTANCE: JarvisVaultDatabase? = null

        fun getInstance(context: Context): JarvisVaultDatabase {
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
                    cur?.ioScope?.cancel()
                    runCatching { cur?.singleWriterExecutor?.shutdown() }
                    runCatching { cur?.close() }
                    JarvisVaultDatabase(appCtx).also {
                        INSTANCE = it
                    }
                }
            }
        }
    }
}
