package com.jarvis.assistant.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.autopilot.CallAudioProfile
import com.jarvis.assistant.autopilot.CallBriefingPlaybackState
import com.jarvis.assistant.autopilot.CallRecordingEntity
import com.jarvis.assistant.autopilot.IncomingChatNotification
import com.jarvis.assistant.autopilot.MessagingAutoPilotMode
import com.jarvis.assistant.autopilot.OemCompatibilityReport
import com.jarvis.assistant.autopilot.UserPersonalizationConfig
import com.jarvis.assistant.calling.audio.CallAudioSelfTestResult
import com.jarvis.assistant.data.CallingMode
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.ui.components.formatDurationMmSs
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClaySectionLabel
import com.jarvis.assistant.ui.theme.ClaySegmentedBar
import com.jarvis.assistant.ui.theme.ClaySheetHeader
import com.jarvis.assistant.ui.theme.ClaySlider
import com.jarvis.assistant.ui.theme.ClaySwitch
import com.jarvis.assistant.ui.theme.ClayTextField
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySoftSurface
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.ui.theme.clayTactileClickable
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private data class TranscriptBubbleUi(
    val speaker: String,
    val text: String
)

private enum class AutonomousCommSubTab(val label: String) {
    RULES("Rules"),
    MSGS("Msgs"),
    VAULT("Vault"),
    PROFILE("Profile"),
    DEVICE("Device")
}

private val HONORIFIC_PRESETS = listOf("Sir", "Ma'am", "Bhai", "Boss", "None")
private val RING_DELAY_PRESETS = listOf(3, 6, 10, 15)
private val PLAYBACK_SPEED_OPTIONS = listOf(1.0f to "1x", 1.5f to "1.5x", 2.0f to "2x")

private val GREETING_PREVIEW_LANGUAGES = listOf(
    "hi-IN" to "Hinglish",
    "bn-IN" to "Benglish",
    "en-IN" to "English",
    "ta-IN" to "Tamil",
    "te-IN" to "Telugu",
    "mr-IN" to "Marathi",
    "gu-IN" to "Gujarati",
    "kn-IN" to "Kannada"
)

// Exact 28-bar waveform profile matching v87 AutonomousCommunicationSheet.tsx
private val WAVEFORM_BARS = listOf(
    0.34f, 0.56f, 0.78f, 0.45f, 0.92f, 0.67f, 0.38f, 0.84f, 0.96f, 0.62f, 0.48f, 0.74f, 0.89f, 0.52f,
    0.41f, 0.77f, 0.94f, 0.65f, 0.53f, 0.82f, 0.71f, 0.44f, 0.86f, 0.61f, 0.49f, 0.73f, 0.58f, 0.36f
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutonomousCommSheet(
    config: UserPersonalizationConfig,
    callingMode: CallingMode,
    bridgeStatusText: String,
    recordings: List<CallRecordingEntity>,
    playbackState: CallBriefingPlaybackState,
    incomingChats: List<IncomingChatNotification>,
    contacts: List<ContactRecord> = emptyList(),
    oemReport: OemCompatibilityReport? = null,
    callAudioSelfTestResult: CallAudioSelfTestResult? = null,
    isRunningCallAudioSelfTest: Boolean = false,
    onDismiss: () -> Unit,
    onBackToSettings: () -> Unit = onDismiss,
    onReconnectBridge: () -> Unit,
    onOpenDialerApp: () -> Unit,
    onUpdateIdentity: (String, String, String) -> Unit,
    onSetCallingMode: (CallingMode) -> Unit,
    onToggleVoiceOverride: (Boolean) -> Unit = {},
    onToggleAutoPilot: (Boolean) -> Unit,
    onToggleCallAssistant: (Boolean) -> Unit,
    onSetMessagingMode: (MessagingAutoPilotMode) -> Unit,
    onSetCallFilterMode: (String) -> Unit,
    onSetPickupDelay: (Int) -> Unit = {},
    onUpdateVipNumbers: (Set<String>) -> Unit = {},
    onUpdateWhitelistedPackages: (Set<String>) -> Unit = {},
    onUpdateCallAudioSettings: (
        profile: CallAudioProfile?,
        speakerVolumePercent: Int?,
        forceSpeakerOverBluetooth: Boolean?,
        outgoingPickupFallbackSeconds: Int?
    ) -> Unit = { _, _, _, _ -> },
    onRunCallAudioSelfTest: () -> Unit = {},
    onUpdateAutoReplySettings: (
        quietHoursEnabled: Boolean?,
        quietHoursStartHour: Int?,
        quietHoursEndHour: Int?,
        customBusyMessage: String?
    ) -> Unit = { _, _, _, _ -> },
    onApproveDraft: (String, String) -> Unit = { _, _ -> },
    onDismissDraft: (String) -> Unit = {},
    onClearAutoReplyHistory: () -> Unit = {},
    onRefreshOemReport: () -> Unit = {},
    onOpenOemPermissionScreen: (String) -> Unit = {},
    onUpdateBridgeConfig: (String, String) -> Unit = { _, _ -> },
    onVerifyVoiceAndSpeaker: () -> Unit = {},
    onSpeakGreetingPreview: (String) -> Unit = {},
    onPlayRecording: (Long) -> Unit,
    onSeekRecording: (Int) -> Unit,
    onSetRecordingSpeed: (Float) -> Unit,
    onToggleRecordingRoute: () -> Unit,
    onShareRecording: (CallRecordingEntity) -> Unit,
    onStopPlayback: () -> Unit,
    onDeleteRecording: (Long) -> Unit
) {
    val palette = JarvisTheme.clay

    var activeSubTab by remember { mutableStateOf(AutonomousCommSubTab.RULES) }
    var userNameDraft by remember(config.userName) { mutableStateOf(config.userName) }
    var honorificDraft by remember(config.userHonorific) {
        mutableStateOf(config.userHonorific.ifBlank { "Sir" })
    }
    var assistantDraft by remember(config.assistantName) { mutableStateOf(config.assistantName) }
    var greetingPreviewLang by remember { mutableStateOf("hi-IN") }
    var vipNumberDraft by remember { mutableStateOf("") }
    var showVipContactPicker by remember { mutableStateOf(false) }
    var pairingTokenDraft by remember(config.pairingToken) { mutableStateOf(config.pairingToken) }
    var companionPkgDraft by remember(config.companionPackage) { mutableStateOf(config.companionPackage) }
    var customBusyDraft by remember(config.customBusyMessage) { mutableStateOf(config.customBusyMessage) }

    val draftReplyEdits = remember { mutableStateMapOf<String, String>() }
    val expandedTranscripts = remember { mutableStateMapOf<Long, Boolean>() }
    val timeFormatter = remember { SimpleDateFormat("MMM d, hh:mm a", Locale.US) }

    val isBridgeConnected = bridgeStatusText.contains("connected", ignoreCase = true) &&
        !bridgeStatusText.contains("disconnected", ignoreCase = true) &&
        !bridgeStatusText.contains("not", ignoreCase = true)

    val pendingDrafts = remember(incomingChats) {
        incomingChats.filter { it.status == "queued_draft" }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("autonomous_comm_lazy_list"),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Unified Sculpted Header with Back to Settings pill
        item {
            ClaySheetHeader(
                title = "Autonomous Communication",
                subtitle = "Universal Stock-Android AI Calls + Background Auto-Reply",
                onDismiss = onDismiss,
                trailingAction = {
                    ClayButtonContainer(
                        modifier = Modifier.height(38.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = onBackToSettings
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to Settings",
                                tint = palette.ink,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Settings",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                        }
                    }
                }
            )
        }

        // 5-Tab Recessed Segmented Bar (Rules, Msgs, Vault, Profile, Device)
        item {
            ClaySegmentedBar(
                items = AutonomousCommSubTab.entries,
                selected = activeSubTab,
                onSelect = { activeSubTab = it },
                cornerRadius = 16.dp,
                activeLabelColor = palette.tealAccentText,
                labelProvider = { tab ->
                    if (tab == AutonomousCommSubTab.MSGS && pendingDrafts.isNotEmpty()) {
                        "Msgs (${pendingDrafts.size})"
                    } else {
                        tab.label
                    }
                }
            )
        }

        // =====================================================================
        // RULES TAB: Exact v87 MESSAGING & OVERRIDE RULES + 17-App Switch List
        // + Call Assistant + Call Audio Routing + Quiet Hours
        // =====================================================================
        if (activeSubTab == AutonomousCommSubTab.RULES) {
            // 1. Exact Screenshot Card: MESSAGING & OVERRIDE RULES
            item(key = "comm_messaging_override_rules") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClaySectionLabel(text = "MESSAGING & OVERRIDE RULES")
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 4.dp)
                            .padding(14.dp)
                            .testTag("comm_messaging_rules_card"),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Voice Override Mode",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.ink
                                )
                                Text(
                                    text = "Instantly forces Full Auto-Reply + Call Auto-Answer",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkMuted
                                )
                            }
                            ClaySwitch(
                                checked = config.voiceOverrideActive,
                                onCheckedChange = onToggleVoiceOverride,
                                modifier = Modifier.testTag("comm_voice_override_switch")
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
                                    .padding(end = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Autonomous Messaging",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.ink
                                )
                                Text(
                                    text = "Auto-reply in background even when JARVIS is closed",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkMuted
                                )
                            }
                            ClaySwitch(
                                checked = config.autoPilotEnabled,
                                onCheckedChange = onToggleAutoPilot,
                                modifier = Modifier.testTag("comm_autopilot_messaging_switch")
                            )
                        }

                        ClaySegmentedBar(
                            items = listOf(
                                MessagingAutoPilotMode.ASK_BEFORE_REPLYING,
                                MessagingAutoPilotMode.FULL_AUTONOMOUS
                            ),
                            selected = config.messagingMode,
                            onSelect = onSetMessagingMode,
                            activeLabelColor = if (config.messagingMode == MessagingAutoPilotMode.FULL_AUTONOMOUS) {
                                palette.terracottaAccentText
                            } else {
                                palette.tealAccentText
                            },
                            labelProvider = { mode ->
                                when (mode) {
                                    MessagingAutoPilotMode.ASK_BEFORE_REPLYING -> "Ask Before Replying"
                                    MessagingAutoPilotMode.FULL_AUTONOMOUS -> "Full Auto-Reply"
                                }
                            }
                        )
                    }
                }
            }

            // 2. Exact Screenshot Card: MONITORED MESSAGING APPS (X active) with 17 Vertical ClaySwitch Rows
            item(key = "comm_monitored_apps_card") {
                val catalog = UserPersonalizationConfig.MONITORED_MESSAGING_APP_CATALOG
                val activeCount = catalog.count { config.whitelistedPackages.contains(it.packageName) }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClaySectionLabel(text = "MONITORED MESSAGING APPS")
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (activeCount > 0) palette.tealMid.copy(alpha = 0.16f) else palette.insetTop
                                )
                                .padding(horizontal = 10.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = "$activeCount active",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = if (activeCount > 0) palette.tealAccentText else palette.inkMuted
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 4.dp)
                            .padding(vertical = 4.dp)
                            .testTag("comm_monitored_apps_list")
                    ) {
                        catalog.forEachIndexed { idx, appSpec ->
                            val enabled = config.whitelistedPackages.contains(appSpec.packageName)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 11.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = appSpec.displayName,
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    color = palette.ink,
                                    modifier = Modifier.weight(1f)
                                )
                                ClaySwitch(
                                    checked = enabled,
                                    onCheckedChange = { checked ->
                                        val next = if (checked) {
                                            config.whitelistedPackages + appSpec.packageName
                                        } else {
                                            config.whitelistedPackages - appSpec.packageName
                                        }
                                        onUpdateWhitelistedPackages(next)
                                    },
                                    modifier = Modifier.testTag("comm_app_switch_${appSpec.packageName}")
                                )
                            }
                            if (idx < catalog.lastIndex) {
                                HorizontalDivider(
                                    thickness = 0.75.dp,
                                    color = palette.divider,
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 3. Quiet Hours & Custom Busy Persona Card
            item(key = "comm_quiet_hours_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 4.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "Quiet Hours & Busy Persona",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                            Text(
                                text = "Pause auto-replies during sleep hours or set a custom busy note",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted
                            )
                        }
                        ClaySwitch(
                            checked = config.quietHoursEnabled,
                            onCheckedChange = { enabled ->
                                onUpdateAutoReplySettings(enabled, null, null, null)
                            }
                        )
                    }

                    AnimatedVisibility(visible = config.quietHoursEnabled) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clayInset(palette, cornerRadius = 14.dp)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            HourStepperChip(
                                label = "Start",
                                hour24 = config.quietHoursStartHour,
                                onChange = { h -> onUpdateAutoReplySettings(null, h, null, null) }
                            )
                            Text(
                                text = "to",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.inkMuted
                            )
                            HourStepperChip(
                                label = "End",
                                hour24 = config.quietHoursEndHour,
                                onChange = { h -> onUpdateAutoReplySettings(null, null, h, null) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClayTextField(
                            value = customBusyDraft,
                            onValueChange = { customBusyDraft = it },
                            placeholder = "Custom busy message (e.g. In a meeting, will text back at 6 PM)",
                            modifier = Modifier.weight(1f)
                        )
                        ClayButtonContainer(
                            modifier = Modifier.height(44.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 13.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                onUpdateAutoReplySettings(null, null, null, customBusyDraft.trim())
                            }
                        ) {
                            Text(
                                text = "Save",
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.ink,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    }
                }
            }
        }

        // 4. Calling Mode Card (available in RULES & DEVICE tabs)
        if (activeSubTab == AutonomousCommSubTab.RULES || activeSubTab == AutonomousCommSubTab.DEVICE) {
            item(key = "comm_calling_mode_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ClaySectionLabel(text = "Calling Mode")
                    Text(
                        text = if (callingMode == CallingMode.FULL_AI_ASSISTANT) {
                            "Full AI Assistant: Stock-Android universal auto-answer + outbound auto-engage + AEC-bypass speakerphone bridge + 1-tap Take Over."
                        } else {
                            "Smart Dial & Announce: Announces caller aloud cleanly on ring, never auto-answers or touches audio."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("comm_calling_mode_full_ai"),
                            tone = if (callingMode == CallingMode.FULL_AI_ASSISTANT) ClayTone.PRIMARY else ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            onClick = { onSetCallingMode(CallingMode.FULL_AI_ASSISTANT) }
                        ) {
                            Text(
                                text = "Full AI Assistant",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (callingMode == CallingMode.FULL_AI_ASSISTANT) Color.White else palette.ink
                            )
                        }
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("comm_calling_mode_smart_dial"),
                            tone = if (callingMode == CallingMode.SMART_DIAL_AND_ANNOUNCE) ClayTone.ESPRESSO else ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            onClick = { onSetCallingMode(CallingMode.SMART_DIAL_AND_ANNOUNCE) }
                        ) {
                            Text(
                                text = "Smart Announce",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (callingMode == CallingMode.SMART_DIAL_AND_ANNOUNCE) Color.White else palette.ink
                            )
                        }
                    }
                }
            }
        }

        // 5. Autonomous Call Assistant + Auto-Answer Delay + Outgoing Fallback + Caller Filter + VIP Contact Picker
        if (activeSubTab == AutonomousCommSubTab.RULES) {
            item(key = "comm_call_assistant_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Autonomous Call Assistant",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                            Text(
                                text = if (callingMode == CallingMode.FULL_AI_ASSISTANT) {
                                    "Universal stock-Android auto-answer after ${config.pickupDelaySeconds}s"
                                } else {
                                    "Paused in Smart Announce mode (outbound smart dial stays active)"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted
                            )
                        }
                        ClaySwitch(
                            checked = config.callAssistantEnabled,
                            onCheckedChange = onToggleCallAssistant,
                            modifier = Modifier.testTag("comm_call_assistant_switch")
                        )
                    }

                    // Auto-Answer Delay Presets (3s, 6s, 10s, 15s) + ClaySlider
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 15.dp)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Incoming Auto-Answer Countdown",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                color = palette.inkSecondary
                            )
                            Text(
                                text = "${config.pickupDelaySeconds}s",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 12.sp
                                ),
                                color = palette.tealAccentText
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            RING_DELAY_PRESETS.forEach { sec ->
                                val active = config.pickupDelaySeconds == sec
                                ClayButtonContainer(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(34.dp),
                                    tone = if (active) ClayTone.TEAL else ClayTone.SOFT,
                                    cornerRadius = 10.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = { onSetPickupDelay(sec) }
                                ) {
                                    Text(
                                        text = "${sec}s",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 12.sp
                                        ),
                                        color = if (active) Color.White else palette.ink
                                    )
                                }
                            }
                        }
                        ClaySlider(
                            value = config.pickupDelaySeconds.coerceIn(3, 15).toFloat(),
                            onValueChange = { onSetPickupDelay(it.roundToInt().coerceIn(3, 15)) },
                            valueRange = 3f..15f,
                            accentTone = ClayTone.TEAL
                        )

                        HorizontalDivider(thickness = 0.7.dp, color = palette.divider)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Outgoing AI Ring Fallback Timeout",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                color = palette.inkSecondary
                            )
                            Text(
                                text = "${config.outgoingPickupFallbackSeconds}s",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 12.sp
                                ),
                                color = palette.terracottaAccentText
                            )
                        }
                        ClaySlider(
                            value = config.outgoingPickupFallbackSeconds.coerceIn(4, 20).toFloat(),
                            onValueChange = { sec ->
                                onUpdateCallAudioSettings(null, null, null, sec.roundToInt().coerceIn(4, 20))
                            },
                            valueRange = 4f..20f,
                            accentTone = ClayTone.PRIMARY
                        )
                    }

                    ClaySectionLabel(text = "Incoming Caller Filter")
                    val filterRows = listOf(
                        listOf("all" to "All Callers", "unknown_only" to "Unknown Only"),
                        listOf("contacts_only" to "Contacts Only", "vip_exclude" to "VIP Exclude")
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        filterRows.forEach { rowItems ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                rowItems.forEach { (key, label) ->
                                    val active = config.callFilterMode == key
                                    ClayButtonContainer(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp),
                                        tone = if (active) ClayTone.ESPRESSO else ClayTone.SOFT,
                                        cornerRadius = 13.dp,
                                        enforceMinTouchTarget = false,
                                        onClick = { onSetCallFilterMode(key) }
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                            color = if (active) Color.White else palette.ink
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // VIP Bypass Numbers manager + Contact Vault Quick-Pick
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 15.dp)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "VIP Bypass Numbers (${config.vipExcludedNumbers.size})",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                color = palette.inkSecondary
                            )
                            if (contacts.isNotEmpty()) {
                                ClayButtonContainer(
                                    modifier = Modifier.height(28.dp),
                                    tone = ClayTone.SOFT,
                                    cornerRadius = 9.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = { showVipContactPicker = !showVipContactPicker }
                                ) {
                                    Text(
                                        text = if (showVipContactPicker) "Hide Picker" else "Pick Contact",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.tealAccentText,
                                        modifier = Modifier.padding(horizontal = 8.dp)
                                    )
                                }
                            }
                        }

                        AnimatedVisibility(visible = showVipContactPicker && contacts.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                contacts.filter { it.phone.isNotBlank() }.take(12).forEach { ct ->
                                    val selected = config.vipExcludedNumbers.contains(ct.phone)
                                    ClayButtonContainer(
                                        modifier = Modifier.height(30.dp),
                                        tone = if (selected) ClayTone.TEAL else ClayTone.SOFT,
                                        cornerRadius = 9.dp,
                                        enforceMinTouchTarget = false,
                                        onClick = {
                                            val next = if (selected) {
                                                config.vipExcludedNumbers - ct.phone
                                            } else {
                                                config.vipExcludedNumbers + ct.phone
                                            }
                                            onUpdateVipNumbers(next)
                                        }
                                    ) {
                                        Text(
                                            text = ct.name,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (selected) Color.White else palette.ink,
                                            modifier = Modifier.padding(horizontal = 8.dp)
                                        )
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ClayTextField(
                                value = vipNumberDraft,
                                onValueChange = { vipNumberDraft = it },
                                placeholder = "+91 98765 43210",
                                monospace = true,
                                modifier = Modifier.weight(1f)
                            )
                            ClayButtonContainer(
                                modifier = Modifier.height(46.dp),
                                tone = ClayTone.TEAL,
                                cornerRadius = 13.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    val clean = vipNumberDraft.trim()
                                    if (clean.isNotEmpty()) {
                                        onUpdateVipNumbers(config.vipExcludedNumbers + clean)
                                        vipNumberDraft = ""
                                    }
                                }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(Icons.Filled.Add, null, tint = Color.White, modifier = Modifier.size(16.dp))
                                    Text("Add", style = MaterialTheme.typography.labelLarge, color = Color.White)
                                }
                            }
                        }
                        if (config.vipExcludedNumbers.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                config.vipExcludedNumbers.forEach { number ->
                                    Row(
                                        modifier = Modifier
                                            .claySoftSurface(palette, cornerRadius = 10.dp)
                                            .padding(horizontal = 9.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = number,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = JetBrainsMonoFontFamily
                                            ),
                                            color = palette.ink
                                        )
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = "Remove VIP number",
                                            tint = palette.inkMuted,
                                            modifier = Modifier
                                                .size(14.dp)
                                                .clayTactileClickable(cornerRadius = 7.dp) {
                                                    onUpdateVipNumbers(config.vipExcludedNumbers - number)
                                                }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 6. Call Audio Routing & Remote Audibility Self-Test Card
            item(key = "comm_call_audio_routing_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 4.dp)
                        .padding(14.dp)
                        .testTag("comm_call_audio_card"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ClaySectionLabel(text = "Call Audio & Remote Audibility")
                    Text(
                        text = "Choose how JARVIS routes speech into the live phone call so the remote person hears JARVIS loudly and clearly.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary
                    )

                    CallAudioProfile.entries.forEach { profile ->
                        val selected = config.callAudioProfile == profile
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (selected) palette.tealMid.copy(alpha = 0.14f) else palette.insetTop
                                )
                                .clayTactileClickable(cornerRadius = 14.dp) {
                                    onUpdateCallAudioSettings(profile, null, null, null)
                                }
                                .padding(11.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = profile.displayLabel,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = if (selected) palette.tealAccentText else palette.ink
                            )
                            Text(
                                text = profile.description,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                color = palette.inkMuted
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Speakerphone Output Volume",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                            color = palette.inkSecondary
                        )
                        Text(
                            text = "${config.callSpeakerVolumePercent}%",
                            style = MaterialTheme.typography.labelLarge.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = palette.tealAccentText
                        )
                    }
                    ClaySlider(
                        value = config.callSpeakerVolumePercent.coerceIn(50, 100).toFloat(),
                        onValueChange = { pct ->
                            onUpdateCallAudioSettings(null, pct.roundToInt().coerceIn(50, 100), null, null)
                        },
                        valueRange = 50f..100f,
                        accentTone = ClayTone.TEAL
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = "Force Speakerphone Over Bluetooth",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = palette.ink
                            )
                            Text(
                                text = "Temporarily routes AI call to built-in speaker so remote caller hears JARVIS",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                color = palette.inkMuted
                            )
                        }
                        ClaySwitch(
                            checked = config.forceSpeakerOverBluetooth,
                            onCheckedChange = { checked ->
                                onUpdateCallAudioSettings(null, null, checked, null)
                            }
                        )
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .testTag("comm_call_audio_selftest_button"),
                        tone = ClayTone.TEAL,
                        cornerRadius = 13.dp,
                        enforceMinTouchTarget = false,
                        onClick = onRunCallAudioSelfTest
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Filled.GraphicEq, null, tint = Color.White, modifier = Modifier.size(17.dp))
                            Text(
                                text = if (isRunningCallAudioSelfTest) "Running 3s Audio Self-Test..." else "Run 3s Call Audio Self-Test",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White
                            )
                        }
                    }

                    callAudioSelfTestResult?.let { res ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(13.dp))
                                .background(if (res.ok) palette.successSurface else palette.warningSurface)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = res.summary,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = if (res.ok) palette.tealAccentText else palette.warningInk
                            )
                            Text(
                                text = "Speaker pinned: ${if (res.speakerPinned) "Yes" else "Fallback"} · Mic pickup RMS: ${"%.3f".format(res.measuredMicRms)}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = palette.inkSecondary
                            )
                        }
                    }
                }
            }
        }

        // =====================================================================
        // MSGS TAB: Editable Pending Drafts + Persistent Auto-Reply History Log
        // =====================================================================
        if (activeSubTab == AutonomousCommSubTab.MSGS) {
            if (pendingDrafts.isNotEmpty()) {
                item(key = "comm_pending_drafts_header") {
                    ClaySectionLabel(text = "Pending Approval Drafts (${pendingDrafts.size})")
                }
                items(pendingDrafts, key = { "draft_${it.key}_${it.timestampMs}" }) { draft ->
                    val currentEdit = draftReplyEdits[draft.key] ?: draft.generatedReply
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 20.dp, elevationDp = 4.dp)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${draft.appLabel} · ${draft.senderName}",
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp),
                                color = palette.ink,
                                modifier = Modifier.weight(1f)
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(palette.terracottaMid.copy(alpha = 0.16f))
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "Awaiting Approval",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.terracottaAccentText
                                )
                            }
                        }
                        Text(
                            text = draft.messageText,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary
                        )
                        ClayTextField(
                            value = currentEdit,
                            onValueChange = { draftReplyEdits[draft.key] = it },
                            placeholder = "Edit JARVIS reply before sending...",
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
                                    .height(40.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 12.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    draftReplyEdits.remove(draft.key)
                                    onDismissDraft(draft.key)
                                }
                            ) {
                                Text("Dismiss", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                            }
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1.3f)
                                    .height(40.dp),
                                tone = ClayTone.TEAL,
                                cornerRadius = 12.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    val finalReply = currentEdit.trim()
                                    if (finalReply.isNotEmpty()) {
                                        draftReplyEdits.remove(draft.key)
                                        onApproveDraft(draft.key, finalReply)
                                    }
                                }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Send, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                    Text("Approve & Send", style = MaterialTheme.typography.labelLarge, color = Color.White)
                                }
                            }
                        }
                    }
                }
            }

            item(key = "comm_history_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ClaySectionLabel(
                        text = "Auto-Reply History (${incomingChats.size})",
                        modifier = Modifier.weight(1f)
                    )
                    if (incomingChats.isNotEmpty()) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(32.dp)
                                .testTag("comm_clear_reply_history_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 10.dp,
                            enforceMinTouchTarget = false,
                            onClick = onClearAutoReplyHistory
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Filled.DeleteSweep, null, tint = palette.terracottaAccentText, modifier = Modifier.size(14.dp))
                                Text("Clear Log", style = MaterialTheme.typography.labelSmall, color = palette.terracottaAccentText)
                            }
                        }
                    }
                }
            }

            if (incomingChats.isEmpty()) {
                item(key = "comm_empty_msgs") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 22.dp)
                            .padding(horizontal = 20.dp, vertical = 26.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .claySurface(palette, cornerRadius = 15.dp, elevationDp = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ChatBubbleOutline,
                                contentDescription = null,
                                tint = palette.tealAccentText,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Text(
                            text = "No autonomous messages yet",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        Text(
                            text = "Enable one or more apps under Rules -> Monitored Messaging Apps. Background auto-replies persist here even across restarts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                items(incomingChats.take(40), key = { "${it.key}_${it.timestampMs}" }) { chat ->
                    val statusBadge = when (chat.status) {
                        "auto_sent" -> "Auto-Sent" to palette.tealAccentText
                        "approved_sent" -> "Sent" to palette.tealAccentText
                        "queued_draft" -> "Draft" to palette.terracottaAccentText
                        "skipped" -> "Skipped" to palette.inkMuted
                        "failed" -> "Failed" to palette.terracottaAccentText
                        else -> "Received" to palette.inkSecondary
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 18.dp)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${chat.appLabel} · ${chat.senderName}",
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                                color = palette.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = statusBadge.first,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = statusBadge.second
                            )
                        }
                        Text(
                            text = chat.messageText,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary
                        )
                        if (chat.generatedReply.isNotBlank()) {
                            Text(
                                text = "JARVIS: ${chat.generatedReply}",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = palette.tealAccentText
                            )
                        }
                        val meta = listOfNotNull(
                            timeFormatter.format(Date(chat.timestampMs)),
                            chat.skipReason.takeIf { it.isNotBlank() }?.let { "Reason: $it" }
                        ).joinToString(" · ")
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                            color = palette.inkMuted
                        )
                    }
                }
            }
        }

        // =====================================================================
        // PROFILE TAB: Clean-Slate Identity ("Sir" until user enters their name)
        // + 8-Language Greeting Preview
        // =====================================================================
        if (activeSubTab == AutonomousCommSubTab.PROFILE) {
            item(key = "comm_profile_card") {
                val cleanName = userNameDraft.trim()
                val cleanHonorific = if (honorificDraft.equals("None", ignoreCase = true)) "" else honorificDraft.trim()
                val cleanAssistant = assistantDraft.trim().ifBlank { "JARVIS" }
                val addressedOwner = when {
                    cleanName.isEmpty() -> cleanHonorific.ifEmpty { "Sir" }
                    cleanHonorific.isEmpty() -> cleanName
                    else -> "$cleanName $cleanHonorific"
                }
                val previewSentence = buildLocalizedGreetingPreview(
                    localeCode = greetingPreviewLang,
                    assistantName = cleanAssistant,
                    addressedOwner = addressedOwner
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ClaySectionLabel(text = "Assistant & User Identity")
                    Text(
                        text = "Leave Your Name blank to be addressed strictly as \"Sir\" until you introduce yourself.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ClayTextField(
                            value = userNameDraft,
                            onValueChange = { userNameDraft = it },
                            placeholder = "Your Name (optional)",
                            modifier = Modifier.weight(1f)
                        )
                        ClayTextField(
                            value = assistantDraft,
                            onValueChange = { assistantDraft = it },
                            placeholder = "Assistant Name",
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // 5 Sculpted Honorific Presets
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        HONORIFIC_PRESETS.forEach { preset ->
                            val active = honorificDraft.equals(preset, ignoreCase = true) ||
                                (preset == "None" && honorificDraft.isBlank())
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(36.dp),
                                tone = if (active) ClayTone.ESPRESSO else ClayTone.SOFT,
                                cornerRadius = 11.dp,
                                enforceMinTouchTarget = false,
                                onClick = { honorificDraft = if (preset == "None") "" else preset }
                            ) {
                                Text(
                                    text = preset,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (active) Color.White else palette.ink
                                )
                            }
                        }
                    }

                    // 8-Language Greeting Preview Selector (v87 parity)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Greeting Preview Language (8 Languages)",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.inkMuted
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            GREETING_PREVIEW_LANGUAGES.forEach { (code, label) ->
                                val active = greetingPreviewLang == code
                                ClayButtonContainer(
                                    modifier = Modifier.height(32.dp),
                                    tone = if (active) ClayTone.TEAL else ClayTone.SOFT,
                                    cornerRadius = 10.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = { greetingPreviewLang = code }
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                        color = if (active) Color.White else palette.ink,
                                        modifier = Modifier.padding(horizontal = 10.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Recessed Live Call Greeting Preview with Speak trigger
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 14.dp)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "LIVE GREETING PREVIEW",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    letterSpacing = 0.9.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = palette.inkMuted
                            )
                            ClayButtonContainer(
                                modifier = Modifier.height(28.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 9.dp,
                                enforceMinTouchTarget = false,
                                onClick = { onSpeakGreetingPreview(previewSentence) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(Icons.Filled.VolumeUp, null, tint = palette.tealAccentText, modifier = Modifier.size(13.dp))
                                    Text("Play", style = MaterialTheme.typography.labelSmall, color = palette.ink)
                                }
                            }
                        }
                        Text(
                            text = "\"$previewSentence\"",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.ink
                        )
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 14.dp,
                        onClick = {
                            onUpdateIdentity(
                                userNameDraft.trim(),
                                if (honorificDraft.equals("None", ignoreCase = true)) "" else honorificDraft.trim(),
                                assistantDraft.trim().ifBlank { "JARVIS" }
                            )
                        }
                    ) {
                        Text(
                            text = "Save Greeting Identity",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White
                        )
                    }
                }
            }
        }

        // =====================================================================
        // DEVICE TAB: OEM Compatibility Checklist + Optional JARVIS Phone Bridge
        // =====================================================================
        if (activeSubTab == AutonomousCommSubTab.DEVICE) {
            oemReport?.let { report ->
                item(key = "comm_oem_diagnostics_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 4.dp)
                            .padding(14.dp)
                            .testTag("comm_oem_diagnostics_card"),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Device & Required Permissions",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.ink
                                )
                                Text(
                                    text = "${report.manufacturer} ${report.model} · API ${report.sdkInt} (${report.oemFamily})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkMuted
                                )
                            }
                            ClayButtonContainer(
                                modifier = Modifier.height(34.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 10.dp,
                                enforceMinTouchTarget = false,
                                onClick = onRefreshOemReport
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = "Refresh Diagnostics",
                                    tint = palette.tealAccentText,
                                    modifier = Modifier
                                        .padding(horizontal = 8.dp)
                                        .size(16.dp)
                                )
                            }
                        }

                        Text(
                            text = report.guidanceSummary,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = palette.inkSecondary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clayInset(palette, cornerRadius = 12.dp)
                                .padding(10.dp)
                        )

                        report.checks.forEachIndexed { idx, check ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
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
                                        imageVector = if (check.granted) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                                        contentDescription = null,
                                        tint = if (check.granted) palette.tealAccentText else palette.terracottaAccentText,
                                        modifier = Modifier.size(17.dp)
                                    )
                                    Column {
                                        Text(
                                            text = check.title,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            color = palette.ink
                                        )
                                        Text(
                                            text = check.description,
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                            color = palette.inkMuted,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (check.granted) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(palette.tealMid.copy(alpha = 0.14f))
                                            .padding(horizontal = 9.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = "Ready",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = palette.tealAccentText
                                        )
                                    }
                                } else {
                                    ClayButtonContainer(
                                        modifier = Modifier.height(34.dp),
                                        tone = ClayTone.PRIMARY,
                                        cornerRadius = 11.dp,
                                        enforceMinTouchTarget = false,
                                        onClick = { onOpenOemPermissionScreen(check.key) }
                                    ) {
                                        Text(
                                            text = "Fix",
                                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 12.dp)
                                        )
                                    }
                                }
                            }
                            if (idx < report.checks.lastIndex) {
                                HorizontalDivider(thickness = 0.6.dp, color = palette.divider)
                            }
                        }
                    }
                }
            }

            item(key = "comm_jarvis_phone_bridge_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Optional: JARVIS Phone Companion",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (isBridgeConnected) palette.successSurface else palette.insetTop
                                )
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isBridgeConnected) palette.tealAccentText else palette.terracottaAccentText
                                    )
                            )
                            Text(
                                text = if (isBridgeConnected) "Connected" else "Optional",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (isBridgeConnected) palette.tealAccentText else palette.inkSecondary
                            )
                        }
                    }
                    Text(
                        text = "$bridgeStatusText (Universal Stock-Android calling works even without this companion.)",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary
                    )

                    ClayTextField(
                        value = pairingTokenDraft,
                        onValueChange = { pairingTokenDraft = it },
                        placeholder = "Shared Pairing Token",
                        monospace = true
                    )
                    ClayTextField(
                        value = companionPkgDraft,
                        onValueChange = { companionPkgDraft = it },
                        placeholder = "Companion Package",
                        monospace = true
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp),
                            tone = ClayTone.TEAL,
                            cornerRadius = 14.dp,
                            onClick = {
                                onUpdateBridgeConfig(pairingTokenDraft.trim(), companionPkgDraft.trim())
                                onReconnectBridge()
                            }
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(17.dp)
                                )
                                Text(
                                    text = "Save & Reconnect",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color.White
                                )
                            }
                        }
                        ClayButtonContainer(
                            modifier = Modifier.height(46.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            onClick = onOpenDialerApp
                        ) {
                            Text(
                                text = "Open Dialer",
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.ink,
                                modifier = Modifier.padding(horizontal = 14.dp)
                            )
                        }
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 13.dp,
                        enforceMinTouchTarget = false,
                        onClick = onVerifyVoiceAndSpeaker
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.RecordVoiceOver,
                                contentDescription = null,
                                tint = palette.tealAccentText,
                                modifier = Modifier.size(17.dp)
                            )
                            Text(
                                text = "Verify Voice & Speakerphone",
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.ink
                            )
                        }
                    }
                }
            }
        }

        // =====================================================================
        // VAULT TAB: Call Recordings Audio Vault (28-bar waveform + transcripts)
        // =====================================================================
        if (activeSubTab == AutonomousCommSubTab.VAULT) {
            item(key = "comm_vault_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ClaySectionLabel(
                        text = "Call Recordings Vault (${recordings.size})",
                        modifier = Modifier.weight(1f)
                    )
                    if (playbackState.activeRecordingId > 0L) {
                        ClayButtonContainer(
                            modifier = Modifier.height(34.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 11.dp,
                            enforceMinTouchTarget = false,
                            onClick = onStopPlayback
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Filled.Stop, null, tint = palette.ink, modifier = Modifier.size(14.dp))
                                Text("Stop", style = MaterialTheme.typography.labelSmall, color = palette.ink)
                            }
                        }
                    }
                }
            }

            if (recordings.isEmpty()) {
                item(key = "comm_vault_empty") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 22.dp)
                            .padding(horizontal = 20.dp, vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .claySurface(palette, cornerRadius = 15.dp, elevationDp = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PhoneInTalk,
                                contentDescription = null,
                                tint = palette.terracottaAccentText,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Text(
                            text = "No call recordings yet",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        Text(
                            text = "16kHz Dual-Track WAV recordings and call transcripts appear here automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                items(recordings, key = { it.id }) { rec ->
                    val isCurrentRec = playbackState.activeRecordingId == rec.id
                    val isPlayingThis = isCurrentRec && playbackState.isPlaying
                    val transcriptBubbles = remember(rec.transcriptJson) { parseTranscriptBubbles(rec.transcriptJson) }
                    val transcriptExpanded = expandedTranscripts[rec.id] == true
                    val maxSec = (if (isCurrentRec) playbackState.totalDurationSec else rec.durationSeconds).coerceAtLeast(1)
                    val progressFraction = if (isCurrentRec) {
                        (playbackState.currentPositionSec.toFloat() / maxSec.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 20.dp)
                            .padding(14.dp)
                            .testTag("audio_vault_item_${rec.id}"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = rec.callerName.ifBlank { rec.phoneNumber.ifBlank { "Caller" } },
                                    style = MaterialTheme.typography.titleMedium,
                                    color = palette.ink
                                )
                                Text(
                                    text = "${rec.callType} · ${formatDurationMmSs(rec.durationSeconds)} · ${rec.detectedLanguage} · ${timeFormatter.format(Date(rec.timestampMs))}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkMuted
                                )
                                if (rec.callerRmsDb > -95.0 || rec.assistantRmsDb > -95.0) {
                                    Text(
                                        text = "Caller ${rec.callerRmsDb.toInt()} dBFS · AI ${rec.assistantRmsDb.toInt()} dBFS · ${rec.callOutcome}",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = JetBrainsMonoFontFamily
                                        ),
                                        color = palette.inkSecondary
                                    )
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ClayButtonContainer(
                                    modifier = Modifier.size(46.dp),
                                    tone = if (isPlayingThis) ClayTone.PRIMARY else ClayTone.TEAL,
                                    cornerRadius = 14.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = { onPlayRecording(rec.id) }
                                ) {
                                    Icon(
                                        imageVector = if (isPlayingThis) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                        contentDescription = if (isPlayingThis) "Pause Recording" else "Play Recording",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                ClayButtonContainer(
                                    modifier = Modifier.size(40.dp),
                                    tone = ClayTone.SOFT,
                                    cornerRadius = 13.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = { onShareRecording(rec) }
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Share,
                                        contentDescription = "Share WAV Recording",
                                        tint = palette.ink,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                ClayButtonContainer(
                                    modifier = Modifier.size(40.dp),
                                    tone = ClayTone.SOFT,
                                    cornerRadius = 13.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = { onDeleteRecording(rec.id) }
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = "Delete Recording",
                                        tint = palette.inkMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        if (rec.diagnosticsBadge.isNotBlank()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.warningSurface)
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = palette.warningInk,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = "${rec.diagnosticsBadge} (${rec.callerRmsDb.toInt()} dBFS)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.warningInk
                                )
                            }
                        }

                        if (isCurrentRec) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clayInset(palette, cornerRadius = 14.dp)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(28.dp),
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    WAVEFORM_BARS.forEachIndexed { idx, amp ->
                                        val barRatio = idx.toFloat() / WAVEFORM_BARS.size.toFloat()
                                        val played = barRatio <= progressFraction
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height((26.dp * amp).coerceAtLeast(5.dp))
                                                .clip(RoundedCornerShape(999.dp))
                                                .background(
                                                    if (played) palette.tealMid
                                                    else palette.inkMuted.copy(alpha = 0.28f)
                                                )
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = formatDurationMmSs(playbackState.currentPositionSec),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = JetBrainsMonoFontFamily
                                        ),
                                        color = palette.ink
                                    )
                                    Text(
                                        text = formatDurationMmSs(maxSec),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = JetBrainsMonoFontFamily
                                        ),
                                        color = palette.inkMuted
                                    )
                                }

                                ClaySlider(
                                    value = playbackState.currentPositionSec.coerceIn(0, maxSec).toFloat(),
                                    onValueChange = { pos -> onSeekRecording(pos.toInt()) },
                                    valueRange = 0f..maxSec.toFloat(),
                                    accentTone = ClayTone.TEAL
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        ClayButtonContainer(
                                            modifier = Modifier.height(32.dp),
                                            tone = ClayTone.SOFT,
                                            cornerRadius = 10.dp,
                                            enforceMinTouchTarget = false,
                                            onClick = {
                                                onSeekRecording((playbackState.currentPositionSec - 10).coerceAtLeast(0))
                                            }
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                Icon(Icons.Filled.Replay10, "Back 10s", tint = palette.ink, modifier = Modifier.size(15.dp))
                                                Text("-10s", style = MaterialTheme.typography.labelSmall, color = palette.ink)
                                            }
                                        }
                                        ClayButtonContainer(
                                            modifier = Modifier.height(32.dp),
                                            tone = ClayTone.SOFT,
                                            cornerRadius = 10.dp,
                                            enforceMinTouchTarget = false,
                                            onClick = {
                                                onSeekRecording((playbackState.currentPositionSec + 10).coerceAtMost(maxSec))
                                            }
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                Icon(Icons.Filled.Forward10, "Forward 10s", tint = palette.ink, modifier = Modifier.size(15.dp))
                                                Text("+10s", style = MaterialTheme.typography.labelSmall, color = palette.ink)
                                            }
                                        }
                                    }

                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        PLAYBACK_SPEED_OPTIONS.forEach { (speedVal, label) ->
                                            val active = kotlin.math.abs(playbackState.playbackSpeed - speedVal) < 0.1f
                                            ClayButtonContainer(
                                                modifier = Modifier.height(32.dp),
                                                tone = if (active) ClayTone.TEAL else ClayTone.SOFT,
                                                cornerRadius = 9.dp,
                                                enforceMinTouchTarget = false,
                                                onClick = { onSetRecordingSpeed(speedVal) }
                                            ) {
                                                Text(
                                                    text = label,
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 11.sp
                                                    ),
                                                    color = if (active) Color.White else palette.ink,
                                                    modifier = Modifier.padding(horizontal = 7.dp)
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(2.dp))
                                        ClayButtonContainer(
                                            modifier = Modifier.height(32.dp),
                                            tone = ClayTone.SOFT,
                                            cornerRadius = 9.dp,
                                            enforceMinTouchTarget = false,
                                            onClick = onToggleRecordingRoute
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.VolumeUp,
                                                contentDescription = if (playbackState.outputRouteSpeaker) "Speaker" else "Earpiece",
                                                tint = if (playbackState.outputRouteSpeaker) palette.tealAccentText else palette.inkMuted,
                                                modifier = Modifier
                                                    .padding(horizontal = 7.dp)
                                                    .size(15.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (transcriptBubbles.isNotEmpty()) {
                            ClayButtonContainer(
                                modifier = Modifier.height(40.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 12.dp,
                                enforceMinTouchTarget = false,
                                onClick = { expandedTranscripts[rec.id] = !transcriptExpanded }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Forum,
                                        contentDescription = null,
                                        tint = palette.tealAccentText,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = if (transcriptExpanded) {
                                            "Hide Transcript"
                                        } else {
                                            "Transcript (${transcriptBubbles.size} turns)"
                                        },
                                        style = MaterialTheme.typography.labelLarge,
                                        color = palette.ink
                                    )
                                }
                            }

                            AnimatedVisibility(visible = transcriptExpanded) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clayInset(palette, cornerRadius = 14.dp)
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    transcriptBubbles.forEach { turn ->
                                        val isJarvis = turn.speaker.equals("JARVIS", ignoreCase = true)
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (isJarvis) palette.successSurface else palette.cardBottom)
                                                .padding(8.dp)
                                        ) {
                                            Column {
                                                Text(
                                                    text = if (isJarvis) {
                                                        config.assistantName
                                                    } else {
                                                        rec.callerName.ifBlank { "Caller" }
                                                    },
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (isJarvis) {
                                                        palette.tealAccentText
                                                    } else {
                                                        palette.terracottaAccentText
                                                    }
                                                )
                                                Text(
                                                    text = turn.text,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = palette.ink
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
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun HourStepperChip(
    label: String,
    hour24: Int,
    onChange: (Int) -> Unit
) {
    val palette = JarvisTheme.clay
    val display = String.format(Locale.US, "%02d:00", hour24.coerceIn(0, 23))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = palette.inkMuted)
        ClayButtonContainer(
            modifier = Modifier.size(28.dp),
            tone = ClayTone.SOFT,
            cornerRadius = 8.dp,
            enforceMinTouchTarget = false,
            onClick = { onChange((hour24 + 23) % 24) }
        ) {
            Text("-", style = MaterialTheme.typography.labelMedium, color = palette.ink)
        }
        Text(
            text = display,
            style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.SemiBold
            ),
            color = palette.ink
        )
        ClayButtonContainer(
            modifier = Modifier.size(28.dp),
            tone = ClayTone.SOFT,
            cornerRadius = 8.dp,
            enforceMinTouchTarget = false,
            onClick = { onChange((hour24 + 1) % 24) }
        ) {
            Text("+", style = MaterialTheme.typography.labelMedium, color = palette.ink)
        }
    }
}

private fun buildLocalizedGreetingPreview(
    localeCode: String,
    assistantName: String,
    addressedOwner: String
): String = when (localeCode) {
    "hi-IN" -> "Namaste, main $assistantName bol raha hoon, $addressedOwner ka personal assistant. Woh abhi busy hain—bataiye main aapki kya madad kar sakta hoon?"
    "bn-IN" -> "Nomoshkar, ami $assistantName bolchi, $addressedOwner-er personal assistant. Uni ekhon busy achen—bolun ami apnake ki bhabe shahajjo korte pari?"
    "ta-IN" -> "Vanakkam, naan $assistantName pesugiren, $addressedOwner-in personal assistant. Avargal ippo busy-aa irukkanga—epdi udhavi seyyalaam?"
    "te-IN" -> "Namaskaram, nenu $assistantName matladutunnanu, $addressedOwner personal assistant. Vaaru ipudu busy-ga unnaru—nenu meeku ela sahayam cheyagalanu?"
    "mr-IN" -> "Namaskar, mi $assistantName boltoy, $addressedOwner cha personal assistant. Te sadhya busy aahet—sanga mi tumchi kay madat karu shakto?"
    "gu-IN" -> "Namaste, hu $assistantName bolu chhu, $addressedOwner no personal assistant. Te haal busy chhe—kaho hu tamari shu madad kari shaku?"
    "kn-IN" -> "Namaskara, naanu $assistantName mathadthaidini, $addressedOwner avara personal assistant. Avaru eega busy iddare—naanu hege sahaya madabahudu?"
    else -> "Hello! This is $assistantName, $addressedOwner's personal assistant. They are unavailable right now—how may I help you?"
}

private fun parseTranscriptBubbles(rawJson: String): List<TranscriptBubbleUi> {
    if (rawJson.isBlank() || rawJson == "[]") return emptyList()
    return try {
        val arr = JSONArray(rawJson)
        val out = ArrayList<TranscriptBubbleUi>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val text = obj.optString("text", "").trim()
            if (text.isNotEmpty()) {
                out.add(
                    TranscriptBubbleUi(
                        speaker = obj.optString("speaker", "CALLER"),
                        text = text
                    )
                )
            }
        }
        out
    } catch (_: Exception) {
        emptyList()
    }
}
