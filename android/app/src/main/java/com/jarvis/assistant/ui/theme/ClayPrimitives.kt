package com.jarvis.assistant.ui.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Custom JARVIS Geometric Emblem (`JarvisMark.tsx` 1:1 port).
 * Renders the concentric octagonal core and precision radial ticks in pure Compose Canvas.
 */
@Composable
fun JarvisMarkIcon(
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
    tint: Color = JarvisTheme.clay.terracottaAccentText
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w / 2f
        val cy = h / 2f
        val rOuter = minOf(w, h) * 0.42f
        val rInner = minOf(w, h) * 0.19f
        val strokeOuter = Stroke(width = minOf(w, h) * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round)

        drawCircle(
            color = tint,
            radius = rOuter,
            center = Offset(cx, cy),
            style = strokeOuter
        )
        drawCircle(
            color = tint,
            radius = rInner,
            center = Offset(cx, cy)
        )
        // Precision North/South/East/West ticks
        val tickStart = rOuter * 0.72f
        val tickEnd = rOuter * 1.12f
        val tickStroke = minOf(w, h) * 0.09f
        drawLine(tint, Offset(cx, cy - tickStart), Offset(cx, cy - tickEnd), strokeWidth = tickStroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(cx, cy + tickStart), Offset(cx, cy + tickEnd), strokeWidth = tickStroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(cx - tickStart, cy), Offset(cx - tickEnd, cy), strokeWidth = tickStroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(cx + tickStart, cy), Offset(cx + tickEnd, cy), strokeWidth = tickStroke, cap = StrokeCap.Round)
    }
}

/**
 * Sculpted Soft Surface modifier (`clay-surface-soft` from `src/index.css`).
 */
fun Modifier.claySoftSurface(
    palette: JarvisClayPalette,
    cornerRadius: Dp = 20.dp
): Modifier = this.drawBehind {
    val radiusPx = cornerRadius.toPx()
    val cr = CornerRadius(radiusPx, radiusPx)
    val top = if (palette.isDark) Color(0xFF2B241F) else Color(0xFFFAF6EE)
    val bottom = if (palette.isDark) Color(0xFF221C18) else Color(0xFFF1EAE0)

    drawRoundRect(
        color = palette.cardAmbientShadow.copy(alpha = 0.09f),
        topLeft = Offset(0f, 3.dp.toPx()),
        size = Size(size.width, size.height),
        cornerRadius = cr
    )
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(top, bottom),
            start = Offset(0f, 0f),
            end = Offset(size.width * 0.5f, size.height)
        ),
        cornerRadius = cr
    )
    drawRoundRect(
        color = palette.cardBorder,
        cornerRadius = cr,
        style = Stroke(width = 1.dp.toPx())
    )
}

/**
 * True Sculpted 3D Clay Toggle Switch (`clay-switch-on` / `clay-switch-off` + `clay-switch-thumb`
 * from `src/index.css`) with 120Hz spring thumb travel and full accessibility semantics.
 */
@Composable
fun ClaySwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    testTag: String = ""
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val thumbProgress by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "claySwitchThumb"
    )
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.95f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "claySwitchPress"
    )

    val taggedModifier = if (testTag.isNotBlank()) modifier.testTag(testTag) else modifier

    Box(
        modifier = taggedModifier
            .width(52.dp)
            .height(30.dp)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
                alpha = if (enabled) 1f else 0.5f
            }
            .drawBehind {
                val cr = CornerRadius(size.height / 2f, size.height / 2f)
                if (checked) {
                    // 3D bottom lip on active teal track
                    drawRoundRect(
                        color = palette.tealBevel,
                        topLeft = Offset(0f, 2.dp.toPx()),
                        size = Size(size.width, size.height),
                        cornerRadius = cr
                    )
                    drawRoundRect(
                        brush = Brush.linearGradient(
                            colors = listOf(palette.tealTop, palette.tealMid, palette.tealBottom),
                            start = Offset(0f, 0f),
                            end = Offset(size.width, size.height)
                        ),
                        cornerRadius = cr
                    )
                } else {
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(palette.switchOffTop, palette.switchOffBottom)
                        ),
                        cornerRadius = cr
                    )
                    drawRoundRect(
                        color = palette.switchOffBorder,
                        cornerRadius = cr,
                        style = Stroke(width = 1.dp.toPx())
                    )
                }
            }
            .clip(CircleShape)
            .semantics {
                role = Role.Switch
                toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
                selected = checked
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled
            ) {
                JarvisHaptics.perform(context, HapticStyle.LIGHT)
                onCheckedChange(!checked)
            }
            .padding(horizontal = 3.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .graphicsLayer {
                    val travelPx = (52.dp - 30.dp).toPx()
                    translationX = travelPx * thumbProgress
                }
                .size(24.dp)
                .drawBehind {
                    drawCircle(
                        color = Color(0x45000000),
                        radius = size.minDimension / 2f,
                        center = Offset(size.width / 2f, size.height / 2f + 1.5.dp.toPx())
                    )
                    drawCircle(
                        brush = Brush.linearGradient(
                            colors = listOf(Color(0xFFFFFFFF), Color(0xFFF3ECE1))
                        ),
                        radius = size.minDimension / 2f
                    )
                }
        )
    }
}
