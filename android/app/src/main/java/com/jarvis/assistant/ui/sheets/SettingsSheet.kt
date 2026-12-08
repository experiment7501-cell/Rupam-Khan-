package com.jarvis.assistant.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.StopScreenShare
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.SupportAgent
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.BackupSnapshotInfo
import com.jarvis.assistant.data.CallingMode
import com.jarvis.assistant.data.CompanionStatus
import com.jarvis.assistant.data.DevicePermissionsHealth
import com.jarvis.assistant.data.DiagnosticStatus
import com.jarvis.assistant.data.HardwareDiagnosticProbe
import com.jarvis.assistant.data.HardwareDiagnosticsState
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.data.MemoryItem
import com.jarvis.assistant.data.NavigationGuideItem
import com.jarvis.assistant.data.VoiceEnginePreference
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClaySectionLabel
import com.jarvis.assistant.ui.theme.ClaySegmentedBar
import com.jarvis.assistant.ui.theme.ClaySheetHeader
import com.jarvis.assistant.ui.theme.ClaySlider
import com.jarvis.assistant.ui.theme.ClaySwitch
import com.jarvis.assistant.ui.theme.ClayTextField
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisMarkIcon
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySoftSurface
import com.jarvis.assistant.ui.theme.claySurface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private enum class InlineMemoryTab(val label: String) {
    MEMORIES("Memories"),
    NAVIGATION("Navigation")
}

@Composable
fun SettingsSheet(
    settings: JarvisSettings,
    companionStatus: CompanionStatus,
    permissions: DevicePermissionsHealth,
    rotatingSnapshots: List<BackupSnapshotInfo>,
    diagnosticsState: HardwareDiagnosticsState = HardwareDiagnosticsState(),
    apiKeyValidationStatus: String = "",
    isValidatingApiKey: Boolean = false,
    memories: List<MemoryItem> = emptyList(),
    guides: List<NavigationGuideItem> = emptyList(),
    chatsCount: Int = 0,
    contactsCount: Int = 0,
    screenShareActive: Boolean = permissions.screenShareRunning,
    onDismiss: () -> Unit,
    onOpenSubSheet: (ActiveModalSheet) -> Unit,
    onUpdateSettings: ((JarvisSettings) -> JarvisSettings) -> Unit,
    onSetCallingMode: (CallingMode) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onTestVoice: () -> Unit,
    onPreviewVoiceEngine: (VoiceEnginePreference) -> Unit = { onTestVoice() },
    onAddMemory: (String, MemoryCategory, Int) -> Unit = { _, _, _ -> },
    onDeleteMemory: (String) -> Unit = {},
    onAddGuide: (String, String, String) -> Unit = { _, _, _ -> },
    onDeleteGuide: (String) -> Unit = {},
    onToggleScreenShare: (Boolean) -> Unit = {},
    onRequestFullScreenShare: () -> Unit = {},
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
    var showApiKeyPlain by remember { mutableStateOf(false) }
    var bridgeUrlDraft by remember(settings.pcBridgeUrl) { mutableStateOf(settings.pcBridgeUrl) }
    var bridgeTokenDraft by remember(settings.pcBridgeToken) { mutableStateOf(settings.pcBridgeToken) }
    var pcBridgeExpanded by remember {
        mutableStateOf(settings.pcBridgeAutoConnect || companionStatus.connected)
    }

    // Exact v87 collapsible Haptics accordion state
    var hapticsExpanded by remember { mutableStateOf(false) }
    val hapticsChevronRotation by animateFloatAsState(
        targetValue = if (hapticsExpanded) 180f else 0f,
        animationSpec = tween(220),
        label = "hapticsChevron"
    )
    val pcChevronRotation by animateFloatAsState(
        targetValue = if (pcBridgeExpanded) 180f else 0f,
        animationSpec = tween(220),
        label = "pcBridgeChevron"
    )

    // Inline Backup Paste Drawer matching v87 DataBackupRestoreCard
    var showPasteBackupDrawer by remember { mutableStateOf(false) }
    var pasteBackupDraft by remember { mutableStateOf("") }

    // Inline Memory Bank state
    var memoryTab by remember { mutableStateOf(InlineMemoryTab.MEMORIES) }
    var showAddMemoryDrawer by remember { mutableStateOf(false) }
    var memoryFilterCategory by remember { mutableStateOf<MemoryCategory?>(null) }
    var memoryDraft by remember { mutableStateOf("") }
    var memoryCategory by remember { mutableStateOf(MemoryCategory.FACTS) }
    var guideAppDraft by remember { mutableStateOf("") }
    var guideTriggerDraft by remember { mutableStateOf("") }
    var guideStepsDraft by remember { mutableStateOf("") }

    val snapshotFormatter = remember { SimpleDateFormat("MMM d · hh:mm a", Locale.US) }
    val hapticPercent = (settings.hapticsIntensity * 100f).roundToInt().coerceIn(10, 100)
    val hapticLabel = JarvisHaptics.labelForIntensity(hapticPercent)

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_lazy_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Sheet Header matching v87 SettingsSheetContent
        item(key = "settings_header") {
            ClaySheetHeader(
                title = "Settings",
                subtitle = "Assistant capabilities, memory, and device automation",
                onDismiss = onDismiss,
                closeContentDescription = "Close Settings"
            )
        }

        // =====================================================================
        // SECTION 1: DIRECTORY & COMMUNICATION (Exact v87 order)
        // =====================================================================
        item(key = "sec_directory") {
            ClaySectionLabel("Directory & Communication")
        }

        item(key = "directory_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                    .clip(RoundedCornerShape(22.dp))
            ) {
                SettingsNavRow(
                    icon = Icons.Outlined.Group,
                    iconTint = palette.tealAccentText,
                    title = "Contacts",
                    subtitle = "Synced contacts, nicknames & spoken aliases",
                    onClick = { onOpenSubSheet(ActiveModalSheet.CONTACTS) }
                )
                HorizontalDivider(
                    thickness = 0.8.dp,
                    color = palette.divider,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
                SettingsNavRow(
                    icon = Icons.Outlined.SupportAgent,
                    iconTint = palette.terracottaAccentText,
                    title = "Autonomous Communication",
                    subtitle = "Auto-answer calls, smart replies & audio vault",
                    onClick = { onOpenSubSheet(ActiveModalSheet.AUTONOMOUS_COMM) }
                )
            }
        }

        // =====================================================================
        // SECTION 2: PREFERENCES (Exact v87 order — Theme stays in Top Header)
        // =====================================================================
        item(key = "sec_preferences") {
            ClaySectionLabel("Preferences")
        }

        item(key = "preferences_language_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clayInset(palette, cornerRadius = 11.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Translate,
                            contentDescription = null,
                            tint = palette.tealAccentText,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Assistant Language",
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp),
                            color = palette.ink
                        )
                        Text(
                            text = "Locked strictly to ${settings.language.displayLabel}",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = palette.inkMuted
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val langButtons = listOf(
                        AssistantLanguage.HINGLISH to "Hinglish",
                        AssistantLanguage.BENGLISH to "Benglish",
                        AssistantLanguage.ENGLISH to "English"
                    )
                    langButtons.forEach { (lang, shortLabel) ->
                        val selected = settings.language == lang
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                            tone = if (selected) ClayTone.TEAL else ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            enforceMinTouchTarget = false,
                            onClick = { onUpdateSettings { it.copy(language = lang) } }
                        ) {
                            Text(
                                text = shortLabel,
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                                color = if (selected) Color.White else palette.ink,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        item(key = "preferences_core_toggles_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SettingsToggleRow(
                    label = "All-Time Background Voice",
                    subtitle = "Stay ready for live voice across screens",
                    checked = settings.allTimeBgVoice,
                    tag = "settings_toggle_bg_voice",
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(allTimeBgVoice = checked) } }
                )
                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                SettingsToggleRow(
                    label = "Keep Screen Awake",
                    subtitle = "Prevent display sleep during active sessions",
                    checked = settings.keepAwake,
                    tag = "settings_toggle_keep_awake",
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(keepAwake = checked) } }
                )
                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                SettingsToggleRow(
                    label = "Web Search",
                    subtitle = "Ground answers with live Google Search",
                    checked = settings.webSearchEnabled,
                    tag = "settings_toggle_web_search",
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(webSearchEnabled = checked) } }
                )
                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                SettingsToggleRow(
                    label = "Device Automation",
                    subtitle = "Control apps, torch, alarms, calls & device settings",
                    checked = settings.hardwareToolsEnabled,
                    tag = "settings_toggle_hardware_tools",
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(hardwareToolsEnabled = checked) } }
                )
            }
        }

        item(key = "preferences_intelligence_toggles_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SettingsToggleRow(
                    label = "Memory",
                    subtitle = "Remember preferences, habits & facts locally",
                    checked = settings.memoryEnabled,
                    tag = "settings_toggle_memory",
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(memoryEnabled = checked) } }
                )
                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                SettingsToggleRow(
                    label = "Spoken Replies",
                    subtitle = "Read assistant answers aloud automatically",
                    checked = settings.spokenRepliesEnabled,
                    tag = "settings_toggle_spoken_replies",
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(spokenRepliesEnabled = checked) } }
                )
                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                // Exact v87 Collapsible Haptics Accordion Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            JarvisHaptics.perform(context, HapticStyle.LIGHT)
                            hapticsExpanded = !hapticsExpanded
                        }
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        Text(
                            text = "Haptics",
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = palette.ink
                        )
                        Text(
                            text = if (settings.hapticsEnabled) {
                                "Vibration intensity · $hapticPercent% ($hapticLabel)"
                            } else {
                                "Off · Tap to adjust vibration"
                            },
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = palette.inkMuted
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ClaySwitch(
                            checked = settings.hapticsEnabled,
                            onCheckedChange = { checked ->
                                onUpdateSettings { it.copy(hapticsEnabled = checked) }
                                if (checked) hapticsExpanded = true
                            },
                            modifier = Modifier.testTag("settings_toggle_haptics")
                        )
                        Icon(
                            imageVector = Icons.Filled.ExpandMore,
                            contentDescription = if (hapticsExpanded) "Collapse Haptics" else "Expand Haptics",
                            tint = palette.inkMuted,
                            modifier = Modifier
                                .size(20.dp)
                                .rotate(hapticsChevronRotation)
                        )
                    }
                }

                AnimatedVisibility(visible = hapticsExpanded && settings.hapticsEnabled) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 16.dp)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Vibration intensity",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                color = palette.inkSecondary
                            )
                            Text(
                                text = "$hapticPercent% · $hapticLabel",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 12.sp
                                ),
                                color = palette.tealAccentText
                            )
                        }

                        ClaySlider(
                            value = settings.hapticsIntensity,
                            onValueChange = { next ->
                                // Snap to 5% increments (10..100) matching v87 step={5}
                                val pct = (((next * 100f) / 5f).roundToInt() * 5).coerceIn(10, 100)
                                val snapped = pct / 100f
                                onUpdateSettings { it.copy(hapticsIntensity = snapped) }
                                JarvisHaptics.preview(context, pct)
                            },
                            valueRange = 0.10f..1.00f,
                            accentTone = ClayTone.TEAL
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // Exact v87 preset values: Gentle (15%), Balanced (55%), Strong (100%)
                            val presets = listOf(
                                Triple("Gentle", 15, 0.15f),
                                Triple("Balanced", 55, 0.55f),
                                Triple("Strong", 100, 1.00f)
                            )
                            presets.forEach { (presetLabel, pct, value) ->
                                val active = kotlin.math.abs(hapticPercent - pct) <= 5
                                ClayButtonContainer(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(34.dp),
                                    tone = if (active) ClayTone.TEAL else ClayTone.SOFT,
                                    cornerRadius = 11.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = {
                                        onUpdateSettings { it.copy(hapticsIntensity = value) }
                                        JarvisHaptics.preview(context, pct)
                                    }
                                ) {
                                    Text(
                                        text = presetLabel,
                                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                                        color = if (active) Color.White else palette.ink
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // =====================================================================
        // SECTION 3: VOICE (Exact v87 VoiceEngineCard parity)
        // =====================================================================
        item(key = "sec_voice") {
            ClaySectionLabel("Voice")
        }

        item(key = "voice_engine_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Voice Engine",
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                            color = palette.ink
                        )
                        Text(
                            text = "Choose how JARVIS speaks",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = palette.inkMuted
                        )
                    }
                    ClayButtonContainer(
                        modifier = Modifier.height(38.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 13.dp,
                        enforceMinTouchTarget = false,
                        onClick = { onPreviewVoiceEngine(settings.voiceEngine) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.VolumeUp,
                                contentDescription = null,
                                tint = palette.tealAccentText,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Preview",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                color = palette.ink
                            )
                        }
                    }
                }

                VoiceEnginePreference.entries.forEach { engine ->
                    val selected = settings.voiceEngine == engine
                    val engineIcon = when (engine) {
                        VoiceEnginePreference.GEMINI_AI -> Icons.Filled.AutoAwesome
                        VoiceEnginePreference.OFFLINE_NEURAL -> Icons.Filled.GraphicEq
                        VoiceEnginePreference.DEVICE_TTS -> Icons.Filled.RecordVoiceOver
                    }
                    // Exact v87 VoiceEngineCard: selected item uses recessed clayInset + teal icon tile + teal check
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (selected) {
                                    Modifier.clayInset(palette, cornerRadius = 16.dp)
                                } else {
                                    Modifier.claySoftSurface(palette, cornerRadius = 16.dp)
                                }
                            )
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                onUpdateSettings { it.copy(voiceEngine = engine) }
                            }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clayIconTile(
                                    palette = palette,
                                    tone = if (selected) ClayTone.TEAL else ClayTone.SOFT,
                                    cornerRadius = 12.dp,
                                    lipDp = 2.dp
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = engineIcon,
                                contentDescription = null,
                                tint = if (selected) Color.White else palette.inkSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = engine.label,
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 13.5.sp),
                                color = palette.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = engine.subtitle,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                color = palette.inkMuted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (selected) {
                            Icon(
                                imageVector = Icons.Filled.CheckCircle,
                                contentDescription = "Selected",
                                tint = palette.tealAccentText,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }

        // =====================================================================
        // SECTION 4: MEMORY (Exact v87 Inline MemoryBankCard)
        // =====================================================================
        item(key = "sec_memory") {
            ClaySectionLabel("Memory")
        }

        item(key = "inline_memory_bank_card") {
            val filteredMemories = remember(memories, memoryFilterCategory) {
                if (memoryFilterCategory == null) memories
                else memories.filter { it.category == memoryFilterCategory }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clayInset(palette, cornerRadius = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Psychology,
                                contentDescription = null,
                                tint = palette.terracottaAccentText,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "Memory Bank",
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                                color = palette.ink
                            )
                            Text(
                                text = "${memories.size} memories · ${guides.size} guides",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.5.sp
                                ),
                                color = palette.inkMuted
                            )
                        }
                    }
                    ClayButtonContainer(
                        modifier = Modifier.height(36.dp),
                        tone = if (showAddMemoryDrawer) ClayTone.SOFT else ClayTone.PRIMARY,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = { showAddMemoryDrawer = !showAddMemoryDrawer }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (showAddMemoryDrawer) Icons.Filled.Close else Icons.Filled.Add,
                                contentDescription = null,
                                tint = if (showAddMemoryDrawer) palette.ink else Color.White,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = if (showAddMemoryDrawer) "Close" else "Add",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                color = if (showAddMemoryDrawer) palette.ink else Color.White
                            )
                        }
                    }
                }

                ClaySegmentedBar(
                    items = InlineMemoryTab.entries,
                    selected = memoryTab,
                    onSelect = { memoryTab = it },
                    labelProvider = { tab ->
                        when (tab) {
                            InlineMemoryTab.MEMORIES -> "Memories (${memories.size})"
                            InlineMemoryTab.NAVIGATION -> "Navigation (${guides.size})"
                        }
                    }
                )

                // Category filter strip matching v87 MemoryBankCard
                if (memoryTab == InlineMemoryTab.MEMORIES && memories.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val filterOptions: List<Pair<MemoryCategory?, String>> = listOf(
                            null to "All",
                            MemoryCategory.USER_PROFILE to "Profile",
                            MemoryCategory.PREFERENCES to "Prefs",
                            MemoryCategory.FACTS to "Facts"
                        )
                        filterOptions.forEach { (cat, label) ->
                            val selected = memoryFilterCategory == cat
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(30.dp),
                                tone = if (selected) ClayTone.TEAL else ClayTone.SOFT,
                                cornerRadius = 10.dp,
                                enforceMinTouchTarget = false,
                                onClick = { memoryFilterCategory = cat }
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                    color = if (selected) Color.White else palette.ink,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = showAddMemoryDrawer) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 16.dp)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (memoryTab == InlineMemoryTab.MEMORIES) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    MemoryCategory.USER_PROFILE,
                                    MemoryCategory.PREFERENCES,
                                    MemoryCategory.HABITS_ROUTINES,
                                    MemoryCategory.FACTS
                                ).forEach { cat ->
                                    val active = memoryCategory == cat
                                    ClayButtonContainer(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(32.dp),
                                        tone = if (active) ClayTone.TEAL else ClayTone.SOFT,
                                        cornerRadius = 10.dp,
                                        enforceMinTouchTarget = false,
                                        onClick = { memoryCategory = cat }
                                    ) {
                                        Text(
                                            text = cat.label,
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                            color = if (active) Color.White else palette.ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            ClayTextField(
                                value = memoryDraft,
                                onValueChange = { memoryDraft = it },
                                placeholder = "Teach JARVIS a personal fact or preference...",
                                singleLine = false,
                                maxLines = 3
                            )
                            ClayButtonContainer(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(42.dp),
                                tone = ClayTone.PRIMARY,
                                cornerRadius = 13.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    if (memoryDraft.isNotBlank()) {
                                        onAddMemory(memoryDraft.trim(), memoryCategory, 3)
                                        memoryDraft = ""
                                        showAddMemoryDrawer = false
                                    }
                                }
                            ) {
                                Text(
                                    text = "Save to Memory Bank",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color.White
                                )
                            }
                        } else {
                            ClayTextField(
                                value = guideAppDraft,
                                onValueChange = { guideAppDraft = it },
                                placeholder = "App name (e.g. WhatsApp, Spotify)"
                            )
                            ClayTextField(
                                value = guideTriggerDraft,
                                onValueChange = { guideTriggerDraft = it },
                                placeholder = "Spoken trigger (e.g. Play focus music)"
                            )
                            ClayTextField(
                                value = guideStepsDraft,
                                onValueChange = { guideStepsDraft = it },
                                placeholder = "Step-by-step screen navigation instructions",
                                singleLine = false,
                                maxLines = 3
                            )
                            ClayButtonContainer(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(42.dp),
                                tone = ClayTone.PRIMARY,
                                cornerRadius = 13.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    if (guideAppDraft.isNotBlank() && guideStepsDraft.isNotBlank()) {
                                        onAddGuide(
                                            guideAppDraft.trim(),
                                            guideTriggerDraft.trim().ifBlank { guideAppDraft.trim() },
                                            guideStepsDraft.trim()
                                        )
                                        guideAppDraft = ""
                                        guideTriggerDraft = ""
                                        guideStepsDraft = ""
                                        showAddMemoryDrawer = false
                                    }
                                }
                            ) {
                                Text(
                                    text = "Save Navigation Guide",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color.White
                                )
                            }
                        }
                    }
                }

                if (memoryTab == InlineMemoryTab.MEMORIES && filteredMemories.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 15.dp)
                            .padding(horizontal = 14.dp, vertical = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No saved memories yet. Tap + Add or ask JARVIS to remember anything.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                } else if (memoryTab == InlineMemoryTab.NAVIGATION && guides.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 15.dp)
                            .padding(horizontal = 14.dp, vertical = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No navigation guides yet. Teach JARVIS custom app workflows.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (memoryTab == InlineMemoryTab.MEMORIES) {
                            filteredMemories.take(3).forEach { mem ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clayInset(palette, cornerRadius = 13.dp)
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = mem.category.label.uppercase(),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 9.5.sp
                                        ),
                                        color = palette.tealAccentText
                                    )
                                    Text(
                                        text = mem.fact,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                                onDeleteMemory(mem.id)
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.DeleteOutline,
                                            contentDescription = "Delete memory",
                                            tint = palette.inkMuted,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        } else {
                            guides.take(3).forEach { guide ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clayInset(palette, cornerRadius = 13.dp)
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = guide.appName,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = palette.terracottaAccentText
                                    )
                                    Text(
                                        text = guide.trigger,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                                onDeleteGuide(guide.id)
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.DeleteOutline,
                                            contentDescription = "Delete guide",
                                            tint = palette.inkMuted,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                ClayButtonContainer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp),
                    tone = ClayTone.SOFT,
                    cornerRadius = 13.dp,
                    enforceMinTouchTarget = false,
                    onClick = { onOpenSubSheet(ActiveModalSheet.MEMORY_AND_GUIDES) }
                ) {
                    Text(
                        text = "Manage Full Memory Bank",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                        color = palette.ink
                    )
                }
            }
        }

        // =====================================================================
        // SECTION 5: SYSTEM & API
        // =====================================================================
        item(key = "sec_system_api") {
            ClaySectionLabel("System & API")
        }

        // 5A. Exact v87 Permission & OEM Health Manager (MobileAutomationBridgeCard parity)
        item(key = "permissions_health_card") {
            val coreCount = permissions.coreGrantedCount
            val allCoreGranted = coreCount == 4
            val runtimeGranted = permissions.recordAudio && permissions.camera &&
                permissions.contacts && permissions.callPhone
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clayInset(palette, cornerRadius = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Shield,
                                contentDescription = null,
                                tint = palette.tealAccentText,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "Permission & OEM Health Manager",
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp),
                                color = palette.ink
                            )
                            Text(
                                text = "${permissions.oemSkin} · Keep voice, vision & automation reliable",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                color = palette.inkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (allCoreGranted) palette.tealMid.copy(alpha = 0.16f)
                                else palette.terracottaMid.copy(alpha = 0.14f)
                            )
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "$coreCount/4",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp
                            ),
                            color = if (allCoreGranted) palette.tealAccentText else palette.terracottaAccentText
                        )
                    }
                }

                // Inset Well 1: Live Screen Share + Auto Screen Vision in Live Call (exact v87 grouping)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 16.dp)
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = if (screenShareActive) Icons.Filled.ScreenShare else Icons.Filled.StopScreenShare,
                                contentDescription = null,
                                tint = if (screenShareActive) palette.tealAccentText else palette.inkMuted,
                                modifier = Modifier.size(18.dp)
                            )
                            Column {
                                Text(
                                    text = "Live Screen Share",
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = palette.ink
                                )
                                Text(
                                    text = if (screenShareActive) {
                                        "Active · Streaming visual context"
                                    } else {
                                        "Share screen with JARVIS on demand"
                                    },
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                    color = if (screenShareActive) palette.tealAccentText else palette.inkMuted
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ClayButtonContainer(
                                modifier = Modifier.height(34.dp),
                                tone = if (screenShareActive) ClayTone.DANGER else ClayTone.TEAL,
                                cornerRadius = 10.dp,
                                enforceMinTouchTarget = false,
                                onClick = { onToggleScreenShare(!screenShareActive) }
                            ) {
                                Text(
                                    text = if (screenShareActive) "Stop" else "Start",
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 10.dp)
                                )
                            }
                            ClayButtonContainer(
                                modifier = Modifier.height(34.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 10.dp,
                                enforceMinTouchTarget = false,
                                onClick = onRequestFullScreenShare
                            ) {
                                Text(
                                    text = "Full",
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
                                    color = palette.ink,
                                    modifier = Modifier.padding(horizontal = 10.dp)
                                )
                            }
                        }
                    }

                    HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                    // Preserves exact testTag `settings_toggle_auto_vision` inside v87 Permission Manager
                    SettingsToggleRow(
                        label = "Auto Screen Vision in Live Call",
                        subtitle = "Automatically share active screen context during Voice Calls",
                        checked = settings.autoScreenVisionEnabled,
                        tag = "settings_toggle_auto_vision",
                        onCheckedChange = { checked ->
                            onUpdateSettings { it.copy(autoScreenVisionEnabled = checked) }
                        }
                    )
                }

                // Inset Well 2: Core 4 Permissions + OEM Background Autostart (exact v87 rows)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 16.dp)
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    PermissionHealthRow(
                        label = "Screen Control & Vision",
                        granted = permissions.accessibilityEnabled,
                        actionLabel = "Enable",
                        primaryAction = true,
                        onAction = { onOpenSystemSettings("accessibility") }
                    )
                    HorizontalDivider(thickness = 0.8.dp, color = palette.divider)
                    PermissionHealthRow(
                        label = "Display Over Other Apps",
                        granted = permissions.overlayAllowed,
                        actionLabel = "Allow",
                        onAction = { onOpenSystemSettings("overlay") }
                    )
                    HorizontalDivider(thickness = 0.8.dp, color = palette.divider)
                    PermissionHealthRow(
                        label = "Modify System Settings",
                        granted = permissions.writeSettingsAllowed,
                        actionLabel = "Allow",
                        onAction = { onOpenSystemSettings("write_settings") }
                    )
                    HorizontalDivider(thickness = 0.8.dp, color = palette.divider)
                    PermissionHealthRow(
                        label = "Unrestricted Battery",
                        granted = permissions.batteryOptimizationIgnored,
                        actionLabel = "Allow",
                        onAction = { onOpenSystemSettings("battery") }
                    )
                    HorizontalDivider(thickness = 0.8.dp, color = palette.divider)
                    PermissionHealthRow(
                        label = "OEM Background Autostart (${permissions.oemSkin})",
                        granted = false,
                        actionLabel = "Configure",
                        onAction = { onOpenSystemSettings("oem_autostart") }
                    )
                    if (!runtimeGranted) {
                        HorizontalDivider(thickness = 0.8.dp, color = palette.divider)
                        PermissionHealthRow(
                            label = "Mic, Camera, Phone & Contacts",
                            granted = false,
                            actionLabel = "Allow",
                            onAction = onRequestRuntimePermissions
                        )
                    }
                }
            }
        }

        // 5B. Gemini API Key Card (Exact v87 badge: Direct Key / Default)
        item(key = "gemini_api_key_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clayIconTile(palette = palette, tone = ClayTone.PRIMARY, cornerRadius = 19.dp, lipDp = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Key,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Gemini API Key",
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                            color = palette.ink
                        )
                        Text(
                            text = "Stored locally on this device",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = palette.inkMuted
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (settings.hasGeminiApiKey) palette.tealMid.copy(alpha = 0.14f)
                                else palette.insetTop
                            )
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (settings.hasGeminiApiKey) "Direct Key" else "Default",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 10.5.sp
                            ),
                            color = if (settings.hasGeminiApiKey) palette.tealAccentText else palette.inkMuted
                        )
                    }
                }

                ClayTextField(
                    value = apiKeyDraft,
                    onValueChange = { apiKeyDraft = it },
                    placeholder = "AIzaSy...",
                    inputTestTag = "settings_api_key_input",
                    monospace = true,
                    visualTransformation = if (showApiKeyPlain) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailing = {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .clickable { showApiKeyPlain = !showApiKeyPlain },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (showApiKeyPlain) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (showApiKeyPlain) "Hide API Key" else "Show API Key",
                                tint = palette.inkMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                )

                if (apiKeyValidationStatus.isNotBlank()) {
                    Text(
                        text = apiKeyValidationStatus,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = if (apiKeyValidationStatus.contains("valid", ignoreCase = true) ||
                            apiKeyValidationStatus.contains("saved", ignoreCase = true)
                        ) {
                            palette.tealAccentText
                        } else {
                            palette.terracottaAccentText
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .testTag("settings_save_api_key"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 15.dp,
                        enabled = !isValidatingApiKey,
                        onClick = { onSaveApiKey(apiKeyDraft.trim()) }
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isValidatingApiKey) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White
                                )
                            }
                            Text(
                                text = if (isValidatingApiKey) "Validating..." else "Save Key",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White
                            )
                        }
                    }

                    ClayButtonContainer(
                        modifier = Modifier.height(46.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 15.dp,
                        onClick = {
                            apiKeyDraft = ""
                            onSaveApiKey("")
                        }
                    ) {
                        Text(
                            text = "Clear",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.ink,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                }
            }
        }

        // 5C. Backup & Restore Data (Exact v87 counters + APK Safe pill + Paste Drawer)
        item(key = "backup_restore_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Backup & Restore Data",
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                            color = palette.ink
                        )
                        Text(
                            text = "${memories.size} memories · $chatsCount chats · $contactsCount saved contacts",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp
                            ),
                            color = palette.inkMuted
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.tealMid.copy(alpha = 0.14f))
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "APK Safe",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 10.5.sp
                            ),
                            color = palette.tealAccentText
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .testTag("settings_export_backup"),
                        tone = ClayTone.TEAL,
                        cornerRadius = 14.dp,
                        onClick = onExportBackupFile
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Filled.Download, null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Text(
                                text = "Export Backup",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                color = Color.White,
                                maxLines = 1
                            )
                        }
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = {
                            val json = onCopyBackupJson()
                            if (json.isNotBlank()) clipboard.setText(AnnotatedString(json))
                        }
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Filled.ContentCopy, null, tint = palette.ink, modifier = Modifier.size(15.dp))
                            Text(
                                text = "Copy Backup",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                color = palette.ink,
                                maxLines = 1
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .testTag("settings_import_backup"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = onImportBackupFile
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Filled.Upload, null, tint = palette.ink, modifier = Modifier.size(16.dp))
                            Text(
                                text = "Restore File",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                color = palette.ink,
                                maxLines = 1
                            )
                        }
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        tone = if (showPasteBackupDrawer) ClayTone.TEAL else ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = {
                            val clipText = clipboard.getText()?.text.orEmpty()
                            if (!showPasteBackupDrawer && clipText.trim().startsWith("{")) {
                                pasteBackupDraft = clipText
                            }
                            showPasteBackupDrawer = !showPasteBackupDrawer
                        }
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentPaste,
                                contentDescription = null,
                                tint = if (showPasteBackupDrawer) Color.White else palette.ink,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Paste Backup",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                color = if (showPasteBackupDrawer) Color.White else palette.ink,
                                maxLines = 1
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = showPasteBackupDrawer) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 15.dp)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ClayTextField(
                            value = pasteBackupDraft,
                            onValueChange = { pasteBackupDraft = it },
                            placeholder = "Paste JARVIS backup JSON here...",
                            monospace = true,
                            singleLine = false,
                            maxLines = 4
                        )
                        ClayButtonContainer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(40.dp),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 12.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                if (pasteBackupDraft.isNotBlank()) {
                                    onImportBackupJson(pasteBackupDraft.trim())
                                    pasteBackupDraft = ""
                                    showPasteBackupDrawer = false
                                }
                            }
                        ) {
                            Text(
                                text = "Restore Pasted Backup",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White
                            )
                        }
                    }
                }

                if (rotatingSnapshots.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Rotating Local Snapshots",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.inkMuted
                        )
                        rotatingSnapshots.take(3).forEach { snap ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clayInset(palette, cornerRadius = 13.dp)
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = snap.fileName,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 11.5.sp
                                        ),
                                        color = palette.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${snapshotFormatter.format(Date(snap.timestampMs))} · ${(snap.sizeBytes / 1024).coerceAtLeast(1)} KB",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.inkMuted
                                    )
                                }
                                ClayButtonContainer(
                                    modifier = Modifier.height(34.dp),
                                    tone = ClayTone.SOFT,
                                    cornerRadius = 10.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = { onRestoreSnapshot(snap.fileName) }
                                ) {
                                    Text(
                                        text = "Restore",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = palette.tealAccentText,
                                        modifier = Modifier.padding(horizontal = 10.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5D. Native Calling Mode Card (Retained under System & API per confirmed Decision 1 & Gates 3/4)
        item(key = "calling_mode_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 4.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Calling Mode",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp),
                    color = palette.ink
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val isFullAi = settings.callingMode == CallingMode.FULL_AI_ASSISTANT
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("calling_mode_full_ai"),
                        tone = if (isFullAi) ClayTone.TEAL else ClayTone.SOFT,
                        cornerRadius = 15.dp,
                        onClick = { onSetCallingMode(CallingMode.FULL_AI_ASSISTANT) }
                    ) {
                        Text(
                            text = "Full AI Assistant",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                            color = if (isFullAi) Color.White else palette.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("calling_mode_smart_dial"),
                        tone = if (!isFullAi) ClayTone.TEAL else ClayTone.SOFT,
                        cornerRadius = 15.dp,
                        onClick = { onSetCallingMode(CallingMode.SMART_DIAL_AND_ANNOUNCE) }
                    ) {
                        Text(
                            text = "Smart Dial",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                            color = if (!isFullAi) Color.White else palette.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                    }
                }
                Text(
                    text = settings.callingMode.subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = palette.inkMuted
                )
            }
        }

        // 5E. Hardware Self-Check Diagnostics Card (Retained under System & API per confirmed Decisions 1 & 2)
        item(key = "diagnostics_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                    .padding(16.dp)
                    .testTag("settings_diagnostics_card"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Filled.Build, null, tint = palette.tealAccentText, modifier = Modifier.size(19.dp))
                        Text(
                            text = "Hardware Self-Check Diagnostics",
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp),
                            color = palette.ink
                        )
                    }
                    if (diagnosticsState.lastRunAtMs > 0L) {
                        val passed = diagnosticsState.probes.count { it.status == DiagnosticStatus.PASS }
                        Text(
                            text = "$passed/${diagnosticsState.probes.size} OK",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 12.sp
                            ),
                            color = palette.tealAccentText
                        )
                    }
                }
                Text(
                    text = "1-tap 1.5s probe across Microphone RMS, Torch, Accessibility, Jarvis-Dialer AIDL, Vault DB & PC Bridge.",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = palette.inkMuted
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .testTag("settings_run_diagnostics_button"),
                        tone = ClayTone.TEAL,
                        cornerRadius = 14.dp,
                        enabled = !diagnosticsState.isRunning,
                        onClick = onRunDiagnostics
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (diagnosticsState.isRunning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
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
                            .height(46.dp)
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
                            Icon(Icons.Filled.ContentCopy, null, tint = palette.ink, modifier = Modifier.size(15.dp))
                            Text("Copy Report", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                        }
                    }
                }
            }
        }

        items(diagnosticsState.probes, key = { it.id }) { probe ->
            DiagnosticProbeRow(probe = probe)
        }

        // =====================================================================
        // SECTION 6: DESKTOP COMPANION (Exact v87 Collapsible Remote PC Bridge Card)
        // =====================================================================
        item(key = "sec_desktop") {
            ClaySectionLabel("Desktop Companion")
        }

        item(key = "desktop_companion_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            JarvisHaptics.perform(context, HapticStyle.LIGHT)
                            pcBridgeExpanded = !pcBridgeExpanded
                        },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clayInset(palette, cornerRadius = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Computer,
                                contentDescription = null,
                                tint = if (companionStatus.connected) palette.tealAccentText else palette.inkSecondary,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "Remote PC Bridge",
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                                color = palette.ink
                            )
                            Text(
                                text = if (companionStatus.connected) {
                                    "Connected · ${companionStatus.hostname.ifBlank { companionStatus.url }}"
                                } else {
                                    "Control your desktop apps & terminal remotely"
                                },
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = if (companionStatus.connected) palette.tealAccentText else palette.inkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.Filled.ExpandMore,
                        contentDescription = if (pcBridgeExpanded) "Collapse" else "Expand",
                        tint = palette.inkMuted,
                        modifier = Modifier
                            .size(20.dp)
                            .rotate(pcChevronRotation)
                    )
                }

                AnimatedVisibility(visible = pcBridgeExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        HorizontalDivider(thickness = 0.8.dp, color = palette.divider)
                        ClayTextField(
                            value = bridgeUrlDraft,
                            onValueChange = { bridgeUrlDraft = it },
                            placeholder = "http://192.168.1.10:8765",
                            monospace = true
                        )
                        ClayTextField(
                            value = bridgeTokenDraft,
                            onValueChange = { bridgeTokenDraft = it },
                            placeholder = "Bridge pairing token (optional)",
                            monospace = true
                        )
                        SettingsToggleRow(
                            label = "Auto-Connect on Launch",
                            subtitle = "Keep desktop bridge synchronized automatically",
                            checked = settings.pcBridgeAutoConnect,
                            onCheckedChange = onTogglePcAutoConnect
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 14.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    onSavePcBridge(bridgeUrlDraft.trim(), bridgeTokenDraft.trim())
                                }
                            ) {
                                Text("Save", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                            }
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                                tone = ClayTone.TEAL,
                                cornerRadius = 14.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    onSavePcBridge(bridgeUrlDraft.trim(), bridgeTokenDraft.trim())
                                    onTestPcBridge()
                                }
                            ) {
                                Text(
                                    text = if (companionStatus.checking) "Testing..." else "Test Bridge",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            }
        }

        // =====================================================================
        // SECTION 7: ABOUT (Exact v87 Official Card & Attribution Copy)
        // =====================================================================
        item(key = "sec_about") {
            ClaySectionLabel("About")
        }

        item(key = "about_card") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 4.dp)
                    .padding(16.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clayIconTile(palette = palette, tone = ClayTone.TEAL, cornerRadius = 21.dp, lipDp = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    JarvisMarkIcon(size = 22.dp, tint = Color(0xFFFFFDF9))
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "JARVIS AI Assistant",
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                            color = palette.ink
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(palette.tealMid.copy(alpha = 0.14f))
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "Official",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp
                                ),
                                color = palette.tealAccentText
                            )
                        }
                    }
                    Text(
                        text = "Created by Rupam Khan. Continuously updated and upgraded by Rupam Khan with new intelligence, voice fluency, and automation capabilities.",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                        color = palette.inkMuted
                    )
                }
            }
        }

        item(key = "settings_bottom_spacer") {
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                JarvisHaptics.perform(context, HapticStyle.LIGHT)
                onClick()
            }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clayInset(palette, cornerRadius = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(19.dp)
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp),
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = palette.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = palette.inkMuted,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun SettingsToggleRow(
    label: String,
    subtitle: String = "",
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
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = palette.ink
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    color = palette.inkMuted
                )
            }
        }
        ClaySwitch(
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
    actionLabel: String = "Allow",
    primaryAction: Boolean = false,
    onAction: () -> Unit
) {
    val palette = JarvisTheme.clay
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (granted) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                contentDescription = null,
                tint = if (granted) palette.tealAccentText else palette.terracottaAccentText,
                modifier = Modifier.size(17.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                color = palette.ink
            )
        }
        if (granted) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(palette.tealMid.copy(alpha = 0.14f))
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "Granted",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.tealAccentText
                )
            }
        } else {
            ClayButtonContainer(
                modifier = Modifier.height(34.dp),
                tone = if (primaryAction) ClayTone.PRIMARY else ClayTone.SOFT,
                cornerRadius = 11.dp,
                enforceMinTouchTarget = false,
                onClick = onAction
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                    color = if (primaryAction) Color.White else palette.terracottaAccentText,
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
            }
        }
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
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontFeatureSettings = "tnum"
                    ),
                    color = palette.inkMuted
                )
            }
        }
    }
}
