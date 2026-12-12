package com.jarvis.assistant.ui.sheets

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.data.ReminderPriority
import com.jarvis.assistant.data.ReminderSpokenMode
import com.jarvis.assistant.reminders.ReminderPermissionHealth
import com.jarvis.assistant.reminders.ReminderRecurrenceEngine
import com.jarvis.assistant.ui.theme.BricolageFontFamily
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClaySegmentedBar
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.ui.theme.clayTactileClickable
import com.jarvis.assistant.ui.theme.cottonCanvasBackground
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.Date
import java.util.Locale

private enum class ReminderTabFilter(val label: String) {
    UPCOMING("Upcoming"),
    MISSED("Missed"),
    COMPLETED("Completed"),
    ALL("All")
}

/**
 * Full-Screen Warm Cotton / Warm Espresso Clay Reminders-Only Screen.
 *
 * Strictly Reminders-only (zero Alarm or Timer controls):
 * - Permission Health Banner (Exact Alarms, Notifications, Unrestricted Battery) with 1-tap deep links
 * - 4-tab lifecycle filter (Upcoming / Missed / Completed / All)
 * - Expandable [ReminderComposerCard] with separate Material 3 Date & Time pickers, Past-Time Guard,
 *   ISO weekday picker, custom intervals, end conditions, priority/DND, spoken mode & visual lead alert
 * - Tap-to-edit cards with Done, Snooze (+5m/+10m/+30m/Custom), Pause/Resume (repeating),
 *   and Delete with 4.5-second Undo snackbar.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemindersSheet(
    reminders: List<ReminderItem>,
    batteryOptimizationIgnored: Boolean = true,
    permissionHealth: ReminderPermissionHealth = ReminderPermissionHealth(
        exactAlarmGranted = true,
        notificationsGranted = true,
        batteryUnrestricted = batteryOptimizationIgnored,
        dndPolicyGranted = false
    ),
    onRequestExactAlarms: () -> Unit = {},
    onRequestNotifications: () -> Unit = {},
    onRequestBatteryUnrestricted: () -> Unit = {},
    onRequestDndPolicy: () -> Unit = {},
    onDismiss: () -> Unit,
    onAddReminder: (String, String, Long?) -> Unit = { _, _, _ -> },
    onUpdateReminder: (String, String, String, Long?) -> Unit = { _, _, _, _ -> },
    onSaveReminder: ((ReminderItem) -> Unit)? = null,
    onToggleReminder: (String) -> Unit,
    onTogglePauseReminder: (String) -> Unit = {},
    onSnoozeReminder: (String, Int) -> Unit = { _, _ -> },
    onClearMissed: () -> Unit = {},
    onDeleteReminder: (String) -> Unit,
    onRestoreReminder: (ReminderItem) -> Unit = {},
    nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val is24Hour = remember(context) { runCatching { DateFormat.is24HourFormat(context) }.getOrDefault(false) }

    var showComposer by remember { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<ReminderItem?>(null) }
    var activeFilter by remember { mutableStateOf(ReminderTabFilter.UPCOMING) }
    var customSnoozeTarget by remember { mutableStateOf<ReminderItem?>(null) }
    var pendingUndoDeleted by remember { mutableStateOf<ReminderItem?>(null) }

    // Auto-clear Undo banner after 4.5s
    LaunchedEffect(pendingUndoDeleted?.id) {
        if (pendingUndoDeleted != null) {
            delay(4_500L)
            pendingUndoDeleted = null
        }
    }

    val tzId = remember { ZoneId.systemDefault().id }
    val dueFmt = remember(is24Hour) {
        SimpleDateFormat(if (is24Hour) "EEE, MMM d · HH:mm" else "EEE, MMM d · h:mm a", Locale.US)
    }

    val nowMs = nowProvider()
    val upcomingList = remember(reminders, nowMs) {
        reminders.filter { !it.completed && !it.isCurrentlyMissed(nowMs) }
    }
    val missedList = remember(reminders, nowMs) {
        reminders.filter { it.isCurrentlyMissed(nowMs) }
    }
    val completedList = remember(reminders) {
        reminders.filter { it.completed }
    }

    val visible = remember(activeFilter, upcomingList, missedList, completedList, reminders) {
        when (activeFilter) {
            ReminderTabFilter.UPCOMING -> upcomingList
            ReminderTabFilter.MISSED -> missedList
            ReminderTabFilter.COMPLETED -> completedList
            ReminderTabFilter.ALL -> reminders
        }
    }

    val handleSave: (ReminderItem) -> Unit = { item ->
        if (onSaveReminder != null) {
            onSaveReminder(item)
        } else if (editingItem != null) {
            onUpdateReminder(item.id, item.title, item.notes, item.dueAtMs)
        } else {
            onAddReminder(item.title, item.notes, item.dueAtMs)
        }
        editingItem = null
        showComposer = false
    }

    // Custom Snooze Dialog
    customSnoozeTarget?.let { target ->
        var customMinutes by remember(target.id) { mutableIntStateOf(20) }
        AlertDialog(
            onDismissRequest = { customSnoozeTarget = null },
            title = { Text("Custom Snooze", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Snooze \"${target.title}\" for how many minutes?",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(15, 20, 45, 60, 120).forEach { mins ->
                            val selected = customMinutes == mins
                            ClayButtonContainer(
                                tone = if (selected) ClayTone.TEAL else ClayTone.SOFT,
                                cornerRadius = 10.dp,
                                enforceMinTouchTarget = false,
                                onClick = { customMinutes = mins }
                            ) {
                                Text(
                                    text = if (mins >= 60) "${mins / 60}h" else "${mins}m",
                                    color = if (selected) Color.White else palette.ink,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSnoozeReminder(target.id, customMinutes)
                        customSnoozeTarget = null
                    }
                ) { Text("Snooze ${customMinutes}m") }
            },
            dismissButton = {
                TextButton(onClick = { customSnoozeTarget = null }) { Text("Cancel") }
            }
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .cottonCanvasBackground(palette)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("reminders_sheet_root")
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // ── Top Header Bar ──
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .size(44.dp)
                            .testTag("reminders_back_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        enforceMinTouchTarget = false,
                        onClick = onDismiss
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = palette.ink,
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clayIconTile(palette, ClayTone.PRIMARY, cornerRadius = 12.dp, lipDp = 1.4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.NotificationsNone,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = "Reminders",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontFamily = BricolageFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 19.sp
                            ),
                            color = palette.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = tzId,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.5.sp
                            ),
                            color = palette.inkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                ClayButtonContainer(
                    modifier = Modifier
                        .height(42.dp)
                        .testTag("reminder_add_button"),
                    tone = if (showComposer) ClayTone.SOFT else ClayTone.PRIMARY,
                    cornerRadius = 15.dp,
                    enforceMinTouchTarget = false,
                    onClick = {
                        if (showComposer) {
                            showComposer = false
                            editingItem = null
                        } else {
                            editingItem = null
                            showComposer = true
                        }
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = if (showComposer) Icons.Filled.Close else Icons.Filled.Add,
                            contentDescription = if (showComposer) "Close composer" else "New Reminder",
                            tint = if (showComposer) palette.ink else Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (showComposer) "Close" else "New",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            ),
                            color = if (showComposer) palette.ink else Color.White
                        )
                    }
                }
            }

            if (showComposer) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 36.dp)
                        .testTag("reminders_composer_scroll")
                ) {
                    ReminderComposerCard(
                        editingItem = editingItem,
                        dndPolicyGranted = permissionHealth.dndPolicyGranted,
                        onRequestDndSettings = onRequestDndPolicy,
                        onSave = handleSave,
                        onCancel = {
                            showComposer = false
                            editingItem = null
                        },
                        nowProvider = nowProvider
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("reminders_lazy_list"),
                    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 92.dp, top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // ── Permission Health Banner (Android 14–16 Exact Alarm / Notification / Battery) ──
                    if (permissionHealth.needsAttention) {
                        item(key = "permission_health_banner") {
                            ReminderPermissionHealthBanner(
                                health = permissionHealth,
                                onRequestExactAlarms = onRequestExactAlarms,
                                onRequestNotifications = onRequestNotifications,
                                onRequestBatteryUnrestricted = onRequestBatteryUnrestricted
                            )
                        }
                    }

                    // ── 4-Tab Lifecycle Filter Bar ──
                item(key = "filter_tabs") {
                    ClaySegmentedBar(
                        items = ReminderTabFilter.entries,
                        selected = activeFilter,
                        onSelect = { activeFilter = it },
                        modifier = Modifier.testTag("reminders_filter_bar"),
                        labelProvider = { tab ->
                            when (tab) {
                                ReminderTabFilter.UPCOMING -> "Upcoming (${upcomingList.size})"
                                ReminderTabFilter.MISSED -> if (missedList.isNotEmpty()) "Missed (${missedList.size})" else "Missed"
                                ReminderTabFilter.COMPLETED -> "Done"
                                ReminderTabFilter.ALL -> "All"
                            }
                        }
                    )
                }

                // Clear Missed action bar
                if (activeFilter == ReminderTabFilter.MISSED && missedList.isNotEmpty()) {
                    item(key = "clear_missed_row") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            ClayButtonContainer(
                                tone = ClayTone.SOFT,
                                cornerRadius = 12.dp,
                                enforceMinTouchTarget = false,
                                onClick = onClearMissed
                            ) {
                                Text(
                                    text = "Mark all missed as done",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.terracottaAccentText,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                )
                            }
                        }
                    }
                }

                // ── Empty State ──
                if (visible.isEmpty()) {
                    item(key = "empty_state") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clayInset(palette, cornerRadius = 24.dp)
                                .padding(horizontal = 24.dp, vertical = 34.dp)
                                .testTag("reminders_empty_state"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .claySurface(palette, cornerRadius = 18.dp, elevationDp = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.NotificationsNone,
                                    contentDescription = null,
                                    tint = palette.terracottaAccentText,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                            Text(
                                text = when (activeFilter) {
                                    ReminderTabFilter.UPCOMING -> "No upcoming reminders"
                                    ReminderTabFilter.MISSED -> "No missed reminders"
                                    ReminderTabFilter.COMPLETED -> "No completed reminders yet"
                                    ReminderTabFilter.ALL -> "Your reminder list is clear"
                                },
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = palette.ink,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = "Schedule spoken JARVIS reminders that fire reliably even when the app is closed or your screen is locked.",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                color = palette.inkMuted,
                                textAlign = TextAlign.Center
                            )
                            if (!showComposer) {
                                ClayButtonContainer(
                                    tone = ClayTone.PRIMARY,
                                    cornerRadius = 16.dp,
                                    onClick = {
                                        editingItem = null
                                        showComposer = true
                                    }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(Icons.Filled.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(17.dp))
                                        Text(
                                            text = "Schedule Reminder",
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                            color = Color.White
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    items(visible, key = { it.id }) { item ->
                        ReminderRowCard(
                            item = item,
                            dueFormatted = item.dueAtMs?.let { dueFmt.format(Date(it)) } ?: "Unscheduled",
                            isMissed = item.isCurrentlyMissed(nowMs),
                            onEdit = {
                                editingItem = item
                                showComposer = true
                            },
                            onToggleDone = { onToggleReminder(item.id) },
                            onTogglePause = { onTogglePauseReminder(item.id) },
                            onSnoozeMinutes = { mins -> onSnoozeReminder(item.id, mins) },
                            onRequestCustomSnooze = { customSnoozeTarget = item },
                            onDelete = {
                                pendingUndoDeleted = item
                                onDeleteReminder(item.id)
                            }
                        )
                    }
                }
                }
            }
        }

        // ── Undo Delete Floating Banner ──
        AnimatedVisibility(
            visible = pendingUndoDeleted != null,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            val deleted = pendingUndoDeleted
            if (deleted != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 18.dp, elevationDp = 6.dp)
                        .border(1.dp, palette.tealAccentText.copy(alpha = 0.3f), RoundedCornerShape(18.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                        .testTag("reminder_undo_delete_banner"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Deleted \"${deleted.title}\"",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp)
                    )
                    ClayButtonContainer(
                        tone = ClayTone.TEAL,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        modifier = Modifier.testTag("reminder_undo_delete_button"),
                        onClick = {
                            onRestoreReminder(deleted)
                            pendingUndoDeleted = null
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Filled.Undo, contentDescription = "Undo delete", tint = Color.White, modifier = Modifier.size(15.dp))
                            Text("Undo", color = Color.White, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReminderPermissionHealthBanner(
    health: ReminderPermissionHealth,
    onRequestExactAlarms: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestBatteryUnrestricted: () -> Unit
) {
    val palette = JarvisTheme.clay
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .claySurface(palette, cornerRadius = 20.dp, elevationDp = 4.dp)
            .border(1.dp, palette.terracottaAccentText.copy(alpha = 0.28f), RoundedCornerShape(20.dp))
            .padding(14.dp)
            .testTag("reminder_permission_health_banner"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clayIconTile(palette, ClayTone.PRIMARY, cornerRadius = 11.dp, lipDp = 1.2.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.Shield, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Background Reliability Check",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = palette.ink
                )
                Text(
                    text = "Enable these so JARVIS speaks reminders on time even in deep sleep.",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = palette.inkMuted
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!health.exactAlarmGranted) {
                ClayButtonContainer(
                    tone = ClayTone.PRIMARY,
                    cornerRadius = 12.dp,
                    enforceMinTouchTarget = false,
                    modifier = Modifier.testTag("reminder_fix_exact_alarm_button"),
                    onClick = onRequestExactAlarms
                ) {
                    Text(
                        text = "Allow Exact Alarms",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                    )
                }
            }
            if (!health.notificationsGranted) {
                ClayButtonContainer(
                    tone = ClayTone.PRIMARY,
                    cornerRadius = 12.dp,
                    enforceMinTouchTarget = false,
                    modifier = Modifier.testTag("reminder_fix_notifications_button"),
                    onClick = onRequestNotifications
                ) {
                    Text(
                        text = "Allow Notifications",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                    )
                }
            }
            if (!health.batteryUnrestricted) {
                ClayButtonContainer(
                    tone = ClayTone.TEAL,
                    cornerRadius = 12.dp,
                    enforceMinTouchTarget = false,
                    modifier = Modifier.testTag("reminder_fix_battery_button"),
                    onClick = onRequestBatteryUnrestricted
                ) {
                    Text(
                        text = "Unrestricted Battery",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReminderRowCard(
    item: ReminderItem,
    dueFormatted: String,
    isMissed: Boolean,
    onEdit: () -> Unit,
    onToggleDone: () -> Unit,
    onTogglePause: () -> Unit,
    onSnoozeMinutes: (Int) -> Unit,
    onRequestCustomSnooze: () -> Unit,
    onDelete: () -> Unit
) {
    val palette = JarvisTheme.clay
    var snoozeMenuOpen by remember { mutableStateOf(false) }

    val hasVoiceCache = remember(item.voiceCachePath) {
        item.voiceCachePath.isNotBlank() && runCatching { File(item.voiceCachePath).length() > 1024L }.getOrDefault(false)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .claySurface(palette, cornerRadius = 20.dp, elevationDp = 4.dp)
            .then(
                if (item.priority == ReminderPriority.URGENT && !item.completed) {
                    Modifier.border(1.2.dp, palette.terracottaAccentText.copy(alpha = 0.4f), RoundedCornerShape(20.dp))
                } else {
                    Modifier
                }
            )
            .clip(RoundedCornerShape(20.dp))
            .clayTactileClickable(cornerRadius = 20.dp, hapticStyle = HapticStyle.LIGHT, onClick = onEdit)
            .padding(14.dp)
            .testTag("reminder_card_${item.id}"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Done checkbox (48dp touch target)
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .then(
                        if (item.completed) {
                            Modifier.clayIconTile(palette, ClayTone.TEAL, cornerRadius = 14.dp, lipDp = 1.2.dp)
                        } else {
                            Modifier.clayInset(palette, cornerRadius = 14.dp)
                        }
                    )
                    .clip(RoundedCornerShape(14.dp))
                    .clayTactileClickable(cornerRadius = 14.dp, hapticStyle = HapticStyle.SUCCESS, onClick = onToggleDone)
                    .testTag("reminder_done_${item.id}"),
                contentAlignment = Alignment.Center
            ) {
                if (item.completed) {
                    Icon(Icons.Filled.Check, contentDescription = "Completed", tint = Color.White, modifier = Modifier.size(18.dp))
                } else {
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .border(1.8.dp, palette.inkMuted.copy(alpha = 0.6f), CircleShape)
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        textDecoration = if (item.completed) TextDecoration.LineThrough else TextDecoration.None
                    ),
                    color = if (item.completed) palette.inkMuted else palette.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Schedule,
                        contentDescription = null,
                        tint = if (isMissed) palette.terracottaAccentText else palette.tealAccentText,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = dueFormatted,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.5.sp
                        ),
                        color = if (isMissed) palette.terracottaAccentText else palette.inkSecondary
                    )
                }

                if (item.notes.isNotBlank()) {
                    Text(
                        text = item.notes,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                        color = palette.inkMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Metadata Pills (Priority, Repeat, Spoken Mode, Lead Alert, Paused, Voice Ready)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (isMissed) {
                MetaPill("Missed", palette.terracottaAccentText)
            }
            if (item.isPaused) {
                MetaPill("Paused", palette.inkMuted)
            }
            if (item.priority == ReminderPriority.URGENT) {
                MetaPill(if (item.urgentDndOverride) "Urgent · DND" else "Urgent", palette.terracottaAccentText)
            }
            if (item.isRepeating) {
                MetaPill(ReminderRecurrenceEngine.formatRecurrenceSummary(item), palette.tealAccentText, Icons.Filled.Repeat)
            }
            when (item.spokenMode) {
                ReminderSpokenMode.ALWAYS_SPEAK ->
                    MetaPill(if (hasVoiceCache) "JARVIS Voice · Ready" else "Always Speak", palette.tealAccentText, Icons.Filled.RecordVoiceOver)
                ReminderSpokenMode.SMART_QUIET ->
                    MetaPill(if (hasVoiceCache) "Smart Quiet · Ready" else "Smart Quiet", palette.tealAccentText, Icons.Filled.GraphicEq)
                ReminderSpokenMode.NOTIFICATION_ONLY ->
                    MetaPill("Silent Only", palette.inkMuted, Icons.Filled.NotificationsOff)
            }
            if (item.leadAlertMinutes > 0) {
                MetaPill("-${item.leadAlertMinutes}m visual", palette.inkSecondary)
            }
        }

        // Action Row (Snooze, Pause/Resume for repeating, Delete)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!item.completed) {
                Box {
                    ClayButtonContainer(
                        tone = ClayTone.SOFT,
                        cornerRadius = 11.dp,
                        enforceMinTouchTarget = false,
                        modifier = Modifier.testTag("reminder_snooze_${item.id}"),
                        onClick = { snoozeMenuOpen = true }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Filled.Snooze, contentDescription = "Snooze", tint = palette.inkSecondary, modifier = Modifier.size(14.dp))
                            Text("Snooze", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold), color = palette.inkSecondary)
                        }
                    }
                    DropdownMenu(
                        expanded = snoozeMenuOpen,
                        onDismissRequest = { snoozeMenuOpen = false }
                    ) {
                        DropdownMenuItem(text = { Text("+5 minutes") }, onClick = { snoozeMenuOpen = false; onSnoozeMinutes(5) })
                        DropdownMenuItem(text = { Text("+10 minutes") }, onClick = { snoozeMenuOpen = false; onSnoozeMinutes(10) })
                        DropdownMenuItem(text = { Text("+30 minutes") }, onClick = { snoozeMenuOpen = false; onSnoozeMinutes(30) })
                        DropdownMenuItem(text = { Text("Custom...") }, onClick = { snoozeMenuOpen = false; onRequestCustomSnooze() })
                    }
                }
                Spacer(modifier = Modifier.size(8.dp))
            }

            if (item.isRepeating && !item.completed) {
                ClayButtonContainer(
                    tone = ClayTone.SOFT,
                    cornerRadius = 11.dp,
                    enforceMinTouchTarget = false,
                    modifier = Modifier.testTag("reminder_pause_${item.id}"),
                    onClick = onTogglePause
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (item.isPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                            contentDescription = if (item.isPaused) "Resume repeating reminder" else "Pause repeating reminder",
                            tint = palette.tealAccentText,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (item.isPaused) "Resume" else "Pause",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.tealAccentText
                        )
                    }
                }
                Spacer(modifier = Modifier.size(8.dp))
            }

            ClayButtonContainer(
                tone = ClayTone.SOFT,
                cornerRadius = 11.dp,
                enforceMinTouchTarget = false,
                modifier = Modifier.testTag("reminder_delete_${item.id}"),
                onClick = onDelete
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete reminder", tint = palette.terracottaAccentText, modifier = Modifier.size(14.dp))
                    Text("Delete", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold), color = palette.terracottaAccentText)
                }
            }
        }
    }
}

@Composable
private fun MetaPill(
    text: String,
    tint: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null
) {
    Row(
        modifier = Modifier
            .background(tint.copy(alpha = 0.11f), RoundedCornerShape(9.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(12.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            ),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
