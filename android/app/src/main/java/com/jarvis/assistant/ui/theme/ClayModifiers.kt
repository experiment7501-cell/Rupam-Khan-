package com.jarvis.assistant.ui.theme

import android.graphics.Paint as AndroidPaint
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
 * while keeping the caster fill subtle so it never washes out the crisp 3D physical bevel lip above it.
 */
internal fun DrawScope.drawDiffusedShadow(
    cornerRadiusPx: Float,
    blurRadiusPx: Float,
    offsetY: Float,
    shadowColor: Color,
    fillColor: Color = shadowColor.copy(alpha = 0.08f),
    offsetX: Float = 0f,
    insetPx: Float = 1.5f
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
 * Draws the crisp, 100% opaque, unblurred 3D physical bottom bevel lip (`0 3.5px 0 0 <bevelColor>`)
 * that gives v87 buttons, icon tiles, switches, and cards their unmistakable sculpted clay depth.
 */
internal fun DrawScope.drawSharpBottomBevelLip(
    cornerRadius: CornerRadius,
    lipHeightPx: Float,
    bevelColor: Color,
    rimShadowColor: Color = Color.Transparent
) {
    if (lipHeightPx <= 0.25f) return
    // 1. Subtle contact shadow directly under the physical bevel lip
    if (rimShadowColor.alpha > 0.01f) {
        drawRoundRect(
            color = rimShadowColor,
            topLeft = Offset(0f, lipHeightPx + 1.1.dp.toPx()),
            size = Size(size.width, size.height),
            cornerRadius = cornerRadius
        )
    }
    // 2. Crisp 100% opaque physical 3D bottom ledge (zero blur)
    drawRoundRect(
        color = bevelColor,
        topLeft = Offset(0f, lipHeightPx),
        size = Size(size.width, size.height),
        cornerRadius = cornerRadius
    )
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
 * True Sculpted 3D Clay Card surface (`clay-card` 1:1 from `v87` `src/index.css`):
 * - Soft diffused Gaussian ambient drop shadow + upper-left porcelain catchlight
 * - Crisp 2.2dp ceramic bottom bevel ledge so cards feel sculpted in 3D space
 * - 160-degree 3-stop satin warm gradient fill
 * - Inner bottom contour shade (`inset 0 -2.5px 4px`) + crisp top specular dome rim + hairline border
 */
fun Modifier.claySurface(
    palette: JarvisClayPalette,
    cornerRadius: Dp = 24.dp,
    elevationDp: Dp = 5.dp,
    lipDp: Dp = 2.2.dp
): Modifier = this.drawBehind {
    val radiusPx = cornerRadius.toPx()
    val cr = CornerRadius(radiusPx, radiusPx)
    val elevPx = elevationDp.toPx()
    val lipPx = lipDp.toPx()

    // 1. Creamy diffused warm ambient drop shadow
    drawDiffusedShadow(
        cornerRadiusPx = radiusPx,
        blurRadiusPx = (elevPx * 3.0f).coerceAtLeast(9.dp.toPx()),
        offsetY = lipPx + elevPx * 0.95f,
        shadowColor = palette.cardAmbientShadow,
        insetPx = 2.dp.toPx()
    )

    // 2. Crisp 3D ceramic bottom bevel lip (unblurred physical ledge)
    val cardLipColor = if (palette.isDark) Color(0xFF120E0C) else Color(0xFFDDD2C2)
    drawSharpBottomBevelLip(
        cornerRadius = cr,
        lipHeightPx = lipPx,
        bevelColor = cardLipColor,
        rimShadowColor = if (palette.isDark) Color(0x40000000) else Color(0x16523F2D)
    )

    // 3. Main sculpted 160deg 3-stop clay diagonal satin gradient
    val cardMid = if (palette.isDark) Color(0xFF231D19) else Color(0xFFFCF8F1)
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(palette.cardTop, cardMid, palette.cardBottom),
            start = Offset(0f, 0f),
            end = Offset(size.width * 0.36f, size.height)
        ),
        cornerRadius = cr
    )

    // 4. Inner bottom ceramic contour shade (`inset 0 -2.5px 4px`)
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(
                Color.Transparent,
                if (palette.isDark) Color(0x36000000) else Color(0x1CB29C82)
            ),
            startY = size.height * 0.68f,
            endY = size.height
        ),
        cornerRadius = cr
    )

    // 5. Top-left inner warm porcelain specular dome rim (`inset 0 1.5px 0`)
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(palette.cardHighlightTop, Color.Transparent),
            startY = 0f,
            endY = (size.height * 0.34f).coerceAtLeast(12.dp.toPx())
        ),
        cornerRadius = cr,
        style = Stroke(width = 1.5.dp.toPx())
    )

    // 6. Crisp outer hairline border
    drawRoundRect(
        color = palette.cardBorder,
        cornerRadius = cr,
        style = Stroke(width = 1.dp.toPx())
    )
}

/**
 * Carved / recessed 3D Clay Well (`clay-inset` 1:1 from `v87` `src/index.css`)
 * for inputs, composer bar, segmented pill tracks, empty-state trays, and badges:
 * - 180deg recessed gradient (`#EDE6DA -> #F4EFE6` Light / `#16120F -> #1C1714` Dark)
 * - Deep top & left inner cavity shadow (`inset 0 3px 6px`)
 * - Crisp bottom inner white catchlight rim (`inset 0 -1.5px 0 rgba(255,255,255,0.88)`)
 */
fun Modifier.clayInset(
    palette: JarvisClayPalette,
    cornerRadius: Dp = 18.dp,
    focused: Boolean = false
): Modifier = this.drawBehind {
    val radiusPx = cornerRadius.toPx()
    val cr = CornerRadius(radiusPx, radiusPx)

    // 1. Outer bottom-edge catchlight simulating a physical carved recess in the clay slab
    val outerCatchlight = if (palette.isDark) Color(0x18FFFFFF) else Color(0xD8FFFFFF)
    drawRoundRect(
        color = outerCatchlight,
        topLeft = Offset(0f, 1.3.dp.toPx()),
        size = Size(size.width, size.height),
        cornerRadius = cr,
        style = Stroke(width = 1.2.dp.toPx())
    )

    // 2. Recessed warm base fill (darker at top of cavity, slightly lighter at bottom floor)
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(palette.insetTop, palette.insetBottom)
        ),
        cornerRadius = cr
    )

    // 3. Deep top inner cavity shadow (`inset 0 3px 7px`)
    val topCavityShadow = if (palette.isDark) Color(0x96000000) else Color(0x28523F2D)
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(topCavityShadow, Color.Transparent),
            startY = 0f,
            endY = 11.dp.toPx().coerceAtMost(size.height * 0.48f)
        ),
        cornerRadius = cr
    )

    // 4. Subtle left inner wall shadow (`inset 2px 0 5px`)
    val sideCavityShadow = if (palette.isDark) Color(0x55000000) else Color(0x14523F2D)
    drawRoundRect(
        brush = Brush.horizontalGradient(
            colors = listOf(sideCavityShadow, Color.Transparent),
            startX = 0f,
            endX = 8.dp.toPx().coerceAtMost(size.width * 0.25f)
        ),
        cornerRadius = cr
    )

    // 5. Inner bottom specular catchlight along the recessed floor lip
    val bottomInnerRim = if (palette.isDark) Color(0x14FFFFFF) else Color(0xB8FFFFFF)
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color.Transparent, bottomInnerRim),
            startY = size.height * 0.65f,
            endY = size.height
        ),
        cornerRadius = cr,
        style = Stroke(width = 1.15.dp.toPx())
    )

    // 6. Crisp carved border (with warm teal ring when focused)
    drawRoundRect(
        color = if (focused) palette.tealMid.copy(alpha = 0.62f) else palette.insetBorder,
        cornerRadius = cr,
        style = Stroke(width = if (focused) 1.6.dp.toPx() else 1.dp.toPx())
    )
}

/**
 * Non-interactive sculpted 3D Clay icon tile (`cotton-icon-3d-*` 1:1 from `v87` `src/index.css`)
 * used inside GlassCottonDock tabs, Voice Engine cards, top-left brand badge, and modal medallions:
 * - Crisp unblurred `3.0dp–3.5dp` physical bottom bevel lip (`#9A2B19`, `#173F42`, `#D6CBBB`, `#120E0B`)
 * - 160deg 3-stop sculpted dome gradient
 * - Inner bottom contour shade + crisp top specular dome arc
 */
fun Modifier.clayIconTile(
    palette: JarvisClayPalette,
    tone: ClayTone = ClayTone.SOFT,
    cornerRadius: Dp = 13.dp,
    lipDp: Dp = 3.2.dp
): Modifier = this.drawBehind {
    val radiusPx = cornerRadius.toPx()
    val cr = CornerRadius(radiusPx, radiusPx)
    val lipPx = lipDp.toPx()

    val colors = resolveClayToneColors(palette, tone)

    // 1. Diffused ambient halo below the physical bevel lip
    drawDiffusedShadow(
        cornerRadiusPx = radiusPx,
        blurRadiusPx = 8.dp.toPx(),
        offsetY = lipPx + 2.dp.toPx(),
        shadowColor = colors.shadow,
        insetPx = 1.5.dp.toPx()
    )

    // 2. Crisp unblurred 3D physical bottom bevel lip (`0 3.2px 0 0`)
    drawSharpBottomBevelLip(
        cornerRadius = cr,
        lipHeightPx = lipPx,
        bevelColor = colors.bevel,
        rimShadowColor = colors.contactShadow
    )

    // 3. 160deg 3-stop sculpted dome face gradient
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(colors.top, colors.mid, colors.bottom),
            start = Offset(0f, 0f),
            end = Offset(size.width * 0.36f, size.height)
        ),
        cornerRadius = cr
    )

    // 4. Inner bottom dome contour shade (`inset 0 -2px 3px`)
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color.Transparent, colors.bottomInnerShade),
            startY = size.height * 0.62f,
            endY = size.height
        ),
        cornerRadius = cr
    )

    // 5. Crisp top inner specular dome highlight (`inset 0 1.5px 1px`)
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(colors.highlight, Color.Transparent),
            startY = 0f,
            endY = (size.height * 0.45f).coerceAtLeast(8.dp.toPx())
        ),
        cornerRadius = cr,
        style = Stroke(width = 1.4.dp.toPx())
    )

    // 6. Outer hairline border
    drawRoundRect(
        color = colors.border,
        cornerRadius = cr,
        style = Stroke(width = 0.9.dp.toPx())
    )
}

internal data class ClayToneColors(
    val top: Color,
    val mid: Color,
    val bottom: Color,
    val bevel: Color,
    val highlight: Color,
    val bottomInnerShade: Color,
    val border: Color,
    val shadow: Color,
    val contactShadow: Color
)

internal fun resolveClayToneColors(
    palette: JarvisClayPalette,
    tone: ClayTone
): ClayToneColors = when (tone) {
    ClayTone.PRIMARY -> ClayToneColors(
        top = palette.terracottaTop,
        mid = palette.terracottaMid,
        bottom = palette.terracottaBottom,
        bevel = palette.terracottaBevel, // #9A2B19 / #8E2717
        highlight = Color(0x9EFFEFE5),
        bottomInnerShade = Color(0x33000000),
        border = Color(0x389A2B19),
        shadow = if (palette.isDark) Color(0x6B000000) else Color(0x4DC94B30),
        contactShadow = Color(0x2E731D0F)
    )
    ClayTone.TEAL -> ClayToneColors(
        top = palette.tealTop,
        mid = palette.tealMid,
        bottom = palette.tealBottom,
        bevel = palette.tealBevel, // #173F42 / #1D4B4E
        highlight = Color(0x8AE6FCF9),
        bottomInnerShade = Color(0x33000000),
        border = Color(0x38173F42),
        shadow = if (palette.isDark) Color(0x6B000000) else Color(0x471F5A5C),
        contactShadow = Color(0x2E0F2C2E)
    )
    ClayTone.ESPRESSO -> ClayToneColors(
        top = palette.espressoTop,
        mid = palette.espressoMid,
        bottom = palette.espressoBottom,
        bevel = palette.espressoBevel, // #120E0B
        highlight = Color(0x54FFF8EC),
        bottomInnerShade = Color(0x42000000),
        border = Color(0x450B0806),
        shadow = Color(0x59120E0B),
        contactShadow = Color(0x38000000)
    )
    ClayTone.DANGER -> ClayToneColors(
        top = palette.dangerTop,
        mid = palette.dangerMid,
        bottom = palette.dangerBottom,
        bevel = palette.dangerBevel, // #821B1B
        highlight = Color(0x85FFE2E2),
        bottomInnerShade = Color(0x33000000),
        border = Color(0x38821B1B),
        shadow = Color(0x4FA52525),
        contactShadow = Color(0x2E5C1111)
    )
    ClayTone.SOFT -> ClayToneColors(
        top = palette.softTop,
        mid = palette.cardBottom,
        bottom = palette.softBottom,
        bevel = palette.softBevel, // #D6CBBB Light / #14100D Dark
        highlight = if (palette.isDark) Color(0x26FFFFFF) else Color(0xF5FFFFFF),
        bottomInnerShade = if (palette.isDark) Color(0x40000000) else Color(0x24B09A80),
        border = palette.cardBorder,
        shadow = if (palette.isDark) Color(0x78000000) else Color(0x2A664F39),
        contactShadow = if (palette.isDark) Color(0x48000000) else Color(0x1E523F2D)
    )
}

/**
 * Hardware-accelerated Sculpted 3D Clay Button modifier (`clay-btn-*` 1:1 from `v87` `src/index.css`)
 * with:
 * - Diffused ambient drop shadow
 * - Crisp unblurred `3.5dp` physical bottom bevel lip (`0 3.5px 0 0`)
 * - 160deg 3-stop directional dome gradient + inner bottom contour shade + top specular dome rim
 * - 120Hz `SPRING_SNAPPY` press physics that compresses the `3.5dp` lip to `0dp` while translating Y `+2.8dp`
 */
fun Modifier.clayButton(
    palette: JarvisClayPalette,
    tone: ClayTone = ClayTone.SOFT,
    cornerRadius: Dp = 18.dp,
    lipDp: Dp = 3.5.dp,
    enabled: Boolean = true,
    enforceMinTouchTarget: Boolean = true,
    hapticStyle: HapticStyle = HapticStyle.LIGHT,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val context = LocalContext.current

    // Exact v87 SPRING_SNAPPY 120Hz tactile response
    val pressFraction by animateFloatAsState(
        targetValue = if (isPressed && enabled) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = 520f
        ),
        label = "clayPress120Hz"
    )

    val colors = resolveClayToneColors(palette, tone)
    val shape = RoundedCornerShape(cornerRadius)
    val baseModifier = if (enforceMinTouchTarget) {
        this.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
    } else {
        this
    }

    baseModifier
        .graphicsLayer {
            val scale = 1f - (0.024f * pressFraction)
            scaleX = scale
            scaleY = scale
            // Physical button depression into its own 3.5dp bevel footprint
            translationY = (2.8.dp.toPx()) * pressFraction
            alpha = if (enabled) 1f else 0.56f
        }
        .drawBehind {
            val radiusPx = cornerRadius.toPx()
            val cr = CornerRadius(radiusPx, radiusPx)
            // Physical lip compresses from 3.5dp -> ~0dp on active press
            val bevelHeight = (lipDp.toPx()) * (1f - pressFraction * 0.94f)

            // 1. Diffused ambient drop shadow beneath the sculpted clay button
            drawDiffusedShadow(
                cornerRadiusPx = radiusPx,
                blurRadiusPx = (10.dp.toPx()) * (1f - pressFraction * 0.55f),
                offsetY = bevelHeight + (2.5.dp.toPx()) * (1f - pressFraction * 0.6f),
                shadowColor = colors.shadow,
                insetPx = 1.5.dp.toPx()
            )

            // 2. Crisp unblurred 3D physical bottom lip bevel (`0 3.5px 0 0`)
            drawSharpBottomBevelLip(
                cornerRadius = cr,
                lipHeightPx = bevelHeight,
                bevelColor = colors.bevel,
                rimShadowColor = colors.contactShadow
            )

            // 3. Sculpted 160deg 3-stop clay dome face gradient
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(colors.top, colors.mid, colors.bottom),
                    start = Offset(0f, 0f),
                    end = Offset(size.width * 0.36f, size.height)
                ),
                cornerRadius = cr
            )

            // 4. Inner bottom contour shade (`inset 0 -2px 3px`) curling into the bevel lip
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, colors.bottomInnerShade),
                    startY = size.height * 0.64f,
                    endY = size.height
                ),
                cornerRadius = cr
            )

            // 5. Inner top-left specular dome highlight rim (`inset 0 1.5px 1px`)
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(colors.highlight, Color.Transparent),
                    startY = 0f,
                    endY = (size.height * 0.40f).coerceAtLeast(10.dp.toPx())
                ),
                cornerRadius = cr,
                style = Stroke(width = 1.45.dp.toPx())
            )

            // 6. Crisp outer rim border
            drawRoundRect(
                color = colors.border,
                cornerRadius = cr,
                style = Stroke(width = 0.95.dp.toPx())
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
    lipDp: Dp = 3.5.dp,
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
            lipDp = lipDp,
            enabled = enabled,
            enforceMinTouchTarget = enforceMinTouchTarget,
            hapticStyle = hapticStyle,
            onClick = onClick
        ),
        contentAlignment = contentAlignment,
        content = content
    )
}
