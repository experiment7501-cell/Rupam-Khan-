package com.jarvis.assistant.pcautomation

import android.content.Context
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import java.util.Locale
import java.util.UUID

/**
 * JARVIS V5.5 — Encrypted Learned PC Skill & Action Audit Repository.
 *
 * Persists learned PC macro workflows and every PC automation audit entry into
 * `JarvisAutonomousDatabase` (SQLite v19, AES-256-GCM field encryption) and exposes a
 * live `StateFlow<PcAutomationLabSnapshot>` for the 5-Tap Hidden Developer Vault Lab.
 */
class LearnedPcSkillRepository private constructor(
    private val appContext: Context
) {
    private val db: JarvisAutonomousDatabase
        get() = JarvisAutonomousDatabase.getInstance(appContext)

    private val _labSnapshot = MutableStateFlow(buildSnapshot(System.currentTimeMillis()))
    val labSnapshot: StateFlow<PcAutomationLabSnapshot> = _labSnapshot.asStateFlow()

    fun normalizeGoalKey(goalText: String): String {
        return goalText.trim()
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s]+"), " ")
            .replace(Regex("\\s+"), "_")
            .trim('_')
            .take(140)
    }

    fun getAllSkills(limit: Int = 100): List<PcLearnedSkillRecord> =
        db.getAllPcLearnedSkills(limit)

    fun findMatchingSkill(goalText: String): PcLearnedSkillRecord? {
        val normKey = normalizeGoalKey(goalText)
        if (normKey.isBlank()) return null
        val queryTokens = normKey.split("_").filter { it.length >= 2 }.toSet()
        if (queryTokens.isEmpty()) return null

        val all = db.getAllPcLearnedSkills(100)
        // 1. Exact normalized key match
        all.firstOrNull { it.normalizedKey == normKey && it.failureCount <= it.successCount + 2 }
            ?.let { return it }

        // 2. High-overlap token Jaccard match (>= 0.65)
        var best: PcLearnedSkillRecord? = null
        var bestScore = 0.0
        for (skill in all) {
            if (skill.failureCount > skill.successCount + 2) continue
            val skillTokens = skill.normalizedKey.split("_").filter { it.length >= 2 }.toSet()
            if (skillTokens.isEmpty()) continue
            val inter = queryTokens.intersect(skillTokens).size.toDouble()
            val union = queryTokens.union(skillTokens).size.toDouble()
            val jaccard = if (union > 0.0) inter / union else 0.0
            if (jaccard >= 0.65 && jaccard > bestScore) {
                bestScore = jaccard
                best = skill
            }
        }
        return best
    }

    fun decodeStepsFromSkill(skill: PcLearnedSkillRecord): List<PcPlannedStep> {
        return runCatching {
            val arr = JSONArray(skill.stepsJson)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val capId = obj.optString("capabilityId", "")
                    val codeName = obj.optString("codeName", "")
                    val spec = PcCapabilityRegistry.findById(capId)
                        ?: PcCapabilityRegistry.findByCodeName(codeName)
                        ?: continue
                    val argsObj = obj.optJSONObject("arguments")
                    val args = linkedMapOf<String, String>()
                    if (argsObj != null) {
                        val keys = argsObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            args[k] = argsObj.optString(k, "")
                        }
                    }
                    add(
                        PcPlannedStep(
                            stepIndex = i,
                            capability = spec,
                            arguments = args,
                            rationale = obj.optString("rationale", "Replayed from learned skill")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveVerifiedSkill(
        goalText: String,
        steps: List<PcPlannedStep>,
        nowMs: Long = System.currentTimeMillis()
    ): PcLearnedSkillRecord? {
        if (goalText.isBlank() || steps.isEmpty()) return null
        // Never cache Tier-C or Tier-B destructive flows as auto-replay macros
        if (steps.any { it.capability.riskTier != PcRiskTier.TIER_A_AUTO }) return null

        val normKey = normalizeGoalKey(goalText)
        if (normKey.isBlank()) return null

        val existing = db.getAllPcLearnedSkills(100).firstOrNull { it.normalizedKey == normKey }
        val record = if (existing != null) {
            existing.copy(
                stepsJson = PcLearnedSkillRecord.encodeStepsToJson(steps),
                capabilityIdsCsv = steps.joinToString(",") { it.capability.id },
                successCount = existing.successCount + 1,
                lastUsedAtMs = nowMs
            )
        } else {
            PcLearnedSkillRecord(
                skillId = "skill_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                triggerPhrase = goalText.trim().take(240),
                normalizedKey = normKey,
                stepsJson = PcLearnedSkillRecord.encodeStepsToJson(steps),
                capabilityIdsCsv = steps.joinToString(",") { it.capability.id },
                successCount = 1,
                failureCount = 0,
                lastUsedAtMs = nowMs,
                createdAtMs = nowMs
            )
        }
        db.upsertPcLearnedSkill(record)
        refreshLabSnapshot(nowMs)
        return record
    }

    fun recordSkillFailure(skillId: String, nowMs: Long = System.currentTimeMillis()) {
        val existing = db.getAllPcLearnedSkills(100).firstOrNull { it.skillId == skillId } ?: return
        db.upsertPcLearnedSkill(
            existing.copy(
                failureCount = existing.failureCount + 1,
                lastUsedAtMs = nowMs
            )
        )
        refreshLabSnapshot(nowMs)
    }

    fun deleteSkill(skillId: String, nowMs: Long = System.currentTimeMillis()): Int {
        val deleted = db.deletePcLearnedSkill(skillId)
        refreshLabSnapshot(nowMs)
        return deleted
    }

    fun recordAudit(record: PcActionAuditRecord, nowMs: Long = System.currentTimeMillis()) {
        db.insertPcActionAudit(record)
        refreshLabSnapshot(nowMs)
    }

    fun getRecentAudits(limit: Int = 50): List<PcActionAuditRecord> =
        db.getRecentPcActionAudits(limit)

    fun clearAll(nowMs: Long = System.currentTimeMillis()): Int {
        val count = db.clearAllPcAutomationTables()
        refreshLabSnapshot(nowMs)
        return count
    }

    fun refreshLabSnapshot(nowMs: Long = System.currentTimeMillis()): PcAutomationLabSnapshot {
        val snap = buildSnapshot(nowMs)
        _labSnapshot.value = snap
        return snap
    }

    private fun buildSnapshot(nowMs: Long): PcAutomationLabSnapshot {
        val skills = runCatching { db.getAllPcLearnedSkills(100) }.getOrDefault(emptyList())
        val audits = runCatching { db.getRecentPcActionAudits(30) }.getOrDefault(emptyList())
        return PcAutomationLabSnapshot(
            killSwitchEngaged = DeviceElectionLock.isKillSwitchEngaged(),
            activeLeaseHolder = DeviceElectionLock.currentOwner(nowMs),
            pendingConfirmation = ThreeTierPcSafetyGuard.currentPendingConfirmation(nowMs),
            totalCapabilities = PcCapabilityRegistry.allCapabilities.size,
            tierACount = PcCapabilityRegistry.countByTier(PcRiskTier.TIER_A_AUTO),
            tierBCount = PcCapabilityRegistry.countByTier(PcRiskTier.TIER_B_VOICE_CONFIRM),
            tierCCount = PcCapabilityRegistry.countByTier(PcRiskTier.TIER_C_BLOCK),
            learnedSkillsCount = skills.size,
            recentAuditLogs = audits
        )
    }

    companion object {
        @Volatile
        private var INSTANCE: LearnedPcSkillRepository? = null

        fun getInstance(context: Context): LearnedPcSkillRepository {
            val appCtx = context.applicationContext
            val cur = INSTANCE
            if (cur != null && cur.appContext === appCtx) return cur
            return synchronized(this) {
                val existing = INSTANCE
                if (existing != null && existing.appContext === appCtx) {
                    existing
                } else {
                    LearnedPcSkillRepository(appCtx).also { INSTANCE = it }
                }
            }
        }

        fun resetForTesting() {
            synchronized(this) {
                INSTANCE = null
            }
        }
    }
}
