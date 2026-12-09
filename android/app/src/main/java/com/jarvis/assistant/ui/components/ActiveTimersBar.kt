package com.jarvis.assistant.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.data.ActiveTimerItem
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.ui.theme.clayTactileClickable
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.max

/**
 * Isolated Warm Cotton countdown timer bar matching `src/components/ActiveTimersBar.tsx`.
 * 1-second ticks only recompose this compact strip.
 */
@Composable
fun ActiveTimersBar(
    timers: List<ActiveTimerItem>,
    onMarkCompleted: (List<String>) -> Unit,
    onDismiss: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = JarvisTheme.clay
    var nowTick by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(timers) {
        if (timers.isEmpty()) return@LaunchedEffect
        while (timers.isNotEmpty()) {
            val now = System.currentTimeMillis()
            nowTick = now
            val newlyDone = timers.filter { !it.completed && it.endsAtMs <= now }.map { it.id }
            if (newlyDone.isNotEmpty()) {
                onMarkCompleted(newlyDone)
            }
            delay(1000L)
        }
    }

    AnimatedVisibility(
        visible = timers.isNotEmpty(),
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            timers.forEach { t ->
                val remainingMs = t.endsAtMs - nowTick
                val textColor = if (t.completed) Color.White else palette.ink

                if (t.completed) {
                    ClayButtonContainer(
                        modifier = Modifier.testTag("active_timer_chip_${t.id}"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 16.dp,
                        onClick = { onDismiss(t.id) }
                    ) {
                        TimerChipContent(
                            label = t.label,
                            countdownText = "Done!",
                            textColor = textColor,
                            onDismiss = { onDismiss(t.id) }
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .claySurface(palette, cornerRadius = 16.dp)
                            .testTag("active_timer_chip_${t.id}"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TimerChipContent(
                            label = t.label,
                            countdownText = formatRemainingCountdown(remainingMs),
                            textColor = textColor,
                            onDismiss = { onDismiss(t.id) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TimerChipContent(
    label: String,
    countdownText: String,
    textColor: Color,
    onDismiss: () -> Unit
) {
    Row(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = Icons.Filled.Timer,
            contentDescription = null,
            tint = textColor,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = countdownText,
            style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold
            ),
            color = textColor
        )
        Icon(
            imageVector = Icons.Filled.Close,
            contentDescription = "Dismiss $label",
            tint = textColor,
            modifier = Modifier
                .size(16.dp)
                .clip(RoundedCornerShape(6.dp))
                .clayTactileClickable(cornerRadius = 6.dp, onClick = onDismiss)
        )
    }
}

private fun formatRemainingCountdown(ms: Long): String {
    val totalSec = max(0L, ceil(ms / 1000.0).toLong())
    val hrs = totalSec / 3600
    val mins = (totalSec % 3600) / 60
    val secs = totalSec % 60
    return if (hrs > 0) {
        "%02d:%02d:%02d".format(hrs, mins, secs)
    } else {
        "%02d:%02d".format(mins, secs)
    }
}
