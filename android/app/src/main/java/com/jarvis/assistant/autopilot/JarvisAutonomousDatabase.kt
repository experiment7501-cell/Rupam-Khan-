package com.jarvis.assistant.autopilot

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Local-First AES-256-GCM Encrypted Message Auto-Pilot History Database.
 * Retains encrypted incoming/auto-replied chat notification logs while cleanly dropping legacy
 * autonomous call recording and caller language tables in DB v7 migration.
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
                skip_reason TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_reply_history_ts ON $TABLE_AUTO_REPLY_HISTORY(timestamp_ms DESC)")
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
    }

    @Synchronized
    fun clearAllData() {
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete(TABLE_AUTO_REPLY_HISTORY, null, null)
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
            while (c.moveToNext()) {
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
                        skipReason = c.getString(c.getColumnIndexOrThrow("skip_reason")) ?: ""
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
        private const val DB_VERSION = 7
        private const val LEGACY_TABLE_CALLS = "autonomous_call_recordings"
        private const val LEGACY_TABLE_CONTACT_LANGUAGE = "contact_language_memory"
        private const val TABLE_AUTO_REPLY_HISTORY = "autonomous_reply_history"

        @Volatile
        private var INSTANCE: JarvisAutonomousDatabase? = null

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
