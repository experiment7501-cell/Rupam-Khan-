package com.jarvis.assistant.ui.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.BackupSnapshotInfo
import com.jarvis.assistant.data.CallingMode
import com.jarvis.assistant.data.CompanionStatus
import com.jarvis.assistant.data.DevicePermissionsHealth
import com.jarvis.assistant.data.DiagnosticStatus
import com.jarvis.assistant.data.HardwareDiagnosticProbe
import com.jarvis.assistant.data.HardwareDiagnosticsState
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.JarvisThemeMode
import com.jarvis.assistant.data.VoiceEnginePreference
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsSheet(
    settings: JarvisSettings,
    companionStatus: CompanionStatus,
    permissions: DevicePermissionsHealth,
    rotatingSnapshots: List<BackupSnapshotInfo>,
    diagnosticsState: HardwareDiagnosticsState = HardwareDiagnosticsState(),
    onDismiss: () -> Unit,
    onOpenSubSheet: (ActiveModalSheet) -> Unit,
    onUpdateSettings: ((JarvisSettings) -> JarvisSettings) -> Unit,
    onSetCallingMode: (CallingMode) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onTestVoice: () -> Unit,
    onRunDiagnostics: () -> Unit = {},
    onCopyDiagnosticsReport: () -> String = { "" },
    onExportBackupFile: () -> Unit,
    onImportBackupFile: () -> Unit,
    onCopyBackupJson: () -> String,
    onImportBackupJson: (String) -> Unit,
    onRestoreSnapshot: (String) -> Unit,
    onSavePcBridge: (String, String) -> Unit,
    onTogglePcAutoConnect: (Boolean) -> Unit,
    onTestPcBridge: () -> Unit,
    onRequestRuntimePermissions: () -> Unit,
    onOpenSystemSettings: (String) -> Unit
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var apiKeyDraft by remember(settings.geminiApiKey) { mutableStateOf(settings.geminiApiKey) }
    var bridgeUrlDraft by remember(settings.pcBridgeUrl) { mutableStateOf(settings.pcBridgeUrl) }
    var bridgeTokenDraft by remember(settings.pcBridgeToken) { mutableStateOf(settings.pcBridgeToken) }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_lazy_list"),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Sheet Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Settings & Control Center",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.ink
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Close Settings", tint = palette.ink)
                }
            }
        }

        // Quick Modules Row
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Directory & Intelligence", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ClayButtonContainer(
                        modifier = Modifier.weight(1f).height(48.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = { onOpenSubSheet(ActiveModalSheet.CONTACTS) }
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Contacts, null, tint = palette.ink, modifier = Modifier.size(18.dp))
                            Text("Contacts", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                        }
                    }
                    ClayButtonContainer(
                        modifier = Modifier.weight(1f).height(48.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = { onOpenSubSheet(ActiveModalSheet.MEMORY_AND_GUIDES) }
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Psychology, null, tint = palette.ink, modifier = Modifier.size(18.dp))
                            Text("Memories", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                        }
                    }
                }
                ClayButtonContainer(
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    tone = ClayTone.TEAL,
                    cornerRadius = 14.dp,
                    onClick = { onOpenSubSheet(ActiveModalSheet.AUTONOMOUS_COMM) }
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.SupportAgent, null, tint = Color.White, modifier = Modifier.size(19.dp))
                        Text("Autonomous Calls, Auto-Pilot & Audio Vault", style = MaterialTheme.typography.labelLarge, color = Color.White)
                    }
                }
            }
        }

        // Calling Mode Card (separate compact item for reliable scroll-into-view)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Calling Mode (Jarvis-Dialer Sync)", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                Text(
                    text = if (settings.callingMode == CallingMode.FULL_AI_ASSISTANT) {
                        "Full AI Assistant: Handles calls with Half-Duplex Gemini Live + WAV recording + 1-tap Take Over."
                    } else {
                        "Smart Dial & Announce: Announces caller aloud cleanly on ring without auto-answering or touching call audio."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("calling_mode_full_ai"),
                        tone = if (settings.callingMode == CallingMode.FULL_AI_ASSISTANT) ClayTone.PRIMARY else ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = { onSetCallingMode(CallingMode.FULL_AI_ASSISTANT) }
                    ) {
                        Text(
                            text = "Full AI Assistant",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (settings.callingMode == CallingMode.FULL_AI_ASSISTANT) Color.White else palette.ink
                        )
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("calling_mode_smart_dial"),
                        tone = if (settings.callingMode == CallingMode.SMART_DIAL_AND_ANNOUNCE) ClayTone.ESPRESSO else ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = { onSetCallingMode(CallingMode.SMART_DIAL_AND_ANNOUNCE) }
                    ) {
                        Text(
                            text = "Smart Announce",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (settings.callingMode == CallingMode.SMART_DIAL_AND_ANNOUNCE) Color.White else palette.ink
                        )
                    }
                }
            }
        }

        // Direct Gemini API Key Card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.Key, null, tint = palette.terracottaAccentText, modifier = Modifier.size(20.dp))
                    Text("Gemini API Key (Direct Mode)", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                }
                Text(
                    text = if (settings.hasGeminiApiKey) {
                        "Key configured locally. Powers Live Voice (Puck), Streaming Chat, and Autonomous Call Voice."
                    } else {
                        "Enter your Google AI Studio Gemini API Key. Stored strictly on this device."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary
                )
                OutlinedTextField(
                    value = apiKeyDraft,
                    onValueChange = { apiKeyDraft = it },
                    label = { Text("AIza...") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_api_key_input")
                )
            }
        }

        // Direct Gemini API Key Action Row
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                ClayButtonContainer(
                    modifier = Modifier.weight(1f).height(48.dp).testTag("settings_save_api_key"),
                    tone = ClayTone.PRIMARY,
                    cornerRadius = 14.dp,
                    onClick = { onSaveApiKey(apiKeyDraft) }
                ) {
                    Text("Save Key", style = MaterialTheme.typography.labelLarge, color = Color.White)
                }
                ClayButtonContainer(
                    modifier = Modifier.height(48.dp),
                    tone = ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    onClick = {
                        apiKeyDraft = ""
                        onSaveApiKey("")
                    }
                ) {
                    Text("Clear", style = MaterialTheme.typography.labelLarge, color = palette.ink, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }

        // Language & Theme Selector
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Assistant Language", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    AssistantLanguage.entries.forEach { lang ->
                        val active = settings.language == lang
                        ClayButtonContainer(
                            modifier = Modifier.weight(1f).height(48.dp),
                            tone = if (active) ClayTone.PRIMARY else ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            onClick = { onUpdateSettings { it.copy(language = lang) } }
                        ) {
                            Text(
                                text = lang.nativeLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (active) Color.White else palette.ink
                            )
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))
                Text("Surface Theme", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    JarvisThemeMode.entries.forEach { mode ->
                        val active = settings.themeMode == mode
                        ClayButtonContainer(
                            modifier = Modifier.weight(1f).height(48.dp),
                            tone = if (active) ClayTone.ESPRESSO else ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            onClick = { onUpdateSettings { it.copy(themeMode = mode) } }
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (active) Color.White else palette.ink
                            )
                        }
                    }
                }
            }
        }

        // Voice Engine & Behavior Toggles
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Voice, Capabilities & Haptics", style = MaterialTheme.typography.titleMedium, color = palette.ink)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    VoiceEnginePreference.entries.forEach { ve ->
                        val active = settings.voiceEngine == ve
                        ClayButtonContainer(
                            modifier = Modifier.weight(1f).height(48.dp),
                            tone = if (active) ClayTone.TEAL else ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            onClick = { onUpdateSettings { it.copy(voiceEngine = ve) } }
                        ) {
                            Text(
                                text = if (ve == VoiceEnginePreference.GEMINI_AI) "Gemini Voice" else "Device TTS",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (active) Color.White else palette.ink
                            )
                        }
                    }
                }

                ClayButtonContainer(
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    tone = ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    onClick = onTestVoice
                ) {
                    Text("Test Live Gemini Voice Speaker", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                }
            }
        }

        // Individual Behavior Toggle Items (compact items guarantee clean scroll-into-view)
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 18.dp)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                SettingsToggleRow("Keep Screen Awake", settings.keepAwake, "settings_toggle_keep_awake") { v ->
                    onUpdateSettings { it.copy(keepAwake = v) }
                }
            }
        }
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 18.dp)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                SettingsToggleRow("Background Live Voice", settings.allTimeBgVoice, "settings_toggle_bg_voice") { v ->
                    onUpdateSettings { it.copy(allTimeBgVoice = v) }
                }
            }
        }
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 18.dp)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                SettingsToggleRow("Google Web Search", settings.webSearchEnabled, "settings_toggle_web_search") { v ->
                    onUpdateSettings { it.copy(webSearchEnabled = v) }
                }
            }
        }
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 18.dp)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                SettingsToggleRow("Android Hardware Tools", settings.hardwareToolsEnabled, "settings_toggle_hardware_tools") { v ->
                    onUpdateSettings { it.copy(hardwareToolsEnabled = v) }
                }
            }
        }
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 18.dp)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                SettingsToggleRow("Long-Term Memory Bank", settings.memoryEnabled, "settings_toggle_memory") { v ->
                    onUpdateSettings { it.copy(memoryEnabled = v) }
                }
            }
        }
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 18.dp)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                SettingsToggleRow("Spoken Chat Replies", settings.spokenRepliesEnabled, "settings_toggle_spoken_replies") { v ->
                    onUpdateSettings { it.copy(spokenRepliesEnabled = v) }
                }
            }
        }
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 18.dp)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                SettingsToggleRow("Auto Screen Vision", settings.autoScreenVisionEnabled, "settings_toggle_auto_vision") { v ->
                    onUpdateSettings { it.copy(autoScreenVisionEnabled = v) }
                }
            }
        }
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 18.dp)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SettingsToggleRow("Tactile Clay Haptics", settings.hapticsEnabled, "settings_toggle_haptics") { v ->
                    onUpdateSettings { it.copy(hapticsEnabled = v) }
                }
                if (settings.hapticsEnabled) {
                    val pct = (settings.hapticsIntensity * 100f).roundToInt().coerceIn(10, 100)
                    Text(
                        text = "Haptics Intensity: $pct% (${JarvisHaptics.labelForIntensity(pct)})",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary
                    )
                    Slider(
                        value = settings.hapticsIntensity,
                        onValueChange = { next ->
                            onUpdateSettings { it.copy(hapticsIntensity = next) }
                        },
                        onValueChangeFinished = {
                            JarvisHaptics.preview(context, (settings.hapticsIntensity * 100f).roundToInt())
                        },
                        valueRange = 0.1f..1.0f
                    )
                }
            }
        }

        // Local PC Companion MCP Bridge Card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.Computer, null, tint = palette.tealAccentText, modifier = Modifier.size(20.dp))
                    Text("Local PC Companion Bridge", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                }
                val pcSubtitle = if (companionStatus.connected) {
                    buildString {
                        append("Online")
                        if (companionStatus.hostname.isNotBlank()) append(" · ${companionStatus.hostname}")
                        if (companionStatus.version.isNotBlank()) append(" (v${companionStatus.version})")
                        append(" · ${companionStatus.toolCount} MCP tools · ${companionStatus.latencyMs}ms")
                        if (companionStatus.activeToolName.isNotBlank()) {
                            append("\nExecuting: ${companionStatus.activeToolName}")
                        }
                    }
                } else {
                    companionStatus.lastError.ifBlank { "Offline · Run jarvis_os_bridge.py on your PC" }
                }
                Text(
                    text = pcSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (companionStatus.connected) palette.tealAccentText else palette.inkMuted
                )
                SettingsToggleRow("Auto-Connect & 15s Heartbeat", settings.pcBridgeAutoConnect) { enabled ->
                    onTogglePcAutoConnect(enabled)
                }
                OutlinedTextField(
                    value = bridgeUrlDraft,
                    onValueChange = { bridgeUrlDraft = it },
                    label = { Text("Bridge URL (e.g. http://192.168.1.10:8765)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = bridgeTokenDraft,
                    onValueChange = { bridgeTokenDraft = it },
                    label = { Text("X-Bridge-Token (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClayButtonContainer(
                        modifier = Modifier.weight(1f).height(48.dp),
                        tone = ClayTone.TEAL,
                        cornerRadius = 14.dp,
                        onClick = { onSavePcBridge(bridgeUrlDraft, bridgeTokenDraft) }
                    ) {
                        Text("Save & Connect", style = MaterialTheme.typography.labelLarge, color = Color.White)
                    }
                    ClayButtonContainer(
                        modifier = Modifier.height(48.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = onTestPcBridge
                    ) {
                        Text("Ping", style = MaterialTheme.typography.labelLarge, color = palette.ink, modifier = Modifier.padding(horizontal = 18.dp))
                    }
                }
            }
        }

        // 1-Tap JSON Backup & Rotating Auto-Backup Vault (SAF + Clipboard + 5 Snapshots)
        item {
            val timeFormatter = remember { SimpleDateFormat("MMM d, hh:mm a", Locale.US) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Auto-Backup Vault (v2 JSON)", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                val lastSavedLabel = if (settings.lastAutoBackupAtMs > 0L) {
                    "Last auto-backup: ${timeFormatter.format(Date(settings.lastAutoBackupAtMs))}"
                } else {
                    "Daily + Edit auto-backup active"
                }
                Text(
                    text = "$lastSavedLabel · ${rotatingSnapshots.size}/5 rotating local snapshots · 100% Web/PWA v2 compatible.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    ClayButtonContainer(
                        modifier = Modifier.weight(1f).height(48.dp).testTag("settings_export_backup"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 14.dp,
                        onClick = onExportBackupFile
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Download, null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Text("Export File", style = MaterialTheme.typography.labelLarge, color = Color.White)
                        }
                    }
                    ClayButtonContainer(
                        modifier = Modifier.weight(1f).height(48.dp).testTag("settings_import_backup"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = onImportBackupFile
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Upload, null, tint = palette.ink, modifier = Modifier.size(18.dp))
                            Text("Restore File", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    ClayButtonContainer(
                        modifier = Modifier.weight(1f).height(48.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = {
                            clipboard.setText(AnnotatedString(onCopyBackupJson()))
                        }
                    ) {
                        Text("Copy JSON", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                    }
                    ClayButtonContainer(
                        modifier = Modifier.weight(1f).height(48.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = {
                            val txt = clipboard.getText()?.text.orEmpty()
                            if (txt.isNotBlank()) onImportBackupJson(txt)
                        }
                    ) {
                        Text("Paste JSON", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                    }
                }

                if (rotatingSnapshots.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text("Recent Rotating Snapshots", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                    rotatingSnapshots.take(5).forEach { snap ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = timeFormatter.format(Date(snap.timestampMs)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.ink
                                )
                                Text(
                                    text = "${(snap.sizeBytes / 1024L).coerceAtLeast(1L)} KB · ${snap.fileName}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.inkMuted
                                )
                            }
                            ClayButtonContainer(
                                modifier = Modifier.height(48.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 12.dp,
                                onClick = { onRestoreSnapshot(snap.fileName) }
                            ) {
                                Text(
                                    text = "Restore",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = palette.tealAccentText,
                                    modifier = Modifier.padding(horizontal = 12.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Permissions & OEM Health Inspector
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.Shield, null, tint = palette.terracottaAccentText, modifier = Modifier.size(20.dp))
                    Text("Permissions & OEM Health", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                }

                PermissionHealthRow("Microphone (Live & Offline Voice)", permissions.recordAudio) {
                    onRequestRuntimePermissions()
                }
                PermissionHealthRow("Camera (CameraX Vision & Torch)", permissions.camera) {
                    onRequestRuntimePermissions()
                }
                PermissionHealthRow("Contacts (Private Vault Sync)", permissions.contacts) {
                    onRequestRuntimePermissions()
                }
                PermissionHealthRow("Phone Calls (Direct Hands-Free Dial)", permissions.callPhone) {
                    onRequestRuntimePermissions()
                }
                PermissionHealthRow("Notifications (Live Service & Alerts)", permissions.notifications) {
                    onRequestRuntimePermissions()
                }
                PermissionHealthRow("Accessibility Automation Service", permissions.accessibilityEnabled) {
                    onOpenSystemSettings("accessibility")
                }
                PermissionHealthRow("Notification Listener (Auto-Pilot)", permissions.notificationListenerEnabled) {
                    onOpenSystemSettings("notification_listener")
                }
                PermissionHealthRow("Draw Over Other Apps", permissions.overlayAllowed) {
                    onOpenSystemSettings("overlay")
                }
                PermissionHealthRow("Modify System Settings (Brightness)", permissions.writeSettingsAllowed) {
                    onOpenSystemSettings("write_settings")
                }
                PermissionHealthRow("Unrestricted Battery Optimization", permissions.batteryOptimizationIgnored) {
                    onOpenSystemSettings("battery")
                }
                PermissionHealthRow("Do Not Disturb Control", permissions.dndPolicyAccess) {
                    onOpenSystemSettings("dnd")
                }
            }
        }

        // System & Hardware Self-Check Diagnostics Card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp)
                    .padding(14.dp)
                    .testTag("settings_diagnostics_card"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Build, null, tint = palette.tealAccentText, modifier = Modifier.size(20.dp))
                        Text("Hardware Self-Check Diagnostics", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                    }
                    if (diagnosticsState.lastRunAtMs > 0L) {
                        val passed = diagnosticsState.probes.count { it.status == DiagnosticStatus.PASS }
                        Text(
                            text = "$passed/${diagnosticsState.probes.size} OK",
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            color = palette.tealAccentText
                        )
                    }
                }
                Text(
                    text = "1-tap 1.5s probe across Microphone RMS, Torch, Accessibility, Jarvis-Dialer AIDL, Vault DB & PC Bridge.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("settings_run_diagnostics_button"),
                        tone = ClayTone.TEAL,
                        cornerRadius = 14.dp,
                        enabled = !diagnosticsState.isRunning,
                        onClick = onRunDiagnostics
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (diagnosticsState.isRunning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White
                                )
                                Text("Testing...", style = MaterialTheme.typography.labelLarge, color = Color.White)
                            } else {
                                Text("Run Self-Diagnostic", style = MaterialTheme.typography.labelLarge, color = Color.White)
                            }
                        }
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("settings_copy_diagnostics_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = {
                            val json = onCopyDiagnosticsReport()
                            if (json.isNotBlank()) clipboard.setText(AnnotatedString(json))
                        }
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        ) {
                            Icon(Icons.Filled.ContentCopy, null, tint = palette.ink, modifier = Modifier.size(16.dp))
                            Text("Copy Report", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                        }
                    }
                }
            }
        }

        items(diagnosticsState.probes, key = { it.id }) { probe ->
            DiagnosticProbeRow(probe = probe)
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun DiagnosticProbeRow(probe: HardwareDiagnosticProbe) {
    val palette = JarvisTheme.clay
    val (pillBg, pillText, pillLabel) = when (probe.status) {
        DiagnosticStatus.PASS -> Triple(palette.successSurface, palette.successInk, "PASS")
        DiagnosticStatus.WARN -> Triple(palette.warningSurface, palette.warningInk, "WARN")
        DiagnosticStatus.FAIL -> Triple(palette.dangerTop.copy(alpha = 0.2f), palette.dangerBottom, "FAIL")
        DiagnosticStatus.RUNNING -> Triple(palette.insetTop, palette.inkSecondary, "RUN")
        DiagnosticStatus.IDLE -> Triple(palette.insetTop, palette.inkMuted, "IDLE")
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clayInset(palette, cornerRadius = 14.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("diagnostic_probe_${probe.id}"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (probe.status) {
                DiagnosticStatus.PASS -> Icon(Icons.Filled.CheckCircle, null, tint = palette.tealAccentText, modifier = Modifier.size(18.dp))
                DiagnosticStatus.WARN -> Icon(Icons.Filled.Warning, null, tint = palette.terracottaAccentText, modifier = Modifier.size(18.dp))
                DiagnosticStatus.FAIL -> Icon(Icons.Filled.Error, null, tint = palette.dangerMid, modifier = Modifier.size(18.dp))
                DiagnosticStatus.RUNNING -> CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = palette.tealAccentText)
                DiagnosticStatus.IDLE -> Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(palette.inkMuted.copy(alpha = 0.45f))
                )
            }
            Column {
                Text(
                    text = probe.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = palette.ink
                )
                Text(
                    text = probe.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary
                )
            }
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(pillBg)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = pillLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = pillText
                )
            }
            if (probe.metricLabel.isNotBlank()) {
                Text(
                    text = probe.metricLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = palette.inkMuted
                )
            }
        }
    }
}

@Composable
private fun SettingsToggleRow(
    label: String,
    checked: Boolean,
    tag: String = "",
    onCheckedChange: (Boolean) -> Unit
) {
    val palette = JarvisTheme.clay
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = palette.ink
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (tag.isNotBlank()) Modifier.testTag(tag) else Modifier
        )
    }
}

@Composable
private fun PermissionHealthRow(
    label: String,
    granted: Boolean,
    onAction: () -> Unit
) {
    val palette = JarvisTheme.clay
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (granted) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                contentDescription = null,
                tint = if (granted) palette.tealAccentText else palette.terracottaAccentText,
                modifier = Modifier.size(18.dp)
            )
            Text(text = label, style = MaterialTheme.typography.bodyMedium, color = palette.ink)
        }
        if (!granted) {
            ClayButtonContainer(
                modifier = Modifier.height(48.dp),
                tone = ClayTone.SOFT,
                cornerRadius = 12.dp,
                onClick = onAction
            ) {
                Text("Enable", style = MaterialTheme.typography.labelLarge, color = palette.ink, modifier = Modifier.padding(horizontal = 12.dp))
            }
        }
    }
}
