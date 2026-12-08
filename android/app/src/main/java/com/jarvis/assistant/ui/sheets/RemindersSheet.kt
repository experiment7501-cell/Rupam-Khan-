package com.jarvis.assistant.ui.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.claySurface

@Composable
fun RemindersSheet(
    reminders: List<ReminderItem>,
    onDismiss: () -> Unit,
    onAddReminder: (String, String) -> Unit,
    onToggleReminder: (String) -> Unit,
    onDeleteReminder: (String) -> Unit
) {
    val palette = JarvisTheme.clay
    var titleDraft by remember { mutableStateOf("") }
    var notesDraft by remember { mutableStateOf("") }
    var showCompleted by remember { mutableStateOf(false) }

    val visible = remember(reminders, showCompleted) {
        reminders.filter { it.completed == showCompleted }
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
                Text("Reminders", style = MaterialTheme.typography.titleLarge, color = palette.ink)
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Close Reminders", tint = palette.ink)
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
                    label = { Text("Notes (optional)") },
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
                    Text("Add Reminder", style = MaterialTheme.typography.labelLarge, color = Color.White)
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                ClayButtonContainer(
                    modifier = Modifier.weight(1f).height(44.dp),
                    tone = if (!showCompleted) ClayTone.TEAL else ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    onClick = { showCompleted = false }
                ) {
                    Text(
                        "Pending (${reminders.count { !it.completed }})",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (!showCompleted) Color.White else palette.ink
                    )
                }
                ClayButtonContainer(
                    modifier = Modifier.weight(1f).height(44.dp),
                    tone = if (showCompleted) ClayTone.ESPRESSO else ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    onClick = { showCompleted = true }
                ) {
                    Text(
                        "Completed (${reminders.count { it.completed }})",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (showCompleted) Color.White else palette.ink
                    )
                }
            }
        }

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

        item { Spacer(Modifier.height(24.dp)) }
    }
}
