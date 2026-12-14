package com.jarvis.assistant.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.RemoveRedEye
import androidx.compose.material.icons.filled.SelfImprovement
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Spa
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.assistant.hyperawareness.AmbientVibeOrchestrator
import com.jarvis.assistant.hyperawareness.QuietCoWorkingMode
import com.jarvis.assistant.hyperawareness.SocialContextShield
import com.jarvis.assistant.hyperawareness.VisualCoPresenceEngine
import com.jarvis.assistant.hyperawareness.VisualCoPresenceMode
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme

/**
 * JARVIS V4.5 — Subtle Active-Only Living Clay Co-Presence Status Pills.
 *
 * Confirmed Phase 1 Design:
 * - ZERO launch buttons for Visual Co-Presence (voice-cue-only).
 * - Renders ONLY when one or more V4.5 modes are actively running:
 *   1) Wingman Privacy Shield ON (1-tap exit)
 *   2) Live pulsing Eye/Lens Visual Co-Presence privacy indicator (1-tap close)
 *   3) Quiet Co-Working silent companion mode (1-tap exit/wake)
 *   4) Calm Sanctuary breathing pacer (1-tap cancel)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun V45ActiveCoPresencePillsBar(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val palette = JarvisTheme.clay
    val shieldState by SocialContextShield.stateFlow.collectAsStateWithLifecycle()
    val visionState by VisualCoPresenceEngine.stateFlow.collectAsStateWithLifecycle()
    val quietState by QuietCoWorkingMode.stateFlow.collectAsStateWithLifecycle()
    val ambientState by AmbientVibeOrchestrator.stateFlow.collectAsStateWithLifecycle()

    val isShieldActive = shieldState.isActiveAt(System.currentTimeMillis())
    val isVisionActive = visionState.active && visionState.mode != VisualCoPresenceMode.OFF
    val isQuietActive = quietState.active
    val isBreathingActive = ambientState.breathingPacerRunning

    val anyActive = isShieldActive || isVisionActive || isQuietActive || isBreathingActive

    AnimatedVisibility(
        visible = anyActive,
        enter = fadeIn(tween(220)),
        exit = fadeOut(tween(180)),
        modifier = modifier
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .testTag("v45_active_copresence_pills_bar"),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (isShieldActive) {
                ClayButtonContainer(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("v45_wingman_shield_active_pill"),
                    tone = ClayTone.TEAL,
                    cornerRadius = 999.dp,
                    enforceMinTouchTarget = true,
                    onClick = { SocialContextShield.deactivate(context, "pill_1tap_exit") }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Shield,
                            contentDescription = "Wingman Privacy Shield active",
                            tint = Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "Wingman Shield ON",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = Color.White
                        )
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Exit Wingman Privacy Shield",
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            if (isVisionActive) {
                val pulseTransition = rememberInfiniteTransition(label = "v45VisionPulse")
                val pulseAlpha by pulseTransition.animateFloat(
                    initialValue = 0.45f,
                    targetValue = 1.0f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(750, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse
                    ),
                    label = "v45VisionDotAlpha"
                )
                ClayButtonContainer(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("v45_visual_copresence_privacy_pill"),
                    tone = ClayTone.PRIMARY,
                    cornerRadius = 999.dp,
                    enforceMinTouchTarget = true,
                    onClick = { VisualCoPresenceEngine.stopSession("pill_1tap_close") }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(Color.White.copy(alpha = pulseAlpha), CircleShape)
                        )
                        Icon(
                            imageVector = Icons.Filled.RemoveRedEye,
                            contentDescription = "Visual Co-Presence active privacy indicator",
                            tint = Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "${visionState.mode.displayLabel} · Live",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = Color.White
                        )
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Close Visual Co-Presence",
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            if (isQuietActive) {
                ClayButtonContainer(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("v45_quiet_coworking_active_pill"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 999.dp,
                    enforceMinTouchTarget = true,
                    onClick = { QuietCoWorkingMode.exit(context) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SelfImprovement,
                            contentDescription = "Quiet Co-Working active",
                            tint = palette.tealAccentText,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "Quiet Co-Working",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = palette.ink
                        )
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Exit Quiet Co-Working",
                            tint = palette.inkMuted,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            if (isBreathingActive) {
                ClayButtonContainer(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("v45_ambient_breathing_pacer_pill"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 999.dp,
                    enforceMinTouchTarget = true,
                    onClick = { AmbientVibeOrchestrator.cancelBreathingPacer("pill_tap") }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Spa,
                            contentDescription = "Calm breathing pacer running",
                            tint = palette.tealAccentText,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = ambientState.breathingPhaseLabel.ifBlank { "Calm Breath" },
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = palette.ink
                        )
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Stop breathing pacer",
                            tint = palette.inkMuted,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
        }
    }
}
