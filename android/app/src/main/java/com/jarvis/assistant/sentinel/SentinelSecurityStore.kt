package com.jarvis.assistant.sentinel

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * JARVIS V7 — Smart Phone Guards Local Store & Private Encrypted Intruder Evidence Index.
 *
 * ZERO-LEAK LAW:
 * - Never writes intruder evidence metadata to Gemini, UnifiedTimelineRepository, MediaStore, or logs.
 * - Stores charger target threshold (80/85/90/95%, default 85%), enabled guard modes,
 *   consecutive lock-screen failed-attempt count (resets to 0 on onPasswordSucceeded),
 *   and the private encrypted Intruder Evidence record index.
 */
object SentinelSecurityStore {

    private const val PREFS_NAME = "jarvis_v65_sentinel_security_vault"
    private const val KEY_ENABLED_MODES = "enabled_modes"
    private const val KEY_CHARGER_TARGET_PERCENT = "charger_target_percent"
    private const val KEY_FAILED_UNLOCK_ATTEMPTS = "failed_unlock_attempts"
    private const val KEY_LAST_INTRUDER_CAPTURE_MS = "last_intruder_capture_ms"
    private const val KEY_EVIDENCE_INDEX_JSON = "intruder_evidence_index_json"

    val ALLOWED_CHARGER_TARGETS = listOf(80, 85, 90, 95)
    const val DEFAULT_CHARGER_TARGET_PERCENT = 85
    const val INTRUDER_FAILURE_THRESHOLD = 2

    private val lock = Any()

    private fun openPrefs(context: Context): SharedPreferences {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun getEnabledGuardModes(context: Context): Set<SentinelGuardMode> = synchronized(lock) {
        val raw = openPrefs(context).getString(KEY_ENABLED_MODES, null)
            ?: return@synchronized setOf(
                SentinelGuardMode.CHARGER_GUARD,
                SentinelGuardMode.TABLE_MOTION_GUARD,
                SentinelGuardMode.INTRUDER_SELFIE
            )
        if (raw.isBlank()) return@synchronized emptySet()
        raw.split(",")
            .mapNotNull { token -> SentinelGuardMode.entries.firstOrNull { it.wireValue == token.trim() } }
            .toSet()
    }

    fun setEnabledGuardModes(context: Context, modes: Set<SentinelGuardMode>) = synchronized(lock) {
        openPrefs(context).edit()
            .putString(KEY_ENABLED_MODES, modes.joinToString(",") { it.wireValue })
            .commit()
    }

    fun getChargerTargetPercent(context: Context): Int = synchronized(lock) {
        val stored = openPrefs(context).getInt(KEY_CHARGER_TARGET_PERCENT, DEFAULT_CHARGER_TARGET_PERCENT)
        if (stored in ALLOWED_CHARGER_TARGETS) stored else DEFAULT_CHARGER_TARGET_PERCENT
    }

    fun setChargerTargetPercent(context: Context, targetPercent: Int): Int = synchronized(lock) {
        val snapped = ALLOWED_CHARGER_TARGETS.minByOrNull { kotlin.math.abs(it - targetPercent) }
            ?: DEFAULT_CHARGER_TARGET_PERCENT
        openPrefs(context).edit().putInt(KEY_CHARGER_TARGET_PERCENT, snapped).commit()
        snapped
    }

    fun getFailedUnlockAttempts(context: Context): Int = synchronized(lock) {
        openPrefs(context).getInt(KEY_FAILED_UNLOCK_ATTEMPTS, 0).coerceAtLeast(0)
    }

    fun incrementFailedUnlockAttempts(context: Context): Int = synchronized(lock) {
        val next = (openPrefs(context).getInt(KEY_FAILED_UNLOCK_ATTEMPTS, 0).coerceAtLeast(0)) + 1
        openPrefs(context).edit().putInt(KEY_FAILED_UNLOCK_ATTEMPTS, next).commit()
        next
    }

    fun resetFailedUnlockAttempts(context: Context): Int = synchronized(lock) {
        openPrefs(context).edit().putInt(KEY_FAILED_UNLOCK_ATTEMPTS, 0).commit()
        0
    }

    fun getLastIntruderCaptureMs(context: Context): Long = synchronized(lock) {
        openPrefs(context).getLong(KEY_LAST_INTRUDER_CAPTURE_MS, 0L)
    }

    fun setLastIntruderCaptureMs(context: Context, timestampMs: Long) = synchronized(lock) {
        openPrefs(context).edit().putLong(KEY_LAST_INTRUDER_CAPTURE_MS, timestampMs).commit()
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
                            batteryPercent = o.optInt("batteryPercent", -1),
                            sharpnessVariance = o.optDouble("sharpnessVariance", 0.0),
                            faceDetected = o.optBoolean("faceDetected", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun clearIntruderEvidenceRecords(context: Context) = synchronized(lock) {
        openPrefs(context).edit().putString(KEY_EVIDENCE_INDEX_JSON, "[]").commit()
    }

    fun clearAllForTesting(context: Context) = synchronized(lock) {
        openPrefs(context).edit().clear().commit()
    }
}
