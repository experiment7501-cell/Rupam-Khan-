package com.jarvis.assistant.autopilot

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class ContactLanguageMemoryEntity(
    val normalizedNumber: String,
    val contactName: String,
    val confirmedLanguageCode: String,
    val telecomCircle: String,
    val lastUsedSimSlot: Int,
    val updatedAtMs: Long
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("normalizedNumber", normalizedNumber)
            put("contactName", contactName)
            put("confirmedLanguageCode", confirmedLanguageCode)
            put("preferredLanguage", confirmedLanguageCode)
            put("telecomCircle", telecomCircle)
            put("lastUsedSimSlot", lastUsedSimSlot)
            put("updatedAtMs", updatedAtMs)
        }
    }
}

/**
 * Room Entity for Autonomous Bidirectional Call Recordings & Post-Call Structured Briefings.
 * Stores both the encrypted pre-answer audio recording file path (for instant on-demand playback)
 * AND structured action items, call direction, detected telecom circle, and call outcome.
 */
@Entity(tableName = "autonomous_call_recordings")
data class CallRecordingEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val direction: String = "INBOUND", // "INBOUND" | "OUTBOUND"
    val callerName: String,
    val phoneNumber: String,
    val filePath: String,
    val timestampMs: Long,
    val durationSeconds: Int,
    val telecomCircle: String = "India",
    val preResolvedLanguage: String = "hi-IN",
    val detectedLanguage: String,
    val detectedEmotion: String,
    val simSlot: Int,
    val recordingMode: String,
    val conversationGoal: String = "",
    val summaryText: String = "",
    val actionItemsJson: String = "[]",
    val transcriptJson: String = "[]",
    val callOutcome: String = "COMPLETED", // "COMPLETED" | "NO_ANSWER_35S" | "BUSY" | "REJECTED"
    val isBriefed: Boolean = false
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("id", id)
            put("direction", direction)
            put("callerName", callerName)
            put("phoneNumber", phoneNumber)
            put("filePath", filePath)
            put("timestampMs", timestampMs)
            put("durationSeconds", durationSeconds)
            put("telecomCircle", telecomCircle)
            put("preResolvedLanguage", preResolvedLanguage)
            put("detectedLanguage", detectedLanguage)
            put("detectedEmotion", detectedEmotion)
            put("simSlot", simSlot)
            put("recordingMode", recordingMode)
            put("conversationGoal", conversationGoal)
            put("summaryText", summaryText)
            put("callOutcome", callOutcome)
            put("isBriefed", isBriefed)
            val parsedActions = try {
                JSONArray(actionItemsJson.ifEmpty { "[]" })
            } catch (_: Exception) {
                JSONArray()
            }
            put("actionItems", parsedActions)
            val parsedTranscript = try {
                JSONArray(transcriptJson.ifEmpty { "[]" })
            } catch (_: Exception) {
                JSONArray()
            }
            put("transcript", parsedTranscript)
        }
    }
}

@Dao
interface CallRecordingDao {
    @Query("SELECT * FROM autonomous_call_recordings WHERE isBriefed = 0 ORDER BY timestampMs DESC")
    fun getUnbriefedCalls(): List<CallRecordingEntity>

    @Query("SELECT * FROM autonomous_call_recordings ORDER BY timestampMs DESC LIMIT :limit")
    fun getRecentCalls(limit: Int = 50): List<CallRecordingEntity>

    @Query("UPDATE autonomous_call_recordings SET isBriefed = 1 WHERE id = :id")
    fun markCallBriefed(id: Long)

    @Query("DELETE FROM autonomous_call_recordings WHERE id = :id")
    fun deleteRecordingById(id: Long)
}

/**
 * Local-First AES-256-GCM Encrypted Bidirectional Call & Contact Language Memory Database.
 */
class JarvisAutonomousDatabase private constructor(private val appContext: Context) :
    SQLiteOpenHelper(appContext, DB_NAME, null, DB_VERSION), CallRecordingDao {

    private val secretKey: SecretKey by lazy { loadOrGenerateAes256Key() }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_CALLS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                direction TEXT NOT NULL DEFAULT 'INBOUND',
                caller_name_enc TEXT NOT NULL,
                phone_number_enc TEXT NOT NULL,
                file_path_enc TEXT NOT NULL,
                timestamp_ms INTEGER NOT NULL,
                duration_seconds INTEGER NOT NULL,
                telecom_circle TEXT NOT NULL DEFAULT 'India',
                pre_resolved_language TEXT NOT NULL DEFAULT 'hi-IN',
                detected_language TEXT NOT NULL,
                detected_emotion TEXT NOT NULL,
                sim_slot INTEGER NOT NULL DEFAULT 1,
                recording_mode TEXT NOT NULL,
                conversation_goal_enc TEXT NOT NULL DEFAULT '',
                summary_text_enc TEXT NOT NULL DEFAULT '',
                action_items_enc TEXT NOT NULL DEFAULT '[]',
                transcript_json_enc TEXT NOT NULL DEFAULT '[]',
                call_outcome TEXT NOT NULL DEFAULT 'COMPLETED',
                is_briefed INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_unbriefed ON $TABLE_CALLS(is_briefed, timestamp_ms DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_CONTACT_LANGUAGE (
                normalized_number TEXT PRIMARY KEY,
                contact_name_enc TEXT NOT NULL,
                confirmed_language_code TEXT NOT NULL,
                telecom_circle TEXT NOT NULL,
                last_used_sim_slot INTEGER NOT NULL DEFAULT 1,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            val alterColumns = listOf(
                "ALTER TABLE $TABLE_CALLS ADD COLUMN direction TEXT NOT NULL DEFAULT 'INBOUND'",
                "ALTER TABLE $TABLE_CALLS ADD COLUMN telecom_circle TEXT NOT NULL DEFAULT 'India'",
                "ALTER TABLE $TABLE_CALLS ADD COLUMN pre_resolved_language TEXT NOT NULL DEFAULT 'hi-IN'",
                "ALTER TABLE $TABLE_CALLS ADD COLUMN conversation_goal_enc TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE $TABLE_CALLS ADD COLUMN summary_text_enc TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE $TABLE_CALLS ADD COLUMN action_items_enc TEXT NOT NULL DEFAULT '[]'",
                "ALTER TABLE $TABLE_CALLS ADD COLUMN call_outcome TEXT NOT NULL DEFAULT 'COMPLETED'"
            )
            for (sql in alterColumns) {
                try {
                    db.execSQL(sql)
                } catch (_: Exception) {
                }
            }
        }
        if (oldVersion < 3) {
            try {
                db.execSQL("ALTER TABLE $TABLE_CALLS ADD COLUMN transcript_json_enc TEXT NOT NULL DEFAULT '[]'")
            } catch (_: Exception) {
            }
        }
        onCreate(db)
    }

    @Synchronized
    fun upsertContactLanguagePreference(
        phoneNumberRaw: String,
        contactName: String,
        confirmedLanguageCode: String,
        telecomCircle: String,
        simSlot: Int = 1
    ) {
        val norm = PreCallGeoLanguageResolver.normalizePhoneNumber(phoneNumberRaw)
        if (norm.isEmpty()) return
        val values = ContentValues().apply {
            put("normalized_number", norm)
            put("contact_name_enc", encryptField(contactName))
            put("confirmed_language_code", confirmedLanguageCode)
            put("telecom_circle", telecomCircle)
            put("last_used_sim_slot", simSlot.coerceIn(1, 2))
            put("updated_at_ms", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict(
            TABLE_CONTACT_LANGUAGE,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    @Synchronized
    fun getContactLanguagePreference(phoneNumberRaw: String): ContactLanguageMemoryEntity? {
        val norm = PreCallGeoLanguageResolver.normalizePhoneNumber(phoneNumberRaw)
        if (norm.isEmpty()) return null
        val cursor = readableDatabase.query(
            TABLE_CONTACT_LANGUAGE,
            null,
            "normalized_number = ?",
            arrayOf(norm),
            null,
            null,
            null
        )
        cursor.use { c ->
            if (!c.moveToFirst()) return null
            return ContactLanguageMemoryEntity(
                normalizedNumber = c.getString(c.getColumnIndexOrThrow("normalized_number")),
                contactName = decryptField(c.getString(c.getColumnIndexOrThrow("contact_name_enc"))),
                confirmedLanguageCode = c.getString(c.getColumnIndexOrThrow("confirmed_language_code")),
                telecomCircle = c.getString(c.getColumnIndexOrThrow("telecom_circle")),
                lastUsedSimSlot = c.getInt(c.getColumnIndexOrThrow("last_used_sim_slot")),
                updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms"))
            )
        }
    }

    @Synchronized
    fun getAllContactLanguagePreferences(): List<ContactLanguageMemoryEntity> {
        val list = mutableListOf<ContactLanguageMemoryEntity>()
        val cursor = readableDatabase.query(
            TABLE_CONTACT_LANGUAGE,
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
                    ContactLanguageMemoryEntity(
                        normalizedNumber = c.getString(c.getColumnIndexOrThrow("normalized_number")),
                        contactName = decryptField(c.getString(c.getColumnIndexOrThrow("contact_name_enc"))),
                        confirmedLanguageCode = c.getString(c.getColumnIndexOrThrow("confirmed_language_code")),
                        telecomCircle = c.getString(c.getColumnIndexOrThrow("telecom_circle")),
                        lastUsedSimSlot = c.getInt(c.getColumnIndexOrThrow("last_used_sim_slot")),
                        updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms"))
                    )
                )
            }
        }
        return list
    }

    @Synchronized
    fun insertCallRecording(entity: CallRecordingEntity): Long {
        val values = ContentValues().apply {
            put("direction", entity.direction)
            put("caller_name_enc", encryptField(entity.callerName))
            put("phone_number_enc", encryptField(entity.phoneNumber))
            put("file_path_enc", encryptField(entity.filePath))
            put("timestamp_ms", entity.timestampMs)
            put("duration_seconds", entity.durationSeconds)
            put("telecom_circle", entity.telecomCircle)
            put("pre_resolved_language", entity.preResolvedLanguage)
            put("detected_language", entity.detectedLanguage)
            put("detected_emotion", entity.detectedEmotion)
            put("sim_slot", entity.simSlot)
            put("recording_mode", entity.recordingMode)
            put("conversation_goal_enc", encryptField(entity.conversationGoal))
            put("summary_text_enc", encryptField(entity.summaryText))
            put("action_items_enc", encryptField(entity.actionItemsJson))
            put("transcript_json_enc", encryptField(entity.transcriptJson))
            put("call_outcome", entity.callOutcome)
            put("is_briefed", if (entity.isBriefed) 1 else 0)
        }
        return writableDatabase.insert(TABLE_CALLS, null, values)
    }

    @Synchronized
    override fun getUnbriefedCalls(): List<CallRecordingEntity> {
        val list = mutableListOf<CallRecordingEntity>()
        val cursor = readableDatabase.query(
            TABLE_CALLS,
            null,
            "is_briefed = 0",
            null,
            null,
            null,
            "timestamp_ms DESC"
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                list.add(readEntity(c))
            }
        }
        return list
    }

    @Synchronized
    override fun getRecentCalls(limit: Int): List<CallRecordingEntity> {
        val list = mutableListOf<CallRecordingEntity>()
        val cursor = readableDatabase.query(
            TABLE_CALLS,
            null,
            null,
            null,
            null,
            null,
            "timestamp_ms DESC",
            limit.coerceIn(1, 200).toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                list.add(readEntity(c))
            }
        }
        return list
    }

    @Synchronized
    fun getRecordingById(id: Long): CallRecordingEntity? {
        val cursor = readableDatabase.query(
            TABLE_CALLS,
            null,
            "id = ?",
            arrayOf(id.toString()),
            null,
            null,
            null
        )
        cursor.use { c ->
            return if (c.moveToFirst()) readEntity(c) else null
        }
    }

    @Synchronized
    override fun markCallBriefed(id: Long) {
        val values = ContentValues().apply {
            put("is_briefed", 1)
        }
        writableDatabase.update(TABLE_CALLS, values, "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun markAllBriefed() {
        val values = ContentValues().apply {
            put("is_briefed", 1)
        }
        writableDatabase.update(TABLE_CALLS, values, "is_briefed = 0", null)
    }

    @Synchronized
    fun updateCallBriefing(id: Long, summaryText: String, actionItemsJson: String) {
        if (id <= 0L) return
        val values = ContentValues().apply {
            if (summaryText.isNotBlank()) {
                put("summary_text_enc", encryptField(summaryText))
            }
            if (actionItemsJson.isNotBlank()) {
                put("action_items_enc", encryptField(actionItemsJson))
            }
        }
        if (values.size() > 0) {
            writableDatabase.update(TABLE_CALLS, values, "id = ?", arrayOf(id.toString()))
        }
    }

    @Synchronized
    override fun deleteRecordingById(id: Long) {
        val existing = getRecordingById(id)
        if (existing != null && existing.filePath.isNotBlank()) {
            try {
                val f = File(existing.filePath)
                if (f.exists()) {
                    f.delete()
                }
            } catch (_: Exception) {
            }
        }
        writableDatabase.delete(TABLE_CALLS, "id = ?", arrayOf(id.toString()))
    }

    private fun readEntity(c: Cursor): CallRecordingEntity {
        val colDirection = c.getColumnIndex("direction")
        val colCircle = c.getColumnIndex("telecom_circle")
        val colPreLang = c.getColumnIndex("pre_resolved_language")
        val colGoal = c.getColumnIndex("conversation_goal_enc")
        val colSummary = c.getColumnIndex("summary_text_enc")
        val colActions = c.getColumnIndex("action_items_enc")
        val colTranscript = c.getColumnIndex("transcript_json_enc")
        val colOutcome = c.getColumnIndex("call_outcome")

        return CallRecordingEntity(
            id = c.getLong(c.getColumnIndexOrThrow("id")),
            direction = if (colDirection >= 0) c.getString(colDirection) ?: "INBOUND" else "INBOUND",
            callerName = decryptField(c.getString(c.getColumnIndexOrThrow("caller_name_enc"))),
            phoneNumber = decryptField(c.getString(c.getColumnIndexOrThrow("phone_number_enc"))),
            filePath = decryptField(c.getString(c.getColumnIndexOrThrow("file_path_enc"))),
            timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms")),
            durationSeconds = c.getInt(c.getColumnIndexOrThrow("duration_seconds")),
            telecomCircle = if (colCircle >= 0) c.getString(colCircle) ?: "India" else "India",
            preResolvedLanguage = if (colPreLang >= 0) c.getString(colPreLang) ?: "hi-IN" else "hi-IN",
            detectedLanguage = c.getString(c.getColumnIndexOrThrow("detected_language")),
            detectedEmotion = c.getString(c.getColumnIndexOrThrow("detected_emotion")),
            simSlot = c.getInt(c.getColumnIndexOrThrow("sim_slot")),
            recordingMode = c.getString(c.getColumnIndexOrThrow("recording_mode")),
            conversationGoal = if (colGoal >= 0) decryptField(c.getString(colGoal) ?: "") else "",
            summaryText = if (colSummary >= 0) decryptField(c.getString(colSummary) ?: "") else "",
            actionItemsJson = if (colActions >= 0) decryptField(c.getString(colActions) ?: "[]") else "[]",
            transcriptJson = if (colTranscript >= 0) decryptField(c.getString(colTranscript) ?: "[]") else "[]",
            callOutcome = if (colOutcome >= 0) c.getString(colOutcome) ?: "COMPLETED" else "COMPLETED",
            isBriefed = c.getInt(c.getColumnIndexOrThrow("is_briefed")) != 0
        )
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
        private const val DB_VERSION = 3
        private const val TABLE_CALLS = "autonomous_call_recordings"
        private const val TABLE_CONTACT_LANGUAGE = "contact_language_memory"

        @Volatile
        private var INSTANCE: JarvisAutonomousDatabase? = null

        @JvmStatic
        fun getInstance(context: Context): JarvisAutonomousDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: JarvisAutonomousDatabase(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }
    }
}
