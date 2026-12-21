package com.jarvis.assistant.ui.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Exact 1:1 JARVIS Geometric Mark (`JarvisMark.tsx` & screenshots):
 * Outer ring (r=8.5/24), solid center core (r=2.65/24), and ONLY the 2 vertical ticks (top & bottom).
 */
@Composable
fun JarvisMarkIcon(
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
    tint: Color = JarvisTheme.clay.terracottaAccentText
) {
    Canvas(modifier = modifier.size(size)) {
        val unit = this.size.minDimension / 24f
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f

        drawCircle(
            color = tint,
            radius = 8.5f * unit,
            center = Offset(cx, cy),
            style = Stroke(width = 1.9f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawCircle(
            color = tint,
            radius = 2.65f * unit,
            center = Offset(cx, cy)
        )
        // Top & bottom vertical ticks ONLY (exact match to JarvisMark.tsx & header screenshots)
        drawLine(
            color = tint,
            start = Offset(cx, 1.8f * unit),
            end = Offset(cx, 5.1f * unit),
            strokeWidth = 1.9f * unit,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(cx, 18.9f * unit),
            end = Offset(cx, 22.2f * unit),
            strokeWidth = 1.9f * unit,
            cap = StrokeCap.Round
        )
    }
}

/**
 * 32dp rounded-12dp Terracotta 3D Clay Brand Badge housing the white 2-tick JarvisMark
 * with a crisp 3.0dp physical bottom bevel lip (`#9A2B19`).
 */
@Composable
fun JarvisBrandBadge(
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
    cornerRadius: Dp = 12.dp
) {
    val palette = JarvisTheme.clay
    Box(
        modifier = modifier
            .size(size)
            .clayIconTile(palette = palette, tone = ClayTone.PRIMARY, cornerRadius = cornerRadius, lipDp = 1.8.dp),
        contentAlignment = Alignment.Center
    ) {
        JarvisMarkIcon(
            size = (size.value * 0.56f).dp,
            tint = Color(0xFFFFFDF9)
        )
    }
}

/**
 * Slim Liquid-Glass Soft Surface modifier (`clay-surface-soft` from `v87` `src/index.css`) with a subtle
 * 0.9dp bottom ceramic glint and luminous 160deg frosted satin gradient.
 */
fun Modifier.claySoftSurface(
    palette: JarvisClayPalette,
    cornerRadius: Dp = 20.dp
): Modifier = this.drawBehind {
    val radiusPx = cornerRadius.toPx()
    val cr = CornerRadius(radiusPx, radiusPx)
    val top = if (palette.isDark) Color(0xEB2D2620) else Color(0xFAFFFFFF)
    val mid = if (palette.isDark) Color(0xE627201B) else Color(0xF5FBF8F2)
    val bottom = if (palette.isDark) Color(0xE0201A16) else Color(0xF0F4EFE6)
    val lipColor = if (palette.isDark) Color(0xFF130F0C) else Color(0xFFE4DDD0)

    drawDiffusedShadow(
        cornerRadiusPx = radiusPx,
        blurRadiusPx = 5.5.dp.toPx(),
        offsetY = 2.dp.toPx(),
        shadowColor = palette.cardAmbientShadow.copy(alpha = if (palette.isDark) 0.34f else 0.09f),
        insetPx = 1.5.dp.toPx()
    )
    drawSharpBottomBevelLip(
        cornerRadius = cr,
        lipHeightPx = 0.9.dp.toPx(),
        bevelColor = lipColor
    )
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(top, mid, bottom),
            start = Offset(0f, 0f),
            end = Offset(size.width * 0.7f, size.height)
        ),
        cornerRadius = cr
    )
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(palette.cardHighlightTop, Color.Transparent),
            startY = 0f,
            endY = 9.dp.toPx()
        ),
        cornerRadius = cr,
        style = Stroke(width = 1.1.dp.toPx())
    )
    drawRoundRect(
        color = palette.cardBorder,
        cornerRadius = cr,
        style = Stroke(width = 1.dp.toPx())
    )
}

/**
 * Uppercase tracked section eyebrow label (`DIRECTORY & COMMUNICATION`, `PREFERENCES`, `VOICE`, etc.).
 */
@Composable
fun ClaySectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null
) {
    val palette = JarvisTheme.clay
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text.uppercase(),
            modifier = Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.15.sp,
                fontSize = 11.sp
            ),
            color = palette.inkMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        trailing?.invoke()
    }
}

/**
 * Unified sculpted modal bottom-sheet header matching `MobileBottomSheet.tsx`.
 */
@Composable
fun ClaySheetHeader(
    title: String,
    subtitle: String? = null,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    closeContentDescription: String = "Close",
    trailingAction: (@Composable RowScope.() -> Unit)? = null
) {
    val palette = JarvisTheme.clay
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = palette.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            trailingAction?.invoke(this)
            ClayButtonContainer(
                modifier = Modifier.size(42.dp),
                tone = ClayTone.SOFT,
                cornerRadius = 14.dp,
                enforceMinTouchTarget = false,
                onClick = onDismiss
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = closeContentDescription,
                    tint = palette.ink,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/**
 * Recessed 3D Clay Text Input (`clay-inset` + `BasicTextField` + emerald caret).
 */
@Composable
fun ClayTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    inputTestTag: String = "",
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else 4,
    minHeight: Dp = 42.dp,
    cornerRadius: Dp = 18.dp,
    monospace: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val palette = JarvisTheme.clay
    var isFocused by remember { mutableStateOf(false) }

    val textStyle = (if (monospace) {
        MaterialTheme.typography.bodyMedium.copy(
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 13.5.sp
        )
    } else {
        MaterialTheme.typography.bodyLarge.copy(fontSize = 14.sp)
    }).copy(color = palette.ink)

    val textFieldModifier = if (inputTestTag.isNotBlank()) {
        Modifier
            .fillMaxWidth()
            .onFocusChanged { isFocused = it.isFocused }
            .testTag(inputTestTag)
    } else {
        Modifier
            .fillMaxWidth()
            .onFocusChanged { isFocused = it.isFocused }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = minHeight)
            .clayInset(palette = palette, cornerRadius = cornerRadius, focused = isFocused)
            .padding(horizontal = 14.dp, vertical = if (singleLine) 8.dp else 10.dp),
        verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (leading != null) {
            leading()
        }
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = textStyle,
                    color = palette.inkMuted.copy(alpha = 0.72f),
                    maxLines = if (singleLine) 1 else maxLines,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = textStyle,
                singleLine = singleLine,
                maxLines = maxLines,
                cursorBrush = SolidColor(palette.emeraldCaret),
                visualTransformation = visualTransformation,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                modifier = textFieldModifier
            )
        }
        if (trailing != null) {
            trailing()
        }
    }
}

/**
 * Sculpted 3D Clay Slider (`clay-slider` in `v87`):
 * Recessed warm cavity track, sculpted teal/terracotta 3D active fill with top specular highlight,
 * and a 3D porcelain circular thumb with physical bottom bevel lip & colored ring.
 */
@Composable
fun ClaySlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    accentTone: ClayTone = ClayTone.TEAL,
    enabled: Boolean = true,
    emitDetentHaptics: Boolean = true
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    var trackWidthPx by remember { mutableFloatStateOf(1f) }
    var lastDetentBucket by remember { mutableIntStateOf(-1) }
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    val fillStart = if (accentTone == ClayTone.PRIMARY) palette.terracottaTop else palette.tealTop
    val fillEnd = if (accentTone == ClayTone.PRIMARY) palette.terracottaBottom else palette.tealBottom
    val thumbRing = if (accentTone == ClayTone.PRIMARY) palette.terracottaAccentText else palette.tealAccentText
    val thumbBevel = if (palette.isDark) Color(0xFF14100D) else Color(0xFFCFC3B1)

    fun updateFromX(xPx: Float, forceTick: Boolean = false) {
        if (!enabled) return
        val clamped = (xPx / trackWidthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val bucket = (clamped * 20f).roundToInt()
        val nextVal = valueRange.start + clamped * span
        onValueChange(nextVal)
        if (emitDetentHaptics && (forceTick || bucket != lastDetentBucket)) {
            lastDetentBucket = bucket
            JarvisHaptics.performSliderDetent(context)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(38.dp)
            .onSizeChanged { trackWidthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(enabled, valueRange, emitDetentHaptics) {
                detectTapGestures { offset -> updateFromX(offset.x, forceTick = true) }
            }
            .pointerInput(enabled, valueRange, emitDetentHaptics) {
                detectHorizontalDragGestures(
                    onDragStart = { offset -> updateFromX(offset.x, forceTick = true) }
                ) { change, _ ->
                    change.consume()
                    updateFromX(change.position.x, forceTick = false)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(30.dp)) {
            val trackH = 8.dp.toPx()
            val cy = size.height / 2f
            val thumbR = 11.5.dp.toPx()
            val usableW = (size.width - thumbR * 2f).coerceAtLeast(1f)
            val thumbX = thumbR + usableW * fraction
            val trackLeft = thumbR * 0.4f
            val trackW = size.width - thumbR * 0.8f

            // 1. Carved recessed track cavity
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = if (palette.isDark) {
                        listOf(Color(0xFF130F0C), Color(0xFF28211C))
                    } else {
                        listOf(Color(0xFFD5CAB9), Color(0xFFEAE2D6))
                    },
                    startY = cy - trackH / 2f,
                    endY = cy + trackH / 2f
                ),
                topLeft = Offset(trackLeft, cy - trackH / 2f),
                size = Size(trackW, trackH),
                cornerRadius = CornerRadius(trackH / 2f, trackH / 2f)
            )
            // 2. Active matte clay fill bar
            val activeW = (thumbX - trackLeft).coerceAtLeast(trackH)
            drawRoundRect(
                brush = Brush.verticalGradient(listOf(fillStart, fillEnd)),
                topLeft = Offset(trackLeft, cy - trackH / 2f),
                size = Size(activeW, trackH),
                cornerRadius = CornerRadius(trackH / 2f, trackH / 2f)
            )
            // 3. Calm thumb contact shadow + matte 2.0dp thumb bottom bevel lip
            drawCircle(
                color = Color(0x28000000),
                radius = thumbR,
                center = Offset(thumbX, cy + 2.6.dp.toPx())
            )
            drawCircle(
                color = thumbBevel,
                radius = thumbR,
                center = Offset(thumbX, cy + 1.8.dp.toPx())
            )
            // 4. Soft matte porcelain thumb dome + colored inner ring
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xFFFAF6F0), Color(0xFFEDE4D6)),
                    start = Offset(thumbX - thumbR, cy - thumbR),
                    end = Offset(thumbX + thumbR, cy + thumbR)
                ),
                radius = thumbR,
                center = Offset(thumbX, cy)
            )
            drawCircle(
                color = thumbRing,
                radius = thumbR - 1.5.dp.toPx(),
                center = Offset(thumbX, cy),
                style = Stroke(width = 2.4.dp.toPx())
            )
        }
    }
}

/**
 * Recessed 3D Clay Segmented Bar with tactile mechanical keycap depression on every segment pill.
 */
@Composable
fun <T> ClaySegmentedBar(
    items: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    activeLabelColor: Color = JarvisTheme.clay.tealAccentText,
    labelProvider: (T) -> String,
    leadingIcon: (@Composable (T, Boolean) -> Unit)? = null
) {
    val palette = JarvisTheme.clay
    val pillRadius = (cornerRadius.value - 3f).coerceAtLeast(12f).dp

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clayInset(palette = palette, cornerRadius = cornerRadius)
            .padding(3.5.dp),
        horizontalArrangement = Arrangement.spacedBy(3.5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEach { item ->
            val isActive = item == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .then(
                        if (isActive) {
                            Modifier.clayIconTile(
                                palette = palette,
                                tone = ClayTone.SOFT,
                                cornerRadius = pillRadius,
                                lipDp = 1.4.dp
                            )
                        } else {
                            Modifier
                        }
                    )
                    .clip(RoundedCornerShape(pillRadius))
                    .clayTactileClickable(
                        role = Role.Tab,
                        hapticStyle = HapticStyle.LIGHT,
                        pressTravelDp = if (isActive) 1.5.dp else 1.2.dp,
                        pressScaleDown = 0.975f,
                        cornerRadius = pillRadius
                    ) {
                        onSelect(item)
                    },
                contentAlignment = Alignment.Center
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 4.dp)
                ) {
                    leadingIcon?.invoke(item, isActive)
                    Text(
                        text = labelProvider(item),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 12.5.sp,
                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = if (isActive) activeLabelColor else palette.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Soft Matte Clay Mechanical Toggle Switch with press-down sink, unified slider-scaled haptics,
 * 3D matte seafoam-to-pine teal ON track with dark-teal bottom bevel lip, carved warm-stone
 * 3D matte OFF track with bottom bevel lip, and 3D warm-porcelain sphere thumb.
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
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "claySwitchThumb120Hz"
    )
    val pressFraction by animateFloatAsState(
        targetValue = if (isPressed && enabled) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = 780f
        ),
        label = "claySwitchPress120Hz"
    )
    // Peak elastic stretch mid-travel (sin-like hump: 0 at rest, 1 at midpoint 0.5)
    val travelStretch = (1f - kotlin.math.abs(thumbProgress * 2f - 1f)).coerceIn(0f, 1f)

    val taggedModifier = if (testTag.isNotBlank()) modifier.testTag(testTag) else modifier

    Box(
        modifier = taggedModifier
            .width(50.dp)
            .height(28.dp)
            .graphicsLayer {
                val scale = 1f - (0.04f * pressFraction)
                scaleX = scale
                scaleY = scale
                translationY = (1.4.dp.toPx()) * pressFraction
                alpha = if (enabled) 1f else 0.5f
            }
            .drawBehind {
                val cr = CornerRadius(size.height / 2f, size.height / 2f)
                if (checked) {
                    val activeLipPx = (2.4.dp.toPx()) * (1f - pressFraction * 0.82f)
                    drawDiffusedShadow(
                        cornerRadiusPx = size.height / 2f,
                        blurRadiusPx = (6.dp.toPx()) * (1f - pressFraction * 0.55f),
                        offsetY = activeLipPx + (1.4.dp.toPx()) * (1f - pressFraction * 0.6f),
                        shadowColor = Color(0xFF113739).copy(alpha = 0.28f),
                        insetPx = 1.dp.toPx()
                    )
                    drawSharpBottomBevelLip(
                        cornerRadius = cr,
                        lipHeightPx = activeLipPx,
                        bevelColor = Color(0xFF113739),
                        rimShadowColor = Color(0x26092022)
                    )
                    drawRoundRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color(0xFF3B8A8A),
                                Color(0xFF2A6E70),
                                Color(0xFF1E5658)
                            ),
                            start = Offset(0f, 0f),
                            end = Offset(size.width * 0.52f, size.height)
                        ),
                        cornerRadius = cr
                    )
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color(0x1E0D2B2D)),
                            startY = size.height * 0.55f,
                            endY = size.height
                        ),
                        cornerRadius = cr
                    )
                    if (pressFraction > 0.01f) {
                        drawRoundRect(
                            color = Color.Black.copy(alpha = 0.10f * pressFraction),
                            cornerRadius = cr
                        )
                    }
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color(0x42E6FCF9), Color.Transparent),
                            startY = 0f,
                            endY = size.height * 0.38f
                        ),
                        cornerRadius = cr,
                        style = Stroke(width = 1.1.dp.toPx())
                    )
                } else {
                    val offLipPx = (1.3.dp.toPx()) * (1f - pressFraction * 0.80f)
                    val outerCatchlight = if (palette.isDark) Color(0x18FFFFFF) else Color(0xD8FFFFFF)
                    drawRoundRect(
                        color = outerCatchlight,
                        topLeft = Offset(0f, offLipPx + 0.8.dp.toPx()),
                        size = Size(size.width, size.height),
                        cornerRadius = cr,
                        style = Stroke(width = 1.1.dp.toPx())
                    )
                    drawSharpBottomBevelLip(
                        cornerRadius = cr,
                        lipHeightPx = offLipPx,
                        bevelColor = if (palette.isDark) Color(0xFF14100D) else Color(0xFFC4B8A8),
                        rimShadowColor = if (palette.isDark) Color(0x40000000) else Color(0x1E3D2E1E)
                    )
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = if (palette.isDark) {
                                listOf(Color(0xFF1E1915), Color(0xFF27211C))
                            } else {
                                listOf(Color(0xFFDDD4C6), Color(0xFFE9E1D5))
                            }
                        ),
                        cornerRadius = cr
                    )
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                if (palette.isDark) Color(0x78000000) else Color(0x26523F2D),
                                Color.Transparent
                            ),
                            startY = 0f,
                            endY = size.height * 0.50f
                        ),
                        cornerRadius = cr
                    )
                    drawRoundRect(
                        color = if (palette.isDark) Color(0xFF3B322B) else Color(0xFFC8BDB0),
                        cornerRadius = cr,
                        style = Stroke(width = 1.1.dp.toPx())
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
                JarvisHaptics.perform(context, HapticStyle.MEDIUM)
                onCheckedChange(!checked)
            }
            .padding(horizontal = 3.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .graphicsLayer {
                    val travelPx = (50.dp - 28.dp).toPx()
                    translationX = travelPx * thumbProgress
                    val squashEnergy = maxOf(travelStretch, pressFraction * 0.7f)
                    scaleX = 1f + (0.20f * squashEnergy)
                    scaleY = 1f - (0.12f * squashEnergy)
                }
                .size(22.dp)
                .drawBehind {
                    val r = size.minDimension / 2f
                    val center = Offset(size.width / 2f, size.height / 2f)
                    drawCircle(
                        color = Color(0x2E000000),
                        radius = r,
                        center = Offset(center.x, center.y + 1.9.dp.toPx())
                    )
                    drawCircle(
                        color = if (palette.isDark) Color(0xFFB5A896) else Color(0xFFC6B9A8),
                        radius = r,
                        center = Offset(center.x, center.y + 1.4.dp.toPx())
                    )
                    drawCircle(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color(0xFFFDFBF7),
                                Color(0xFFF2EAE0),
                                Color(0xFFE5DCD0)
                            ),
                            start = Offset(0f, 0f),
                            end = Offset(size.width, size.height)
                        ),
                        radius = r,
                        center = center
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color(0x66FFFFFF), Color.Transparent),
                            center = Offset(center.x - r * 0.28f, center.y - r * 0.28f),
                            radius = r * 0.62f
                        ),
                        radius = r,
                        center = center
                    )
                    drawCircle(
                        color = Color(0xB8FFFDF9),
                        radius = r - 0.4.dp.toPx(),
                        center = center,
                        style = Stroke(width = 0.8.dp.toPx())
                    )
                }
        )
    }
}
