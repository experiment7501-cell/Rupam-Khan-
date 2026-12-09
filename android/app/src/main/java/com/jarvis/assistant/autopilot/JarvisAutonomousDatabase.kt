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
 * Room Entity for Autonomous Bidirectional Call Recordings & Audio Vault.
 * Strictly stores audio recording references (JARVIS Phone contentUri + local duplex filePath)
 * and call metadata without AI text summaries.
 */
@Entity(tableName = "autonomous_call_recordings")
data class CallRecordingEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val bridgeId: String = "",
    val direction: String = "INBOUND", // "INBOUND" | "OUTBOUND"
    val callType: String = "INCOMING", // "INCOMING" | "OUTGOING"
    val aiHandled: Boolean = true,
    val callerName: String,
    val phoneNumber: String,
    val filePath: String,
    val contentUri: String = "",
    val timestampMs: Long,
    val durationSeconds: Int,
    val telecomCircle: String = "India",
    val preResolvedLanguage: String = "hi-IN",
    val detectedLanguage: String,
    val detectedEmotion: String,
    val simSlot: Int,
    val recordingMode: String,
    val conversationGoal: String = "",
    val transcriptJson: String = "[]",
    val callOutcome: String = "COMPLETED",
    val isBriefed: Boolean = false,
    val callerRmsDb: Double = -96.0,
    val assistantRmsDb: Double = -96.0,
    val diagnosticsBadge: String = ""
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("id", id)
            put("bridgeId", bridgeId.ifEmpty { id.toString() })
            put("direction", direction)
            put("callType", callType)
            put("aiHandled", aiHandled)
            put("callerName", callerName)
            put("phoneNumber", phoneNumber)
            put("filePath", filePath)
            put("contentUri", contentUri)
            put("timestampMs", timestampMs)
            put("timestamp", timestampMs)
            put("durationSeconds", durationSeconds)
            put("durationSec", durationSeconds)
            put("telecomCircle", telecomCircle)
            put("preResolvedLanguage", preResolvedLanguage)
            put("detectedLanguage", detectedLanguage)
            put("detectedEmotion", detectedEmotion)
            put("simSlot", simSlot)
            put("recordingMode", recordingMode)
            put("conversationGoal", conversationGoal)
            put("callOutcome", callOutcome)
            put("isBriefed", isBriefed)
            put("callerRmsDb", callerRmsDb)
            put("assistantRmsDb", assistantRmsDb)
            put("diagnosticsBadge", diagnosticsBadge)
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
                bridge_id TEXT NOT NULL DEFAULT '',
                direction TEXT NOT NULL DEFAULT 'INBOUND',
                call_type TEXT NOT NULL DEFAULT 'INCOMING',
                ai_handled INTEGER NOT NULL DEFAULT 1,
                caller_name_enc TEXT NOT NULL,
                phone_number_enc TEXT NOT NULL,
                file_path_enc TEXT NOT NULL,
                content_uri_enc TEXT NOT NULL DEFAULT '',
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
                is_briefed INTEGER NOT NULL DEFAULT 0,
                caller_rms_db REAL NOT NULL DEFAULT -96.0,
                assistant_rms_db REAL NOT NULL DEFAULT -96.0,
                diagnostics_badge TEXT NOT NULL DEFAULT ''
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
        if (oldVersion < 4) {
            val v4Columns = listOf(
                "ALTER TABLE $TABLE_CALLS ADD COLUMN bridge_id TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE $TABLE_CALLS ADD COLUMN call_type TEXT NOT NULL DEFAULT 'INCOMING'",
                "ALTER TABLE $TABLE_CALLS ADD COLUMN ai_handled INTEGER NOT NULL DEFAULT 1",
                "ALTER TABLE $TABLE_CALLS ADD COLUMN content_uri_enc TEXT NOT NULL DEFAULT ''"
            )
            for (sql in v4Columns) {
                try {
                    db.execSQL(sql)
                } catch (_: Exception) {
                }
            }
        }
        if (oldVersion < 5) {
            val v5Columns = listOf(
                "ALTER TABLE $TABLE_CALLS ADD COLUMN caller_rms_db REAL NOT NULL DEFAULT -96.0",
                "ALTER TABLE $TABLE_CALLS ADD COLUMN assistant_rms_db REAL NOT NULL DEFAULT -96.0",
                "ALTER TABLE $TABLE_CALLS ADD COLUMN diagnostics_badge TEXT NOT NULL DEFAULT ''"
            )
            for (sql in v5Columns) {
                try {
                    db.execSQL(sql)
                } catch (_: Exception) {
                }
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
            put("bridge_id", entity.bridgeId)
            put("direction", entity.direction)
            put("call_type", entity.callType)
            put("ai_handled", if (entity.aiHandled) 1 else 0)
            put("caller_name_enc", encryptField(entity.callerName))
            put("phone_number_enc", encryptField(entity.phoneNumber))
            put("file_path_enc", encryptField(entity.filePath))
            put("content_uri_enc", encryptField(entity.contentUri))
            put("timestamp_ms", entity.timestampMs)
            put("duration_seconds", entity.durationSeconds)
            put("telecom_circle", entity.telecomCircle)
            put("pre_resolved_language", entity.preResolvedLanguage)
            put("detected_language", entity.detectedLanguage)
            put("detected_emotion", entity.detectedEmotion)
            put("sim_slot", entity.simSlot)
            put("recording_mode", entity.recordingMode)
            put("conversation_goal_enc", encryptField(entity.conversationGoal))
            put("summary_text_enc", "")
            put("action_items_enc", "[]")
            put("transcript_json_enc", encryptField(entity.transcriptJson))
            put("call_outcome", entity.callOutcome)
            put("is_briefed", if (entity.isBriefed) 1 else 0)
            put("caller_rms_db", entity.callerRmsDb)
            put("assistant_rms_db", entity.assistantRmsDb)
            put("diagnostics_badge", entity.diagnosticsBadge)
        }
        return writableDatabase.insert(TABLE_CALLS, null, values)
    }

    /**
     * Upserts a recording received from the JARVIS Phone companion app (`getRecordingsJson()` or `onRecordingSaved`).
     * Merges cleanly with any existing local AI duplex recording from the same call window.
     */
    @Synchronized
    fun upsertRecordingFromBridge(
        bridgeId: String,
        callerName: String,
        phoneNumber: String,
        timestampMs: Long,
        durationSeconds: Int,
        callType: String,
        aiHandled: Boolean,
        contentUri: String
    ): Long {
        val cleanBridgeId = bridgeId.trim()
        val recent = getRecentCalls(60)
        val normPhone = PreCallGeoLanguageResolver.normalizePhoneNumber(phoneNumber)

        val matched = recent.firstOrNull { row ->
            (cleanBridgeId.isNotEmpty() && row.bridgeId == cleanBridgeId) ||
                (contentUri.isNotEmpty() && row.contentUri == contentUri) ||
                (row.contentUri.isEmpty() &&
                    kotlin.math.abs(row.timestampMs - timestampMs) <= 45_000L &&
                    (normPhone.isEmpty() ||
                        PreCallGeoLanguageResolver.normalizePhoneNumber(row.phoneNumber) == normPhone))
        }

        val normalizedCallType = if (callType.uppercase().contains("OUT")) "OUTGOING" else "INCOMING"
        val direction = if (normalizedCallType == "OUTGOING") "OUTBOUND" else "INBOUND"

        if (matched != null) {
            val values = ContentValues().apply {
                if (cleanBridgeId.isNotEmpty()) put("bridge_id", cleanBridgeId)
                if (contentUri.isNotEmpty()) put("content_uri_enc", encryptField(contentUri))
                if (callerName.isNotBlank() && (matched.callerName.isBlank() || matched.callerName == "Caller")) {
                    put("caller_name_enc", encryptField(callerName))
                }
                if (phoneNumber.isNotBlank() && matched.phoneNumber.isBlank()) {
                    put("phone_number_enc", encryptField(phoneNumber))
                }
                if (durationSeconds > matched.durationSeconds) {
                    put("duration_seconds", durationSeconds)
                }
                put("call_type", normalizedCallType)
                put("ai_handled", if (aiHandled || matched.aiHandled) 1 else 0)
            }
            writableDatabase.update(TABLE_CALLS, values, "id = ?", arrayOf(matched.id.toString()))
            return matched.id
        }

        val geo = PreCallGeoLanguageResolver.resolvePreCallRegionAndLanguage(
            context = appContext,
            phoneNumberRaw = phoneNumber,
            explicitLanguageOverride = null
        )
        return insertCallRecording(
            CallRecordingEntity(
                bridgeId = cleanBridgeId,
                direction = direction,
                callType = normalizedCallType,
                aiHandled = aiHandled,
                callerName = callerName.ifBlank { phoneNumber.ifBlank { "Unknown Caller" } },
                phoneNumber = phoneNumber,
                filePath = "",
                contentUri = contentUri,
                timestampMs = timestampMs,
                durationSeconds = durationSeconds.coerceAtLeast(1),
                telecomCircle = geo.telecomCircle,
                preResolvedLanguage = geo.languageCode,
                detectedLanguage = geo.languageCode,
                detectedEmotion = CallerEmotionCategory.CASUAL_FRIENDLY.name,
                simSlot = 1,
                recordingMode = "JARVIS_PHONE_BRIDGE",
                conversationGoal = "",
                transcriptJson = "[]",
                callOutcome = "COMPLETED",
                isBriefed = false
            )
        )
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
    override fun deleteRecordingById(id: Long) {
        val existing = getRecordingById(id)
        if (existing != null) {
            if (existing.filePath.isNotBlank()) {
                try {
                    val f = File(existing.filePath)
                    if (f.exists()) {
                        f.delete()
                    }
                } catch (_: Exception) {
                }
            }
            if (existing.contentUri.isNotBlank()) {
                try {
                    appContext.contentResolver.delete(android.net.Uri.parse(existing.contentUri), null, null)
                } catch (_: Exception) {
                }
            }
        }
        writableDatabase.delete(TABLE_CALLS, "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun clearAllData() {
        val existing = getRecentCalls(200)
        existing.forEach { rec ->
            if (rec.filePath.isNotBlank()) {
                try {
                    val f = File(rec.filePath)
                    if (f.exists()) f.delete()
                } catch (_: Exception) {
                }
            }
        }
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete(TABLE_CALLS, null, null)
            writableDatabase.delete(TABLE_CONTACT_LANGUAGE, null, null)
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
        // Trim table to latest 120 entries to keep storage compact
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

    private fun readEntity(c: Cursor): CallRecordingEntity {
        val colBridgeId = c.getColumnIndex("bridge_id")
        val colDirection = c.getColumnIndex("direction")
        val colCallType = c.getColumnIndex("call_type")
        val colAiHandled = c.getColumnIndex("ai_handled")
        val colContentUri = c.getColumnIndex("content_uri_enc")
        val colCircle = c.getColumnIndex("telecom_circle")
        val colPreLang = c.getColumnIndex("pre_resolved_language")
        val colGoal = c.getColumnIndex("conversation_goal_enc")
        val colTranscript = c.getColumnIndex("transcript_json_enc")
        val colOutcome = c.getColumnIndex("call_outcome")
        val colCallerRms = c.getColumnIndex("caller_rms_db")
        val colAssistantRms = c.getColumnIndex("assistant_rms_db")
        val colDiagBadge = c.getColumnIndex("diagnostics_badge")

        val direction = if (colDirection >= 0) c.getString(colDirection) ?: "INBOUND" else "INBOUND"
        val callType = if (colCallType >= 0) {
            c.getString(colCallType) ?: if (direction == "OUTBOUND") "OUTGOING" else "INCOMING"
        } else {
            if (direction == "OUTBOUND") "OUTGOING" else "INCOMING"
        }

        return CallRecordingEntity(
            id = c.getLong(c.getColumnIndexOrThrow("id")),
            bridgeId = if (colBridgeId >= 0) c.getString(colBridgeId) ?: "" else "",
            direction = direction,
            callType = callType,
            aiHandled = if (colAiHandled >= 0) c.getInt(colAiHandled) != 0 else true,
            callerName = decryptField(c.getString(c.getColumnIndexOrThrow("caller_name_enc"))),
            phoneNumber = decryptField(c.getString(c.getColumnIndexOrThrow("phone_number_enc"))),
            filePath = decryptField(c.getString(c.getColumnIndexOrThrow("file_path_enc"))),
            contentUri = if (colContentUri >= 0) decryptField(c.getString(colContentUri) ?: "") else "",
            timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms")),
            durationSeconds = c.getInt(c.getColumnIndexOrThrow("duration_seconds")),
            telecomCircle = if (colCircle >= 0) c.getString(colCircle) ?: "India" else "India",
            preResolvedLanguage = if (colPreLang >= 0) c.getString(colPreLang) ?: "hi-IN" else "hi-IN",
            detectedLanguage = c.getString(c.getColumnIndexOrThrow("detected_language")),
            detectedEmotion = c.getString(c.getColumnIndexOrThrow("detected_emotion")),
            simSlot = c.getInt(c.getColumnIndexOrThrow("sim_slot")),
            recordingMode = c.getString(c.getColumnIndexOrThrow("recording_mode")),
            conversationGoal = if (colGoal >= 0) decryptField(c.getString(colGoal) ?: "") else "",
            transcriptJson = if (colTranscript >= 0) decryptField(c.getString(colTranscript) ?: "[]") else "[]",
            callOutcome = if (colOutcome >= 0) c.getString(colOutcome) ?: "COMPLETED" else "COMPLETED",
            isBriefed = c.getInt(c.getColumnIndexOrThrow("is_briefed")) != 0,
            callerRmsDb = if (colCallerRms >= 0) c.getDouble(colCallerRms) else -96.0,
            assistantRmsDb = if (colAssistantRms >= 0) c.getDouble(colAssistantRms) else -96.0,
            diagnosticsBadge = if (colDiagBadge >= 0) c.getString(colDiagBadge) ?: "" else ""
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
        private const val DB_VERSION = 6
        private const val TABLE_CALLS = "autonomous_call_recordings"
        private const val TABLE_CONTACT_LANGUAGE = "contact_language_memory"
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
