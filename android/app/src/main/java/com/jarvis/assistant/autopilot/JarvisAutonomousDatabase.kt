package com.jarvis.assistant.autopilot

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import java.io.File
import java.security.SecureRandom
import java.util.Calendar
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class ContactAutoPilotRuleMode(val wireValue: String, val displayLabel: String) {
    ALWAYS_ALLOW("ALWAYS_ALLOW", "VIP Always Reply"),
    BLOCK("BLOCK", "Block Auto-Reply");

    companion object {
        fun fromWire(raw: String?): ContactAutoPilotRuleMode {
            return if (raw.equals("BLOCK", ignoreCase = true)) BLOCK else ALWAYS_ALLOW
        }
    }
}

data class ContactAutoPilotRule(
    val contactKey: String,
    val displayName: String,
    val ruleMode: ContactAutoPilotRuleMode,
    val updatedAtMs: Long
) {
    val normalizedKey: String get() = contactKey
    val contactName: String get() = displayName
    val mode: ContactAutoPilotRuleMode get() = ruleMode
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

enum class AutoPilotActivityActionType(val wireValue: String) {
    AUTO_SENT("AUTO_SENT"),
    DRAFT_PENDING("DRAFT_PENDING");

    companion object {
        fun fromWire(raw: String?): AutoPilotActivityActionType {
            return if (raw.equals("DRAFT_PENDING", ignoreCase = true)) DRAFT_PENDING else AUTO_SENT
        }
    }
}

data class AutoPilotActivityRecord(
    val id: String,
    val appPackage: String,
    val appLabel: String,
    val senderName: String,
    val threadKey: String,
    val incomingSnippet: String,
    val sentReplyText: String,
    val actionType: AutoPilotActivityActionType,
    val timestampMs: Long,
    val isBriefedVoice: Boolean = false,
    val isSeenUi: Boolean = false
)

data class UnbriefedActivitySummary(
    val items: List<AutoPilotActivityRecord> = emptyList(),
    val autoSentCount: Int = 0,
    val draftPendingCount: Int = 0,
    val countsByApp: Map<String, Int> = emptyMap(),
    val sendersByApp: Map<String, List<String>> = emptyMap()
) {
    val totalCount: Int get() = autoSentCount + draftPendingCount
    val isEmpty: Boolean get() = totalCount == 0 && items.isEmpty()
}

/**
 * Local-First AES-256-GCM Encrypted Message Auto-Pilot Database (v9).
 * - Stores encrypted incoming/auto-replied chat notification logs with 3-tier triage metadata
 *   (decision, confidence, risk_flags, triage_reason).
 * - Stores rolling per-thread 12-turn conversation memory (`thread_conversation_turns`) with
 *   automatic 72-hour TTL & per-thread cap pruning.
 * - Stores per-contact auto-reply allow/block rules (`contact_autopilot_rules`).
 * - Stores encrypted proactive briefing outcomes (`autopilot_activity_briefing`) with
 *   7-day / 200-row TTL pruning and single-delivery voice/UI seen tracking.
 */
class JarvisAutonomousDatabase private constructor(private val appContext: Context) :
    SQLiteOpenHelper(appContext, DB_NAME, null, DB_VERSION) {

    private val secretKey: SecretKey by lazy { loadOrGenerateAes256Key() }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_AUTO_REPLY_HISTORY (
                event_key TEXT PRIMARY KEY,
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
                confidence REAL NOT NULL DEFAULT 0.85,
                risk_flags TEXT NOT NULL DEFAULT 'NONE',
                triage_reason TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_reply_history_ts ON $TABLE_AUTO_REPLY_HISTORY(timestamp_ms DESC)")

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
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_thread_turns_lookup ON $TABLE_THREAD_TURNS(thread_key, timestamp_ms DESC)")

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
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_briefing_unbriefed_ts ON $TABLE_ACTIVITY_BRIEFING(is_briefed_voice, timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_briefing_ts ON $TABLE_ACTIVITY_BRIEFING(timestamp_ms DESC)")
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
        onCreate(db)
        if (oldVersion < 8) {
            // Safe non-destructive schema migration for existing v7 installations
            runCatching {
                db.execSQL("ALTER TABLE $TABLE_AUTO_REPLY_HISTORY ADD COLUMN decision TEXT NOT NULL DEFAULT 'AUTO_SEND'")
            }
            runCatching {
                db.execSQL("ALTER TABLE $TABLE_AUTO_REPLY_HISTORY ADD COLUMN confidence REAL NOT NULL DEFAULT 0.85")
            }
            runCatching {
                db.execSQL("ALTER TABLE $TABLE_AUTO_REPLY_HISTORY ADD COLUMN risk_flags TEXT NOT NULL DEFAULT 'NONE'")
            }
            runCatching {
                db.execSQL("ALTER TABLE $TABLE_AUTO_REPLY_HISTORY ADD COLUMN triage_reason TEXT NOT NULL DEFAULT ''")
            }
        }
    }

    @Synchronized
    fun clearAllData() {
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete(TABLE_AUTO_REPLY_HISTORY, null, null)
            writableDatabase.delete(TABLE_THREAD_TURNS, null, null)
            writableDatabase.delete(TABLE_CONTACT_RULES, null, null)
            writableDatabase.delete(TABLE_ACTIVITY_BRIEFING, null, null)
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
    }

    @Synchronized
    fun upsertAutoReplyHistory(event: IncomingChatNotification) {
        val cleanKey = event.key.trim().ifEmpty {
            "${event.packageName}|${event.senderName}|${event.timestampMs}"
        }
        val riskFlagsWire = event.riskFlags.filter { it.isNotBlank() }.joinToString(",").ifEmpty { "NONE" }
        val values = ContentValues().apply {
            put("event_key", cleanKey)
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
            put("confidence", event.confidence.toDouble())
            put("risk_flags", riskFlagsWire)
            put("triage_reason", event.triageReason)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_AUTO_REPLY_HISTORY,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        runCatching {
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_AUTO_REPLY_HISTORY
                WHERE event_key NOT IN (
                    SELECT event_key FROM $TABLE_AUTO_REPLY_HISTORY
                    ORDER BY timestamp_ms DESC LIMIT 120
                )
                """.trimIndent()
            )
        }
    }

    @Synchronized
    fun getRecentAutoReplyHistory(limit: Int = 50): List<IncomingChatNotification> {
        val list = mutableListOf<IncomingChatNotification>()
        val cursor = readableDatabase.query(
            TABLE_AUTO_REPLY_HISTORY,
            null,
            null,
            null,
            null,
            null,
            "timestamp_ms DESC",
            limit.coerceIn(1, 120).toString()
        )
        cursor.use { c ->
            val decisionIdx = c.getColumnIndex("decision")
            val confidenceIdx = c.getColumnIndex("confidence")
            val riskFlagsIdx = c.getColumnIndex("risk_flags")
            val triageReasonIdx = c.getColumnIndex("triage_reason")
            while (c.moveToNext()) {
                val rawFlags = if (riskFlagsIdx >= 0) c.getString(riskFlagsIdx).orEmpty() else "NONE"
                val parsedFlags = rawFlags.split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.equals("NONE", ignoreCase = true) }
                list.add(
                    IncomingChatNotification(
                        key = c.getString(c.getColumnIndexOrThrow("event_key")),
                        packageName = c.getString(c.getColumnIndexOrThrow("package_name")),
                        appLabel = c.getString(c.getColumnIndexOrThrow("app_label")),
                        senderName = decryptField(c.getString(c.getColumnIndexOrThrow("sender_name_enc"))),
                        messageText = decryptField(c.getString(c.getColumnIndexOrThrow("message_text_enc"))),
                        timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms")),
                        hasDirectRemoteReply = c.getInt(c.getColumnIndexOrThrow("has_direct_reply")) != 0,
                        autoReplied = c.getInt(c.getColumnIndexOrThrow("auto_replied")) != 0,
                        generatedReply = decryptField(c.getString(c.getColumnIndexOrThrow("generated_reply_enc"))),
                        status = c.getString(c.getColumnIndexOrThrow("status")) ?: "received",
                        intent = c.getString(c.getColumnIndexOrThrow("intent")) ?: "",
                        urgency = c.getString(c.getColumnIndexOrThrow("urgency")) ?: "normal",
                        relationship = c.getString(c.getColumnIndexOrThrow("relationship")) ?: "unknown",
                        language = c.getString(c.getColumnIndexOrThrow("language")) ?: "hinglish",
                        skipReason = c.getString(c.getColumnIndexOrThrow("skip_reason")) ?: "",
                        decision = if (decisionIdx >= 0) c.getString(decisionIdx) ?: "AUTO_SEND" else "AUTO_SEND",
                        confidence = if (confidenceIdx >= 0) c.getFloat(confidenceIdx) else 0.85f,
                        riskFlags = parsedFlags,
                        triageReason = if (triageReasonIdx >= 0) c.getString(triageReasonIdx) ?: "" else ""
                    )
                )
            }
        }
        return list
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
    // Proactive Auto-Pilot Activity & Briefing Store (AES-256-GCM + 7d/200 TTL)
    // =========================================================================

    @Synchronized
    fun recordAutoPilotOutcome(
        id: String,
        appPackage: String,
        appLabel: String,
        senderName: String,
        threadKey: String,
        incomingSnippet: String,
        sentReplyText: String,
        actionType: AutoPilotActivityActionType,
        timestampMs: Long = System.currentTimeMillis()
    ): AutoPilotActivityRecord {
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
        return AutoPilotActivityRecord(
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
                put("action_type", AutoPilotActivityActionType.AUTO_SENT.wireValue)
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
                    arrayOf(cleanKey, AutoPilotActivityActionType.DRAFT_PENDING.wireValue)
                )
            }
        } else {
            val deletedById = writableDatabase.delete(
                TABLE_ACTIVITY_BRIEFING,
                "id = ? AND action_type = ?",
                arrayOf(cleanKey, AutoPilotActivityActionType.DRAFT_PENDING.wireValue)
            )
            if (deletedById == 0) {
                writableDatabase.delete(
                    TABLE_ACTIVITY_BRIEFING,
                    "thread_key = ? AND action_type = ?",
                    arrayOf(cleanKey, AutoPilotActivityActionType.DRAFT_PENDING.wireValue)
                )
            }
        }
    }

    @Synchronized
    fun getUnbriefedActivity(limit: Int = 15): UnbriefedActivitySummary {
        val safeLimit = limit.coerceIn(1, 50)
        val allUnbriefed = mutableListOf<AutoPilotActivityRecord>()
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
            if (rec.actionType == AutoPilotActivityActionType.AUTO_SENT) {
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
    fun getRecentAutoPilotLog(
        limit: Int = 50,
        appFilter: String? = null,
        contactOrAppFilter: String? = null,
        todayOnly: Boolean = false
    ): List<AutoPilotActivityRecord> {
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

        val results = mutableListOf<AutoPilotActivityRecord>()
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

    private fun readBriefingRow(c: android.database.Cursor): AutoPilotActivityRecord {
        return AutoPilotActivityRecord(
            id = c.getString(c.getColumnIndexOrThrow("id")),
            appPackage = c.getString(c.getColumnIndexOrThrow("app_package")),
            appLabel = c.getString(c.getColumnIndexOrThrow("app_label")),
            senderName = decryptField(c.getString(c.getColumnIndexOrThrow("sender_name_enc"))),
            threadKey = c.getString(c.getColumnIndexOrThrow("thread_key")),
            incomingSnippet = decryptField(c.getString(c.getColumnIndexOrThrow("incoming_snippet_enc"))),
            sentReplyText = decryptField(c.getString(c.getColumnIndexOrThrow("sent_reply_text_enc"))),
            actionType = AutoPilotActivityActionType.fromWire(c.getString(c.getColumnIndexOrThrow("action_type"))),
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
    fun upsertContactRule(displayName: String, ruleMode: ContactAutoPilotRuleMode): ContactAutoPilotRule? {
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
        return ContactAutoPilotRule(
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
    fun getContactRules(): List<ContactAutoPilotRule> {
        val list = mutableListOf<ContactAutoPilotRule>()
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
                val mode = ContactAutoPilotRuleMode.fromWire(c.getString(c.getColumnIndexOrThrow("rule_mode")))
                val ts = c.getLong(c.getColumnIndexOrThrow("updated_at_ms"))
                list.add(
                    ContactAutoPilotRule(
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
    fun getRuleForSender(senderName: String): ContactAutoPilotRule? {
        val key = normalizeContactRuleKey(senderName)
        if (key.isEmpty()) return null
        val all = getContactRules()
        return all.firstOrNull { rule ->
            rule.contactKey == key ||
                (rule.contactKey.length >= 3 && (key.contains(rule.contactKey) || rule.contactKey.contains(key)))
        }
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
        private const val DB_NAME = "jarvis_autonomous_calls_encrypted.db"
        const val DB_VERSION = 9
        private const val LEGACY_TABLE_CALLS = "autonomous_call_recordings"
        private const val LEGACY_TABLE_CONTACT_LANGUAGE = "contact_language_memory"
        private const val TABLE_AUTO_REPLY_HISTORY = "autonomous_reply_history"
        private const val TABLE_THREAD_TURNS = "thread_conversation_turns"
        private const val TABLE_CONTACT_RULES = "contact_autopilot_rules"
        private const val TABLE_ACTIVITY_BRIEFING = "autopilot_activity_briefing"

        private const val MAX_TURNS_PER_THREAD = 20
        private const val THREAD_TURN_TTL_MS = 72L * 3600_000L // 72 hours
        private const val MAX_BRIEFING_ROWS = 200
        private const val BRIEFING_TTL_MS = 7L * 24L * 3600_000L // 7 days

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
