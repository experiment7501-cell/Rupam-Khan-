package com.jarvis.assistant.automation

import androidx.annotation.Keep
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@Keep
data class LivePivotSnapshot(
    val abortedEpoch: Long = 0L,
    val nextEpoch: Long = 0L,
    val reason: String = "",
    val partialCompletedSteps: List<String> = emptyList(),
    val lastVerifiedState: String = ""
) {
    /**
     * Compact <= 60 token one-shot context note injected into the very next Gemini turn
     * so JARVIS resumes from the interrupted screen without restarting from zero.
     */
    fun toCompactOneShotNote(): String {
        val stepsText = partialCompletedSteps.takeLast(4).joinToString(", ").take(90)
        val stateText = lastVerifiedState.trim().replace("\n", " ").take(90)
        val parts = buildList {
            if (stepsText.isNotEmpty()) add("Done: $stepsText")
            if (stateText.isNotEmpty()) add("Screen: $stateText")
            if (reason.isNotBlank()) add("Stopped: ${reason.take(40)}")
        }
        return if (parts.isEmpty()) {
            ""
        } else {
            "[LIVE_PIVOT_CONTEXT] ${parts.joinToString(" | ")}"
        }
    }
}

/**
 * Process-wide monotonic `task_epoch` coordinator enabling race-free `<150ms` mid-task
 * interrupts across Android automation, Transparent HUD overlays, and `pc_daemon`.
 *
 * Guarantees:
 * - Stale queued steps fail `isCurrent(epoch)` in `<1ms`.
 * - Interrupts preserve partial verified state as a strict **one-shot** (`<= 60` token)
 *   transient context note that auto-clears immediately after 1 turn.
 */
object TaskEpochCoordinator {

    private val epochCounter = AtomicLong(0L)
    private val lock = Any()
    private val partialSteps = mutableListOf<String>()
    @Volatile
    private var lastVerifiedState: String = ""
    @Volatile
    private var activeGoalEpoch: Long = 0L

    private val pendingOneShotPivot = AtomicReference<LivePivotSnapshot?>(null)
    private val abortListeners = CopyOnWriteArrayList<(newEpoch: Long, reason: String) -> Unit>()

    @JvmStatic
    fun currentEpoch(): Long = epochCounter.get()

    @JvmStatic
    fun isCurrent(epoch: Long): Boolean {
        if (epoch <= 0L) return true
        return epoch == epochCounter.get()
    }

    @JvmStatic
    fun beginNewEpoch(): Long {
        val next = epochCounter.incrementAndGet()
        synchronized(lock) {
            activeGoalEpoch = next
            partialSteps.clear()
            lastVerifiedState = ""
        }
        return next
    }

    @JvmStatic
    fun recordVerifiedStep(epoch: Long, stepSummary: String, screenState: String = "") {
        if (!isCurrent(epoch)) return
        synchronized(lock) {
            val cleanStep = stepSummary.trim().take(36)
            if (cleanStep.isNotEmpty()) {
                partialSteps.add(cleanStep)
                if (partialSteps.size > 8) {
                    partialSteps.removeAt(0)
                }
            }
            val cleanScreen = screenState.trim().take(120)
            if (cleanScreen.isNotEmpty()) {
                lastVerifiedState = cleanScreen
            }
        }
    }

    @JvmStatic
    fun hasActiveGoal(): Boolean = synchronized(lock) {
        activeGoalEpoch > 0L || partialSteps.isNotEmpty() || lastVerifiedState.isNotEmpty()
    }

    @JvmStatic
    fun abortAndPivot(
        reason: String = "USER_INTERRUPT",
        extraPartialSteps: List<String> = emptyList(),
        extraScreenState: String = ""
    ): LivePivotSnapshot {
        val prevEpoch = epochCounter.get()
        val nextEpoch = epochCounter.incrementAndGet()
        val snap = synchronized(lock) {
            val steps = (partialSteps + extraPartialSteps)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .takeLast(6)
            val state = extraScreenState.trim().ifBlank { lastVerifiedState }.take(120)
            val hadActive = activeGoalEpoch > 0L || steps.isNotEmpty() || state.isNotEmpty()
            activeGoalEpoch = 0L
            partialSteps.clear()
            lastVerifiedState = ""
            LivePivotSnapshot(
                abortedEpoch = prevEpoch,
                nextEpoch = nextEpoch,
                reason = reason.trim().take(60),
                partialCompletedSteps = steps,
                lastVerifiedState = state
            ).also { created ->
                val hasProgress = steps.isNotEmpty() || state.isNotEmpty()
                val isEmptyPhantomBargeIn = reason.equals("barge_in", ignoreCase = true) && !hasProgress
                if (hadActive && !isEmptyPhantomBargeIn && created.toCompactOneShotNote().isNotEmpty()) {
                    pendingOneShotPivot.set(created)
                }
            }
        }
        for (listener in abortListeners) {
            runCatching { listener(nextEpoch, reason) }
        }
        return snap
    }

    @JvmStatic
    fun completeEpoch(epoch: Long) {
        synchronized(lock) {
            if (activeGoalEpoch == epoch) {
                activeGoalEpoch = 0L
                partialSteps.clear()
                lastVerifiedState = ""
            }
        }
    }

    /**
     * Atomically retrieves AND clears the transient `<= 60` token live-pivot note (strictly 1 turn).
     */
    @JvmStatic
    fun consumeOneShotPivotContextNote(): String? {
        val snap = pendingOneShotPivot.getAndSet(null) ?: return null
        return snap.toCompactOneShotNote().takeIf { it.isNotBlank() }
    }

    @JvmStatic
    fun peekPendingPivotNote(): String? {
        return pendingOneShotPivot.get()?.toCompactOneShotNote()?.takeIf { it.isNotBlank() }
    }

    @JvmStatic
    fun addAbortListener(listener: (newEpoch: Long, reason: String) -> Unit) {
        abortListeners.addIfAbsent(listener)
    }

    @JvmStatic
    fun removeAbortListener(listener: (newEpoch: Long, reason: String) -> Unit) {
        abortListeners.remove(listener)
    }

    @JvmStatic
    fun resetForTesting() {
        synchronized(lock) {
            epochCounter.set(0L)
            activeGoalEpoch = 0L
            partialSteps.clear()
            lastVerifiedState = ""
        }
        pendingOneShotPivot.set(null)
        abortListeners.clear()
    }
}
