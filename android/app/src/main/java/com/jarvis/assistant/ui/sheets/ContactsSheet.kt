package com.jarvis.assistant.ui.sheets

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.ContactAliasRecord
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClaySectionLabel
import com.jarvis.assistant.ui.theme.ClaySheetHeader
import com.jarvis.assistant.ui.theme.ClayTextField
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayIconTile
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
    var showAddForm by remember { mutableStateOf(true) }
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

    // Inline Nickname Edit Dialog (Sculpted Warm Cotton / Espresso Clay)
    editingContact?.let { target ->
        AlertDialog(
            onDismissRequest = { editingContact = null },
            containerColor = palette.canvas,
            shape = RoundedCornerShape(26.dp),
            title = {
                Text("Spoken Nickname", style = MaterialTheme.typography.titleLarge, color = palette.ink)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Set how you refer to ${target.name} in Hinglish, Benglish, or English (e.g. Mom, Ma, Baba, Bhai, Boss).",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary
                    )
                    ClayTextField(
                        value = nicknameDraft,
                        onValueChange = { nicknameDraft = it },
                        placeholder = "Nickname",
                        inputTestTag = "contact_nickname_input"
                    )
                }
            },
            confirmButton = {
                ClayButtonContainer(
                    modifier = Modifier
                        .height(44.dp)
                        .testTag("contact_nickname_save"),
                    tone = ClayTone.PRIMARY,
                    cornerRadius = 14.dp,
                    enforceMinTouchTarget = false,
                    onClick = {
                        onEditContactNickname(target, nicknameDraft)
                        editingContact = null
                    }
                ) {
                    Text(
                        text = "Save",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 18.dp)
                    )
                }
            },
            dismissButton = {
                ClayButtonContainer(
                    modifier = Modifier.height(44.dp),
                    tone = ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    enforceMinTouchTarget = false,
                    onClick = { editingContact = null }
                ) {
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.ink,
                        modifier = Modifier.padding(horizontal = 14.dp)
                    )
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
                    modifier = Modifier
                        .height(44.dp)
                        .testTag("contacts_confirm_unsync"),
                    tone = ClayTone.DANGER,
                    cornerRadius = 14.dp,
                    enforceMinTouchTarget = false,
                    onClick = {
                        showUnsyncConfirm = false
                        onUnsyncPhonebook()
                    }
                ) {
                    Text(
                        text = "Unsync & Wipe",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            },
            dismissButton = {
                ClayButtonContainer(
                    modifier = Modifier.height(44.dp),
                    tone = ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    enforceMinTouchTarget = false,
                    onClick = { showUnsyncConfirm = false }
                ) {
                    Text(
                        text = "Keep Contacts",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.ink,
                        modifier = Modifier.padding(horizontal = 14.dp)
                    )
                }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "contacts_header") {
            ClaySheetHeader(
                title = "Contacts",
                subtitle = "${contacts.size} contacts · ${aliases.size} spoken nicknames (on-device)",
                onDismiss = onDismiss,
                closeContentDescription = "Close Contacts"
            )
        }

        // Synced vs Unsynced Hero Card matching Images 10, 14, 33
        item(key = "contacts_sync_card") {
            if (contactsSyncedAtMs <= 0L) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clayIconTile(palette = palette, tone = ClayTone.TEAL, cornerRadius = 15.dp, lipDp = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Group,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Text(
                        text = "Sync Phone Contacts When You Choose",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                        color = palette.ink,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "Contacts stay private on your device so JARVIS can dial, message, and recognize callers.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted,
                        textAlign = TextAlign.Center
                    )
                    ClayButtonContainer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .testTag("contacts_sync_button"),
                        tone = ClayTone.TEAL,
                        cornerRadius = 15.dp,
                        onClick = onSyncPhonebook
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Filled.Sync, null, tint = Color.White, modifier = Modifier.size(17.dp))
                            Text("Sync Contacts", style = MaterialTheme.typography.labelLarge, color = Color.White)
                        }
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 15.dp,
                        enforceMinTouchTarget = false,
                        onClick = { showAddForm = !showAddForm }
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Filled.Add, null, tint = palette.ink, modifier = Modifier.size(16.dp))
                            Text(
                                text = if (showAddForm) "Hide Nickname Form" else "Add Spoken Nickname",
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.ink
                            )
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Phone Contacts Synced",
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                                color = palette.ink
                            )
                            Text(
                                text = "${contacts.size} entries ready for voice calling",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.tealAccentText
                            )
                        }
                        ClayButtonContainer(
                            modifier = Modifier.height(36.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 12.dp,
                            enforceMinTouchTarget = false,
                            onClick = { showAddForm = !showAddForm }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Filled.Add, null, tint = palette.ink, modifier = Modifier.size(14.dp))
                                Text("Add", style = MaterialTheme.typography.labelMedium, color = palette.ink)
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                                .testTag("contacts_sync_button"),
                            tone = ClayTone.TEAL,
                            cornerRadius = 14.dp,
                            enforceMinTouchTarget = false,
                            onClick = onSyncPhonebook
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Filled.Sync, null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Text("Resync Contacts", style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp), color = Color.White)
                            }
                        }
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                                .testTag("contacts_unsync_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            enforceMinTouchTarget = false,
                            onClick = { showUnsyncConfirm = true }
                        ) {
                            Text("Unsync Contacts", style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp), color = palette.ink)
                        }
                    }
                }
            }
        }

        // Sculpted Spoken Nickname / New Contact Card
        item(key = "contacts_add_alias_card") {
            AnimatedVisibility(visible = showAddForm) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 4.dp)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "New Spoken Nickname",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp),
                        color = palette.ink
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ClayTextField(
                            value = aliasInput,
                            onValueChange = { aliasInput = it },
                            placeholder = "Nickname (Mom, Bhai)",
                            modifier = Modifier.weight(1f)
                        )
                        ClayTextField(
                            value = targetInput,
                            onValueChange = { targetInput = it },
                            placeholder = "Real Name",
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClayTextField(
                            value = phoneInput,
                            onValueChange = { phoneInput = it },
                            placeholder = "Phone (optional)",
                            monospace = true,
                            modifier = Modifier.weight(1f)
                        )
                        ClayButtonContainer(
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("contacts_add_alias_button"),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 15.dp,
                            onClick = {
                                if (aliasInput.isNotBlank() && targetInput.isNotBlank()) {
                                    onAddAlias(aliasInput.trim(), targetInput.trim(), phoneInput.trim())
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
        }

        if (aliases.isNotEmpty()) {
            item(key = "saved_aliases_header") {
                ClaySectionLabel("Saved Spoken Nicknames")
            }
            items(aliases, key = { it.id }) { alias ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 18.dp, elevationDp = 3.dp)
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "\"${alias.alias}\" -> ${alias.targetName}",
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                            color = palette.ink
                        )
                        if (alias.phone.isNotBlank()) {
                            Text(
                                text = alias.phone,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = palette.inkMuted
                            )
                        }
                    }
                    ClayButtonContainer(
                        modifier = Modifier.size(36.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 11.dp,
                        enforceMinTouchTarget = false,
                        onClick = { onDeleteAlias(alias.id) }
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = "Delete Nickname", tint = palette.inkMuted, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        item(key = "contacts_search_field") {
            ClayTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = "Search contacts or nicknames...",
                leading = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        tint = palette.inkMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )
        }

        if (contacts.isNotEmpty() && filtered.isEmpty()) {
            item(key = "contacts_empty_search") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 22.dp)
                        .padding(horizontal = 20.dp, vertical = 26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .claySurface(palette, cornerRadius = 15.dp, elevationDp = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = null,
                            tint = palette.tealAccentText,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Text(
                        text = "No matching contacts",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.ink,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "Try a different name, spoken nickname, or phone digits.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        items(filtered, key = { it.id }) { contact ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 20.dp, elevationDp = 4.dp)
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clayInset(palette, cornerRadius = 21.dp),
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

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = contact.name,
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp),
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append(contact.phone)
                            if (contact.nickname.isNotBlank()) append(" · \"${contact.nickname}\"")
                        },
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.5.sp
                        ),
                        color = if (contact.nickname.isNotBlank()) palette.tealAccentText else palette.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                ClayButtonContainer(
                    modifier = Modifier.size(40.dp),
                    tone = ClayTone.SOFT,
                    cornerRadius = 13.dp,
                    enforceMinTouchTarget = false,
                    onClick = {
                        editingContact = contact
                        nicknameDraft = contact.nickname
                    }
                ) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = "Edit Nickname for ${contact.name}",
                        tint = palette.inkSecondary,
                        modifier = Modifier.size(17.dp)
                    )
                }

                ClayButtonContainer(
                    modifier = Modifier.size(40.dp),
                    tone = ClayTone.TEAL,
                    cornerRadius = 13.dp,
                    enforceMinTouchTarget = false,
                    onClick = { onCallContact(contact.phone) }
                ) {
                    Icon(
                        imageVector = Icons.Filled.Call,
                        contentDescription = "Call ${contact.name}",
                        tint = Color.White,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }

        item(key = "contacts_bottom_spacer") {
            Spacer(Modifier.height(24.dp))
        }
    }
}
