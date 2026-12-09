package com.jarvis.assistant.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.IconReminderBellVector
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface

/**
 * Non-blocking floating top active reminder alert toast + consolidated Missed Reminders banner
 * matching `src/components/ReminderAlertOverlay.tsx` in Warm Cotton / Warm Espresso 3D Claymorphism.
 */
@Composable
fun ReminderAlertOverlay(
    ringingReminders: List<ReminderItem>,
    missedCount: Int,
    firstMissedTitle: String?,
    onCompleteReminder: (String) -> Unit,
    onSnoozeReminder: (String, Int) -> Unit,
    onDismissRinging: (String) -> Unit,
    onClearMissed: () -> Unit,
    onOpenReminders: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    var dismissedMissedCount by remember { mutableIntStateOf(0) }

    LaunchedEffect(missedCount) {
        if (missedCount == 0) {
            dismissedMissedCount = 0
        }
    }

    val showMissedBanner = ringingReminders.isEmpty() &&
        missedCount > 0 &&
        missedCount != dismissedMissedCount

    AnimatedVisibility(
        visible = ringingReminders.isNotEmpty() || showMissedBanner,
        enter = fadeIn() + slideInVertically { -it / 2 },
        exit = fadeOut() + slideOutVertically { -it / 2 },
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(top = 60.dp, start = 12.dp, end = 12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 448.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Active ringing reminder card(s) (max 2 simultaneously)
            ringingReminders.take(2).forEach { rem ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 20.dp, elevationDp = 8.dp)
                        .padding(14.dp)
                        .testTag("reminder_ringing_overlay_${rem.id}"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clayInset(palette, cornerRadius = 11.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                IconReminderBellVector(
                                    size = 16.dp,
                                    tint = palette.terracottaAccentText
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "REMINDER",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.8.sp
                                    ),
                                    color = palette.terracottaAccentText
                                )
                                Text(
                                    text = rem.title,
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = palette.ink
                                )
                                if (rem.notes.isNotBlank()) {
                                    Text(
                                        text = rem.notes,
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        color = palette.inkMuted,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        ClayButtonContainer(
                            modifier = Modifier.size(32.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 11.dp,
                            enforceMinTouchTarget = false,
                            onClick = { onDismissRinging(rem.id) }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Dismiss reminder alert",
                                tint = palette.inkMuted,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }

                    HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(5, 10, 30).forEach { mins ->
                                ClayButtonContainer(
                                    modifier = Modifier.height(34.dp),
                                    tone = ClayTone.SOFT,
                                    cornerRadius = 11.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = { onSnoozeReminder(rem.id, mins) }
                                ) {
                                    Text(
                                        text = "+${mins}m",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 11.5.sp
                                        ),
                                        color = palette.inkSecondary,
                                        modifier = Modifier.padding(horizontal = 9.dp)
                                    )
                                }
                            }
                        }

                        ClayButtonContainer(
                            modifier = Modifier.height(36.dp),
                            tone = ClayTone.TEAL,
                            cornerRadius = 12.dp,
                            enforceMinTouchTarget = false,
                            hapticStyle = HapticStyle.SUCCESS,
                            onClick = { onCompleteReminder(rem.id) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "Done",
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            }

            // Consolidated Missed Reminders notice bar
            if (showMissedBanner) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 18.dp, elevationDp = 6.dp)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("reminder_missed_banner"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                dismissedMissedCount = missedCount
                                onOpenReminders()
                            }
                            .padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clayInset(palette, cornerRadius = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            IconReminderBellVector(
                                size = 15.dp,
                                tint = palette.terracottaAccentText
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = "$missedCount missed reminder${if (missedCount == 1) "" else "s"}",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = palette.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!firstMissedTitle.isNullOrBlank()) {
                                Text(
                                    text = firstMissedTitle,
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                    color = palette.inkMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier.height(32.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 10.dp,
                            enforceMinTouchTarget = false,
                            onClick = onClearMissed
                        ) {
                            Text(
                                text = "Clear",
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.5.sp),
                                color = palette.inkSecondary,
                                modifier = Modifier.padding(horizontal = 10.dp)
                            )
                        }
                        ClayButtonContainer(
                            modifier = Modifier.size(30.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 10.dp,
                            enforceMinTouchTarget = false,
                            onClick = { dismissedMissedCount = missedCount }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Hide missed banner",
                                tint = palette.inkMuted,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
