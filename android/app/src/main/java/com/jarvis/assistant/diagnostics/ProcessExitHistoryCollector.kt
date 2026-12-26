package com.jarvis.assistant.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class ProcessExitRecord(
    val pid: Int,
    val timestampMs: Long,
    val reasonCode: Int,
    val reasonLabel: String,
    val isAbnormal: Boolean,
    val pssKb: Long,
    val rssKb: Long,
    val description: String,
    val tracePreview: String = ""
)

data class ExitClassification(
    val reasonLabel: String,
    val isAbnormal: Boolean
)

/**
 * Android 11–17.2 Historical Process Exit Forensics collector.
 * Catches deaths that `UncaughtExceptionHandler` can never see: ANR, native crashes,
 * LMK kills, Freezer kills, and Android 17 MemoryLimiter / Anomaly kills.
 *
 * Uses compile-SDK- and Lint-safe integer constants (zero [NewApi]/[InlinedApi] warnings).
 */
object ProcessExitHistoryCollector {

    // Standard ApplicationExitInfo reason integer constants (safe on ANY compileSdk).
    const val REASON_EXIT_SELF = 1
    const val REASON_SIGNALED = 2
    const val REASON_LOW_MEMORY = 3
    const val REASON_CRASH = 4
    const val REASON_CRASH_NATIVE = 5
    const val REASON_ANR = 6
    const val REASON_INITIALIZATION_FAILURE = 7
    const val REASON_PERMISSION_CHANGE = 8
    const val REASON_EXCESSIVE_RESOURCE_USAGE = 9
    const val REASON_USER_REQUESTED = 10
    const val REASON_USER_STOPPED = 11
    const val REASON_DEPENDENCY_DIED = 12
    const val REASON_OTHER = 13
    private const val REASON_FREEZER_API33 = 14
    private const val REASON_MEMORY_LIMITER_API37_2 = 17
    private const val REASON_ANOMALY_API37_2 = 18

    private const val MAX_TRACE_PREVIEW_BYTES = 4096

    private val seenExitKeys = ConcurrentHashMap.newKeySet<String>()
    private val collectorExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "JovinProcessExitCollector").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    /**
     * Pure deterministic exit reason classifier safe across Android 11–17.2 and JVM tests.
     */
    @JvmStatic
    fun classifyExitReason(reasonCode: Int, description: String?): ExitClassification {
        val desc = description.orEmpty()
        if (reasonCode == REASON_OTHER && desc.contains("MemoryLimiter", ignoreCase = true)) {
            return ExitClassification("MEMORY_LIMITER", isAbnormal = true)
        }
        return when (reasonCode) {
            REASON_ANR -> ExitClassification("ANR", isAbnormal = true)
            REASON_CRASH_NATIVE -> ExitClassification("CRASH_NATIVE", isAbnormal = true)
            REASON_CRASH -> ExitClassification("CRASH", isAbnormal = true)
            REASON_LOW_MEMORY -> ExitClassification("LOW_MEMORY", isAbnormal = true)
            REASON_EXCESSIVE_RESOURCE_USAGE -> ExitClassification("EXCESSIVE_RESOURCE_USAGE", isAbnormal = true)
            REASON_INITIALIZATION_FAILURE -> ExitClassification("INIT_FAILURE", isAbnormal = true)
            REASON_SIGNALED -> ExitClassification("SIGNALED", isAbnormal = true)
            REASON_FREEZER_API33 -> ExitClassification("FREEZER", isAbnormal = true)
            REASON_MEMORY_LIMITER_API37_2 -> ExitClassification("MEMORY_LIMITER", isAbnormal = true)
            REASON_ANOMALY_API37_2 -> ExitClassification("ANOMALY_KILL", isAbnormal = true)
            REASON_EXIT_SELF -> ExitClassification("EXIT_SELF", isAbnormal = false)
            REASON_PERMISSION_CHANGE -> ExitClassification("PERMISSION_CHANGE", isAbnormal = false)
            REASON_USER_REQUESTED -> ExitClassification("USER_REQUESTED", isAbnormal = false)
            REASON_USER_STOPPED -> ExitClassification("USER_STOPPED", isAbnormal = false)
            REASON_DEPENDENCY_DIED -> ExitClassification("DEPENDENCY_DIED", isAbnormal = false)
            else -> ExitClassification("OTHER($reasonCode)", isAbnormal = false)
        }
    }

    /** Deduplication helper returning true the first time a `(pid, timestampMs)` exit is seen. */
    @JvmStatic
    fun markExitSeen(pid: Int, timestampMs: Long): Boolean {
        return seenExitKeys.add("$pid:$timestampMs")
    }

    @JvmStatic
    fun collectOnceAsync(context: Context) {
        val appCtx = try {
            context.applicationContext ?: context
        } catch (_: Throwable) {
            context
        }
        try {
            collectorExecutor.execute {
                collectNow(appCtx)
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun collectNow(context: Context): List<ProcessExitRecord> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return emptyList()
        }
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return emptyList()
            val infos: List<ApplicationExitInfo> = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            val added = ArrayList<ProcessExitRecord>(infos.size)
            for (info in infos) {
                if (!markExitSeen(info.pid, info.timestamp)) continue
                val rawDesc = info.description.orEmpty()
                val classification = classifyExitReason(info.reason, rawDesc)
                val tracePreview = if (info.reason == ApplicationExitInfo.REASON_ANR) {
                    try {
                        val stream = info.traceInputStream
                        if (stream != null) {
                            stream.use { input ->
                                val out = ByteArrayOutputStream(MAX_TRACE_PREVIEW_BYTES)
                                val buf = ByteArray(1024)
                                var remaining = MAX_TRACE_PREVIEW_BYTES
                                while (remaining > 0) {
                                    val read = input.read(buf, 0, minOf(buf.size, remaining))
                                    if (read <= 0) break
                                    out.write(buf, 0, read)
                                    remaining -= read
                                }
                                LogRedactor.redact(String(out.toByteArray(), StandardCharsets.UTF_8))
                            }
                        } else {
                            ""
                        }
                    } catch (_: Throwable) {
                        ""
                    }
                } else {
                    ""
                }
                val record = ProcessExitRecord(
                    pid = info.pid,
                    timestampMs = info.timestamp,
                    reasonCode = info.reason,
                    reasonLabel = classification.reasonLabel,
                    isAbnormal = classification.isAbnormal,
                    pssKb = info.pss,
                    rssKb = info.rss,
                    description = LogRedactor.redact(rawDesc).take(300),
                    tracePreview = tracePreview
                )
                added.add(record)
                JovinFlightRecorder.recordProcessExit(record)
                if (record.isAbnormal) {
                    val domain = if (record.reasonLabel == "CRASH" ||
                        record.reasonLabel == "CRASH_NATIVE" ||
                        record.reasonLabel == "ANR"
                    ) {
                        FlightDomain.CRASH
                    } else {
                        FlightDomain.SYSTEM_HEALTH
                    }
                    val meta = LinkedHashMap<String, String>(4).apply {
                        put("pid", record.pid.toString())
                        put("reason_code", record.reasonCode.toString())
                        put("pss_kb", record.pssKb.toString())
                        put("rss_kb", record.rssKb.toString())
                        if (record.tracePreview.isNotBlank()) {
                            put("has_trace", "true")
                        }
                    }
                    JovinFlightRecorder.record(
                        domain = domain,
                        severity = FlightSeverity.ANOMALY,
                        event = "PROCESS_EXIT_${record.reasonLabel}",
                        message = "Prev exit ${record.reasonLabel} at ${JovinFlightRecorder.formatTimestampUtc(record.timestampMs)} (pss=${record.pssKb}KB, rss=${record.rssKb}KB): ${record.description.ifBlank { "no description" }}",
                        meta = meta
                    )
                }
            }
            added
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun resetSeenForTesting() {
        seenExitKeys.clear()
    }
}
