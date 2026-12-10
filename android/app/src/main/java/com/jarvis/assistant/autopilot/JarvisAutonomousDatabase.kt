package com.jarvis.assistant.autopilot

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import java.io.File
import java.security.SecureRandom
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

/**
 * Local-First AES-256-GCM Encrypted Message Auto-Pilot Database (v8).
 * - Stores encrypted incoming/auto-replied chat notification logs with 3-tier triage metadata
 *   (decision, confidence, risk_flags, triage_reason).
 * - Stores rolling per-thread 12-turn conversation memory (`thread_conversation_turns`) with
 *   automatic 72-hour TTL & per-thread cap pruning.
 * - Stores per-contact auto-reply allow/block rules (`contact_autopilot_rules`).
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
        writableDatabase.delete(TABLE_AUTO_REPLY_HISTORY, null, null)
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
        const val DB_VERSION = 8
        private const val LEGACY_TABLE_CALLS = "autonomous_call_recordings"
        private const val LEGACY_TABLE_CONTACT_LANGUAGE = "contact_language_memory"
        private const val TABLE_AUTO_REPLY_HISTORY = "autonomous_reply_history"
        private const val TABLE_THREAD_TURNS = "thread_conversation_turns"
        private const val TABLE_CONTACT_RULES = "contact_autopilot_rules"

        private const val MAX_TURNS_PER_THREAD = 12
        private const val THREAD_TURN_TTL_MS = 72L * 3600_000L // 72 hours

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
