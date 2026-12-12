package com.jarvis.assistant.ui.sheets

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.ReminderEndConditionType
import com.jarvis.assistant.data.ReminderIntervalUnit
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.data.ReminderPriority
import com.jarvis.assistant.data.ReminderRepeatMode
import com.jarvis.assistant.data.ReminderSpokenMode
import com.jarvis.assistant.reminders.ReminderRecurrenceEngine
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClaySectionLabel
import com.jarvis.assistant.ui.theme.ClaySegmentedBar
import com.jarvis.assistant.ui.theme.ClaySwitch
import com.jarvis.assistant.ui.theme.ClayTextField
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.ui.theme.clayTactileClickable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Dedicated Reminders-Only Composer / Editor Card featuring:
 * - Title (inline validation) + optional Notes
 * - Separate Material 3 Date & Time selector cards + quick chips
 * - Past-Time Guard with 1-tap Shift to Tomorrow
 * - Granular Repeat (One-time, Daily, Weekly Custom S M T W T F S + live Next preview,
 *   Monthly with clamping note, Custom Interval Hours/Days/Weeks) + End Conditions
 * - Priority (Normal / Urgent + conditional DND override)
 * - Spoken Mode 3-way selector (Always Speak / Smart Quiet default / Notification Only)
 * - Lead Alert (At time / 5m before / 15m before — visual-only heads-up)
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ReminderComposerCard(
    editingItem: ReminderItem?,
    dndPolicyGranted: Boolean,
    onRequestDndSettings: () -> Unit,
    onSave: (ReminderItem) -> Unit,
    onCancel: () -> Unit,
    nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val is24Hour = remember(context) { runCatching { DateFormat.is24HourFormat(context) }.getOrDefault(false) }
    val zoneId = remember { ZoneId.systemDefault() }
    val dateDisplayFmt = remember { DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US) }

    val initialNowMs = remember(editingItem?.id) { nowProvider() }
    val defaultZdt = remember(editingItem?.id) {
        val base = editingItem?.dueAtMs?.takeIf { it > 0L } ?: (initialNowMs + 30L * 60_000L)
        Instant.ofEpochMilli(base).atZone(zoneId)
    }

    var title by remember(editingItem?.id) { mutableStateOf(editingItem?.title.orEmpty()) }
    var titleError by remember(editingItem?.id) { mutableStateOf<String?>(null) }
    var notes by remember(editingItem?.id) { mutableStateOf(editingItem?.notes.orEmpty()) }

    var selectedDate by remember(editingItem?.id) {
        val parsed = ReminderRecurrenceEngine.parseLocalDateOrNull(editingItem?.localDate)
        mutableStateOf(parsed ?: defaultZdt.toLocalDate())
    }
    var selectedTime by remember(editingItem?.id) {
        val parsed = ReminderRecurrenceEngine.parseLocalTimeOrNull(editingItem?.localTime)
        mutableStateOf(parsed ?: defaultZdt.toLocalTime().withSecond(0).withNano(0))
    }

    var repeatMode by remember(editingItem?.id) {
        mutableStateOf(editingItem?.repeatMode ?: ReminderRepeatMode.ONE_TIME)
    }
    var weekdayMask by remember(editingItem?.id) {
        val existing = editingItem?.weekdayMask ?: 0
        mutableIntStateOf(
            if (existing != 0) existing else ReminderRecurrenceEngine.dayOfWeekToBit(defaultZdt.dayOfWeek)
        )
    }
    var customIntervalValue by remember(editingItem?.id) {
        mutableIntStateOf((editingItem?.customIntervalValue ?: 2).coerceIn(1, 99))
    }
    var customIntervalUnit by remember(editingItem?.id) {
        mutableStateOf(editingItem?.customIntervalUnit ?: ReminderIntervalUnit.HOURS)
    }
    var endConditionType by remember(editingItem?.id) {
        mutableStateOf(editingItem?.endConditionType ?: ReminderEndConditionType.NONE)
    }
    var endDate by remember(editingItem?.id) {
        mutableStateOf(
            ReminderRecurrenceEngine.parseLocalDateOrNull(editingItem?.endDateIso)
                ?: selectedDate.plusMonths(1)
        )
    }
    var maxOccurrences by remember(editingItem?.id) {
        mutableIntStateOf((editingItem?.maxOccurrences ?: 5).coerceIn(1, 365))
    }

    var priority by remember(editingItem?.id) {
        mutableStateOf(editingItem?.priority ?: ReminderPriority.NORMAL)
    }
    var urgentDndOverride by remember(editingItem?.id) {
        mutableStateOf(editingItem?.urgentDndOverride ?: false)
    }
    var spokenMode by remember(editingItem?.id) {
        mutableStateOf(editingItem?.spokenMode ?: ReminderSpokenMode.SMART_QUIET)
    }
    var leadAlertMinutes by remember(editingItem?.id) {
        mutableIntStateOf(editingItem?.leadAlertMinutes ?: 0)
    }

    var showDatePicker by remember { mutableStateOf(false) }
    var showEndDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    val nowMs = nowProvider()
    val today = remember(nowMs, zoneId) { Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate() }

    val isPastOneTime = repeatMode == ReminderRepeatMode.ONE_TIME &&
        ReminderRecurrenceEngine.isPastOnSelectedDate(selectedDate, selectedTime, zoneId, nowMs)

    val nextTriggerPreview = remember(selectedDate, selectedTime, repeatMode, weekdayMask, is24Hour, nowMs) {
        ReminderRecurrenceEngine.formatNextTriggerPreview(
            localDate = selectedDate,
            localTime = selectedTime,
            zoneId = zoneId,
            repeatMode = repeatMode,
            weekdayMask = weekdayMask,
            is24Hour = is24Hour,
            nowMs = nowMs
        )
    }

    // ── Material 3 Date Picker Dialog (blocks past dates) ──
    if (showDatePicker) {
        val todayStartUtc = today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val initialSelectedUtc = selectedDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = maxOf(initialSelectedUtc, todayStartUtc),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    return utcTimeMillis >= todayStartUtc
                }
            }
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            selectedDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                        }
                        showDatePicker = false
                    }
                ) { Text("Select") }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text("Cancel") }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    // ── Material 3 End Date Picker Dialog ──
    if (showEndDatePicker) {
        val minUtc = selectedDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val initUtc = maxOf(endDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), minUtc)
        val endDateState = rememberDatePickerState(
            initialSelectedDateMillis = initUtc,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis >= minUtc
            }
        )
        DatePickerDialog(
            onDismissRequest = { showEndDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        endDateState.selectedDateMillis?.let { millis ->
                            endDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                        }
                        showEndDatePicker = false
                    }
                ) { Text("Select") }
            },
            dismissButton = {
                TextButton(onClick = { showEndDatePicker = false }) { Text("Cancel") }
            }
        ) {
            DatePicker(state = endDateState)
        }
    }

    // ── Material 3 Time Picker Dialog (Dial + Keyboard toggle) ──
    if (showTimePicker) {
        var useKeyboardInput by remember { mutableStateOf(false) }
        val timeState = rememberTimePickerState(
            initialHour = selectedTime.hour,
            initialMinute = selectedTime.minute,
            is24Hour = is24Hour
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Select Time",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    IconButton(onClick = { useKeyboardInput = !useKeyboardInput }) {
                        Icon(
                            imageVector = if (useKeyboardInput) Icons.Filled.Schedule else Icons.Filled.Keyboard,
                            contentDescription = if (useKeyboardInput) "Switch to clock dial" else "Switch to keyboard input"
                        )
                    }
                }
            },
            text = {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    if (useKeyboardInput) {
                        TimeInput(state = timeState)
                    } else {
                        TimePicker(state = timeState)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        selectedTime = LocalTime.of(timeState.hour, timeState.minute)
                        showTimePicker = false
                    }
                ) { Text("Done") }
            },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }) { Text("Cancel") }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .claySurface(palette, cornerRadius = 24.dp, elevationDp = 5.dp)
            .padding(16.dp)
            .testTag("reminder_composer_card"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (editingItem == null) "Schedule New Reminder" else "Edit Reminder",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.5.sp
                ),
                color = palette.ink
            )
            Text(
                text = nextTriggerPreview,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = palette.tealAccentText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("reminder_next_preview_text")
            )
        }

        // Title + Inline Validation
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            ClaySectionLabel(text = "Title")
            ClayTextField(
                value = title,
                onValueChange = {
                    title = it
                    if (titleError != null && it.isNotBlank()) titleError = null
                },
                placeholder = "e.g., Take evening medicine or Call Mom",
                inputTestTag = "reminder_title_input",
                singleLine = true
            )
            if (titleError != null) {
                Text(
                    text = titleError.orEmpty(),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = palette.terracottaAccentText,
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .testTag("reminder_title_error")
                )
            }
        }

        // Notes (optional)
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            ClaySectionLabel(text = "Notes (Optional · Spoken by JARVIS)")
            ClayTextField(
                value = notes,
                onValueChange = { notes = it },
                placeholder = "Short details JARVIS will mention aloud...",
                inputTestTag = "reminder_notes_input",
                singleLine = false,
                maxLines = 3,
                minHeight = 64.dp
            )
        }

        // ── Separate Date & Time Selector Cards ──
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ClaySectionLabel(text = "Date & Time")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Dedicated Date Card
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 56.dp)
                        .clayInset(palette, cornerRadius = 16.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .clayTactileClickable(cornerRadius = 16.dp, hapticStyle = HapticStyle.LIGHT) {
                            showDatePicker = true
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("reminder_date_picker_card"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.CalendarMonth,
                        contentDescription = "Choose Date",
                        tint = palette.terracottaAccentText,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = "DATE",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 9.5.sp,
                                letterSpacing = 0.8.sp
                            ),
                            color = palette.inkMuted
                        )
                        Text(
                            text = selectedDate.format(dateDisplayFmt),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.5.sp
                            ),
                            color = palette.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Dedicated Time Card
                Row(
                    modifier = Modifier
                        .weight(0.88f)
                        .defaultMinSize(minHeight = 56.dp)
                        .clayInset(palette, cornerRadius = 16.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .clayTactileClickable(cornerRadius = 16.dp, hapticStyle = HapticStyle.LIGHT) {
                            showTimePicker = true
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("reminder_time_picker_card"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.AccessTime,
                        contentDescription = "Choose Time",
                        tint = palette.tealAccentText,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = "TIME",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 9.5.sp,
                                letterSpacing = 0.8.sp
                            ),
                            color = palette.inkMuted
                        )
                        Text(
                            text = ReminderRecurrenceEngine.formatTimeDisplay(selectedTime, is24Hour),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            ),
                            color = palette.ink,
                            maxLines = 1
                        )
                    }
                }
            }

            // Quick Date Chips
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                QuickChip("Today", selectedDate == today, "reminder_quick_date_today") {
                    selectedDate = today
                }
                QuickChip("Tomorrow", selectedDate == today.plusDays(1), "reminder_quick_date_tomorrow") {
                    selectedDate = today.plusDays(1)
                }
                QuickChip("Next Week", selectedDate == today.plusWeeks(1), "reminder_quick_date_next_week") {
                    selectedDate = today.plusWeeks(1)
                }
            }

            // Quick Time Chips
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                QuickChip("+15m", false, "reminder_quick_time_15m") {
                    val target = Instant.ofEpochMilli(nowProvider() + 15L * 60_000L).atZone(zoneId)
                    selectedDate = target.toLocalDate()
                    selectedTime = target.toLocalTime().withSecond(0).withNano(0)
                }
                QuickChip("+30m", false, "reminder_quick_time_30m") {
                    val target = Instant.ofEpochMilli(nowProvider() + 30L * 60_000L).atZone(zoneId)
                    selectedDate = target.toLocalDate()
                    selectedTime = target.toLocalTime().withSecond(0).withNano(0)
                }
                QuickChip("+1h", false, "reminder_quick_time_1h") {
                    val target = Instant.ofEpochMilli(nowProvider() + 60L * 60_000L).atZone(zoneId)
                    selectedDate = target.toLocalDate()
                    selectedTime = target.toLocalTime().withSecond(0).withNano(0)
                }
                QuickChip("Evening 7 PM", selectedTime == LocalTime.of(19, 0), "reminder_quick_time_evening") {
                    selectedTime = LocalTime.of(19, 0)
                    if (ReminderRecurrenceEngine.isPastOnSelectedDate(selectedDate, selectedTime, zoneId, nowProvider())) {
                        selectedDate = today.plusDays(1)
                    }
                }
            }
        }

        // ── Past-Time Guard + 1-Tap Shift to Tomorrow ──
        AnimatedVisibility(visible = isPastOneTime) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clayInset(palette, cornerRadius = 16.dp)
                    .border(
                        width = 1.dp,
                        color = palette.terracottaAccentText.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(16.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("reminder_past_time_warning"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.WarningAmber,
                        contentDescription = "Past time warning",
                        tint = palette.terracottaAccentText,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Selected time has already passed today.",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = palette.terracottaAccentText
                    )
                }
                ClayButtonContainer(
                    tone = ClayTone.PRIMARY,
                    cornerRadius = 12.dp,
                    enforceMinTouchTarget = false,
                    modifier = Modifier.testTag("reminder_shift_tomorrow_button"),
                    onClick = { selectedDate = today.plusDays(1) }
                ) {
                    Text(
                        text = "Shift to Tomorrow",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.5.sp
                        ),
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }
        }

        // ── Granular Repeat Schedule ──
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ClaySectionLabel(
                text = "Repeat Schedule",
                trailing = {
                    Icon(
                        imageVector = Icons.Filled.Repeat,
                        contentDescription = null,
                        tint = palette.inkMuted,
                        modifier = Modifier.size(15.dp)
                    )
                }
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ReminderRepeatMode.entries.forEach { mode ->
                    val label = when (mode) {
                        ReminderRepeatMode.ONE_TIME -> "One-time"
                        ReminderRepeatMode.DAILY -> "Daily"
                        ReminderRepeatMode.WEEKLY_CUSTOM -> "Weekly (Days)"
                        ReminderRepeatMode.MONTHLY -> "Monthly"
                        ReminderRepeatMode.CUSTOM_INTERVAL -> "Custom"
                    }
                    QuickChip(
                        label = label,
                        selected = repeatMode == mode,
                        tag = "reminder_repeat_${mode.wireValue}"
                    ) {
                        repeatMode = mode
                        if (mode == ReminderRepeatMode.WEEKLY_CUSTOM && weekdayMask == 0) {
                            weekdayMask = ReminderRecurrenceEngine.dayOfWeekToBit(selectedDate.dayOfWeek)
                        }
                    }
                }
            }

            // Custom Weekly Day Picker (S M T W T F S)
            AnimatedVisibility(visible = repeatMode == ReminderRepeatMode.WEEKLY_CUSTOM) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ReminderRecurrenceEngine.UI_DISPLAY_DAYS.forEach { day ->
                            val isSelected = ReminderRecurrenceEngine.isDaySelected(weekdayMask, day)
                            val tagSuffix = ReminderRecurrenceEngine.shortThreeLetter(day).uppercase(Locale.US)
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .then(
                                        if (isSelected) {
                                            Modifier.clayIconTile(palette, ClayTone.TEAL, cornerRadius = 20.dp, lipDp = 1.5.dp)
                                        } else {
                                            Modifier.clayInset(palette, cornerRadius = 20.dp)
                                        }
                                    )
                                    .clip(CircleShape)
                                    .clayTactileClickable(cornerRadius = 20.dp, hapticStyle = HapticStyle.LIGHT) {
                                        val toggled = ReminderRecurrenceEngine.toggleDayInMask(weekdayMask, day)
                                        // Prevent deselecting the very last active day
                                        if (toggled != 0) {
                                            weekdayMask = toggled
                                        }
                                    }
                                    .semantics {
                                        contentDescription = "${day.name.lowercase().replaceFirstChar { it.uppercase() }} ${if (isSelected) "selected" else "not selected"}"
                                    }
                                    .testTag("reminder_weekday_chip_$tagSuffix"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = ReminderRecurrenceEngine.shortSingleLetter(day),
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp
                                    ),
                                    color = if (isSelected) Color.White else palette.inkSecondary
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        QuickChip(
                            label = "Weekdays",
                            selected = weekdayMask == ReminderRecurrenceEngine.WEEKDAYS_MASK,
                            tag = "reminder_preset_weekdays"
                        ) { weekdayMask = ReminderRecurrenceEngine.WEEKDAYS_MASK }
                        QuickChip(
                            label = "Weekends",
                            selected = weekdayMask == ReminderRecurrenceEngine.WEEKENDS_MASK,
                            tag = "reminder_preset_weekends"
                        ) { weekdayMask = ReminderRecurrenceEngine.WEEKENDS_MASK }
                        QuickChip(
                            label = "Every day",
                            selected = weekdayMask == ReminderRecurrenceEngine.ALL_DAYS_MASK,
                            tag = "reminder_preset_everyday"
                        ) { weekdayMask = ReminderRecurrenceEngine.ALL_DAYS_MASK }
                    }
                }
            }

            // Monthly Clamping Hint
            AnimatedVisibility(visible = repeatMode == ReminderRepeatMode.MONTHLY) {
                val dom = selectedDate.dayOfMonth
                val hint = if (dom >= 29) {
                    "Repeats on day $dom each month (automatically clamps to the last day in shorter months like Feb)."
                } else {
                    "Repeats on day $dom of every month."
                }
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = palette.inkSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }

            // Custom Interval Stepper (Every N Hours / Days / Weeks)
            AnimatedVisibility(visible = repeatMode == ReminderRepeatMode.CUSTOM_INTERVAL) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Every",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        ClayButtonContainer(
                            modifier = Modifier
                                .size(38.dp)
                                .testTag("reminder_interval_minus"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 12.dp,
                            enforceMinTouchTarget = false,
                            onClick = { if (customIntervalValue > 1) customIntervalValue-- }
                        ) {
                            Icon(Icons.Filled.Remove, contentDescription = "Decrease interval", tint = palette.ink, modifier = Modifier.size(16.dp))
                        }
                        Text(
                            text = customIntervalValue.toString(),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold
                            ),
                            color = palette.ink,
                            modifier = Modifier.testTag("reminder_interval_value")
                        )
                        ClayButtonContainer(
                            modifier = Modifier
                                .size(38.dp)
                                .testTag("reminder_interval_plus"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 12.dp,
                            enforceMinTouchTarget = false,
                            onClick = { if (customIntervalValue < 99) customIntervalValue++ }
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = "Increase interval", tint = palette.ink, modifier = Modifier.size(16.dp))
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        ClaySegmentedBar(
                            items = ReminderIntervalUnit.entries,
                            selected = customIntervalUnit,
                            onSelect = { customIntervalUnit = it },
                            modifier = Modifier.weight(1f),
                            labelProvider = { it.displayLabel }
                        )
                    }
                }
            }

            // End Conditions (visible whenever repeating)
            AnimatedVisibility(visible = repeatMode != ReminderRepeatMode.ONE_TIME) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClaySectionLabel(text = "Repeat Ends")
                    ClaySegmentedBar(
                        items = ReminderEndConditionType.entries,
                        selected = endConditionType,
                        onSelect = { endConditionType = it },
                        labelProvider = {
                            when (it) {
                                ReminderEndConditionType.NONE -> "Never"
                                ReminderEndConditionType.UNTIL_DATE -> "On Date"
                                ReminderEndConditionType.AFTER_OCCURRENCES -> "After N"
                            }
                        }
                    )
                    if (endConditionType == ReminderEndConditionType.UNTIL_DATE) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clayInset(palette, cornerRadius = 14.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clayTactileClickable(cornerRadius = 14.dp) { showEndDatePicker = true }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("End Date", style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                            Text(
                                text = endDate.format(dateDisplayFmt),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.tealAccentText
                            )
                        }
                    } else if (endConditionType == ReminderEndConditionType.AFTER_OCCURRENCES) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Stop after occurrences", style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                ClayButtonContainer(
                                    modifier = Modifier.size(34.dp),
                                    tone = ClayTone.SOFT,
                                    cornerRadius = 10.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = { if (maxOccurrences > 1) maxOccurrences-- }
                                ) {
                                    Icon(Icons.Filled.Remove, contentDescription = "Decrease occurrences", tint = palette.ink, modifier = Modifier.size(15.dp))
                                }
                                Text(
                                    text = "$maxOccurrences×",
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = palette.ink
                                )
                                ClayButtonContainer(
                                    modifier = Modifier.size(34.dp),
                                    tone = ClayTone.SOFT,
                                    cornerRadius = 10.dp,
                                    enforceMinTouchTarget = false,
                                    onClick = { if (maxOccurrences < 365) maxOccurrences++ }
                                ) {
                                    Icon(Icons.Filled.Add, contentDescription = "Increase occurrences", tint = palette.ink, modifier = Modifier.size(15.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        // ── Priority & Conditional Urgent DND Override ──
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ClaySectionLabel(text = "Priority")
            ClaySegmentedBar(
                items = ReminderPriority.entries,
                selected = priority,
                onSelect = {
                    priority = it
                    if (it != ReminderPriority.URGENT) urgentDndOverride = false
                },
                activeLabelColor = if (priority == ReminderPriority.URGENT) palette.terracottaAccentText else palette.tealAccentText,
                labelProvider = { it.displayLabel }
            )
            AnimatedVisibility(visible = priority == ReminderPriority.URGENT) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 14.dp)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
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
                            text = "Override DND for Urgent",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
                            color = palette.ink
                        )
                        Text(
                            text = if (dndPolicyGranted) {
                                "Uses alarm audio channel so JARVIS is clearly heard."
                            } else {
                                "Temporarily lifts reminder stream. Grant DND access if needed."
                            },
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = palette.inkMuted
                        )
                        if (!dndPolicyGranted && urgentDndOverride) {
                            Text(
                                text = "Open DND Access Settings →",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = palette.terracottaAccentText,
                                modifier = Modifier
                                    .padding(top = 4.dp)
                                    .clayTactileClickable(cornerRadius = 8.dp) { onRequestDndSettings() }
                            )
                        }
                    }
                    ClaySwitch(
                        checked = urgentDndOverride,
                        onCheckedChange = { urgentDndOverride = it },
                        testTag = "reminder_urgent_dnd_switch"
                    )
                }
            }
        }

        // ── Spoken Mode (JARVIS Original Voice) ──
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ClaySectionLabel(
                text = "JARVIS Spoken Mode",
                trailing = {
                    Icon(
                        imageVector = Icons.Filled.RecordVoiceOver,
                        contentDescription = null,
                        tint = palette.tealAccentText,
                        modifier = Modifier.size(15.dp)
                    )
                }
            )
            ClaySegmentedBar(
                items = ReminderSpokenMode.entries,
                selected = spokenMode,
                onSelect = { spokenMode = it },
                labelProvider = {
                    when (it) {
                        ReminderSpokenMode.ALWAYS_SPEAK -> "Always Speak"
                        ReminderSpokenMode.SMART_QUIET -> "Smart Quiet"
                        ReminderSpokenMode.NOTIFICATION_ONLY -> "Silent Only"
                    }
                }
            )
            Text(
                text = spokenMode.subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                color = palette.inkMuted,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }

        // ── Pre-Reminder Lead Alert (Gentle Visual Heads-Up Only) ──
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ClaySectionLabel(
                text = "Early Heads-Up Alert",
                trailing = {
                    Icon(
                        imageVector = Icons.Filled.NotificationsActive,
                        contentDescription = null,
                        tint = palette.inkMuted,
                        modifier = Modifier.size(15.dp)
                    )
                }
            )
            val leadOptions = listOf(0 to "At time", 5 to "5m before", 15 to "15m before")
            ClaySegmentedBar(
                items = leadOptions,
                selected = leadOptions.firstOrNull { it.first == leadAlertMinutes } ?: leadOptions.first(),
                onSelect = { leadAlertMinutes = it.first },
                labelProvider = { it.second }
            )
            if (leadAlertMinutes > 0) {
                Text(
                    text = "Shows a quiet visual notification ${leadAlertMinutes}m early. JARVIS speaks at the main scheduled time.",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    color = palette.inkMuted,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        }

        // ── Action Buttons ──
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ClayButtonContainer(
                modifier = Modifier
                    .weight(0.42f)
                    .height(48.dp),
                tone = ClayTone.SOFT,
                cornerRadius = 16.dp,
                onClick = onCancel
            ) {
                Text(
                    text = "Cancel",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.inkSecondary
                )
            }

            ClayButtonContainer(
                modifier = Modifier
                    .weight(0.58f)
                    .height(48.dp)
                    .testTag("reminder_save_button"),
                tone = ClayTone.PRIMARY,
                cornerRadius = 16.dp,
                enabled = !isPastOneTime,
                hapticStyle = HapticStyle.SUCCESS,
                onClick = {
                    val cleanTitle = title.trim()
                    if (cleanTitle.isEmpty()) {
                        titleError = "Please enter a reminder title."
                        return@ClayButtonContainer
                    }
                    if (isPastOneTime) return@ClayButtonContainer

                    val occurrence = ReminderRecurrenceEngine.computeInitialOccurrence(
                        localDate = selectedDate,
                        localTime = selectedTime,
                        zoneId = zoneId,
                        repeatMode = repeatMode,
                        weekdayMask = if (repeatMode == ReminderRepeatMode.WEEKLY_CUSTOM) weekdayMask else 0,
                        nowMs = nowProvider()
                    )

                    val resolvedItem = (editingItem ?: ReminderItem(
                        id = "rem_${UUID.randomUUID().toString().take(8)}",
                        title = cleanTitle
                    )).copy(
                        title = cleanTitle,
                        notes = notes.trim(),
                        dueAtMs = occurrence.triggerEpochMs,
                        localDate = occurrence.localDateIso,
                        localTime = occurrence.localTime24,
                        zoneId = occurrence.zoneId,
                        completed = false,
                        isPaused = false,
                        isMissed = false,
                        repeatMode = repeatMode,
                        weekdayMask = if (repeatMode == ReminderRepeatMode.WEEKLY_CUSTOM) weekdayMask else 0,
                        customIntervalValue = customIntervalValue.coerceIn(1, 99),
                        customIntervalUnit = customIntervalUnit,
                        endConditionType = if (repeatMode == ReminderRepeatMode.ONE_TIME) {
                            ReminderEndConditionType.NONE
                        } else {
                            endConditionType
                        },
                        endDateIso = if (endConditionType == ReminderEndConditionType.UNTIL_DATE) {
                            ReminderRecurrenceEngine.formatLocalDateIso(endDate)
                        } else {
                            ""
                        },
                        maxOccurrences = if (endConditionType == ReminderEndConditionType.AFTER_OCCURRENCES) {
                            maxOccurrences
                        } else {
                            0
                        },
                        priority = priority,
                        urgentDndOverride = priority == ReminderPriority.URGENT && urgentDndOverride,
                        spokenMode = spokenMode,
                        leadAlertMinutes = leadAlertMinutes,
                        lastTriggeredEpochMs = 0L,
                        updatedAtMs = System.currentTimeMillis()
                    )
                    onSave(resolvedItem)
                }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (editingItem == null) "Save Reminder" else "Update Reminder",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = Color.White
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickChip(
    label: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit
) {
    val palette = JarvisTheme.clay
    Box(
        modifier = Modifier
            .defaultMinSize(minHeight = 34.dp)
            .then(
                if (selected) {
                    Modifier.clayIconTile(palette, ClayTone.TEAL, cornerRadius = 12.dp, lipDp = 1.2.dp)
                } else {
                    Modifier.clayInset(palette, cornerRadius = 12.dp)
                }
            )
            .clip(RoundedCornerShape(12.dp))
            .clayTactileClickable(cornerRadius = 12.dp, hapticStyle = HapticStyle.LIGHT, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            ),
            color = if (selected) Color.White else palette.inkSecondary
        )
    }
}
