package com.jarvis.assistant.ui.theme

import android.graphics.Paint as AndroidPaint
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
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

private val reusableShadowPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
    style = AndroidPaint.Style.FILL
}

/**
 * Draws a true diffused hardware-accelerated Gaussian drop shadow behind a rounded rectangle
 * without hard flat offset slabs or expensive full-tree Compose blur().
 */
internal fun DrawScope.drawDiffusedShadow(
    cornerRadiusPx: Float,
    blurRadiusPx: Float,
    offsetY: Float,
    shadowColor: Color,
    fillColor: Color = shadowColor,
    offsetX: Float = 0f,
    insetPx: Float = 0f
) {
    if (blurRadiusPx <= 0.5f) return
    drawIntoCanvas { canvas ->
        reusableShadowPaint.color = fillColor.toArgb()
        reusableShadowPaint.setShadowLayer(
            blurRadiusPx,
            offsetX,
            offsetY,
            shadowColor.toArgb()
        )
        canvas.nativeCanvas.drawRoundRect(
            insetPx,
            insetPx,
            size.width - insetPx,
            size.height - insetPx,
            cornerRadiusPx,
            cornerRadiusPx,
            reusableShadowPaint
        )
        reusableShadowPaint.clearShadowLayer()
    }
}

/**
 * Woven Warm Cotton (Light) & Warm Espresso (Dark) atmospheric background drawn on GPU.
 */
fun Modifier.cottonCanvasBackground(palette: JarvisClayPalette): Modifier = this.drawBehind {
    drawRect(color = palette.canvas)
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(palette.canvasGlowTopLeft, Color.Transparent),
            center = Offset(size.width * 0.14f, size.height * 0.08f),
            radius = size.maxDimension * 0.58f
        )
    )
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(palette.canvasGlowBottomRight, Color.Transparent),
            center = Offset(size.width * 0.88f, size.height * 0.90f),
            radius = size.maxDimension * 0.62f
        )
    )
}

/**
 * True Sculpted 3D Clay Card surface (`clay-card` 1:1 from screenshots & `src/index.css`):
 * - Soft diffused Gaussian ambient drop shadow + subtle upper-left catchlight
 * - 155-degree satin warm gradient fill
 * - Crisp top specular highlight rim + soft bottom inner shading + porcelain hairline border
 */
fun Modifier.claySurface(
    palette: JarvisClayPalette,
    cornerRadius: Dp = 24.dp,
    elevationDp: Dp = 5.dp
): Modifier = this.drawBehind {
    val radiusPx = cornerRadius.toPx()
    val cr = CornerRadius(radiusPx, radiusPx)
    val elevPx = elevationDp.toPx()

    // 1. Creamy diffused warm ambient drop shadow
    drawDiffusedShadow(
        cornerRadiusPx = radiusPx,
        blurRadiusPx = (elevPx * 3.2f).coerceAtLeast(8.dp.toPx()),
        offsetY = elevPx * 1.15f,
        shadowColor = palette.cardAmbientShadow,
        fillColor = palette.cardBottom
    )

    // 2. Main sculpted clay diagonal satin gradient
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(palette.cardTop, palette.cardBottom),
            start = Offset(0f, 0f),
            end = Offset(size.width * 0.42f, size.height)
        ),
        cornerRadius = cr
    )

    // 3. Soft inner bottom ceramic shade
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(
                Color.Transparent,
                if (palette.isDark) Color(0x28000000) else Color(0x10B29C82)
            ),
            startY = size.height * 0.72f,
            endY = size.height
        ),
        cornerRadius = cr
    )

    // 4. Top-left inner warm porcelain specular rim
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(palette.cardHighlightTop, Color.Transparent),
            startY = 0f,
            endY = (size.height * 0.28f).coerceAtLeast(10.dp.toPx())
        ),
        cornerRadius = cr,
        style = Stroke(width = 1.4.dp.toPx())
    )

    // 5. Crisp outer hairline border
    drawRoundRect(
        color = palette.cardBorder,
        cornerRadius = cr,
        style = Stroke(width = 1.dp.toPx())
    )
}

/**
 * Carved / recessed Clay Well (`clay-inset` 1:1 from screenshots & `src/index.css`)
 * for inputs, segmented pill tracks, empty-state trays, and badges.
 */
fun Modifier.clayInset(
    palette: JarvisClayPalette,
    cornerRadius: Dp = 18.dp,
    focused: Boolean = false
): Modifier = this.drawBehind {
    val radiusPx = cornerRadius.toPx()
    val cr = CornerRadius(radiusPx, radiusPx)

    // Subtle bottom-right outer white catchlight simulating carved lip
    if (!palette.isDark) {
        drawRoundRect(
            color = Color(0xB8FFFFFF),
            topLeft = Offset(0f, 1.dp.toPx()),
            size = Size(size.width, size.height),
            cornerRadius = cr,
            style = Stroke(width = 1.dp.toPx())
        )
    }

    // Recessed warm base fill
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(palette.insetTop, palette.insetBottom)
        ),
        cornerRadius = cr
    )

    // Inner top recessed shadow gradient
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(palette.insetShadow, Color.Transparent),
            startY = 0f,
            endY = 9.dp.toPx()
        ),
        cornerRadius = cr
    )

    // Border (with subtle teal focus ring matching Reminders/Settings screenshots)
    drawRoundRect(
        color = if (focused) palette.tealMid.copy(alpha = 0.55f) else palette.insetBorder,
        cornerRadius = cr,
        style = Stroke(width = if (focused) 1.5.dp.toPx() else 1.dp.toPx())
    )
}

/**
 * Non-interactive sculpted 3D Clay icon tile (`cotton-icon-3d-*` 1:1 from screenshots & `src/index.css`)
 * used inside GlassCottonDock tabs, Voice Engine cards, and top-left brand badge.
 */
fun Modifier.clayIconTile(
    palette: JarvisClayPalette,
    tone: ClayTone = ClayTone.SOFT,
    cornerRadius: Dp = 13.dp,
    lipDp: Dp = 2.5.dp
): Modifier = this.drawBehind {
    val radiusPx = cornerRadius.toPx()
    val cr = CornerRadius(radiusPx, radiusPx)
    val lipPx = lipDp.toPx()

    val (topColor, midColor, bottomColor, bevelColor, highlightColor, shadowColor) = when (tone) {
        ClayTone.PRIMARY -> ClayToneColors(
            palette.terracottaTop, palette.terracottaMid, palette.terracottaBottom,
            palette.terracottaBevel, Color(0x88FFEADF), Color(0x52C94B30)
        )
        ClayTone.TEAL -> ClayToneColors(
            palette.tealTop, palette.tealMid, palette.tealBottom,
            palette.tealBevel, Color(0x70E0FAF8), Color(0x4D1E5557)
        )
        ClayTone.ESPRESSO -> ClayToneColors(
            palette.espressoTop, palette.espressoMid, palette.espressoBottom,
            palette.espressoBevel, Color(0x42FFF6EA), Color(0x52120E0B)
        )
        ClayTone.DANGER -> ClayToneColors(
            palette.dangerTop, palette.dangerMid, palette.dangerBottom,
            palette.dangerBevel, Color(0x70FFE0E0), Color(0x52A52525)
        )
        ClayTone.SOFT -> ClayToneColors(
            palette.softTop, palette.cardBottom, palette.softBottom,
            palette.softBevel, palette.cardHighlightTop,
            if (palette.isDark) Color(0x7A000000) else Color(0x28664F39)
        )
    }

    drawDiffusedShadow(
        cornerRadiusPx = radiusPx,
        blurRadiusPx = 7.dp.toPx(),
        offsetY = lipPx + 1.5.dp.toPx(),
        shadowColor = shadowColor,
        fillColor = bevelColor
    )

    if (lipPx > 0.3f) {
        drawRoundRect(
            color = bevelColor,
            topLeft = Offset(0f, lipPx),
            size = Size(size.width, size.height),
            cornerRadius = cr
        )
    }

    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(topColor, midColor, bottomColor),
            start = Offset(0f, 0f),
            end = Offset(size.width * 0.45f, size.height)
        ),
        cornerRadius = cr
    )

    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(highlightColor, Color.Transparent),
            startY = 0f,
            endY = size.height * 0.42f
        ),
        cornerRadius = cr,
        style = Stroke(width = 1.2.dp.toPx())
    )
}

private data class ClayToneColors(
    val top: Color,
    val mid: Color,
    val bottom: Color,
    val bevel: Color,
    val highlight: Color,
    val shadow: Color
)

/**
 * Hardware-accelerated Sculpted 3D Clay Button modifier with creamy diffused drop shadow,
 * physical 3D bottom lip bevel, inner specular top highlight, and 120Hz spring press compression.
 */
fun Modifier.clayButton(
    palette: JarvisClayPalette,
    tone: ClayTone = ClayTone.SOFT,
    cornerRadius: Dp = 18.dp,
    enabled: Boolean = true,
    enforceMinTouchTarget: Boolean = true,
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

    val colors = when (tone) {
        ClayTone.PRIMARY -> ClayToneColors(
            palette.terracottaTop, palette.terracottaMid, palette.terracottaBottom,
            palette.terracottaBevel, Color(0x88FFE8DA),
            if (palette.isDark) Color(0x66000000) else Color(0x4FC94B30)
        )
        ClayTone.TEAL -> ClayToneColors(
            palette.tealTop, palette.tealMid, palette.tealBottom,
            palette.tealBevel, Color(0x70D8F8F5),
            if (palette.isDark) Color(0x66000000) else Color(0x471F5A5C)
        )
        ClayTone.ESPRESSO -> ClayToneColors(
            palette.espressoTop, palette.espressoMid, palette.espressoBottom,
            palette.espressoBevel, Color(0x42FFF8EC),
            Color(0x52120E0B)
        )
        ClayTone.DANGER -> ClayToneColors(
            palette.dangerTop, palette.dangerMid, palette.dangerBottom,
            palette.dangerBevel, Color(0x70FFDCDC),
            Color(0x4FA52525)
        )
        ClayTone.SOFT -> ClayToneColors(
            palette.softTop, palette.cardBottom, palette.softBottom,
            palette.softBevel, palette.cardHighlightTop,
            if (palette.isDark) Color(0x80000000) else Color(0x2A664F39)
        )
    }

    val shape = RoundedCornerShape(cornerRadius)
    val baseModifier = if (enforceMinTouchTarget) {
        this.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
    } else {
        this
    }

    baseModifier
        .graphicsLayer {
            val scale = 1f - (0.026f * pressFraction)
            scaleX = scale
            scaleY = scale
            translationY = (2.6.dp.toPx()) * pressFraction
            alpha = if (enabled) 1f else 0.56f
        }
        .drawBehind {
            val radiusPx = cornerRadius.toPx()
            val cr = CornerRadius(radiusPx, radiusPx)
            val bevelHeight = (3.dp.toPx()) * (1f - pressFraction * 0.85f)

            // 1. Creamy diffused drop shadow beneath the sculpted clay button
            drawDiffusedShadow(
                cornerRadiusPx = radiusPx,
                blurRadiusPx = (10.dp.toPx()) * (1f - pressFraction * 0.45f),
                offsetY = bevelHeight + 2.dp.toPx() * (1f - pressFraction * 0.5f),
                shadowColor = colors.shadow,
                fillColor = colors.bevel
            )

            // 2. Physical 3D bottom lip bevel
            if (bevelHeight > 0.3f) {
                drawRoundRect(
                    color = colors.bevel,
                    topLeft = Offset(0f, bevelHeight),
                    size = Size(size.width, size.height),
                    cornerRadius = cr
                )
            }

            // 3. Sculpted 3-stop clay gradient face
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(colors.top, colors.mid, colors.bottom),
                    start = Offset(0f, 0f),
                    end = Offset(size.width * 0.42f, size.height)
                ),
                cornerRadius = cr
            )

            // 4. Inner top-left specular highlight rim
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(colors.highlight, Color.Transparent),
                    startY = 0f,
                    endY = (size.height * 0.36f).coerceAtLeast(10.dp.toPx())
                ),
                cornerRadius = cr,
                style = Stroke(width = 1.3.dp.toPx())
            )

            // 5. Delicate porcelain rim on soft buttons
            if (tone == ClayTone.SOFT) {
                drawRoundRect(
                    color = palette.cardBorder,
                    cornerRadius = cr,
                    style = Stroke(width = 0.9.dp.toPx())
                )
            }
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
    enforceMinTouchTarget: Boolean = true,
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
            enforceMinTouchTarget = enforceMinTouchTarget,
            hapticStyle = hapticStyle,
            onClick = onClick
        ),
        contentAlignment = contentAlignment,
        content = content
    )
}
