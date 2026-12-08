package com.jarvis.assistant.ui.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.data.ContactAliasRecord
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface

@Composable
fun ContactsSheet(
    contacts: List<ContactRecord>,
    aliases: List<ContactAliasRecord>,
    contactsSyncedAtMs: Long,
    onDismiss: () -> Unit,
    onSyncPhonebook: () -> Unit,
    onUnsyncPhonebook: () -> Unit,
    onAddAlias: (String, String, String) -> Unit,
    onDeleteAlias: (String) -> Unit,
    onEditContactNickname: (ContactRecord, String) -> Unit,
    onCallContact: (String) -> Unit
) {
    val palette = JarvisTheme.clay
    var search by remember { mutableStateOf("") }
    var aliasInput by remember { mutableStateOf("") }
    var targetInput by remember { mutableStateOf("") }
    var phoneInput by remember { mutableStateOf("") }

    var editingContact by remember { mutableStateOf<ContactRecord?>(null) }
    var nicknameDraft by remember { mutableStateOf("") }
    var showUnsyncConfirm by remember { mutableStateOf(false) }

    val filtered = remember(contacts, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) contacts.take(80)
        else contacts.filter {
            it.name.lowercase().contains(q) ||
                it.nickname.lowercase().contains(q) ||
                it.phone.contains(q)
        }.take(80)
    }

    // Inline Nickname Edit Dialog (Warm Cotton Clay)
    editingContact?.let { target ->
        AlertDialog(
            onDismissRequest = { editingContact = null },
            containerColor = palette.canvas,
            shape = RoundedCornerShape(26.dp),
            title = {
                Text("Spoken Nickname", style = MaterialTheme.typography.titleLarge, color = palette.ink)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Set how you refer to ${target.name} in Hindi, Bengali, or English (e.g. Mom, Ma, Baba, Bhai, Boss).",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary
                    )
                    OutlinedTextField(
                        value = nicknameDraft,
                        onValueChange = { nicknameDraft = it },
                        label = { Text("Nickname") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("contact_nickname_input")
                    )
                }
            },
            confirmButton = {
                ClayButtonContainer(
                    modifier = Modifier.height(48.dp).testTag("contact_nickname_save"),
                    tone = ClayTone.PRIMARY,
                    cornerRadius = 14.dp,
                    onClick = {
                        onEditContactNickname(target, nicknameDraft)
                        editingContact = null
                    }
                ) {
                    Text("Save", style = MaterialTheme.typography.labelLarge, color = Color.White, modifier = Modifier.padding(horizontal = 18.dp))
                }
            },
            dismissButton = {
                ClayButtonContainer(
                    modifier = Modifier.height(48.dp),
                    tone = ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    onClick = { editingContact = null }
                ) {
                    Text("Cancel", style = MaterialTheme.typography.labelLarge, color = palette.ink, modifier = Modifier.padding(horizontal = 14.dp))
                }
            }
        )
    }

    // Unsync & Wipe Confirmation Dialog
    if (showUnsyncConfirm) {
        AlertDialog(
            onDismissRequest = { showUnsyncConfirm = false },
            containerColor = palette.canvas,
            shape = RoundedCornerShape(26.dp),
            title = {
                Text("Unsync Phonebook?", style = MaterialTheme.typography.titleLarge, color = palette.ink)
            },
            text = {
                Text(
                    text = "This removes device-synced phonebook contacts from JARVIS's private local vault. Your custom spoken nicknames will stay intact.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkSecondary
                )
            },
            confirmButton = {
                ClayButtonContainer(
                    modifier = Modifier.height(48.dp).testTag("contacts_confirm_unsync"),
                    tone = ClayTone.DANGER,
                    cornerRadius = 14.dp,
                    onClick = {
                        showUnsyncConfirm = false
                        onUnsyncPhonebook()
                    }
                ) {
                    Text("Unsync & Wipe", style = MaterialTheme.typography.labelLarge, color = Color.White, modifier = Modifier.padding(horizontal = 16.dp))
                }
            },
            dismissButton = {
                ClayButtonContainer(
                    modifier = Modifier.height(48.dp),
                    tone = ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    onClick = { showUnsyncConfirm = false }
                ) {
                    Text("Keep Contacts", style = MaterialTheme.typography.labelLarge, color = palette.ink, modifier = Modifier.padding(horizontal = 14.dp))
                }
            }
        )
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
                    Text("Smart Contacts & Nicknames", style = MaterialTheme.typography.titleLarge, color = palette.ink)
                    Text(
                        text = "${contacts.size} contacts · ${aliases.size} spoken nicknames (private on-device)",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Close Contacts", tint = palette.ink)
                }
            }
        }

        // Explicit Manual Sync / Resync / Unsync Controls
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                ClayButtonContainer(
                    modifier = Modifier.weight(1f).height(48.dp).testTag("contacts_sync_button"),
                    tone = ClayTone.TEAL,
                    cornerRadius = 14.dp,
                    onClick = onSyncPhonebook
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Sync, null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Text(
                            text = if (contactsSyncedAtMs > 0L) "Resync Phonebook" else "Sync Phonebook",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White
                        )
                    }
                }
                if (contactsSyncedAtMs > 0L) {
                    ClayButtonContainer(
                        modifier = Modifier.height(48.dp).testTag("contacts_unsync_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = { showUnsyncConfirm = true }
                    ) {
                        Text("Unsync", style = MaterialTheme.typography.labelLarge, color = palette.ink, modifier = Modifier.padding(horizontal = 14.dp))
                    }
                }
            }
        }

        // Spoken Nickname / Alias Creator
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 20.dp)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Add Spoken Nickname (e.g. Mom, Bhai, Boss)", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = aliasInput,
                        onValueChange = { aliasInput = it },
                        label = { Text("Nickname") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = targetInput,
                        onValueChange = { targetInput = it },
                        label = { Text("Real Name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = phoneInput,
                        onValueChange = { phoneInput = it },
                        label = { Text("Phone (optional)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    ClayButtonContainer(
                        modifier = Modifier.size(52.dp).testTag("contacts_add_alias_button"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 15.dp,
                        onClick = {
                            if (aliasInput.isNotBlank() && targetInput.isNotBlank()) {
                                onAddAlias(aliasInput, targetInput, phoneInput)
                                aliasInput = ""
                                targetInput = ""
                                phoneInput = ""
                            }
                        }
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "Save Nickname", tint = Color.White)
                    }
                }
            }
        }

        if (aliases.isNotEmpty()) {
            item {
                Text("Saved Spoken Nicknames", style = MaterialTheme.typography.titleMedium, color = palette.ink)
            }
            items(aliases, key = { it.id }) { alias ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 18.dp)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("\"${alias.alias}\" -> ${alias.targetName}", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                        if (alias.phone.isNotBlank()) {
                            Text(alias.phone, style = MaterialTheme.typography.bodySmall, color = palette.inkMuted)
                        }
                    }
                    IconButton(onClick = { onDeleteAlias(alias.id) }) {
                        Icon(Icons.Filled.Delete, contentDescription = "Delete Nickname", tint = palette.inkMuted)
                    }
                }
            }
        }

        item {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                label = { Text("Search contacts or nicknames...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        items(filtered, key = { it.id }) { contact ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 18.dp)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Sculpted Monogram Avatar Badge
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clayInset(palette, cornerRadius = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val initials = remember(contact.name) {
                        contact.name.trim().split(Regex("\\s+"))
                            .filter { it.isNotEmpty() }
                            .take(2)
                            .joinToString("") { it.first().uppercaseChar().toString() }
                            .ifBlank { "?" }
                    }
                    Text(
                        text = initials,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.terracottaAccentText
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(contact.name, style = MaterialTheme.typography.titleMedium, color = palette.ink)
                    Text(
                        text = buildString {
                            append(contact.phone)
                            if (contact.nickname.isNotBlank()) append(" · \"${contact.nickname}\"")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (contact.nickname.isNotBlank()) palette.tealAccentText else palette.inkMuted
                    )
                }

                ClayButtonContainer(
                    modifier = Modifier.size(48.dp),
                    tone = ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    onClick = {
                        editingContact = contact
                        nicknameDraft = contact.nickname
                    }
                ) {
                    Icon(
                        Icons.Filled.Edit,
                        contentDescription = "Edit Nickname for ${contact.name}",
                        tint = palette.inkSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                ClayButtonContainer(
                    modifier = Modifier.size(48.dp),
                    tone = ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    onClick = { onCallContact(contact.phone) }
                ) {
                    Icon(
                        Icons.Filled.Call,
                        contentDescription = "Call ${contact.name}",
                        tint = palette.tealAccentText,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}
