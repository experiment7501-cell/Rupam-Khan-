package com.jarvis.assistant.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ClosedCaptionDisabled
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.filled.StopScreenShare
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.data.LiveSessionUiState
import com.jarvis.assistant.ui.components.SculptedClayOrb
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.vision.ScreenVisionState
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun LiveVoiceScreen(
    liveState: LiveSessionUiState,
    screenVisionState: ScreenVisionState,
    language: AssistantLanguage,
    audioLevelState: State<Float>,
    onStartLive: () -> Unit,
    onStopLive: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleCaptions: () -> Unit,
    onToggleScreenVision: () -> Unit,
    onSwitchToCamera: () -> Unit,
    onOpenSettings: () -> Unit = {}
) {
    val palette = JarvisTheme.clay
    var elapsedSec by remember { mutableLongStateOf(0L) }

    LaunchedEffect(liveState.sessionStartedAtMs, liveState.isActive) {
        if (!liveState.isActive || liveState.sessionStartedAtMs <= 0L) {
            elapsedSec = 0L
            return@LaunchedEffect
        }
        while (true) {
            elapsedSec = ((System.currentTimeMillis() - liveState.sessionStartedAtMs) / 1000L).coerceAtLeast(0L)
            delay(1000L)
        }
    }

    val timerLabel = String.format(Locale.US, "%02d:%02d", elapsedSec / 60L, elapsedSec % 60L)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        val compactHeight = maxHeight < 560.dp
        val compactWidth = maxWidth < 360.dp
        val horizontalPad = if (compactWidth) 12.dp else 20.dp
        val orbSize = when {
            maxHeight < 520.dp -> 120.dp
            maxHeight < 660.dp -> 172.dp
            else -> 212.dp
        }
        val secondaryBtnSize = if (compactWidth) 48.dp else 56.dp
        val primaryBtnSize = if (compactWidth) 58.dp else 66.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = horizontalPad,
                    end = horizontalPad,
                    top = if (compactHeight) 8.dp else 14.dp,
                    bottom = if (compactHeight) 96.dp else 104.dp
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top Status Pill
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "JARVIS Live Voice",
                    style = MaterialTheme.typography.headlineMedium,
                    color = palette.ink
                )
                Spacer(Modifier.height(if (compactHeight) 4.dp else 6.dp))
                Row(
                    modifier = Modifier
                        .clayInset(palette, cornerRadius = 16.dp)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = when (liveState.connectionState) {
                            LiveConnectionState.IDLE -> "Ready · ${language.displayLabel}"
                            LiveConnectionState.CONNECTING -> "Connecting to Gemini Live..."
                            LiveConnectionState.LISTENING -> "Listening · $timerLabel"
                            LiveConnectionState.SPEAKING -> "Speaking · $timerLabel"
                            LiveConnectionState.THINKING -> liveState.activeToolStatus.ifBlank { "Running tool..." }
                            LiveConnectionState.RECONNECTING -> {
                                "Reconnecting (${liveState.reconnectAttempt.coerceAtLeast(1)}/${liveState.reconnectMaxAttempts})..."
                            }
                            LiveConnectionState.CONNECTED -> "Connected · $timerLabel"
                            LiveConnectionState.OFFLINE_FALLBACK -> "Offline (${liveState.offlineLocaleTag.ifBlank { language.bcp47 }}) · Auto-resumes Live"
                            LiveConnectionState.AUTH_ERROR -> "API key required"
                            LiveConnectionState.QUOTA_ERROR -> "Rate limit reached"
                            LiveConnectionState.NETWORK_ERROR -> "Connection lost"
                            LiveConnectionState.ERROR -> liveState.errorMessage.ifBlank { "Disconnected" }
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = when {
                            liveState.connectionState.isTerminalError -> palette.dangerMid
                            liveState.connectionState == LiveConnectionState.OFFLINE_FALLBACK -> palette.warningInk
                            liveState.isActive -> palette.tealAccentText
                            else -> palette.inkMuted
                        }
                    )
                }
                if (screenVisionState.active) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Screen Vision Active · ${screenVisionState.framesStreamed} frames",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.terracottaAccentText
                    )
                }
            }

            // Center Orb + Terminal Error Card or Live Captions
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = if (compactHeight) 6.dp else 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceEvenly
            ) {
                SculptedClayOrb(
                    connectionState = liveState.connectionState,
                    audioLevelState = audioLevelState,
                    onClick = {
                        when {
                            liveState.connectionState == LiveConnectionState.AUTH_ERROR -> onOpenSettings()
                            liveState.isActive -> onToggleMute()
                            else -> onStartLive()
                        }
                    },
                    size = orbSize
                )

                if (liveState.connectionState.isTerminalError) {
                    Spacer(Modifier.height(12.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 360.dp)
                            .claySurface(palette, cornerRadius = 26.dp)
                            .padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Voice call unavailable",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        Text(
                            text = liveState.errorMessage.ifBlank {
                                "Please verify your Gemini API key in Settings or check your connection."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary,
                            textAlign = TextAlign.Center
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .testTag("live_error_configure_key_button"),
                                tone = ClayTone.SOFT,
                                cornerRadius = 16.dp,
                                onClick = onOpenSettings
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Key,
                                        contentDescription = null,
                                        tint = palette.terracottaAccentText,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = "API Key",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = palette.ink
                                    )
                                }
                            }
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .testTag("live_error_retry_button"),
                                tone = ClayTone.PRIMARY,
                                cornerRadius = 16.dp,
                                onClick = onStartLive
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = "Retry",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    }
                } else if (liveState.captionsVisible) {
                    Spacer(Modifier.height(if (compactHeight) 8.dp else 14.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 24.dp)
                            .padding(if (compactHeight) 12.dp else 16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (liveState.liveUserTranscript.isNotBlank()) {
                            Text(
                                text = "You: ${liveState.liveUserTranscript}",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted,
                                maxLines = 2
                            )
                        }
                        Text(
                            text = liveState.liveAssistantTranscript.ifBlank {
                                if (liveState.isActive) {
                                    "Speak anytime — JARVIS supports instant interruption."
                                } else {
                                    "Tap Call below to start a live bidirectional voice session."
                                }
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.ink,
                            textAlign = TextAlign.Start,
                            maxLines = if (compactHeight) 2 else 4
                        )
                    }
                }
            }

            // Sculpted 3D Call Controls Bar (always visible above dock)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                ClayButtonContainer(
                    modifier = Modifier
                        .size(secondaryBtnSize)
                        .testTag("live_mute_button"),
                    tone = if (liveState.isMuted) ClayTone.PRIMARY else ClayTone.SOFT,
                    cornerRadius = 28.dp,
                    enabled = liveState.isActive,
                    onClick = onToggleMute
                ) {
                    Icon(
                        imageVector = if (liveState.isMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                        contentDescription = if (liveState.isMuted) "Unmute" else "Mute",
                        tint = if (liveState.isMuted) Color.White else palette.ink
                    )
                }

                ClayButtonContainer(
                    modifier = Modifier
                        .size(secondaryBtnSize)
                        .testTag("live_screen_vision_button"),
                    tone = if (liveState.screenVisionActive) ClayTone.TEAL else ClayTone.SOFT,
                    cornerRadius = 28.dp,
                    onClick = onToggleScreenVision
                ) {
                    Icon(
                        imageVector = if (liveState.screenVisionActive) Icons.Filled.StopScreenShare else Icons.Filled.ScreenShare,
                        contentDescription = "Toggle Screen Vision",
                        tint = if (liveState.screenVisionActive) Color.White else palette.ink
                    )
                }

                // Primary Start / End Call Button
                ClayButtonContainer(
                    modifier = Modifier
                        .size(primaryBtnSize)
                        .testTag("live_call_toggle_button"),
                    tone = if (liveState.isActive) ClayTone.DANGER else ClayTone.PRIMARY,
                    cornerRadius = 33.dp,
                    hapticStyle = HapticStyle.MEDIUM,
                    onClick = {
                        if (liveState.isActive) onStopLive() else onStartLive()
                    }
                ) {
                    Icon(
                        imageVector = if (liveState.isActive) Icons.Filled.CallEnd else Icons.Filled.Call,
                        contentDescription = if (liveState.isActive) "End Live Call" else "Start Live Call",
                        tint = Color.White,
                        modifier = Modifier.size(26.dp)
                    )
                }

                ClayButtonContainer(
                    modifier = Modifier
                        .size(secondaryBtnSize)
                        .testTag("live_captions_button"),
                    tone = if (liveState.captionsVisible) ClayTone.SOFT else ClayTone.ESPRESSO,
                    cornerRadius = 28.dp,
                    onClick = onToggleCaptions
                ) {
                    Icon(
                        imageVector = if (liveState.captionsVisible) Icons.Filled.ClosedCaption else Icons.Filled.ClosedCaptionDisabled,
                        contentDescription = "Toggle Captions",
                        tint = if (liveState.captionsVisible) palette.ink else Color.White
                    )
                }

                ClayButtonContainer(
                    modifier = Modifier
                        .size(secondaryBtnSize)
                        .testTag("live_camera_switch_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 28.dp,
                    onClick = onSwitchToCamera
                ) {
                    Icon(
                        imageVector = Icons.Filled.Videocam,
                        contentDescription = "Switch to Camera Vision",
                        tint = palette.ink
                    )
                }
            }
        }
    }
}
