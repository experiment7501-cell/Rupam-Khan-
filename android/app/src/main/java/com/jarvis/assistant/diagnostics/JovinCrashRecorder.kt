package com.jarvis.assistant.diagnostics

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * OOM-safe synchronous chaining UncaughtExceptionHandler writing the last crash stack trace
 * and last 25 flight events to `filesDir/diagnostics/last_crash.txt` without coroutines.
 */
object JovinCrashRecorder {

    const val LAST_CRASH_FILE_NAME: String = "last_crash.txt"
    private const val RECENT_EVENTS_LIMIT: Int = 25

    private val installed = AtomicBoolean(false)
    private val handlingCrash = AtomicBoolean(false)

    @Volatile
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    @Volatile
    private var crashDir: File? = null

    @JvmStatic
    fun install(context: Context) {
        try {
            val appCtx = context.applicationContext ?: context
            val dir = File(appCtx.filesDir, JovinFlightRecorder.DIAGNOSTICS_DIR_NAME)
            if (!dir.exists()) {
                dir.mkdirs()
            }
            crashDir = dir
        } catch (_: Throwable) {
        }
        if (!installed.compareAndSet(false, true)) return
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        previousHandler = prev
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            handleUncaughtException(thread, throwable, prev)
        }
    }

    private fun handleUncaughtException(
        thread: Thread,
        throwable: Throwable,
        prev: Thread.UncaughtExceptionHandler?
    ) {
        if (!handlingCrash.compareAndSet(false, true)) {
            prev?.uncaughtException(thread, throwable)
            return
        }
        try {
            val dir = crashDir ?: JovinFlightRecorder.getDiagnosticsDir()
            if (dir != null) {
                if (throwable is OutOfMemoryError) {
                    writeLowAllocOomCrash(dir, thread.name, throwable)
                } else {
                    val recent = try {
                        JovinFlightRecorder.snapshotRecentEvents(RECENT_EVENTS_LIMIT)
                    } catch (_: Throwable) {
                        emptyList()
                    }
                    writeCrashSync(dir, thread.name, throwable, recent)
                }
            }
        } catch (_: Throwable) {
            // Never swallow or mask crash chaining.
        } finally {
            handlingCrash.set(false)
            prev?.uncaughtException(thread, throwable)
        }
    }

    private fun writeLowAllocOomCrash(dir: File, threadName: String?, error: OutOfMemoryError) {
        try {
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, LAST_CRASH_FILE_NAME)
            FileOutputStream(file, false).use { out ->
                out.write("TS_MS=".toByteArray(StandardCharsets.UTF_8))
                out.write(System.currentTimeMillis().toString().toByteArray(StandardCharsets.UTF_8))
                out.write("\nTHREAD=".toByteArray(StandardCharsets.UTF_8))
                out.write((threadName ?: "unknown").toByteArray(StandardCharsets.UTF_8))
                out.write("\nEXCEPTION=java.lang.OutOfMemoryError\nMSG=".toByteArray(StandardCharsets.UTF_8))
                val msg = error.message
                if (msg != null) {
                    out.write(LogRedactor.redact(msg).take(240).toByteArray(StandardCharsets.UTF_8))
                }
                out.write("\n".toByteArray(StandardCharsets.UTF_8))
                out.flush()
            }
        } catch (_: Throwable) {
        }
    }

    fun writeCrashSync(
        dir: File,
        threadName: String?,
        throwable: Throwable,
        recentEvents: List<FlightEvent>
    ) {
        try {
            if (!dir.exists()) dir.mkdirs()
            val sw = StringWriter(2048)
            PrintWriter(sw).use { pw -> throwable.printStackTrace(pw) }
            val redactedTrace = LogRedactor.redact(sw.toString()).take(8_192)
            val sb = StringBuilder(4096)
            sb.append("TIMESTAMP_UTC=").append(JovinFlightRecorder.formatTimestampUtc(System.currentTimeMillis())).append('\n')
            sb.append("THREAD=").append(LogRedactor.redact(threadName ?: "unknown")).append('\n')
            sb.append("TRACE:\n").append(redactedTrace).append('\n')
            if (recentEvents.isNotEmpty()) {
                sb.append("\nLAST_").append(recentEvents.size).append("_FLIGHT_EVENTS:\n")
                for (evt in recentEvents) {
                    sb.append(evt.toCompactLine()).append('\n')
                }
            }
            val file = File(dir, LAST_CRASH_FILE_NAME)
            FileOutputStream(file, false).use { out ->
                out.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
                out.flush()
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun readLastCrash(context: Context?): String? {
        val dir = try {
            if (context != null) {
                File((context.applicationContext ?: context).filesDir, JovinFlightRecorder.DIAGNOSTICS_DIR_NAME)
            } else {
                crashDir ?: JovinFlightRecorder.getDiagnosticsDir()
            }
        } catch (_: Throwable) {
            crashDir ?: JovinFlightRecorder.getDiagnosticsDir()
        }
        return readLastCrash(dir)
    }

    @JvmStatic
    fun readLastCrash(dir: File?): String? {
        if (dir == null) return null
        return try {
            val file = File(dir, LAST_CRASH_FILE_NAME)
            if (!file.exists() || !file.isFile || file.length() == 0L) return null
            val bytes = file.readBytes()
            val text = String(bytes, StandardCharsets.UTF_8)
            LogRedactor.redact(text).takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun clearLastCrash(context: Context?): Boolean {
        val dir = try {
            if (context != null) {
                File((context.applicationContext ?: context).filesDir, JovinFlightRecorder.DIAGNOSTICS_DIR_NAME)
            } else {
                crashDir ?: JovinFlightRecorder.getDiagnosticsDir()
            }
        } catch (_: Throwable) {
            crashDir ?: JovinFlightRecorder.getDiagnosticsDir()
        }
        return clearLastCrash(dir)
    }

    @JvmStatic
    fun clearLastCrash(dir: File?): Boolean {
        if (dir == null) return false
        return try {
            val file = File(dir, LAST_CRASH_FILE_NAME)
            !file.exists() || file.delete()
        } catch (_: Throwable) {
            false
        }
    }
}
