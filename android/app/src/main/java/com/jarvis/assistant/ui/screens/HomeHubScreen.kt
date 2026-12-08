package com.jarvis.assistant.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.CompanionStatus
import com.jarvis.assistant.data.DevicePermissionsHealth
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.data.LiveSessionUiState
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.components.JarvisClayOrb
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySoftSurface
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.vision.ScreenVisionState
import kotlinx.coroutines.delay

private enum class LaunchIntroPhase {
    BOOT,
    LOCK,
    READY,
    DONE
}

private data class QuickCommandSuggestion(
    val label: String,
    val prompt: String,
    val timerSeconds: Int? = null,
    val timerLabel: String? = null
)

private val DEFAULT_QUICK_COMMANDS = listOf(
    QuickCommandSuggestion(
        label = "Today’s top tech headlines",
        prompt = "Summarize today’s top 3 technology news stories concisely."
    ),
    QuickCommandSuggestion(
        label = "Check my current location",
        prompt = "Where am I right now? Use my device location."
    ),
    QuickCommandSuggestion(
        label = "Set a 5 minute focus timer",
        prompt = "Set a 5 minute timer labeled Focus Session.",
        timerSeconds = 300,
        timerLabel = "Focus Session"
    )
)

@Composable
fun HomeHubScreen(
    settings: JarvisSettings,
    userName: String,
    permissions: DevicePermissionsHealth,
    liveState: LiveSessionUiState,
    audioLevelState: State<Float>,
    isTorchOn: Boolean,
    companionStatus: CompanionStatus,
    screenVisionState: ScreenVisionState,
    pendingRemindersCount: Int,
    memoriesCount: Int,
    contactsCount: Int,
    onOrbTap: () -> Unit,
    onToggleAllTimeVoice: () -> Unit,
    onSelectTab: (MainTab) -> Unit,
    onOpenSheet: (ActiveModalSheet) -> Unit,
    onToggleTorch: () -> Unit,
    onQuickPrompt: (String) -> Unit,
    onQuickTimer: (Int, String) -> Unit = { _, _ -> }
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val displayUserName = userName.trim().ifBlank { "Sir" }

    // 3-Beat Cold-Launch Choreography matching JarvisLaunchIntro.tsx + VoiceHub.tsx
    var introPhase by rememberSaveable { mutableStateOf(LaunchIntroPhase.BOOT) }
    LaunchedEffect(Unit) {
        if (introPhase != LaunchIntroPhase.DONE) {
            delay(55L)
            JarvisHaptics.perform(context, HapticStyle.LIGHT)
            delay(725L)
            introPhase = LaunchIntroPhase.LOCK
            JarvisHaptics.perform(context, HapticStyle.MEDIUM)
            delay(380L)
            introPhase = LaunchIntroPhase.READY
            delay(790L)
            introPhase = LaunchIntroPhase.DONE
        }
    }

    val cardsAlpha by animateFloatAsState(
        targetValue = if (introPhase == LaunchIntroPhase.BOOT) 0.55f else 1f,
        animationSpec = tween(durationMillis = 320),
        label = "homeCardsRevealAlpha"
    )

    val showPermissionWarning = settings.allTimeBgVoice &&
        (!permissions.recordAudio || !permissions.batteryOptimizationIgnored)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("home_hub_list"),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 112.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Top Status Row: Centered "Enable All-Time Voice" Pill + Flashlight Quick Action
        item(key = "all_time_voice_pill_row") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val isAllTimeActive = settings.allTimeBgVoice
                    ClayButtonContainer(
                        modifier = Modifier
                            .height(38.dp)
                            .testTag("home_all_time_voice_pill"),
                        tone = if (isAllTimeActive) ClayTone.TEAL else ClayTone.SOFT,
                        cornerRadius = 19.dp,
                        onClick = onToggleAllTimeVoice
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(
                                        color = if (isAllTimeActive) Color(0xFF4ADE80) else palette.inkMuted,
                                        shape = CircleShape
                                    )
                            )
                            Icon(
                                imageVector = if (isAllTimeActive) Icons.Filled.Mic else Icons.Filled.MicOff,
                                contentDescription = null,
                                tint = if (isAllTimeActive) Color.White else palette.inkSecondary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = if (isAllTimeActive) "All-Time Listening" else "Enable All-Time Voice",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = if (isAllTimeActive) Color.White else palette.ink
                            )
                        }
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .size(38.dp)
                            .testTag("home_torch_button"),
                        tone = if (isTorchOn) ClayTone.PRIMARY else ClayTone.SOFT,
                        cornerRadius = 19.dp,
                        onClick = onToggleTorch
                    ) {
                        Icon(
                            imageVector = if (isTorchOn) Icons.Filled.FlashlightOn else Icons.Filled.FlashlightOff,
                            contentDescription = "Toggle Flashlight",
                            tint = if (isTorchOn) Color.White else palette.inkSecondary,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }

                // Subtle Amber Permission/Battery Banner (only when All-Time Voice is enabled & permission missing)
                AnimatedVisibility(
                    visible = showPermissionWarning,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(palette.warningSurface)
                            .clickable { onOpenSheet(ActiveModalSheet.SETTINGS) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.WarningAmber,
                            contentDescription = null,
                            tint = palette.warningInk,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "Mic or battery permission needed for 24/7 voice · Tap to fix",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.warningInk
                        )
                    }
                }
            }
        }

        // 2. Greeting Headline + Animated Status Subtitle (VoiceHub.tsx 1:1)
        item(key = "greeting_header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "Good to see you, $displayUserName",
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.4).sp
                    ),
                    color = palette.ink,
                    textAlign = TextAlign.Center
                )

                val subtitleText = when {
                    introPhase == LaunchIntroPhase.BOOT -> "Calibrating voice engine..."
                    introPhase == LaunchIntroPhase.LOCK -> "Systems online, $displayUserName"
                    liveState.connectionState.isTerminalError -> {
                        liveState.errorMessage.ifBlank { "API key required — tap to configure in Settings" }
                    }
                    liveState.connectionState == LiveConnectionState.CONNECTING -> "Connecting Gemini Live..."
                    liveState.connectionState == LiveConnectionState.RECONNECTING -> {
                        "Reconnecting (${liveState.reconnectAttempt.coerceAtLeast(1)}/${liveState.reconnectMaxAttempts})..."
                    }
                    liveState.connectionState == LiveConnectionState.LISTENING -> "Listening to your voice"
                    liveState.connectionState == LiveConnectionState.THINKING -> {
                        liveState.activeToolStatus.ifBlank { "Thinking..." }
                    }
                    liveState.connectionState == LiveConnectionState.SPEAKING -> "Speaking..."
                    liveState.isOfflineFallback -> "Offline voice ready (${settings.language.nativeLabel})"
                    else -> "Ready when you are"
                }

                val subtitleColor = when {
                    liveState.connectionState.isTerminalError -> palette.terracottaAccentText
                    liveState.connectionState == LiveConnectionState.LISTENING -> palette.terracottaAccentText
                    liveState.connectionState == LiveConnectionState.SPEAKING ||
                        liveState.connectionState == LiveConnectionState.THINKING -> palette.tealAccentText
                    else -> palette.inkMuted
                }

                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = subtitleColor,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // 3. Central 3D Sculpted Clay Orb & Recessed Well (JarvisClayOrb)
        item(key = "hero_clay_orb") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                JarvisClayOrb(
                    connectionState = liveState.connectionState,
                    audioLevelState = audioLevelState,
                    onClick = onOrbTap,
                    size = 196.dp,
                    isCalibratingIntro = introPhase == LaunchIntroPhase.BOOT
                )

                // Live Speech / Latest Reply Card when active
                if (liveState.liveUserTranscript.isNotBlank() || liveState.liveAssistantTranscript.isNotBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 24.dp)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (liveState.liveUserTranscript.isNotBlank()) {
                            Text(
                                text = "“${liveState.liveUserTranscript}”",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (liveState.liveAssistantTranscript.isNotBlank()) {
                            Text(
                                text = liveState.liveAssistantTranscript,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = palette.ink,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Missing API Key Setup Prompt Card (compact & actionable)
                if (!settings.hasGeminiApiKey) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySoftSurface(palette, cornerRadius = 20.dp)
                            .clickable { onOpenSheet(ActiveModalSheet.SETTINGS) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Key,
                            contentDescription = null,
                            tint = palette.terracottaAccentText,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Add your Gemini API key in Settings for Live Voice & Chat",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary,
                            modifier = Modifier.weight(1f)
                        )
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(34.dp)
                                .testTag("setup_api_key_button"),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 12.dp,
                            onClick = { onOpenSheet(ActiveModalSheet.SETTINGS) }
                        ) {
                            Text(
                                text = "Configure",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    }
                }

                Text(
                    text = "Swipe left for keyboard chat, or launch a live session below",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted,
                    textAlign = TextAlign.Center
                )
            }
        }

        // 4. Primary Action Cards Grid (Voice Call + Live Camera side-by-side, Reminders full-width)
        item(key = "voice_hub_action_cards") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(cardsAlpha),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 2-Column Row: Deep Teal Voice Call + Warm Cream Live Camera
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Left: Deep Teal Voice Call Card (`clay-btn-teal`)
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(84.dp)
                            .testTag("home_card_voice_call"),
                        tone = ClayTone.TEAL,
                        cornerRadius = 24.dp,
                        onClick = { onSelectTab(MainTab.CALL) },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .background(Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Call,
                                    contentDescription = "Voice Call",
                                    tint = Color(0xFFFFFDF9),
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Voice Call",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color(0xFFFFFDF9),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (liveState.isConnected) "Active session" else "Live audio",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xD9FFFDF9),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Right: Warm Cream Live Camera Card (`clay-btn-soft` with terracotta badge)
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(84.dp)
                            .testTag("home_card_live_camera"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 24.dp,
                        onClick = { onSelectTab(MainTab.CAMERA) },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clayInset(palette, cornerRadius = 14.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Videocam,
                                    contentDescription = "Live Camera",
                                    tint = palette.terracottaAccentText,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Live Camera",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Visual assist",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // Full-Width Reminders Card (`clay-btn-soft`)
                ClayButtonContainer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(74.dp)
                        .testTag("home_card_reminders"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 24.dp,
                    onClick = { onOpenSheet(ActiveModalSheet.REMINDERS) },
                    contentAlignment = Alignment.CenterStart
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clayInset(palette, cornerRadius = 14.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Alarm,
                                    contentDescription = "Reminders",
                                    tint = palette.tealAccentText,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Reminders",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (pendingRemindersCount > 0) {
                                        "$pendingRemindersCount scheduled alert${if (pendingRemindersCount == 1) "" else "s"}"
                                    } else {
                                        "Scheduled alerts & alarms"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (pendingRemindersCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(palette.tealMid.copy(alpha = 0.14f))
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "$pendingRemindersCount upcoming",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = palette.tealAccentText
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = palette.inkMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        // 5. Full-Width Quick Command Rows (Zero Truncation, Trailing Chevron, Immediate Execution)
        item(key = "quick_command_rows") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(cardsAlpha),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DEFAULT_QUICK_COMMANDS.forEachIndexed { idx, item ->
                    ClayButtonContainer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("quick_prompt_$idx"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 20.dp,
                        hapticStyle = HapticStyle.LIGHT,
                        onClick = {
                            if (item.timerSeconds != null && item.timerLabel != null) {
                                onQuickTimer(item.timerSeconds, item.timerLabel)
                            }
                            onQuickPrompt(item.prompt)
                        },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = palette.ink,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 10.dp)
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = palette.inkMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
