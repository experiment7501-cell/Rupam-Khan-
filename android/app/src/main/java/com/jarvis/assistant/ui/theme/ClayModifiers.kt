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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
    elevationDp: Dp = 3.dp,
    lipDp: Dp = 1.0.dp
): Modifier = this.drawBehind {
    val radiusPx = cornerRadius.toPx()
    val cr = CornerRadius(radiusPx, radiusPx)
    val elevPx = elevationDp.toPx()
    val lipPx = lipDp.toPx()

    // 1. Calm diffused warm ambient drop shadow
    drawDiffusedShadow(
        cornerRadiusPx = radiusPx,
        blurRadiusPx = (elevPx * 2.2f).coerceAtLeast(5.5.dp.toPx()),
        offsetY = lipPx + elevPx * 0.65f,
        shadowColor = palette.cardAmbientShadow,
        insetPx = 1.5.dp.toPx()
    )

    // 2. Slim 1dp liquid-glass bottom edge glint (replacing thick heavy clay ledge)
    val cardLipColor = if (palette.isDark) Color(0xFF120E0C) else Color(0xFFE5DDD0)
    drawSharpBottomBevelLip(
        cornerRadius = cr,
        lipHeightPx = lipPx,
        bevelColor = cardLipColor,
        rimShadowColor = if (palette.isDark) Color(0x28000000) else Color(0x0B523F2D)
    )

    // 3. Bright luminous liquid-glass gradient fill across 145deg diagonal
    val cardMid = if (palette.isDark) Color(0xEB251F1B) else Color(0xF7FCF9F3)
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(palette.cardTop, cardMid, palette.cardBottom),
            start = Offset(0f, 0f),
            end = Offset(size.width * 0.72f, size.height)
        ),
        cornerRadius = cr
    )

    // 4. Subtle bottom liquid contour glaze
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(
                Color.Transparent,
                if (palette.isDark) Color(0x20000000) else Color(0x0BB29C82)
            ),
            startY = size.height * 0.74f,
            endY = size.height
        ),
        cornerRadius = cr
    )

    // 5. Crisp frosted top-edge specular rim catchlight
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(palette.cardHighlightTop, Color.Transparent),
            startY = 0f,
            endY = (size.height * 0.28f).coerceAtLeast(10.dp.toPx())
        ),
        cornerRadius = cr,
        style = Stroke(width = 1.15.dp.toPx())
    )

    // 6. Crisp frosted 1dp outer rim border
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
    lipDp: Dp = 1.5.dp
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
    tone: ClayTone,
    enabled: Boolean = true
): ClayToneColors {
    if (!enabled) {
        return if (palette.isDark) {
            ClayToneColors(
                top = Color(0xFF3A3531),
                mid = Color(0xFF322D29),
                bottom = Color(0xFF2A2622),
                bevel = Color(0xFF1A1714),
                highlight = Color(0x18FFFFFF),
                bottomInnerShade = Color(0x28000000),
                border = Color(0x38FFFFFF),
                shadow = Color(0x2E000000),
                contactShadow = Color(0x1F000000)
            )
        } else {
            ClayToneColors(
                top = Color(0xFFE4DFD7),
                mid = Color(0xFFD9D3C9),
                bottom = Color(0xFFCDC6BA),
                bevel = Color(0xFFB5ADA0),
                highlight = Color(0x55FFFFFF),
                bottomInnerShade = Color(0x16000000),
                border = Color(0x388A8175),
                shadow = Color(0x18523F2D),
                contactShadow = Color(0x14523F2D)
            )
        }
    }
    return when (tone) {
        ClayTone.PRIMARY -> ClayToneColors(
            top = palette.terracottaTop,
            mid = palette.terracottaMid,
            bottom = palette.terracottaBottom,
            bevel = palette.terracottaBevel,
            highlight = Color(0x3EFFEFE5),
            bottomInnerShade = Color(0x22000000),
            border = Color(0x329A2B19),
            shadow = if (palette.isDark) Color(0x47000000) else Color(0x2EC94B30),
            contactShadow = Color(0x1E731D0F)
        )
        ClayTone.TEAL -> ClayToneColors(
            top = palette.tealTop,
            mid = palette.tealMid,
            bottom = palette.tealBottom,
            bevel = palette.tealBevel,
            highlight = Color(0x38E6FCF9),
            bottomInnerShade = Color(0x22000000),
            border = Color(0x32173F42),
            shadow = if (palette.isDark) Color(0x47000000) else Color(0x2C1F5A5C),
            contactShadow = Color(0x1E0F2C2E)
        )
        ClayTone.ESPRESSO -> ClayToneColors(
            top = palette.espressoTop,
            mid = palette.espressoMid,
            bottom = palette.espressoBottom,
            bevel = palette.espressoBevel,
            highlight = Color(0x29FFF8EC),
            bottomInnerShade = Color(0x2E000000),
            border = Color(0x360B0806),
            shadow = Color(0x3D120E0B),
            contactShadow = Color(0x24000000)
        )
        ClayTone.DANGER -> ClayToneColors(
            top = palette.dangerTop,
            mid = palette.dangerMid,
            bottom = palette.dangerBottom,
            bevel = palette.dangerBevel,
            highlight = Color(0x38FFE2E2),
            bottomInnerShade = Color(0x22000000),
            border = Color(0x32821B1B),
            shadow = Color(0x33A52525),
            contactShadow = Color(0x1E5C1111)
        )
        ClayTone.SOFT -> ClayToneColors(
            top = palette.softTop,
            mid = if (palette.isDark) Color(0xFF28221D) else Color(0xFFF3ECE0),
            bottom = palette.softBottom,
            bevel = palette.softBevel,
            highlight = if (palette.isDark) Color(0x1FFFF0E0) else Color(0x61FFFFFF),
            bottomInnerShade = if (palette.isDark) Color(0x2B000000) else Color(0x17B09A80),
            border = palette.cardBorder,
            shadow = if (palette.isDark) Color(0x4D000000) else Color(0x1C664F39),
            contactShadow = if (palette.isDark) Color(0x30000000) else Color(0x14523F2D)
        )
    }
}

/**
 * Tactile mechanical keycap press modifier for flat/frosted clickable rows, chips, and tabs.
 * Triggers immediate PRESS_DOWN micro-haptic on touch, depresses slightly downward into the surface
 * with a gentle matte press tint, and triggers the release haptic on click.
 */
fun Modifier.clayTactileClickable(
    enabled: Boolean = true,
    role: Role? = Role.Button,
    hapticStyle: HapticStyle = HapticStyle.LIGHT,
    pressTravelDp: Dp = 1.6.dp,
    pressScaleDown: Float = 0.980f,
    cornerRadius: Dp = 14.dp,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    var wasPressed by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val palette = JarvisTheme.clay

    LaunchedEffect(isPressed, enabled) {
        if (enabled && isPressed && !wasPressed) {
            JarvisHaptics.perform(context, HapticStyle.PRESS_DOWN)
        }
        wasPressed = isPressed
    }

    val pressFraction by animateFloatAsState(
        targetValue = if (isPressed && enabled) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.66f,
            stiffness = 780f
        ),
        label = "clayRowTactilePress"
    )

    this
        .graphicsLayer {
            val scale = 1f - ((1f - pressScaleDown) * pressFraction)
            scaleX = scale
            scaleY = scale
            translationY = pressTravelDp.toPx() * pressFraction
        }
        .drawBehind {
            if (pressFraction > 0.01f) {
                val rPx = cornerRadius.toPx()
                drawRoundRect(
                    color = if (palette.isDark) {
                        Color.Black.copy(alpha = 0.14f * pressFraction)
                    } else {
                        Color(0xFF423426).copy(alpha = 0.06f * pressFraction)
                    },
                    cornerRadius = CornerRadius(rPx, rPx)
                )
            }
        }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = role
        ) {
            JarvisHaptics.perform(context, hapticStyle)
            onClick()
        }
}

/**
 * Hardware-accelerated Soft Matte Clay Keycap Button modifier:
 * - Calm diffused ambient shadow + crisp physical bottom bevel lip
 * - Subtle matte clay tonal gradient with restrained top rim (no harsh white glare)
 * - Unmistakable mechanical keycap depression (`3.2dp–3.6dp` travel compressing bevel lip cleanly,
 *   pressed-face darkening, and dual-phase slider-scaled haptic feedback on press + release)
 */
fun Modifier.clayButton(
    palette: JarvisClayPalette,
    tone: ClayTone = ClayTone.SOFT,
    cornerRadius: Dp = 18.dp,
    lipDp: Dp = 1.6.dp,
    enabled: Boolean = true,
    enforceMinTouchTarget: Boolean = true,
    hapticStyle: HapticStyle = HapticStyle.LIGHT,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    var wasPressed by remember { mutableStateOf(false) }
    val context = LocalContext.current

    LaunchedEffect(isPressed, enabled) {
        if (enabled && isPressed && !wasPressed) {
            JarvisHaptics.perform(context, HapticStyle.PRESS_DOWN)
        }
        wasPressed = isPressed
    }

    val pressFraction by animateFloatAsState(
        targetValue = if (isPressed && enabled) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.65f,
            stiffness = 780f
        ),
        label = "clayPress120Hz"
    )

    val colors = resolveClayToneColors(palette, tone, enabled = enabled)
    val shape = RoundedCornerShape(cornerRadius)
    val baseModifier = if (enforceMinTouchTarget) {
        this.defaultMinSize(minWidth = 42.dp, minHeight = 40.dp)
    } else {
        this
    }

    baseModifier
        .graphicsLayer {
            val scale = 1f - (0.025f * pressFraction)
            scaleX = scale
            scaleY = scale
            // Smooth liquid-pill depression travel
            val travelPx = (lipDp.toPx() * 0.94f).coerceAtLeast(1.5.dp.toPx())
            translationY = travelPx * pressFraction
            alpha = if (enabled) 1f else 0.58f
        }
        .drawBehind {
            val radiusPx = cornerRadius.toPx()
            val cr = CornerRadius(radiusPx, radiusPx)
            // Physical bevel lip compresses smoothly from full height -> near-flush on active press
            val bevelHeight = (lipDp.toPx()) * (1f - pressFraction * 0.88f)

            // 1. Calm diffused ambient shadow beneath the matte clay keycap
            drawDiffusedShadow(
                cornerRadiusPx = radiusPx,
                blurRadiusPx = (8.dp.toPx()) * (1f - pressFraction * 0.65f),
                offsetY = bevelHeight + (1.8.dp.toPx()) * (1f - pressFraction * 0.72f),
                shadowColor = colors.shadow,
                insetPx = 1.5.dp.toPx()
            )

            // 2. Crisp unblurred physical bottom bevel lip
            drawSharpBottomBevelLip(
                cornerRadius = cr,
                lipHeightPx = bevelHeight,
                bevelColor = colors.bevel,
                rimShadowColor = colors.contactShadow
            )

            // 3. Soft matte 3-stop clay dome face gradient
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(colors.top, colors.mid, colors.bottom),
                    start = Offset(0f, 0f),
                    end = Offset(size.width * 0.45f, size.height)
                ),
                cornerRadius = cr
            )

            // 4. Subtle pressed-face shade wash when physically depressed
            if (pressFraction > 0.01f) {
                drawRoundRect(
                    color = if (palette.isDark) {
                        Color.Black.copy(alpha = 0.16f * pressFraction)
                    } else {
                        Color(0xFF2E2216).copy(alpha = 0.075f * pressFraction)
                    },
                    cornerRadius = cr
                )
            }

            // 5. Gentle bottom contour shade curling into the bevel lip
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, colors.bottomInnerShade),
                    startY = size.height * 0.66f,
                    endY = size.height
                ),
                cornerRadius = cr
            )

            // 6. Restrained matte top rim catchlight (softens naturally when pressed down)
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        colors.highlight.copy(alpha = colors.highlight.alpha * (1f - 0.50f * pressFraction)),
                        Color.Transparent
                    ),
                    startY = 0f,
                    endY = (size.height * 0.30f).coerceAtLeast(8.dp.toPx())
                ),
                cornerRadius = cr,
                style = Stroke(width = 1.15.dp.toPx())
            )

            // 7. Crisp outer rim border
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
    lipDp: Dp = 1.6.dp,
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
