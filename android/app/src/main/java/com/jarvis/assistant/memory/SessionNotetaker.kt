package com.jarvis.assistant.memory

/**
 * RAM-only ephemeral working scratchpad bound strictly to the active [ActiveGoalSession].
 * Holds at most [MAX_ENTRIES] (16) concise cross-app facts (e.g., item title, price, order ID)
 * extracted in one app to use in another app. Automatically wiped 100% when the session
 * completes, cancels, or times out. NEVER persisted to disk and NEVER stores secrets.
 */
object SessionNotetaker {

    const val MAX_ENTRIES = 16
    private const val MAX_KEY_LEN = 48
    private const val MAX_VALUE_LEN = 180

    private val lock = Any()
    private var activeSessionId: String = ""
    private val notes = LinkedHashMap<String, String>(MAX_ENTRIES)

    @JvmStatic
    fun beginSession(sessionId: String) {
        synchronized(lock) {
            notes.clear()
            activeSessionId = sessionId.trim()
        }
    }

    @JvmStatic
    fun currentSessionId(): String = synchronized(lock) { activeSessionId }

    @JvmStatic
    fun put(
        key: String,
        value: String,
        sourcePackage: String = "",
        isFlagSecure: Boolean = false,
        isPasswordNode: Boolean = false
    ): Boolean {
        val cleanKey = key.trim().take(MAX_KEY_LEN)
        val cleanValue = value.trim().take(MAX_VALUE_LEN)
        if (cleanKey.isEmpty() || cleanValue.isEmpty()) return false
        if (ProceduralMemoryPrivacyFirewall.isBlockedForRecording(
                packageName = sourcePackage,
                isFlagSecure = isFlagSecure,
                isPasswordNode = isPasswordNode,
                screenContextText = cleanKey,
                candidateValue = cleanValue
            )
        ) {
            return false
        }
        synchronized(lock) {
            if (!notes.containsKey(cleanKey) && notes.size >= MAX_ENTRIES) {
                val eldestKey = notes.entries.firstOrNull()?.key
                if (eldestKey != null) notes.remove(eldestKey)
            }
            notes[cleanKey] = cleanValue
        }
        return true
    }

    @JvmStatic
    fun get(key: String): String? = synchronized(lock) {
        notes[key.trim().take(MAX_KEY_LEN)]
    }

    @JvmStatic
    fun snapshot(): Map<String, String> = synchronized(lock) {
        LinkedHashMap(notes)
    }

    @JvmStatic
    fun size(): Int = synchronized(lock) { notes.size }

    @JvmStatic
    fun clear() {
        synchronized(lock) {
            notes.clear()
            activeSessionId = ""
        }
    }

    @JvmStatic
    fun resetForTesting() {
        clear()
    }
}
