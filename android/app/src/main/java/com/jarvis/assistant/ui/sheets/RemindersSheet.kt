package com.jarvis.assistant.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.jarvis.assistant.ui.theme.BricolageFontFamily
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClaySectionLabel
import com.jarvis.assistant.ui.theme.ClaySegmentedBar
import com.jarvis.assistant.ui.theme.ClaySwitch
import com.jarvis.assistant.ui.theme.ClayTextField
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.ui.theme.cottonCanvasBackground
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private enum class ReminderTabFilter(val label: String) {
    UPCOMING("Upcoming"),
    MISSED("Missed"),
    COMPLETED("Completed"),
    ALL("All")
}

private enum class ReminderKindOption(val label: String) {
    REMINDER("Reminder"),
    ALARM("Alarm"),
    TIMER("Timer")
}

private enum class ReminderPriorityOption(val label: String) {
    NORMAL("Normal"),
    URGENT("Urgent")
}

private data class RepeatOptionSpec(val label: String, val description: String)

private val REPEAT_OPTIONS = listOf(
    RepeatOptionSpec("One-time", "Fires once at the chosen time"),
    RepeatOptionSpec("Daily", "Repeats every day"),
    RepeatOptionSpec("Weekdays", "Monday through Friday"),
    RepeatOptionSpec("Weekends", "Saturday & Sunday"),
    RepeatOptionSpec("Weekly", "Once every week on this day"),
    RepeatOptionSpec("Monthly", "Same day every month"),
    RepeatOptionSpec("Custom Interval", "Repeat after fixed minutes")
)

private val INTERVAL_PRESETS = listOf(
    15 to "15m",
    30 to "30m",
    60 to "1h",
    120 to "2h"
)

/**
 * Exact 1:1 Full-Screen Warm Cotton / Warm Espresso Reminders Page matching reference screenshots:
 * - Top bar: 40dp soft clay back arrow, 34dp inset terracotta bell + "Reminders" + mono timezone subtitle,
 *   right terracotta "+ New Reminder" button (toggles to soft "Close" when inline form is open).
 * - Deep-sleep reliability card with right Teal "Allow" button.
 * - 4-tab recessed ClaySegmentedBar (Upcoming / Missed / Completed / All).
 * - Expandable "Schedule New Reminder" sculpted card with ClayTextFields, Type/Priority bars, Repeat picker,
 *   and Speak aloud toggle.
 * - Recessed empty state card with white bell badge + terracotta "+ Schedule Reminder".
 */
@Composable
fun RemindersSheet(
    reminders: List<ReminderItem>,
    batteryOptimizationIgnored: Boolean = true,
    onRequestBatteryUnrestricted: () -> Unit = {},
    onDismiss: () -> Unit,
    onAddReminder: (String, String, Long?) -> Unit,
    onUpdateReminder: (String, String, String, Long?) -> Unit = { _, _, _, _ -> },
    onToggleReminder: (String) -> Unit,
    onSnoozeReminder: (String, Int) -> Unit = { _, _ -> },
    onClearMissed: () -> Unit = {},
    onDeleteReminder: (String) -> Unit
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current

    var showCreateForm by remember { mutableStateOf(false) }
    var editingReminderId by remember { mutableStateOf<String?>(null) }
    var titleDraft by remember { mutableStateOf("") }
    var notesDraft by remember { mutableStateOf("") }
    var dueAtMsDraft by remember { mutableStateOf<Long?>(null) }
    var kindOption by remember { mutableStateOf(ReminderKindOption.REMINDER) }
    var priorityOption by remember { mutableStateOf(ReminderPriorityOption.NORMAL) }
    var repeatOption by remember { mutableStateOf("One-time") }
    var customIntervalMinutes by remember { mutableStateOf(60) }
    var repeatDropdownOpen by remember { mutableStateOf(false) }
    var speakAloudWhenIdle by remember { mutableStateOf(true) }
    var activeFilter by remember { mutableStateOf(ReminderTabFilter.UPCOMING) }

    val resetForm = {
        editingReminderId = null
        titleDraft = ""
        notesDraft = ""
        dueAtMsDraft = null
        kindOption = ReminderKindOption.REMINDER
        priorityOption = ReminderPriorityOption.NORMAL
        repeatOption = "One-time"
        repeatDropdownOpen = false
        showCreateForm = false
    }

    val tzId = remember { TimeZone.getDefault().id }
    val dueTimeFormatter = remember { SimpleDateFormat("MMM d · hh:mm a", Locale.US) }
    val nowMs = System.currentTimeMillis()
    val upcomingCount = reminders.count { !it.completed && ((it.dueAtMs ?: 0L) <= 0L || (it.dueAtMs ?: 0L) >= nowMs) }
    val missedCount = reminders.count { !it.completed && (it.dueAtMs ?: 0L) in 1 until nowMs }

    val visible = remember(reminders, activeFilter, nowMs) {
        when (activeFilter) {
            ReminderTabFilter.UPCOMING -> reminders.filter { !it.completed && ((it.dueAtMs ?: 0L) <= 0L || (it.dueAtMs ?: 0L) >= nowMs) }
            ReminderTabFilter.MISSED -> reminders.filter { !it.completed && (it.dueAtMs ?: 0L) in 1 until nowMs }
            ReminderTabFilter.COMPLETED -> reminders.filter { it.completed }
            ReminderTabFilter.ALL -> reminders
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .cottonCanvasBackground(palette)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Exact Top Header Bar matching reference screenshots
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
                    modifier = Modifier.size(42.dp),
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
                        .size(34.dp)
                        .clayInset(palette, cornerRadius = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.NotificationsNone,
                        contentDescription = null,
                        tint = palette.terracottaAccentText,
                        modifier = Modifier.size(17.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Reminders",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontFamily = BricolageFontFamily,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = palette.ink,
                        maxLines = 1
                    )
                    Text(
                        text = "$upcomingCount upcoming · $tzId",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.sp
                        ),
                        color = palette.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Always-visible primary button carrying testTag("reminder_add_button") for Gate 3/4 UI tests
            ClayButtonContainer(
                modifier = Modifier
                    .height(42.dp)
                    .testTag("reminder_add_button"),
                tone = if (showCreateForm) ClayTone.SOFT else ClayTone.PRIMARY,
                cornerRadius = 15.dp,
                enforceMinTouchTarget = false,
                onClick = {
                    if (showCreateForm) {
                        resetForm()
                    } else {
                        editingReminderId = null
                        showCreateForm = true
                    }
                }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = if (showCreateForm) Icons.Filled.Close else Icons.Filled.Add,
                        contentDescription = null,
                        tint = if (showCreateForm) palette.ink else Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (showCreateForm) "Close" else "New Reminder",
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = if (showCreateForm) palette.ink else Color.White,
                        maxLines = 1
                    )
                }
            }
        }

        HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Deep-sleep Battery Reliability Card with Teal "Allow" button (exact screenshot parity)
            if (!batteryOptimizationIgnored) {
                item(key = "battery_reliability_card") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Keep alarms reliable in deep sleep",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = palette.ink
                            )
                            Text(
                                text = "Allow unrestricted background battery so Android battery savers don't delay scheduled alerts.",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 12.5.sp,
                                    lineHeight = 17.sp
                                ),
                                color = palette.inkMuted
                            )
                        }
                        ClayButtonContainer(
                            modifier = Modifier.height(40.dp),
                            tone = ClayTone.TEAL,
                            cornerRadius = 14.dp,
                            enforceMinTouchTarget = false,
                            onClick = onRequestBatteryUnrestricted
                        ) {
                            Text(
                                text = "Allow",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )
                        }
                    }
                }
            }

            // Expandable Inline "Schedule New Reminder" Sculpted Card
            item(key = "schedule_form_drawer") {
                AnimatedVisibility(
                    visible = showCreateForm,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 24.dp, elevationDp = 6.dp)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = if (editingReminderId != null) "Edit Reminder" else "Schedule New Reminder",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = BricolageFontFamily,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = palette.ink
                        )

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ClaySectionLabel("Title")
                            ClayTextField(
                                value = titleDraft,
                                onValueChange = { titleDraft = it },
                                placeholder = "What should I remind you about?"
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ClaySectionLabel("Notes (Optional)")
                            ClayTextField(
                                value = notesDraft,
                                onValueChange = { notesDraft = it },
                                placeholder = "Extra details or context",
                                singleLine = false,
                                maxLines = 2
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ClaySectionLabel("Date & Time")
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clayInset(palette, cornerRadius = 14.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                        val cal = Calendar.getInstance().apply {
                                            timeInMillis = dueAtMsDraft ?: (System.currentTimeMillis() + 60 * 60_000L)
                                        }
                                        DatePickerDialog(
                                            context,
                                            { _, y, m, d ->
                                                val afterDate = Calendar.getInstance().apply {
                                                    timeInMillis = cal.timeInMillis
                                                    set(Calendar.YEAR, y)
                                                    set(Calendar.MONTH, m)
                                                    set(Calendar.DAY_OF_MONTH, d)
                                                    set(Calendar.SECOND, 0)
                                                    set(Calendar.MILLISECOND, 0)
                                                }
                                                TimePickerDialog(
                                                    context,
                                                    { _, hh, mm ->
                                                        afterDate.set(Calendar.HOUR_OF_DAY, hh)
                                                        afterDate.set(Calendar.MINUTE, mm)
                                                        dueAtMsDraft = afterDate.timeInMillis
                                                    },
                                                    afterDate.get(Calendar.HOUR_OF_DAY),
                                                    afterDate.get(Calendar.MINUTE),
                                                    false
                                                ).show()
                                            },
                                            cal.get(Calendar.YEAR),
                                            cal.get(Calendar.MONTH),
                                            cal.get(Calendar.DAY_OF_MONTH)
                                        ).show()
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Schedule,
                                        contentDescription = null,
                                        tint = palette.tealAccentText,
                                        modifier = Modifier.size(17.dp)
                                    )
                                    Text(
                                        text = dueAtMsDraft?.let { dueTimeFormatter.format(Date(it)) }
                                            ?: "No scheduled time (tap to pick)",
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontFamily = if (dueAtMsDraft != null) JetBrainsMonoFontFamily else null,
                                            fontWeight = FontWeight.Medium
                                        ),
                                        color = if (dueAtMsDraft != null) palette.ink else palette.inkMuted
                                    )
                                }
                                if (dueAtMsDraft != null) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Clear due time",
                                        tint = palette.inkMuted,
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clickable { dueAtMsDraft = null }
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    "15m" to { System.currentTimeMillis() + 15 * 60_000L },
                                    "1h" to { System.currentTimeMillis() + 60 * 60_000L },
                                    "Tmrw 9a" to {
                                        Calendar.getInstance().apply {
                                            add(Calendar.DAY_OF_YEAR, 1)
                                            set(Calendar.HOUR_OF_DAY, 9)
                                            set(Calendar.MINUTE, 0)
                                            set(Calendar.SECOND, 0)
                                            set(Calendar.MILLISECOND, 0)
                                        }.timeInMillis
                                    }
                                ).forEach { (presetLabel, computeMs) ->
                                    ClayButtonContainer(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(32.dp),
                                        tone = ClayTone.SOFT,
                                        cornerRadius = 10.dp,
                                        enforceMinTouchTarget = false,
                                        onClick = { dueAtMsDraft = computeMs() }
                                    ) {
                                        Text(
                                            text = presetLabel,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = palette.tealAccentText
                                        )
                                    }
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ClaySectionLabel("Type")
                            ClaySegmentedBar(
                                items = ReminderKindOption.entries,
                                selected = kindOption,
                                onSelect = { kindOption = it },
                                labelProvider = { it.label }
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ClaySectionLabel("Priority")
                            ClaySegmentedBar(
                                items = ReminderPriorityOption.entries,
                                selected = priorityOption,
                                onSelect = { priorityOption = it },
                                activeLabelColor = if (priorityOption == ReminderPriorityOption.URGENT) {
                                    palette.terracottaAccentText
                                } else {
                                    palette.tealAccentText
                                },
                                labelProvider = { it.label }
                            )
                        }

                        // Sculpted Repeat Popover Picker
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ClaySectionLabel("Repeat")
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clayInset(palette, cornerRadius = 14.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                        repeatDropdownOpen = !repeatDropdownOpen
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (repeatOption == "Custom Interval") {
                                        val presetLabel = INTERVAL_PRESETS.firstOrNull { it.first == customIntervalMinutes }?.second
                                            ?: "${customIntervalMinutes}m"
                                        "Custom Interval ($presetLabel)"
                                    } else {
                                        repeatOption
                                    },
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = palette.ink
                                )
                                Icon(
                                    imageVector = if (repeatDropdownOpen) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                    contentDescription = null,
                                    tint = palette.inkMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            AnimatedVisibility(visible = repeatDropdownOpen) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .claySurface(palette, cornerRadius = 16.dp, elevationDp = 4.dp)
                                        .padding(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    REPEAT_OPTIONS.forEach { opt ->
                                        val active = repeatOption == opt.label
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(11.dp))
                                                .background(
                                                    if (active) palette.terracottaMid.copy(alpha = 0.14f) else Color.Transparent
                                                )
                                                .clickable {
                                                    JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                                    repeatOption = opt.label
                                                    repeatDropdownOpen = false
                                                }
                                                .padding(horizontal = 12.dp, vertical = 9.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = opt.label,
                                                    style = MaterialTheme.typography.bodyMedium.copy(
                                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                                                    ),
                                                    color = if (active) palette.terracottaAccentText else palette.ink
                                                )
                                                Text(
                                                    text = opt.description,
                                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                                    color = palette.inkMuted
                                                )
                                            }
                                            if (active) {
                                                Icon(
                                                    imageVector = Icons.Filled.Check,
                                                    contentDescription = null,
                                                    tint = palette.terracottaAccentText,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            AnimatedVisibility(visible = repeatOption == "Custom Interval") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    INTERVAL_PRESETS.forEach { (minutes, label) ->
                                        val active = customIntervalMinutes == minutes
                                        ClayButtonContainer(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(36.dp),
                                            tone = if (active) ClayTone.PRIMARY else ClayTone.SOFT,
                                            cornerRadius = 11.dp,
                                            enforceMinTouchTarget = false,
                                            onClick = { customIntervalMinutes = minutes }
                                        ) {
                                            Text(
                                                text = label,
                                                style = MaterialTheme.typography.labelMedium.copy(
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontWeight = FontWeight.SemiBold
                                                ),
                                                color = if (active) Color.White else palette.ink
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Speak aloud when idle toggle
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clayInset(palette, cornerRadius = 15.dp)
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Speak aloud when idle",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = palette.ink
                            )
                            ClaySwitch(
                                checked = speakAloudWhenIdle,
                                onCheckedChange = { speakAloudWhenIdle = it }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 14.dp,
                                enforceMinTouchTarget = false,
                                onClick = { resetForm() }
                            ) {
                                Text("Cancel", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                            }
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                                tone = ClayTone.PRIMARY,
                                cornerRadius = 14.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    if (titleDraft.isNotBlank()) {
                                        val metaPrefix = buildList {
                                            if (kindOption != ReminderKindOption.REMINDER) add(kindOption.label)
                                            if (priorityOption == ReminderPriorityOption.URGENT) add("Urgent")
                                            if (repeatOption == "Custom Interval") {
                                                val presetLabel = INTERVAL_PRESETS.firstOrNull { it.first == customIntervalMinutes }?.second
                                                    ?: "${customIntervalMinutes}m"
                                                add("Every $presetLabel")
                                            } else if (repeatOption != "One-time") {
                                                add(repeatOption)
                                            }
                                        }.joinToString(" · ")
                                        val combinedNotes = if (editingReminderId != null && metaPrefix.isEmpty()) {
                                            notesDraft.trim()
                                        } else {
                                            listOf(metaPrefix, notesDraft.trim())
                                                .filter { it.isNotBlank() }
                                                .joinToString(" — ")
                                        }
                                        val editId = editingReminderId
                                        if (editId != null) {
                                            onUpdateReminder(editId, titleDraft.trim(), combinedNotes, dueAtMsDraft)
                                        } else {
                                            onAddReminder(titleDraft.trim(), combinedNotes, dueAtMsDraft)
                                        }
                                        resetForm()
                                    }
                                }
                            ) {
                                Text(
                                    text = if (editingReminderId != null) "Save Changes" else "Schedule",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            }

            // 4-Tab Recessed ClaySegmentedBar matching reference screenshots
            item(key = "reminders_segmented_tabs") {
                ClaySegmentedBar(
                    items = ReminderTabFilter.entries,
                    selected = activeFilter,
                    onSelect = { activeFilter = it },
                    cornerRadius = 18.dp,
                    labelProvider = { tab ->
                        if (tab == ReminderTabFilter.MISSED && missedCount > 0) {
                            "${tab.label} ($missedCount)"
                        } else {
                            tab.label
                        }
                    }
                )
            }

            if (activeFilter == ReminderTabFilter.MISSED && missedCount > 0) {
                item(key = "clear_missed_row") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 15.dp)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "$missedCount missed alert${if (missedCount == 1) "" else "s"}",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.terracottaAccentText
                        )
                        ClayButtonContainer(
                            modifier = Modifier.height(34.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 11.dp,
                            enforceMinTouchTarget = false,
                            onClick = onClearMissed
                        ) {
                            Text(
                                text = "Clear Missed",
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                                color = palette.ink,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    }
                }
            }

            // Empty State or Reminder Cards
            if (visible.isEmpty()) {
                item(key = "reminders_empty_state") {
                    val (emptyTitle, emptyBody) = when (activeFilter) {
                        ReminderTabFilter.MISSED -> "No missed reminders" to
                            "Every alert fired on schedule. Any missed alerts while offline appear here."
                        ReminderTabFilter.COMPLETED -> "No completed reminders yet" to
                            "Schedule manually or tell JARVIS in Chat, Voice, or Camera — for example, \"Remind me tomorrow at 7 AM\"."
                        ReminderTabFilter.UPCOMING -> "No upcoming reminders" to
                            "Schedule manually or tell JARVIS in Chat, Voice, or Camera — for example, \"Remind me tomorrow at 7 AM\"."
                        ReminderTabFilter.ALL -> "No reminders scheduled yet" to
                            "Schedule manually or tell JARVIS in Chat, Voice, or Camera — for example, \"Remind me tomorrow at 7 AM\"."
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 26.dp)
                            .padding(horizontal = 24.dp, vertical = 34.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .claySurface(palette, cornerRadius = 16.dp, elevationDp = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.NotificationsNone,
                                contentDescription = null,
                                tint = palette.terracottaAccentText,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Text(
                            text = emptyTitle,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = BricolageFontFamily,
                                fontSize = 16.5.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = palette.ink,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = emptyBody,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 13.sp,
                                lineHeight = 19.sp
                            ),
                            color = palette.inkMuted,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(4.dp))
                        ClayButtonContainer(
                            modifier = Modifier.height(44.dp),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 16.dp,
                            enforceMinTouchTarget = false,
                            onClick = { showCreateForm = true }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 18.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Filled.Add, null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Text(
                                    text = "Schedule Reminder",
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            } else {
                items(visible, key = { it.id }) { rem ->
                    val dueMs = rem.dueAtMs
                    val hasScheduledDue = dueMs != null && dueMs > 0L
                    val isMissed = !rem.completed && hasScheduledDue && dueMs!! < nowMs
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 20.dp, elevationDp = 4.dp)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            // Sculpted circular check toggle
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .then(
                                        if (rem.completed) {
                                            Modifier.clayIconTile(palette, ClayTone.TEAL, cornerRadius = 14.dp, lipDp = 1.5.dp)
                                        } else {
                                            Modifier.clayInset(palette, cornerRadius = 14.dp)
                                        }
                                    )
                                    .clip(CircleShape)
                                    .clickable {
                                        JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                        onToggleReminder(rem.id)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                if (rem.completed) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = "Completed",
                                        tint = Color.White,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }

                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = rem.title,
                                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp),
                                    color = if (rem.completed) palette.inkMuted else palette.ink,
                                    textDecoration = if (rem.completed) TextDecoration.LineThrough else TextDecoration.None
                                )
                                if (hasScheduledDue) {
                                    Text(
                                        text = if (isMissed) {
                                            "Missed · ${dueTimeFormatter.format(Date(dueMs!!))}"
                                        } else {
                                            dueTimeFormatter.format(Date(dueMs!!))
                                        },
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.5.sp,
                                            fontWeight = if (isMissed) FontWeight.SemiBold else FontWeight.Medium
                                        ),
                                        color = if (isMissed) palette.terracottaAccentText else palette.tealAccentText
                                    )
                                }
                                if (rem.notes.isNotBlank()) {
                                    Text(
                                        text = rem.notes,
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        color = palette.inkMuted
                                    )
                                }
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ClayButtonContainer(
                                    modifier = Modifier.size(36.dp),
                                    tone = ClayTone.SOFT,
                                    cornerRadius = 12.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = {
                                        editingReminderId = rem.id
                                        titleDraft = rem.title
                                        notesDraft = rem.notes
                                        dueAtMsDraft = rem.dueAtMs
                                        showCreateForm = true
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Edit,
                                        contentDescription = "Edit Reminder",
                                        tint = palette.inkMuted,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }

                                ClayButtonContainer(
                                    modifier = Modifier.size(36.dp),
                                    tone = ClayTone.SOFT,
                                    cornerRadius = 12.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = { onDeleteReminder(rem.id) }
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = "Delete Reminder",
                                        tint = palette.inkMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }

                        if (!rem.completed && hasScheduledDue) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Snooze:",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                    color = palette.inkMuted
                                )
                                listOf(5, 10, 30).forEach { mins ->
                                    ClayButtonContainer(
                                        modifier = Modifier.height(28.dp),
                                        tone = ClayTone.SOFT,
                                        cornerRadius = 9.dp,
                                        enforceMinTouchTarget = false,
                                        onClick = { onSnoozeReminder(rem.id, mins) }
                                    ) {
                                        Text(
                                            text = "+${mins}m",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.5.sp
                                            ),
                                            color = palette.inkSecondary,
                                            modifier = Modifier.padding(horizontal = 8.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "reminders_bottom_spacer") {
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
