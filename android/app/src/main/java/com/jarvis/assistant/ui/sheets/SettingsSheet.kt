package com.jarvis.assistant.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Laptop
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.StopScreenShare
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.MarkUnreadChatAlt
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.SupportAgent
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jarvis.assistant.automation.AccessibilityHealthState
import com.jarvis.assistant.automation.AccessibilityServiceHealth
import com.jarvis.assistant.autoreply.JarvisNotificationListenerService
import com.jarvis.assistant.companion.ExportedBridgeFile
import com.jarvis.assistant.companion.PcBridgeInstallerGenerator
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.CompanionStatus
import com.jarvis.assistant.data.DevicePermissionsHealth
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.data.MemoryItem
import com.jarvis.assistant.data.NavigationGuideItem
import com.jarvis.assistant.data.VoiceEnginePreference
import kotlinx.coroutines.delay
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
import com.jarvis.assistant.ui.theme.clayTactileClickable
import kotlin.math.roundToInt

private enum class InlineMemoryTab(val label: String) {
    MEMORIES("Memories"),
    NAVIGATION("Navigation")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsSheet(
    settings: JarvisSettings,
    companionStatus: CompanionStatus,
    permissions: DevicePermissionsHealth,
    apiKeyValidationStatus: String = "",
    isValidatingApiKey: Boolean = false,
    memories: List<MemoryItem> = emptyList(),
    guides: List<NavigationGuideItem> = emptyList(),
    chatsCount: Int = 0,
    contactsCount: Int = 0,
    screenShareActive: Boolean = permissions.screenShareRunning,
    lastExportedBridgeFile: ExportedBridgeFile? = null,
    onDismiss: () -> Unit,
    onOpenSubSheet: (ActiveModalSheet) -> Unit,
    onUpdateSettings: ((JarvisSettings) -> JarvisSettings) -> Unit,
    onToggleAllTimeBgVoice: (Boolean) -> Unit = { checked ->
        onUpdateSettings { it.copy(allTimeBgVoice = checked) }
    },
    onSaveApiKey: (String) -> Unit,
    onTestVoice: () -> Unit,
    onPreviewVoiceEngine: (VoiceEnginePreference) -> Unit = { onTestVoice() },
    onSelectVoiceEngine: (VoiceEnginePreference) -> Unit = { engine ->
        onUpdateSettings { it.copy(voiceEngine = engine) }
    },
    onAddMemory: (String, MemoryCategory, Int) -> Unit = { _, _, _ -> },
    onUpdateMemory: (String, String, MemoryCategory, Int) -> Unit = { _, _, _, _ -> },
    onDeleteMemory: (String) -> Unit = {},
    onClearAllMemories: () -> Unit = {},
    onAddGuide: (String, String, String) -> Unit = { _, _, _ -> },
    onUpdateGuide: (String, String, String, String) -> Unit = { _, _, _, _ -> },
    onDeleteGuide: (String) -> Unit = {},
    onToggleScreenShare: (Boolean) -> Unit = {},
    onRequestFullScreenShare: () -> Unit = {},
    onExportBackupFile: () -> Unit,
    onImportBackupFile: () -> Unit,
    onCopyBackupJson: () -> String,
    onImportBackupJson: (String) -> Unit,
    onResetAllData: () -> Unit = {},
    unpinnedSessionsCount: Int = 0,
    pinnedSessionsCount: Int = 0,
    onDeleteAllUnpinnedChats: () -> Unit = {},
    onClearAllChatHistory: () -> Unit = {},
    onSavePcBridge: (String, String) -> Unit,
    onTogglePcAutoConnect: (Boolean) -> Unit,
    onTestPcBridge: () -> Unit,
    onSavePcBridgeValidated: (String, String) -> Pair<Boolean, String> = { u, t ->
        onSavePcBridge(u, t)
        true to "Saved PC Bridge."
    },
    onTestPcBridgeValidated: (String, String, (Boolean, String) -> Unit) -> Unit = { u, t, cb ->
        onSavePcBridge(u, t)
        onTestPcBridge()
        cb(true, "Testing...")
    },
    onSavePcBridgeOrigin: (String) -> Unit = {},
    onExportPcBridgePs1: (Boolean) -> Unit = {},
    onExportPcBridgePy: () -> Unit = {},
    onExportPcDaemonPy: () -> Unit = {},
    onShareExportedBridgeFile: (ExportedBridgeFile) -> Unit = {},
    onRequestRuntimePermissions: () -> Unit,
    onOpenSystemSettings: (String) -> Unit,
    onRefreshPermissions: () -> Unit = {},
    onCopyDiagnostics: (() -> String)? = null
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Auto-refresh permission & Accessibility health immediately when returning from Android Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    var diagnosticsCopied by remember { mutableStateOf(false) }
    LaunchedEffect(diagnosticsCopied) {
        if (diagnosticsCopied) {
            delay(2000L)
            diagnosticsCopied = false
        }
    }

    var apiKeyDraft by remember { mutableStateOf(settings.geminiApiKey) }
    var lastSyncedApiKey by remember { mutableStateOf(settings.geminiApiKey) }
    LaunchedEffect(settings.geminiApiKey) {
        if (settings.geminiApiKey != lastSyncedApiKey) {
            if (apiKeyDraft == lastSyncedApiKey || apiKeyDraft.isBlank()) {
                apiKeyDraft = settings.geminiApiKey
            }
            lastSyncedApiKey = settings.geminiApiKey
        }
    }
    var showApiKeyPlain by remember { mutableStateOf(false) }
    var bridgeUrlDraft by remember(settings.pcBridgeUrl) { mutableStateOf(settings.pcBridgeUrl) }
    var bridgeTokenDraft by remember(settings.pcBridgeToken) { mutableStateOf(settings.pcBridgeToken) }
    var showBridgeTokenPlain by remember { mutableStateOf(false) }
    var pcAutomationExpanded by remember { mutableStateOf(false) }
    var pcSetupExpanded by remember { mutableStateOf(false) }
    var pcLocalOnlyMode by remember { mutableStateOf(false) }
    var pcCommandCopied by remember { mutableStateOf(false) }
    var pcUniversalCopied by remember { mutableStateOf(false) }
    var pcManualDrawerExpanded by remember { mutableStateOf(false) }
    var pcOriginDraft by remember(settings.pcBridgeInstallerOrigin) { mutableStateOf(settings.pcBridgeInstallerOrigin) }
    var pcInlineNotice by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    LaunchedEffect(pcCommandCopied) {
        if (pcCommandCopied) {
            delay(2000)
            pcCommandCopied = false
        }
    }
    LaunchedEffect(pcUniversalCopied) {
        if (pcUniversalCopied) {
            delay(2000)
            pcUniversalCopied = false
        }
    }

    // Exact v87 collapsible Haptics accordion state
    var hapticsExpanded by remember { mutableStateOf(false) }
    val hapticsChevronRotation by animateFloatAsState(
        targetValue = if (hapticsExpanded) 180f else 0f,
        animationSpec = tween(220),
        label = "hapticsChevron"
    )
    val pcManualChevronRotation by animateFloatAsState(
        targetValue = if (pcManualDrawerExpanded) 180f else 0f,
        animationSpec = tween(220),
        label = "pcManualChevron"
    )

    // Inline Backup Paste Drawer & Reset All Data confirmation state
    var showPasteBackupDrawer by remember { mutableStateOf(false) }
    var pasteBackupDraft by remember { mutableStateOf("") }
    var confirmResetAllData by remember { mutableStateOf(false) }
    var showBulkDeleteUnpinnedDialog by remember { mutableStateOf(false) }
    var showClearAllHistoryDialog by remember { mutableStateOf(false) }

    // Strict v87 Inline Memory Bank & Navigation Guides editor state
    var memoryTab by remember { mutableStateOf(InlineMemoryTab.MEMORIES) }
    var showAddMemoryDrawer by remember { mutableStateOf(false) }
    var memoryFilterCategory by remember { mutableStateOf<MemoryCategory?>(null) }
    var memoryDraft by remember { mutableStateOf("") }
    var memoryCategory by remember { mutableStateOf(MemoryCategory.FACTS) }
    var memoryImportance by remember { mutableIntStateOf(3) }
    var editingMemoryId by remember { mutableStateOf<String?>(null) }
    var editingMemoryDraft by remember { mutableStateOf("") }
    var editingMemoryCategory by remember { mutableStateOf(MemoryCategory.FACTS) }
    var editingMemoryImportance by remember { mutableIntStateOf(3) }
    var showAllInlineMemories by remember { mutableStateOf(false) }
    var showAllInlineGuides by remember { mutableStateOf(false) }
    var confirmClearAllMemories by remember { mutableStateOf(false) }
    var guideAppDraft by remember { mutableStateOf("") }
    var guideTriggerDraft by remember { mutableStateOf("") }
    var guideStepsDraft by remember { mutableStateOf("") }
    var editingGuideId by remember { mutableStateOf<String?>(null) }
    var editingGuideApp by remember { mutableStateOf("") }
    var editingGuideTrigger by remember { mutableStateOf("") }
    var editingGuideSteps by remember { mutableStateOf("") }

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
                    icon = Icons.Outlined.MarkUnreadChatAlt,
                    iconTint = palette.terracottaAccentText,
                    title = "Autonomous Communication",
                    subtitle = "Message auto-reply, quiet hours & language rules",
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
                        AssistantLanguage.HINGLISH to "Hindi",
                        AssistantLanguage.BENGLISH to "Bengali",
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
                    onCheckedChange = onToggleAllTimeBgVoice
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
                        .clayTactileClickable(
                            role = Role.Button,
                            hapticStyle = HapticStyle.LIGHT,
                            cornerRadius = 12.dp
                        ) {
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
                    val isPureGemini = engine == VoiceEnginePreference.GEMINI_AI
                    val selected = settings.voiceEngine == engine && isPureGemini
                    val engineIcon = when (engine) {
                        VoiceEnginePreference.GEMINI_AI -> Icons.Filled.AutoAwesome
                        VoiceEnginePreference.OFFLINE_NEURAL -> Icons.Filled.GraphicEq
                        VoiceEnginePreference.DEVICE_TTS -> Icons.Filled.RecordVoiceOver
                    }
                    // Pure Single-Voice Lock: GEMINI_AI stays active; legacy robotic cards give honest feedback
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
                            .clayTactileClickable(
                                role = Role.RadioButton,
                                hapticStyle = HapticStyle.LIGHT,
                                cornerRadius = 16.dp
                            ) {
                                onSelectVoiceEngine(engine)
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
                                color = if (isPureGemini) palette.ink else palette.inkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (isPureGemini) {
                                    engine.subtitle
                                } else {
                                    "${engine.subtitle} · Locked OFF (Pure Single-Voice)"
                                },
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
                        } else {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = "Locked off by Pure Single-Voice Lock",
                                tint = palette.inkMuted,
                                modifier = Modifier.size(17.dp)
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

                // Category filter strip matching v87 MemoryBankCard (All, Profile, Prefs, Habits, Facts, Saved, Corrections)
                if (memoryTab == InlineMemoryTab.MEMORIES && memories.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val allSelected = memoryFilterCategory == null
                        ClayButtonContainer(
                            modifier = Modifier.height(30.dp),
                            tone = if (allSelected) ClayTone.TEAL else ClayTone.SOFT,
                            cornerRadius = 10.dp,
                            enforceMinTouchTarget = false,
                            onClick = { memoryFilterCategory = null }
                        ) {
                            Text(
                                text = "All (${memories.size})",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                color = if (allSelected) Color.White else palette.ink,
                                modifier = Modifier.padding(horizontal = 10.dp),
                                maxLines = 1
                            )
                        }
                        MemoryCategory.entries.forEach { cat ->
                            val selected = memoryFilterCategory == cat
                            val shortCat = when (cat) {
                                MemoryCategory.USER_PROFILE -> "Profile"
                                MemoryCategory.PREFERENCES -> "Prefs"
                                MemoryCategory.HABITS_ROUTINES -> "Habits"
                                MemoryCategory.FACTS -> "Facts"
                                MemoryCategory.SAVED -> "Saved"
                                MemoryCategory.CORRECTIONS -> "Corrections"
                            }
                            ClayButtonContainer(
                                modifier = Modifier.height(30.dp),
                                tone = if (selected) ClayTone.TEAL else ClayTone.SOFT,
                                cornerRadius = 10.dp,
                                enforceMinTouchTarget = false,
                                onClick = { memoryFilterCategory = cat }
                            ) {
                                Text(
                                    text = shortCat,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                    color = if (selected) Color.White else palette.ink,
                                    modifier = Modifier.padding(horizontal = 10.dp),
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
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                MemoryCategory.entries.forEach { cat ->
                                    val active = memoryCategory == cat
                                    ClayButtonContainer(
                                        modifier = Modifier.height(32.dp),
                                        tone = if (active) ClayTone.TEAL else ClayTone.SOFT,
                                        cornerRadius = 10.dp,
                                        enforceMinTouchTarget = false,
                                        onClick = { memoryCategory = cat }
                                    ) {
                                        Text(
                                            text = cat.label,
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                            color = if (active) Color.White else palette.ink,
                                            modifier = Modifier.padding(horizontal = 10.dp),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Priority",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 11.sp
                                    ),
                                    color = palette.inkSecondary
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    listOf(5, 4, 3, 2, 1).forEach { level ->
                                        val active = memoryImportance == level
                                        ClayButtonContainer(
                                            modifier = Modifier.height(28.dp),
                                            tone = if (active) ClayTone.PRIMARY else ClayTone.SOFT,
                                            cornerRadius = 9.dp,
                                            enforceMinTouchTarget = false,
                                            onClick = { memoryImportance = level }
                                        ) {
                                            Text(
                                                text = "P$level",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 10.5.sp
                                                ),
                                                color = if (active) Color.White else palette.ink,
                                                modifier = Modifier.padding(horizontal = 8.dp)
                                            )
                                        }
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
                                        onAddMemory(memoryDraft.trim(), memoryCategory, memoryImportance)
                                        memoryDraft = ""
                                        memoryImportance = 3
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
                            val visibleMemories = if (showAllInlineMemories) {
                                filteredMemories
                            } else {
                                filteredMemories.take(5)
                            }
                            visibleMemories.forEach { mem ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clayInset(palette, cornerRadius = 13.dp)
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (editingMemoryId == mem.id) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            MemoryCategory.entries.forEach { cat ->
                                                val active = editingMemoryCategory == cat
                                                ClayButtonContainer(
                                                    modifier = Modifier.height(28.dp),
                                                    tone = if (active) ClayTone.TEAL else ClayTone.SOFT,
                                                    cornerRadius = 9.dp,
                                                    enforceMinTouchTarget = false,
                                                    onClick = { editingMemoryCategory = cat }
                                                ) {
                                                    Text(
                                                        text = cat.label,
                                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                        color = if (active) Color.White else palette.ink,
                                                        modifier = Modifier.padding(horizontal = 8.dp),
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "Priority",
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                                color = palette.inkMuted
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                listOf(5, 4, 3, 2, 1).forEach { level ->
                                                    val active = editingMemoryImportance == level
                                                    ClayButtonContainer(
                                                        modifier = Modifier.height(26.dp),
                                                        tone = if (active) ClayTone.PRIMARY else ClayTone.SOFT,
                                                        cornerRadius = 8.dp,
                                                        enforceMinTouchTarget = false,
                                                        onClick = { editingMemoryImportance = level }
                                                    ) {
                                                        Text(
                                                            text = "P$level",
                                                            style = MaterialTheme.typography.labelSmall.copy(
                                                                fontFamily = JetBrainsMonoFontFamily,
                                                                fontSize = 10.sp
                                                            ),
                                                            color = if (active) Color.White else palette.ink,
                                                            modifier = Modifier.padding(horizontal = 7.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        ClayTextField(
                                            value = editingMemoryDraft,
                                            onValueChange = { editingMemoryDraft = it },
                                            placeholder = "Edit saved memory...",
                                            singleLine = false,
                                            maxLines = 3
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            ClayButtonContainer(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(34.dp),
                                                tone = ClayTone.SOFT,
                                                cornerRadius = 10.dp,
                                                enforceMinTouchTarget = false,
                                                onClick = { editingMemoryId = null }
                                            ) {
                                                Text("Cancel", style = MaterialTheme.typography.labelMedium, color = palette.ink)
                                            }
                                            ClayButtonContainer(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(34.dp),
                                                tone = ClayTone.TEAL,
                                                cornerRadius = 10.dp,
                                                enforceMinTouchTarget = false,
                                                onClick = {
                                                    if (editingMemoryDraft.isNotBlank()) {
                                                        onUpdateMemory(
                                                            mem.id,
                                                            editingMemoryDraft.trim(),
                                                            editingMemoryCategory,
                                                            editingMemoryImportance
                                                        )
                                                        editingMemoryId = null
                                                    }
                                                }
                                            ) {
                                                Text("Save", style = MaterialTheme.typography.labelMedium, color = Color.White)
                                            }
                                        }
                                    } else {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                Text(
                                                    text = "${mem.category.label.uppercase()} · P${mem.importance}",
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 9.5.sp,
                                                        fontWeight = FontWeight.SemiBold
                                                    ),
                                                    color = if (mem.importance >= 4) {
                                                        palette.terracottaAccentText
                                                    } else {
                                                        palette.tealAccentText
                                                    }
                                                )
                                                Text(
                                                    text = mem.fact,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = palette.ink,
                                                    maxLines = 3,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .size(30.dp)
                                                    .clip(CircleShape)
                                                    .clayTactileClickable(
                                                        role = Role.Button,
                                                        hapticStyle = HapticStyle.LIGHT,
                                                        cornerRadius = 15.dp
                                                    ) {
                                                        editingMemoryId = mem.id
                                                        editingMemoryDraft = mem.fact
                                                        editingMemoryCategory = mem.category
                                                        editingMemoryImportance = mem.importance.coerceIn(1, 5)
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Edit,
                                                    contentDescription = "Edit memory",
                                                    tint = palette.inkMuted,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .size(30.dp)
                                                    .clip(CircleShape)
                                                    .clayTactileClickable(
                                                        role = Role.Button,
                                                        hapticStyle = HapticStyle.LIGHT,
                                                        cornerRadius = 15.dp
                                                    ) {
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
                                }
                            }
                        } else {
                            val visibleGuides = if (showAllInlineGuides) {
                                guides
                            } else {
                                guides.take(5)
                            }
                            visibleGuides.forEach { guide ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clayInset(palette, cornerRadius = 13.dp)
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (editingGuideId == guide.id) {
                                        ClayTextField(
                                            value = editingGuideApp,
                                            onValueChange = { editingGuideApp = it },
                                            placeholder = "App name"
                                        )
                                        ClayTextField(
                                            value = editingGuideTrigger,
                                            onValueChange = { editingGuideTrigger = it },
                                            placeholder = "Spoken trigger"
                                        )
                                        ClayTextField(
                                            value = editingGuideSteps,
                                            onValueChange = { editingGuideSteps = it },
                                            placeholder = "Navigation steps",
                                            singleLine = false,
                                            maxLines = 3
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            ClayButtonContainer(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(34.dp),
                                                tone = ClayTone.SOFT,
                                                cornerRadius = 10.dp,
                                                enforceMinTouchTarget = false,
                                                onClick = { editingGuideId = null }
                                            ) {
                                                Text("Cancel", style = MaterialTheme.typography.labelMedium, color = palette.ink)
                                            }
                                            ClayButtonContainer(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(34.dp),
                                                tone = ClayTone.TEAL,
                                                cornerRadius = 10.dp,
                                                enforceMinTouchTarget = false,
                                                onClick = {
                                                    if (editingGuideApp.isNotBlank() && editingGuideSteps.isNotBlank()) {
                                                        onUpdateGuide(
                                                            guide.id,
                                                            editingGuideApp.trim(),
                                                            editingGuideTrigger.trim().ifBlank { editingGuideApp.trim() },
                                                            editingGuideSteps.trim()
                                                        )
                                                        editingGuideId = null
                                                    }
                                                }
                                            ) {
                                                Text("Save", style = MaterialTheme.typography.labelMedium, color = Color.White)
                                            }
                                        }
                                    } else {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                Text(
                                                    text = listOf(guide.appName, guide.trigger)
                                                        .filter { it.isNotBlank() }
                                                        .joinToString(" · "),
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = palette.terracottaAccentText,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = guide.steps,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = palette.ink,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .size(30.dp)
                                                    .clip(CircleShape)
                                                    .clayTactileClickable(
                                                        role = Role.Button,
                                                        hapticStyle = HapticStyle.LIGHT,
                                                        cornerRadius = 15.dp
                                                    ) {
                                                        editingGuideId = guide.id
                                                        editingGuideApp = guide.appName
                                                        editingGuideTrigger = guide.trigger
                                                        editingGuideSteps = guide.steps
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Edit,
                                                    contentDescription = "Edit guide",
                                                    tint = palette.inkMuted,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .size(30.dp)
                                                    .clip(CircleShape)
                                                    .clayTactileClickable(
                                                        role = Role.Button,
                                                        hapticStyle = HapticStyle.LIGHT,
                                                        cornerRadius = 15.dp
                                                    ) {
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
                    }
                }

                val hasMoreItems = if (memoryTab == InlineMemoryTab.MEMORIES) {
                    filteredMemories.size > 5
                } else {
                    guides.size > 5
                }
                if (hasMoreItems || (memories.isNotEmpty() && memoryTab == InlineMemoryTab.MEMORIES)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (hasMoreItems) {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 13.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    if (memoryTab == InlineMemoryTab.MEMORIES) {
                                        showAllInlineMemories = !showAllInlineMemories
                                    } else {
                                        showAllInlineGuides = !showAllInlineGuides
                                    }
                                }
                            ) {
                                val expandedList = if (memoryTab == InlineMemoryTab.MEMORIES) {
                                    showAllInlineMemories
                                } else {
                                    showAllInlineGuides
                                }
                                val total = if (memoryTab == InlineMemoryTab.MEMORIES) {
                                    filteredMemories.size
                                } else {
                                    guides.size
                                }
                                Text(
                                    text = if (expandedList) "Show Less" else "Show All ($total)",
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                    color = palette.ink
                                )
                            }
                        }
                        if (memories.isNotEmpty() && memoryTab == InlineMemoryTab.MEMORIES) {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .then(if (!hasMoreItems) Modifier.weight(1f) else Modifier)
                                    .height(40.dp),
                                tone = if (confirmClearAllMemories) ClayTone.DANGER else ClayTone.SOFT,
                                cornerRadius = 13.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    if (!confirmClearAllMemories) {
                                        confirmClearAllMemories = true
                                    } else {
                                        confirmClearAllMemories = false
                                        onClearAllMemories()
                                    }
                                }
                            ) {
                                Text(
                                    text = if (confirmClearAllMemories) "Confirm Clear All" else "Clear All Memories",
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                    color = if (confirmClearAllMemories) Color.White else palette.terracottaAccentText,
                                    modifier = Modifier.padding(horizontal = 12.dp)
                                )
                            }
                        }
                    }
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

                // Inset Well 2: Core 4 Permissions + OEM Background Autostart + One-Tap Redacted Diagnostics
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 16.dp)
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AccessibilityHealthRow(
                        state = permissions.accessibilityState,
                        lastError = permissions.accessibilityLastError,
                        likelySideloadedRestricted = permissions.likelySideloadedRestricted,
                        onOpenAccessibilitySettings = { onOpenSystemSettings("accessibility") }
                    )
                    HorizontalDivider(thickness = 0.8.dp, color = palette.divider)
                    NotificationListenerHealthRow(
                        permissionGranted = permissions.notificationListenerEnabled,
                        isBound = permissions.isNotificationListenerBound,
                        onRebind = {
                            val requested = JarvisNotificationListenerService.requestRebindIfPermitted(context)
                            onRefreshPermissions()
                            if (!requested) {
                                onOpenSystemSettings("notification_listener")
                            }
                        },
                        onOpenSettings = { onOpenSystemSettings("notification_listener") }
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
                    HorizontalDivider(thickness = 0.8.dp, color = palette.divider)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Redacted Health Diagnostics",
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                color = palette.ink
                            )
                            val nlsTag = when {
                                permissions.isNotificationListenerBound -> "NLS: Bound"
                                permissions.notificationListenerEnabled -> "NLS: Detached"
                                else -> "NLS: Off"
                            }
                            Text(
                                text = "API ${android.os.Build.VERSION.SDK_INT} · ${permissions.oemSkin} · $nlsTag · Search: ${permissions.lastWebSearchStatusCode}",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.5.sp
                                ),
                                color = palette.inkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        ClayButtonContainer(
                            modifier = Modifier
                                .testTag("settings_copy_diagnostics_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 11.dp,
                            enforceMinTouchTarget = true,
                            onClick = {
                                val report = onCopyDiagnostics?.invoke()
                                    ?: AccessibilityServiceHealth.buildDiagnosticsSnapshot(
                                        context = context,
                                        oemUi = permissions.oemSkin,
                                        lastWebSearchResultCode = permissions.lastWebSearchStatusCode,
                                        healthStateOverride = permissions.accessibilityState,
                                        lastErrorOverride = permissions.accessibilityLastError,
                                        notificationListenerGrantedOverride = permissions.notificationListenerEnabled,
                                        notificationListenerBoundOverride = permissions.isNotificationListenerBound
                                    ).toRedactedReport()
                                clipboard.setText(AnnotatedString(report))
                                JarvisHaptics.perform(context, HapticStyle.SUCCESS)
                                diagnosticsCopied = true
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = if (diagnosticsCopied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                                    contentDescription = "Copy redacted diagnostics",
                                    tint = if (diagnosticsCopied) palette.tealAccentText else palette.ink,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = if (diagnosticsCopied) "Copied" else "Copy Diagnostics",
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
                                    color = if (diagnosticsCopied) palette.tealAccentText else palette.ink
                                )
                            }
                        }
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
                                .clayTactileClickable(
                                    role = Role.Button,
                                    hapticStyle = HapticStyle.LIGHT,
                                    cornerRadius = 16.dp
                                ) {
                                    showApiKeyPlain = !showApiKeyPlain
                                },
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
                            apiKeyValidationStatus.contains("saved", ignoreCase = true) ||
                            apiKeyValidationStatus.contains("active", ignoreCase = true)
                        ) {
                            palette.tealAccentText
                        } else {
                            palette.terracottaAccentText
                        }
                    )
                }

                val cleanDraftKey = JarvisSettings.sanitizeGeminiApiKey(apiKeyDraft)
                val cleanSavedKey = JarvisSettings.sanitizeGeminiApiKey(settings.geminiApiKey)
                val hasSavedKey = cleanSavedKey.isNotEmpty()
                val hasUnsavedKeyChanges = cleanDraftKey != cleanSavedKey
                val showValidating = isValidatingApiKey && !hasUnsavedKeyChanges
                val canSaveApiKey = cleanDraftKey.isNotEmpty() &&
                    (hasUnsavedKeyChanges || (!hasSavedKey && !isValidatingApiKey))
                val canClearApiKey = !showValidating && (hasSavedKey || apiKeyDraft.isNotEmpty())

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
                        enabled = canSaveApiKey,
                        onClick = {
                            val clean = JarvisSettings.sanitizeGeminiApiKey(apiKeyDraft)
                            if (clean.isNotEmpty()) {
                                apiKeyDraft = clean
                            }
                            onSaveApiKey(clean)
                        }
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (showValidating) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    strokeWidth = 2.dp,
                                    color = if (canSaveApiKey) Color.White else palette.inkMuted
                                )
                            }
                            Text(
                                text = if (showValidating) "Validating..." else "Save Key",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (canSaveApiKey) Color.White else palette.inkMuted
                            )
                        }
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .height(46.dp)
                            .testTag("settings_clear_api_key"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 15.dp,
                        enabled = canClearApiKey,
                        onClick = {
                            apiKeyDraft = ""
                            onSaveApiKey("")
                        }
                    ) {
                        Text(
                            text = "Clear",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (canClearApiKey) palette.ink else palette.inkMuted,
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

                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                // Bulk Chat History Management (100% separate from Long-Term Memories)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Chat History Storage",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                        color = palette.ink
                    )
                    Text(
                        text = "Manage local conversation threads. Your saved JARVIS memories remain completely untouched.",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = palette.inkMuted
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .testTag("settings_delete_unpinned_chats"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 13.dp,
                            enabled = unpinnedSessionsCount > 0,
                            enforceMinTouchTarget = false,
                            onClick = { showBulkDeleteUnpinnedDialog = true }
                        ) {
                            Text(
                                text = "Delete Unpinned ($unpinnedSessionsCount)",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.8.sp),
                                color = if (unpinnedSessionsCount > 0) palette.terracottaAccentText else palette.inkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp)
                            )
                        }
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .testTag("settings_clear_all_chat_history"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 13.dp,
                            enabled = (unpinnedSessionsCount + pinnedSessionsCount) > 0,
                            enforceMinTouchTarget = false,
                            onClick = { showClearAllHistoryDialog = true }
                        ) {
                            Text(
                                text = "Clear All History",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.8.sp),
                                color = if ((unpinnedSessionsCount + pinnedSessionsCount) > 0) palette.dangerMid else palette.inkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp)
                            )
                        }
                    }
                }

                if (showBulkDeleteUnpinnedDialog) {
                    BulkDeleteUnpinnedClayDialog(
                        unpinnedCount = unpinnedSessionsCount,
                        pinnedCount = pinnedSessionsCount,
                        onDismiss = { showBulkDeleteUnpinnedDialog = false },
                        onConfirm = {
                            showBulkDeleteUnpinnedDialog = false
                            onDeleteAllUnpinnedChats()
                        }
                    )
                }

                if (showClearAllHistoryDialog) {
                    ClearAllHistoryClayDialog(
                        totalCount = unpinnedSessionsCount + pinnedSessionsCount,
                        onDismiss = { showClearAllHistoryDialog = false },
                        onConfirm = {
                            showClearAllHistoryDialog = false
                            onClearAllChatHistory()
                        }
                    )
                }

                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Reset All Data",
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                            color = palette.ink
                        )
                        Text(
                            text = "Erase all memories, chats, contacts, keys & settings",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = palette.inkMuted
                        )
                    }
                    if (!confirmResetAllData) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(40.dp)
                                .testTag("settings_reset_all_data"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 13.dp,
                            enforceMinTouchTarget = false,
                            onClick = { confirmResetAllData = true }
                        ) {
                            Text(
                                text = "Reset All",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                color = palette.terracottaAccentText,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ClayButtonContainer(
                                modifier = Modifier.height(40.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 13.dp,
                                enforceMinTouchTarget = false,
                                onClick = { confirmResetAllData = false }
                            ) {
                                Text(
                                    text = "Cancel",
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                    color = palette.ink,
                                    modifier = Modifier.padding(horizontal = 10.dp)
                                )
                            }
                            ClayButtonContainer(
                                modifier = Modifier
                                    .height(40.dp)
                                    .testTag("settings_reset_all_data_confirm"),
                                tone = ClayTone.DANGER,
                                cornerRadius = 13.dp,
                                enforceMinTouchTarget = false,
                                hapticStyle = HapticStyle.MEDIUM,
                                onClick = {
                                    confirmResetAllData = false
                                    apiKeyDraft = ""
                                    onResetAllData()
                                }
                            ) {
                                Text(
                                    text = "Confirm",
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 12.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // =====================================================================
        // SECTION 6: DESKTOP PC AUTOMATION (100% v87 1-Click Setup & Bridge Card)
        // =====================================================================
        item(key = "sec_desktop") {
            ClaySectionLabel("Desktop PC Automation")
        }

        item(key = "desktop_companion_card") {
            val oneLinePsCommand = remember(settings.pcBridgeInstallerOrigin, pcLocalOnlyMode) {
                PcBridgeInstallerGenerator.buildOneLinePowerShellCommand(
                    origin = settings.pcBridgeInstallerOrigin,
                    localOnly = pcLocalOnlyMode
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 24.dp, elevationDp = 5.dp)
                    .padding(16.dp)
                    .testTag("desktop_pc_automation_card"),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header Row: Collapsed by default — tapping the header or button unhides all PC Automation settings
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .clayTactileClickable(
                                role = Role.Button,
                                hapticStyle = HapticStyle.LIGHT,
                                cornerRadius = 16.dp
                            ) {
                                if (!pcAutomationExpanded) {
                                    pcAutomationExpanded = true
                                    pcSetupExpanded = true
                                } else {
                                    pcAutomationExpanded = false
                                }
                            }
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clayInset(palette, cornerRadius = 20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Terminal,
                                contentDescription = null,
                                tint = if (companionStatus.connected) palette.tealAccentText else palette.ink,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Desktop PC Automation",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = palette.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (companionStatus.connected) {
                                    "Connected · v${companionStatus.version.ifBlank { "4.2" }} (${companionStatus.hostname.ifBlank { companionStatus.platform.ifBlank { "PC" } }})"
                                } else if (pcAutomationExpanded) {
                                    "One address works on both PC Website & Android APK"
                                } else {
                                    "Tap to expand PC Bridge & 1-Click Setup"
                                },
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = if (companionStatus.connected) palette.tealAccentText else palette.inkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .height(36.dp)
                            .testTag("pc_bridge_toggle_setup_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        enforceMinTouchTarget = false,
                        onClick = {
                            if (!pcAutomationExpanded) {
                                pcAutomationExpanded = true
                                pcSetupExpanded = true
                            } else {
                                pcAutomationExpanded = false
                            }
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = if (pcAutomationExpanded) "Hide" else "Configure",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                            Icon(
                                imageVector = if (pcAutomationExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.ExpandMore,
                                contentDescription = null,
                                tint = palette.inkSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                // Entire Desktop PC Automation body stays hidden until tapped by user
                if (pcAutomationExpanded) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Collapsible Inset: Windows PowerShell 1-Command Setup
                        if (pcSetupExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 20.dp)
                            .padding(14.dp)
                            .testTag("pc_bridge_1click_setup_panel"),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Windows PowerShell 1-Command Setup",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = palette.ink
                        )

                        // 2-Segment Toggle: PC + Android (Wi-Fi) vs Localhost Only (Laptop)
                        Row(
                            modifier = Modifier
                                .clayInset(palette, cornerRadius = 13.dp)
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .height(34.dp)
                                    .testTag("pc_bridge_mode_lan"),
                                tone = if (!pcLocalOnlyMode) ClayTone.SOFT else ClayTone.SOFT,
                                cornerRadius = 10.dp,
                                enforceMinTouchTarget = false,
                                onClick = { pcLocalOnlyMode = false }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (!pcLocalOnlyMode) palette.cardTop else Color.Transparent)
                                        .padding(horizontal = 11.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Wifi,
                                        contentDescription = null,
                                        tint = if (!pcLocalOnlyMode) palette.tealAccentText else palette.inkMuted,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "PC + Android",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = if (!pcLocalOnlyMode) FontWeight.SemiBold else FontWeight.Medium
                                        ),
                                        color = if (!pcLocalOnlyMode) palette.ink else palette.inkMuted
                                    )
                                }
                            }
                            ClayButtonContainer(
                                modifier = Modifier
                                    .height(34.dp)
                                    .testTag("pc_bridge_mode_local"),
                                tone = ClayTone.SOFT,
                                cornerRadius = 10.dp,
                                enforceMinTouchTarget = false,
                                onClick = { pcLocalOnlyMode = true }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (pcLocalOnlyMode) palette.cardTop else Color.Transparent)
                                        .padding(horizontal = 11.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Laptop,
                                        contentDescription = null,
                                        tint = if (pcLocalOnlyMode) palette.tealAccentText else palette.inkMuted,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "Localhost Only",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = if (pcLocalOnlyMode) FontWeight.SemiBold else FontWeight.Medium
                                        ),
                                        color = if (pcLocalOnlyMode) palette.ink else palette.inkMuted
                                    )
                                }
                            }
                        }

                        Text(
                            text = "Paste once in Windows PowerShell — auto-installs Python 3.12, all PC automation libraries, and silent Windows login auto-start.",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                            color = palette.inkSecondary
                        )

                        // Selectable Monospace Command Card
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.cardTop)
                                .padding(12.dp)
                        ) {
                            SelectionContainer {
                                Text(
                                    text = oneLinePsCommand,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 11.5.sp,
                                        lineHeight = 16.5.sp
                                    ),
                                    color = palette.ink
                                )
                            }
                        }

                        // Copy Command (Teal) + Download .ps1 (Soft)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .testTag("pc_bridge_copy_command_button"),
                                tone = ClayTone.TEAL,
                                cornerRadius = 14.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    clipboard.setText(AnnotatedString(oneLinePsCommand))
                                    pcCommandCopied = true
                                }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = if (pcCommandCopied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = if (pcCommandCopied) "Copied!" else "Copy Command",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = Color.White
                                    )
                                }
                            }
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .testTag("pc_bridge_download_ps1_button"),
                                tone = ClayTone.SOFT,
                                cornerRadius = 14.dp,
                                enforceMinTouchTarget = false,
                                onClick = { onExportPcBridgePs1(pcLocalOnlyMode) }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Download,
                                        contentDescription = null,
                                        tint = palette.ink,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Download .ps1",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = palette.ink
                                    )
                                }
                            }
                        }

                        // V5.5 Hardened Local PC Daemon export (`jarvis_pc_daemon.py` — AES-256-GCM + 108 Capabilities)
                        ClayButtonContainer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                                .testTag("pc_daemon_download_py_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 13.dp,
                            enforceMinTouchTarget = false,
                            onClick = onExportPcDaemonPy
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Download,
                                    contentDescription = null,
                                    tint = palette.tealAccentText,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Export V5.5 PC Daemon (jarvis_pc_daemon.py)",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.ink
                                )
                            }
                        }

                        // Zero-permission Save + 1-tap Share to PC feedback strip
                        lastExportedBridgeFile?.let { exported ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(13.dp))
                                    .background(palette.successSurface)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        text = "Saved ${exported.fileName}",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = palette.tealAccentText
                                    )
                                    Text(
                                        text = exported.savedLocationLabel,
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                        color = palette.inkSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                ClayButtonContainer(
                                    modifier = Modifier
                                        .height(34.dp)
                                        .testTag("pc_bridge_share_file_button"),
                                    tone = ClayTone.TEAL,
                                    cornerRadius = 11.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = { onShareExportedBridgeFile(exported) }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Icon(Icons.Filled.Share, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                        Text("Share to PC", style = MaterialTheme.typography.labelSmall, color = Color.White)
                                    }
                                }
                            }
                        }
                    }
                }

                // Bridge URL Input (smart normalized on Save/Test)
                ClayTextField(
                    value = bridgeUrlDraft,
                    onValueChange = {
                        bridgeUrlDraft = it
                        pcInlineNotice = null
                    },
                    placeholder = "http://127.0.0.1:8765",
                    monospace = true,
                    inputTestTag = "pc_bridge_url_input"
                )

                // Masked Bridge Token Input with Eye / EyeOff toggle
                ClayTextField(
                    value = bridgeTokenDraft,
                    onValueChange = {
                        bridgeTokenDraft = it
                        pcInlineNotice = null
                    },
                    placeholder = "Bridge Token (from PowerShell output)",
                    monospace = true,
                    inputTestTag = "pc_bridge_token_input",
                    visualTransformation = if (showBridgeTokenPlain) VisualTransformation.None else PasswordVisualTransformation(),
                    trailing = {
                        Icon(
                            imageVector = if (showBridgeTokenPlain) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = if (showBridgeTokenPlain) "Hide token" else "Show token",
                            tint = palette.inkMuted,
                            modifier = Modifier
                                .size(20.dp)
                                .clayTactileClickable(cornerRadius = 10.dp) {
                                    showBridgeTokenPlain = !showBridgeTokenPlain
                                }
                        )
                    }
                )

                SettingsToggleRow(
                    label = "Auto-Connect on Launch",
                    subtitle = "Keep desktop bridge synchronized automatically",
                    checked = settings.pcBridgeAutoConnect,
                    onCheckedChange = onTogglePcAutoConnect
                )

                // Inline Validation / Connection Feedback Banner
                pcInlineNotice?.let { (ok, msg) ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = if (ok) palette.tealAccentText else palette.terracottaAccentText
                    )
                }

                // Save (Soft) + Test Bridge (Teal)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .testTag("pc_bridge_save_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        enforceMinTouchTarget = false,
                        onClick = {
                            val res = onSavePcBridgeValidated(bridgeUrlDraft, bridgeTokenDraft)
                            pcInlineNotice = res
                            if (res.first) {
                                val norm = PcBridgeInstallerGenerator.normalizeBridgeUrl(bridgeUrlDraft)
                                if (norm.ok) bridgeUrlDraft = norm.url
                            }
                        }
                    ) {
                        Text("Save", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .testTag("pc_bridge_test_button"),
                        tone = ClayTone.TEAL,
                        cornerRadius = 14.dp,
                        enforceMinTouchTarget = false,
                        onClick = {
                            onTestPcBridgeValidated(bridgeUrlDraft, bridgeTokenDraft) { ok, msg ->
                                pcInlineNotice = ok to msg
                                if (ok) {
                                    val norm = PcBridgeInstallerGenerator.normalizeBridgeUrl(bridgeUrlDraft)
                                    if (norm.ok) bridgeUrlDraft = norm.url
                                }
                            }
                        }
                    ) {
                        Text(
                            text = if (companionStatus.checking) "Testing..." else "Test Bridge",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White
                        )
                    }
                }

                // Live Health Status, Capability Chips & Universal Address Copy Strip
                if (companionStatus.connected) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 16.dp)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Bridge Online · ${companionStatus.platform.ifBlank { "Windows" }}",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.tealAccentText
                            )
                            Text(
                                text = "${companionStatus.latencyMs}ms · ${companionStatus.routeMode}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = palette.inkMuted
                            )
                        }

                        val enabledCapabilities = companionStatus.capabilities.entries
                            .filter { it.value }
                            .map { (capKey, _) ->
                                capKey.replace('_', ' ')
                                    .split(' ')
                                    .filter { it.isNotBlank() }
                                    .joinToString(" ") { word ->
                                        word.replaceFirstChar { ch ->
                                            if (ch.isLowerCase()) ch.titlecase(java.util.Locale.ROOT) else ch.toString()
                                        }
                                    }
                            }
                        if (enabledCapabilities.isNotEmpty() || companionStatus.tools.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                enabledCapabilities.forEach { capLabel ->
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(palette.tealMid.copy(alpha = 0.14f))
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            text = capLabel,
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                            color = palette.tealAccentText
                                        )
                                    }
                                }
                                if (companionStatus.tools.isNotEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(palette.terracottaMid.copy(alpha = 0.14f))
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            text = "${companionStatus.tools.size} MCP Tools",
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                            color = palette.terracottaAccentText
                                        )
                                    }
                                }
                            }
                        }

                        if (companionStatus.lanMode && companionStatus.universalUrl.isNotBlank()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(palette.cardTop)
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        text = "Same Address for PC & Android APK",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.inkMuted
                                    )
                                    Text(
                                        text = companionStatus.universalUrl,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 11.5.sp
                                        ),
                                        color = palette.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                ClayButtonContainer(
                                    modifier = Modifier.height(30.dp),
                                    tone = ClayTone.SOFT,
                                    cornerRadius = 9.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = {
                                        clipboard.setText(AnnotatedString(companionStatus.universalUrl))
                                        pcUniversalCopied = true
                                    }
                                ) {
                                    Text(
                                        text = if (pcUniversalCopied) "Copied" else "Copy",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.tealAccentText,
                                        modifier = Modifier.padding(horizontal = 9.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Collapsible Manual Python Script & Manage PC Bridge Drawer
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySoftSurface(palette, cornerRadius = 15.dp)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayTactileClickable(
                                role = Role.Button,
                                hapticStyle = HapticStyle.LIGHT,
                                cornerRadius = 10.dp
                            ) {
                                pcManualDrawerExpanded = !pcManualDrawerExpanded
                            },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Manual Python Script & Manage PC Bridge",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = palette.inkSecondary
                        )
                        Icon(
                            imageVector = Icons.Filled.ExpandMore,
                            contentDescription = null,
                            tint = palette.inkMuted,
                            modifier = Modifier
                                .size(19.dp)
                                .rotate(pcManualChevronRotation)
                        )
                    }

                    AnimatedVisibility(visible = pcManualDrawerExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            HorizontalDivider(thickness = 0.8.dp, color = palette.divider)
                            Text(
                                text = "Installed on Windows at %LOCALAPPDATA%\\JarvisPCBridge. Helper scripts: Show-JarvisAddress.bat, Stop-JarvisBridge.bat, Uninstall-JarvisBridge.ps1.",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                                color = palette.inkMuted
                            )
                            ClayButtonContainer(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(42.dp)
                                    .testTag("pc_bridge_download_py_button"),
                                tone = ClayTone.SOFT,
                                cornerRadius = 13.dp,
                                enforceMinTouchTarget = false,
                                onClick = onExportPcBridgePy
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Filled.Download, null, tint = palette.tealAccentText, modifier = Modifier.size(16.dp))
                                    Text(
                                        text = "Download jarvis_os_bridge.py",
                                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                        color = palette.ink
                                    )
                                }
                            }
                            Text(
                                text = "1-Command Installer Server Origin",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.inkMuted
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ClayTextField(
                                    value = pcOriginDraft,
                                    onValueChange = { pcOriginDraft = it },
                                    placeholder = PcBridgeInstallerGenerator.DEFAULT_INSTALLER_ORIGIN,
                                    monospace = true,
                                    modifier = Modifier.weight(1f)
                                )
                                ClayButtonContainer(
                                    modifier = Modifier.height(44.dp),
                                    tone = ClayTone.SOFT,
                                    cornerRadius = 12.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = { onSavePcBridgeOrigin(pcOriginDraft) }
                                ) {
                                    Text(
                                        text = "Save",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = palette.ink,
                                        modifier = Modifier.padding(horizontal = 12.dp)
                                    )
                                }
                            }
                        }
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clayTactileClickable(
                role = Role.Button,
                hapticStyle = HapticStyle.LIGHT,
                cornerRadius = 0.dp,
                onClick = onClick
            )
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
private fun AccessibilityHealthRow(
    state: AccessibilityHealthState,
    lastError: String,
    likelySideloadedRestricted: Boolean,
    onOpenAccessibilitySettings: () -> Unit
) {
    val palette = JarvisTheme.clay
    val amberTint = Color(0xFFD97706)
    val statusTint = when (state) {
        AccessibilityHealthState.ACTIVE -> palette.tealAccentText
        AccessibilityHealthState.MALFUNCTIONING_OR_UNBOUND -> amberTint
        AccessibilityHealthState.DISABLED -> palette.terracottaAccentText
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_accessibility_health_row"),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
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
                    imageVector = if (state == AccessibilityHealthState.ACTIVE) {
                        Icons.Filled.CheckCircle
                    } else {
                        Icons.Filled.Warning
                    },
                    contentDescription = when (state) {
                        AccessibilityHealthState.ACTIVE -> "Screen Control Active"
                        AccessibilityHealthState.MALFUNCTIONING_OR_UNBOUND -> "Screen Control Needs Rebind"
                        AccessibilityHealthState.DISABLED -> "Screen Control Disabled"
                    },
                    tint = statusTint,
                    modifier = Modifier.size(17.dp)
                )
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = "Screen Control & Vision",
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                        color = palette.ink
                    )
                    if (state == AccessibilityHealthState.MALFUNCTIONING_OR_UNBOUND) {
                        Text(
                            text = "Needs Rebind (Toggle Off & On)",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp
                            ),
                            color = amberTint
                        )
                    }
                }
            }

            when (state) {
                AccessibilityHealthState.ACTIVE -> {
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
                }

                AccessibilityHealthState.MALFUNCTIONING_OR_UNBOUND -> {
                    ClayButtonContainer(
                        modifier = Modifier.testTag("settings_accessibility_rebind_button"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 11.dp,
                        enforceMinTouchTarget = true,
                        onClick = onOpenAccessibilitySettings
                    ) {
                        Text(
                            text = "Rebind",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }

                AccessibilityHealthState.DISABLED -> {
                    ClayButtonContainer(
                        modifier = Modifier.testTag("settings_accessibility_enable_button"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 11.dp,
                        enforceMinTouchTarget = true,
                        onClick = onOpenAccessibilitySettings
                    ) {
                        Text(
                            text = "Enable",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        if (state == AccessibilityHealthState.MALFUNCTIONING_OR_UNBOUND && lastError.isNotBlank()) {
            Text(
                text = "Last error: $lastError",
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.5.sp
                ),
                color = palette.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 25.dp)
            )
        } else if (state == AccessibilityHealthState.DISABLED && likelySideloadedRestricted) {
            Text(
                text = "Android 13+ sideloaded tip: If blocked, open App Info -> ⋮ -> Allow restricted settings.",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.5.sp),
                color = palette.inkMuted,
                modifier = Modifier.padding(start = 25.dp)
            )
        }
    }
}

@Composable
private fun NotificationListenerHealthRow(
    permissionGranted: Boolean,
    isBound: Boolean,
    onRebind: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val palette = JarvisTheme.clay
    val amberTint = Color(0xFFD97706)
    val detachedAfterUpdate = permissionGranted && !isBound
    val statusTint = when {
        isBound -> palette.tealAccentText
        detachedAfterUpdate -> amberTint
        else -> palette.terracottaAccentText
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_nls_health_row"),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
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
                    imageVector = if (isBound) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                    contentDescription = when {
                        isBound -> "Notification Listener Bound"
                        detachedAfterUpdate -> "Notification Listener Detached"
                        else -> "Notification Listener Disabled"
                    },
                    tint = statusTint,
                    modifier = Modifier.size(17.dp)
                )
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = "Notification Access",
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                        color = palette.ink
                    )
                    if (detachedAfterUpdate) {
                        Text(
                            text = "Binder Detached (common after APK update)",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp
                            ),
                            color = amberTint
                        )
                    } else if (isBound) {
                        Text(
                            text = "Binder Live & Connected",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = palette.tealAccentText
                        )
                    }
                }
            }

            when {
                isBound -> {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.tealMid.copy(alpha = 0.14f))
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "Bound",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.tealAccentText
                        )
                    }
                }

                detachedAfterUpdate -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ClayButtonContainer(
                            modifier = Modifier.testTag("settings_nls_rebind_button"),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 11.dp,
                            enforceMinTouchTarget = true,
                            onClick = onRebind
                        ) {
                            Text(
                                text = "Rebind",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                        ClayButtonContainer(
                            modifier = Modifier.testTag("settings_nls_settings_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 11.dp,
                            enforceMinTouchTarget = true,
                            onClick = onOpenSettings
                        ) {
                            Text(
                                text = "Settings",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp),
                                color = palette.ink,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                            )
                        }
                    }
                }

                else -> {
                    ClayButtonContainer(
                        modifier = Modifier.testTag("settings_nls_enable_button"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 11.dp,
                        enforceMinTouchTarget = true,
                        onClick = onOpenSettings
                    ) {
                        Text(
                            text = "Enable",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }
    }
}
