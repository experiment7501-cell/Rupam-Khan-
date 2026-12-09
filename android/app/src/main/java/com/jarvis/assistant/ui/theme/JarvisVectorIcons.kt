package com.jarvis.assistant.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Exact 1:1 Precision Vector Icons ported directly from `src/components/DesktopIcons.tsx`
 * and Lucide 1.75px rounded-stroke SVGs used throughout `v87` (`f59bd78`).
 * Eliminates generic solid Material icons in favor of crisp architectural stroke vectors.
 */

@Composable
fun IconReminderBellVector(
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
    tint: Color = JarvisTheme.clay.terracottaAccentText,
    strokeFactor: Float = 1.65f
) {
    Canvas(modifier = modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val stroke = Stroke(width = strokeFactor * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val bell = Path().apply {
            moveTo(6.5f * u, 10f * u)
            arcTo(
                rect = Rect(6.5f * u, 4.5f * u, 17.5f * u, 15.5f * u),
                startAngleDegrees = 180f,
                sweepAngleDegrees = 180f,
                forceMoveTo = false
            )
            cubicTo(17.5f * u, 14.2f * u, 18.9f * u, 15.7f * u, 19.7f * u, 16.5f * u)
            lineTo(4.3f * u, 16.5f * u)
            cubicTo(5.1f * u, 15.7f * u, 6.5f * u, 14.2f * u, 6.5f * u, 10f * u)
            close()
        }
        drawPath(path = bell, color = tint, style = stroke)
        drawArc(
            color = tint,
            startAngle = 15f,
            sweepAngle = 150f,
            useCenter = false,
            topLeft = Offset(9.6f * u, 17.2f * u),
            size = Size(4.8f * u, 4.0f * u),
            style = stroke
        )
        drawLine(
            color = tint.copy(alpha = 0.65f),
            start = Offset(12f * u, 2.8f * u),
            end = Offset(12f * u, 4.5f * u),
            strokeWidth = strokeFactor * u,
            cap = StrokeCap.Round
        )
    }
}

@Composable
fun IconJarvisCoreVector(
    modifier: Modifier = Modifier,
    size: Dp = 17.dp,
    tint: Color = JarvisTheme.clay.tealAccentText,
    strokeFactor: Float = 1.65f
) {
    Canvas(modifier = modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val cx = 12f * u
        val cy = 12f * u
        val stroke = Stroke(width = strokeFactor * u, cap = StrokeCap.Round, join = StrokeJoin.Round)

        drawCircle(
            color = tint.copy(alpha = 0.38f),
            radius = 8.5f * u,
            center = Offset(cx, cy),
            style = stroke
        )
        drawArc(
            color = tint,
            startAngle = -90f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(3.5f * u, 3.5f * u),
            size = Size(17f * u, 17f * u),
            style = stroke
        )
        drawArc(
            color = tint,
            startAngle = 90f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(3.5f * u, 3.5f * u),
            size = Size(17f * u, 17f * u),
            style = stroke
        )
        drawCircle(
            color = tint,
            radius = 3.2f * u,
            center = Offset(cx, cy),
            style = stroke
        )
        drawCircle(
            color = tint,
            radius = 1.05f * u,
            center = Offset(cx, cy)
        )
    }
}

@Composable
fun IconCalendarGridVector(
    modifier: Modifier = Modifier,
    size: Dp = 16.dp,
    tint: Color = JarvisTheme.clay.terracottaAccentText,
    strokeFactor: Float = 1.65f
) {
    Canvas(modifier = modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val stroke = Stroke(width = strokeFactor * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(3.5f * u, 5f * u),
            size = Size(17f * u, 15.5f * u),
            cornerRadius = CornerRadius(3.2f * u, 3.2f * u),
            style = stroke
        )
        drawLine(tint, Offset(8f * u, 3f * u), Offset(8f * u, 6.5f * u), strokeWidth = strokeFactor * u, cap = StrokeCap.Round)
        drawLine(tint, Offset(16f * u, 3f * u), Offset(16f * u, 6.5f * u), strokeWidth = strokeFactor * u, cap = StrokeCap.Round)
        drawLine(tint.copy(alpha = 0.6f), Offset(3.5f * u, 9.5f * u), Offset(20.5f * u, 9.5f * u), strokeWidth = strokeFactor * u)
        drawCircle(tint, radius = 1.05f * u, center = Offset(8.5f * u, 13.5f * u))
        drawCircle(tint.copy(alpha = 0.75f), radius = 1.05f * u, center = Offset(12f * u, 13.5f * u))
        drawCircle(tint.copy(alpha = 0.55f), radius = 1.05f * u, center = Offset(15.5f * u, 13.5f * u))
        drawCircle(tint.copy(alpha = 0.55f), radius = 1.05f * u, center = Offset(8.5f * u, 17f * u))
        drawCircle(tint.copy(alpha = 0.75f), radius = 1.05f * u, center = Offset(12f * u, 17f * u))
    }
}

@Composable
fun IconAlarmClockVector(
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
    tint: Color = JarvisTheme.clay.terracottaAccentText,
    strokeFactor: Float = 1.65f
) {
    Canvas(modifier = modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val stroke = Stroke(width = strokeFactor * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawCircle(tint, radius = 7.5f * u, center = Offset(12f * u, 13f * u), style = stroke)
        val hands = Path().apply {
            moveTo(12f * u, 9f * u)
            lineTo(12f * u, 13f * u)
            lineTo(14.6f * u, 14.6f * u)
        }
        drawPath(hands, color = tint, style = stroke)
        drawLine(tint.copy(alpha = 0.75f), Offset(5f * u, 4.2f * u), Offset(3.2f * u, 6f * u), strokeWidth = strokeFactor * u, cap = StrokeCap.Round)
        drawLine(tint.copy(alpha = 0.75f), Offset(19f * u, 4.2f * u), Offset(20.8f * u, 6f * u), strokeWidth = strokeFactor * u, cap = StrokeCap.Round)
    }
}

@Composable
fun IconRepeatCycleVector(
    modifier: Modifier = Modifier,
    size: Dp = 14.dp,
    tint: Color = JarvisTheme.clay.inkMuted,
    strokeFactor: Float = 1.65f
) {
    Canvas(modifier = modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val stroke = Stroke(width = strokeFactor * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val topArrow = Path().apply {
            moveTo(17f * u, 4.5f * u)
            lineTo(20f * u, 7.5f * u)
            lineTo(17f * u, 10.5f * u)
        }
        val topLine = Path().apply {
            moveTo(4.5f * u, 12f * u)
            lineTo(4.5f * u, 9.5f * u)
            cubicTo(4.5f * u, 8.4f * u, 5.4f * u, 7.5f * u, 6.5f * u, 7.5f * u)
            lineTo(20f * u, 7.5f * u)
        }
        val botArrow = Path().apply {
            moveTo(7f * u, 19.5f * u)
            lineTo(4f * u, 16.5f * u)
            lineTo(7f * u, 13.5f * u)
        }
        val botLine = Path().apply {
            moveTo(19.5f * u, 12f * u)
            lineTo(19.5f * u, 14.5f * u)
            cubicTo(19.5f * u, 15.6f * u, 18.6f * u, 16.5f * u, 17.5f * u, 16.5f * u)
            lineTo(4f * u, 16.5f * u)
        }
        drawPath(topLine, tint, style = stroke)
        drawPath(topArrow, tint, style = stroke)
        drawPath(botLine, tint, style = stroke)
        drawPath(botArrow, tint, style = stroke)
    }
}

@Composable
fun LucideShieldCheckVector(
    modifier: Modifier = Modifier,
    size: Dp = 17.dp,
    tint: Color = JarvisTheme.clay.tealAccentText,
    strokeFactor: Float = 1.75f
) {
    Canvas(modifier = modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val stroke = Stroke(width = strokeFactor * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val shield = Path().apply {
            moveTo(12f * u, 2.5f * u)
            lineTo(19f * u, 5.5f * u)
            lineTo(19f * u, 11.5f * u)
            cubicTo(19f * u, 16.5f * u, 15.8f * u, 20.1f * u, 12f * u, 21.5f * u)
            cubicTo(8.2f * u, 20.1f * u, 5f * u, 16.5f * u, 5f * u, 11.5f * u)
            lineTo(5f * u, 5.5f * u)
            close()
        }
        val check = Path().apply {
            moveTo(9f * u, 12.2f * u)
            lineTo(11.1f * u, 14.3f * u)
            lineTo(15.2f * u, 10.1f * u)
        }
        drawPath(shield, tint, style = stroke)
        drawPath(check, tint, style = stroke)
    }
}

@Composable
fun LucideHandVector(
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
    tint: Color = JarvisTheme.clay.tealAccentText,
    strokeFactor: Float = 1.75f
) {
    Canvas(modifier = modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val stroke = Stroke(width = strokeFactor * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            moveTo(18f * u, 11f * u)
            lineTo(18f * u, 6.5f * u)
            arcTo(Rect(15f * u, 5f * u, 18f * u, 8f * u), 0f, -180f, false)
            lineTo(15f * u, 10f * u)
            lineTo(15f * u, 4.5f * u)
            arcTo(Rect(12f * u, 3f * u, 15f * u, 6f * u), 0f, -180f, false)
            lineTo(12f * u, 10f * u)
            lineTo(12f * u, 5.5f * u)
            arcTo(Rect(9f * u, 4f * u, 12f * u, 7f * u), 0f, -180f, false)
            lineTo(9f * u, 13.5f * u)
            lineTo(6.8f * u, 11.5f * u)
            cubicTo(5.9f * u, 10.8f * u, 4.7f * u, 11.5f * u, 5.2f * u, 12.6f * u)
            lineTo(7.8f * u, 17.8f * u)
            cubicTo(8.8f * u, 19.7f * u, 10.6f * u, 21f * u, 13f * u, 21f * u)
            lineTo(14.5f * u, 21f * u)
            cubicTo(16.8f * u, 21f * u, 18f * u, 19.2f * u, 18f * u, 16.8f * u)
            close()
        }
        drawPath(p, tint, style = stroke)
    }
}

@Composable
fun LucideLayersVector(
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
    tint: Color = JarvisTheme.clay.tealAccentText,
    strokeFactor: Float = 1.75f
) {
    Canvas(modifier = modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val stroke = Stroke(width = strokeFactor * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val topDiamond = Path().apply {
            moveTo(12f * u, 3f * u)
            lineTo(21f * u, 7.5f * u)
            lineTo(12f * u, 12f * u)
            lineTo(3f * u, 7.5f * u)
            close()
        }
        val midLayer = Path().apply {
            moveTo(3f * u, 12.5f * u)
            lineTo(12f * u, 17f * u)
            lineTo(21f * u, 12.5f * u)
        }
        val botLayer = Path().apply {
            moveTo(3f * u, 16.8f * u)
            lineTo(12f * u, 21.2f * u)
            lineTo(21f * u, 16.8f * u)
        }
        drawPath(topDiamond, tint, style = stroke)
        drawPath(midLayer, tint, style = stroke)
        drawPath(botLayer, tint, style = stroke)
    }
}

@Composable
fun LucideSlidersHorizontalVector(
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
    tint: Color = JarvisTheme.clay.tealAccentText,
    strokeFactor: Float = 1.75f
) {
    Canvas(modifier = modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val stroke = Stroke(width = strokeFactor * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(tint, Offset(4f * u, 7f * u), Offset(10f * u, 7f * u), strokeWidth = strokeFactor * u, cap = StrokeCap.Round)
        drawLine(tint.copy(alpha = 0.65f), Offset(14f * u, 7f * u), Offset(20f * u, 7f * u), strokeWidth = strokeFactor * u, cap = StrokeCap.Round)
        drawCircle(tint, radius = 2.1f * u, center = Offset(12f * u, 7f * u), style = stroke)

        drawLine(tint.copy(alpha = 0.65f), Offset(4f * u, 17f * u), Offset(10f * u, 17f * u), strokeWidth = strokeFactor * u, cap = StrokeCap.Round)
        drawLine(tint, Offset(14f * u, 17f * u), Offset(20f * u, 17f * u), strokeWidth = strokeFactor * u, cap = StrokeCap.Round)
        drawCircle(tint, radius = 2.1f * u, center = Offset(12f * u, 17f * u), style = stroke)
    }
}

@Composable
fun LucideBatteryChargingVector(
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
    tint: Color = JarvisTheme.clay.tealAccentText,
    strokeFactor: Float = 1.75f
) {
    Canvas(modifier = modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val stroke = Stroke(width = strokeFactor * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(2.5f * u, 6.5f * u),
            size = Size(16.5f * u, 11f * u),
            cornerRadius = CornerRadius(2.2f * u, 2.2f * u),
            style = stroke
        )
        drawLine(tint, Offset(21.5f * u, 10f * u), Offset(21.5f * u, 14f * u), strokeWidth = strokeFactor * u, cap = StrokeCap.Round)
        val bolt = Path().apply {
            moveTo(11.5f * u, 8.5f * u)
            lineTo(9.2f * u, 12f * u)
            lineTo(12.3f * u, 12f * u)
            lineTo(10.2f * u, 15.5f * u)
        }
        drawPath(bolt, tint, style = stroke)
    }
}

@Composable
fun LucideCpuVector(
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
    tint: Color = JarvisTheme.clay.tealAccentText,
    strokeFactor: Float = 1.7f
) {
    Canvas(modifier = modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val stroke = Stroke(width = strokeFactor * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(6f * u, 6f * u),
            size = Size(12f * u, 12f * u),
            cornerRadius = CornerRadius(2.2f * u, 2.2f * u),
            style = stroke
        )
        drawRoundRect(
            color = tint.copy(alpha = 0.65f),
            topLeft = Offset(9.5f * u, 9.5f * u),
            size = Size(5f * u, 5f * u),
            cornerRadius = CornerRadius(1f * u, 1f * u),
            style = stroke
        )
        val leads = listOf(
            Offset(9f * u, 3f * u) to Offset(9f * u, 6f * u),
            Offset(15f * u, 3f * u) to Offset(15f * u, 6f * u),
            Offset(9f * u, 18f * u) to Offset(9f * u, 21f * u),
            Offset(15f * u, 18f * u) to Offset(15f * u, 21f * u),
            Offset(3f * u, 9f * u) to Offset(6f * u, 9f * u),
            Offset(3f * u, 15f * u) to Offset(6f * u, 15f * u),
            Offset(18f * u, 9f * u) to Offset(21f * u, 9f * u),
            Offset(18f * u, 15f * u) to Offset(21f * u, 15f * u)
        )
        leads.forEach { (s, e) ->
            drawLine(tint, s, e, strokeWidth = strokeFactor * u, cap = StrokeCap.Round)
        }
    }
}

@Composable
fun LucideEyeVector(
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
    tint: Color = JarvisTheme.clay.tealAccentText,
    strokeFactor: Float = 1.75f
) {
    Canvas(modifier = modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val stroke = Stroke(width = strokeFactor * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val eye = Path().apply {
            moveTo(2.5f * u, 12f * u)
            cubicTo(5.2f * u, 6.5f * u, 18.8f * u, 6.5f * u, 21.5f * u, 12f * u)
            cubicTo(18.8f * u, 17.5f * u, 5.2f * u, 17.5f * u, 2.5f * u, 12f * u)
            close()
        }
        drawPath(eye, tint, style = stroke)
        drawCircle(tint, radius = 2.8f * u, center = Offset(12f * u, 12f * u), style = stroke)
    }
}

@Composable
fun LucideKeyRoundVector(
    modifier: Modifier = Modifier,
    size: Dp = 16.dp,
    tint: Color = JarvisTheme.clay.terracottaAccentText,
    strokeFactor: Float = 1.75f
) {
    Canvas(modifier = modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val stroke = Stroke(width = strokeFactor * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawCircle(tint, radius = 4.5f * u, center = Offset(7.8f * u, 15.2f * u), style = stroke)
        drawCircle(tint, radius = 1.1f * u, center = Offset(7.2f * u, 15.8f * u))
        val stem = Path().apply {
            moveTo(11.1f * u, 11.9f * u)
            lineTo(20.5f * u, 2.5f * u)
            moveTo(16.5f * u, 6.5f * u)
            lineTo(19.5f * u, 9.5f * u)
            moveTo(19f * u, 4f * u)
            lineTo(21.5f * u, 6.5f * u)
        }
        drawPath(stem, tint, style = stroke)
    }
}

@Composable
fun LucideMonitorVector(
    modifier: Modifier = Modifier,
    size: Dp = 16.dp,
    tint: Color = JarvisTheme.clay.tealAccentText,
    crossedOff: Boolean = false,
    strokeFactor: Float = 1.75f
) {
    Canvas(modifier = modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val stroke = Stroke(width = strokeFactor * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(2.5f * u, 3.5f * u),
            size = Size(19f * u, 13f * u),
            cornerRadius = CornerRadius(2.2f * u, 2.2f * u),
            style = stroke
        )
        drawLine(tint, Offset(8f * u, 20.5f * u), Offset(16f * u, 20.5f * u), strokeWidth = strokeFactor * u, cap = StrokeCap.Round)
        drawLine(tint, Offset(12f * u, 16.5f * u), Offset(12f * u, 20.5f * u), strokeWidth = strokeFactor * u, cap = StrokeCap.Round)
        if (crossedOff) {
            drawLine(tint, Offset(3f * u, 3f * u), Offset(21f * u, 21f * u), strokeWidth = strokeFactor * u, cap = StrokeCap.Round)
        }
    }
}
