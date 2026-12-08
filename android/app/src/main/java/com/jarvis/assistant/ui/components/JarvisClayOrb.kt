package com.jarvis.assistant.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisTheme
import kotlin.math.PI
import kotlin.math.sin

/**
 * Signature 3D Terracotta Sculpted Clay Orb (`VoiceHub.tsx` 1:1 restoration).
 *
 * - Recessed circular clay well (`clay-inset`) housing the multi-layered GPU `Canvas` sphere.
 * - Outer concentric breathing rings (`infiniteTransition`).
 * - Main 3D sphere with radial/linear terracotta shading (`#F4845B -> #DF5939 -> #BF3C25`),
 *   top-left specular highlight arc, and 3D bottom lip (`#9A2B19`).
 * - **Idle State**: Crisp white microphone icon + `"Tap to Speak"`.
 * - **Listening State**: Spring expansion (`1.06f`), Crimson-Red morph (`#E85E5E -> #CA3838 -> #A52525`
 *   with `#821B1B` lip), `"Listening"` label, and **5 animated white vertical waveform bars**
 *   driven by live microphone RMS amplitude (with smooth sinusoidal motion when quiet).
 * - **Thinking / Speaking State**: Pulsing Deep Teal halo (`#52A09C -> #21575A`) with
 *   3 bouncing dots (`Thinking`) or 5 equalizer bars (`Speaking`).
 */
@Composable
fun JarvisClayOrb(
    connectionState: LiveConnectionState,
    audioLevelState: State<Float>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 188.dp,
    isCalibratingIntro: Boolean = false
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val isListening = connectionState == LiveConnectionState.LISTENING ||
        connectionState == LiveConnectionState.CONNECTED ||
        connectionState == LiveConnectionState.OFFLINE_FALLBACK
    val isSpeaking = connectionState == LiveConnectionState.SPEAKING
    val isThinking = connectionState == LiveConnectionState.THINKING ||
        connectionState == LiveConnectionState.CONNECTING ||
        connectionState == LiveConnectionState.RECONNECTING ||
        isCalibratingIntro

    val infiniteTransition = rememberInfiniteTransition(label = "jarvisClayOrbMotion")
    val breathPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbBreathPhase"
    )
    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbWavePhase"
    )

    val targetScale = when {
        isPressed -> 0.95f
        isListening || isSpeaking -> 1.05f
        else -> 1.0f
    }
    val springScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "orbSpringScale"
    )

    // Exact colors matching `VoiceHub.tsx` and `src/index.css`
    val sphereTop: Color
    val sphereMid: Color
    val sphereBottom: Color
    val sphereLip: Color
    val ringColor: Color

    when {
        isListening -> {
            // Active Listening -> Crimson-Red clay-btn-danger morph (#E85E5E -> #CA3838 -> #A52525)
            sphereTop = palette.dangerTop
            sphereMid = palette.dangerMid
            sphereBottom = palette.dangerBottom
            sphereLip = palette.dangerBevel
            ringColor = palette.dangerMid
        }
        isSpeaking || isThinking -> {
            // Thinking / Speaking -> Deep Teal clay-btn-teal morph (#52A09C -> #327676 -> #21575A)
            sphereTop = palette.tealTop
            sphereMid = palette.tealMid
            sphereBottom = palette.tealBottom
            sphereLip = palette.tealBevel
            ringColor = palette.tealTop
        }
        else -> {
            // Idle / Ready -> Signature Terracotta clay-btn-primary (#F4845B -> #DF5939 -> #BF3C25)
            sphereTop = palette.terracottaTop
            sphereMid = palette.terracottaMid
            sphereBottom = palette.terracottaBottom
            sphereLip = palette.terracottaBevel
            ringColor = palette.terracottaMid
        }
    }

    val centerLabel = when {
        isCalibratingIntro -> "Calibrating"
        connectionState == LiveConnectionState.CONNECTING -> "Connecting"
        connectionState == LiveConnectionState.RECONNECTING -> "Reconnecting"
        isThinking -> "Thinking"
        isSpeaking -> "Speaking"
        isListening -> "Listening"
        else -> "Tap to Speak"
    }

    val a11yDescription = when {
        isListening -> "JARVIS is listening. Tap to stop."
        isSpeaking -> "JARVIS is speaking. Tap to interrupt."
        isThinking -> "JARVIS is thinking."
        else -> "Tap to speak to JARVIS"
    }

    Box(
        modifier = modifier
            .size(size)
            .testTag("jarvis_clay_orb")
            .semantics { contentDescription = a11yDescription }
            .clip(CircleShape)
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
                    val rms = audioLevelState.value.coerceIn(0f, 1f)
                    val s = springScale + (rms * 0.06f)
                    scaleX = s
                    scaleY = s
                }
        ) {
            val rms = audioLevelState.value.coerceIn(0f, 1f)
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val wellRadius = this.size.minDimension * 0.48f
            val sphereRadius = this.size.minDimension * 0.365f

            // 1. Outer concentric breathing rings (orb-halo-ring-1 & orb-halo-ring-2)
            val ring1Radius = wellRadius * (0.93f + breathPhase * 0.06f + rms * 0.08f)
            drawCircle(
                color = ringColor.copy(alpha = (0.18f + (1f - breathPhase) * 0.14f).coerceIn(0.06f, 0.36f)),
                radius = ring1Radius,
                center = center,
                style = Stroke(width = 1.5.dp.toPx())
            )

            val ring2Radius = wellRadius * (0.84f + (1f - breathPhase) * 0.07f + rms * 0.10f)
            drawCircle(
                color = ringColor.copy(alpha = (0.24f + breathPhase * 0.14f).coerceIn(0.08f, 0.42f)),
                radius = ring2Radius,
                center = center,
                style = Stroke(width = 2.dp.toPx())
            )

            // 2. Recessed circular clay well (clay-inset housing)
            drawCircle(
                brush = Brush.verticalGradient(
                    colors = listOf(palette.insetTop, palette.insetBottom),
                    startY = center.y - wellRadius * 0.86f,
                    endY = center.y + wellRadius * 0.86f
                ),
                radius = wellRadius * 0.84f,
                center = center
            )
            drawCircle(
                color = palette.insetBorder,
                radius = wellRadius * 0.84f,
                center = center,
                style = Stroke(width = 1.2.dp.toPx())
            )

            // 3. Soft directional ambient shadow under the 3D sphere
            drawCircle(
                color = palette.cardAmbientShadow,
                radius = sphereRadius * 0.98f,
                center = Offset(center.x, center.y + 7.dp.toPx())
            )

            // 4. Sculpted 3D bottom lip bevel (#9A2B19 / #821B1B / #173F42)
            val lipOffset = if (isPressed) 1.5.dp.toPx() else 4.dp.toPx()
            drawCircle(
                color = sphereLip,
                radius = sphereRadius,
                center = Offset(center.x, center.y + lipOffset)
            )

            // 5. Main 3D Sculpted Sphere with radial + linear terracotta/crimson/teal shading
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(sphereTop, sphereMid, sphereBottom),
                    start = Offset(center.x - sphereRadius * 0.65f, center.y - sphereRadius * 0.75f),
                    end = Offset(center.x + sphereRadius * 0.65f, center.y + sphereRadius * 0.85f)
                ),
                radius = sphereRadius,
                center = center
            )

            // 6. Top-left specular catchlight highlight arc
            val highlightCenter = Offset(
                x = center.x - sphereRadius * 0.28f,
                y = center.y - sphereRadius * 0.32f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x70FFF6EE), Color.Transparent),
                    center = highlightCenter,
                    radius = sphereRadius * 0.62f
                ),
                radius = sphereRadius * 0.62f,
                center = highlightCenter
            )

            // Crisp inner top highlight rim
            drawCircle(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0x66FFE8DA), Color.Transparent),
                    startY = center.y - sphereRadius,
                    endY = center.y
                ),
                radius = sphereRadius - 1.dp.toPx(),
                center = center,
                style = Stroke(width = 1.4.dp.toPx())
            )
        }

        // Foreground Icon / Equalizer Waveform + Label inside the 3D Orb
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 12.dp)
        ) {
            when {
                isListening || isSpeaking -> {
                    // 5 Animated White Vertical Waveform Bars driven by live RMS + smooth sinusoidal fallback
                    Canvas(
                        modifier = Modifier
                            .size(width = 44.dp, height = 28.dp)
                            .testTag("orb_waveform_bars")
                    ) {
                        val rms = audioLevelState.value.coerceIn(0f, 1f)
                        val barCount = 5
                        val barWidth = 4.dp.toPx()
                        val spacing = 4.5.dp.toPx()
                        val totalWidth = barCount * barWidth + (barCount - 1) * spacing
                        val startX = (this.size.width - totalWidth) / 2f
                        val maxBarHeight = this.size.height
                        val minBarHeight = 6.dp.toPx()
                        val phaseMultipliers = floatArrayOf(0.55f, 0.85f, 1.0f, 0.80f, 0.60f)

                        for (i in 0 until barCount) {
                            val idleWave = ((sin(wavePhase + i * 0.85f) + 1f) * 0.5f)
                            val energy = (idleWave * 0.38f + rms * 0.82f) * phaseMultipliers[i]
                            val barH = (minBarHeight + (maxBarHeight - minBarHeight) * energy.coerceIn(0.15f, 1f))
                            val left = startX + i * (barWidth + spacing)
                            val top = (maxBarHeight - barH) / 2f
                            drawRoundRect(
                                color = Color.White,
                                topLeft = Offset(left, top),
                                size = Size(barWidth, barH),
                                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                            )
                        }
                    }
                }
                isThinking -> {
                    // 3 Bouncing White Dots for Thinking / Calibrating / Connecting
                    Canvas(
                        modifier = Modifier
                            .size(width = 36.dp, height = 24.dp)
                            .testTag("orb_thinking_dots")
                    ) {
                        val dotRadius = 3.6.dp.toPx()
                        val gap = 10.dp.toPx()
                        val cx = this.size.width / 2f
                        val cy = this.size.height / 2f
                        for (i in -1..1) {
                            val bounce = sin(wavePhase + (i + 1) * 0.9f) * 4.dp.toPx()
                            drawCircle(
                                color = Color.White,
                                radius = dotRadius,
                                center = Offset(cx + i * gap, cy + bounce)
                            )
                        }
                    }
                }
                else -> {
                    Icon(
                        imageVector = if (isSpeaking) Icons.Filled.VolumeUp else Icons.Filled.Mic,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(30.dp)
                    )
                }
            }

            Spacer(Modifier.height(7.dp))

            Text(
                text = centerLabel,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.2.sp
                ),
                color = Color.White
            )
        }
    }
}
