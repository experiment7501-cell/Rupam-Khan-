package com.jarvis.assistant.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.SyncDisabled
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.ContactAliasRecord
import com.jarvis.assistant.data.ContactMatchKind
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.ContactResolver
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClaySheetHeader
import com.jarvis.assistant.ui.theme.ClayTextField
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySoftSurface
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.ui.theme.clayTactileClickable

private sealed interface ContactsInlineConfirm {
    data object UnsyncPhonebook : ContactsInlineConfirm
    data class DeleteContact(val contact: ContactRecord) : ContactsInlineConfirm
    data class DeleteAlias(val alias: ContactAliasRecord) : ContactsInlineConfirm
}

private data class ContactDisplayRow(
    val contact: ContactRecord,
    val matchKind: ContactMatchKind? = null
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContactsSheet(
    contacts: List<ContactRecord>,
    aliases: List<ContactAliasRecord>,
    contactsSyncedAtMs: Long,
    onDismiss: () -> Unit,
    onSyncPhonebook: () -> Unit,
    onUnsyncPhonebook: () -> Unit,
    onImportContactsFile: () -> Unit = {},
    onAddAlias: (String, String, String) -> Unit,
    onDeleteAlias: (String) -> Unit,
    onEditContactNickname: (ContactRecord, String) -> Unit,
    onSaveLocalContact: (
        existingId: String?,
        givenName: String,
        familyName: String,
        phone: String,
        email: String,
        organization: String,
        jobTitle: String,
        nickname: String,
        notes: String
    ) -> Boolean = { _, _, _, _, _, _, _, _, _ -> false },
    onDeleteLocalContact: (String) -> Unit = {},
    onCallContact: (String) -> Unit,
    onWhatsAppContact: (String) -> Unit = {}
) {
    val palette = JarvisTheme.clay

    var search by remember { mutableStateOf("") }
    var showContactForm by remember { mutableStateOf(false) }
    var editingContactId by remember { mutableStateOf<String?>(null) }
    var givenNameDraft by remember { mutableStateOf("") }
    var familyNameDraft by remember { mutableStateOf("") }
    var phoneDraft by remember { mutableStateOf("") }
    var emailDraft by remember { mutableStateOf("") }
    var organizationDraft by remember { mutableStateOf("") }
    var jobTitleDraft by remember { mutableStateOf("") }
    var nicknamesDraft by remember { mutableStateOf("") }
    var notesDraft by remember { mutableStateOf("") }

    var showQuickAliasForm by remember { mutableStateOf(false) }
    var aliasInput by remember { mutableStateOf("") }
    var targetInput by remember { mutableStateOf("") }
    var aliasPhoneInput by remember { mutableStateOf("") }

    var pendingConfirm by remember { mutableStateOf<ContactsInlineConfirm?>(null) }

    fun resetContactForm() {
        editingContactId = null
        givenNameDraft = ""
        familyNameDraft = ""
        phoneDraft = ""
        emailDraft = ""
        organizationDraft = ""
        jobTitleDraft = ""
        nicknamesDraft = ""
        notesDraft = ""
    }

    fun openNewContactForm() {
        resetContactForm()
        showContactForm = true
    }

    fun openEditContactForm(contact: ContactRecord) {
        val parts = contact.name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        editingContactId = contact.id
        givenNameDraft = contact.givenName.ifBlank { parts.firstOrNull().orEmpty() }
        familyNameDraft = contact.familyName.ifBlank {
            if (parts.size > 1) parts.drop(1).joinToString(" ") else ""
        }
        phoneDraft = contact.phone
        emailDraft = contact.email
        organizationDraft = contact.organization
        jobTitleDraft = contact.jobTitle
        nicknamesDraft = contact.nickname
        notesDraft = contact.notes
        showContactForm = true
    }

    val displayedRows = remember(contacts, aliases, search) {
        val q = search.trim()
        if (q.isEmpty()) {
            contacts.take(120).map { ContactDisplayRow(contact = it, matchKind = null) }
        } else {
            val resolved = ContactResolver.resolve(
                query = q,
                contacts = contacts,
                aliases = aliases
            ).take(80)
            resolved.map { hit ->
                ContactDisplayRow(contact = hit.contact, matchKind = hit.matchKind)
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("contacts_lazy_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "contacts_header") {
            val subtitle = if (contactsSyncedAtMs > 0L || contacts.isNotEmpty()) {
                "${contacts.size} contact${if (contacts.size == 1) "" else "s"} synced for calls & WhatsApp"
            } else {
                "Sync phone contacts for calls & WhatsApp"
            }
            ClaySheetHeader(
                title = "Contacts",
                subtitle = subtitle,
                onDismiss = onDismiss,
                closeContentDescription = "Close Contacts"
            )
        }

        // Inline Confirmation Banner (zero intrusive modal dialog)
        item(key = "contacts_inline_confirm") {
            val confirmState = pendingConfirm
            AnimatedVisibility(visible = confirmState != null) {
                confirmState?.let { confirm ->
                    val (title, body, confirmLabel) = when (confirm) {
                        ContactsInlineConfirm.UnsyncPhonebook -> Triple(
                            "Unsync Device Phonebook?",
                            "Removes device-synced contacts from JARVIS's private local vault. Your phone's Contacts app is never modified, and manual/custom entries stay safe.",
                            "Unsync & Clear"
                        )
                        is ContactsInlineConfirm.DeleteContact -> Triple(
                            "Delete ${confirm.contact.name}?",
                            "Removes this contact from JARVIS's private local vault only (your phone's Contacts app stays untouched).",
                            "Delete"
                        )
                        is ContactsInlineConfirm.DeleteAlias -> Triple(
                            "Remove \"${confirm.alias.alias}\"?",
                            "Deletes this learned spoken nickname mapping from JARVIS.",
                            "Remove"
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 20.dp, elevationDp = 3.dp)
                            .padding(14.dp)
                            .testTag("contacts_inline_confirm_banner"),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.terracottaAccentText
                        )
                        Text(
                            text = body,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 14.dp,
                                enforceMinTouchTarget = false,
                                onClick = { pendingConfirm = null }
                            ) {
                                Text("Cancel", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                            }
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .testTag("contacts_inline_confirm_action"),
                                tone = ClayTone.DANGER,
                                cornerRadius = 14.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    when (confirm) {
                                        ContactsInlineConfirm.UnsyncPhonebook -> onUnsyncPhonebook()
                                        is ContactsInlineConfirm.DeleteContact -> onDeleteLocalContact(confirm.contact.id)
                                        is ContactsInlineConfirm.DeleteAlias -> onDeleteAlias(confirm.alias.id)
                                    }
                                    pendingConfirm = null
                                }
                            ) {
                                Text(confirmLabel, style = MaterialTheme.typography.labelLarge, color = Color.White)
                            }
                        }
                    }
                }
            }
        }

        // Synced vs Unsynced Hero Card (Exact Photo 1 liquid-glass parity — no .vcf/.csv import button)
        item(key = "contacts_sync_card") {
            if (contactsSyncedAtMs <= 0L && contacts.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 24.dp, elevationDp = 3.dp)
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clayIconTile(palette = palette, tone = ClayTone.TEAL, cornerRadius = 14.dp, lipDp = 1.4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Group,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Text(
                        text = "Sync Phone Contacts When You Choose",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                        color = palette.ink,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "Contacts stay private inside JARVIS's local vault so JARVIS can dial, WhatsApp, and recognize spoken names or nicknames.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted,
                        textAlign = TextAlign.Center
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .testTag("contacts_sync_button"),
                            tone = ClayTone.TEAL,
                            cornerRadius = 18.dp,
                            enforceMinTouchTarget = false,
                            onClick = onSyncPhonebook
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Filled.Sync, null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Text("Sync Contacts", style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), color = Color.White)
                            }
                        }
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .testTag("contacts_add_new_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 18.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                if (showContactForm && editingContactId == null) {
                                    showContactForm = false
                                } else {
                                    openNewContactForm()
                                }
                            }
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Outlined.PersonAdd, null, tint = palette.tealAccentText, modifier = Modifier.size(16.dp))
                                Text("Add Contact", style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), color = palette.ink)
                            }
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 24.dp, elevationDp = 3.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clayInset(palette, cornerRadius = 19.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Smartphone,
                                    contentDescription = null,
                                    tint = palette.tealAccentText,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Phone Contacts Synced",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = palette.ink
                                )
                                Text(
                                    text = "${contacts.size} contact${if (contacts.size == 1) "" else "s"} available",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                    color = palette.inkMuted
                                )
                            }
                        }
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(36.dp)
                                .testTag("contacts_add_new_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 16.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                if (showContactForm && editingContactId == null) {
                                    showContactForm = false
                                } else {
                                    openNewContactForm()
                                }
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PersonAdd,
                                    contentDescription = null,
                                    tint = palette.tealAccentText,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = "Add",
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                    color = palette.ink
                                )
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .testTag("contacts_sync_button"),
                            tone = ClayTone.TEAL,
                            cornerRadius = 18.dp,
                            enforceMinTouchTarget = false,
                            onClick = onSyncPhonebook
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Filled.Sync, null, tint = Color.White, modifier = Modifier.size(15.dp))
                                Text(
                                    text = "Resync Contacts",
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                                    color = Color.White
                                )
                            }
                        }
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .testTag("contacts_unsync_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 18.dp,
                            enforceMinTouchTarget = false,
                            onClick = { pendingConfirm = ContactsInlineConfirm.UnsyncPhonebook }
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.SyncDisabled,
                                    contentDescription = null,
                                    tint = palette.ink,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = "Unsync Contacts",
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                                    color = palette.ink
                                )
                            }
                        }
                    }
                }
            }
        }

        // Inline Create / Edit Contact & Spoken Nickname Form (with tucked-in Learned Voice Aliases)
        item(key = "contacts_create_edit_form") {
            AnimatedVisibility(visible = showContactForm) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                        .padding(14.dp)
                        .testTag("contacts_editor_form"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (editingContactId != null) "Edit Contact & Nicknames" else "New Contact in JARVIS Vault",
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp),
                                color = palette.ink
                            )
                            Text(
                                text = "Saved privately on this device (does not alter phone Contacts)",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                color = palette.inkMuted
                            )
                        }
                        ClayButtonContainer(
                            modifier = Modifier.size(32.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 10.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                showContactForm = false
                                resetContactForm()
                            }
                        ) {
                            Icon(Icons.Filled.Close, "Close Form", tint = palette.inkMuted, modifier = Modifier.size(16.dp))
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ClayTextField(
                            value = givenNameDraft,
                            onValueChange = { givenNameDraft = it },
                            placeholder = "First Name",
                            inputTestTag = "contact_given_name_input",
                            modifier = Modifier.weight(1f)
                        )
                        ClayTextField(
                            value = familyNameDraft,
                            onValueChange = { familyNameDraft = it },
                            placeholder = "Last Name",
                            inputTestTag = "contact_family_name_input",
                            modifier = Modifier.weight(1f)
                        )
                    }

                    ClayTextField(
                        value = phoneDraft,
                        onValueChange = { phoneDraft = it },
                        placeholder = "Phone Number (e.g. +91 98765 43210)",
                        monospace = true,
                        inputTestTag = "contact_phone_input"
                    )

                    ClayTextField(
                        value = nicknamesDraft,
                        onValueChange = { nicknamesDraft = it },
                        placeholder = "Spoken Nicknames (comma-separated: Mom, Dada, Bhai)",
                        inputTestTag = "contact_nicknames_input"
                    )

                    ClayTextField(
                        value = emailDraft,
                        onValueChange = { emailDraft = it },
                        placeholder = "Email (optional)",
                        inputTestTag = "contact_email_input"
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ClayTextField(
                            value = organizationDraft,
                            onValueChange = { organizationDraft = it },
                            placeholder = "Company / Org",
                            modifier = Modifier.weight(1f)
                        )
                        ClayTextField(
                            value = jobTitleDraft,
                            onValueChange = { jobTitleDraft = it },
                            placeholder = "Job Title",
                            modifier = Modifier.weight(1f)
                        )
                    }

                    ClayTextField(
                        value = notesDraft,
                        onValueChange = { notesDraft = it },
                        placeholder = "Notes (optional)",
                        singleLine = false,
                        maxLines = 3
                    )

                    // Tucked-in Voice Nickname Mappings section inside Add/Edit
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 16.dp)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Voice Nickname Mappings (${aliases.size})",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                color = palette.inkSecondary
                            )
                            ClayButtonContainer(
                                modifier = Modifier.height(28.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 9.dp,
                                enforceMinTouchTarget = false,
                                onClick = { showQuickAliasForm = !showQuickAliasForm }
                            ) {
                                Text(
                                    text = if (showQuickAliasForm) "Hide" else "+ Alias",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.ink,
                                    modifier = Modifier.padding(horizontal = 8.dp)
                                )
                            }
                        }

                        AnimatedVisibility(visible = showQuickAliasForm) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ClayTextField(
                                        value = aliasInput,
                                        onValueChange = { aliasInput = it },
                                        placeholder = "Nickname (Dada)",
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
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    ClayTextField(
                                        value = aliasPhoneInput,
                                        onValueChange = { aliasPhoneInput = it },
                                        placeholder = "Phone (optional)",
                                        monospace = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    ClayButtonContainer(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .testTag("contacts_add_alias_button"),
                                        tone = ClayTone.TEAL,
                                        cornerRadius = 12.dp,
                                        enforceMinTouchTarget = false,
                                        onClick = {
                                            if (aliasInput.isNotBlank() && targetInput.isNotBlank()) {
                                                onAddAlias(aliasInput.trim(), targetInput.trim(), aliasPhoneInput.trim())
                                                aliasInput = ""
                                                targetInput = ""
                                                aliasPhoneInput = ""
                                            }
                                        }
                                    ) {
                                        Icon(Icons.Filled.Add, contentDescription = "Save Nickname", tint = Color.White, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }

                        if (aliases.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                aliases.forEach { alias ->
                                    Row(
                                        modifier = Modifier
                                            .claySoftSurface(palette, cornerRadius = 10.dp)
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Text(
                                            text = "\"${alias.alias}\" -> ${alias.targetName}",
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                            color = palette.ink
                                        )
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = "Delete nickname ${alias.alias}",
                                            tint = palette.terracottaAccentText,
                                            modifier = Modifier
                                                .size(13.dp)
                                                .clayTactileClickable(cornerRadius = 6.dp) {
                                                    pendingConfirm = ContactsInlineConfirm.DeleteAlias(alias)
                                                }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                showContactForm = false
                                resetContactForm()
                            }
                        ) {
                            Text("Cancel", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                        }
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .testTag("contacts_save_form_button"),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 14.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                val saved = onSaveLocalContact(
                                    editingContactId,
                                    givenNameDraft,
                                    familyNameDraft,
                                    phoneDraft,
                                    emailDraft,
                                    organizationDraft,
                                    jobTitleDraft,
                                    nicknamesDraft,
                                    notesDraft
                                )
                                if (saved) {
                                    showContactForm = false
                                    resetContactForm()
                                }
                            }
                        ) {
                            Text(
                                text = if (editingContactId != null) "Save Changes" else "Save Contact",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }

        // Search Field (Exact Photo 1 placeholder & slim rounded pill)
        item(key = "contacts_search_field") {
            ClayTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = "Search by name, nickname, phone, or email",
                cornerRadius = 20.dp,
                minHeight = 44.dp,
                inputTestTag = "contacts_search_input",
                leading = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        tint = palette.inkMuted,
                        modifier = Modifier.size(17.dp)
                    )
                },
                trailing = if (search.isNotEmpty()) {
                    {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Clear search",
                            tint = palette.inkMuted,
                            modifier = Modifier
                                .size(17.dp)
                                .clayTactileClickable(cornerRadius = 9.dp) { search = "" }
                        )
                    }
                } else null
            )
        }

        if (contacts.isNotEmpty() && displayedRows.isEmpty()) {
            item(key = "contacts_empty_search") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 22.dp)
                        .padding(horizontal = 20.dp, vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .claySurface(palette, cornerRadius = 14.dp, elevationDp = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = null,
                            tint = palette.tealAccentText,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Text(
                        text = "No matching contacts",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.ink,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "Try a different name, spoken nickname, phonetic spelling, or phone digits.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        // Slim Single-Row Liquid-Glass Contact Cards (Exact Photo 1 visual layout)
        items(displayedRows, key = { it.contact.id }) { row ->
            val contact = row.contact
            val nicks = remember(contact.nickname) { contact.nicknameList() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 2.5.dp, lipDp = 1.0.dp)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Circular initial avatar
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clayInset(palette, cornerRadius = 20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val initial = remember(contact.name) {
                        contact.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
                    }
                    Text(
                        text = initial,
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp),
                        fontWeight = FontWeight.Bold,
                        color = palette.terracottaAccentText
                    )
                }

                // Name + inline terracotta nickname pill(s) + phone number
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = contact.name,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = palette.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        nicks.forEach { nick ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        if (palette.isDark) {
                                            palette.terracottaMid.copy(alpha = 0.20f)
                                        } else {
                                            Color(0xFFFBE9E3)
                                        }
                                    )
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "“$nick”",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = palette.terracottaAccentText
                                )
                            }
                        }
                        if (row.matchKind == ContactMatchKind.PHONETIC) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(palette.tealMid.copy(alpha = 0.14f))
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "Sound match",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = palette.tealAccentText
                                )
                            }
                        }
                    }

                    if (contact.phone.isNotBlank()) {
                        Text(
                            text = contact.phone,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.5.sp
                            ),
                            color = palette.inkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // 4 Compact 36dp Square-Pill Icon-Only Action Buttons on the Right (Call, Message, Edit, Delete)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ClayButtonContainer(
                        modifier = Modifier.size(36.dp),
                        tone = ClayTone.TEAL,
                        cornerRadius = 12.dp,
                        lipDp = 1.4.dp,
                        enforceMinTouchTarget = false,
                        onClick = { if (contact.phone.isNotBlank()) onCallContact(contact.phone) }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Call,
                            contentDescription = "Call ${contact.name}",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    ClayButtonContainer(
                        modifier = Modifier.size(36.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        lipDp = 1.4.dp,
                        enforceMinTouchTarget = false,
                        onClick = { if (contact.phone.isNotBlank()) onWhatsAppContact(contact.phone) }
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ChatBubbleOutline,
                            contentDescription = "WhatsApp ${contact.name}",
                            tint = palette.ink,
                            modifier = Modifier.size(15.dp)
                        )
                    }

                    ClayButtonContainer(
                        modifier = Modifier.size(36.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        lipDp = 1.4.dp,
                        enforceMinTouchTarget = false,
                        onClick = { openEditContactForm(contact) }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = "Edit ${contact.name}",
                            tint = palette.ink,
                            modifier = Modifier.size(15.dp)
                        )
                    }

                    ClayButtonContainer(
                        modifier = Modifier.size(36.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        lipDp = 1.4.dp,
                        enforceMinTouchTarget = false,
                        onClick = { pendingConfirm = ContactsInlineConfirm.DeleteContact(contact) }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = "Delete ${contact.name}",
                            tint = palette.ink,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }

        item(key = "contacts_bottom_spacer") {
            Spacer(Modifier.height(24.dp))
        }
    }
}
