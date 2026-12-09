package com.jarvis.assistant.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.calling.audio.MicGateState
import com.jarvis.assistant.calling.bridge.CallCoordinatorStage
import com.jarvis.assistant.calling.bridge.NativeCallHudState
import com.jarvis.assistant.data.CallingMode
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface
import java.util.Locale

@Composable
fun LiveCallBanner(
    hudState: NativeCallHudState,
    onTakeOver: () -> Unit,
    onEndCall: () -> Unit,
    onHandBackToAi: () -> Unit = {},
    onCancelAutoAnswer: () -> Unit = {},
    applyStatusBarsPadding: Boolean = true,
    modifier: Modifier = Modifier
) {
    val palette = JarvisTheme.clay

    AnimatedVisibility(
        visible = hudState.isBannerVisible,
        enter = slideInVertically(
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow
            )
        ) { -it } + fadeIn(),
        exit = slideOutVertically { -it } + fadeOut(),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (applyStatusBarsPadding) Modifier.statusBarsPadding() else Modifier)
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .claySurface(palette, cornerRadius = 24.dp, elevationDp = 8.dp)
                .padding(14.dp)
                .testTag("live_call_banner"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(
                                when (hudState.stage) {
                                    CallCoordinatorStage.AI_ACTIVE -> palette.tealMid
                                    CallCoordinatorStage.INCOMING_COUNTDOWN,
                                    CallCoordinatorStage.HUMAN_TAKEOVER -> palette.terracottaMid
                                    else -> palette.espressoMid
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = when (hudState.stage) {
                                CallCoordinatorStage.AI_ACTIVE -> Icons.Filled.RecordVoiceOver
                                CallCoordinatorStage.INCOMING_COUNTDOWN -> Icons.Filled.Timer
                                else -> Icons.Filled.PhoneInTalk
                            },
                            contentDescription = "Live Call Status",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = hudState.callerName.ifBlank { hudState.phoneNumber.ifBlank { "Active Call" } },
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val modeLabel = when {
                            hudState.stage == CallCoordinatorStage.INCOMING_COUNTDOWN -> {
                                val sec = hudState.countdownRemainingSec.coerceAtLeast(0)
                                "Auto-answering in ${sec}s"
                            }
                            hudState.stage == CallCoordinatorStage.ANSWERING ->
                                "Answering call · Preparing AI audio..."
                            hudState.stage == CallCoordinatorStage.OUTGOING_DIALING ->
                                "Dialing · Auto-engaging AI on pickup"
                            hudState.stage == CallCoordinatorStage.HUMAN_TAKEOVER ->
                                "Human Takeover · Your Call"
                            hudState.callingMode == CallingMode.SMART_DIAL_AND_ANNOUNCE ->
                                "Smart Announce"
                            hudState.gateState == MicGateState.ECHO_SUPPRESSED &&
                                hudState.stage == CallCoordinatorStage.AI_ACTIVE ->
                                "AI Speaking · ${hudState.activeAudioProfile.shortLabel}"
                            else ->
                                hudState.activityLabel.ifBlank { "AI Call Active" }
                        }
                        Text(
                            text = modeLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = when (hudState.stage) {
                                CallCoordinatorStage.AI_ACTIVE -> palette.tealAccentText
                                CallCoordinatorStage.INCOMING_COUNTDOWN -> palette.terracottaAccentText
                                else -> palette.inkSecondary
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Audio Bars + Monospace Countdown / Elapsed Timer
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (hudState.stage == CallCoordinatorStage.AI_ACTIVE) {
                        MiniAudioBars(
                            level = hudState.audioLevel,
                            barColor = if (hudState.gateState == MicGateState.ECHO_SUPPRESSED) {
                                palette.terracottaMid
                            } else {
                                palette.tealMid
                            }
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clayInset(palette, cornerRadius = 10.dp)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        val timerText = if (hudState.stage == CallCoordinatorStage.INCOMING_COUNTDOWN) {
                            "${hudState.countdownRemainingSec.coerceAtLeast(0)}s"
                        } else {
                            formatDurationMmSs(hudState.elapsedSeconds)
                        }
                        Text(
                            text = timerText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = palette.ink
                        )
                    }
                }
            }

            if (hudState.callObjective.isNotBlank()) {
                Text(
                    text = "Goal: ${hudState.callObjective}",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    color = palette.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 10.dp)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }

            if (hudState.reconnectWarningActive || hudState.diagnosticMessage.isNotBlank() || hudState.bluetoothOverridden) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.warningSurface)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        tint = palette.warningInk,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = when {
                            hudState.reconnectWarningActive ->
                                "AI reconnecting (>10s) · Cellular call remains connected"
                            hudState.diagnosticMessage.isNotBlank() ->
                                hudState.diagnosticMessage
                            else ->
                                "Speakerphone active (Bluetooth temporarily bypassed for remote audibility)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.warningInk,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (hudState.stage) {
                    CallCoordinatorStage.INCOMING_COUNTDOWN -> {
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("live_call_cancel_auto_answer_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            onClick = onCancelAutoAnswer
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Cancel Auto-Answer",
                                    tint = palette.ink,
                                    modifier = Modifier.size(17.dp)
                                )
                                Text(
                                    text = "Cancel Auto-Answer",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = palette.ink
                                )
                            }
                        }
                    }

                    CallCoordinatorStage.HUMAN_TAKEOVER,
                    CallCoordinatorStage.OUTGOING_DIALING,
                    CallCoordinatorStage.ANSWERING -> {
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("live_call_handback_ai_button"),
                            tone = ClayTone.TEAL,
                            cornerRadius = 14.dp,
                            onClick = onHandBackToAi
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.RecordVoiceOver,
                                    contentDescription = "Let JARVIS Talk",
                                    tint = Color.White,
                                    modifier = Modifier.size(17.dp)
                                )
                                Text(
                                    text = "Let JARVIS Talk",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color.White
                                )
                            }
                        }
                    }

                    else -> {
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("live_call_takeover_button"),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 14.dp,
                            onClick = onTakeOver
                        ) {
                            Text(
                                text = "Take Over",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White
                            )
                        }
                    }
                }

                ClayButtonContainer(
                    modifier = Modifier
                        .weight(0.75f)
                        .height(48.dp)
                        .testTag("live_call_end_button"),
                    tone = ClayTone.DANGER,
                    cornerRadius = 14.dp,
                    onClick = onEndCall
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CallEnd,
                            contentDescription = "End Call",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "End Call",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniAudioBars(
    level: Float,
    barColor: Color
) {
    val multipliers = listOf(0.55f, 1.0f, 0.78f, 0.62f)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier.height(18.dp)
    ) {
        multipliers.forEachIndexed { idx, factor ->
            val animHeight by animateFloatAsState(
                targetValue = (0.22f + (level.coerceIn(0f, 1f) * factor * 0.78f)).coerceIn(0.22f, 1f),
                animationSpec = spring(stiffness = Spring.StiffnessMedium),
                label = "callHudBar_$idx"
            )
            Spacer(
                modifier = Modifier
                    .width(3.5.dp)
                    .height((16f * animHeight).dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(barColor)
            )
        }
    }
}

fun formatDurationMmSs(totalSeconds: Int): String {
    val clamped = totalSeconds.coerceAtLeast(0)
    val mins = clamped / 60
    val secs = clamped % 60
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}
