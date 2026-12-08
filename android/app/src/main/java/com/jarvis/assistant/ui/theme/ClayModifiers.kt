package com.jarvis.assistant.ui.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class ClayTone {
    SOFT,
    PRIMARY,
    TEAL,
    ESPRESSO,
    DANGER
}

/**
 * Woven Warm Cotton (Light) & Warm Espresso (Dark) atmospheric background drawn on GPU
 * with zero expensive blur passes.
 */
fun Modifier.cottonCanvasBackground(palette: JarvisClayPalette): Modifier = this.drawBehind {
    drawRect(color = palette.canvas)
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(palette.canvasGlowTopLeft, Color.Transparent),
            center = Offset(size.width * 0.12f, size.height * 0.08f),
            radius = size.maxDimension * 0.56f
        )
    )
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(palette.canvasGlowBottomRight, Color.Transparent),
            center = Offset(size.width * 0.88f, size.height * 0.90f),
            radius = size.maxDimension * 0.60f
        )
    )
}

/**
 * Hardware-accelerated elevated Sculpted Clay Card surface (120Hz scroll safe — zero blur()).
 */
fun Modifier.claySurface(
    palette: JarvisClayPalette,
    cornerRadius: Dp = 24.dp,
    elevationDp: Dp = 4.dp
): Modifier = this.drawBehind {
    val radiusPx = cornerRadius.toPx()
    val cr = CornerRadius(radiusPx, radiusPx)
    val elevPx = elevationDp.toPx()

    // Soft ambient bottom depth shadow
    drawRoundRect(
        color = palette.cardAmbientShadow,
        topLeft = Offset(0f, elevPx),
        size = Size(size.width, size.height),
        cornerRadius = cr
    )

    // Main sculpted clay linear gradient
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(palette.cardTop, palette.cardBottom),
            start = Offset(0f, 0f),
            end = Offset(size.width * 0.5f, size.height)
        ),
        cornerRadius = cr
    )

    // Top-left inner warm highlight rim
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(palette.cardHighlightTop, Color.Transparent),
            startY = 0f,
            endY = size.height * 0.25f
        ),
        cornerRadius = cr,
        style = Stroke(width = 1.25.dp.toPx())
    )

    // Crisp outer clay border
    drawRoundRect(
        color = palette.cardBorder,
        cornerRadius = cr,
        style = Stroke(width = 1.dp.toPx())
    )
}

/**
 * Hardware-accelerated recessed Clay Well / Inset surface for inputs, badges, and grouped lists.
 */
fun Modifier.clayInset(
    palette: JarvisClayPalette,
    cornerRadius: Dp = 18.dp
): Modifier = this.drawBehind {
    val radiusPx = cornerRadius.toPx()
    val cr = CornerRadius(radiusPx, radiusPx)

    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(palette.insetTop, palette.insetBottom)
        ),
        cornerRadius = cr
    )

    // Inner top shadow simulating recessed depth
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(palette.insetShadow, Color.Transparent),
            startY = 0f,
            endY = 8.dp.toPx()
        ),
        cornerRadius = cr
    )

    drawRoundRect(
        color = palette.insetBorder,
        cornerRadius = cr,
        style = Stroke(width = 1.dp.toPx())
    )
}

/**
 * Hardware-accelerated Sculpted 3D Clay Button modifier with 120Hz spring press physics
 * (`dampingRatio = 0.65f`, `stiffness = Spring.StiffnessMediumLow`) and zero blur overhead.
 */
fun Modifier.clayButton(
    palette: JarvisClayPalette,
    tone: ClayTone = ClayTone.SOFT,
    cornerRadius: Dp = 18.dp,
    enabled: Boolean = true,
    hapticStyle: HapticStyle = HapticStyle.LIGHT,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val context = LocalContext.current

    val pressFraction by animateFloatAsState(
        targetValue = if (isPressed && enabled) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.65f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "clayPress"
    )

    val topColor: Color
    val midColor: Color
    val bottomColor: Color
    val bevelColor: Color
    val highlightColor: Color

    when (tone) {
        ClayTone.PRIMARY -> {
            topColor = palette.terracottaTop
            midColor = palette.terracottaMid
            bottomColor = palette.terracottaBottom
            bevelColor = palette.terracottaBevel
            highlightColor = Color(0x78FFE8DA)
        }
        ClayTone.TEAL -> {
            topColor = palette.tealTop
            midColor = palette.tealMid
            bottomColor = palette.tealBottom
            bevelColor = palette.tealBevel
            highlightColor = Color(0x66D8F8F5)
        }
        ClayTone.ESPRESSO -> {
            topColor = palette.espressoTop
            midColor = palette.espressoMid
            bottomColor = palette.espressoBottom
            bevelColor = palette.espressoBevel
            highlightColor = Color(0x38FFF8EC)
        }
        ClayTone.DANGER -> {
            topColor = palette.dangerTop
            midColor = palette.dangerMid
            bottomColor = palette.dangerBottom
            bevelColor = palette.dangerBevel
            highlightColor = Color(0x66FFDCDC)
        }
        ClayTone.SOFT -> {
            topColor = palette.softTop
            midColor = palette.cardBottom
            bottomColor = palette.softBottom
            bevelColor = palette.softBevel
            highlightColor = palette.cardHighlightTop
        }
    }

    val shape = RoundedCornerShape(cornerRadius)

    this
        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        .graphicsLayer {
            val scale = 1f - (0.028f * pressFraction)
            scaleX = scale
            scaleY = scale
            translationY = (2.8.dp.toPx()) * pressFraction
            alpha = if (enabled) 1f else 0.52f
        }
        .drawBehind {
            val radiusPx = cornerRadius.toPx()
            val cr = CornerRadius(radiusPx, radiusPx)
            val bevelHeight = (3.dp.toPx()) * (1f - pressFraction)

            // 3D sculpted bottom lip bevel
            if (bevelHeight > 0.3f) {
                drawRoundRect(
                    color = bevelColor,
                    topLeft = Offset(0f, bevelHeight),
                    size = Size(size.width, size.height),
                    cornerRadius = cr
                )
            }

            // Sculpted gradient face
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(topColor, midColor, bottomColor),
                    start = Offset(0f, 0f),
                    end = Offset(size.width * 0.45f, size.height)
                ),
                cornerRadius = cr
            )

            // Inner specular top catchlight
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(highlightColor, Color.Transparent),
                    startY = 0f,
                    endY = size.height * 0.32f
                ),
                cornerRadius = cr,
                style = Stroke(width = 1.2.dp.toPx())
            )
        }
        .clip(shape)
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = Role.Button
        ) {
            JarvisHaptics.perform(context, hapticStyle)
            onClick()
        }
}

@Composable
fun ClayButtonContainer(
    modifier: Modifier = Modifier,
    tone: ClayTone = ClayTone.SOFT,
    cornerRadius: Dp = 18.dp,
    enabled: Boolean = true,
    hapticStyle: HapticStyle = HapticStyle.LIGHT,
    onClick: () -> Unit,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit
) {
    val palette = JarvisTheme.clay
    Box(
        modifier = modifier.clayButton(
            palette = palette,
            tone = tone,
            cornerRadius = cornerRadius,
            enabled = enabled,
            hapticStyle = hapticStyle,
            onClick = onClick
        ),
        contentAlignment = contentAlignment,
        content = content
    )
}
