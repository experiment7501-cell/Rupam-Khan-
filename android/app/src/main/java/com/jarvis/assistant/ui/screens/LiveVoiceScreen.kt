package com.jarvis.assistant.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ClosedCaptionDisabled
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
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
    onSwitchToCamera: () -> Unit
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 104.dp),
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
            Spacer(Modifier.height(6.dp))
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
                        LiveConnectionState.RECONNECTING -> "Reconnecting..."
                        LiveConnectionState.CONNECTED -> "Connected · $timerLabel"
                        LiveConnectionState.OFFLINE_FALLBACK -> "Offline (${liveState.offlineLocaleTag.ifBlank { language.bcp47 }}) · Auto-resumes Live"
                        LiveConnectionState.ERROR -> liveState.errorMessage.ifBlank { "Disconnected" }
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = when {
                        liveState.connectionState == LiveConnectionState.ERROR -> palette.dangerMid
                        liveState.connectionState == LiveConnectionState.OFFLINE_FALLBACK -> palette.warningInk
                        liveState.isActive -> palette.tealAccentText
                        else -> palette.inkMuted
                    }
                )
            }
            if (screenVisionState.active) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Screen Vision Active · ${screenVisionState.framesStreamed} frames (${screenVisionState.screenWidth}x${screenVisionState.screenHeight})",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.terracottaAccentText
                )
            }
        }

        // Center 120Hz Sculpted Clay Orb
        SculptedClayOrb(
            connectionState = liveState.connectionState,
            audioLevelState = audioLevelState,
            onClick = {
                if (liveState.isActive) onToggleMute() else onStartLive()
            },
            size = 236.dp
        )

        // Live Captions Card
        if (liveState.captionsVisible) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 24.dp)
                    .padding(16.dp),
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
                    maxLines = 4
                )
            }
        }

        // Sculpted 3D Call Controls Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ClayButtonContainer(
                modifier = Modifier
                    .size(56.dp)
                    .testTag("live_mute_button"),
                tone = if (liveState.isMuted) ClayTone.ESPRESSO else ClayTone.SOFT,
                cornerRadius = 20.dp,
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
                    .size(56.dp)
                    .testTag("live_screen_vision_button"),
                tone = if (liveState.screenVisionActive) ClayTone.TEAL else ClayTone.SOFT,
                cornerRadius = 20.dp,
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
                    .size(68.dp)
                    .testTag("live_call_toggle_button"),
                tone = if (liveState.isActive) ClayTone.DANGER else ClayTone.PRIMARY,
                cornerRadius = 26.dp,
                hapticStyle = HapticStyle.MEDIUM,
                onClick = {
                    if (liveState.isActive) onStopLive() else onStartLive()
                }
            ) {
                Icon(
                    imageVector = if (liveState.isActive) Icons.Filled.CallEnd else Icons.Filled.Call,
                    contentDescription = if (liveState.isActive) "End Live Call" else "Start Live Call",
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
            }

            ClayButtonContainer(
                modifier = Modifier
                    .size(56.dp)
                    .testTag("live_captions_button"),
                tone = if (liveState.captionsVisible) ClayTone.SOFT else ClayTone.ESPRESSO,
                cornerRadius = 20.dp,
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
                    .size(56.dp)
                    .testTag("live_camera_switch_button"),
                tone = ClayTone.SOFT,
                cornerRadius = 20.dp,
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
