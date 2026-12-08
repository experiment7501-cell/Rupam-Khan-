package com.jarvis.assistant.ui.sheets

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.autopilot.CallBriefingPlaybackState
import com.jarvis.assistant.autopilot.CallRecordingEntity
import com.jarvis.assistant.autopilot.IncomingChatNotification
import com.jarvis.assistant.autopilot.MessagingAutoPilotMode
import com.jarvis.assistant.autopilot.UserPersonalizationConfig
import com.jarvis.assistant.data.CallingMode
import com.jarvis.assistant.ui.components.formatDurationMmSs
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClaySwitch
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    var honorificDraft by remember(config.userHonorific) { mutableStateOf(config.userHonorific) }
    var assistantDraft by remember(config.assistantName) { mutableStateOf(config.assistantName) }
    val expandedTranscripts = remember { mutableStateMapOf<Long, Boolean>() }
    val timeFormatter = remember { SimpleDateFormat("MMM d, hh:mm a", Locale.US) }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("autonomous_comm_lazy_list"),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header with Back to Settings button matching AutonomousCommunicationSheet.tsx
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ClayButtonContainer(
                        modifier = Modifier.height(38.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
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
                                modifier = Modifier.size(16.dp)
                            )
                            Text("Settings", style = MaterialTheme.typography.labelSmall, color = palette.ink)
                        }
                    }
                    Column {
                        Text("Autonomous Comm", style = MaterialTheme.typography.titleLarge, color = palette.ink)
                        Text("JARVIS Phone Bridge + Auto-Pilot", style = MaterialTheme.typography.bodySmall, color = palette.inkMuted)
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = palette.ink)
                }
            }
        }

        // 5 Segmented Sub-Tabs matching AutonomousCommunicationSheet.tsx (Rules, Msgs, Vault, Profile, Device)
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clayInset(palette, cornerRadius = 16.dp)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                AutonomousCommSubTab.entries.forEach { tab ->
                    val active = activeSubTab == tab
                    ClayButtonContainer(
                        modifier = Modifier.weight(1f).height(38.dp),
                        tone = if (active) ClayTone.TEAL else ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        onClick = { activeSubTab = tab }
                    ) {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) Color.White else palette.ink
                        )
                    }
                }
            }
        }

        // Always keep Calling Mode card available in RULES tab (default) so comm_calling_mode_* testTags work out of the box
        if (activeSubTab == AutonomousCommSubTab.RULES || activeSubTab == AutonomousCommSubTab.DEVICE) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 20.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Calling Mode", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                    Text(
                        text = if (callingMode == CallingMode.FULL_AI_ASSISTANT) {
                            "Full AI Assistant: Half-duplex Gemini Live voice + Dual-Track WAV recording + 1-tap Take Over."
                        } else {
                            "Smart Dial & Announce: Announces caller aloud cleanly on ring, never auto-answers or touches audio."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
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

        if (activeSubTab == AutonomousCommSubTab.RULES) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 20.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Autonomous Call Assistant", style = MaterialTheme.typography.titleMedium, color = palette.ink)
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
                        ClaySwitch(checked = config.callAssistantEnabled, onCheckedChange = onToggleCallAssistant)
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        listOf("all" to "All", "unknown_only" to "Unknown", "contacts_only" to "Contacts", "vip_exclude" to "VIP Excl").forEach { (key, label) ->
                            val active = config.callFilterMode == key
                            ClayButtonContainer(
                                modifier = Modifier.weight(1f).height(48.dp),
                                tone = if (active) ClayTone.ESPRESSO else ClayTone.SOFT,
                                cornerRadius = 12.dp,
                                onClick = { onSetCallFilterMode(key) }
                            ) {
                                Text(label, style = MaterialTheme.typography.labelSmall, color = if (active) Color.White else palette.ink)
                            }
                        }
                    }
                }
            }
        }

        if (activeSubTab == AutonomousCommSubTab.RULES || activeSubTab == AutonomousCommSubTab.MSGS) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 20.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Messaging Auto-Pilot", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                            Text("WhatsApp, Telegram, Instagram & SMS replies", style = MaterialTheme.typography.bodySmall, color = palette.inkMuted)
                        }
                        ClaySwitch(checked = config.autoPilotEnabled, onCheckedChange = onToggleAutoPilot)
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        val isAuto = config.messagingMode == MessagingAutoPilotMode.FULL_AUTONOMOUS
                        ClayButtonContainer(
                            modifier = Modifier.weight(1f).height(48.dp),
                            tone = if (isAuto) ClayTone.PRIMARY else ClayTone.SOFT,
                            cornerRadius = 12.dp,
                            onClick = { onSetMessagingMode(MessagingAutoPilotMode.FULL_AUTONOMOUS) }
                        ) {
                            Text("Full Auto", style = MaterialTheme.typography.labelLarge, color = if (isAuto) Color.White else palette.ink)
                        }
                        ClayButtonContainer(
                            modifier = Modifier.weight(1f).height(48.dp),
                            tone = if (!isAuto) ClayTone.PRIMARY else ClayTone.SOFT,
                            cornerRadius = 12.dp,
                            onClick = { onSetMessagingMode(MessagingAutoPilotMode.ASK_BEFORE_REPLYING) }
                        ) {
                            Text("Ask First", style = MaterialTheme.typography.labelLarge, color = if (!isAuto) Color.White else palette.ink)
                        }
                    }
                }
            }

            if (incomingChats.isNotEmpty()) {
                item {
                    Text("Recent Auto-Pilot Messages (${incomingChats.size})", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                }
                items(incomingChats.take(10), key = { it.key + "_" + it.timestampMs }) { chat ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 16.dp)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text("${chat.appLabel} · ${chat.senderName}", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                        Text(chat.messageText, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                        if (chat.generatedReply.isNotBlank()) {
                            Text("JARVIS: ${chat.generatedReply}", style = MaterialTheme.typography.bodySmall, color = palette.tealAccentText)
                        }
                    }
                }
            }
        }

        if (activeSubTab == AutonomousCommSubTab.RULES || activeSubTab == AutonomousCommSubTab.PROFILE) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 20.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Call Greeting Identity", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = userNameDraft,
                            onValueChange = { userNameDraft = it },
                            label = { Text("Your Name") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = honorificDraft,
                            onValueChange = { honorificDraft = it },
                            label = { Text("Honorific") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = assistantDraft,
                            onValueChange = { assistantDraft = it },
                            label = { Text("Assistant Name") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        ClayButtonContainer(
                            modifier = Modifier.height(50.dp),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 14.dp,
                            onClick = { onUpdateIdentity(userNameDraft, honorificDraft, assistantDraft) }
                        ) {
                            Text("Save", style = MaterialTheme.typography.labelLarge, color = Color.White, modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    }
                }
            }
        }

        if (activeSubTab == AutonomousCommSubTab.RULES || activeSubTab == AutonomousCommSubTab.DEVICE) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 20.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("JARVIS Phone Companion Bridge", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                    Text(bridgeStatusText, style = MaterialTheme.typography.bodySmall, color = palette.tealAccentText)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ClayButtonContainer(
                            modifier = Modifier.weight(1f).height(48.dp),
                            tone = ClayTone.TEAL,
                            cornerRadius = 14.dp,
                            onClick = onReconnectBridge
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.Refresh, null, tint = Color.White, modifier = Modifier.size(18.dp))
                                Text("Reconnect Bridge", style = MaterialTheme.typography.labelLarge, color = Color.White)
                            }
                        }
                        ClayButtonContainer(
                            modifier = Modifier.height(48.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            onClick = onOpenDialerApp
                        ) {
                            Text("Open Dialer", style = MaterialTheme.typography.labelLarge, color = palette.ink, modifier = Modifier.padding(horizontal = 14.dp))
                        }
                    }
                }
            }
        }

        if (activeSubTab == AutonomousCommSubTab.RULES || activeSubTab == AutonomousCommSubTab.VAULT) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Call Recordings Audio Vault (${recordings.size})", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                        if (playbackState.activeRecordingId > 0L) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ClayButtonContainer(
                                    modifier = Modifier.height(40.dp),
                                    tone = ClayTone.SOFT,
                                    cornerRadius = 12.dp,
                                    onClick = {
                                        val nextSpeed = when {
                                            playbackState.playbackSpeed >= 1.9f -> 1.0f
                                            playbackState.playbackSpeed >= 1.4f -> 2.0f
                                            else -> 1.5f
                                        }
                                        onSetRecordingSpeed(nextSpeed)
                                    }
                                ) {
                                    Text(
                                        text = "${playbackState.playbackSpeed}x",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.ink,
                                        modifier = Modifier.padding(horizontal = 10.dp)
                                    )
                                }
                                ClayButtonContainer(
                                    modifier = Modifier.height(40.dp),
                                    tone = ClayTone.SOFT,
                                    cornerRadius = 12.dp,
                                    onClick = onToggleRecordingRoute
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(Icons.Filled.VolumeUp, null, tint = palette.ink, modifier = Modifier.size(15.dp))
                                        Text(
                                            text = if (playbackState.outputRouteSpeaker) "Speaker" else "Earpiece",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = palette.ink
                                        )
                                    }
                                }
                                ClayButtonContainer(
                                    modifier = Modifier.height(40.dp),
                                    tone = ClayTone.SOFT,
                                    cornerRadius = 12.dp,
                                    onClick = onStopPlayback
                                ) {
                                    Row(modifier = Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Filled.Stop, null, tint = palette.ink, modifier = Modifier.size(16.dp))
                                        Text("Stop", style = MaterialTheme.typography.labelSmall, color = palette.ink)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (recordings.isEmpty()) {
                item {
                    Text(
                        text = "No call recordings yet. 16kHz Dual-Track WAV recordings and transcripts appear here automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted
                    )
                }
            } else {
                items(recordings, key = { it.id }) { rec ->
                    val isCurrentRec = playbackState.activeRecordingId == rec.id
                    val isPlayingThis = isCurrentRec && playbackState.isPlaying
                    val transcriptBubbles = remember(rec.transcriptJson) { parseTranscriptBubbles(rec.transcriptJson) }
                    val transcriptExpanded = expandedTranscripts[rec.id] == true
                    val maxSec = (if (isCurrentRec) playbackState.totalDurationSec else rec.durationSeconds).coerceAtLeast(1)

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 18.dp)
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
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.inkSecondary
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                ClayButtonContainer(
                                    modifier = Modifier.size(48.dp),
                                    tone = if (isPlayingThis) ClayTone.PRIMARY else ClayTone.TEAL,
                                    cornerRadius = 14.dp,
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
                                    Icon(Icons.Filled.Share, contentDescription = "Share WAV Recording", tint = palette.ink)
                                }
                                IconButton(onClick = { onDeleteRecording(rec.id) }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Delete Recording", tint = palette.inkMuted)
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
                                Icon(Icons.Filled.Warning, null, tint = palette.warningInk, modifier = Modifier.size(15.dp))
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
                                    .clayInset(palette, cornerRadius = 12.dp)
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = formatDurationMmSs(playbackState.currentPositionSec),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.ink
                                    )
                                    Text(
                                        text = formatDurationMmSs(maxSec),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.inkMuted
                                    )
                                }
                                Slider(
                                    value = playbackState.currentPositionSec.coerceIn(0, maxSec).toFloat(),
                                    onValueChange = { pos -> onSeekRecording(pos.toInt()) },
                                    valueRange = 0f..maxSec.toFloat()
                                )
                            }
                        }

                        if (transcriptBubbles.isNotEmpty()) {
                            ClayButtonContainer(
                                modifier = Modifier.height(40.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 12.dp,
                                onClick = { expandedTranscripts[rec.id] = !transcriptExpanded }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Filled.Forum, null, tint = palette.tealAccentText, modifier = Modifier.size(16.dp))
                                    Text(
                                        text = if (transcriptExpanded) "Hide Transcript" else "Transcript (${transcriptBubbles.size} turns)",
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
                                                    text = if (isJarvis) config.assistantName else (rec.callerName.ifBlank { "Caller" }),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (isJarvis) palette.tealAccentText else palette.terracottaAccentText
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
