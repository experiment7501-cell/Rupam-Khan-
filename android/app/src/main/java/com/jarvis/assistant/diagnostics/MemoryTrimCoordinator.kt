package com.jarvis.assistant.diagnostics

import android.content.ComponentCallbacks2
import com.jarvis.assistant.memory.ProceduralMemoryStore
import java.util.concurrent.CopyOnWriteArraySet

data class MemoryTrimActions(
    val clearedVisionCaches: Boolean,
    val cancelledIdleDecodeJobs: Boolean,
    val evictedWarmProcMemCache: Boolean,
    val flushedDiskLogs: Boolean
)

/**
 * Android 14–17 real `ComponentCallbacks2.onTrimMemory(level)` shield.
 *
 * CRITICAL ANDROID 14–17 RULE:
 * Android 14–17 ONLY delivers `TRIM_MEMORY_UI_HIDDEN` (20) and `TRIM_MEMORY_BACKGROUND` (40).
 * Never gate cleanup on deprecated levels (`TRIM_MEMORY_RUNNING_*`, `TRIM_MEMORY_MODERATE`,
 * `TRIM_MEMORY_COMPLETE`, or `onLowMemory()`).
 */
object MemoryTrimCoordinator {

    const val LEVEL_UI_HIDDEN = ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN // 20
    const val LEVEL_BACKGROUND = ComponentCallbacks2.TRIM_MEMORY_BACKGROUND // 40

    private val uiHiddenCleanupHooks = CopyOnWriteArraySet<() -> Unit>()
    private val backgroundCleanupHooks = CopyOnWriteArraySet<() -> Unit>()

    @JvmStatic
    fun registerUiHiddenHook(hook: () -> Unit) {
        uiHiddenCleanupHooks.add(hook)
    }

    @JvmStatic
    fun unregisterUiHiddenHook(hook: () -> Unit) {
        uiHiddenCleanupHooks.remove(hook)
    }

    @JvmStatic
    fun registerBackgroundHook(hook: () -> Unit) {
        backgroundCleanupHooks.add(hook)
    }

    @JvmStatic
    fun unregisterBackgroundHook(hook: () -> Unit) {
        backgroundCleanupHooks.remove(hook)
    }

    @JvmStatic
    fun computeTrimActions(level: Int): MemoryTrimActions {
        val uiHidden = level >= LEVEL_UI_HIDDEN
        val background = level >= LEVEL_BACKGROUND
        return MemoryTrimActions(
            clearedVisionCaches = uiHidden,
            cancelledIdleDecodeJobs = uiHidden,
            evictedWarmProcMemCache = background,
            flushedDiskLogs = background
        )
    }

    @JvmStatic
    @JvmOverloads
    fun onTrimMemory(source: String, level: Int): MemoryTrimActions {
        val actions = computeTrimActions(level)
        if (actions.clearedVisionCaches || actions.cancelledIdleDecodeJobs) {
            for (hook in uiHiddenCleanupHooks) {
                runCatching { hook() }
            }
        }
        if (actions.evictedWarmProcMemCache) {
            runCatching { ProceduralMemoryStore.evictGlobalWarmCache() }
            for (hook in backgroundCleanupHooks) {
                runCatching { hook() }
            }
        }
        if (actions.flushedDiskLogs) {
            runCatching { JovinFlightRecorder.flushDiskSync(300L) }
        }
        val severity = if (level >= LEVEL_BACKGROUND) FlightSeverity.WARN else FlightSeverity.INFO
        JovinFlightRecorder.record(
            domain = FlightDomain.SYSTEM_HEALTH,
            severity = severity,
            event = "TRIM_MEMORY",
            message = "$source onTrimMemory level=$level (visionTrim=${actions.clearedVisionCaches}, procMemEvict=${actions.evictedWarmProcMemCache})",
            meta = mapOf(
                "level" to level.toString(),
                "source" to source.take(24),
                "vision_trim" to actions.clearedVisionCaches.toString(),
                "procmem_evict" to actions.evictedWarmProcMemCache.toString()
            )
        )
        return actions
    }

    @JvmStatic
    fun resetForTesting() {
        uiHiddenCleanupHooks.clear()
        backgroundCleanupHooks.clear()
    }
}
