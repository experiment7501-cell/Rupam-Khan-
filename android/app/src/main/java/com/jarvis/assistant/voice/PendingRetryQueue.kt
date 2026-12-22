package com.jarvis.assistant.voice

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

enum class PendingRetryKind(val isReadOnlySafe: Boolean) {
    WEB_SEARCH(isReadOnlySafe = true),
    INFO_LOOKUP(isReadOnlySafe = true),
    WEATHER_LOOKUP(isReadOnlySafe = true),
    PHONE_CALL(isReadOnlySafe = false),
    SEND_MESSAGE(isReadOnlySafe = false),
    ORDER_OR_PAYMENT(isReadOnlySafe = false),
    FILE_MUTATION(isReadOnlySafe = false),
    SETTING_CHANGE(isReadOnlySafe = false),
    DESTRUCTIVE_ACTION(isReadOnlySafe = false)
}

enum class PendingRetryTrigger {
    NETWORK_ONLINE,
    COOLDOWN_END
}

data class PendingRetryEntry(
    val retryId: String,
    val kind: PendingRetryKind,
    val query: String,
    val locationHint: String = "",
    val language: String = "hinglish",
    val trigger: PendingRetryTrigger,
    val targetModelId: String = "",
    val createdAtMs: Long,
    val dueAtMs: Long,
    val expiresAtMs: Long,
    val attempts: Int = 0
)

/**
 * Lightweight, 0-polling, 1-time Pending Retry Queue for STRICTLY read-only/search requests
 * that temporarily fail due to offline internet or a brief 429 cooldown.
 *
 * Guarantees:
 * - Strictly rejects calls, messages, orders, payments, file mutations, and destructive actions.
 * - Max 5 queued entries, deduplicated by normalized `(kind, query, locationHint)`.
 * - Hard 15-minute expiry (`TTL_MS`) and max 1 automatic retry attempt (`MAX_ATTEMPTS = 1`).
 * - Driven strictly by event callbacks ([OnlineConnectivityMonitor] or single-shot cooldown wake) — ZERO polling.
 */
class PendingRetryQueue(
    private val persistenceFile: File? = null,
    private val maxEntries: Int = MAX_ENTRIES,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val onScheduleWake: ((trigger: PendingRetryTrigger, delayMs: Long) -> Unit)? = null
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, PendingRetryEntry>()

    init {
        loadFromDisk()
    }

    private fun dedupeKey(kind: PendingRetryKind, query: String, locationHint: String): String {
        return "${kind.name}|${query.trim().lowercase(Locale.ROOT)}|${locationHint.trim().lowercase(Locale.ROOT)}"
    }

    fun enqueueIfAllowed(
        kind: PendingRetryKind,
        query: String,
        trigger: PendingRetryTrigger,
        locationHint: String = "",
        language: String = "hinglish",
        targetModelId: String = "",
        cooldownDelayMs: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): PendingRetryEntry? {
        if (!kind.isReadOnlySafe) return null
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return null

        val key = dedupeKey(kind, cleanQuery, locationHint)
        val entry: PendingRetryEntry
        val wakeDelayMs: Long
        synchronized(lock) {
            pruneExpiredLocked(nowMs)
            val existing = entries[key]
            if (existing != null) {
                return existing
            }
            while (entries.size >= maxEntries) {
                val eldestKey = entries.entries.firstOrNull()?.key ?: break
                entries.remove(eldestKey)
            }
            wakeDelayMs = if (trigger == PendingRetryTrigger.COOLDOWN_END) {
                cooldownDelayMs.coerceAtLeast(1_000L) + 2_000L
            } else {
                0L
            }
            entry = PendingRetryEntry(
                retryId = "rq_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                kind = kind,
                query = cleanQuery,
                locationHint = locationHint.trim(),
                language = language.trim().ifBlank { "hinglish" },
                trigger = trigger,
                targetModelId = targetModelId.trim(),
                createdAtMs = nowMs,
                dueAtMs = nowMs + wakeDelayMs,
                expiresAtMs = nowMs + ttlMs,
                attempts = 0
            )
            entries[key] = entry
            saveToDiskLocked()
        }
        if (trigger == PendingRetryTrigger.COOLDOWN_END) {
            runCatching { onScheduleWake?.invoke(PendingRetryTrigger.COOLDOWN_END, wakeDelayMs) }
        }
        return entry
    }

    fun drainDueEntries(
        trigger: PendingRetryTrigger,
        nowMs: Long = System.currentTimeMillis()
    ): List<PendingRetryEntry> {
        synchronized(lock) {
            pruneExpiredLocked(nowMs)
            val due = mutableListOf<PendingRetryEntry>()
            val toRemove = mutableListOf<String>()
            for ((key, entry) in entries) {
                if (entry.attempts >= MAX_ATTEMPTS) {
                    toRemove.add(key)
                    continue
                }
                val isDue = when (trigger) {
                    PendingRetryTrigger.NETWORK_ONLINE -> entry.trigger == PendingRetryTrigger.NETWORK_ONLINE
                    PendingRetryTrigger.COOLDOWN_END ->
                        entry.trigger == PendingRetryTrigger.COOLDOWN_END && nowMs >= entry.dueAtMs
                }
                if (isDue) {
                    due.add(entry.copy(attempts = entry.attempts + 1))
                    toRemove.add(key)
                }
            }
            if (toRemove.isNotEmpty()) {
                toRemove.forEach { entries.remove(it) }
                saveToDiskLocked()
            }
            return due
        }
    }

    fun activeCount(nowMs: Long = System.currentTimeMillis()): Int {
        synchronized(lock) {
            pruneExpiredLocked(nowMs)
            return entries.size
        }
    }

    fun hasPendingRetries(nowMs: Long = System.currentTimeMillis()): Boolean = activeCount(nowMs) > 0

    fun snapshot(nowMs: Long = System.currentTimeMillis()): List<PendingRetryEntry> {
        synchronized(lock) {
            pruneExpiredLocked(nowMs)
            return entries.values.toList()
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            saveToDiskLocked()
        }
    }

    private fun pruneExpiredLocked(nowMs: Long) {
        val expiredKeys = entries.entries
            .filter { nowMs > it.value.expiresAtMs || it.value.attempts >= MAX_ATTEMPTS }
            .map { it.key }
        if (expiredKeys.isNotEmpty()) {
            expiredKeys.forEach { entries.remove(it) }
            saveToDiskLocked()
        }
    }

    private fun loadFromDisk() {
        val f = persistenceFile ?: return
        if (!f.exists()) return
        synchronized(lock) {
            runCatching {
                val arr = JSONArray(f.readText(Charsets.UTF_8))
                val now = System.currentTimeMillis()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val kind = runCatching { PendingRetryKind.valueOf(obj.optString("kind")) }.getOrNull() ?: continue
                    if (!kind.isReadOnlySafe) continue
                    val trigger = runCatching { PendingRetryTrigger.valueOf(obj.optString("trigger")) }.getOrNull() ?: continue
                    val expiresAt = obj.optLong("expiresAtMs", 0L)
                    val attempts = obj.optInt("attempts", 0)
                    if (now > expiresAt || attempts >= MAX_ATTEMPTS) continue
                    val query = obj.optString("query", "").trim()
                    if (query.isEmpty()) continue
                    val loc = obj.optString("locationHint", "")
                    val entry = PendingRetryEntry(
                        retryId = obj.optString("retryId", "rq_${i}"),
                        kind = kind,
                        query = query,
                        locationHint = loc,
                        language = obj.optString("language", "hinglish"),
                        trigger = trigger,
                        targetModelId = obj.optString("targetModelId", ""),
                        createdAtMs = obj.optLong("createdAtMs", now),
                        dueAtMs = obj.optLong("dueAtMs", now),
                        expiresAtMs = expiresAt,
                        attempts = attempts
                    )
                    entries[dedupeKey(kind, query, loc)] = entry
                }
            }
        }
    }

    private fun saveToDiskLocked() {
        val f = persistenceFile ?: return
        runCatching {
            val arr = JSONArray()
            for (e in entries.values) {
                arr.put(
                    JSONObject()
                        .put("retryId", e.retryId)
                        .put("kind", e.kind.name)
                        .put("query", e.query)
                        .put("locationHint", e.locationHint)
                        .put("language", e.language)
                        .put("trigger", e.trigger.name)
                        .put("targetModelId", e.targetModelId)
                        .put("createdAtMs", e.createdAtMs)
                        .put("dueAtMs", e.dueAtMs)
                        .put("expiresAtMs", e.expiresAtMs)
                        .put("attempts", e.attempts)
                )
            }
            f.parentFile?.mkdirs()
            f.writeText(arr.toString(), Charsets.UTF_8)
        }
    }

    companion object {
        const val MAX_ENTRIES = 5
        const val DEFAULT_TTL_MS = 15L * 60_000L
        const val MAX_ATTEMPTS = 1
    }
}
