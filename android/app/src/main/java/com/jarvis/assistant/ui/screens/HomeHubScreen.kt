package com.jarvis.assistant.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.data.CompanionStatus
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.data.LiveSessionUiState
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.components.SculptedClayOrb
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.vision.ScreenVisionState

@Composable
fun HomeHubScreen(
    settings: JarvisSettings,
    liveState: LiveSessionUiState,
    audioLevelState: State<Float>,
    isTorchOn: Boolean,
    companionStatus: CompanionStatus,
    screenVisionState: ScreenVisionState,
    pendingRemindersCount: Int,
    memoriesCount: Int,
    contactsCount: Int,
    onOrbTap: () -> Unit,
    onSelectTab: (MainTab) -> Unit,
    onOpenSheet: (ActiveModalSheet) -> Unit,
    onToggleTorch: () -> Unit,
    onQuickPrompt: (String) -> Unit
) {
    val palette = JarvisTheme.clay

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 108.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Top Header Bar
        item(key = "home_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "J.A.R.V.I.S.",
                        style = MaterialTheme.typography.headlineMedium,
                        color = palette.ink
                    )
                    Text(
                        text = "${settings.language.nativeLabel} · Pure Native AI",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("home_torch_button"),
                        tone = if (isTorchOn) ClayTone.PRIMARY else ClayTone.SOFT,
                        cornerRadius = 16.dp,
                        onClick = onToggleTorch
                    ) {
                        Icon(
                            imageVector = if (isTorchOn) Icons.Filled.FlashlightOn else Icons.Filled.FlashlightOff,
                            contentDescription = "Toggle Flashlight",
                            tint = if (isTorchOn) Color.White else palette.ink,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("home_settings_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 16.dp,
                        onClick = { onOpenSheet(ActiveModalSheet.SETTINGS) }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = "Open Settings",
                            tint = palette.ink,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
            }
        }

        // Direct Gemini API Key Setup Guidance Banner
        if (!settings.hasGeminiApiKey) {
            item(key = "api_key_banner") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp)
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Key,
                        contentDescription = null,
                        tint = palette.terracottaAccentText,
                        modifier = Modifier.size(24.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Connect Your Gemini API Key",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.ink
                        )
                        Text(
                            text = "Direct native mode uses your local key for ultra-low-latency Live Voice & Chat.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary
                        )
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .height(44.dp)
                            .testTag("setup_api_key_button"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 14.dp,
                        onClick = { onOpenSheet(ActiveModalSheet.SETTINGS) }
                    ) {
                        Text(
                            text = "Set Key",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 14.dp)
                        )
                    }
                }
            }
        }

        // Hero Sculpted 3D Clay Orb Card
        item(key = "orb_hero_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 30.dp)
                    .padding(vertical = 22.dp, horizontal = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .clayInset(palette, cornerRadius = 14.dp)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    val badgeText = when (liveState.connectionState) {
                        LiveConnectionState.IDLE -> "TAP ORB FOR LIVE VOICE"
                        LiveConnectionState.CONNECTING -> "CONNECTING GEMINI LIVE..."
                        LiveConnectionState.LISTENING -> "LISTENING · BARGE-IN READY"
                        LiveConnectionState.SPEAKING -> "J.A.R.V.I.S. SPEAKING"
                        LiveConnectionState.THINKING -> liveState.activeToolStatus.ifBlank { "EXECUTING TOOL..." }
                        LiveConnectionState.RECONNECTING -> "RECONNECTING..."
                        LiveConnectionState.CONNECTED -> "CONNECTED"
                        LiveConnectionState.OFFLINE_FALLBACK -> "OFFLINE VOICE · ${liveState.offlineLocaleTag.ifBlank { settings.language.bcp47 }}"
                        LiveConnectionState.ERROR -> "VOICE DISCONNECTED"
                    }
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelMedium,
                        color = when {
                            liveState.connectionState == LiveConnectionState.OFFLINE_FALLBACK -> palette.warningInk
                            liveState.isActive -> palette.tealAccentText
                            else -> palette.inkMuted
                        }
                    )
                }

                Spacer(Modifier.height(10.dp))

                SculptedClayOrb(
                    connectionState = liveState.connectionState,
                    audioLevelState = audioLevelState,
                    onClick = onOrbTap,
                    size = 192.dp
                )

                Spacer(Modifier.height(8.dp))

                Text(
                    text = when {
                        liveState.liveAssistantTranscript.isNotBlank() -> liveState.liveAssistantTranscript
                        liveState.isOfflineFallback -> "Offline mode active · Auto-resumes Gemini Live when online"
                        liveState.isActive -> "Speak naturally in ${settings.language.displayLabel}"
                        else -> "How can I assist you today?"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                if (screenVisionState.active) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Screen Vision live · ${screenVisionState.framesStreamed} delta frames streamed",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.terracottaAccentText
                    )
                }

                if (companionStatus.connected) {
                    Spacer(Modifier.height(6.dp))
                    val hostPrefix = companionStatus.hostname.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
                    val toolRunning = companionStatus.activeToolName.takeIf { it.isNotBlank() }
                    Text(
                        text = if (toolRunning != null) {
                            "PC Companion running: $toolRunning"
                        } else {
                            "PC Online · $hostPrefix${companionStatus.toolCount} MCP tools (${companionStatus.latencyMs}ms)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (toolRunning != null) palette.terracottaAccentText else palette.tealAccentText
                    )
                }
            }
        }

        // Primary Action Grid (2x2)
        item(key = "primary_actions_grid") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HomeActionTile(
                        title = "Voice Call",
                        subtitle = if (liveState.isActive) "Active session" else "Gemini Live Puck",
                        icon = Icons.Filled.Call,
                        tone = if (liveState.isActive) ClayTone.TEAL else ClayTone.PRIMARY,
                        onClick = { onSelectTab(MainTab.CALL) },
                        modifier = Modifier.weight(1f).testTag("home_card_voice_call")
                    )
                    HomeActionTile(
                        title = "Live Camera",
                        subtitle = "CameraX Vision",
                        icon = Icons.Filled.Videocam,
                        tone = ClayTone.TEAL,
                        onClick = { onSelectTab(MainTab.CAMERA) },
                        modifier = Modifier.weight(1f).testTag("home_card_live_camera")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HomeActionTile(
                        title = "Reminders",
                        subtitle = "$pendingRemindersCount pending",
                        icon = Icons.Filled.Alarm,
                        tone = ClayTone.SOFT,
                        onClick = { onOpenSheet(ActiveModalSheet.REMINDERS) },
                        modifier = Modifier.weight(1f).testTag("home_card_reminders")
                    )
                    HomeActionTile(
                        title = "Auto-Pilot",
                        subtitle = "Calls & Audio Vault",
                        icon = Icons.Filled.SupportAgent,
                        tone = ClayTone.SOFT,
                        onClick = { onOpenSheet(ActiveModalSheet.AUTONOMOUS_COMM) },
                        modifier = Modifier.weight(1f).testTag("home_card_autopilot")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HomeActionTile(
                        title = "Smart Contacts",
                        subtitle = "$contactsCount saved",
                        icon = Icons.Filled.Contacts,
                        tone = ClayTone.SOFT,
                        onClick = { onOpenSheet(ActiveModalSheet.CONTACTS) },
                        modifier = Modifier.weight(1f).testTag("home_card_contacts")
                    )
                    HomeActionTile(
                        title = "Memory Bank",
                        subtitle = "$memoriesCount memories",
                        icon = Icons.Filled.Psychology,
                        tone = ClayTone.SOFT,
                        onClick = { onOpenSheet(ActiveModalSheet.MEMORY_AND_GUIDES) },
                        modifier = Modifier.weight(1f).testTag("home_card_memory")
                    )
                }
            }
        }

        // Quick Starter Prompts Strip
        item(key = "quick_prompts") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Quick Commands",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.ink
                )
                val prompts = listOf(
                    "Check my battery & device status",
                    "Turn on the flashlight",
                    "Show my pending reminders",
                    "Open WhatsApp",
                    "Summarize what you remember about me"
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    prompts.forEachIndexed { idx, prompt ->
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("quick_prompt_$idx"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 18.dp,
                            hapticStyle = HapticStyle.LIGHT,
                            onClick = { onQuickPrompt(prompt) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = palette.terracottaAccentText,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = prompt,
                                    style = MaterialTheme.typography.labelLarge,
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

@Composable
private fun HomeActionTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    tone: ClayTone,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = JarvisTheme.clay
    val isDarkFace = tone != ClayTone.SOFT
    val primaryText = if (isDarkFace) Color(0xFFFFFDF9) else palette.ink
    val secondaryText = if (isDarkFace) Color(0xD9FFFDF9) else palette.inkMuted

    ClayButtonContainer(
        modifier = modifier.height(92.dp),
        tone = tone,
        cornerRadius = 24.dp,
        hapticStyle = HapticStyle.LIGHT,
        onClick = onClick,
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = primaryText,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
