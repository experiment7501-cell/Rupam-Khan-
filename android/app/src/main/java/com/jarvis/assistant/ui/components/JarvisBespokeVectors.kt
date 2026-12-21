package com.jarvis.assistant.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.hypot

/**
 * Pure testable logic for the 1.3s scroll-safe Hold-to-Reset gesture.
 */
object HoldToResetLogic {
    const val HOLD_DURATION_MS = 1300L
    const val TICK_INTERVAL_MS = 16L

    fun progressForElapsedMs(elapsedMs: Long, durationMs: Long = HOLD_DURATION_MS): Float {
        if (durationMs <= 0L) return 1f
        return (elapsedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }

    fun isCompleted(elapsedMs: Long, durationMs: Long = HOLD_DURATION_MS): Boolean {
        return elapsedMs >= durationMs
    }

    fun exceededTouchSlop(startX: Float, startY: Float, currentX: Float, currentY: Float, touchSlop: Float): Boolean {
        return hypot(currentX - startX, currentY - startY) > touchSlop
    }
}

/**
 * Bespoke crisp white Compose [ImageVector] combining a square QR scanner frame
 * (4 corner brackets + inner QR matrix blocks) seamlessly topped by a curved padlock U-shackle arch.
 */
val QrPadlockScannerVector: ImageVector by lazy {
    ImageVector.Builder(
        name = "QrPadlockScanner",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        // Curved padlock U-shaped shackle arch sitting seamlessly above the QR frame
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(8.2f, 8.2f)
            lineTo(8.2f, 6.0f)
            curveTo(8.2f, 3.6f, 9.9f, 2.0f, 12.0f, 2.0f)
            curveTo(14.1f, 2.0f, 15.8f, 3.6f, 15.8f, 6.0f)
            lineTo(15.8f, 8.2f)
        }
        // Top-left QR corner bracket
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(4.0f, 12.0f)
            lineTo(4.0f, 9.4f)
            curveTo(4.0f, 8.7f, 4.6f, 8.2f, 5.2f, 8.2f)
            lineTo(8.0f, 8.2f)
        }
        // Top-right QR corner bracket
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(16.0f, 8.2f)
            lineTo(18.8f, 8.2f)
            curveTo(19.4f, 8.2f, 20.0f, 8.7f, 20.0f, 9.4f)
            lineTo(20.0f, 12.0f)
        }
        // Bottom-left QR corner bracket
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(4.0f, 17.6f)
            lineTo(4.0f, 20.2f)
            curveTo(4.0f, 20.9f, 4.6f, 21.5f, 5.2f, 21.5f)
            lineTo(8.0f, 21.5f)
        }
        // Bottom-right QR corner bracket
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(16.0f, 21.5f)
            lineTo(18.8f, 21.5f)
            curveTo(19.4f, 21.5f, 20.0f, 20.9f, 20.0f, 20.2f)
            lineTo(20.0f, 17.6f)
        }
        // Inner QR matrix blocks (top-left, top-right, bottom-left, bottom-right dot)
        path(fill = SolidColor(Color.White)) {
            moveTo(7.4f, 11.4f); lineTo(10.6f, 11.4f); lineTo(10.6f, 14.6f); lineTo(7.4f, 14.6f); close()
            moveTo(13.4f, 11.4f); lineTo(16.6f, 11.4f); lineTo(16.6f, 14.6f); lineTo(13.4f, 14.6f); close()
            moveTo(7.4f, 16.0f); lineTo(10.6f, 16.0f); lineTo(10.6f, 18.8f); lineTo(7.4f, 18.8f); close()
            moveTo(13.4f, 16.0f); lineTo(14.9f, 16.0f); lineTo(14.9f, 17.4f); lineTo(13.4f, 17.4f); close()
            moveTo(15.2f, 17.4f); lineTo(16.6f, 17.4f); lineTo(16.6f, 18.8f); lineTo(15.2f, 18.8f); close()
        }
    }.build()
}

/**
 * Single canonical layered `#185A56` dark-teal clay crest with warm gold-copper inner ring
 * and exact geometric white `J` + neural spark arc & dot monogram.
 * Shared 1:1 across Settings ABOUT, Top Header Bar, and First-Install Welcome Note.
 */
@Composable
fun JarvisBrandCrest(
    size: Dp = 44.dp,
    showOuterBezel: Boolean = true,
    modifier: Modifier = Modifier
) {
    val outerShape = if (showOuterBezel) RoundedCornerShape(size * 0.28f) else CircleShape
    Box(
        modifier = modifier
            .size(size)
            .clip(outerShape)
            .then(
                if (showOuterBezel) {
                    Modifier
                        .background(
                            Brush.linearGradient(
                                colors = listOf(Color(0xFF1F2B2C), Color(0xFF141C1D))
                            )
                        )
                        .border(
                            width = 1.dp,
                            color = Color(0x30FFFFFF),
                            shape = outerShape
                        )
                } else {
                    Modifier
                }
            )
            .semantics { contentDescription = "JARVIS Official Crest" },
        contentAlignment = Alignment.Center
    ) {
        val crestSize = if (showOuterBezel) size * 0.80f else size
        Box(
            modifier = Modifier
                .size(crestSize)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        colors = listOf(Color(0xFF21706B), Color(0xFF185A56), Color(0xFF0F3D3A))
                    )
                )
                .border(
                    width = 1.dp,
                    color = Color(0x33FFFFFF),
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.size(crestSize)) {
                val w = this.size.width
                val h = this.size.height
                val cx = w / 2f
                val cy = h / 2f
                // Warm gold-copper inner ring
                drawCircle(
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFFE8A464), Color(0xFFC86F43))
                    ),
                    radius = w * 0.37f,
                    center = Offset(cx, cy),
                    style = Stroke(width = w * 0.048f)
                )
                // Soft top-left bevel highlight inside crest
                drawArc(
                    color = Color(0x38FFFFFF),
                    startAngle = 210f,
                    sweepAngle = 120f,
                    useCenter = false,
                    topLeft = Offset(w * 0.14f, h * 0.14f),
                    size = Size(w * 0.72f, h * 0.72f),
                    style = Stroke(width = w * 0.025f, cap = StrokeCap.Round)
                )
                // Crisp canonical geometric white "J" monogram
                val jPath = Path().apply {
                    moveTo(w * 0.56f, h * 0.30f)
                    lineTo(w * 0.56f, h * 0.58f)
                    cubicTo(
                        w * 0.56f, h * 0.72f,
                        w * 0.36f, h * 0.73f,
                        w * 0.36f, h * 0.58f
                    )
                }
                drawPath(
                    path = jPath,
                    color = Color(0xFFFAF7F2),
                    style = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                // Warm neural spark arc & dot at top-right of J
                val sparkArc = Path().apply {
                    moveTo(w * 0.43f, h * 0.30f)
                    cubicTo(w * 0.50f, h * 0.25f, w * 0.60f, h * 0.26f, w * 0.67f, h * 0.32f)
                }
                drawPath(
                    path = sparkArc,
                    color = Color(0xFFF6C68D),
                    style = Stroke(width = w * 0.045f, cap = StrokeCap.Round)
                )
                drawCircle(
                    color = Color.White,
                    radius = w * 0.042f,
                    center = Offset(w * 0.68f, h * 0.33f)
                )
                // Subtle bottom clay rim shadow
                drawRoundRect(
                    color = Color(0x18000000),
                    topLeft = Offset(0f, 0f),
                    size = this.size,
                    cornerRadius = CornerRadius(w / 2f, h / 2f),
                    style = Stroke(width = w * 0.02f)
                )
            }
        }
    }
}

@Composable
fun JarvisOfficialAboutCrest(
    size: Dp = 44.dp,
    modifier: Modifier = Modifier
) {
    JarvisBrandCrest(size = size, showOuterBezel = false, modifier = modifier)
}

/**
 * Scroll-safe 1.3s Hold-to-Reset button with left-to-right terracotta/red fill sweep,
 * subtle "Keep holding..." cue while pressed, pressed scale ~0.97f, spring reset on
 * early release, and single haptic tick + callback at 100%.
 */
@Composable
fun HoldToResetButton(
    onHoldComplete: () -> Unit,
    modifier: Modifier = Modifier,
    idleLabel: String = "Hold to Reset",
    holdingLabel: String = "Keep holding...",
    durationMs: Long = HoldToResetLogic.HOLD_DURATION_MS,
    testTag: String = "settings_reset_all_data"
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val viewConfig = LocalViewConfiguration.current
    val scope = rememberCoroutineScope()

    val progress = remember { Animatable(0f) }
    var isHolding by remember { mutableStateOf(false) }
    var firedForCurrentPress by remember { mutableStateOf(false) }
    var holdJob by remember { mutableStateOf<Job?>(null) }

    val pressedScale by animateFloatAsState(
        targetValue = if (isHolding) 0.97f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "holdToResetScale"
    )

    Box(
        modifier = modifier
            .height(42.dp)
            .graphicsLayer {
                scaleX = pressedScale
                scaleY = pressedScale
            }
            .clip(RoundedCornerShape(13.dp))
            .background(palette.insetTop)
            .border(
                width = 1.dp,
                color = if (isHolding) Color(0xFFCC4B37) else palette.divider,
                shape = RoundedCornerShape(13.dp)
            )
            .semantics {
                role = Role.Button
                contentDescription = "Press and hold for 1.3 seconds to open Reset All confirmation"
            }
            .pointerInput(durationMs, viewConfig.touchSlop) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startX = down.position.x
                    val startY = down.position.y
                    isHolding = true
                    firedForCurrentPress = false
                    holdJob?.cancel()
                    val startedAt = System.currentTimeMillis()
                    holdJob = scope.launch {
                        while (isActive) {
                            val elapsed = System.currentTimeMillis() - startedAt
                            val p = HoldToResetLogic.progressForElapsedMs(elapsed, durationMs)
                            progress.snapTo(p)
                            if (HoldToResetLogic.isCompleted(elapsed, durationMs)) {
                                if (!firedForCurrentPress) {
                                    firedForCurrentPress = true
                                    JarvisHaptics.perform(context, HapticStyle.MEDIUM)
                                    onHoldComplete()
                                }
                                break
                            }
                            delay(HoldToResetLogic.TICK_INTERVAL_MS)
                        }
                    }

                    // Watch pointer movement/release without blocking vertical scrolling on drag
                    var cancelled = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            break
                        }
                        if (HoldToResetLogic.exceededTouchSlop(
                                startX, startY,
                                change.position.x, change.position.y,
                                viewConfig.touchSlop * 1.4f
                            )
                        ) {
                            cancelled = true
                            break
                        }
                    }
                    isHolding = false
                    holdJob?.cancel()
                    holdJob = null
                    if (cancelled || !firedForCurrentPress) {
                        scope.launch {
                            progress.animateTo(
                                targetValue = 0f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMedium
                                )
                            )
                        }
                    } else {
                        scope.launch { progress.snapTo(0f) }
                    }
                }
            }
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        // Left-to-right red/terracotta fill sweep
        Box(
            modifier = Modifier
                .fillMaxWidth(progress.value.coerceIn(0f, 1f))
                .fillMaxHeight()
                .align(Alignment.CenterStart)
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(Color(0xFFC84D38), Color(0xFFB33827))
                    )
                )
        )
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Text(
                text = if (isHolding) holdingLabel else idleLabel,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = if (progress.value > 0.45f) Color.White else palette.terracottaAccentText,
                maxLines = 1
            )
        }
    }
}
