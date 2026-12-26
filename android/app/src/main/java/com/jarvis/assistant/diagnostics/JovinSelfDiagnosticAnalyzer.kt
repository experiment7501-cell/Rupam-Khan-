package com.jarvis.assistant.diagnostics

import com.jarvis.assistant.hyperawareness.LastTurnPipelineSnapshot
import java.io.File
import java.nio.charset.StandardCharsets

enum class SubsystemVerdict {
    GREEN,
    YELLOW,
    RED
}

enum class DiagnosticSubsystem(val label: String) {
    AUDIO_TTS("Audio/TTS"),
    LIVE_WS("Live WS"),
    AGENT_BRAIN("Agent"),
    MODEL_429("Models/429"),
    DYNAMIC_ISLAND("Island UI"),
    SYSTEM_HEALTH("System/Crash")
}

data class SubsystemStatus(
    val subsystem: DiagnosticSubsystem,
    val verdict: SubsystemVerdict,
    val summary: String,
    val anomalies: List<String> = emptyList()
)

data class SystemHealthFlags(
    val a11yEnabled: Boolean = true,
    val batteryUnrestricted: Boolean = true,
    val defaultAssistEnabled: Boolean = true,
    val trimMemoryCritical: Boolean = false,
    val androidSdkInt: Int = 0,
    val androidRelease: String = "",
    val appVersion: String = "",
    val deviceModel: String = ""
)

data class DiagnosticReport(
    val generatedAtMs: Long,
    val subsystems: List<SubsystemStatus>,
    val overallVerdict: SubsystemVerdict,
    val anomalyCount: Int,
    val processExits: List<ProcessExitRecord>,
    val hasLastCrash: Boolean
)

/**
 * Instant offline deterministic bug analyzer (0 API calls, 0 tokens, fully unit-testable).
 * Scans flight event history, historical OS process exits, crash record, and live health flags.
 */
object JovinSelfDiagnosticAnalyzer {

    const val MAX_CLIPBOARD_BYTES: Int = 16 * 1024
    private const val MAX_CLIPBOARD_EVENTS: Int = 120
    private const val MAX_CLIPBOARD_LOGCAT: Int = 80

    @JvmStatic
    @JvmOverloads
    fun analyze(
        events: List<FlightEvent>,
        processExits: List<ProcessExitRecord> = emptyList(),
        lastCrashText: String? = null,
        systemFlags: SystemHealthFlags = SystemHealthFlags(),
        lastTurnSnapshot: LastTurnPipelineSnapshot? = null,
        nowMs: Long = System.currentTimeMillis()
    ): DiagnosticReport {
        val audioStatus = analyzeAudioTts(events, lastTurnSnapshot)
        val liveStatus = analyzeLiveWs(events, lastTurnSnapshot)
        val agentStatus = analyzeAgentBrain(events)
        val modelStatus = analyzeModel429(events)
        val islandStatus = analyzeDynamicIsland(events)
        val systemStatus = analyzeSystemHealth(events, processExits, lastCrashText, systemFlags)

        val subsystems = listOf(audioStatus, liveStatus, agentStatus, modelStatus, islandStatus, systemStatus)
        val overall = when {
            subsystems.any { it.verdict == SubsystemVerdict.RED } -> SubsystemVerdict.RED
            subsystems.any { it.verdict == SubsystemVerdict.YELLOW } -> SubsystemVerdict.YELLOW
            else -> SubsystemVerdict.GREEN
        }
        val anomalyCount = subsystems.sumOf { it.anomalies.size }

        return DiagnosticReport(
            generatedAtMs = nowMs,
            subsystems = subsystems,
            overallVerdict = overall,
            anomalyCount = anomalyCount,
            processExits = processExits,
            hasLastCrash = !lastCrashText.isNullOrBlank()
        )
    }

    private fun analyzeAudioTts(
        events: List<FlightEvent>,
        snapshot: LastTurnPipelineSnapshot?
    ): SubsystemStatus {
        val anomalies = mutableListOf<String>()
        var verdict = SubsystemVerdict.GREEN

        val ttsLeaks = events.filter {
            it.domain == FlightDomain.AUDIO_TTS && it.event == "TTS_LEAK_DETECTED"
        }
        if (ttsLeaks.isNotEmpty()) {
            verdict = SubsystemVerdict.RED
            val latest = ttsLeaks.last()
            val caller = latest.meta["caller"].orEmpty().ifBlank { "unknown" }
            anomalies.add("TTS_LEAK_DETECTED (${ttsLeaks.size}x, caller=$caller)")
        }

        val maxUnderruns = maxOf(
            snapshot?.underrunCount ?: 0,
            events.filter { it.domain == FlightDomain.AUDIO_TTS }
                .mapNotNull { it.meta["underruns"]?.toIntOrNull() }
                .maxOrNull() ?: 0
        )
        if (maxUnderruns > 15) {
            verdict = SubsystemVerdict.RED
            anomalies.add("High AudioTrack underruns ($maxUnderruns)")
        } else if (maxUnderruns > 5) {
            if (verdict == SubsystemVerdict.GREEN) verdict = SubsystemVerdict.YELLOW
            anomalies.add("AudioTrack underruns ($maxUnderruns > 5)")
        }

        val maxStaleDrops = maxOf(
            snapshot?.stalePcmDroppedCount ?: 0L,
            events.filter { it.domain == FlightDomain.AUDIO_TTS }
                .mapNotNull { it.meta["stale_drops"]?.toLongOrNull() }
                .maxOrNull() ?: 0L
        )
        if (maxStaleDrops > 50L) {
            verdict = SubsystemVerdict.RED
            anomalies.add("Excessive stale PCM drops ($maxStaleDrops)")
        } else if (maxStaleDrops > 20L) {
            if (verdict == SubsystemVerdict.GREEN) verdict = SubsystemVerdict.YELLOW
            anomalies.add("Stale PCM drops ($maxStaleDrops > 20)")
        }

        val summary = when {
            anomalies.isNotEmpty() -> anomalies.first()
            else -> "Single-voice clean · 0 TTS leaks"
        }
        return SubsystemStatus(DiagnosticSubsystem.AUDIO_TTS, verdict, summary, anomalies)
    }

    private fun analyzeLiveWs(
        events: List<FlightEvent>,
        snapshot: LastTurnPipelineSnapshot?
    ): SubsystemStatus {
        val anomalies = mutableListOf<String>()
        var verdict = SubsystemVerdict.GREEN
        val liveEvents = events.filter { it.domain == FlightDomain.LIVE_WS }

        val drops = liveEvents.filter { evt ->
            val closeCode = evt.meta["close_code"]
            closeCode == "1011" || closeCode == "1006" ||
                evt.message.contains("1011") || evt.message.contains("1006")
        }
        if (drops.isNotEmpty()) {
            verdict = SubsystemVerdict.RED
            val latestCode = drops.last().meta["close_code"].orEmpty().ifBlank { "1011/1006" }
            anomalies.add("WS drop code $latestCode (${drops.size}x)")
        }

        val cancelled = liveEvents.filter {
            it.event.equals("TOOL_CALL_CANCELLED", ignoreCase = true) ||
                it.event.equals("tool_call_cancelled", ignoreCase = true)
        }
        if (cancelled.isNotEmpty()) {
            verdict = SubsystemVerdict.RED
            anomalies.add("tool_call_cancelled (${cancelled.size}x)")
        }

        val slowTools = liveEvents.filter { evt ->
            val isToolEvent = evt.event.contains("TOOL", ignoreCase = true)
            isToolEvent && (evt.latencyMs ?: 0L) > 2_000L
        }
        if (slowTools.isNotEmpty()) {
            verdict = SubsystemVerdict.RED
            val worst = slowTools.maxOf { it.latencyMs ?: 0L }
            anomalies.add("Slow toolCall held ${worst}ms (>2000ms)")
        }

        val worstEventTtft = liveEvents
            .filter { it.event.contains("TTFT", ignoreCase = true) || it.meta.containsKey("ttft_ms") }
            .mapNotNull { it.meta["ttft_ms"]?.toLongOrNull() ?: it.latencyMs }
            .maxOrNull() ?: 0L
        val worstTtft = maxOf(worstEventTtft, snapshot?.lastTurnTtftMs ?: 0L)
        if (worstTtft > 5_000L) {
            verdict = SubsystemVerdict.RED
            anomalies.add("Live TTFT ${worstTtft}ms (>5000ms)")
        }

        val summary = if (anomalies.isNotEmpty()) anomalies.first() else "Live WS healthy"
        return SubsystemStatus(DiagnosticSubsystem.LIVE_WS, verdict, summary, anomalies)
    }

    private fun analyzeAgentBrain(events: List<FlightEvent>): SubsystemStatus {
        val anomalies = mutableListOf<String>()
        var verdict = SubsystemVerdict.GREEN
        val agentEvents = events.filter {
            it.domain == FlightDomain.AGENT_BRAIN ||
                it.domain == FlightDomain.VISION_SOM ||
                it.domain == FlightDomain.CONFIRMATION
        }

        val silentExits = agentEvents.filter {
            it.event == "SILENT_EXIT" ||
                (it.event == "GOAL_ENDED" && it.meta["spoken_outcome"] == "false")
        }
        if (silentExits.isNotEmpty()) {
            verdict = SubsystemVerdict.RED
            anomalies.add("SILENT_EXIT: goal ended without spoken outcome (${silentExits.size}x)")
        }

        val stagnantLoops = agentEvents.filter { it.event == "STAGNANT_LOOP" }
        val stagnantStepsByGoal = agentEvents
            .filter { it.meta["screen_changed"] == "false" }
            .groupBy { it.meta["goal_id"].orEmpty().ifBlank { "default" } }
            .values
            .maxOfOrNull { it.size } ?: 0
        if (stagnantLoops.isNotEmpty() || stagnantStepsByGoal >= 3) {
            verdict = SubsystemVerdict.RED
            anomalies.add("STAGNANT_LOOP (${maxOf(stagnantLoops.size, stagnantStepsByGoal)} unchanged screens)")
        }

        val tierCByGoal = agentEvents
            .filter { it.event == "TIER_C_TRIGGERED" }
            .groupBy { it.meta["goal_id"].orEmpty().ifBlank { "default" } }
        val worstTierC = tierCByGoal.values.maxOfOrNull { it.size } ?: 0
        if (worstTierC > 1) {
            verdict = SubsystemVerdict.RED
            anomalies.add("TierC confirmation loop (${worstTierC}x on same goal)")
        }

        val visionErrors = events.filter {
            it.domain == FlightDomain.VISION_SOM &&
                (it.severity == FlightSeverity.ERROR || it.severity == FlightSeverity.ANOMALY)
        }
        if (visionErrors.isNotEmpty()) {
            verdict = SubsystemVerdict.RED
            anomalies.add("VisionSoM error (${visionErrors.size}x): ${visionErrors.last().event}")
        }

        val summary = if (anomalies.isNotEmpty()) anomalies.first() else "Agent loop clean"
        return SubsystemStatus(DiagnosticSubsystem.AGENT_BRAIN, verdict, summary, anomalies)
    }

    private fun analyzeModel429(events: List<FlightEvent>): SubsystemStatus {
        val anomalies = mutableListOf<String>()
        var verdict = SubsystemVerdict.GREEN
        val modelEvents = events.filter { it.domain == FlightDomain.MODEL_429 }

        val explicitStorm = modelEvents.any { it.event == "429_RETRY_STORM" }
        val cooldownRetries = modelEvents.filter {
            it.meta["http_status"] == "429" || it.event.contains("429")
        }
        val repeatedByModel = cooldownRetries
            .groupBy { it.meta["model"].orEmpty().ifBlank { "unknown" } }
            .values
            .any { list ->
                if (list.size < 2) return@any false
                val sorted = list.sortedBy { it.tsMs }
                var storm = false
                for (i in 1 until sorted.size) {
                    if (sorted[i].tsMs - sorted[i - 1].tsMs <= 180_000L) {
                        storm = true
                        break
                    }
                }
                storm
            }

        if (explicitStorm || repeatedByModel) {
            verdict = SubsystemVerdict.RED
            anomalies.add("429_RETRY_STORM: rate-limited model retried during cooldown")
        } else if (cooldownRetries.isNotEmpty()) {
            verdict = SubsystemVerdict.YELLOW
            anomalies.add("Model 429 cooldown triggered (${cooldownRetries.size}x)")
        }

        val timeouts = modelEvents.filter {
            it.event.contains("TIMEOUT", ignoreCase = true) ||
                it.message.contains("timeout", ignoreCase = true)
        }
        if (timeouts.isNotEmpty()) {
            if (verdict == SubsystemVerdict.GREEN) verdict = SubsystemVerdict.YELLOW
            anomalies.add("Background HTTP timeout (${timeouts.size}x)")
        }

        val summary = if (anomalies.isNotEmpty()) anomalies.first() else "Models healthy · 0 retry storms"
        return SubsystemStatus(DiagnosticSubsystem.MODEL_429, verdict, summary, anomalies)
    }

    private fun analyzeDynamicIsland(events: List<FlightEvent>): SubsystemStatus {
        val anomalies = mutableListOf<String>()
        var verdict = SubsystemVerdict.GREEN
        val islandEvents = events.filter { it.domain == FlightDomain.DYNAMIC_ISLAND }

        val clips = islandEvents.filter { it.event == "ISLAND_TEXT_CLIP" }
        if (clips.isNotEmpty()) {
            verdict = SubsystemVerdict.RED
            val btn = clips.last().meta["button"].orEmpty().ifBlank { "button" }
            anomalies.add("ISLAND_TEXT_CLIP: $btn wrapped > 1 line")
        }

        val zeroSize = islandEvents.filter { it.event == "ISLAND_ZERO_SIZE" }
        if (zeroSize.isNotEmpty()) {
            verdict = SubsystemVerdict.RED
            anomalies.add("Island zero-size layout (${zeroSize.size}x)")
        }

        val blastSaturation = islandEvents.filter {
            it.event == "BLAST_FRAME_SATURATION" ||
                it.message.contains("Already acquired max frames", ignoreCase = true) ||
                it.message.contains("BLASTBufferQueue", ignoreCase = true)
        }
        if (blastSaturation.isNotEmpty()) {
            verdict = SubsystemVerdict.RED
            anomalies.add("BLASTBufferQueue max-frame saturation (${blastSaturation.size}x)")
        }

        val wmErrors = islandEvents.filter {
            it.severity == FlightSeverity.ERROR || it.severity == FlightSeverity.ANOMALY
        }.filter {
            it.event != "ISLAND_TEXT_CLIP" &&
                it.event != "ISLAND_ZERO_SIZE" &&
                it.event != "BLAST_FRAME_SATURATION"
        }
        if (wmErrors.isNotEmpty()) {
            verdict = SubsystemVerdict.RED
            anomalies.add("Overlay/WindowManager error: ${wmErrors.last().event}")
        }

        val summary = if (anomalies.isNotEmpty()) anomalies.first() else "Dynamic Island layout clean"
        return SubsystemStatus(DiagnosticSubsystem.DYNAMIC_ISLAND, verdict, summary, anomalies)
    }

    private fun analyzeSystemHealth(
        events: List<FlightEvent>,
        processExits: List<ProcessExitRecord>,
        lastCrashText: String?,
        flags: SystemHealthFlags
    ): SubsystemStatus {
        val anomalies = mutableListOf<String>()
        var verdict = SubsystemVerdict.GREEN

        if (!lastCrashText.isNullOrBlank()) {
            verdict = SubsystemVerdict.RED
            anomalies.add("Saved crash detected (last_crash.txt)")
        }

        val freezes = events.filter { it.domain == FlightDomain.UI_FREEZE }
        if (freezes.isNotEmpty()) {
            verdict = SubsystemVerdict.RED
            val worst = freezes.maxOf { it.latencyMs ?: 0L }
            anomalies.add("UI_FREEZE detected (${freezes.size}x, max ${worst}ms)")
        }

        val abnormalExits = processExits.filter { it.isAbnormal }
        if (abnormalExits.isNotEmpty()) {
            verdict = SubsystemVerdict.RED
            val latest = abnormalExits.maxByOrNull { it.timestampMs }!!
            anomalies.add("Prev OS kill: ${latest.reasonLabel} (rss=${latest.rssKb}KB)")
        }

        if (!flags.a11yEnabled) {
            verdict = SubsystemVerdict.RED
            anomalies.add("A11y=OFF (Accessibility service unbound)")
        }

        if (!flags.batteryUnrestricted) {
            if (verdict == SubsystemVerdict.GREEN) verdict = SubsystemVerdict.YELLOW
            anomalies.add("Batt=OPTIMIZED (may kill background voice)")
        }

        if (!flags.defaultAssistEnabled) {
            if (verdict == SubsystemVerdict.GREEN) verdict = SubsystemVerdict.YELLOW
            anomalies.add("Assist=OFF (default digital assistant unset)")
        }

        val trimCriticalEvent = events.any {
            if (it.domain != FlightDomain.SYSTEM_HEALTH || it.event != "TRIM_MEMORY") {
                false
            } else {
                val lvl = it.meta["level"]?.toIntOrNull() ?: 0
                lvl == 15 || lvl >= 60
            }
        }
        if (flags.trimMemoryCritical || trimCriticalEvent) {
            if (verdict == SubsystemVerdict.GREEN) verdict = SubsystemVerdict.YELLOW
            anomalies.add("Critical onTrimMemory fired")
        }

        val summary = if (anomalies.isNotEmpty()) anomalies.first() else "System healthy · 0 crashes/freezes"
        return SubsystemStatus(DiagnosticSubsystem.SYSTEM_HEALTH, verdict, summary, anomalies)
    }

    /**
     * Builds ONE compact, redacted plain-text diagnostic bundle strictly capped at <= 16 KB UTF-8 bytes.
     */
    @JvmStatic
    @JvmOverloads
    fun buildAiReadyClipboardReport(
        report: DiagnosticReport,
        events: List<FlightEvent>,
        logcatLines: List<String>,
        lastCrashText: String?,
        systemFlags: SystemHealthFlags = SystemHealthFlags()
    ): String {
        val sb = StringBuilder(MAX_CLIPBOARD_BYTES)

        // Section 1: Device / Android SDK / App version / Health flags header
        sb.append("=== 1. JOVIN FLIGHT RECORDER HEADER ===\n")
        sb.append("Generated: ").append(JovinFlightRecorder.formatTimestampUtc(report.generatedAtMs)).append('\n')
        sb.append("App: com.rupamkhan.jovin v").append(systemFlags.appVersion.ifBlank { "unknown" })
            .append(" | Android ").append(systemFlags.androidRelease.ifBlank { "?" })
            .append(" (SDK ").append(systemFlags.androidSdkInt).append(")")
            .append(" | Device: ").append(systemFlags.deviceModel.ifBlank { "unknown" }).append('\n')
        sb.append("Health: Overall=").append(report.overallVerdict.name)
            .append(" | Anomalies=").append(report.anomalyCount)
            .append(" | A11y=").append(if (systemFlags.a11yEnabled) "ON" else "OFF")
            .append(" | Batt=").append(if (systemFlags.batteryUnrestricted) "UNRESTRICTED" else "OPTIMIZED")
            .append(" | Assist=").append(if (systemFlags.defaultAssistEnabled) "ON" else "OFF")
            .append(" | TrimCrit=").append(if (systemFlags.trimMemoryCritical) "YES" else "NO")
            .append("\n\n")

        // Section 2: Auto-Detected RED/YELLOW Anomalies + Previous Abnormal OS Process Exits
        sb.append("=== 2. ANOMALIES & OS PROCESS EXITS ===\n")
        for (sub in report.subsystems) {
            sb.append("- ").append(sub.subsystem.label).append(": ").append(sub.verdict.name)
                .append(" — ").append(sub.summary).append('\n')
            for (a in sub.anomalies.drop(1)) {
                sb.append("  * ").append(a).append('\n')
            }
        }
        val abnormalExits = report.processExits.filter { it.isAbnormal }
        if (abnormalExits.isNotEmpty()) {
            sb.append("Previous Abnormal OS Exits:\n")
            for (ex in abnormalExits.take(5)) {
                sb.append("  ! ").append(JovinFlightRecorder.formatTimestampUtc(ex.timestampMs))
                    .append(" ").append(ex.reasonLabel)
                    .append(" (pid=").append(ex.pid)
                    .append(", pss=").append(ex.pssKb).append("KB")
                    .append(", rss=").append(ex.rssKb).append("KB) ")
                    .append(ex.description).append('\n')
                if (ex.tracePreview.isNotBlank()) {
                    sb.append("    ANR_TRACE: ").append(ex.tracePreview.take(400).replace('\n', ' ')).append('\n')
                }
            }
        } else {
            sb.append("Previous Abnormal OS Exits: NONE\n")
        }
        sb.append('\n')

        // Section 3: Last Crash Stack Trace (if any)
        sb.append("=== 3. LAST CRASH ===\n")
        if (!lastCrashText.isNullOrBlank()) {
            sb.append(LogRedactor.redact(lastCrashText).take(2_500)).append('\n')
        } else {
            sb.append("NONE\n")
        }
        sb.append('\n')

        // Section 4: Last 120 key structured FlightEvents (prioritizing ANOMALY/ERROR/WARN + state transitions)
        sb.append("=== 4. KEY FLIGHT EVENTS (MAX 120) ===\n")
        val prioritized = selectKeyEvents(events, MAX_CLIPBOARD_EVENTS)
        if (prioritized.isEmpty()) {
            sb.append("(none)\n")
        } else {
            for (evt in prioritized) {
                if (sb.length > MAX_CLIPBOARD_BYTES - 2_800) {
                    sb.append("... (truncated events for 16KB limit)\n")
                    break
                }
                sb.append(evt.toCompactLine()).append('\n')
            }
        }
        sb.append('\n')

        // Section 5: Last 80 filtered WARN/ERROR own-process logcat lines
        sb.append("=== 5. OWN-PROCESS LOGCAT WARN/ERROR (MAX 80) ===\n")
        val filteredLogcat = logcatLines.filter { line ->
            line.contains(" W/") || line.contains(" E/") || line.contains(" F/") ||
                line.contains(" W ") || line.contains(" E ") || line.contains(" F ")
        }.takeLast(MAX_CLIPBOARD_LOGCAT)
        if (filteredLogcat.isEmpty()) {
            sb.append("(none)\n")
        } else {
            for (line in filteredLogcat) {
                if (sb.length > MAX_CLIPBOARD_BYTES - 200) {
                    sb.append("... (truncated logcat for 16KB limit)\n")
                    break
                }
                sb.append(LogRedactor.redact(line)).append('\n')
            }
        }

        val redacted = LogRedactor.redact(sb.toString())
        return truncateToUtf8Bytes(redacted, MAX_CLIPBOARD_BYTES)
    }

    private fun selectKeyEvents(events: List<FlightEvent>, limit: Int): List<FlightEvent> {
        if (events.size <= limit) return events
        val highPriority = events.filter {
            it.severity == FlightSeverity.ANOMALY ||
                it.severity == FlightSeverity.ERROR ||
                it.severity == FlightSeverity.WARN
        }
        val selected = LinkedHashSet<FlightEvent>(limit)
        highPriority.takeLast(limit).forEach { selected.add(it) }
        val remaining = limit - selected.size
        if (remaining > 0) {
            events.asReversed().forEach { evt ->
                if (selected.size < limit) selected.add(evt)
            }
        }
        return selected.sortedBy { it.tsMs }
    }

    /** Builds the full redacted `.txt` export report combining RAM + rotating disk session + fresh logcat. */
    @JvmStatic
    fun buildFullExportReport(
        report: DiagnosticReport,
        ramEvents: List<FlightEvent>,
        diskSessionFiles: List<File>,
        logcatLines: List<String>,
        lastCrashText: String?,
        systemFlags: SystemHealthFlags = SystemHealthFlags()
    ): String {
        val sb = StringBuilder(32_768)
        sb.append(buildAiReadyClipboardReport(report, ramEvents, logcatLines, lastCrashText, systemFlags))
        sb.append("\n\n=== FULL RAM EVENTS (").append(ramEvents.size).append(") ===\n")
        for (evt in ramEvents) {
            sb.append(evt.toCompactLine()).append('\n')
        }
        if (diskSessionFiles.isNotEmpty()) {
            sb.append("\n=== ROTATING DISK SESSION LOGS ===\n")
            for (file in diskSessionFiles) {
                sb.append("--- FILE: ").append(file.name).append(" ---\n")
                try {
                    val text = file.readText(StandardCharsets.UTF_8)
                    sb.append(LogRedactor.redact(text))
                    if (!text.endsWith('\n')) sb.append('\n')
                } catch (_: Throwable) {
                    sb.append("(unreadable)\n")
                }
            }
        }
        sb.append("\n=== FULL OWN-PROCESS LOGCAT SNAPSHOT (").append(logcatLines.size).append(") ===\n")
        for (line in logcatLines) {
            sb.append(LogRedactor.redact(line)).append('\n')
        }
        return sb.toString()
    }

    @JvmStatic
    fun truncateToUtf8Bytes(input: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        val bytes = input.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size <= maxBytes) return input
        var end = maxBytes
        // Back up past any UTF-8 continuation bytes (10xxxxxx) to preserve valid character boundary.
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) {
            end--
        }
        return String(bytes, 0, end, StandardCharsets.UTF_8)
    }
}
