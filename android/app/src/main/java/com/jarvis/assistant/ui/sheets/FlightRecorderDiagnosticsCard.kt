package com.jarvis.assistant.ui.sheets

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.jarvis.assistant.BuildConfig
import com.jarvis.assistant.diagnostics.FlightDomain
import com.jarvis.assistant.diagnostics.FlightSeverity
import com.jarvis.assistant.diagnostics.JovinCrashRecorder
import com.jarvis.assistant.diagnostics.JovinFlightRecorder
import com.jarvis.assistant.diagnostics.JovinSelfDiagnosticAnalyzer
import com.jarvis.assistant.diagnostics.OwnProcessLogcatCollector
import com.jarvis.assistant.diagnostics.ProcessExitHistoryCollector
import com.jarvis.assistant.diagnostics.SubsystemVerdict
import com.jarvis.assistant.diagnostics.SystemHealthFlags
import com.jarvis.assistant.hyperawareness.LastTurnPipelineSnapshot
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets

private enum class FlightLogFilter(val label: String) {
    ANOMALIES("Anomalies"),
    ALL("All"),
    AUDIO_TTS("Audio/TTS"),
    LIVE_WS("Live WS"),
    AGENT("Agent"),
    ISLAND("Island"),
    LOGCAT("Logcat")
}

private data class FlightLogDisplayRow(
    val key: String,
    val text: String,
    val color: Color
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FlightRecorderDiagnosticsCard(
    lastTurnDiagnostics: LastTurnPipelineSnapshot,
    a11yEnabled: Boolean,
    batteryUnrestricted: Boolean,
    defaultAssistEnabled: Boolean
) {
    val context = LocalContext.current
    val palette = JarvisTheme.clay
    val scope = rememberCoroutineScope()
    val eventsVersion by JovinFlightRecorder.eventsVersion.collectAsState()

    var selectedFilter by remember { mutableStateOf(FlightLogFilter.ANOMALIES) }
    var scorecardExpanded by remember { mutableStateOf(false) }
    var statusBadge by remember { mutableStateOf("") }
    var busyAction by remember { mutableStateOf(false) }
    var lastCrashText by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        JovinFlightRecorder.ensureInitialized(context.applicationContext)
        OwnProcessLogcatCollector.setDiagnosticsVisible(true)
        onDispose {
            OwnProcessLogcatCollector.setDiagnosticsVisible(false)
        }
    }

    LaunchedEffect(Unit) {
        lastCrashText = withContext(Dispatchers.IO) {
            ProcessExitHistoryCollector.collectNow(context.applicationContext)
            JovinCrashRecorder.readLastCrash(context.applicationContext)
        }
    }

    val systemFlags = remember(a11yEnabled, batteryUnrestricted, defaultAssistEnabled) {
        SystemHealthFlags(
            a11yEnabled = a11yEnabled,
            batteryUnrestricted = batteryUnrestricted,
            defaultAssistEnabled = defaultAssistEnabled,
            androidSdkInt = Build.VERSION.SDK_INT,
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            appVersion = BuildConfig.VERSION_NAME,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        )
    }

    val events = remember(eventsVersion) { JovinFlightRecorder.snapshotEvents() }
    val logcatLines = remember(eventsVersion) { JovinFlightRecorder.snapshotLogcat() }
    val processExits = remember(eventsVersion) { JovinFlightRecorder.snapshotProcessExits() }

    val report = remember(events, processExits, lastCrashText, systemFlags, lastTurnDiagnostics) {
        JovinSelfDiagnosticAnalyzer.analyze(
            events = events,
            processExits = processExits,
            lastCrashText = lastCrashText,
            systemFlags = systemFlags,
            lastTurnSnapshot = lastTurnDiagnostics
        )
    }

    val greenColor = Color(0xFF1F8A70)
    val amberColor = Color(0xFFD9822B)
    val redColor = Color(0xFFC0392B)

    fun verdictColor(verdict: SubsystemVerdict): Color = when (verdict) {
        SubsystemVerdict.GREEN -> greenColor
        SubsystemVerdict.YELLOW -> amberColor
        SubsystemVerdict.RED -> redColor
    }

    val filteredRows = remember(selectedFilter, events, logcatLines, palette.ink, palette.inkMuted) {
        if (selectedFilter == FlightLogFilter.LOGCAT) {
            logcatLines.takeLast(120).asReversed().mapIndexed { idx, line ->
                val color = when {
                    line.contains(" E/") || line.contains(" F/") || line.contains(" E ") || line.contains(" F ") -> redColor
                    line.contains(" W/") || line.contains(" W ") -> amberColor
                    else -> palette.inkMuted
                }
                FlightLogDisplayRow("lc_$idx", line, color)
            }
        } else {
            val matched = events.asReversed().filter { evt ->
                when (selectedFilter) {
                    FlightLogFilter.ANOMALIES ->
                        evt.severity == FlightSeverity.ANOMALY ||
                            evt.severity == FlightSeverity.ERROR ||
                            evt.severity == FlightSeverity.WARN
                    FlightLogFilter.ALL -> true
                    FlightLogFilter.AUDIO_TTS -> evt.domain == FlightDomain.AUDIO_TTS
                    FlightLogFilter.LIVE_WS -> evt.domain == FlightDomain.LIVE_WS
                    FlightLogFilter.AGENT ->
                        evt.domain == FlightDomain.AGENT_BRAIN ||
                            evt.domain == FlightDomain.VISION_SOM ||
                            evt.domain == FlightDomain.CONFIRMATION
                    FlightLogFilter.ISLAND -> evt.domain == FlightDomain.DYNAMIC_ISLAND
                    FlightLogFilter.LOGCAT -> false
                }
            }.take(120)
            matched.mapIndexed { idx, evt ->
                val color = when (evt.severity) {
                    FlightSeverity.ANOMALY, FlightSeverity.ERROR -> redColor
                    FlightSeverity.WARN -> amberColor
                    FlightSeverity.INFO -> palette.ink
                    FlightSeverity.DEBUG -> palette.inkMuted
                }
                FlightLogDisplayRow("ev_${evt.tsMs}_$idx", evt.toCompactLine(), color)
            }
        }
    }

    val learnedHintCount = remember(eventsVersion) {
        com.jarvis.assistant.memory.ProceduralMemoryStore.currentGlobalCount()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
            .padding(14.dp)
            .testTag("dev_vault_flight_recorder_card"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Full Flight Recorder & Auto-Analyzer",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
                Text(
                    text = "${events.size} events · ${logcatLines.size} logcat · ${report.anomalyCount} anomalies · ProcMem=$learnedHintCount",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.inkMuted
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(verdictColor(report.overallVerdict).copy(alpha = 0.16f))
                    .clickable { scorecardExpanded = !scorecardExpanded }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "${report.overallVerdict.name} ${if (scorecardExpanded) "▲" else "▼"}",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = verdictColor(report.overallVerdict)
                )
            }
        }

        // 6 compact subsystem status pills
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (sub in report.subsystems) {
                val c = verdictColor(sub.verdict)
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.copy(alpha = 0.13f))
                        .clickable { scorecardExpanded = !scorecardExpanded }
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(c)
                    )
                    Text(
                        text = sub.subsystem.label,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.ink
                    )
                }
            }
        }

        // Expandable 1-line explanations for every detected bug + abnormal OS exits
        AnimatedVisibility(visible = scorecardExpanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clayInset(palette, cornerRadius = 14.dp)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                for (sub in report.subsystems) {
                    Text(
                        text = "• ${sub.subsystem.label}: ${sub.summary}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 11.sp,
                        color = verdictColor(sub.verdict)
                    )
                    for (extra in sub.anomalies.drop(1)) {
                        Text(
                            text = "   ↳ $extra",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = palette.inkMuted
                        )
                    }
                }
                val abnormalExits = processExits.filter { it.isAbnormal }
                if (abnormalExits.isNotEmpty()) {
                    Text(
                        text = "Previous OS Exits:",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = redColor,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    for (ex in abnormalExits.take(5)) {
                        Text(
                            text = "! ${JovinFlightRecorder.formatTimestampUtc(ex.timestampMs)} ${ex.reasonLabel} (rss=${ex.rssKb}KB) ${ex.description}",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = redColor
                        )
                    }
                }
            }
        }

        // 1-Tap Action Bar (Android 17 Safe)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FlightActionChip(
                label = if (busyAction) "Working..." else "Copy AI Bug Report",
                bg = palette.ink.copy(alpha = 0.08f),
                fg = palette.ink,
                enabled = !busyAction,
                tag = "flight_copy_ai_report_btn"
            ) {
                busyAction = true
                scope.launch {
                    val copiedOk = withContext(Dispatchers.IO) {
                        runCatching {
                            val snap = OwnProcessLogcatCollector.captureSnapshot(500)
                            ProcessExitHistoryCollector.collectNow(context.applicationContext)
                            val evts = JovinFlightRecorder.snapshotEvents()
                            val exits = JovinFlightRecorder.snapshotProcessExits()
                            val crash = JovinCrashRecorder.readLastCrash(context.applicationContext)
                            val freshReport = JovinSelfDiagnosticAnalyzer.analyze(
                                events = evts,
                                processExits = exits,
                                lastCrashText = crash,
                                systemFlags = systemFlags,
                                lastTurnSnapshot = lastTurnDiagnostics
                            )
                            val mergedLogs = (JovinFlightRecorder.snapshotLogcat() + snap).distinct()
                            val payload = JovinSelfDiagnosticAnalyzer.buildAiReadyClipboardReport(
                                report = freshReport,
                                events = evts,
                                logcatLines = mergedLogs,
                                lastCrashText = crash,
                                systemFlags = systemFlags
                            )
                            payload
                        }.getOrNull()
                    }
                    if (copiedOk != null) {
                        val didCopy = runCatching {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Jovin AI Bug Report", copiedOk))
                            cm != null
                        }.getOrDefault(false)
                        if (didCopy) {
                            statusBadge = "Copied (${copiedOk.toByteArray(StandardCharsets.UTF_8).size} B)"
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                Toast.makeText(context, "AI Bug Report copied", Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            statusBadge = "Clipboard unavailable"
                        }
                    } else {
                        statusBadge = "Report build failed"
                    }
                    busyAction = false
                }
            }

            FlightActionChip(
                label = "Export Full Log (.txt)",
                bg = palette.ink.copy(alpha = 0.08f),
                fg = palette.ink,
                enabled = !busyAction,
                tag = "flight_export_full_log_btn"
            ) {
                busyAction = true
                scope.launch {
                    val exportedFile = withContext(Dispatchers.IO) {
                        runCatching {
                            JovinFlightRecorder.flushDiskSync(1_500L)
                            val snap = OwnProcessLogcatCollector.captureSnapshot(500)
                            ProcessExitHistoryCollector.collectNow(context.applicationContext)
                            val evts = JovinFlightRecorder.snapshotEvents()
                            val exits = JovinFlightRecorder.snapshotProcessExits()
                            val crash = JovinCrashRecorder.readLastCrash(context.applicationContext)
                            val freshReport = JovinSelfDiagnosticAnalyzer.analyze(
                                events = evts,
                                processExits = exits,
                                lastCrashText = crash,
                                systemFlags = systemFlags,
                                lastTurnSnapshot = lastTurnDiagnostics
                            )
                            val diskFiles = JovinFlightRecorder.getSessionLogFiles()
                            val mergedLogs = (JovinFlightRecorder.snapshotLogcat() + snap).distinct()
                            val content = JovinSelfDiagnosticAnalyzer.buildFullExportReport(
                                report = freshReport,
                                ramEvents = evts,
                                diskSessionFiles = diskFiles,
                                logcatLines = mergedLogs,
                                lastCrashText = crash,
                                systemFlags = systemFlags
                            )
                            val dir = File(context.applicationContext.filesDir, JovinFlightRecorder.DIAGNOSTICS_DIR_NAME)
                            if (!dir.exists()) dir.mkdirs()
                            val outFile = File(dir, "jovin_full_report_${System.currentTimeMillis()}.txt")
                            outFile.writeText(content, StandardCharsets.UTF_8)
                            outFile
                        }.getOrNull()
                    }
                    if (exportedFile != null && exportedFile.exists()) {
                        val launched = runCatching {
                            val authority = "${context.packageName}.fileprovider"
                            val uri = FileProvider.getUriForFile(context, authority, exportedFile)
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                putExtra(Intent.EXTRA_SUBJECT, "Jovin Full Diagnostics Log")
                                clipData = ClipData.newRawUri("Jovin Diagnostics", uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            val chooser = Intent.createChooser(sendIntent, "Export Jovin Diagnostics").apply {
                                clipData = ClipData.newRawUri("Jovin Diagnostics", uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                if (context !is Activity) {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            }
                            context.startActivity(chooser)
                            true
                        }.getOrDefault(false)
                        statusBadge = if (launched) "Export ready" else "Share sheet failed"
                    } else {
                        statusBadge = "Export failed"
                    }
                    busyAction = false
                }
            }

            FlightActionChip(
                label = "Clear",
                bg = redColor.copy(alpha = 0.14f),
                fg = redColor,
                enabled = !busyAction,
                tag = "flight_clear_btn"
            ) {
                JovinFlightRecorder.clearSession(clearDiskCrash = true)
                lastCrashText = null
                statusBadge = "Cleared"
            }

            FlightActionChip(
                label = "Clear Learned App Hints",
                bg = amberColor.copy(alpha = 0.14f),
                fg = amberColor,
                enabled = !busyAction,
                tag = "flight_clear_proc_mem_btn"
            ) {
                val removed = com.jarvis.assistant.memory.ProceduralMemoryStore.getInstance(context.applicationContext).clearAll()
                statusBadge = "Cleared $removed hint(s)"
            }
        }

        if (statusBadge.isNotBlank()) {
            Text(
                text = statusBadge,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                color = greenColor
            )
        }

        // Filter Chips
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (filter in FlightLogFilter.entries) {
                val active = selectedFilter == filter
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (active) palette.ink else palette.ink.copy(alpha = 0.06f)
                        )
                        .clickable { selectedFilter = filter }
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = filter.label,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = if (active) palette.surface else palette.ink
                    )
                }
            }
        }

        // Crash-proof bounded-height inner log viewer (NEVER infinite height inside parent LazyColumn!)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
                .clayInset(palette, cornerRadius = 14.dp)
                .padding(8.dp)
                .testTag("flight_log_viewer_box")
        ) {
            if (filteredRows.isEmpty()) {
                Text(
                    text = "No ${selectedFilter.label.lowercase()} recorded yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted,
                    modifier = Modifier.align(Alignment.Center)
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(items = filteredRows, key = { it.key }) { row ->
                        Text(
                            text = row.text,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            lineHeight = 13.sp,
                            color = row.color
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FlightActionChip(
    label: String,
    bg: Color,
    fg: Color,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (enabled) bg else bg.copy(alpha = 0.5f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag(tag)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (enabled) fg else fg.copy(alpha = 0.5f)
        )
    }
}
