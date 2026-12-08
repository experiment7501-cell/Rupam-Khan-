package com.jarvis.assistant.ui.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface

private enum class ReminderTabFilter(val label: String) {
    UPCOMING("Upcoming"),
    MISSED("Missed"),
    COMPLETED("Completed"),
    ALL("All")
}

@Composable
fun RemindersSheet(
    reminders: List<ReminderItem>,
    batteryOptimizationIgnored: Boolean = true,
    onRequestBatteryUnrestricted: () -> Unit = {},
    onDismiss: () -> Unit,
    onAddReminder: (String, String) -> Unit,
    onToggleReminder: (String) -> Unit,
    onDeleteReminder: (String) -> Unit
) {
    val palette = JarvisTheme.clay
    var titleDraft by remember { mutableStateOf("") }
    var notesDraft by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(ReminderTabFilter.UPCOMING) }

    val nowMs = System.currentTimeMillis()
    val upcomingCount = reminders.count { !it.completed && ((it.dueAtMs ?: 0L) <= 0L || (it.dueAtMs ?: 0L) >= nowMs) }
    val missedCount = reminders.count { !it.completed && (it.dueAtMs ?: 0L) in 1 until nowMs }
    val completedCount = reminders.count { it.completed }

    val visible = remember(reminders, activeFilter, nowMs) {
        when (activeFilter) {
            ReminderTabFilter.UPCOMING -> reminders.filter { !it.completed && ((it.dueAtMs ?: 0L) <= 0L || (it.dueAtMs ?: 0L) >= nowMs) }
            ReminderTabFilter.MISSED -> reminders.filter { !it.completed && (it.dueAtMs ?: 0L) in 1 until nowMs }
            ReminderTabFilter.COMPLETED -> reminders.filter { it.completed }
            ReminderTabFilter.ALL -> reminders
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Reminders", style = MaterialTheme.typography.titleLarge, color = palette.ink)
                    Text(
                        text = "$upcomingCount upcoming · $completedCount completed",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Close Reminders", tint = palette.ink)
                }
            }
        }

        // Battery Optimization / Exact Alarm reliability banner matching RemindersPage.tsx
        if (!batteryOptimizationIgnored) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 18.dp)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.BatteryAlert,
                            contentDescription = null,
                            tint = palette.terracottaAccentText,
                            modifier = Modifier.size(20.dp)
                        )
                        Column {
                            Text(
                                text = "Background Alarm Reliability",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = palette.ink
                            )
                            Text(
                                text = "Allow unrestricted battery so reminders fire when screen is locked.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary
                            )
                        }
                    }
                    ClayButtonContainer(
                        modifier = Modifier.height(38.dp),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 12.dp,
                        onClick = onRequestBatteryUnrestricted
                    ) {
                        Text(
                            text = "Allow",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 20.dp)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = titleDraft,
                    onValueChange = { titleDraft = it },
                    label = { Text("What should I remind you about?") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = notesDraft,
                    onValueChange = { notesDraft = it },
                    label = { Text("Notes or repeat rule (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                ClayButtonContainer(
                    modifier = Modifier.fillMaxWidth().height(48.dp).testTag("reminder_add_button"),
                    tone = ClayTone.PRIMARY,
                    cornerRadius = 14.dp,
                    onClick = {
                        if (titleDraft.isNotBlank()) {
                            onAddReminder(titleDraft, notesDraft)
                            titleDraft = ""
                            notesDraft = ""
                        }
                    }
                ) {
                    Text("+ Schedule Reminder", style = MaterialTheme.typography.labelLarge, color = Color.White)
                }
            }
        }

        // 4 Filter Tabs matching RemindersPage.tsx (Upcoming, Missed, Completed, All)
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                ReminderTabFilter.entries.forEach { tab ->
                    val active = activeFilter == tab
                    val count = when (tab) {
                        ReminderTabFilter.UPCOMING -> upcomingCount
                        ReminderTabFilter.MISSED -> missedCount
                        ReminderTabFilter.COMPLETED -> completedCount
                        ReminderTabFilter.ALL -> reminders.size
                    }
                    ClayButtonContainer(
                        modifier = Modifier.weight(1f).height(42.dp),
                        tone = if (active) ClayTone.TEAL else ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        onClick = { activeFilter = tab }
                    ) {
                        Text(
                            text = "${tab.label} ($count)",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) Color.White else palette.ink
                        )
                    }
                }
            }
        }

        if (visible.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 20.dp)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "No ${activeFilter.label.lowercase()} reminders",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.ink
                    )
                    Text(
                        text = "Ask JARVIS by voice or schedule a reminder above.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted
                    )
                }
            }
        } else {
            items(visible, key = { it.id }) { rem ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 18.dp)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = rem.completed,
                        onCheckedChange = { onToggleReminder(rem.id) }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = rem.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.ink,
                            textDecoration = if (rem.completed) TextDecoration.LineThrough else TextDecoration.None
                        )
                        if (rem.notes.isNotBlank()) {
                            Text(rem.notes, style = MaterialTheme.typography.bodySmall, color = palette.inkMuted)
                        }
                    }
                    IconButton(onClick = { onDeleteReminder(rem.id) }) {
                        Icon(Icons.Filled.Delete, contentDescription = "Delete Reminder", tint = palette.inkMuted)
                    }
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}
