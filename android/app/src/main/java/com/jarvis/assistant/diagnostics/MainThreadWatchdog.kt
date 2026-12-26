package com.jarvis.assistant.diagnostics

import android.content.Context
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Silent UI freeze detector with zero idle battery drain and zero cold-start false positives.
 *
 * Active ONLY while the app is foreground OR an active live voice / agent session is running,
 * and pauses immediately when idle, backgrounded, or screen-off.
 */
object MainThreadWatchdog {

    const val COLD_START_GRACE_MS: Long = 5_000L
    const val PING_INTERVAL_MS: Long = 2_500L
    const val STALL_THRESHOLD_MS: Long = 4_000L
    const val DEBOUNCE_MS: Long = 15_000L
    const val MAX_STACK_FRAMES: Int = 12

    private val lock = Any()
    private val processStartElapsedMs = AtomicLong(0L)
    private val lastPingSentMs = AtomicLong(0L)
    private val lastStallReportMs = AtomicLong(0L)
    private val pingPending = AtomicBoolean(false)

    @Volatile
    private var appForeground = false

    @Volatile
    private var sessionActive = false

    @Volatile
    private var screenInteractive = true

    @Volatile
    private var mainHandler: Handler? = null

    private var scheduler: ScheduledExecutorService? = null
    private var tickFuture: ScheduledFuture<*>? = null

    @JvmStatic
    fun ensureStarted(context: Context) {
        if (processStartElapsedMs.get() == 0L) {
            processStartElapsedMs.compareAndSet(0L, safeElapsedRealtime())
        }
        if (mainHandler == null) {
            try {
                mainHandler = Handler(Looper.getMainLooper())
            } catch (_: Throwable) {
            }
        }
        reconcileRunningState()
    }

    @JvmStatic
    fun setAppForeground(foreground: Boolean) {
        appForeground = foreground
        reconcileRunningState()
    }

    @JvmStatic
    fun setSessionActive(active: Boolean) {
        sessionActive = active
        reconcileRunningState()
    }

    @JvmStatic
    fun setScreenInteractive(interactive: Boolean) {
        screenInteractive = interactive
        reconcileRunningState()
    }

    private fun shouldRun(): Boolean = screenInteractive && (appForeground || sessionActive)

    private fun reconcileRunningState() {
        synchronized(lock) {
            if (shouldRun()) {
                if (tickFuture != null && tickFuture?.isCancelled == false) return
                val exec = scheduler ?: Executors.newSingleThreadScheduledExecutor { runnable ->
                    Thread(runnable, "JovinMainWatchdog").apply {
                        isDaemon = true
                        priority = Thread.MIN_PRIORITY
                    }
                }.also { scheduler = it }
                pingPending.set(false)
                tickFuture = exec.scheduleWithFixedDelay(
                    { tick() },
                    PING_INTERVAL_MS,
                    PING_INTERVAL_MS,
                    TimeUnit.MILLISECONDS
                )
            } else {
                tickFuture?.cancel(false)
                tickFuture = null
                pingPending.set(false)
            }
        }
    }

    private fun tick() {
        if (!shouldRun()) {
            reconcileRunningState()
            return
        }
        val now = safeElapsedRealtime()
        val start = processStartElapsedMs.get()
        if (start > 0L && (now - start) < COLD_START_GRACE_MS) {
            return
        }
        val debuggerAttached = try {
            Debug.isDebuggerConnected()
        } catch (_: Throwable) {
            false
        }
        if (debuggerAttached) {
            pingPending.set(false)
            return
        }
        val handler = mainHandler ?: return
        if (pingPending.get()) {
            val stalledForMs = now - lastPingSentMs.get()
            val lastReport = lastStallReportMs.get()
            if (stalledForMs >= STALL_THRESHOLD_MS && (lastReport == 0L || (now - lastReport) >= DEBOUNCE_MS)) {
                lastStallReportMs.set(now)
                val traceSummary = captureMainThreadStackSummary()
                JovinFlightRecorder.record(
                    domain = FlightDomain.UI_FREEZE,
                    severity = FlightSeverity.ANOMALY,
                    event = "MAIN_THREAD_STALL",
                    message = "Main thread unresponsive for ${stalledForMs}ms. Top frames: $traceSummary",
                    latencyMs = stalledForMs
                )
            }
            return
        }
        pingPending.set(true)
        lastPingSentMs.set(now)
        val posted = try {
            handler.post {
                pingPending.set(false)
            }
        } catch (_: Throwable) {
            pingPending.set(false)
            false
        }
        if (!posted) {
            pingPending.set(false)
        }
    }

    private fun captureMainThreadStackSummary(): String {
        return try {
            val frames = Looper.getMainLooper().thread.stackTrace
            val top = frames.take(MAX_STACK_FRAMES).joinToString(" | ") {
                "${it.className}.${it.methodName}:${it.lineNumber}"
            }
            LogRedactor.redact(top)
        } catch (_: Throwable) {
            "unavailable"
        }
    }

    private fun safeElapsedRealtime(): Long = try {
        SystemClock.elapsedRealtime()
    } catch (_: Throwable) {
        System.currentTimeMillis()
    }
}
