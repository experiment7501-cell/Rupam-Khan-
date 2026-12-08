package com.jarvis.assistant.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 120Hz Zero-Recomposition Sculpted 3D Clay Orb.
 * Reads `audioLevelState.value` strictly inside `graphicsLayer` and `Canvas` draw scopes so
 * 60–120Hz audio RMS updates NEVER trigger Compose layout or tree recomposition.
 */
@Composable
fun SculptedClayOrb(
    connectionState: LiveConnectionState,
    audioLevelState: State<Float>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 188.dp
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val interactionSource = remember { MutableInteractionSource() }

    val infiniteTransition = rememberInfiniteTransition(label = "jarvisOrbBreath")
    val breathPhase = infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breathPhase"
    )
    val orbitAngle = infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 7200),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbitAngle"
    )

    val coreTop: Color
    val coreMid: Color
    val coreBottom: Color
    val auraColor: Color

    when (connectionState) {
        LiveConnectionState.SPEAKING -> {
            coreTop = palette.terracottaTop
            coreMid = palette.terracottaMid
            coreBottom = palette.terracottaBottom
            auraColor = palette.terracottaTop.copy(alpha = 0.34f)
        }
        LiveConnectionState.LISTENING, LiveConnectionState.CONNECTED -> {
            coreTop = palette.tealTop
            coreMid = palette.tealMid
            coreBottom = palette.tealBottom
            auraColor = palette.tealTop.copy(alpha = 0.34f)
        }
        LiveConnectionState.THINKING, LiveConnectionState.CONNECTING, LiveConnectionState.RECONNECTING -> {
            coreTop = palette.terracottaTop
            coreMid = palette.tealMid
            coreBottom = palette.espressoBottom
            auraColor = palette.terracottaMid.copy(alpha = 0.28f)
        }
        LiveConnectionState.OFFLINE_FALLBACK -> {
            coreTop = Color(0xFFF2B866)
            coreMid = Color(0xFFD98B32)
            coreBottom = palette.espressoBottom
            auraColor = palette.warningInk.copy(alpha = 0.30f)
        }
        LiveConnectionState.ERROR -> {
            coreTop = palette.dangerTop
            coreMid = palette.dangerMid
            coreBottom = palette.dangerBottom
            auraColor = palette.dangerMid.copy(alpha = 0.26f)
        }
        LiveConnectionState.IDLE -> {
            coreTop = palette.terracottaTop
            coreMid = palette.terracottaMid
            coreBottom = palette.tealBottom
            auraColor = palette.terracottaMid.copy(alpha = 0.20f)
        }
    }

    val statusDesc = when (connectionState) {
        LiveConnectionState.IDLE -> "Tap JARVIS Orb to start live voice"
        LiveConnectionState.SPEAKING -> "JARVIS is speaking"
        LiveConnectionState.LISTENING -> "JARVIS is listening"
        LiveConnectionState.THINKING -> "JARVIS is running a tool"
        LiveConnectionState.OFFLINE_FALLBACK -> "JARVIS is listening in offline mode"
        else -> "JARVIS connecting"
    }

    Box(
        modifier = modifier
            .size(size)
            .testTag("jarvis_clay_orb")
            .semantics { contentDescription = statusDesc }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button
            ) {
                JarvisHaptics.perform(context, HapticStyle.MEDIUM)
                onClick()
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(
            modifier = Modifier
                .size(size)
                .graphicsLayer {
                    val rms = audioLevelState.value
                    val breath = breathPhase.value
                    val s = 1f + (breath * 0.025f) + (rms * 0.095f)
                    scaleX = s
                    scaleY = s
                }
        ) {
            val rms = audioLevelState.value
            val breath = breathPhase.value
            val angleRad = (orbitAngle.value * PI / 180.0).toFloat()
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val baseRadius = this.size.minDimension * 0.34f

            // Outer breathing clay halo ring
            val haloRadius = baseRadius * (1.36f + breath * 0.08f + rms * 0.24f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(auraColor, Color.Transparent),
                    center = center,
                    radius = haloRadius
                ),
                radius = haloRadius,
                center = center
            )

            // Secondary harmonic ring when active
            if (connectionState != LiveConnectionState.IDLE) {
                drawCircle(
                    color = coreTop.copy(alpha = (0.28f + rms * 0.4f).coerceIn(0.15f, 0.72f)),
                    radius = baseRadius * (1.16f + rms * 0.14f),
                    center = center,
                    style = Stroke(width = 2.2.dp.toPx())
                )
            }

            // Soft sculpted drop shadow beneath sphere
            drawCircle(
                color = palette.cardAmbientShadow,
                radius = baseRadius * 0.98f,
                center = Offset(center.x, center.y + 8.dp.toPx())
            )

            // Main sculpted 3D clay sphere
            val lightOffset = Offset(
                x = center.x - baseRadius * 0.34f + cos(angleRad) * (baseRadius * 0.06f),
                y = center.y - baseRadius * 0.36f + sin(angleRad) * (baseRadius * 0.06f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(coreTop, coreMid, coreBottom),
                    center = lightOffset,
                    radius = baseRadius * 1.48f
                ),
                radius = baseRadius,
                center = center
            )

            // Specular warm glass catchlight on upper-left rim
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x99FFF9F2), Color.Transparent),
                    center = Offset(center.x - baseRadius * 0.34f, center.y - baseRadius * 0.36f),
                    radius = baseRadius * 0.54f
                ),
                radius = baseRadius * 0.54f,
                center = Offset(center.x - baseRadius * 0.32f, center.y - baseRadius * 0.34f)
            )

            // Orbiting micro-spark indicator when connecting or thinking
            if (connectionState == LiveConnectionState.CONNECTING ||
                connectionState == LiveConnectionState.THINKING ||
                connectionState == LiveConnectionState.RECONNECTING
            ) {
                val sparkR = baseRadius * 1.18f
                val sparkPos = Offset(
                    x = center.x + cos(angleRad * 2f) * sparkR,
                    y = center.y + sin(angleRad * 2f) * sparkR
                )
                drawCircle(
                    color = Color(0xFFFFF8EE),
                    radius = 5.dp.toPx(),
                    center = sparkPos
                )
            }
        }
    }
}
