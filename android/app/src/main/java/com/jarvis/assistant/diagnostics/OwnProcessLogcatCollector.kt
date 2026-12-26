package com.jarvis.assistant.diagnostics

import android.os.Process
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Deadlock-proof, zero-WiFi, zero-ADB, zero-zombie own-process logcat collector.
 *
 * CRITICAL INVARIANT: NEVER invoke `android.util.Log` from this class!
 */
object OwnProcessLogcatCollector {

    private val streamLock = Any()
    private val streamActive = AtomicBoolean(false)

    @Volatile
    private var diagnosticsVisible = false

    @Volatile
    private var sessionActive = false

    @Volatile
    private var screenInteractive = true

    @Volatile
    private var streamThread: Thread? = null

    @Volatile
    private var streamProcess: java.lang.Process? = null

    private val KEEP_TAG_KEYWORDS = listOf(
        "jarvis",
        "jovin",
        "rupamkhan",
        "androidruntime",
        "windowmanager",
        "audiotrack",
        "texttospeech",
        "okhttp",
        "accessibility",
        "geminilive",
        "nativeaudio",
        "systemoverlay",
        "dynamicisland",
        "fatal exception",
        "anr in"
    )

    private val NOISY_SPAM_TAGS = listOf(
        "choreographer",
        "insetscontroller",
        "viewrootimpl",
        "openglrenderer",
        "adrenogles",
        "hwcomposer",
        "surfacecomposerclient",
        "gralloc",
        "blastbufferqueue",
        "inputmethodmanager"
    )

    /**
     * Filters noisy framework spam while preserving app tags, crash/audio/UI/network tags,
     * and all W/ E/ F/ lines.
     */
    @JvmStatic
    fun shouldKeepLogcatLine(rawLine: String): Boolean {
        if (rawLine.isBlank()) return false
        val isWarnErrFatal = rawLine.contains(" W/") ||
            rawLine.contains(" E/") ||
            rawLine.contains(" F/") ||
            rawLine.contains(" W ") ||
            rawLine.contains(" E ") ||
            rawLine.contains(" F ")
        if (isWarnErrFatal) return true
        val lower = rawLine.lowercase()
        if (KEEP_TAG_KEYWORDS.any { lower.contains(it) }) return true
        if (NOISY_SPAM_TAGS.any { lower.contains(it) }) return false
        return false
    }

    /**
     * Runs a deadlock-proof on-demand snapshot of this process's own main & crash buffers.
     * Drains stdout FIRST, closes stdin immediately, enforces a 3s timeout, and always
     * calls `destroyForcibly()` in `finally`.
     */
    @JvmStatic
    @JvmOverloads
    fun captureSnapshot(maxLines: Int = 500): List<String> {
        val safeMax = maxLines.coerceIn(50, 1_500)
        val pid = try {
            Process.myPid()
        } catch (_: Throwable) {
            return emptyList()
        }
        var proc: java.lang.Process? = null
        val collected = ArrayList<String>(minOf(safeMax, 256))
        try {
            proc = ProcessBuilder(
                "logcat",
                "-b",
                "main,crash",
                "--pid=$pid",
                "-v",
                "threadtime",
                "-d",
                "-t",
                safeMax.toString()
            )
                .redirectErrorStream(true)
                .start()
            try {
                proc.outputStream.close()
            } catch (_: Throwable) {
            }
            BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use { reader ->
                var linesRead = 0
                while (linesRead < safeMax * 2) {
                    val line = reader.readLine() ?: break
                    linesRead++
                    if (shouldKeepLogcatLine(line)) {
                        collected.add(LogRedactor.redact(line).take(500))
                        if (collected.size >= safeMax) break
                    }
                }
            }
            try {
                proc.waitFor(3, TimeUnit.SECONDS)
            } catch (_: Throwable) {
            }
        } catch (_: Throwable) {
            // Gracefully handle EOF, IOException, SecurityException, or restricted OEM shells.
        } finally {
            try {
                proc?.destroyForcibly()
            } catch (_: Throwable) {
            }
        }
        if (collected.isNotEmpty()) {
            JovinFlightRecorder.mergeLogcatSnapshot(collected)
        }
        return collected
    }

    @JvmStatic
    fun setDiagnosticsVisible(visible: Boolean) {
        diagnosticsVisible = visible
        reconcileStreamingState()
    }

    @JvmStatic
    fun setSessionActive(active: Boolean) {
        sessionActive = active
        reconcileStreamingState()
    }

    @JvmStatic
    fun setScreenInteractive(interactive: Boolean) {
        screenInteractive = interactive
        reconcileStreamingState()
    }

    private fun shouldStream(): Boolean = screenInteractive && (diagnosticsVisible || sessionActive)

    private fun reconcileStreamingState() {
        synchronized(streamLock) {
            if (shouldStream()) {
                if (streamActive.get()) return
                startStreamLocked()
            } else {
                stopStreamLocked()
            }
        }
    }

    private fun startStreamLocked() {
        if (!streamActive.compareAndSet(false, true)) return
        val t = Thread({
            var proc: java.lang.Process? = null
            try {
                val pid = Process.myPid()
                proc = ProcessBuilder(
                    "logcat",
                    "-b",
                    "main,crash",
                    "--pid=$pid",
                    "-v",
                    "threadtime"
                )
                    .redirectErrorStream(true)
                    .start()
                streamProcess = proc
                try {
                    proc.outputStream.close()
                } catch (_: Throwable) {
                }
                BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use { reader ->
                    while (streamActive.get() && !Thread.currentThread().isInterrupted) {
                        val line = reader.readLine() ?: break
                        if (shouldKeepLogcatLine(line)) {
                            JovinFlightRecorder.recordLogcatLine(line)
                        }
                    }
                }
            } catch (_: Throwable) {
                // Gracefully exit on IOException / SecurityException / EOF.
            } finally {
                streamProcess = null
                try {
                    proc?.destroyForcibly()
                } catch (_: Throwable) {
                }
                streamActive.set(false)
            }
        }, "JovinOwnLogcatStream").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
        streamThread = t
        t.start()
    }

    private fun stopStreamLocked() {
        streamActive.set(false)
        try {
            streamProcess?.destroyForcibly()
        } catch (_: Throwable) {
        }
        streamProcess = null
        try {
            streamThread?.interrupt()
        } catch (_: Throwable) {
        }
        streamThread = null
    }
}
