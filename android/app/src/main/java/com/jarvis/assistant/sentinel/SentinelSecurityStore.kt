package com.jarvis.assistant.sentinel

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/**
 * JARVIS V6.5 — Encrypted Security Store for Anti-Theft Sentinel, Stealth SOS,
 * Master Security PIN, Duress PIN, Stealth Voice Codeword, Trusted Contacts,
 * and private encrypted Intruder Evidence index.
 *
 * ZERO-LEAK LAW:
 * - Stores ONLY salted SHA-256 digests of Master PIN, Duress PIN, and Stealth Voice Codeword.
 * - Never writes secrets or evidence metadata to Gemini, UnifiedTimelineRepository, or plain logs.
 */
object SentinelSecurityStore {

    private const val PREFS_NAME = "jarvis_v65_sentinel_security_vault"
    private const val KEY_SALT_HEX = "pin_salt_hex"
    private const val KEY_MASTER_PIN_HASH = "master_pin_hash"
    private const val KEY_DURESS_PIN_HASH = "duress_pin_hash"
    private const val KEY_STEALTH_CODEWORD_HASH = "stealth_codeword_hash"
    private const val KEY_TRUSTED_CONTACTS_JSON = "trusted_contacts_json"
    private const val KEY_ENABLED_MODES = "enabled_modes"
    private const val KEY_SOS_TILE_SILENT_DEFAULT = "sos_tile_silent_default"
    private const val KEY_SOS_DEADMAN_SILENT_DEFAULT = "sos_deadman_silent_default"
    private const val KEY_VAULT_DISCONNECT_GRACE_SEC = "vault_disconnect_grace_sec"
    private const val KEY_VAULT_IDLE_TIMEOUT_MIN = "vault_idle_timeout_min"
    private const val KEY_EVIDENCE_INDEX_JSON = "intruder_evidence_index_json"
    private const val KEY_SOS_AUDIO_INDEX_JSON = "sos_audio_index_json"

    const val DEFAULT_VAULT_DISCONNECT_GRACE_SECONDS = 30
    const val DEFAULT_VAULT_IDLE_TIMEOUT_MINUTES = 10

    private val lock = Any()

    private fun openPrefs(context: Context): SharedPreferences {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun getOrCreateSalt(prefs: SharedPreferences): String {
        val existing = prefs.getString(KEY_SALT_HEX, "").orEmpty()
        if (existing.length >= 32) return existing
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val hex = bytes.joinToString("") { "%02x".format(Locale.US, it) }
        prefs.edit().putString(KEY_SALT_HEX, hex).commit()
        return hex
    }

    private fun saltedSha256(saltHex: String, secret: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$saltHex::v65::$secret".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(Locale.US, it) }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty() || a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }

    fun setMasterPin(context: Context, pin: String): Boolean = synchronized(lock) {
        val clean = pin.trim()
        if (clean.length !in 4..12 || !clean.all { it.isDigit() }) return@synchronized false
        val prefs = openPrefs(context)
        val salt = getOrCreateSalt(prefs)
        val hash = saltedSha256(salt, clean)
        val duressHash = prefs.getString(KEY_DURESS_PIN_HASH, "").orEmpty()
        if (duressHash.isNotEmpty() && constantTimeEquals(hash, duressHash)) {
            return@synchronized false
        }
        prefs.edit().putString(KEY_MASTER_PIN_HASH, hash).commit()
    }

    fun hasMasterPin(context: Context): Boolean = synchronized(lock) {
        openPrefs(context).getString(KEY_MASTER_PIN_HASH, "").orEmpty().isNotBlank()
    }

    fun verifyMasterPin(context: Context, pin: String): Boolean = synchronized(lock) {
        val clean = pin.trim()
        if (clean.isEmpty()) return@synchronized false
        val prefs = openPrefs(context)
        val expected = prefs.getString(KEY_MASTER_PIN_HASH, "").orEmpty()
        if (expected.isEmpty()) return@synchronized false
        val salt = getOrCreateSalt(prefs)
        constantTimeEquals(saltedSha256(salt, clean), expected)
    }

    fun setDuressPin(context: Context, pin: String): Boolean = synchronized(lock) {
        val clean = pin.trim()
        if (clean.length !in 4..12 || !clean.all { it.isDigit() }) return@synchronized false
        val prefs = openPrefs(context)
        val salt = getOrCreateSalt(prefs)
        val hash = saltedSha256(salt, clean)
        val masterHash = prefs.getString(KEY_MASTER_PIN_HASH, "").orEmpty()
        if (masterHash.isNotEmpty() && constantTimeEquals(hash, masterHash)) {
            return@synchronized false
        }
        prefs.edit().putString(KEY_DURESS_PIN_HASH, hash).commit()
    }

    fun hasDuressPin(context: Context): Boolean = synchronized(lock) {
        openPrefs(context).getString(KEY_DURESS_PIN_HASH, "").orEmpty().isNotBlank()
    }

    fun verifyDuressPin(context: Context, pin: String): Boolean = synchronized(lock) {
        val clean = pin.trim()
        if (clean.isEmpty()) return@synchronized false
        val prefs = openPrefs(context)
        val expected = prefs.getString(KEY_DURESS_PIN_HASH, "").orEmpty()
        if (expected.isEmpty()) return@synchronized false
        val salt = getOrCreateSalt(prefs)
        constantTimeEquals(saltedSha256(salt, clean), expected)
    }

    fun setStealthVoiceCodeword(context: Context, phrase: String): Boolean = synchronized(lock) {
        val normalized = normalizeCodeword(phrase)
        if (normalized.length < 4) return@synchronized false
        val prefs = openPrefs(context)
        val salt = getOrCreateSalt(prefs)
        prefs.edit().putString(KEY_STEALTH_CODEWORD_HASH, saltedSha256(salt, normalized)).commit()
    }

    fun hasStealthVoiceCodeword(context: Context): Boolean = synchronized(lock) {
        openPrefs(context).getString(KEY_STEALTH_CODEWORD_HASH, "").orEmpty().isNotBlank()
    }

    fun matchesStealthVoiceCodeword(context: Context, utterance: String): Boolean = synchronized(lock) {
        val prefs = openPrefs(context)
        val expected = prefs.getString(KEY_STEALTH_CODEWORD_HASH, "").orEmpty()
        if (expected.isEmpty()) return@synchronized false
        val salt = getOrCreateSalt(prefs)
        val normalized = normalizeCodeword(utterance)
        if (normalized.isEmpty()) return@synchronized false
        if (constantTimeEquals(saltedSha256(salt, normalized), expected)) return@synchronized true
        // Also check sliding n-gram windows (2..6 words) so natural sentences containing the codeword trigger stealthily
        val words = normalized.split(' ').filter { it.isNotBlank() }
        val maxWindow = minOf(6, words.size)
        for (window in 2..maxWindow) {
            for (start in 0..(words.size - window)) {
                val slice = words.subList(start, start + window).joinToString(" ")
                if (constantTimeEquals(saltedSha256(salt, slice), expected)) {
                    return@synchronized true
                }
            }
        }
        false
    }

    private fun normalizeCodeword(raw: String): String =
        raw.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    fun getTrustedContacts(context: Context): List<TrustedEmergencyContact> = synchronized(lock) {
        val raw = openPrefs(context).getString(KEY_TRUSTED_CONTACTS_JSON, "[]").orEmpty()
        runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    val name = obj.optString("name", "").trim()
                    val phone = obj.optString("phoneNumber", "").trim()
                    if (id.isNotEmpty() && phone.isNotEmpty()) {
                        add(TrustedEmergencyContact(id = id, name = name.ifBlank { phone }, phoneNumber = phone))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveTrustedContacts(context: Context, contacts: List<TrustedEmergencyContact>): Boolean = synchronized(lock) {
        val arr = JSONArray()
        contacts.take(5).forEach { contact ->
            arr.put(
                JSONObject()
                    .put("id", contact.id)
                    .put("name", contact.name.trim().take(60))
                    .put("phoneNumber", contact.phoneNumber.trim().take(24))
            )
        }
        openPrefs(context).edit().putString(KEY_TRUSTED_CONTACTS_JSON, arr.toString()).commit()
    }

    fun getEnabledGuardModes(context: Context): Set<SentinelGuardMode> = synchronized(lock) {
        val raw = openPrefs(context).getString(KEY_ENABLED_MODES, null)
            ?: return@synchronized setOf(
                SentinelGuardMode.CHARGER_GUARD,
                SentinelGuardMode.POCKET_GUARD,
                SentinelGuardMode.TABLE_MOTION_GUARD
            )
        raw.split(",")
            .mapNotNull { token -> SentinelGuardMode.entries.firstOrNull { it.wireValue == token.trim() } }
            .toSet()
    }

    fun setEnabledGuardModes(context: Context, modes: Set<SentinelGuardMode>) = synchronized(lock) {
        openPrefs(context).edit()
            .putString(KEY_ENABLED_MODES, modes.joinToString(",") { it.wireValue })
            .commit()
    }

    fun isSosTileSilentDefault(context: Context): Boolean = synchronized(lock) {
        openPrefs(context).getBoolean(KEY_SOS_TILE_SILENT_DEFAULT, true)
    }

    fun setSosTileSilentDefault(context: Context, silent: Boolean) = synchronized(lock) {
        openPrefs(context).edit().putBoolean(KEY_SOS_TILE_SILENT_DEFAULT, silent).commit()
    }

    fun isSosDeadManSilentDefault(context: Context): Boolean = synchronized(lock) {
        openPrefs(context).getBoolean(KEY_SOS_DEADMAN_SILENT_DEFAULT, true)
    }

    fun setSosDeadManSilentDefault(context: Context, silent: Boolean) = synchronized(lock) {
        openPrefs(context).edit().putBoolean(KEY_SOS_DEADMAN_SILENT_DEFAULT, silent).commit()
    }

    fun getVaultDisconnectGraceSec(context: Context): Int = synchronized(lock) {
        openPrefs(context).getInt(KEY_VAULT_DISCONNECT_GRACE_SEC, DEFAULT_VAULT_DISCONNECT_GRACE_SECONDS)
            .coerceIn(5, 300)
    }

    fun setVaultDisconnectGraceSec(context: Context, seconds: Int) = synchronized(lock) {
        openPrefs(context).edit().putInt(KEY_VAULT_DISCONNECT_GRACE_SEC, seconds.coerceIn(5, 300)).commit()
    }

    fun getVaultIdleTimeoutMin(context: Context): Int = synchronized(lock) {
        openPrefs(context).getInt(KEY_VAULT_IDLE_TIMEOUT_MIN, DEFAULT_VAULT_IDLE_TIMEOUT_MINUTES)
            .coerceIn(1, 60)
    }

    fun setVaultIdleTimeoutMin(context: Context, minutes: Int) = synchronized(lock) {
        openPrefs(context).edit().putInt(KEY_VAULT_IDLE_TIMEOUT_MIN, minutes.coerceIn(1, 60)).commit()
    }

    fun recordIntruderEvidence(context: Context, record: IntruderEvidenceRecord) = synchronized(lock) {
        val current = getIntruderEvidenceRecords(context).toMutableList()
        current.add(0, record)
        val trimmed = current.take(40)
        val arr = JSONArray()
        trimmed.forEach { rec ->
            arr.put(
                JSONObject()
                    .put("id", rec.id)
                    .put("encryptedFilePath", rec.encryptedFilePath)
                    .put("capturedAtUtcMs", rec.capturedAtUtcMs)
                    .put("capturedAtUtcIso", rec.capturedAtUtcIso)
                    .put("capturedAtIstIso", rec.capturedAtIstIso)
                    .put("triggerMode", rec.triggerMode)
                    .put("latitude", rec.latitude ?: JSONObject.NULL)
                    .put("longitude", rec.longitude ?: JSONObject.NULL)
                    .put("locationAccuracyMeters", rec.locationAccuracyMeters ?: JSONObject.NULL)
                    .put("batteryPercent", rec.batteryPercent)
                    .put("sharpnessVariance", rec.sharpnessVariance)
                    .put("faceDetected", rec.faceDetected)
            )
        }
        openPrefs(context).edit().putString(KEY_EVIDENCE_INDEX_JSON, arr.toString()).commit()
    }

    fun getIntruderEvidenceRecords(context: Context): List<IntruderEvidenceRecord> = synchronized(lock) {
        val raw = openPrefs(context).getString(KEY_EVIDENCE_INDEX_JSON, "[]").orEmpty()
        runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        IntruderEvidenceRecord(
                            id = o.optString("id"),
                            encryptedFilePath = o.optString("encryptedFilePath"),
                            capturedAtUtcMs = o.optLong("capturedAtUtcMs"),
                            capturedAtUtcIso = o.optString("capturedAtUtcIso"),
                            capturedAtIstIso = o.optString("capturedAtIstIso"),
                            triggerMode = o.optString("triggerMode"),
                            latitude = if (o.isNull("latitude")) null else o.optDouble("latitude"),
                            longitude = if (o.isNull("longitude")) null else o.optDouble("longitude"),
                            locationAccuracyMeters = if (o.isNull("locationAccuracyMeters")) null else o.optDouble("locationAccuracyMeters").toFloat(),
                            batteryPercent = o.optInt("batteryPercent", -1),
                            sharpnessVariance = o.optDouble("sharpnessVariance", 0.0),
                            faceDetected = o.optBoolean("faceDetected", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun recordSosAudioClipPath(context: Context, encryptedPath: String) = synchronized(lock) {
        val existing = getSosAudioClipPaths(context).toMutableList()
        existing.add(0, encryptedPath)
        val arr = JSONArray()
        existing.take(25).forEach { arr.put(it) }
        openPrefs(context).edit().putString(KEY_SOS_AUDIO_INDEX_JSON, arr.toString()).commit()
    }

    fun getSosAudioClipPaths(context: Context): List<String> = synchronized(lock) {
        val raw = openPrefs(context).getString(KEY_SOS_AUDIO_INDEX_JSON, "[]").orEmpty()
        runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { p -> p.isNotBlank() } }
        }.getOrDefault(emptyList())
    }

    fun clearAllForTesting(context: Context) = synchronized(lock) {
        openPrefs(context).edit().clear().commit()
    }
}
