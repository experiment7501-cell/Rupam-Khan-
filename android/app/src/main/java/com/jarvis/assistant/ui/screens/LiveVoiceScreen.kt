package com.jarvis.assistant.ui.screens

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.filled.StopScreenShare
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.PhotoCamera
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.data.LiveSessionUiState
import com.jarvis.assistant.hyperawareness.LiveVoiceAwarenessSnapshot
import com.jarvis.assistant.hyperawareness.LiveVoiceAwarenessState
import com.jarvis.assistant.ui.components.JarvisClayOrb
import com.jarvis.assistant.ui.components.V45ActiveCoPresencePillsBar
import com.jarvis.assistant.ui.theme.BricolageFontFamily
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisMarkIcon
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.claySoftSurface
import com.jarvis.assistant.ui.theme.claySurface
import androidx.compose.material3.minimumInteractiveComponentSize
import com.jarvis.assistant.vision.ScreenVisionGateState
import com.jarvis.assistant.vision.ScreenVisionState
import com.jarvis.assistant.voice.ProactiveFollowUpSnapshot
import com.jarvis.assistant.voice.ProactiveFollowUpState
import com.jarvis.assistant.voice.SilentHoldMuteSnapshot
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Exact 1:1 Live Voice Call Screen matching reference screenshot Image 12:
 * - Top bar: Left circular warm-white JarvisMark + bold `JARVIS`; Right mono status/timer + Teal Captions button + Soft Collapse chevron
 * - Center: Large 220dp sculpted 3D orb with 8 white equalizer bars + centered status caption + sculpted captions/error card
 * - Footer: 4 labeled circular clay controls (`Mute`, `Screen`, prominent 64dp crimson `End`/`Call`, `Camera`)
 */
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
    onMinimize: () -> Unit = onStopLive,
    onExitToHome: () -> Unit = onMinimize,
    onOpenSettings: () -> Unit = {},
    screenVisionGateState: ScreenVisionGateState = ScreenVisionGateState(),
    onToggleIncognito: () -> Unit = {},
    voiceAwareness: LiveVoiceAwarenessSnapshot = LiveVoiceAwarenessSnapshot(),
    onResumeFromHold: () -> Unit = {},
    affectiveState: com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord? = null,
    bondStage: com.jarvis.assistant.hyperawareness.BondStage = com.jarvis.assistant.hyperawareness.BondStage.STAGE_1_CHILL_DOST,
    silentHoldState: SilentHoldMuteSnapshot = SilentHoldMuteSnapshot(),
    proactiveFollowUpState: ProactiveFollowUpSnapshot = ProactiveFollowUpSnapshot()
) {
    val palette = JarvisTheme.clay
    var elapsedSec by remember { mutableLongStateOf(0L) }
    var lastHangupTapAtMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(liveState.sessionStartedAtMs) {
        if (liveState.sessionStartedAtMs > 0L) {
            lastHangupTapAtMs = 0L
        }
    }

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
    val headerStatusText = when (liveState.connectionState) {
        LiveConnectionState.IDLE -> language.displayLabel
        LiveConnectionState.CONNECTING -> "Connecting"
        LiveConnectionState.RECONNECTING -> "Reconnecting"
        LiveConnectionState.LISTENING,
        LiveConnectionState.SPEAKING,
        LiveConnectionState.CONNECTED -> timerLabel
        LiveConnectionState.THINKING -> "Thinking"
        LiveConnectionState.AUTH_ERROR -> "API key"
        LiveConnectionState.QUOTA_ERROR -> "Rate limit"
        LiveConnectionState.NETWORK_ERROR,
        LiveConnectionState.ERROR -> "Offline"
    }

    val orbCaption = when (liveState.connectionState) {
        LiveConnectionState.IDLE -> "Ready when you are · Tap Call below"
        LiveConnectionState.CONNECTING -> "Connecting to JARVIS Live..."
        LiveConnectionState.RECONNECTING -> "Reconnecting automatically..."
        LiveConnectionState.LISTENING -> if (liveState.isMuted) "Microphone muted" else "Listening to your voice..."
        LiveConnectionState.SPEAKING -> "JARVIS is speaking..."
        LiveConnectionState.THINKING -> liveState.activeToolStatus.ifBlank { "Thinking..." }
        LiveConnectionState.CONNECTED -> if (liveState.isMuted) "Microphone muted" else "Connected · Speak anytime"
        LiveConnectionState.AUTH_ERROR -> "API key required"
        LiveConnectionState.QUOTA_ERROR -> "Rate limit reached"
        LiveConnectionState.NETWORK_ERROR -> "Connection lost · Auto-resumes when online"
        LiveConnectionState.ERROR -> com.jarvis.assistant.data.JarvisWhiteLabelFormatter
            .sanitizeUserFacingError(liveState.errorMessage)
            .ifBlank { "Disconnected" }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        val compactHeight = maxHeight < 620.dp
        val compactWidth = maxWidth < 360.dp
        val horizontalPad = if (compactWidth) 14.dp else 18.dp
        val orbSize = when {
            maxHeight < 520.dp -> 140.dp
            maxHeight < 660.dp -> 190.dp
            else -> 228.dp
        }
        val secondaryBtnSize = if (compactWidth) 50.dp else 56.dp
        val primaryBtnSize = if (compactWidth) 60.dp else 66.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = horizontalPad,
                    end = horizontalPad,
                    top = if (compactHeight) 8.dp else 12.dp,
                    bottom = if (compactHeight) 104.dp else 112.dp
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // 1. Top Header Bar matching Image 12
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .claySurface(palette, cornerRadius = 18.dp, elevationDp = 3.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        JarvisMarkIcon(size = 18.dp, tint = palette.terracottaAccentText)
                    }
                    Text(
                        text = "JARVIS",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = BricolageFontFamily,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp
                        ),
                        color = palette.ink
                    )
                }

                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)
                ) {
                    Text(
                        text = headerStatusText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 12.sp
                        ),
                        color = palette.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )

                    AnimatedContent(
                        targetState = liveState.isIncognitoLive,
                        transitionSpec = { fadeIn() togetherWith fadeOut() },
                        label = "liveHeaderIncognito"
                    ) { incognitoOn ->
                        if (incognitoOn) {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("live_incognito_button"),
                                tone = ClayTone.PRIMARY,
                                cornerRadius = 16.dp,
                                enforceMinTouchTarget = true,
                                onClick = onToggleIncognito
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.VisibilityOff,
                                        contentDescription = "Disable Incognito Live Mode",
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Incognito",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 11.5.sp
                                        ),
                                        color = Color.White,
                                        maxLines = 1
                                    )
                                }
                            }
                        } else {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("live_incognito_button"),
                                tone = ClayTone.SOFT,
                                cornerRadius = 14.dp,
                                enforceMinTouchTarget = true,
                                onClick = onToggleIncognito
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.VisibilityOff,
                                    contentDescription = "Enable Incognito Live Mode",
                                    tint = palette.inkSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .size(44.dp)
                            .testTag("live_captions_button"),
                        tone = if (liveState.captionsVisible) ClayTone.TEAL else ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        enforceMinTouchTarget = false,
                        onClick = onToggleCaptions
                    ) {
                        Icon(
                            imageVector = if (liveState.captionsVisible) {
                                Icons.Filled.ClosedCaption
                            } else {
                                Icons.Filled.ClosedCaptionDisabled
                            },
                            contentDescription = "Toggle Captions",
                            tint = if (liveState.captionsVisible) Color.White else palette.ink,
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    ClayButtonContainer(
                        modifier = Modifier.size(44.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        enforceMinTouchTarget = false,
                        onClick = onMinimize
                    ) {
                        Icon(
                            imageVector = Icons.Filled.KeyboardArrowDown,
                            contentDescription = "Minimize Voice Call",
                            tint = palette.ink,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
            }

            // 2. Center Equalizer Orb + Status Caption + Live Captions / Error Card
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = if (compactHeight) 6.dp else 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                val isPausedInHyperAwareness = voiceAwareness.state == LiveVoiceAwarenessState.SILENT_HOLD ||
                    voiceAwareness.state == LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD
                JarvisClayOrb(
                    connectionState = liveState.connectionState,
                    audioLevelState = audioLevelState,
                    onClick = {
                        when {
                            liveState.connectionState == LiveConnectionState.AUTH_ERROR -> onOpenSettings()
                            liveState.isActive && isPausedInHyperAwareness -> onResumeFromHold()
                            liveState.isActive -> onToggleMute()
                            else -> onStartLive()
                        }
                    },
                    size = orbSize,
                    equalizerOnlyMode = true,
                    isMuted = liveState.isMuted,
                    affectiveState = affectiveState,
                    bioClockPhase = com.jarvis.assistant.hyperawareness.JarvisBioClock.currentPhase(),
                    bondStage = bondStage
                )

                Spacer(Modifier.height(18.dp))

                Text(
                    text = when {
                        liveState.isActive && voiceAwareness.state == LiveVoiceAwarenessState.SILENT_HOLD ->
                            "Silent Hold · Say \"Jarvis\" or tap orb to resume"
                        liveState.isActive && voiceAwareness.state == LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD ->
                            "Human Chat Guard · Staying quiet until you call JARVIS"
                        liveState.isActive && voiceAwareness.state == LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL ->
                            "Paused for active phone / VoIP call"
                        else -> orbCaption
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp),
                    color = if (liveState.connectionState.isTerminalError) palette.dangerMid else palette.inkSecondary,
                    textAlign = TextAlign.Center
                )

                AnimatedVisibility(
                    visible = liveState.isActive,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    val pillTone = when (voiceAwareness.state) {
                        LiveVoiceAwarenessState.STANDBY_IDLE,
                        LiveVoiceAwarenessState.ACTIVE_DIALOGUE -> ClayTone.SOFT
                        LiveVoiceAwarenessState.SILENT_HOLD -> ClayTone.PRIMARY
                        LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD -> ClayTone.TEAL
                        LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL -> ClayTone.ESPRESSO
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .height(34.dp)
                            .testTag("live_hyperawareness_state_pill"),
                        tone = pillTone,
                        cornerRadius = 999.dp,
                        enforceMinTouchTarget = false,
                        onClick = {
                            if (isPausedInHyperAwareness) onResumeFromHold()
                        }
                    ) {
                        Text(
                            text = if (isPausedInHyperAwareness) {
                                "${voiceAwareness.state.badgeLabel} · Tap to Resume"
                            } else {
                                "Hyper-Aware · ${voiceAwareness.state.badgeLabel}"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = if (pillTone == ClayTone.SOFT) palette.tealAccentText else Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }

                val isQuietPaused = silentHoldState.isPaused
                AnimatedVisibility(
                    visible = isQuietPaused,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .padding(top = 10.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("live_quiet_paused_pill"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 999.dp,
                        enforceMinTouchTarget = true,
                        onClick = onResumeFromHold
                    ) {
                        Text(
                            text = silentHoldState.quietPillText,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            textAlign = TextAlign.Center
                        )
                    }
                }

                AnimatedVisibility(
                    visible = !isQuietPaused && proactiveFollowUpState.state == ProactiveFollowUpState.PROACTIVE_FOLLOWUP_LISTENING,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("live_proactive_countdown_pill"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 999.dp,
                        enforceMinTouchTarget = true,
                        onClick = {}
                    ) {
                        Text(
                            text = "Listening · ${proactiveFollowUpState.remainingSeconds}s",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = palette.terracottaAccentText,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }

                V45ActiveCoPresencePillsBar(
                    modifier = Modifier.padding(top = 6.dp)
                )

                AnimatedVisibility(
                    visible = liveState.isIncognitoLive && !(screenVisionState.active || liveState.screenVisionActive),
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Row(
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .claySoftSurface(palette, cornerRadius = 14.dp)
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                            .testTag("live_incognito_status_badge"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.VisibilityOff,
                            contentDescription = null,
                            tint = palette.terracottaAccentText,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Incognito ON · Not saved to Hub or Memory",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Medium
                            ),
                            color = palette.terracottaAccentText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (liveState.connectionState.isTerminalError) {
                    Spacer(Modifier.height(16.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 360.dp)
                            .claySurface(palette, cornerRadius = 24.dp)
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Voice call unavailable",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        Text(
                            text = com.jarvis.assistant.data.JarvisWhiteLabelFormatter
                                .sanitizeUserFacingError(liveState.errorMessage)
                                .ifBlank {
                                    "Please verify your API key in Settings or check your connection."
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
                                cornerRadius = 14.dp,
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
                                    Text("API Key", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                                }
                            }
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .testTag("live_error_retry_button"),
                                tone = ClayTone.PRIMARY,
                                cornerRadius = 14.dp,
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
                                    Text("Retry", style = MaterialTheme.typography.labelLarge, color = Color.White)
                                }
                            }
                        }
                    }
                } else if (
                    liveState.captionsVisible &&
                    (liveState.liveUserTranscript.isNotBlank() || liveState.liveAssistantTranscript.isNotBlank())
                ) {
                    Spacer(Modifier.height(16.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 380.dp)
                            .claySurface(palette, cornerRadius = 22.dp)
                            .padding(14.dp),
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
                        if (liveState.liveAssistantTranscript.isNotBlank()) {
                            Text(
                                text = liveState.liveAssistantTranscript,
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.ink,
                                maxLines = 4
                            )
                        }
                    }
                }
            }

            // 3. Bottom 4-Action Labeled Circular Footer (`Mute`, `Screen`, `End`, `Camera`)
            // Equal weights + fixed primaryBtnSize button boxes guarantee center-aligned circles and one label baseline above GlassCottonDock
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 400.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.Top
            ) {
                // Mute
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(
                        modifier = Modifier.size(primaryBtnSize),
                        contentAlignment = Alignment.Center
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .size(secondaryBtnSize)
                                .testTag("live_mute_button"),
                            tone = if (liveState.isMuted) ClayTone.PRIMARY else ClayTone.SOFT,
                            cornerRadius = secondaryBtnSize / 2,
                            enabled = liveState.isActive,
                            onClick = onToggleMute
                        ) {
                            Icon(
                                imageVector = if (liveState.isMuted) Icons.Outlined.MicOff else Icons.Outlined.Mic,
                                contentDescription = if (liveState.isMuted) "Unmute" else "Mute",
                                tint = if (liveState.isMuted) Color.White else palette.ink,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }
                    Text(
                        text = if (liveState.isMuted) "Unmute" else "Mute",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = palette.inkSecondary,
                        maxLines = 1
                    )
                }

                // Screen Share
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(
                        modifier = Modifier.size(primaryBtnSize),
                        contentAlignment = Alignment.Center
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .size(secondaryBtnSize)
                                .testTag("live_screen_vision_button"),
                            tone = if (liveState.screenVisionActive) ClayTone.TEAL else ClayTone.SOFT,
                            cornerRadius = secondaryBtnSize / 2,
                            onClick = onToggleScreenVision
                        ) {
                            Icon(
                                imageVector = if (liveState.screenVisionActive) {
                                    Icons.Filled.ScreenShare
                                } else {
                                    Icons.Filled.StopScreenShare
                                },
                                contentDescription = "Toggle Screen Vision",
                                tint = if (liveState.screenVisionActive) Color.White else palette.ink,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Text(
                        text = "Screen",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = palette.inkSecondary,
                        maxLines = 1
                    )
                }

                // Prominent 66dp Crimson End / Start Call
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(
                        modifier = Modifier.size(primaryBtnSize),
                        contentAlignment = Alignment.Center
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .size(primaryBtnSize)
                                .testTag("live_call_toggle_button"),
                            tone = if (liveState.isActive) ClayTone.DANGER else ClayTone.PRIMARY,
                            cornerRadius = primaryBtnSize / 2,
                            hapticStyle = HapticStyle.MEDIUM,
                            onClick = {
                                val nowMs = SystemClock.uptimeMillis().coerceAtLeast(1L)
                                val withinDoubleTapWindow =
                                    lastHangupTapAtMs > 0L && (nowMs - lastHangupTapAtMs) <= 600L
                                when {
                                    withinDoubleTapWindow -> {
                                        lastHangupTapAtMs = 0L
                                        if (liveState.isActive) {
                                            onStopLive()
                                        }
                                        onExitToHome()
                                    }
                                    liveState.isActive -> {
                                        lastHangupTapAtMs = nowMs
                                        onStopLive()
                                    }
                                    else -> {
                                        lastHangupTapAtMs = 0L
                                        onStartLive()
                                    }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (liveState.isActive) Icons.Filled.CallEnd else Icons.Filled.Call,
                                contentDescription = if (liveState.isActive) "End Live Call" else "Start Live Call",
                                tint = Color.White,
                                modifier = Modifier.size(25.dp)
                            )
                        }
                    }
                    Text(
                        text = if (liveState.isActive) "End" else "Call",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = palette.inkSecondary,
                        maxLines = 1
                    )
                }

                // Camera Switch
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(
                        modifier = Modifier.size(primaryBtnSize),
                        contentAlignment = Alignment.Center
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .size(secondaryBtnSize)
                                .testTag("live_camera_switch_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = secondaryBtnSize / 2,
                            onClick = onSwitchToCamera
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PhotoCamera,
                                contentDescription = "Switch to Camera Vision",
                                tint = palette.ink,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Text(
                        text = "Camera",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = palette.inkSecondary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
