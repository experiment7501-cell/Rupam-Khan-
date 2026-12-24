package com.jarvis.assistant.pcautomation

import android.content.Context
import androidx.annotation.Keep
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.hyperawareness.QuietCoWorkingMode
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@Keep
data class QueuedPcHandoffEvent(
    val eventId: String = "handoff_${UUID.randomUUID().toString().replace("-", "").take(12)}",
    val kind: String,
    val payload: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Keep
data class PcDeltaSyncResult(
    val ok: Boolean,
    val eventId: String,
    val newlyAppliedEvents: Int,
    val skippedDuplicateEvents: Int,
    val syncedSkillsCount: Int,
    val flushedQueueCount: Int,
    val timestampMs: Long
)

/**
 * JARVIS V5.6 — Idempotent Auto-Sync Engine (`PcAutoSyncCoordinator`).
 *
 * Runs silently on EVERY automatic reconnect, every 5 minutes while connected, and on-demand
 * via Developer Vault "Force Sync Now". Every sync record carries a deterministic UUID
 * deduplicated in `pc_sync_dedup_ledger` (SQLite v19 WAL) so repeated reconnects NEVER
 * create duplicate rows or lock SQLite.
 */
object PcAutoSyncCoordinator {

    private val offlineQueue = CopyOnWriteArrayList<QueuedPcHandoffEvent>()

    fun enqueueOfflineHandoff(kind: String, payload: String, eventId: String = ""): QueuedPcHandoffEvent {
        val cleanId = eventId.trim().ifBlank {
            "handoff_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        }
        val item = QueuedPcHandoffEvent(eventId = cleanId, kind = kind.trim(), payload = payload)
        if (offlineQueue.none { it.eventId == cleanId }) {
            offlineQueue.add(item)
        }
        return item
    }

    fun pendingQueueCount(): Int = offlineQueue.size

    fun computeSkillsVersionHash(skills: List<PcLearnedSkillRecord>): String {
        val sorted = skills.sortedBy { it.skillId }
            .joinToString("|") { "${it.skillId}:${it.normalizedKey}:${it.successCount}:${it.lastUsedAtMs}" }
        val digest = MessageDigest.getInstance("SHA-256").digest(sorted.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }

    /**
     * Executes a single lightweight, idempotent JSON delta sync with the paired PC over
     * `PcTunnelTransport` (defaults to `ZeroTouchPcTunnel`).
     */
    suspend fun syncNow(
        context: Context,
        transport: PcTunnelTransport = ZeroTouchPcTunnel.getInstance(context.applicationContext),
        eventIdOverride: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): PcDeltaSyncResult {
        val appCtx = context.applicationContext
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        val tunnel = ZeroTouchPcTunnel.getInstance(appCtx)
        val skills = runCatching { db.getAllPcLearnedSkills() }.getOrDefault(emptyList())
        val skillsHash = computeSkillsVersionHash(skills)
        val pendingSnapshot = offlineQueue.toList()
        val activeLease = DeviceElectionLock.currentOwner(nowMs)
        val quietMode = QuietCoWorkingMode.isActive

        val syncEventId = eventIdOverride?.trim()?.takeIf { it.isNotBlank() }
            ?: "sync_${skillsHash}_${if (quietMode) "q1" else "q0"}_${activeLease ?: "free"}_${pendingSnapshot.size}"

        val deltaPayload = JSONObject().apply {
            put("type", "delta_sync_v56")
            put("eventId", syncEventId)
            put("skillsVersionHash", skillsHash)
            put("skillsCount", skills.size)
            put("skills", JSONArray().apply {
                skills.take(50).forEach { s ->
                    put(
                        JSONObject().apply {
                            put("skillId", s.skillId)
                            put("triggerPhrase", s.triggerPhrase)
                            put("normalizedKey", s.normalizedKey)
                            put("stepsJson", s.stepsJson)
                            put("capabilityIdsCsv", s.capabilityIdsCsv)
                            put("successCount", s.successCount)
                            put("lastUsedAtMs", s.lastUsedAtMs)
                        }
                    )
                }
            })
            put("deviceElectionLock", JSONObject().apply {
                put("activeEarOwner", activeLease ?: "")
                put("killSwitchEngaged", DeviceElectionLock.isKillSwitchEngaged())
            })
            put("ambientVibe", JSONObject().apply {
                put("quietCoWorkingActive", quietMode)
            })
            put("oneSoul", com.jarvis.assistant.hyperawareness.LivingVaultsSoulBridge.exportOneSoulSyncJson(appCtx))
            put("queuedHandoffs", JSONArray().apply {
                pendingSnapshot.forEach { ev ->
                    put(
                        JSONObject().apply {
                            put("eventId", ev.eventId)
                            put("kind", ev.kind)
                            put("payload", ev.payload)
                            put("createdAtMs", ev.createdAtMs)
                        }
                    )
                }
            })
            put("events", JSONArray().apply {
                pendingSnapshot.forEach { ev ->
                    put(
                        JSONObject().apply {
                            put("eventId", ev.eventId)
                            put("kind", ev.kind)
                            put("payload", ev.payload)
                            put("createdAtMs", ev.createdAtMs)
                        }
                    )
                }
            })
        }

        val responseRaw = runCatching { transport.sendDeltaSync(deltaPayload.toString()) }
            .onFailure {
                JarvisPipelineDiagnostics.recordError("PcAutoSyncCoordinator", "Delta sync transmit failed", it)
            }
            .getOrNull()

        var newlyApplied = 0
        var skippedDuplicates = 0
        var flushed = 0

        if (responseRaw != null) {
            val respObj = runCatching { JSONObject(responseRaw) }.getOrNull()
            if (respObj != null && respObj.optBoolean("ok", true)) {
                if (db.recordIdempotentPcSyncEvent(syncEventId, "outbound_delta", skillsHash, nowMs)) {
                    newlyApplied++
                } else {
                    skippedDuplicates++
                }

                // Clear acknowledged offline handoff items
                if (pendingSnapshot.isNotEmpty()) {
                    pendingSnapshot.forEach { item ->
                        db.recordIdempotentPcSyncEvent(item.eventId, "handoff_${item.kind}", "", nowMs)
                        if (offlineQueue.remove(item)) flushed++
                    }
                }

                // Apply any new PC-learned skills idempotently (accept both incomingSkills and canonical skills)
                val incomingSkills = respObj.optJSONArray("incomingSkills") ?: respObj.optJSONArray("skills")
                if (incomingSkills != null) {
                    for (i in 0 until incomingSkills.length()) {
                        val sk = incomingSkills.optJSONObject(i) ?: continue
                        val skEventId = sk.optString("eventId", "").trim()
                            .ifBlank { "pc_skill_${sk.optString("skillId", "")}" }
                        val skillId = sk.optString("skillId", "").trim()
                        val trigger = sk.optString("triggerPhrase", "").trim()
                        val normKey = sk.optString("normalizedKey", "").trim()
                        val stepsJson = sk.optString("stepsJson", "").trim()
                        if (skillId.isBlank() || trigger.isBlank() || normKey.isBlank() || stepsJson.isBlank()) continue
                        if (db.recordIdempotentPcSyncEvent(skEventId, "pc_skill", normKey, nowMs)) {
                            db.upsertPcLearnedSkill(
                                PcLearnedSkillRecord(
                                    skillId = skillId,
                                    triggerPhrase = trigger,
                                    normalizedKey = normKey,
                                    stepsJson = stepsJson,
                                    capabilityIdsCsv = sk.optString("capabilityIdsCsv", ""),
                                    successCount = sk.optInt("successCount", 1).coerceAtLeast(1),
                                    failureCount = sk.optInt("failureCount", 0).coerceAtLeast(0),
                                    lastUsedAtMs = sk.optLong("lastUsedAtMs", nowMs),
                                    createdAtMs = sk.optLong("createdAtMs", nowMs)
                                )
                            )
                            newlyApplied++
                        } else {
                            skippedDuplicates++
                        }
                    }
                }

                // Apply inbound oneSoulSync snapshot and any queued PC outboundPackets via OneSoulHandoffRuntime
                val oneSoulRuntime = runCatching {
                    com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appCtx)
                }.getOrNull()
                respObj.optJSONObject("oneSoulSync")?.let { syncSnap ->
                    if (oneSoulRuntime != null) {
                        val env = JSONObject(syncSnap.toString()).put("type", "one_soul_sync")
                        if (!env.has("origin_device")) env.put("origin_device", "pc")
                        runCatching { oneSoulRuntime.handleInboundEnvelope(env) }
                    }
                }
                val outboundPackets = respObj.optJSONArray("outboundPackets")
                if (outboundPackets != null && oneSoulRuntime != null) {
                    for (i in 0 until outboundPackets.length()) {
                        val pkt = outboundPackets.optJSONObject(i) ?: continue
                        runCatching { oneSoulRuntime.handleInboundEnvelope(pkt) }
                    }
                }

                // Apply refreshed PC health telemetry snapshot
                val health = respObj.optJSONObject("telemetry")
                if (health != null) {
                    tunnel.updateHealthTelemetry(
                        PcHealthTelemetry(
                            cpuPercent = health.optDouble("cpuPercent", 0.0).toFloat(),
                            ramPercent = health.optDouble("ramPercent", 0.0).toFloat(),
                            batteryPercent = health.optInt("batteryPercent", -1),
                            charging = health.optBoolean("charging", false),
                            activeWindowTitle = health.optString("activeWindowTitle", ""),
                            osLabel = health.optString("osLabel", "Windows"),
                            idleSeconds = health.optDouble("idleSeconds", 0.0).toFloat(),
                            audioBusy = health.optBoolean("audioBusy", false) || health.optBoolean("pc_audio_busy", false),
                            updatedAtMs = nowMs
                        )
                    )
                }

                val updatedSkillsCount = runCatching { db.getAllPcLearnedSkills().size }.getOrDefault(skills.size)
                tunnel.updateSyncTelemetry(
                    lastSyncMs = nowMs,
                    syncedSkillsCount = updatedSkillsCount,
                    pendingQueueCount = offlineQueue.size
                )
                return PcDeltaSyncResult(
                    ok = true,
                    eventId = syncEventId,
                    newlyAppliedEvents = newlyApplied,
                    skippedDuplicateEvents = skippedDuplicates,
                    syncedSkillsCount = updatedSkillsCount,
                    flushedQueueCount = flushed,
                    timestampMs = nowMs
                )
            }
        }

        tunnel.updateSyncTelemetry(
            lastSyncMs = tunnel.snapshot.value.lastSyncMs,
            syncedSkillsCount = skills.size,
            pendingQueueCount = offlineQueue.size
        )
        return PcDeltaSyncResult(
            ok = false,
            eventId = syncEventId,
            newlyAppliedEvents = 0,
            skippedDuplicateEvents = 0,
            syncedSkillsCount = skills.size,
            flushedQueueCount = 0,
            timestampMs = nowMs
        )
    }

    fun clearQueueForTesting() {
        offlineQueue.clear()
    }
}
