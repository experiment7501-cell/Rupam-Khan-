package com.jarvis.assistant.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Forum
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.autopilot.CallBriefingPlaybackState
import com.jarvis.assistant.autopilot.CallRecordingEntity
import com.jarvis.assistant.autopilot.IncomingChatNotification
import com.jarvis.assistant.autopilot.MessagingAutoPilotMode
import com.jarvis.assistant.autopilot.UserPersonalizationConfig
import com.jarvis.assistant.data.CallingMode
import com.jarvis.assistant.ui.components.formatDurationMmSs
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
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySoftSurface
import com.jarvis.assistant.ui.theme.claySurface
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

private val SUPPORTED_CHAT_APPS = listOf(
    "com.whatsapp" to "WhatsApp",
    "com.whatsapp.w4b" to "WhatsApp Biz",
    "com.instagram.android" to "Instagram",
    "org.telegram.messenger" to "Telegram",
    "com.facebook.orca" to "Messenger",
    "com.google.android.apps.messaging" to "Messages",
    "com.samsung.android.messaging" to "Samsung SMS",
    "org.thoughtcrime.securesms" to "Signal"
)

private val GREETING_PREVIEW_LANGUAGES = listOf(
    "hi-IN" to "Hindi",
    "bn-IN" to "Bengali",
    "en-IN" to "English",
    "mr-IN" to "Marathi",
    "ta-IN" to "Tamil",
    "gu-IN" to "Gujarati",
    "te-IN" to "Telugu",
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
    onDismiss: () -> Unit,
    onBackToSettings: () -> Unit = onDismiss,
    onReconnectBridge: () -> Unit,
    onOpenDialerApp: () -> Unit,
    onUpdateIdentity: (String, String, String) -> Unit,
    onSetCallingMode: (CallingMode) -> Unit,
    onToggleAutoPilot: (Boolean) -> Unit,
    onToggleCallAssistant: (Boolean) -> Unit,
    onSetMessagingMode: (MessagingAutoPilotMode) -> Unit,
    onSetCallFilterMode: (String) -> Unit,
    onSetPickupDelay: (Int) -> Unit = {},
    onUpdateVipNumbers: (Set<String>) -> Unit = {},
    onUpdateWhitelistedPackages: (Set<String>) -> Unit = {},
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
    val context = LocalContext.current

    var activeSubTab by remember { mutableStateOf(AutonomousCommSubTab.RULES) }
    var userNameDraft by remember(config.userName) { mutableStateOf(config.userName) }
    var honorificDraft by remember(config.userHonorific) {
        mutableStateOf(config.userHonorific.ifBlank { "Sir" })
    }
    var assistantDraft by remember(config.assistantName) { mutableStateOf(config.assistantName) }
    var greetingPreviewLang by remember { mutableStateOf("hi-IN") }
    var vipNumberDraft by remember { mutableStateOf("") }
    var pairingTokenDraft by remember(config.pairingToken) { mutableStateOf(config.pairingToken) }
    var companionPkgDraft by remember(config.companionPackage) { mutableStateOf(config.companionPackage) }

    val expandedTranscripts = remember { mutableStateMapOf<Long, Boolean>() }
    val timeFormatter = remember { SimpleDateFormat("MMM d, hh:mm a", Locale.US) }

    val isBridgeConnected = bridgeStatusText.contains("connected", ignoreCase = true) &&
        !bridgeStatusText.contains("disconnected", ignoreCase = true) &&
        !bridgeStatusText.contains("not", ignoreCase = true)

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("autonomous_comm_lazy_list"),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Unified Sculpted Header with Back to Settings pill matching AutonomousCommunicationSheet.tsx
        item {
            ClaySheetHeader(
                title = "Autonomous Communication",
                subtitle = "JARVIS Phone Bridge + Auto-Pilot",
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

        // 5-Tab Recessed Segmented Bar matching AutonomousCommunicationSheet.tsx (Rules, Msgs, Vault, Profile, Device)
        item {
            ClaySegmentedBar(
                items = AutonomousCommSubTab.entries,
                selected = activeSubTab,
                onSelect = { activeSubTab = it },
                cornerRadius = 16.dp,
                activeLabelColor = palette.tealAccentText,
                labelProvider = { it.label }
            )
        }

        // Calling Mode Card (available in RULES default tab & DEVICE tab so comm_calling_mode_* testTags stay accessible)
        if (activeSubTab == AutonomousCommSubTab.RULES || activeSubTab == AutonomousCommSubTab.DEVICE) {
            item {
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
                            "Full AI Assistant: Half-duplex Gemini Live voice + Dual-Track WAV recording + 1-tap Take Over."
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

        // Autonomous Call Assistant + Auto-Answer Delay Presets + 2x2 Caller Filter + VIP Bypass Numbers
        if (activeSubTab == AutonomousCommSubTab.RULES) {
            item {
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
                                    "Auto-answer via JARVIS Phone after ${config.pickupDelaySeconds}s"
                                } else {
                                    "Paused in Smart Announce mode (outbound smart dial stays active)"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted
                            )
                        }
                        ClaySwitch(
                            checked = config.callAssistantEnabled,
                            onCheckedChange = onToggleCallAssistant
                        )
                    }

                    // Exact v87 Auto-Answer Delay Presets (3s, 6s, 10s, 15s) + fine ClaySlider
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
                                text = "Auto-Answer Delay",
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
                    }

                    ClaySectionLabel(text = "Caller Filter")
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

                    // Exact v87 VIP Bypass Numbers manager
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 15.dp)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "VIP Bypass Numbers (${config.vipExcludedNumbers.size})",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                            color = palette.inkSecondary
                        )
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
                                                .clickable {
                                                    JarvisHaptics.perform(context, HapticStyle.LIGHT)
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
        }

        // Messaging Auto-Pilot + Supported Chat Apps Chips + Recent Feed
        if (activeSubTab == AutonomousCommSubTab.RULES || activeSubTab == AutonomousCommSubTab.MSGS) {
            item {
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
                                text = "Messaging Auto-Pilot",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                            Text(
                                text = "WhatsApp, Telegram, Instagram & SMS replies",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted
                            )
                        }
                        ClaySwitch(
                            checked = config.autoPilotEnabled,
                            onCheckedChange = onToggleAutoPilot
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

                    // Exact v87 Supported Chat Apps toggle chips
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Supported Chat Apps (${config.whitelistedPackages.size} enabled)",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.inkMuted
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SUPPORTED_CHAT_APPS.forEach { (pkg, label) ->
                                val enabled = config.whitelistedPackages.contains(pkg)
                                ClayButtonContainer(
                                    modifier = Modifier.height(32.dp),
                                    tone = if (enabled) ClayTone.TEAL else ClayTone.SOFT,
                                    cornerRadius = 10.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = {
                                        val next = if (enabled) {
                                            config.whitelistedPackages - pkg
                                        } else {
                                            config.whitelistedPackages + pkg
                                        }
                                        onUpdateWhitelistedPackages(next)
                                    }
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                        color = if (enabled) Color.White else palette.ink,
                                        modifier = Modifier.padding(horizontal = 10.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (incomingChats.isEmpty() && activeSubTab == AutonomousCommSubTab.MSGS) {
                item {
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
                            text = "Incoming WhatsApp, Telegram, Instagram, and SMS drafts handled by JARVIS will appear here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else if (incomingChats.isNotEmpty()) {
                item {
                    ClaySectionLabel(text = "Recent Auto-Pilot Messages (${incomingChats.size})")
                }
                items(incomingChats.take(10), key = { it.key + "_" + it.timestampMs }) { chat ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 18.dp)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "${chat.appLabel} · ${chat.senderName}",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.ink
                        )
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
                    }
                }
            }
        }

        // Call Greeting Identity (Profile) + 8-Language Greeting Preview Picker
        if (activeSubTab == AutonomousCommSubTab.RULES || activeSubTab == AutonomousCommSubTab.PROFILE) {
            item {
                val cleanName = userNameDraft.trim().ifBlank { "User" }
                val cleanHonorific = if (honorificDraft.equals("None", ignoreCase = true)) "" else honorificDraft.trim()
                val cleanAssistant = assistantDraft.trim().ifBlank { "JARVIS" }
                val addressedOwner = listOf(cleanName, cleanHonorific)
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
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
                    ClaySectionLabel(text = "Call Greeting Identity")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ClayTextField(
                            value = userNameDraft,
                            onValueChange = { userNameDraft = it },
                            placeholder = "Your Name",
                            modifier = Modifier.weight(1f)
                        )
                        ClayTextField(
                            value = assistantDraft,
                            onValueChange = { assistantDraft = it },
                            placeholder = "Assistant Name",
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // 5 Sculpted Honorific Presets matching AutonomousCommunicationSheet.tsx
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

                    // Exact v87 8-Language Greeting Preview Selector
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Greeting Preview Language",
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

        // JARVIS Phone Companion Bridge (with Pairing Token, Companion Package & Verify Voice & Speakerphone)
        if (activeSubTab == AutonomousCommSubTab.RULES || activeSubTab == AutonomousCommSubTab.DEVICE) {
            item {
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
                            text = "JARVIS Phone Bridge",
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
                                text = if (isBridgeConnected) "Connected" else "Standby",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (isBridgeConnected) palette.tealAccentText else palette.inkSecondary
                            )
                        }
                    }
                    Text(
                        text = bridgeStatusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary
                    )

                    // Exact v87 Shared Pairing Token & Companion Package fields
                    ClayTextField(
                        value = pairingTokenDraft,
                        onValueChange = { pairingTokenDraft = it },
                        placeholder = "Shared Pairing Token",
                        monospace = true
                    )
                    ClayTextField(
                        value = companionPkgDraft,
                        onValueChange = { companionPkgDraft = it },
                        placeholder = "Companion Package (com.rupam.jarvis.phone)",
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

                    // Exact v87 Verify Voice & Speakerphone Self-Test button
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

        // Call Recordings Audio Vault (28-bar visual waveform + -10s/+10s skip + 1x/1.5x/2x + Speaker/Earpiece)
        if (activeSubTab == AutonomousCommSubTab.RULES || activeSubTab == AutonomousCommSubTab.VAULT) {
            item {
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
                item {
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
                                IconButton(onClick = { onShareRecording(rec) }) {
                                    Icon(
                                        imageVector = Icons.Filled.Share,
                                        contentDescription = "Share WAV Recording",
                                        tint = palette.ink
                                    )
                                }
                                IconButton(onClick = { onDeleteRecording(rec.id) }) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = "Delete Recording",
                                        tint = palette.inkMuted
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
                                // Exact v87 28-bar visual waveform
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

                                // -10s / +10s skip, 1x/1.5x/2x pills & Speaker/Earpiece route toggle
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

private fun buildLocalizedGreetingPreview(
    localeCode: String,
    assistantName: String,
    addressedOwner: String
): String = when (localeCode) {
    "hi-IN" -> "नमस्ते, मैं $assistantName बोल रहा हूँ, $addressedOwner का AI असिस्टेंट। बताइए मैं आपकी क्या मदद कर सकता हूँ?"
    "bn-IN" -> "হ্যালো, আমি $assistantName বলছি, $addressedOwner-এর AI অ্যাসিস্ট্যান্ট। বলুন কীভাবে সাহায্য করতে পারি?"
    "mr-IN" -> "नमस्कार, मी $assistantName बोलत आहे, $addressedOwner यांचा AI असिस्टंट. मी तुमची कशी मदत करू शकतो?"
    "ta-IN" -> "வணக்கம், நான் $assistantName பேசுகிறேன், $addressedOwner அவர்களின் AI உதவியாளர். நான் எப்படி உதவ முடியும்?"
    "gu-IN" -> "નમસ્તે, હું $assistantName બોલું છું, $addressedOwner નો AI આસિસ્ટન્ટ. હું તમને કેવી રીતે મદદ કરી શકું?"
    "te-IN" -> "నమస్కారం, నేను $assistantName మాట్లాడుతున్నాను, $addressedOwner యొక్క AI అసిస్టెంట్. నేను మీకు ఎలా సహాయం చేయగలను?"
    "kn-IN" -> "ನಮಸ್ಕಾರ, ನಾನು $assistantName ಮಾತನಾಡುತ್ತಿದ್ದೇನೆ, $addressedOwner ಅವರ AI ಸಹಾಯಕ. ನಾನು ನಿಮಗೆ ಹೇಗೆ ಸಹಾಯ ಮಾಡಬಹುದು?"
    else -> "Hello, this is $assistantName, $addressedOwner's AI assistant. How may I help you?"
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
