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
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
 * (exact top-left header emblem in Images 7, 16, 28, 32).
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
            .clayIconTile(palette = palette, tone = ClayTone.PRIMARY, cornerRadius = cornerRadius, lipDp = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        JarvisMarkIcon(
            size = (size.value * 0.56f).dp,
            tint = Color(0xFFFFFDF9)
        )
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

    drawDiffusedShadow(
        cornerRadiusPx = radiusPx,
        blurRadiusPx = 10.dp.toPx(),
        offsetY = 3.dp.toPx(),
        shadowColor = palette.cardAmbientShadow.copy(alpha = if (palette.isDark) 0.50f else 0.14f),
        fillColor = bottom
    )
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(top, bottom),
            start = Offset(0f, 0f),
            end = Offset(size.width * 0.45f, size.height)
        ),
        cornerRadius = cr
    )
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(palette.cardHighlightTop, Color.Transparent),
            startY = 0f,
            endY = 10.dp.toPx()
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
 * Uppercase tracked section eyebrow label (`DIRECTORY & COMMUNICATION`, `PREFERENCES`, `VOICE`, etc.)
 * matching Images 20, 24, 25, 31, 35.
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
 * Unified sculpted modal bottom-sheet header matching `MobileBottomSheet.tsx` & screenshots
 * (Images 5, 10, 16, 31, 33): Bricolage title, muted subtitle, optional right action pill,
 * and 42dp rounded-14dp soft clay close button.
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
 * Recessed 3D Clay Text Input (`clay-inset` + `BasicTextField` + emerald caret) replacing
 * every generic Material 3 `OutlinedTextField` across Settings, Contacts, Reminders, Memory, and AutoComm.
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
    minHeight: Dp = 46.dp,
    cornerRadius: Dp = 15.dp,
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
        MaterialTheme.typography.bodyLarge.copy(fontSize = 14.5.sp)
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
            .padding(horizontal = 14.dp, vertical = if (singleLine) 10.dp else 12.dp),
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
 * Sculpted 3D Clay Slider matching Images 15 & 23 (Auto-Answer Delay & Haptics Intensity):
 * Recessed warm track, teal/terracotta active fill, and tactile floating white circular thumb
 * with crisp colored ring.
 */
@Composable
fun ClaySlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    accentTone: ClayTone = ClayTone.TEAL,
    enabled: Boolean = true
) {
    val palette = JarvisTheme.clay
    var trackWidthPx by remember { mutableFloatStateOf(1f) }
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    val fillStart = if (accentTone == ClayTone.PRIMARY) palette.terracottaTop else palette.tealTop
    val fillEnd = if (accentTone == ClayTone.PRIMARY) palette.terracottaMid else palette.tealBottom
    val thumbRing = if (accentTone == ClayTone.PRIMARY) palette.terracottaAccentText else palette.tealAccentText

    fun updateFromX(xPx: Float) {
        if (!enabled) return
        val clamped = (xPx / trackWidthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
        onValueChange(valueRange.start + clamped * span)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
            .onSizeChanged { trackWidthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(enabled, valueRange) {
                detectTapGestures { offset -> updateFromX(offset.x) }
            }
            .pointerInput(enabled, valueRange) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    updateFromX(change.position.x)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(28.dp)) {
            val trackH = 7.dp.toPx()
            val cy = size.height / 2f
            val thumbR = 11.dp.toPx()
            val usableW = (size.width - thumbR * 2f).coerceAtLeast(1f)
            val thumbX = thumbR + usableW * fraction

            // Recessed track
            drawRoundRect(
                color = if (palette.isDark) Color(0xFF332B25) else Color(0xFFE0D7C9),
                topLeft = Offset(thumbR * 0.4f, cy - trackH / 2f),
                size = Size(size.width - thumbR * 0.8f, trackH),
                cornerRadius = CornerRadius(trackH / 2f, trackH / 2f)
            )
            // Active sculpted fill
            drawRoundRect(
                brush = Brush.horizontalGradient(listOf(fillStart, fillEnd)),
                topLeft = Offset(thumbR * 0.4f, cy - trackH / 2f),
                size = Size((thumbX - thumbR * 0.4f).coerceAtLeast(trackH), trackH),
                cornerRadius = CornerRadius(trackH / 2f, trackH / 2f)
            )
            // Soft thumb drop shadow
            drawCircle(
                color = Color(0x36000000),
                radius = thumbR,
                center = Offset(thumbX, cy + 1.8.dp.toPx())
            )
            // Sculpted white thumb with colored ring
            drawCircle(
                color = Color(0xFFFFFDF9),
                radius = thumbR,
                center = Offset(thumbX, cy)
            )
            drawCircle(
                color = thumbRing,
                radius = thumbR - 1.4.dp.toPx(),
                center = Offset(thumbX, cy),
                style = Stroke(width = 2.4.dp.toPx())
            )
        }
    }
}

/**
 * Recessed 3D Clay Segmented Bar (`Upcoming / Missed / Completed / All`, `Reminder / Alarm / Timer`,
 * `Memories / Navigation`, `Ask Before Replying / Full Auto-Reply`) where the active segment lifts
 * into a sculpted warm-white pill matching Images 1–8, 17, 20, 37.
 */
@Composable
fun <T> ClaySegmentedBar(
    items: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
    activeLabelColor: Color = JarvisTheme.clay.tealAccentText,
    labelProvider: (T) -> String,
    leadingIcon: (@Composable (T, Boolean) -> Unit)? = null
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clayInset(palette = palette, cornerRadius = cornerRadius)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEach { item ->
            val isActive = item == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .then(
                        if (isActive) {
                            Modifier.claySurface(
                                palette = palette,
                                cornerRadius = (cornerRadius.value - 4f).coerceAtLeast(10f).dp,
                                elevationDp = 2.dp
                            )
                        } else {
                            Modifier
                        }
                    )
                    .clip(RoundedCornerShape((cornerRadius.value - 4f).coerceAtLeast(10f).dp))
                    .clickable {
                        JarvisHaptics.perform(context, HapticStyle.LIGHT)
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
 * True Sculpted 3D Clay Toggle Switch (`clay-switch-on` / `clay-switch-off` + `clay-switch-thumb`
 * from screenshots & `src/index.css`) with 120Hz spring thumb travel and full accessibility semantics.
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
            .width(50.dp)
            .height(29.dp)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
                alpha = if (enabled) 1f else 0.5f
            }
            .drawBehind {
                val cr = CornerRadius(size.height / 2f, size.height / 2f)
                if (checked) {
                    drawDiffusedShadow(
                        cornerRadiusPx = size.height / 2f,
                        blurRadiusPx = 6.dp.toPx(),
                        offsetY = 2.dp.toPx(),
                        shadowColor = palette.tealBevel.copy(alpha = 0.35f),
                        fillColor = palette.tealBevel
                    )
                    drawRoundRect(
                        color = palette.tealBevel,
                        topLeft = Offset(0f, 1.8.dp.toPx()),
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
                    val travelPx = (50.dp - 29.dp).toPx()
                    translationX = travelPx * thumbProgress
                }
                .size(23.dp)
                .drawBehind {
                    drawCircle(
                        color = Color(0x3D000000),
                        radius = size.minDimension / 2f,
                        center = Offset(size.width / 2f, size.height / 2f + 1.4.dp.toPx())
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
