package com.jarvis.assistant.macro

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Atomic Execution Lock guarding UI-focus-stealing Accessibility automation during Macro Agent runs.
 *
 * Guarantees:
 * - While `isMacroExecutionActive` is `true`, `JarvisNotificationListenerService.tryAccessibilityReplyFallback`
 *   defers its Accessibility-based reply fallback into a bounded queue instead of hijacking foreground focus.
 * - Silent Notification `RemoteInput` direct-replies (`sendDirectRemoteReply`) are NEVER blocked by this lock.
 * - As soon as all macro lock tokens release (on completion, pause, confirmation wait, or kill-switch cancel),
 *   registered release listeners are notified to drain any pending deferred Accessibility replies cleanly.
 */
object MacroExecutionLock {

    private val lockGuard = Any()
    private val activeTokens = LinkedHashMap<String, String>()
    private val releaseListeners = CopyOnWriteArrayList<() -> Unit>()

    private val _isMacroExecutionActive = MutableStateFlow(false)
    @JvmStatic
    val isMacroExecutionActive: StateFlow<Boolean> = _isMacroExecutionActive.asStateFlow()

    @JvmStatic
    fun isActiveNow(): Boolean = _isMacroExecutionActive.value

    /**
     * Acquires an atomic lock token for active Accessibility macro execution.
     */
    fun acquire(ownerTag: String = "macro"): String {
        val token = "${ownerTag}_${UUID.randomUUID().toString().take(8)}"
        synchronized(lockGuard) {
            activeTokens[token] = ownerTag
            _isMacroExecutionActive.value = true
        }
        return token
    }

    /**
     * Releases a previously acquired lock token. Fires release listeners once no tokens remain.
     */
    fun release(token: String) {
        if (token.isBlank()) return
        val transitionedToIdle = synchronized(lockGuard) {
            val wasActive = activeTokens.isNotEmpty()
            activeTokens.remove(token)
            val nowIdle = activeTokens.isEmpty()
            _isMacroExecutionActive.value = !nowIdle
            wasActive && nowIdle
        }
        if (transitionedToIdle) {
            notifyReleasedListeners()
        }
    }

    /**
     * Forcefully releases every active lock token (used by instant kill-switch and unit tests).
     */
    fun forceReleaseAll() {
        val transitionedToIdle = synchronized(lockGuard) {
            val wasActive = activeTokens.isNotEmpty()
            activeTokens.clear()
            _isMacroExecutionActive.value = false
            wasActive
        }
        if (transitionedToIdle) {
            notifyReleasedListeners()
        }
    }

    /**
     * Executes `block` while holding an atomic macro execution lock token and always releases in `finally`.
     */
    suspend inline fun <T> withMacroLock(ownerTag: String = "macro", crossinline block: suspend () -> T): T {
        val token = acquire(ownerTag)
        return try {
            block()
        } finally {
            release(token)
        }
    }

    fun registerOnReleasedListener(listener: () -> Unit) {
        if (!releaseListeners.contains(listener)) {
            releaseListeners.add(listener)
        }
    }

    fun unregisterOnReleasedListener(listener: () -> Unit) {
        releaseListeners.remove(listener)
    }

    private fun notifyReleasedListeners() {
        for (listener in releaseListeners) {
            runCatching { listener.invoke() }
        }
    }

    /**
     * Clean test reset helper.
     */
    fun resetForTesting() {
        synchronized(lockGuard) {
            activeTokens.clear()
            _isMacroExecutionActive.value = false
        }
        releaseListeners.clear()
    }
}
