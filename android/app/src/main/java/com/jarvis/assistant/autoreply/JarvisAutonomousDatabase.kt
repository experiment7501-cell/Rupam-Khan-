package com.jarvis.assistant.autoreply

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import android.util.Log
import java.io.File
import java.security.SecureRandom
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class ContactAutoReplyRuleMode(val wireValue: String, val displayLabel: String) {
    ALWAYS_ALLOW("ALWAYS_ALLOW", "VIP Always Reply"),
    BLOCK("BLOCK", "Block Auto-Reply");

    companion object {
        fun fromWire(raw: String?): ContactAutoReplyRuleMode {
            return if (raw.equals("BLOCK", ignoreCase = true)) BLOCK else ALWAYS_ALLOW
        }
    }
}

data class ContactAutoReplyRule(
    val contactKey: String,
    val displayName: String,
    val ruleMode: ContactAutoReplyRuleMode,
    val updatedAtMs: Long
) {
    val normalizedKey: String get() = contactKey
    val contactName: String get() = displayName
    val mode: ContactAutoReplyRuleMode get() = ruleMode
}

data class ThreadConversationTurn(
    val id: Long = 0L,
    val threadKey: String,
    val senderRole: String, // "sender" | "user" | "jarvis"
    val senderName: String,
    val messageText: String,
    val timestampMs: Long
) {
    fun toFormattedTurn(): String = "$senderName: $messageText"
}

enum class AutoReplyActivityActionType(val wireValue: String) {
    AUTO_SENT("AUTO_SENT"),
    DRAFT_PENDING("DRAFT_PENDING");

    companion object {
        fun fromWire(raw: String?): AutoReplyActivityActionType {
            return if (raw.equals("DRAFT_PENDING", ignoreCase = true)) DRAFT_PENDING else AUTO_SENT
        }
    }
}

data class AutoReplyActivityRecord(
    val id: String,
    val appPackage: String,
    val appLabel: String,
    val senderName: String,
    val threadKey: String,
    val incomingSnippet: String,
    val sentReplyText: String,
    val actionType: AutoReplyActivityActionType,
    val timestampMs: Long,
    val isBriefedVoice: Boolean = false,
    val isSeenUi: Boolean = false
)

data class UnbriefedActivitySummary(
    val items: List<AutoReplyActivityRecord> = emptyList(),
    val autoSentCount: Int = 0,
    val draftPendingCount: Int = 0,
    val countsByApp: Map<String, Int> = emptyMap(),
    val sendersByApp: Map<String, List<String>> = emptyMap()
) {
    val totalCount: Int get() = autoSentCount + draftPendingCount
    val isEmpty: Boolean get() = totalCount == 0 && items.isEmpty()
}

enum class AutoReplyDecisionStatus(val wireValue: String, val displayLabel: String) {
    SENT("SENT", "Sent"),
    HELD_DRAFT("HELD_DRAFT", "Held Draft"),
    SKIPPED("SKIPPED", "Skipped");

    companion object {
        fun fromWireOrLegacy(
            decisionStatus: String?,
            legacyStatus: String? = null,
            legacyDecision: String? = null,
            autoReplied: Boolean = false
        ): AutoReplyDecisionStatus {
            when (decisionStatus?.trim()?.uppercase(Locale.ROOT)) {
                "SENT" -> return SENT
                "HELD_DRAFT" -> return HELD_DRAFT
                "SKIPPED" -> return SKIPPED
            }
            when (legacyStatus?.trim()?.lowercase(Locale.ROOT)) {
                "auto_sent", "approved_sent", "sent" -> return SENT
                "queued_draft", "draft", "held_draft" -> return HELD_DRAFT
                "skipped", "failed", "received" -> return SKIPPED
            }
            if (autoReplied) return SENT
            return when (legacyDecision?.trim()?.uppercase(Locale.ROOT)) {
                "DRAFT_ONLY" -> HELD_DRAFT
                "IGNORE" -> SKIPPED
                else -> SKIPPED
            }
        }
    }
}

enum class AutoReplyHistoryFilter(
    val label: String,
    val decisionStatus: AutoReplyDecisionStatus?
) {
    ALL("All", null),
    SENT("Sent", AutoReplyDecisionStatus.SENT),
    DRAFTS("Drafts", AutoReplyDecisionStatus.HELD_DRAFT),
    SKIPPED("Skipped", AutoReplyDecisionStatus.SKIPPED)
}

data class AutoReplyHistoryCounts(
    val total: Int = 0,
    val sent: Int = 0,
    val drafts: Int = 0,
    val skipped: Int = 0
) {
    fun countFor(filter: AutoReplyHistoryFilter): Int = when (filter) {
        AutoReplyHistoryFilter.ALL -> total
        AutoReplyHistoryFilter.SENT -> sent
        AutoReplyHistoryFilter.DRAFTS -> drafts
        AutoReplyHistoryFilter.SKIPPED -> skipped
    }
}

data class AutoReplyHistoryPage(
    val items: List<IncomingChatNotification>,
    val totalForFilter: Int,
    val counts: AutoReplyHistoryCounts,
    val offset: Int,
    val pageSize: Int,
    val hasMore: Boolean,
    val recoveredSilently: Boolean = false
)

data class AutoReplyIndexRecoveryResult(
    val success: Boolean,
    val repairedSilently: Boolean,
    val rebuiltStore: Boolean = false,
    val salvagedRowCount: Int = 0,
    val message: String,
    val errorDiagnostic: String = ""
)

data class AutoReplyHistoryUiState(
    val items: List<IncomingChatNotification> = emptyList(),
    val selectedFilter: AutoReplyHistoryFilter = AutoReplyHistoryFilter.ALL,
    val counts: AutoReplyHistoryCounts = AutoReplyHistoryCounts(),
    val totalForFilter: Int = 0,
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isRebuildingIndex: Boolean = false,
    val errorMessage: String? = null,
    val diagnosticDetail: String? = null
)

data class PendingFollowUp(
    val id: String,
    val senderName: String,
    val senderKey: String,
    val appPackage: String,
    val appLabel: String,
    val summary: String,
    val dueHint: String = "",
    val urgency: String = "normal",
    val createdAtMs: Long,
    val resolved: Boolean = false
)

/**
 * Local-First AES-256-GCM Encrypted Message Auto-Reply Database (v13).
 * Strictly isolated from `JarvisVaultDatabase` (Memory Bank, Contacts, Chats) and `JarvisSettingsStore` (API Key).
 * - Stores encrypted incoming/auto-replied chat notification logs with Phase 3 audit fields
 *   (`sender_key`, `decision_status`, `matched_status`, `active_persona_status`, `skip_reason`)
 *   and indexed lookups on `timestamp_ms`, `sender_key`, `package_name`, `decision_status`, and `message_fingerprint`.
 * - Stores rolling per-thread conversation memory (`thread_conversation_turns`) with 72-hour TTL pruning.
 * - Stores per-contact auto-reply allow/block rules (`contact_autoreply_rules`).
 * - Stores encrypted proactive briefing outcomes (`autoreply_activity_briefing`) with 7-day / 200-row TTL pruning.
 */
class JarvisAutonomousDatabase private constructor(private val appContext: Context) :
    SQLiteOpenHelper(appContext, DB_NAME, null, DB_VERSION) {

    private val secretKey: SecretKey by lazy { loadOrGenerateAes256Key() }

    /** Deterministic test hook for simulating index/read failures in unit tests without mutating production flows. */
    @Volatile
    internal var simulatedHistoryReadFailure: Throwable? = null

    @Volatile
    internal var keepSimulatedFailureAfterRepair: Boolean = false

    override fun onCreate(db: SQLiteDatabase) {
        createCoreTablesIfMissing(db)
        ensureHistorySchemaColumns(db)
        ensureAllIndexes(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 7) {
            runCatching { db.execSQL("DROP TABLE IF EXISTS $LEGACY_TABLE_CALLS") }
            runCatching { db.execSQL("DROP TABLE IF EXISTS $LEGACY_TABLE_CONTACT_LANGUAGE") }
            runCatching {
                val legacyDir = File(appContext.filesDir, "call_recordings")
                if (legacyDir.exists()) {
                    legacyDir.deleteRecursively()
                }
            }
        }
        // CRITICAL ORDERING:
        // 1. Create any missing tables WITHOUT indexes first.
        // 2. Introspect existing columns via PRAGMA table_info and ALTER TABLE any missing columns.
        // 3. Backfill legacy rows with normalized decision_status / matched_status / sender_key.
        // 4. Create all indexes strictly AFTER all target columns are guaranteed to exist.
        createCoreTablesIfMissing(db)
        ensureHistorySchemaColumns(db)
        backfillLegacyHistoryColumns(db)
        ensureAllIndexes(db)
    }

    private fun createCoreTablesIfMissing(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_AUTO_REPLY_HISTORY (
                event_key TEXT PRIMARY KEY,
                draft_id TEXT NOT NULL DEFAULT '',
                sbn_key TEXT NOT NULL DEFAULT '',
                message_fingerprint TEXT NOT NULL DEFAULT '',
                sender_key TEXT NOT NULL DEFAULT '',
                package_name TEXT NOT NULL,
                app_label TEXT NOT NULL,
                sender_name_enc TEXT NOT NULL,
                message_text_enc TEXT NOT NULL,
                generated_reply_enc TEXT NOT NULL DEFAULT '',
                timestamp_ms INTEGER NOT NULL,
                has_direct_reply INTEGER NOT NULL DEFAULT 0,
                auto_replied INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'received',
                intent TEXT NOT NULL DEFAULT '',
                urgency TEXT NOT NULL DEFAULT 'normal',
                relationship TEXT NOT NULL DEFAULT 'unknown',
                language TEXT NOT NULL DEFAULT 'hinglish',
                skip_reason TEXT NOT NULL DEFAULT '',
                decision TEXT NOT NULL DEFAULT 'AUTO_SEND',
                decision_status TEXT NOT NULL DEFAULT 'SKIPPED',
                confidence REAL NOT NULL DEFAULT 0.85,
                risk_flags TEXT NOT NULL DEFAULT 'NONE',
                triage_reason TEXT NOT NULL DEFAULT '',
                reply_source TEXT NOT NULL DEFAULT '',
                fallback_reason TEXT NOT NULL DEFAULT '',
                matched_status TEXT NOT NULL DEFAULT '',
                active_persona_status TEXT NOT NULL DEFAULT '',
                situational_tag TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_MESSAGE_FINGERPRINTS (
                fingerprint TEXT PRIMARY KEY,
                state TEXT NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_THREAD_TURNS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                thread_key TEXT NOT NULL,
                sender_role TEXT NOT NULL,
                sender_name_enc TEXT NOT NULL,
                message_text_enc TEXT NOT NULL,
                timestamp_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_CONTACT_RULES (
                contact_key TEXT PRIMARY KEY,
                display_name_enc TEXT NOT NULL,
                rule_mode TEXT NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_ACTIVITY_BRIEFING (
                id TEXT PRIMARY KEY,
                app_package TEXT NOT NULL,
                app_label TEXT NOT NULL,
                sender_name_enc TEXT NOT NULL,
                thread_key TEXT NOT NULL,
                incoming_snippet_enc TEXT NOT NULL,
                sent_reply_text_enc TEXT NOT NULL,
                action_type TEXT NOT NULL,
                timestamp_ms INTEGER NOT NULL,
                is_briefed_voice INTEGER NOT NULL DEFAULT 0,
                is_seen_ui INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PENDING_FOLLOW_UPS (
                id TEXT PRIMARY KEY,
                sender_name_enc TEXT NOT NULL,
                sender_key TEXT NOT NULL,
                app_package TEXT NOT NULL,
                app_label TEXT NOT NULL,
                summary_enc TEXT NOT NULL,
                due_hint_enc TEXT NOT NULL DEFAULT '',
                urgency TEXT NOT NULL DEFAULT 'normal',
                created_at_ms INTEGER NOT NULL,
                resolved INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
    }

    private fun readExistingColumns(db: SQLiteDatabase, tableName: String): Set<String> {
        val cols = HashSet<String>()
        db.rawQuery("PRAGMA table_info($tableName)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                val colName = if (nameIdx >= 0) c.getString(nameIdx) else c.getString(1)
                if (!colName.isNullOrBlank()) {
                    cols.add(colName.lowercase(Locale.ROOT))
                }
            }
        }
        return cols
    }

    private fun ensureHistorySchemaColumns(db: SQLiteDatabase) {
        val existing = readExistingColumns(db, TABLE_AUTO_REPLY_HISTORY)
        val requiredColumns = listOf(
            "draft_id" to "TEXT NOT NULL DEFAULT ''",
            "sbn_key" to "TEXT NOT NULL DEFAULT ''",
            "message_fingerprint" to "TEXT NOT NULL DEFAULT ''",
            "sender_key" to "TEXT NOT NULL DEFAULT ''",
            "generated_reply_enc" to "TEXT NOT NULL DEFAULT ''",
            "skip_reason" to "TEXT NOT NULL DEFAULT ''",
            "decision" to "TEXT NOT NULL DEFAULT 'AUTO_SEND'",
            "decision_status" to "TEXT NOT NULL DEFAULT 'SKIPPED'",
            "confidence" to "REAL NOT NULL DEFAULT 0.85",
            "risk_flags" to "TEXT NOT NULL DEFAULT 'NONE'",
            "triage_reason" to "TEXT NOT NULL DEFAULT ''",
            "reply_source" to "TEXT NOT NULL DEFAULT ''",
            "fallback_reason" to "TEXT NOT NULL DEFAULT ''",
            "matched_status" to "TEXT NOT NULL DEFAULT ''",
            "active_persona_status" to "TEXT NOT NULL DEFAULT ''",
            "situational_tag" to "TEXT NOT NULL DEFAULT ''"
        )
        for ((columnName, ddlSpec) in requiredColumns) {
            if (columnName.lowercase(Locale.ROOT) !in existing) {
                db.execSQL("ALTER TABLE $TABLE_AUTO_REPLY_HISTORY ADD COLUMN $columnName $ddlSpec")
            }
        }
    }

    @Volatile
    private var supplementalSchemaEnsured = false

    private fun ensureSupplementalPhase3SchemaLocked(db: SQLiteDatabase) {
        if (supplementalSchemaEnsured) return
        createCoreTablesIfMissing(db)
        ensureHistorySchemaColumns(db)
        runCatching {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_follow_ups_open_ts ON $TABLE_PENDING_FOLLOW_UPS(resolved, created_at_ms DESC)")
        }
        supplementalSchemaEnsured = true
    }

    private fun backfillLegacyHistoryColumns(db: SQLiteDatabase) {
        // Normalize legacy `decision_status` and `matched_status` non-destructively
        runCatching {
            db.execSQL(
                """
                UPDATE $TABLE_AUTO_REPLY_HISTORY
                SET decision_status = CASE
                    WHEN LOWER(status) IN ('auto_sent', 'approved_sent', 'sent') THEN 'SENT'
                    WHEN LOWER(status) IN ('queued_draft', 'draft', 'held_draft') THEN 'HELD_DRAFT'
                    ELSE 'SKIPPED'
                END
                WHERE decision_status IS NULL
                   OR TRIM(decision_status) = ''
                   OR (LOWER(status) IN ('auto_sent', 'approved_sent', 'sent') AND decision_status != 'SENT')
                   OR (LOWER(status) IN ('queued_draft', 'draft', 'held_draft') AND decision_status != 'HELD_DRAFT')
                """.trimIndent()
            )
        }
        runCatching {
            db.execSQL(
                """
                UPDATE $TABLE_AUTO_REPLY_HISTORY
                SET matched_status = status
                WHERE matched_status IS NULL OR TRIM(matched_status) = ''
                """.trimIndent()
            )
        }
        // Backfill normalized `sender_key` for legacy rows without exposing raw plaintext in index keys
        runCatching {
            val updates = mutableListOf<Pair<String, String>>()
            db.rawQuery(
                "SELECT event_key, sender_name_enc FROM $TABLE_AUTO_REPLY_HISTORY WHERE sender_key IS NULL OR TRIM(sender_key) = '' LIMIT $MAX_HISTORY_ROWS",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val eventKey = c.getString(0)?.trim().orEmpty()
                    val senderEnc = c.getString(1).orEmpty()
                    if (eventKey.isNotEmpty()) {
                        val key = normalizeContactRuleKey(decryptField(senderEnc))
                        if (key.isNotEmpty()) {
                            updates.add(eventKey to key)
                        }
                    }
                }
            }
            if (updates.isNotEmpty()) {
                val cv = ContentValues(1)
                for ((eventKey, senderKey) in updates) {
                    cv.clear()
                    cv.put("sender_key", senderKey)
                    db.update(TABLE_AUTO_REPLY_HISTORY, cv, "event_key = ?", arrayOf(eventKey))
                }
            }
        }
    }

    private fun ensureHistoryIndexes(db: SQLiteDatabase, forceRecreate: Boolean = false) {
        if (forceRecreate) {
            for (indexName in HISTORY_INDEX_NAMES) {
                runCatching { db.execSQL("DROP INDEX IF EXISTS $indexName") }
            }
        }
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_HISTORY_TS ON $TABLE_AUTO_REPLY_HISTORY(timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_HISTORY_SENDER_KEY ON $TABLE_AUTO_REPLY_HISTORY(sender_key, timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_HISTORY_PACKAGE ON $TABLE_AUTO_REPLY_HISTORY(package_name, timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_HISTORY_DECISION ON $TABLE_AUTO_REPLY_HISTORY(decision_status, timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_HISTORY_FP ON $TABLE_AUTO_REPLY_HISTORY(message_fingerprint)")
    }

    private fun ensureAllIndexes(db: SQLiteDatabase) {
        ensureHistoryIndexes(db, forceRecreate = false)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_msg_fingerprints_ts ON $TABLE_MESSAGE_FINGERPRINTS(updated_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_thread_turns_lookup ON $TABLE_THREAD_TURNS(thread_key, timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_briefing_unbriefed_ts ON $TABLE_ACTIVITY_BRIEFING(is_briefed_voice, timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_briefing_ts ON $TABLE_ACTIVITY_BRIEFING(timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_follow_ups_open_ts ON $TABLE_PENDING_FOLLOW_UPS(resolved, created_at_ms DESC)")
    }

    @Synchronized
    fun getHistoryIndexNames(): Set<String> {
        val out = LinkedHashSet<String>()
        readableDatabase.rawQuery("PRAGMA index_list($TABLE_AUTO_REPLY_HISTORY)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                val idxName = if (nameIdx >= 0) c.getString(nameIdx) else c.getString(1)
                if (!idxName.isNullOrBlank()) {
                    out.add(idxName)
                }
            }
        }
        return out
    }

    /**
     * Safely verifies and repairs ONLY the auto-reply history schema and indexes.
     * Never touches `JarvisVaultDatabase` (Memory Bank, Contacts, Chats) or `JarvisSettingsStore` (API Key).
     */
    @Synchronized
    fun verifyAndRepairHistoryIndexes(forceRecreateIndexes: Boolean = false): AutoReplyIndexRecoveryResult {
        try {
            val db = writableDatabase
            createCoreTablesIfMissing(db)
            ensureHistorySchemaColumns(db)
            backfillLegacyHistoryColumns(db)
            val existingIndexes = readHistoryIndexesLocked(db)
            val missingAny = HISTORY_INDEX_NAMES.any { it !in existingIndexes }
            if (forceRecreateIndexes || missingAny) {
                ensureHistoryIndexes(db, forceRecreate = forceRecreateIndexes)
            }
            runCatching { db.execSQL("REINDEX $TABLE_AUTO_REPLY_HISTORY") }
            // Verify index usability with an ordered probe query
            db.rawQuery(
                "SELECT event_key, decision_status FROM $TABLE_AUTO_REPLY_HISTORY ORDER BY timestamp_ms DESC LIMIT 1",
                null
            ).use { it.moveToFirst() }
            if (!keepSimulatedFailureAfterRepair) {
                simulatedHistoryReadFailure = null
            }
            return AutoReplyIndexRecoveryResult(
                success = true,
                repairedSilently = !forceRecreateIndexes,
                rebuiltStore = false,
                message = "Auto-reply history indexes verified and rebuilt cleanly."
            )
        } catch (corrupt: SQLiteDatabaseCorruptException) {
            Log.e(TAG, "Auto-reply SQLite corruption detected during index verification", corrupt)
            return recoverCorruptedHistoryStoreIsolated(corrupt)
        } catch (t: Throwable) {
            Log.e(TAG, "Auto-reply index verification failed (${t.javaClass.simpleName}): ${t.message}", t)
            return recoverCorruptedHistoryStoreIsolated(t)
        }
    }

    /**
     * Explicit user-triggered "Rebuild History Index" action:
     * drops and recreates all auto-reply history indexes + runs REINDEX, with isolated corruption fallback.
     */
    @Synchronized
    fun rebuildHistoryIndexOnly(): AutoReplyIndexRecoveryResult {
        keepSimulatedFailureAfterRepair = false
        simulatedHistoryReadFailure = null
        return verifyAndRepairHistoryIndexes(forceRecreateIndexes = true)
    }

    private fun readHistoryIndexesLocked(db: SQLiteDatabase): Set<String> {
        val out = HashSet<String>()
        db.rawQuery("PRAGMA index_list($TABLE_AUTO_REPLY_HISTORY)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                val idxName = if (nameIdx >= 0) c.getString(nameIdx) else c.getString(1)
                if (!idxName.isNullOrBlank()) out.add(idxName)
            }
        }
        return out
    }

    /**
     * Last-resort isolated recovery when SQLite index/table corruption prevents normal reads.
     * Step 1: Salvage readable rows, drop & recreate ONLY `autonomous_reply_history` and its indexes.
     * Step 2: Only if the isolated auto-reply DB file itself cannot open (`SQLiteDatabaseCorruptException`),
     *         delete ONLY `jarvis_autonomous_calls_encrypted.db` (never Vault/Contacts/Memory/API Key).
     */
    private fun recoverCorruptedHistoryStoreIsolated(cause: Throwable): AutoReplyIndexRecoveryResult {
        val diagnostic = "${cause.javaClass.simpleName}: ${cause.message.orEmpty().take(120)}"
        try {
            val db = writableDatabase
            val salvaged = mutableListOf<IncomingChatNotification>()
            runCatching {
                db.rawQuery("SELECT * FROM $TABLE_AUTO_REPLY_HISTORY LIMIT $MAX_HISTORY_ROWS", null).use { c ->
                    while (c.moveToNext()) {
                        runCatching { readHistoryRow(c) }.getOrNull()?.let { salvaged.add(it) }
                    }
                }
            }
            db.beginTransaction()
            try {
                for (indexName in HISTORY_INDEX_NAMES) {
                    runCatching { db.execSQL("DROP INDEX IF EXISTS $indexName") }
                }
                db.execSQL("DROP TABLE IF EXISTS $TABLE_AUTO_REPLY_HISTORY")
                createCoreTablesIfMissing(db)
                ensureHistorySchemaColumns(db)
                ensureAllIndexes(db)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            for (row in salvaged) {
                runCatching { upsertAutoReplyHistory(row) }
            }
            if (!keepSimulatedFailureAfterRepair) {
                simulatedHistoryReadFailure = null
            }
            Log.w(TAG, "Recovered auto-reply history table in isolation (salvaged ${salvaged.size} rows).")
            return AutoReplyIndexRecoveryResult(
                success = true,
                repairedSilently = false,
                rebuiltStore = true,
                salvagedRowCount = salvaged.size,
                message = "Rebuilt auto-reply history index (${salvaged.size} entries preserved).",
                errorDiagnostic = diagnostic
            )
        } catch (tableErr: Throwable) {
            Log.e(TAG, "Table-level recovery failed; recreating isolated auto-reply DB file only", tableErr)
            return try {
                runCatching { close() }
                val dbFile = appContext.getDatabasePath(DB_NAME)
                val deleted = appContext.deleteDatabase(DB_NAME)
                if (!deleted && dbFile.exists()) {
                    runCatching { dbFile.delete() }
                }
                runCatching { File("${dbFile.path}-wal").delete() }
                runCatching { File("${dbFile.path}-shm").delete() }
                runCatching { File("${dbFile.path}-journal").delete() }
                // Re-open fresh isolated auto-reply store
                val freshDb = writableDatabase
                createCoreTablesIfMissing(freshDb)
                ensureHistorySchemaColumns(freshDb)
                ensureAllIndexes(freshDb)
                if (!keepSimulatedFailureAfterRepair) {
                    simulatedHistoryReadFailure = null
                }
                AutoReplyIndexRecoveryResult(
                    success = true,
                    repairedSilently = false,
                    rebuiltStore = true,
                    salvagedRowCount = 0,
                    message = "Recreated isolated auto-reply history store cleanly.",
                    errorDiagnostic = diagnostic
                )
            } catch (fatal: Throwable) {
                Log.e(TAG, "Isolated auto-reply DB recovery failed", fatal)
                AutoReplyIndexRecoveryResult(
                    success = false,
                    repairedSilently = false,
                    rebuiltStore = false,
                    message = "Unable to rebuild auto-reply history index.",
                    errorDiagnostic = "${fatal.javaClass.simpleName}: ${fatal.message.orEmpty().take(120)}"
                )
            }
        }
    }

    @Synchronized
    fun clearAllData() {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete(TABLE_AUTO_REPLY_HISTORY, null, null)
            writableDatabase.delete(TABLE_THREAD_TURNS, null, null)
            writableDatabase.delete(TABLE_CONTACT_RULES, null, null)
            writableDatabase.delete(TABLE_ACTIVITY_BRIEFING, null, null)
            writableDatabase.delete(TABLE_MESSAGE_FINGERPRINTS, null, null)
            writableDatabase.delete(TABLE_PENDING_FOLLOW_UPS, null, null)
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
    }

    @Synchronized
    fun upsertAutoReplyHistory(event: IncomingChatNotification) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanSbnKey = event.key.trim().ifEmpty {
            "${event.packageName}|${event.senderName}|${event.timestampMs}"
        }
        val cleanDraftId = event.id.trim().ifEmpty { UUID.randomUUID().toString() }
        val cleanFingerprint = event.messageFingerprint.trim().ifEmpty {
            JarvisNotificationListenerService.computeMessageFingerprint(
                packageName = event.packageName,
                senderName = event.senderName,
                messageText = event.messageText
            )
        }
        val cleanSenderKey = event.senderKey.trim().ifEmpty {
            normalizeContactRuleKey(event.senderName)
        }
        val statusBasedDecision = when (event.status.trim().lowercase(Locale.ROOT)) {
            "auto_sent", "approved_sent", "sent" -> AutoReplyDecisionStatus.SENT
            "queued_draft", "draft", "held_draft" -> AutoReplyDecisionStatus.HELD_DRAFT
            "skipped", "failed" -> AutoReplyDecisionStatus.SKIPPED
            else -> null
        }
        val resolvedDecisionStatus = (statusBasedDecision ?: AutoReplyDecisionStatus.fromWireOrLegacy(
            decisionStatus = event.decisionStatus,
            legacyStatus = event.status,
            legacyDecision = event.decision,
            autoReplied = event.autoReplied
        )).wireValue
        val cleanMatchedStatus = event.matchedStatus.trim().ifEmpty { event.status }
        val riskFlagsWire = event.riskFlags.filter { it.isNotBlank() }.joinToString(",").ifEmpty { "NONE" }
        val values = ContentValues().apply {
            put("event_key", cleanDraftId)
            put("draft_id", cleanDraftId)
            put("sbn_key", cleanSbnKey)
            put("message_fingerprint", cleanFingerprint)
            put("sender_key", cleanSenderKey)
            put("package_name", event.packageName)
            put("app_label", event.appLabel)
            put("sender_name_enc", encryptField(event.senderName))
            put("message_text_enc", encryptField(event.messageText))
            put("generated_reply_enc", encryptField(event.generatedReply))
            put("timestamp_ms", event.timestampMs)
            put("has_direct_reply", if (event.hasDirectRemoteReply) 1 else 0)
            put("auto_replied", if (event.autoReplied) 1 else 0)
            put("status", event.status)
            put("intent", event.intent)
            put("urgency", event.urgency)
            put("relationship", event.relationship)
            put("language", event.language)
            put("skip_reason", event.skipReason)
            put("decision", event.decision)
            put("decision_status", resolvedDecisionStatus)
            put("confidence", event.confidence.toDouble())
            put("risk_flags", riskFlagsWire)
            put("triage_reason", event.triageReason)
            put("reply_source", event.replySource)
            put("fallback_reason", event.fallbackReason)
            put("matched_status", cleanMatchedStatus)
            put("active_persona_status", event.activePersonaStatus.trim())
            put("situational_tag", event.situationalTag.trim())
        }
        try {
            writableDatabase.insertWithOnConflict(
                TABLE_AUTO_REPLY_HISTORY,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE
            )
        } catch (err: SQLiteException) {
            Log.e(TAG, "upsertAutoReplyHistory failed (${err.javaClass.simpleName}); running isolated repair & single retry", err)
            val repaired = verifyAndRepairHistoryIndexes(forceRecreateIndexes = true)
            if (repaired.success) {
                writableDatabase.insertWithOnConflict(
                    TABLE_AUTO_REPLY_HISTORY,
                    null,
                    values,
                    SQLiteDatabase.CONFLICT_REPLACE
                )
            } else {
                throw err
            }
        }
        runCatching {
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_AUTO_REPLY_HISTORY
                WHERE event_key NOT IN (
                    SELECT event_key FROM $TABLE_AUTO_REPLY_HISTORY
                    ORDER BY timestamp_ms DESC LIMIT $MAX_HISTORY_ROWS
                )
                """.trimIndent()
            )
        }
    }

    @Synchronized
    fun getRecentAutoReplyHistory(limit: Int = 50): List<IncomingChatNotification> {
        val safeLimit = limit.coerceIn(1, MAX_HISTORY_ROWS)
        return getAutoReplyHistoryPage(
            limit = safeLimit,
            offset = 0,
            filter = AutoReplyHistoryFilter.ALL,
            allowSilentRepair = true
        ).items
    }

    /**
     * Paginated, indexed query for the Msgs tab (default 100 entries/page, up to 300 persisted rows).
     * Automatically performs silent index repair + single retry if a SQLite/index exception occurs.
     */
    @Synchronized
    fun getAutoReplyHistoryPage(
        limit: Int = DEFAULT_HISTORY_PAGE_SIZE,
        offset: Int = 0,
        filter: AutoReplyHistoryFilter = AutoReplyHistoryFilter.ALL,
        allowSilentRepair: Boolean = true
    ): AutoReplyHistoryPage {
        val safeLimit = limit.coerceIn(1, MAX_HISTORY_ROWS)
        val safeOffset = offset.coerceAtLeast(0)
        return try {
            queryHistoryPageInternal(safeLimit, safeOffset, filter, recoveredSilently = false)
        } catch (corrupt: SQLiteDatabaseCorruptException) {
            Log.e(TAG, "Auto-reply history DB corrupt (${corrupt.message}); attempting isolated recovery", corrupt)
            if (!allowSilentRepair) {
                throw corrupt
            }
            val repair = recoverCorruptedHistoryStoreIsolated(corrupt)
            if (!repair.success) {
                throw corrupt
            }
            queryHistoryPageInternal(safeLimit, safeOffset, filter, recoveredSilently = true)
        } catch (err: Throwable) {
            Log.e(TAG, "Auto-reply history query failed (${err.javaClass.simpleName}): ${err.message}", err)
            if (!allowSilentRepair) {
                throw err
            }
            val repair = verifyAndRepairHistoryIndexes(forceRecreateIndexes = true)
            if (!repair.success) {
                throw err
            }
            // Single automatic retry after silent index repair
            queryHistoryPageInternal(safeLimit, safeOffset, filter, recoveredSilently = true)
        }
    }

    private fun queryHistoryPageInternal(
        safeLimit: Int,
        safeOffset: Int,
        filter: AutoReplyHistoryFilter,
        recoveredSilently: Boolean
    ): AutoReplyHistoryPage {
        simulatedHistoryReadFailure?.let { injected ->
            if (!keepSimulatedFailureAfterRepair) {
                simulatedHistoryReadFailure = null
            }
            throw injected
        }

        val db = readableDatabase
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val counts = queryHistoryCountsLocked(db)
        val filterStatus = filter.decisionStatus?.wireValue
        val selection = if (filterStatus != null) "decision_status = ?" else null
        val selectionArgs = if (filterStatus != null) arrayOf(filterStatus) else null
        val list = mutableListOf<IncomingChatNotification>()
        val limitClause = if (safeOffset > 0) "$safeOffset,$safeLimit" else safeLimit.toString()

        val cursor = db.query(
            TABLE_AUTO_REPLY_HISTORY,
            null,
            selection,
            selectionArgs,
            null,
            null,
            "timestamp_ms DESC",
            limitClause
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                list.add(readHistoryRow(c))
            }
        }
        val totalForFilter = counts.countFor(filter)
        val hasMore = (safeOffset + list.size) < totalForFilter
        return AutoReplyHistoryPage(
            items = list,
            totalForFilter = totalForFilter,
            counts = counts,
            offset = safeOffset,
            pageSize = safeLimit,
            hasMore = hasMore,
            recoveredSilently = recoveredSilently
        )
    }

    private fun queryHistoryCountsLocked(db: SQLiteDatabase): AutoReplyHistoryCounts {
        var sent = 0
        var drafts = 0
        var skipped = 0
        db.rawQuery(
            "SELECT decision_status, COUNT(*) FROM $TABLE_AUTO_REPLY_HISTORY GROUP BY decision_status",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val status = c.getString(0)?.trim()?.uppercase(Locale.ROOT).orEmpty()
                val count = c.getInt(1).coerceAtLeast(0)
                when (status) {
                    AutoReplyDecisionStatus.SENT.wireValue -> sent += count
                    AutoReplyDecisionStatus.HELD_DRAFT.wireValue -> drafts += count
                    else -> skipped += count
                }
            }
        }
        return AutoReplyHistoryCounts(
            total = sent + drafts + skipped,
            sent = sent,
            drafts = drafts,
            skipped = skipped
        )
    }

    private fun readHistoryRow(c: android.database.Cursor): IncomingChatNotification {
        val draftIdIdx = c.getColumnIndex("draft_id")
        val sbnKeyIdx = c.getColumnIndex("sbn_key")
        val fpIdx = c.getColumnIndex("message_fingerprint")
        val senderKeyIdx = c.getColumnIndex("sender_key")
        val decisionIdx = c.getColumnIndex("decision")
        val decisionStatusIdx = c.getColumnIndex("decision_status")
        val confidenceIdx = c.getColumnIndex("confidence")
        val riskFlagsIdx = c.getColumnIndex("risk_flags")
        val triageReasonIdx = c.getColumnIndex("triage_reason")
        val replySourceIdx = c.getColumnIndex("reply_source")
        val fallbackReasonIdx = c.getColumnIndex("fallback_reason")
        val matchedStatusIdx = c.getColumnIndex("matched_status")
        val personaStatusIdx = c.getColumnIndex("active_persona_status")
        val situationalTagIdx = c.getColumnIndex("situational_tag")

        val storedEventKey = c.getString(c.getColumnIndexOrThrow("event_key"))
        val storedDraftId = if (draftIdIdx >= 0) c.getString(draftIdIdx).orEmpty().trim() else ""
        val storedSbnKey = if (sbnKeyIdx >= 0) c.getString(sbnKeyIdx).orEmpty().trim() else ""
        val storedFp = if (fpIdx >= 0) c.getString(fpIdx).orEmpty().trim() else ""
        val pkg = c.getString(c.getColumnIndexOrThrow("package_name"))
        val sender = decryptField(c.getString(c.getColumnIndexOrThrow("sender_name_enc")))
        val msg = decryptField(c.getString(c.getColumnIndexOrThrow("message_text_enc")))
        val rawStatus = c.getString(c.getColumnIndexOrThrow("status")) ?: "received"
        val autoReplied = c.getInt(c.getColumnIndexOrThrow("auto_replied")) != 0
        val rawDecision = if (decisionIdx >= 0) c.getString(decisionIdx) ?: "AUTO_SEND" else "AUTO_SEND"
        val rawDecisionStatus = if (decisionStatusIdx >= 0) c.getString(decisionStatusIdx) else null
        val resolvedDecisionStatus = AutoReplyDecisionStatus.fromWireOrLegacy(
            decisionStatus = rawDecisionStatus,
            legacyStatus = rawStatus,
            legacyDecision = rawDecision,
            autoReplied = autoReplied
        ).wireValue
        val storedSenderKey = if (senderKeyIdx >= 0) c.getString(senderKeyIdx).orEmpty().trim() else ""
        val storedMatchedStatus = if (matchedStatusIdx >= 0) c.getString(matchedStatusIdx).orEmpty().trim() else ""
        val storedPersonaStatus = if (personaStatusIdx >= 0) c.getString(personaStatusIdx).orEmpty().trim() else ""
        val storedSituationalTag = if (situationalTagIdx >= 0) c.getString(situationalTagIdx).orEmpty().trim() else ""
        val rawFlags = if (riskFlagsIdx >= 0) c.getString(riskFlagsIdx).orEmpty() else "NONE"
        val parsedFlags = rawFlags.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("NONE", ignoreCase = true) }

        return IncomingChatNotification(
            key = storedSbnKey.ifEmpty { storedEventKey },
            packageName = pkg,
            appLabel = c.getString(c.getColumnIndexOrThrow("app_label")),
            senderName = sender,
            messageText = msg,
            timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms")),
            hasDirectRemoteReply = c.getInt(c.getColumnIndexOrThrow("has_direct_reply")) != 0,
            autoReplied = autoReplied,
            generatedReply = decryptField(c.getString(c.getColumnIndexOrThrow("generated_reply_enc"))),
            status = rawStatus,
            intent = c.getString(c.getColumnIndexOrThrow("intent")) ?: "",
            urgency = c.getString(c.getColumnIndexOrThrow("urgency")) ?: "normal",
            relationship = c.getString(c.getColumnIndexOrThrow("relationship")) ?: "unknown",
            language = c.getString(c.getColumnIndexOrThrow("language")) ?: "hinglish",
            skipReason = c.getString(c.getColumnIndexOrThrow("skip_reason")) ?: "",
            decision = rawDecision,
            confidence = if (confidenceIdx >= 0) c.getFloat(confidenceIdx) else 0.85f,
            riskFlags = parsedFlags,
            triageReason = if (triageReasonIdx >= 0) c.getString(triageReasonIdx) ?: "" else "",
            id = storedDraftId.ifEmpty { storedEventKey },
            messageFingerprint = storedFp.ifEmpty {
                JarvisNotificationListenerService.computeMessageFingerprint(pkg, sender, msg)
            },
            replySource = if (replySourceIdx >= 0) c.getString(replySourceIdx) ?: "" else "",
            fallbackReason = if (fallbackReasonIdx >= 0) c.getString(fallbackReasonIdx) ?: "" else "",
            senderKey = storedSenderKey.ifEmpty { normalizeContactRuleKey(sender) },
            decisionStatus = resolvedDecisionStatus,
            matchedStatus = storedMatchedStatus.ifEmpty { rawStatus },
            activePersonaStatus = storedPersonaStatus,
            situationalTag = storedSituationalTag
        )
    }

    @Synchronized
    fun markMessageFingerprintState(
        fingerprint: String,
        state: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cleanFp = fingerprint.trim()
        if (cleanFp.isEmpty()) return
        val values = ContentValues().apply {
            put("fingerprint", cleanFp)
            put("state", state.trim().uppercase(Locale.ROOT))
            put("updated_at_ms", nowMs)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_MESSAGE_FINGERPRINTS,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        runCatching {
            val cutoff = nowMs - FINGERPRINT_TTL_MS
            writableDatabase.delete(
                TABLE_MESSAGE_FINGERPRINTS,
                "updated_at_ms < ?",
                arrayOf(cutoff.toString())
            )
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_MESSAGE_FINGERPRINTS
                WHERE fingerprint NOT IN (
                    SELECT fingerprint FROM $TABLE_MESSAGE_FINGERPRINTS
                    ORDER BY updated_at_ms DESC LIMIT $MAX_FINGERPRINT_ROWS
                )
                """.trimIndent()
            )
        }
    }

    @Synchronized
    fun getMessageFingerprintState(fingerprint: String): String? {
        val cleanFp = fingerprint.trim()
        if (cleanFp.isEmpty()) return null
        val cursor = readableDatabase.query(
            TABLE_MESSAGE_FINGERPRINTS,
            arrayOf("state"),
            "fingerprint = ?",
            arrayOf(cleanFp),
            null,
            null,
            null,
            "1"
        )
        cursor.use { c ->
            return if (c.moveToFirst()) c.getString(0)?.trim()?.uppercase(Locale.ROOT) else null
        }
    }

    @Synchronized
    fun isMessageFingerprintHandled(fingerprint: String): Boolean {
        val st = getMessageFingerprintState(fingerprint) ?: return false
        return st == "DISMISSED" || st == "SENT"
    }

    @Synchronized
    fun getAllHandledFingerprints(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val cursor = readableDatabase.query(
            TABLE_MESSAGE_FINGERPRINTS,
            arrayOf("fingerprint", "state"),
            null,
            null,
            null,
            null,
            "updated_at_ms DESC",
            MAX_FINGERPRINT_ROWS.toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                val fp = c.getString(0)?.trim().orEmpty()
                val st = c.getString(1)?.trim()?.uppercase(Locale.ROOT).orEmpty()
                if (fp.isNotEmpty() && (st == "DISMISSED" || st == "SENT")) {
                    out[fp] = st
                }
            }
        }
        return out
    }

    @Synchronized
    fun markDraftDismissed(
        draftIdOrKey: String,
        fingerprint: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val cleanId = draftIdOrKey.trim()
        val cleanFp = fingerprint.trim()
        if (cleanId.isEmpty() && cleanFp.isEmpty()) return 0
        val values = ContentValues().apply {
            put("status", "skipped")
            put("decision_status", AutoReplyDecisionStatus.SKIPPED.wireValue)
            put("matched_status", "skipped")
            put("skip_reason", "Dismissed by user")
        }
        val updatedRows = if (cleanFp.isNotEmpty() && cleanId.isNotEmpty()) {
            writableDatabase.update(
                TABLE_AUTO_REPLY_HISTORY,
                values,
                "(draft_id = ? OR event_key = ? OR sbn_key = ? OR message_fingerprint = ?) AND status = 'queued_draft'",
                arrayOf(cleanId, cleanId, cleanId, cleanFp)
            )
        } else if (cleanId.isNotEmpty()) {
            writableDatabase.update(
                TABLE_AUTO_REPLY_HISTORY,
                values,
                "(draft_id = ? OR event_key = ? OR sbn_key = ?) AND status = 'queued_draft'",
                arrayOf(cleanId, cleanId, cleanId)
            )
        } else {
            writableDatabase.update(
                TABLE_AUTO_REPLY_HISTORY,
                values,
                "message_fingerprint = ? AND status = 'queued_draft'",
                arrayOf(cleanFp)
            )
        }
        if (cleanFp.isNotEmpty()) {
            markMessageFingerprintState(cleanFp, "DISMISSED", nowMs)
        }
        return updatedRows
    }

    @Synchronized
    fun markAllPendingDraftsDismissed(nowMs: Long = System.currentTimeMillis()): List<IncomingChatNotification> {
        val pending = getRecentAutoReplyHistory(MAX_HISTORY_ROWS).filter { it.status == "queued_draft" }
        val values = ContentValues().apply {
            put("status", "skipped")
            put("decision_status", AutoReplyDecisionStatus.SKIPPED.wireValue)
            put("matched_status", "skipped")
            put("skip_reason", "Dismissed by user")
        }
        writableDatabase.beginTransaction()
        try {
            writableDatabase.update(
                TABLE_AUTO_REPLY_HISTORY,
                values,
                "status = 'queued_draft'",
                null
            )
            for (draft in pending) {
                val fp = draft.messageFingerprint.trim().ifEmpty {
                    JarvisNotificationListenerService.computeMessageFingerprint(
                        draft.packageName,
                        draft.senderName,
                        draft.messageText
                    )
                }
                if (fp.isNotEmpty()) {
                    markMessageFingerprintState(fp, "DISMISSED", nowMs)
                }
            }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
        return pending
    }

    @Synchronized
    fun removePendingDraftsMatchingSent(
        fingerprint: String,
        sbnKey: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val cleanFp = fingerprint.trim()
        val cleanSbn = sbnKey.trim()
        if (cleanFp.isEmpty() && cleanSbn.isEmpty()) return 0
        val values = ContentValues().apply {
            put("status", "skipped")
            put("decision_status", AutoReplyDecisionStatus.SKIPPED.wireValue)
            put("matched_status", "skipped")
            put("skip_reason", "Auto-cleared after reply sent")
        }
        val rows = when {
            cleanFp.isNotEmpty() && cleanSbn.isNotEmpty() -> writableDatabase.update(
                TABLE_AUTO_REPLY_HISTORY,
                values,
                "(message_fingerprint = ? OR sbn_key = ?) AND status = 'queued_draft'",
                arrayOf(cleanFp, cleanSbn)
            )
            cleanFp.isNotEmpty() -> writableDatabase.update(
                TABLE_AUTO_REPLY_HISTORY,
                values,
                "message_fingerprint = ? AND status = 'queued_draft'",
                arrayOf(cleanFp)
            )
            else -> writableDatabase.update(
                TABLE_AUTO_REPLY_HISTORY,
                values,
                "sbn_key = ? AND status = 'queued_draft'",
                arrayOf(cleanSbn)
            )
        }
        if (cleanFp.isNotEmpty()) {
            markMessageFingerprintState(cleanFp, "SENT", nowMs)
        }
        return rows
    }

    @Synchronized
    fun clearAutoReplyHistory() {
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete(TABLE_AUTO_REPLY_HISTORY, null, null)
            writableDatabase.delete(TABLE_ACTIVITY_BRIEFING, null, null)
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
    }

    // =========================================================================
    // Proactive Auto-Reply Activity & Briefing Store (AES-256-GCM + 7d/200 TTL)
    // =========================================================================

    @Synchronized
    fun recordAutoReplyOutcome(
        id: String,
        appPackage: String,
        appLabel: String,
        senderName: String,
        threadKey: String,
        incomingSnippet: String,
        sentReplyText: String,
        actionType: AutoReplyActivityActionType,
        timestampMs: Long = System.currentTimeMillis()
    ): AutoReplyActivityRecord {
        val cleanId = id.trim().ifEmpty {
            "${actionType.wireValue.lowercase(Locale.ROOT)}_${appPackage}_${timestampMs}"
        }
        val cleanPkg = appPackage.trim()
        val cleanLabel = appLabel.trim().ifEmpty { "Messages" }
        val cleanSender = senderName.trim().ifEmpty { "Unknown" }
        val cleanThread = threadKey.trim().ifEmpty { "$cleanPkg|$cleanSender" }
        val cleanIncoming = incomingSnippet.trim().take(240)
        val cleanReply = sentReplyText.trim().take(360)

        val values = ContentValues().apply {
            put("id", cleanId)
            put("app_package", cleanPkg)
            put("app_label", cleanLabel)
            put("sender_name_enc", encryptField(cleanSender))
            put("thread_key", cleanThread)
            put("incoming_snippet_enc", encryptField(cleanIncoming))
            put("sent_reply_text_enc", encryptField(cleanReply))
            put("action_type", actionType.wireValue)
            put("timestamp_ms", timestampMs)
            put("is_briefed_voice", 0)
            put("is_seen_ui", 0)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_ACTIVITY_BRIEFING,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        pruneActivityBriefingTable(nowMs = timestampMs)
        return AutoReplyActivityRecord(
            id = cleanId,
            appPackage = cleanPkg,
            appLabel = cleanLabel,
            senderName = cleanSender,
            threadKey = cleanThread,
            incomingSnippet = cleanIncoming,
            sentReplyText = cleanReply,
            actionType = actionType,
            timestampMs = timestampMs,
            isBriefedVoice = false,
            isSeenUi = false
        )
    }

    @Synchronized
    fun resolvePendingDraftOutcome(
        idOrThreadKey: String,
        approvedReply: String? = null,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val cleanKey = idOrThreadKey.trim()
        if (cleanKey.isEmpty()) return
        if (approvedReply != null) {
            val values = ContentValues().apply {
                put("action_type", AutoReplyActivityActionType.AUTO_SENT.wireValue)
                put("sent_reply_text_enc", encryptField(approvedReply.trim().take(360)))
                put("timestamp_ms", timestampMs)
                put("is_briefed_voice", 1)
                put("is_seen_ui", 1)
            }
            val updatedById = writableDatabase.update(
                TABLE_ACTIVITY_BRIEFING,
                values,
                "id = ?",
                arrayOf(cleanKey)
            )
            if (updatedById == 0) {
                writableDatabase.update(
                    TABLE_ACTIVITY_BRIEFING,
                    values,
                    "thread_key = ? AND action_type = ?",
                    arrayOf(cleanKey, AutoReplyActivityActionType.DRAFT_PENDING.wireValue)
                )
            }
        } else {
            val deletedById = writableDatabase.delete(
                TABLE_ACTIVITY_BRIEFING,
                "id = ? AND action_type = ?",
                arrayOf(cleanKey, AutoReplyActivityActionType.DRAFT_PENDING.wireValue)
            )
            if (deletedById == 0) {
                writableDatabase.delete(
                    TABLE_ACTIVITY_BRIEFING,
                    "thread_key = ? AND action_type = ?",
                    arrayOf(cleanKey, AutoReplyActivityActionType.DRAFT_PENDING.wireValue)
                )
            }
        }
    }

    @Synchronized
    fun getUnbriefedActivity(limit: Int = 15): UnbriefedActivitySummary {
        val safeLimit = limit.coerceIn(1, 50)
        val allUnbriefed = mutableListOf<AutoReplyActivityRecord>()
        val cursor = readableDatabase.query(
            TABLE_ACTIVITY_BRIEFING,
            null,
            "is_briefed_voice = 0",
            null,
            null,
            null,
            "timestamp_ms DESC",
            MAX_BRIEFING_ROWS.toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                allUnbriefed.add(readBriefingRow(c))
            }
        }
        if (allUnbriefed.isEmpty()) return UnbriefedActivitySummary()

        var autoSentCount = 0
        var draftPendingCount = 0
        val countsByApp = LinkedHashMap<String, Int>()
        val sendersByApp = LinkedHashMap<String, MutableList<String>>()
        for (rec in allUnbriefed) {
            if (rec.actionType == AutoReplyActivityActionType.AUTO_SENT) {
                autoSentCount++
            } else {
                draftPendingCount++
            }
            countsByApp[rec.appLabel] = (countsByApp[rec.appLabel] ?: 0) + 1
            val senderList = sendersByApp.getOrPut(rec.appLabel) { mutableListOf() }
            if (rec.senderName.isNotBlank() && senderList.none { it.equals(rec.senderName, ignoreCase = true) }) {
                senderList.add(rec.senderName)
            }
        }
        return UnbriefedActivitySummary(
            items = allUnbriefed.take(safeLimit),
            autoSentCount = autoSentCount,
            draftPendingCount = draftPendingCount,
            countsByApp = countsByApp,
            sendersByApp = sendersByApp.mapValues { it.value.toList() }
        )
    }

    @Synchronized
    fun getRecentAutoReplyLog(
        limit: Int = 50,
        appFilter: String? = null,
        contactOrAppFilter: String? = null,
        todayOnly: Boolean = false
    ): List<AutoReplyActivityRecord> {
        val safeLimit = limit.coerceIn(1, MAX_BRIEFING_ROWS)
        val cleanApp = appFilter?.trim().orEmpty()
        val cleanQuery = contactOrAppFilter?.trim().orEmpty()
        val startOfTodayMs = if (todayOnly) {
            Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        } else {
            0L
        }

        val selectionParts = mutableListOf<String>()
        val selectionArgs = mutableListOf<String>()
        if (todayOnly) {
            selectionParts.add("timestamp_ms >= ?")
            selectionArgs.add(startOfTodayMs.toString())
        }
        if (cleanApp.isNotEmpty()) {
            selectionParts.add("(LOWER(app_label) LIKE ? OR LOWER(app_package) LIKE ?)")
            val like = "%${cleanApp.lowercase(Locale.ROOT)}%"
            selectionArgs.add(like)
            selectionArgs.add(like)
        }

        val results = mutableListOf<AutoReplyActivityRecord>()
        val queryLimit = if (cleanQuery.isNotEmpty()) MAX_BRIEFING_ROWS else safeLimit
        val cursor = readableDatabase.query(
            TABLE_ACTIVITY_BRIEFING,
            null,
            selectionParts.takeIf { it.isNotEmpty() }?.joinToString(" AND "),
            selectionArgs.takeIf { it.isNotEmpty() }?.toTypedArray(),
            null,
            null,
            "timestamp_ms DESC",
            queryLimit.toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                val rec = readBriefingRow(c)
                if (cleanQuery.isNotEmpty()) {
                    val q = cleanQuery.lowercase(Locale.ROOT)
                    val matches = rec.senderName.lowercase(Locale.ROOT).contains(q) ||
                        rec.appLabel.lowercase(Locale.ROOT).contains(q) ||
                        rec.appPackage.lowercase(Locale.ROOT).contains(q) ||
                        rec.incomingSnippet.lowercase(Locale.ROOT).contains(q) ||
                        rec.sentReplyText.lowercase(Locale.ROOT).contains(q)
                    if (!matches) continue
                }
                results.add(rec)
                if (results.size >= safeLimit) break
            }
        }
        return results
    }

    @Synchronized
    fun markItemsBriefed(ids: List<String>, markSeenUi: Boolean = false): Int {
        val cleanIds = ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanIds.isEmpty()) return 0
        var updatedTotal = 0
        writableDatabase.beginTransaction()
        try {
            val values = ContentValues().apply {
                put("is_briefed_voice", 1)
                if (markSeenUi) put("is_seen_ui", 1)
            }
            for (id in cleanIds) {
                updatedTotal += writableDatabase.update(
                    TABLE_ACTIVITY_BRIEFING,
                    values,
                    "id = ?",
                    arrayOf(id)
                )
            }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
        return updatedTotal
    }

    @Synchronized
    fun markAllBriefed(markSeenUi: Boolean = false): Int {
        val values = ContentValues().apply {
            put("is_briefed_voice", 1)
            if (markSeenUi) put("is_seen_ui", 1)
        }
        val where = if (markSeenUi) "is_briefed_voice = 0 OR is_seen_ui = 0" else "is_briefed_voice = 0"
        return writableDatabase.update(TABLE_ACTIVITY_BRIEFING, values, where, null)
    }

    @Synchronized
    fun markAllSeenAndBriefed(): Int = markAllBriefed(markSeenUi = true)

    private fun readBriefingRow(c: android.database.Cursor): AutoReplyActivityRecord {
        return AutoReplyActivityRecord(
            id = c.getString(c.getColumnIndexOrThrow("id")),
            appPackage = c.getString(c.getColumnIndexOrThrow("app_package")),
            appLabel = c.getString(c.getColumnIndexOrThrow("app_label")),
            senderName = decryptField(c.getString(c.getColumnIndexOrThrow("sender_name_enc"))),
            threadKey = c.getString(c.getColumnIndexOrThrow("thread_key")),
            incomingSnippet = decryptField(c.getString(c.getColumnIndexOrThrow("incoming_snippet_enc"))),
            sentReplyText = decryptField(c.getString(c.getColumnIndexOrThrow("sent_reply_text_enc"))),
            actionType = AutoReplyActivityActionType.fromWire(c.getString(c.getColumnIndexOrThrow("action_type"))),
            timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms")),
            isBriefedVoice = c.getInt(c.getColumnIndexOrThrow("is_briefed_voice")) != 0,
            isSeenUi = c.getInt(c.getColumnIndexOrThrow("is_seen_ui")) != 0
        )
    }

    private fun pruneActivityBriefingTable(nowMs: Long = System.currentTimeMillis()) {
        val cutoffMs = nowMs - BRIEFING_TTL_MS
        runCatching {
            writableDatabase.delete(
                TABLE_ACTIVITY_BRIEFING,
                "timestamp_ms < ?",
                arrayOf(cutoffMs.toString())
            )
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_ACTIVITY_BRIEFING
                WHERE id NOT IN (
                    SELECT id FROM $TABLE_ACTIVITY_BRIEFING
                    ORDER BY timestamp_ms DESC
                    LIMIT $MAX_BRIEFING_ROWS
                )
                """.trimIndent()
            )
        }
    }

    // =========================================================================
    // Persistent Multi-Turn Thread Memory (Rolling 12 Turns + 72h TTL Pruning)
    // =========================================================================

    @Synchronized
    fun appendThreadTurn(
        threadKey: String,
        senderRole: String,
        senderName: String,
        messageText: String,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val cleanThread = threadKey.trim()
        val cleanText = messageText.trim()
        if (cleanThread.isEmpty() || cleanText.isEmpty()) return

        // Avoid duplicating the exact same turn back-to-back
        val recent = getRecentThreadTurns(cleanThread, limit = 1)
        val last = recent.lastOrNull()
        if (last != null &&
            last.senderRole.equals(senderRole, ignoreCase = true) &&
            last.messageText == cleanText &&
            kotlin.math.abs(timestampMs - last.timestampMs) < 15_000L
        ) {
            return
        }

        val values = ContentValues().apply {
            put("thread_key", cleanThread)
            put("sender_role", senderRole.lowercase(Locale.ROOT))
            put("sender_name_enc", encryptField(senderName.trim()))
            put("message_text_enc", encryptField(cleanText))
            put("timestamp_ms", timestampMs)
        }
        writableDatabase.insert(TABLE_THREAD_TURNS, null, values)

        // Prune turns older than 72 hours and cap each thread at 12 turns
        val ttlCutoff = timestampMs - THREAD_TURN_TTL_MS
        runCatching {
            writableDatabase.delete(
                TABLE_THREAD_TURNS,
                "timestamp_ms < ?",
                arrayOf(ttlCutoff.toString())
            )
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_THREAD_TURNS
                WHERE thread_key = ? AND id NOT IN (
                    SELECT id FROM $TABLE_THREAD_TURNS
                    WHERE thread_key = ?
                    ORDER BY timestamp_ms DESC, id DESC
                    LIMIT $MAX_TURNS_PER_THREAD
                )
                """.trimIndent(),
                arrayOf(cleanThread, cleanThread)
            )
        }
    }

    @Synchronized
    fun getRecentThreadTurns(threadKey: String, limit: Int = MAX_TURNS_PER_THREAD): List<ThreadConversationTurn> {
        val cleanThread = threadKey.trim()
        if (cleanThread.isEmpty()) return emptyList()
        val turns = mutableListOf<ThreadConversationTurn>()
        val cursor = readableDatabase.query(
            TABLE_THREAD_TURNS,
            null,
            "thread_key = ?",
            arrayOf(cleanThread),
            null,
            null,
            "timestamp_ms DESC, id DESC",
            limit.coerceIn(1, 24).toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                turns.add(
                    ThreadConversationTurn(
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        threadKey = c.getString(c.getColumnIndexOrThrow("thread_key")),
                        senderRole = c.getString(c.getColumnIndexOrThrow("sender_role")) ?: "sender",
                        senderName = decryptField(c.getString(c.getColumnIndexOrThrow("sender_name_enc"))),
                        messageText = decryptField(c.getString(c.getColumnIndexOrThrow("message_text_enc"))),
                        timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms"))
                    )
                )
            }
        }
        return turns.asReversed()
    }

    // =========================================================================
    // Per-Contact Auto-Reply Allow / Block Rules
    // =========================================================================

    @Synchronized
    fun upsertContactRule(displayName: String, ruleMode: ContactAutoReplyRuleMode): ContactAutoReplyRule? {
        val cleanName = displayName.trim()
        val key = normalizeContactRuleKey(cleanName)
        if (key.isEmpty()) return null
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("contact_key", key)
            put("display_name_enc", encryptField(cleanName))
            put("rule_mode", ruleMode.wireValue)
            put("updated_at_ms", now)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_CONTACT_RULES,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        return ContactAutoReplyRule(
            contactKey = key,
            displayName = cleanName,
            ruleMode = ruleMode,
            updatedAtMs = now
        )
    }

    @Synchronized
    fun deleteContactRule(contactKeyOrName: String) {
        val key = normalizeContactRuleKey(contactKeyOrName)
        if (key.isEmpty()) return
        writableDatabase.delete(TABLE_CONTACT_RULES, "contact_key = ?", arrayOf(key))
    }

    @Synchronized
    fun getContactRules(): List<ContactAutoReplyRule> {
        val list = mutableListOf<ContactAutoReplyRule>()
        val cursor = readableDatabase.query(
            TABLE_CONTACT_RULES,
            null,
            null,
            null,
            null,
            null,
            "updated_at_ms DESC"
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                val key = c.getString(c.getColumnIndexOrThrow("contact_key"))
                val name = decryptField(c.getString(c.getColumnIndexOrThrow("display_name_enc")))
                val mode = ContactAutoReplyRuleMode.fromWire(c.getString(c.getColumnIndexOrThrow("rule_mode")))
                val ts = c.getLong(c.getColumnIndexOrThrow("updated_at_ms"))
                list.add(
                    ContactAutoReplyRule(
                        contactKey = key,
                        displayName = name.ifBlank { key },
                        ruleMode = mode,
                        updatedAtMs = ts
                    )
                )
            }
        }
        return list
    }

    @Synchronized
    fun getRuleForSender(senderName: String): ContactAutoReplyRule? {
        val key = normalizeContactRuleKey(senderName)
        if (key.isEmpty()) return null
        val all = getContactRules()
        return all.firstOrNull { rule ->
            rule.contactKey == key ||
                (rule.contactKey.length >= 3 && (key.contains(rule.contactKey) || rule.contactKey.contains(key)))
        }
    }

    // =========================================================================
    // Extracted Pending Follow-Ups & Commitments (AES-256-GCM Encrypted)
    // =========================================================================

    @Synchronized
    fun upsertPendingFollowUp(
        senderName: String,
        appPackage: String,
        appLabel: String,
        commitment: ExtractedCommitment,
        createdAtMs: Long = System.currentTimeMillis(),
        id: String = UUID.randomUUID().toString()
    ): PendingFollowUp {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanSender = senderName.trim().ifEmpty { "Contact" }
        val senderKey = normalizeContactRuleKey(cleanSender)
        val cleanPkg = appPackage.trim()
        val cleanApp = appLabel.trim().ifEmpty { "Messages" }
        val cleanSummary = commitment.summary.trim().take(180)
        val cleanDue = commitment.dueHint.trim().take(48)
        val cleanUrgency = commitment.urgency.trim().ifEmpty { "normal" }

        val values = ContentValues().apply {
            put("id", id)
            put("sender_name_enc", encryptField(cleanSender))
            put("sender_key", senderKey)
            put("app_package", cleanPkg)
            put("app_label", cleanApp)
            put("summary_enc", encryptField(cleanSummary))
            put("due_hint_enc", encryptField(cleanDue))
            put("urgency", cleanUrgency)
            put("created_at_ms", createdAtMs)
            put("resolved", 0)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_PENDING_FOLLOW_UPS,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        runCatching {
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_PENDING_FOLLOW_UPS
                WHERE id NOT IN (
                    SELECT id FROM $TABLE_PENDING_FOLLOW_UPS
                    ORDER BY created_at_ms DESC LIMIT $MAX_FOLLOW_UP_ROWS
                )
                """.trimIndent()
            )
        }
        return PendingFollowUp(
            id = id,
            senderName = cleanSender,
            senderKey = senderKey,
            appPackage = cleanPkg,
            appLabel = cleanApp,
            summary = cleanSummary,
            dueHint = cleanDue,
            urgency = cleanUrgency,
            createdAtMs = createdAtMs,
            resolved = false
        )
    }

    @Synchronized
    @JvmOverloads
    fun getPendingFollowUps(includeResolved: Boolean = false, limit: Int = 25): List<PendingFollowUp> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val selection = if (includeResolved) null else "resolved = 0"
        val results = mutableListOf<PendingFollowUp>()
        readableDatabase.query(
            TABLE_PENDING_FOLLOW_UPS,
            null,
            selection,
            null,
            null,
            null,
            "created_at_ms DESC",
            limit.coerceIn(1, MAX_FOLLOW_UP_ROWS).toString()
        ).use { c ->
            while (c.moveToNext()) {
                results.add(
                    PendingFollowUp(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        senderName = decryptField(c.getString(c.getColumnIndexOrThrow("sender_name_enc"))),
                        senderKey = c.getString(c.getColumnIndexOrThrow("sender_key")),
                        appPackage = c.getString(c.getColumnIndexOrThrow("app_package")),
                        appLabel = c.getString(c.getColumnIndexOrThrow("app_label")),
                        summary = decryptField(c.getString(c.getColumnIndexOrThrow("summary_enc"))),
                        dueHint = decryptField(c.getString(c.getColumnIndexOrThrow("due_hint_enc"))),
                        urgency = c.getString(c.getColumnIndexOrThrow("urgency")) ?: "normal",
                        createdAtMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
                        resolved = c.getInt(c.getColumnIndexOrThrow("resolved")) != 0
                    )
                )
            }
        }
        return results
    }

    @Synchronized
    fun markFollowUpResolved(id: String): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return 0
        val cv = ContentValues().apply { put("resolved", 1) }
        return writableDatabase.update(TABLE_PENDING_FOLLOW_UPS, cv, "id = ?", arrayOf(cleanId))
    }

    private fun encryptField(plainText: String): String {
        if (plainText.isEmpty()) return ""
        return try {
            val iv = ByteArray(12)
            SecureRandom().nextBytes(iv)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Exception) {
            plainText
        }
    }

    private fun decryptField(cipherText: String): String {
        if (cipherText.isEmpty()) return ""
        return try {
            val combined = Base64.decode(cipherText, Base64.NO_WRAP)
            if (combined.size <= 12) return cipherText
            val iv = combined.copyOfRange(0, 12)
            val payload = combined.copyOfRange(12, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            String(cipher.doFinal(payload), Charsets.UTF_8)
        } catch (_: Exception) {
            cipherText
        }
    }

    private fun loadOrGenerateAes256Key(): SecretKey {
        val prefs = appContext.getSharedPreferences("jarvis_sqlcipher_keystore", Context.MODE_PRIVATE)
        val existingB64 = prefs.getString("aes256_master_key", null)
        if (!existingB64.isNullOrBlank()) {
            val raw = Base64.decode(existingB64, Base64.NO_WRAP)
            if (raw.size == 32) {
                return SecretKeySpec(raw, "AES")
            }
        }
        val keyBytes = ByteArray(32)
        SecureRandom().nextBytes(keyBytes)
        prefs.edit().putString("aes256_master_key", Base64.encodeToString(keyBytes, Base64.NO_WRAP)).apply()
        return SecretKeySpec(keyBytes, "AES")
    }

    companion object {
        private const val TAG = "JarvisAutoReplyDB"
        const val DB_NAME = "jarvis_autonomous_calls_encrypted.db"
        const val DB_VERSION = 13
        const val MAX_HISTORY_ROWS = 300
        const val DEFAULT_HISTORY_PAGE_SIZE = 100
        private const val LEGACY_TABLE_CALLS = "autonomous_call_recordings"
        private const val LEGACY_TABLE_CONTACT_LANGUAGE = "contact_language_memory"
        const val TABLE_AUTO_REPLY_HISTORY = "autonomous_reply_history"
        private const val TABLE_THREAD_TURNS = "thread_conversation_turns"
        private const val TABLE_CONTACT_RULES = "contact_autoreply_rules"
        private const val TABLE_ACTIVITY_BRIEFING = "autoreply_activity_briefing"
        private const val TABLE_MESSAGE_FINGERPRINTS = "autoreply_message_fingerprints"
        private const val TABLE_PENDING_FOLLOW_UPS = "pending_follow_ups"

        const val IDX_HISTORY_TS = "idx_reply_history_ts"
        const val IDX_HISTORY_SENDER_KEY = "idx_reply_history_sender_key"
        const val IDX_HISTORY_PACKAGE = "idx_reply_history_pkg"
        const val IDX_HISTORY_DECISION = "idx_reply_history_decision"
        const val IDX_HISTORY_FP = "idx_reply_history_fp"

        val HISTORY_INDEX_NAMES = listOf(
            IDX_HISTORY_TS,
            IDX_HISTORY_SENDER_KEY,
            IDX_HISTORY_PACKAGE,
            IDX_HISTORY_DECISION,
            IDX_HISTORY_FP
        )

        private const val MAX_TURNS_PER_THREAD = 20
        private const val THREAD_TURN_TTL_MS = 72L * 3600_000L // 72 hours
        private const val MAX_BRIEFING_ROWS = 200
        private const val BRIEFING_TTL_MS = 7L * 24L * 3600_000L // 7 days
        private const val MAX_FINGERPRINT_ROWS = 1500
        private const val FINGERPRINT_TTL_MS = 14L * 24L * 3600_000L // 14 days
        private const val MAX_FOLLOW_UP_ROWS = 80

        @Volatile
        private var INSTANCE: JarvisAutonomousDatabase? = null

        @JvmStatic
        fun normalizeContactRuleKey(raw: String): String {
            return raw.trim()
                .lowercase(Locale.ROOT)
                .removePrefix("@")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        @JvmStatic
        fun getInstance(context: Context): JarvisAutonomousDatabase {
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
                    runCatching { cur?.close() }
                    JarvisAutonomousDatabase(appCtx).also {
                        INSTANCE = it
                    }
                }
            }
        }
    }
}
