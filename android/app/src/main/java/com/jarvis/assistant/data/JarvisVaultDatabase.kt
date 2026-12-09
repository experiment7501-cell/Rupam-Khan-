package com.jarvis.assistant.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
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
import java.util.UUID

/**
 * Local-first SQLite Vault for JARVIS Pure Native Android:
 * Stores Chat History, Memory Bank, Navigation Guides, Smart Contacts, Spoken Contact Aliases,
 * and Reminders with zero main-thread blocking and reactive StateFlows for Compose UI.
 */
class JarvisVaultDatabase private constructor(private val appContext: Context) :
    SQLiteOpenHelper(appContext, DB_NAME, null, DB_VERSION) {

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS chat_messages (
                id TEXT PRIMARY KEY,
                role TEXT NOT NULL,
                text TEXT NOT NULL,
                timestamp_ms INTEGER NOT NULL,
                tool_logs_json TEXT NOT NULL DEFAULT '[]',
                archived_from_chat INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_chat_ts ON chat_messages(timestamp_ms ASC)")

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

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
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
    }

    private fun addColumnIfMissing(db: SQLiteDatabase, table: String, column: String, definition: String) {
        val existing = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (nameIdx >= 0) existing.add(c.getString(nameIdx))
            }
        }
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

    // ── Chat Messages & Persistent Conversation History ─────────────────────

    @Synchronized
    private fun refreshChatFlows() {
        val allHistory = queryChatMessages(limit = 200, includeArchived = true)
        _historyMessages.value = allHistory
        _chatMessages.value = allHistory.filterNot { it.isArchivedFromChat }
    }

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
            val archivedIdx = c.getColumnIndex("archived_from_chat")
            while (c.moveToNext()) {
                val logsJson = c.getString(c.getColumnIndexOrThrow("tool_logs_json")) ?: "[]"
                val archived = archivedIdx >= 0 && c.getInt(archivedIdx) != 0
                list.add(
                    ChatMessageItem(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        role = c.getString(c.getColumnIndexOrThrow("role")),
                        text = c.getString(c.getColumnIndexOrThrow("text")),
                        timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms")),
                        toolLogs = parseToolLogs(logsJson),
                        isArchivedFromChat = archived
                    )
                )
            }
        }
        return list
    }

    @Synchronized
    fun upsertChatMessage(item: ChatMessageItem) {
        val values = ContentValues().apply {
            put("id", item.id)
            put("role", item.role)
            put("text", item.text)
            put("timestamp_ms", item.timestampMs)
            put("tool_logs_json", serializeToolLogs(item.toolLogs))
            put("archived_from_chat", if (item.isArchivedFromChat) 1 else 0)
        }
        writableDatabase.insertWithOnConflict("chat_messages", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        refreshChatFlows()
    }

    @Synchronized
    fun deleteChatMessage(id: String) {
        writableDatabase.delete("chat_messages", "id = ?", arrayOf(id))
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
     * Permanently deletes all entries from both Chat and Conversation History.
     */
    @Synchronized
    fun clearChatHistory() {
        writableDatabase.delete("chat_messages", null, null)
        _chatMessages.value = emptyList()
        _historyMessages.value = emptyList()
    }

    @Synchronized
    fun clearAllVaultData() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("chat_messages", null, null)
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
        memories: List<MemoryItem>,
        guides: List<NavigationGuideItem>,
        chats: List<ChatMessageItem>,
        contacts: List<ContactRecord>,
        aliases: List<ContactAliasRecord>,
        reminders: List<ReminderItem>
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
            chats.forEach { ch ->
                val cv = ContentValues().apply {
                    put("id", ch.id)
                    put("role", ch.role)
                    put("text", ch.text)
                    put("timestamp_ms", ch.timestampMs)
                    put("tool_logs_json", serializeToolLogs(ch.toolLogs))
                    put("archived_from_chat", if (ch.isArchivedFromChat) 1 else 0)
                }
                db.insertWithOnConflict("chat_messages", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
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
        private const val DB_NAME = "jarvis_native_vault_v1.db"
        private const val DB_VERSION = 4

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
