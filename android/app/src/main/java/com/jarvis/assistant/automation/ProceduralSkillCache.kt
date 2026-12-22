package com.jarvis.assistant.automation

import androidx.annotation.Keep
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale

@Keep
data class CachedAndroidSkill(
    val key: String,
    val appPackage: String,
    val steps: List<PlannedAgentAction>,
    var hitCount: Int = 0
)

/**
 * Bounded LRU (max 30 entries) persistent procedural skill cache for verified Android workflows.
 * - Backward-compatible: `persistenceFile` is optional (in-memory only if null).
 * - Parameterizes/normalizes goal phrasing so similar requests reuse verified step skeletons.
 * - Auto-invalidated on verification miss. Never stores passwords/OTPs/typed secrets.
 */
class ProceduralSkillCache(
    private val maxEntries: Int = MAX_ENTRIES,
    private val persistenceFile: File? = null
) {
    private val lock = Any()
    private val entries = object : LinkedHashMap<String, CachedAndroidSkill>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedAndroidSkill>?): Boolean {
            return size > maxEntries
        }
    }

    init {
        loadFromDisk()
    }

    private fun normalizeGoalPattern(goal: String): String {
        return goal.trim()
            .lowercase(Locale.ROOT)
            .replace(Regex("[\"'][^\"']*[\"']"), "<arg>")
            .replace(Regex("\\b\\d{6,}\\b"), "<num>")
            .replace(Regex("\\s+"), " ")
    }

    private fun keyFor(goal: String, appHint: String): String {
        val norm = "${appHint.trim().lowercase(Locale.ROOT)}::${normalizeGoalPattern(goal)}"
        return try {
            MessageDigest.getInstance("SHA-256")
                .digest(norm.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .take(16)
        } catch (_: Exception) {
            norm.hashCode().toString(16)
        }
    }

    fun putVerified(goal: String, appHint: String, steps: List<PlannedAgentAction>) {
        if (goal.isBlank() || steps.isEmpty()) return
        // Scrub typed text / sensitive payloads before caching or persisting
        val scrubbed = steps.map { st ->
            if (st.action == "clear_and_type") st.copy(text = "") else st
        }
        val key = keyFor(goal, appHint)
        synchronized(lock) {
            entries[key] = CachedAndroidSkill(key, appHint.trim().lowercase(Locale.ROOT), scrubbed)
            saveToDiskLocked()
        }
    }

    fun lookup(goal: String, appHint: String): List<PlannedAgentAction>? {
        val key = keyFor(goal, appHint)
        return synchronized(lock) {
            val found = entries[key] ?: return null
            found.hitCount++
            found.steps
        }
    }

    fun invalidate(goal: String, appHint: String): Boolean {
        val key = keyFor(goal, appHint)
        return synchronized(lock) {
            val removed = entries.remove(key) != null
            if (removed) saveToDiskLocked()
            removed
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }

    private fun loadFromDisk() {
        val f = persistenceFile ?: return
        if (!f.exists()) return
        synchronized(lock) {
            runCatching {
                val arr = JSONArray(f.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val key = obj.optString("key", "").trim()
                    if (key.isEmpty()) continue
                    val pkg = obj.optString("appPackage", "")
                    val hits = obj.optInt("hitCount", 0)
                    val stepsArr = obj.optJSONArray("steps") ?: continue
                    val steps = mutableListOf<PlannedAgentAction>()
                    for (j in 0 until stepsArr.length()) {
                        val s = stepsArr.optJSONObject(j) ?: continue
                        val action = s.optString("action", "").trim()
                        if (action.isEmpty()) continue
                        steps.add(
                            PlannedAgentAction(
                                action = action,
                                targetId = s.optInt("targetId", 0),
                                targetText = s.optString("targetText", ""),
                                direction = s.optString("direction", "down"),
                                xPct = s.optDouble("xPct", 50.0).toFloat(),
                                yPct = s.optDouble("yPct", 50.0).toFloat(),
                                text = if (action == "clear_and_type") "" else s.optString("text", ""),
                                zoomIn = s.optBoolean("zoomIn", true),
                                rationale = s.optString("rationale", "")
                            )
                        )
                    }
                    if (steps.isNotEmpty()) {
                        entries[key] = CachedAndroidSkill(key, pkg, steps, hits)
                    }
                }
            }
        }
    }

    private fun saveToDiskLocked() {
        val f = persistenceFile ?: return
        runCatching {
            val arr = JSONArray()
            for (skill in entries.values) {
                val stepsArr = JSONArray()
                for (st in skill.steps) {
                    stepsArr.put(
                        JSONObject()
                            .put("action", st.action)
                            .put("targetId", st.targetId)
                            .put("targetText", st.targetText)
                            .put("direction", st.direction)
                            .put("xPct", st.xPct.toDouble())
                            .put("yPct", st.yPct.toDouble())
                            .put("text", if (st.action == "clear_and_type") "" else st.text)
                            .put("zoomIn", st.zoomIn)
                            .put("rationale", st.rationale)
                    )
                }
                arr.put(
                    JSONObject()
                        .put("key", skill.key)
                        .put("appPackage", skill.appPackage)
                        .put("hitCount", skill.hitCount)
                        .put("steps", stepsArr)
                )
            }
            f.parentFile?.mkdirs()
            f.writeText(arr.toString(), Charsets.UTF_8)
        }
    }

    companion object {
        const val MAX_ENTRIES = 30
    }
}
