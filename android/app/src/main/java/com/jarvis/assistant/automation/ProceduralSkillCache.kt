package com.jarvis.assistant.automation

import androidx.annotation.Keep
import java.security.MessageDigest

@Keep
data class CachedAndroidSkill(
    val key: String,
    val appPackage: String,
    val steps: List<PlannedAgentAction>,
    var hitCount: Int = 0
)

/**
 * Bounded LRU (max 30 entries) procedural skill cache for verified Android autonomous workflows.
 * Auto-invalidated on verification miss. Never stores passwords/OTPs/typed secrets.
 */
class ProceduralSkillCache(
    private val maxEntries: Int = MAX_ENTRIES
) {
    private val lock = Any()
    private val entries = object : LinkedHashMap<String, CachedAndroidSkill>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedAndroidSkill>?): Boolean {
            return size > maxEntries
        }
    }

    private fun keyFor(goal: String, appHint: String): String {
        val norm = "${appHint.trim().lowercase()}::${goal.trim().lowercase().replace(Regex("\\s+"), " ")}"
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
        // Scrub typed text / sensitive payloads before caching
        val scrubbed = steps.map { st ->
            if (st.action == "clear_and_type") st.copy(text = "") else st
        }
        val key = keyFor(goal, appHint)
        synchronized(lock) {
            entries[key] = CachedAndroidSkill(key, appHint.trim().lowercase(), scrubbed)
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
        return synchronized(lock) { entries.remove(key) != null }
    }

    fun size(): Int = synchronized(lock) { entries.size }

    companion object {
        const val MAX_ENTRIES = 30
    }
}
