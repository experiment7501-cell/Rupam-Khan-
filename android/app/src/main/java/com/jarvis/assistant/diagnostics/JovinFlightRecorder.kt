package com.jarvis.assistant.diagnostics

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class FlightDomain {
    LIVE_WS,
    AUDIO_TTS,
    AGENT_BRAIN,
    VISION_SOM,
    MODEL_429,
    DYNAMIC_ISLAND,
    CONFIRMATION,
    SYSTEM_HEALTH,
    UI_FREEZE,
    CRASH
}

enum class FlightSeverity {
    DEBUG,
    INFO,
    WARN,
    ERROR,
    ANOMALY
}

data class FlightEvent(
    val tsMs: Long,
    val domain: FlightDomain,
    val severity: FlightSeverity,
    val event: String,
    val message: String,
    val latencyMs: Long? = null,
    val meta: Map<String, String> = emptyMap()
) {
    fun toCompactLine(): String {
        val ts = JovinFlightRecorder.formatTimestampUtc(tsMs)
        val lat = if (latencyMs != null) " (${latencyMs}ms)" else ""
        val metaSuffix = if (meta.isNotEmpty()) {
            " {" + meta.entries.joinToString(", ") { "${it.key}=${it.value}" } + "}"
        } else {
            ""
        }
        return "$ts [${severity.name}] [${domain.name}] $event: $message$lat$metaSuffix"
    }
}

/**
 * Unified app-wide bounded in-memory flight recorder with rotating crash-surviving disk persistence.
 *
 * CRITICAL INVARIANTS:
 * - Strict RAM cap: 2,500 structured events + 1,500 raw own-process logcat lines (Android 17 MemoryLimiter safe).
 * - Strict disk cap: 3 rotating files x 2 MB = 6 MB total under `filesDir/diagnostics/`.
 * - NEVER invokes `android.util.Log` (prevents infinite self-logging loops).
 */
object JovinFlightRecorder {

    const val MAX_EVENTS: Int = 2_500
    const val MAX_LOGCAT_LINES: Int = 1_500
    const val MAX_LOG_FILE_BYTES: Long = 2L * 1024L * 1024L
    const val MAX_LOG_FILES: Int = 3
    const val DIAGNOSTICS_DIR_NAME: String = "diagnostics"
    const val SESSION_LOG_FILE_NAME: String = "flight_session.log"

    private val initialized = AtomicBoolean(false)
    private val eventsLock = Any()
    private val eventsBuffer = ArrayDeque<FlightEvent>(256)
    private val logcatLock = Any()
    private val logcatBuffer = ArrayDeque<String>(256)
    private val exitsLock = Any()
    private val processExits = ArrayList<ProcessExitRecord>(8)
    private val diskLock = Any()

    private val _eventsVersion = MutableStateFlow(0L)
    val eventsVersion: StateFlow<Long> = _eventsVersion.asStateFlow()

    private val totalRecordedCount = AtomicLong(0L)

    @Volatile
    private var diagnosticsDir: File? = null

    @Volatile
    private var appContextRef: Context? = null

    @Volatile
    private var diskExecutor = newDiskExecutor()

    private val isoFormatter = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }
    }

    private fun newDiskExecutor() = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "JovinFlightDiskIO").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    @JvmStatic
    fun formatTimestampLocal(tsMs: Long): String {
        return try {
            val fmt = isoFormatter.get()
            if (fmt != null) {
                fmt.timeZone = TimeZone.getDefault()
                fmt.format(Date(tsMs))
            } else {
                tsMs.toString()
            }
        } catch (_: Throwable) {
            tsMs.toString()
        }
    }

    @JvmStatic
    fun formatTimestampUtc(tsMs: Long): String = formatTimestampLocal(tsMs)

    @JvmStatic
    fun ensureInitialized(context: Context) {
        val appCtx = try {
            context.applicationContext ?: context
        } catch (_: Throwable) {
            context
        }
        appContextRef = appCtx
        if (diagnosticsDir == null) {
            try {
                val dir = File(appCtx.filesDir, DIAGNOSTICS_DIR_NAME)
                if (!dir.exists()) {
                    dir.mkdirs()
                }
                diagnosticsDir = dir
            } catch (_: Throwable) {
                // Keep RAM recording alive even if storage is temporarily unavailable.
            }
        }
        if (initialized.compareAndSet(false, true)) {
            try {
                JovinCrashRecorder.install(appCtx)
            } catch (_: Throwable) {
            }
            try {
                ProcessExitHistoryCollector.collectOnceAsync(appCtx)
            } catch (_: Throwable) {
            }
            try {
                MainThreadWatchdog.ensureStarted(appCtx)
            } catch (_: Throwable) {
            }
            record(
                domain = FlightDomain.SYSTEM_HEALTH,
                severity = FlightSeverity.INFO,
                event = "FLIGHT_RECORDER_INIT",
                message = "In-app flight recorder initialized (pid=${runCatching { android.os.Process.myPid() }.getOrDefault(0)})"
            )
        }
    }

    @JvmStatic
    fun getDiagnosticsDir(): File? = diagnosticsDir

    @JvmStatic
    fun getAppContext(): Context? = appContextRef

    @JvmStatic
    @JvmOverloads
    fun record(
        domain: FlightDomain,
        severity: FlightSeverity,
        event: String,
        message: String,
        latencyMs: Long? = null,
        meta: Map<String, String> = emptyMap()
    ) {
        val ts = System.currentTimeMillis()
        val safeEvent = LogRedactor.redact(event).take(64)
        val safeMessage = LogRedactor.redact(message).take(600)
        val safeMeta = LogRedactor.redactMeta(meta)
        val entry = FlightEvent(
            tsMs = ts,
            domain = domain,
            severity = severity,
            event = safeEvent,
            message = safeMessage,
            latencyMs = latencyMs,
            meta = safeMeta
        )
        synchronized(eventsLock) {
            while (eventsBuffer.size >= MAX_EVENTS) {
                eventsBuffer.removeFirst()
            }
            eventsBuffer.addLast(entry)
        }
        totalRecordedCount.incrementAndGet()
        _eventsVersion.value = _eventsVersion.value + 1L
        enqueueDiskLine(entry.toCompactLine())
    }

    @JvmStatic
    fun recordLogcatLine(rawLine: String) {
        if (rawLine.isBlank()) return
        val clean = LogRedactor.redact(rawLine).take(500)
        synchronized(logcatLock) {
            while (logcatBuffer.size >= MAX_LOGCAT_LINES) {
                logcatBuffer.removeFirst()
            }
            logcatBuffer.addLast(clean)
        }
        _eventsVersion.value = _eventsVersion.value + 1L
    }

    @JvmStatic
    fun mergeLogcatSnapshot(lines: List<String>) {
        if (lines.isEmpty()) return
        synchronized(logcatLock) {
            for (raw in lines) {
                if (raw.isBlank()) continue
                val clean = LogRedactor.redact(raw).take(500)
                if (logcatBuffer.lastOrNull() == clean) continue
                while (logcatBuffer.size >= MAX_LOGCAT_LINES) {
                    logcatBuffer.removeFirst()
                }
                logcatBuffer.addLast(clean)
            }
        }
        _eventsVersion.value = _eventsVersion.value + 1L
    }

    @JvmStatic
    fun recordProcessExit(exitRecord: ProcessExitRecord) {
        synchronized(exitsLock) {
            if (processExits.any { it.pid == exitRecord.pid && it.timestampMs == exitRecord.timestampMs }) {
                return
            }
            processExits.add(exitRecord)
            if (processExits.size > 10) {
                processExits.sortByDescending { it.timestampMs }
                while (processExits.size > 10) {
                    processExits.removeAt(processExits.lastIndex)
                }
            }
        }
        _eventsVersion.value = _eventsVersion.value + 1L
    }

    @JvmStatic
    fun snapshotEvents(): List<FlightEvent> = synchronized(eventsLock) {
        eventsBuffer.toList()
    }

    @JvmStatic
    fun snapshotRecentEvents(count: Int): List<FlightEvent> = synchronized(eventsLock) {
        val safe = count.coerceAtLeast(0)
        if (safe == 0 || eventsBuffer.isEmpty()) return emptyList()
        val start = (eventsBuffer.size - safe).coerceAtLeast(0)
        eventsBuffer.subList(start, eventsBuffer.size).toList()
    }

    @JvmStatic
    fun snapshotLogcat(): List<String> = synchronized(logcatLock) {
        logcatBuffer.toList()
    }

    @JvmStatic
    fun snapshotProcessExits(): List<ProcessExitRecord> = synchronized(exitsLock) {
        processExits.sortedByDescending { it.timestampMs }
    }

    @JvmStatic
    fun totalRecordedCount(): Long = totalRecordedCount.get()

    @JvmStatic
    fun currentEventCount(): Int = synchronized(eventsLock) { eventsBuffer.size }

    @JvmStatic
    fun currentLogcatCount(): Int = synchronized(logcatLock) { logcatBuffer.size }

    private fun enqueueDiskLine(line: String) {
        val dir = diagnosticsDir ?: return
        try {
            diskExecutor.execute {
                appendLineToDiskLocked(dir, line)
            }
        } catch (_: Throwable) {
            // Drop silently on shutdown / rejected execution without crashing or calling android.util.Log.
        }
    }

    private fun appendLineToDiskLocked(dir: File, line: String) {
        synchronized(diskLock) {
            try {
                if (!dir.exists()) {
                    dir.mkdirs()
                }
                val activeFile = File(dir, SESSION_LOG_FILE_NAME)
                val lineWithNewline = line + "\n"
                val lineBytes = lineWithNewline.toByteArray(StandardCharsets.UTF_8)
                if (activeFile.exists() && activeFile.length() + lineBytes.size > MAX_LOG_FILE_BYTES) {
                    rotateFilesLocked(dir)
                }
                BufferedWriter(
                    OutputStreamWriter(FileOutputStream(activeFile, true), StandardCharsets.UTF_8)
                ).use { writer ->
                    writer.write(lineWithNewline)
                }
            } catch (_: Throwable) {
                // Never crash caller or recursively log.
            }
        }
    }

    private fun rotateFilesLocked(dir: File) {
        try {
            val oldest = File(dir, "$SESSION_LOG_FILE_NAME.${MAX_LOG_FILES - 1}")
            if (oldest.exists()) {
                oldest.delete()
            }
            for (idx in (MAX_LOG_FILES - 2) downTo 1) {
                val src = File(dir, "$SESSION_LOG_FILE_NAME.$idx")
                val dst = File(dir, "$SESSION_LOG_FILE_NAME.${idx + 1}")
                if (src.exists()) {
                    if (dst.exists()) dst.delete()
                    src.renameTo(dst)
                }
            }
            val current = File(dir, SESSION_LOG_FILE_NAME)
            val firstBackup = File(dir, "$SESSION_LOG_FILE_NAME.1")
            if (current.exists()) {
                if (firstBackup.exists()) firstBackup.delete()
                current.renameTo(firstBackup)
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    @JvmOverloads
    fun flushDiskSync(timeoutMs: Long = 1_500L): Boolean {
        val safeTimeout = timeoutMs.coerceIn(50L, 5_000L)
        return try {
            val future = diskExecutor.submit { }
            future.get(safeTimeout, TimeUnit.MILLISECONDS)
            true
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun getSessionLogFiles(): List<File> {
        val dir = diagnosticsDir ?: return emptyList()
        val files = ArrayList<File>(MAX_LOG_FILES)
        synchronized(diskLock) {
            for (idx in (MAX_LOG_FILES - 1) downTo 1) {
                val f = File(dir, "$SESSION_LOG_FILE_NAME.$idx")
                if (f.exists() && f.isFile) files.add(f)
            }
            val current = File(dir, SESSION_LOG_FILE_NAME)
            if (current.exists() && current.isFile) files.add(current)
        }
        return files
    }

    @JvmStatic
    @JvmOverloads
    fun clearSession(clearDiskCrash: Boolean = true) {
        synchronized(eventsLock) {
            eventsBuffer.clear()
        }
        synchronized(logcatLock) {
            logcatBuffer.clear()
        }
        totalRecordedCount.set(0L)
        if (clearDiskCrash) {
            val dir = diagnosticsDir
            if (dir != null) {
                JovinCrashRecorder.clearLastCrash(dir)
            }
        }
        val dir = diagnosticsDir
        if (dir != null) {
            try {
                diskExecutor.execute {
                    synchronized(diskLock) {
                        for (idx in 1 until MAX_LOG_FILES) {
                            File(dir, "$SESSION_LOG_FILE_NAME.$idx").delete()
                        }
                        File(dir, SESSION_LOG_FILE_NAME).delete()
                    }
                }
            } catch (_: Throwable) {
            }
        }
        _eventsVersion.value = _eventsVersion.value + 1L
    }

    fun setDiagnosticsDirForTesting(dir: File?) {
        flushDiskSync(500L)
        diagnosticsDir = dir
        if (dir != null && !dir.exists()) {
            dir.mkdirs()
        }
    }

    fun resetForTesting() {
        flushDiskSync(500L)
        synchronized(eventsLock) { eventsBuffer.clear() }
        synchronized(logcatLock) { logcatBuffer.clear() }
        synchronized(exitsLock) { processExits.clear() }
        totalRecordedCount.set(0L)
        initialized.set(false)
        diagnosticsDir = null
        appContextRef = null
        if (diskExecutor.isShutdown) {
            diskExecutor = newDiskExecutor()
        }
        _eventsVersion.value = 0L
    }
}
