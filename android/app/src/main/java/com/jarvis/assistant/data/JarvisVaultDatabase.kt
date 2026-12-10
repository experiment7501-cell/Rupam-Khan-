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
import java.util.UUID

/**
 * Local-first SQLite Vault for JARVIS Pure Native Android:
 * Stores Multi-Session Chat History (`chat_sessions` + `chat_messages` with ON DELETE CASCADE),
 * Memory Bank, Navigation Guides, Smart Contacts, Spoken Contact Aliases, and Reminders
 * with zero main-thread blocking and reactive StateFlows for Compose UI.
 */
class JarvisVaultDatabase private constructor(private val appContext: Context) :
    SQLiteOpenHelper(appContext, DB_NAME, null, DB_VERSION) {

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _chatSessions = MutableStateFlow<List<ChatSessionRecord>>(emptyList())
    val chatSessions: StateFlow<List<ChatSessionRecord>> = _chatSessions.asStateFlow()

    private val _historyMessages = MutableStateFlow<List<ChatMessageItem>>(emptyList())
    val historyMessages: StateFlow<List<ChatMessageItem>> = _historyMessages.asStateFlow()

    private val _chatMessages = MutableStateFlow<List<ChatMessageItem>>(emptyList())
    val chatMessages: StateFlow<List<ChatMessageItem>> = _chatMessages.asStateFlow()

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
        ioScope.launch {
            reloadAll()
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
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

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS reminders (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                due_at_ms INTEGER,
                completed INTEGER NOT NULL DEFAULT 0,
                notes TEXT NOT NULL DEFAULT '',
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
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
        // Ensure all core tables exist even on partial upgrades
        onCreate(db)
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
        _chatSessions.value = queryAllSessions()
        val allHistory = queryChatMessages(limit = 300, includeArchived = true)
        _historyMessages.value = allHistory
        _chatMessages.value = allHistory.filterNot { it.isArchivedFromChat }
    }

    @Synchronized
    fun queryAllSessions(limit: Int = 500): List<ChatSessionRecord> {
        val list = mutableListOf<ChatSessionRecord>()
        val cursor = readableDatabase.query(
            "chat_sessions",
            null,
            null,
            null,
            null,
            null,
            "is_pinned DESC, COALESCE(pinned_at, updated_at) DESC, updated_at DESC",
            limit.coerceIn(1, 1000).toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                list.add(readSessionCursor(c))
            }
        }
        return list
    }

    @Synchronized
    fun getSessionById(sessionId: String): ChatSessionRecord? {
        if (sessionId.isBlank()) return null
        readableDatabase.query(
            "chat_sessions",
            null,
            "id = ?",
            arrayOf(sessionId),
            null,
            null,
            null,
            "1"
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

            val values = ContentValues().apply {
                put("id", storedItem.id)
                put("session_id", effectiveSessionId)
                put("role", storedItem.role)
                put("text", storedItem.text)
                put("timestamp_ms", storedItem.timestampMs)
                if (storedItem.mediaUri != null) put("media_uri", storedItem.mediaUri) else putNull("media_uri")
                if (storedItem.metadataJson != null) put("metadata_json", storedItem.metadataJson) else putNull("metadata_json")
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
        val pattern = "%${clean.lowercase()}%"
        val list = mutableListOf<ChatSessionRecord>()
        readableDatabase.rawQuery(
            """
            SELECT DISTINCT s.*
            FROM chat_sessions s
            LEFT JOIN chat_messages m ON m.session_id = s.id
            WHERE LOWER(s.title) LIKE ?
               OR LOWER(s.last_message_preview) LIKE ?
               OR LOWER(COALESCE(m.text, '')) LIKE ?
            ORDER BY s.is_pinned DESC, COALESCE(s.pinned_at, s.updated_at) DESC, s.updated_at DESC
            LIMIT 300
            """.trimIndent(),
            arrayOf(pattern, pattern, pattern)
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
     * Permanently deletes a single chat session, its cascaded messages, and its
     * local media files. NEVER touches memories, guides, contacts, or aliases.
     */
    @Synchronized
    fun deleteSessionPermanently(sessionId: String): Boolean {
        if (sessionId.isBlank()) return false
        val db = writableDatabase
        deleteMediaFilesForSessions(db, listOf(sessionId))
        var deleted = 0
        db.beginTransaction()
        try {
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
     * Long-Term Memories 100% untouched.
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
     * Permanently clears all chat sessions and chat messages (including pinned)
     * while keeping Long-Term Memories, guides, contacts, and reminders 100% safe.
     */
    @Synchronized
    fun clearAllChatHistory(): Int {
        val db = writableDatabase
        deleteAllChatMediaFiles()
        var deletedSessions = 0
        db.beginTransaction()
        try {
            db.delete("chat_messages", null, null)
            deletedSessions = db.delete("chat_sessions", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _chatSessions.value = emptyList()
        _chatMessages.value = emptyList()
        _historyMessages.value = emptyList()
        return deletedSessions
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
            updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at"))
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
        return ChatMessageItem(
            id = c.getString(c.getColumnIndexOrThrow("id")),
            role = c.getString(c.getColumnIndexOrThrow("role")),
            text = c.getString(c.getColumnIndexOrThrow("text")),
            timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms")),
            toolLogs = parseToolLogs(logsJson),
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
            db.delete("chat_messages", null, null)
            db.delete("chat_sessions", null, null)
            db.delete("memories", null, null)
            db.delete("navigation_guides", null, null)
            db.delete("contacts_vault", null, null)
            db.delete("contact_aliases", null, null)
            db.delete("reminders", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        reloadAll()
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
                val dueIdx = c.getColumnIndexOrThrow("due_at_ms")
                list.add(
                    ReminderItem(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        title = c.getString(c.getColumnIndexOrThrow("title")),
                        dueAtMs = if (c.isNull(dueIdx)) null else c.getLong(dueIdx),
                        completed = c.getInt(c.getColumnIndexOrThrow("completed")) != 0,
                        notes = c.getString(c.getColumnIndexOrThrow("notes")) ?: "",
                        createdAtMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms"))
                    )
                )
            }
        }
        return list
    }

    @Synchronized
    fun upsertReminder(item: ReminderItem): ReminderItem {
        val values = ContentValues().apply {
            put("id", item.id.ifBlank { "rem_${UUID.randomUUID().toString().take(8)}" })
            put("title", item.title.trim())
            if (item.dueAtMs != null) put("due_at_ms", item.dueAtMs) else putNull("due_at_ms")
            put("completed", if (item.completed) 1 else 0)
            put("notes", item.notes.trim())
            put("created_at_ms", item.createdAtMs)
        }
        writableDatabase.insertWithOnConflict("reminders", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        _reminders.value = queryReminders()
        return item
    }

    @Synchronized
    fun toggleReminderCompleted(id: String) {
        val current = _reminders.value.firstOrNull { it.id == id } ?: return
        upsertReminder(current.copy(completed = !current.completed))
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
                val cv = ContentValues().apply {
                    put("id", r.id)
                    put("title", r.title)
                    if (r.dueAtMs != null) put("due_at_ms", r.dueAtMs) else putNull("due_at_ms")
                    put("completed", if (r.completed) 1 else 0)
                    put("notes", r.notes)
                    put("created_at_ms", r.createdAtMs)
                }
                db.insertWithOnConflict("reminders", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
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

    companion object {
        const val DB_NAME = "jarvis_native_vault_v1.db"
        const val DB_VERSION = 5
        const val CHAT_MEDIA_DIR = "chat_media"
        const val LEGACY_MIGRATED_SESSION_ID = "sess_previous_conversation"
        const val LEGACY_MIGRATED_SESSION_TITLE = "Previous Conversation"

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
                    runCatching { cur?.close() }
                    JarvisVaultDatabase(appCtx).also {
                        INSTANCE = it
                    }
                }
            }
        }
    }
}
