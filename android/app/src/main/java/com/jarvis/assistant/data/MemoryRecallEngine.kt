package com.jarvis.assistant.data

/**
 * Pure-Kotlin, JVM-testable Top-K Smart Memory Recall Engine matching `/src/lib/memoryBank.ts`.
 *
 * Ranks memories using:
 * - Normalized token overlap against the current user utterance/prompt (Latin + Devanagari + Bengali)
 * - Importance weighting (`1..5`)
 * - Core profile/corrections anchoring so vital identity facts are never dropped
 * - Recency tie-breaker (`updatedAtMs`)
 */
object MemoryRecallEngine {

    private val STOP_WORDS = setOf(
        "the", "and", "for", "with", "that", "this", "from", "have", "what", "when", "where",
        "your", "about", "please", "jarvis", "mein", "mera", "meri", "mere", "hai", "hain",
        "karo", "kya", "aap", "tum", "amar", "ami", "tumi", "kor", "koro"
    )

    fun tokenize(text: String): Set<String> {
        return text.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9\\s\\u0900-\\u097F\\u0980-\\u09FF]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .toSet()
    }

    fun recallTopK(
        allMemories: List<MemoryItem>,
        query: String = "",
        maxResults: Int = 18
    ): List<MemoryItem> {
        if (allMemories.isEmpty()) return emptyList()
        val limit = maxResults.coerceAtLeast(1)
        if (allMemories.size <= limit && query.isBlank()) {
            return allMemories.sortedWith(
                compareByDescending<MemoryItem> { it.importance }
                    .thenByDescending { it.updatedAtMs }
            )
        }

        val queryTokens = tokenize(query)
        val newestTs = allMemories.maxOfOrNull { it.updatedAtMs }?.coerceAtLeast(1L) ?: 1L

        val scored = allMemories.map { item ->
            val memTokens = tokenize(item.fact + " " + item.category.label)
            val overlapCount = if (queryTokens.isEmpty()) 0 else queryTokens.count { q ->
                memTokens.any { m -> m == q || (q.length >= 4 && (m.startsWith(q) || q.startsWith(m))) }
            }
            val overlapScore = if (queryTokens.isEmpty()) {
                0.0
            } else {
                (overlapCount.toDouble() / queryTokens.size.toDouble()) * 8.0
            }
            val importanceScore = item.importance.coerceIn(1, 5) * 1.15
            val coreBonus = when (item.category) {
                MemoryCategory.USER_PROFILE -> if (item.importance >= 4) 2.6 else 1.1
                MemoryCategory.CORRECTIONS -> if (item.importance >= 4) 2.2 else 0.9
                MemoryCategory.PREFERENCES -> 0.8
                else -> 0.3
            }
            val recencyBonus = (item.updatedAtMs.toDouble() / newestTs.toDouble()) * 0.5

            item to (overlapScore + importanceScore + coreBonus + recencyBonus)
        }

        return scored
            .sortedWith(compareByDescending<Pair<MemoryItem, Double>> { it.second }.thenByDescending { it.first.updatedAtMs })
            .take(limit)
            .map { it.first }
    }
}
