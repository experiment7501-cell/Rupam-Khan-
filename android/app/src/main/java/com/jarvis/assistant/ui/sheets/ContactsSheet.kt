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
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Group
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
import com.jarvis.assistant.ui.theme.ClaySectionLabel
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
                aliases = aliases,
                maxResults = 80
            )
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
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "contacts_header") {
            val subtitle = if (contactsSyncedAtMs > 0L || contacts.isNotEmpty()) {
                "${contacts.size} contacts in private vault · Search by name, nickname, or phone"
            } else {
                "Private on-device vault · Sync phonebook or import .vcf / .csv"
            }
            ClaySheetHeader(
                title = "Contacts",
                subtitle = subtitle,
                onDismiss = onDismiss,
                closeContentDescription = "Close Contacts"
            )
        }

        // Inline Confirmation Banner (v87 parity — zero intrusive modal dialog)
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
                            .claySurface(palette, cornerRadius = 20.dp, elevationDp = 5.dp)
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
                                    .height(42.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 13.dp,
                                enforceMinTouchTarget = false,
                                onClick = { pendingConfirm = null }
                            ) {
                                Text("Cancel", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                            }
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .testTag("contacts_inline_confirm_action"),
                                tone = ClayTone.DANGER,
                                cornerRadius = 13.dp,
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

        // Synced vs Unsynced Hero Card (v87 parity + VCF/CSV import + + Add Contact)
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
                        text = "Contacts stay private inside JARVIS's local vault so JARVIS can dial, WhatsApp, and recognize spoken names or nicknames.",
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
                            Text("Sync Phonebook", style = MaterialTheme.typography.labelLarge, color = Color.White)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                                .testTag("contacts_import_file_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            enforceMinTouchTarget = false,
                            onClick = onImportContactsFile
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Filled.UploadFile, null, tint = palette.tealAccentText, modifier = Modifier.size(16.dp))
                                Text("Import .vcf/.csv", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = palette.ink)
                            }
                        }
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                                .testTag("contacts_add_new_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 14.dp,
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
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Filled.Add, null, tint = palette.ink, modifier = Modifier.size(16.dp))
                                Text("Add Contact", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = palette.ink)
                            }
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
                                text = "${contacts.size} entries · private local vault (voice & WhatsApp ready)",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.tealAccentText
                            )
                        }
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(36.dp)
                                .testTag("contacts_add_new_button"),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 12.dp,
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
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Filled.Add, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                Text("Add", style = MaterialTheme.typography.labelMedium, color = Color.White)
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
                                .height(42.dp)
                                .testTag("contacts_sync_button"),
                            tone = ClayTone.TEAL,
                            cornerRadius = 14.dp,
                            enforceMinTouchTarget = false,
                            onClick = onSyncPhonebook
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Filled.Sync, null, tint = Color.White, modifier = Modifier.size(15.dp))
                                Text("Resync", style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp), color = Color.White)
                            }
                        }
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .testTag("contacts_import_file_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            enforceMinTouchTarget = false,
                            onClick = onImportContactsFile
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Filled.UploadFile, null, tint = palette.tealAccentText, modifier = Modifier.size(15.dp))
                                Text("Import .vcf/.csv", style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp), color = palette.ink)
                            }
                        }
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(42.dp)
                                .testTag("contacts_unsync_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            enforceMinTouchTarget = false,
                            onClick = { pendingConfirm = ContactsInlineConfirm.UnsyncPhonebook }
                        ) {
                            Text(
                                text = "Unsync",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                color = palette.terracottaAccentText,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    }
                }
            }
        }

        // Inline Create / Edit Contact & Nickname Form (v87 full structured fields)
        item(key = "contacts_create_edit_form") {
            AnimatedVisibility(visible = showContactForm) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                        .padding(16.dp)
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
                        placeholder = "Spoken Nicknames (comma-separated: Mom, Ma, Baba)",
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

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp),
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
                                .height(44.dp)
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

        // Learned Voice Nicknames Section (v87 horizontal chips with × delete + quick add)
        item(key = "learned_nicknames_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 20.dp, elevationDp = 3.dp)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Learned Voice Nicknames (${aliases.size})",
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                            color = palette.ink
                        )
                        Text(
                            text = "Say \"Call Mom\" or \"Message Bhai\" in any language",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = palette.inkMuted
                        )
                    }
                    ClayButtonContainer(
                        modifier = Modifier.height(32.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 10.dp,
                        enforceMinTouchTarget = false,
                        onClick = { showQuickAliasForm = !showQuickAliasForm }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(Icons.Filled.Add, null, tint = palette.ink, modifier = Modifier.size(13.dp))
                            Text(
                                text = if (showQuickAliasForm) "Hide" else "Alias",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = showQuickAliasForm) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ClayTextField(
                                value = aliasInput,
                                onValueChange = { aliasInput = it },
                                placeholder = "Nickname (Mom, Dada)",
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
                                value = aliasPhoneInput,
                                onValueChange = { aliasPhoneInput = it },
                                placeholder = "Phone (optional)",
                                monospace = true,
                                modifier = Modifier.weight(1f)
                            )
                            ClayButtonContainer(
                                modifier = Modifier
                                    .size(46.dp)
                                    .testTag("contacts_add_alias_button"),
                                tone = ClayTone.TEAL,
                                cornerRadius = 14.dp,
                                onClick = {
                                    if (aliasInput.isNotBlank() && targetInput.isNotBlank()) {
                                        onAddAlias(aliasInput.trim(), targetInput.trim(), aliasPhoneInput.trim())
                                        aliasInput = ""
                                        targetInput = ""
                                        aliasPhoneInput = ""
                                    }
                                }
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = "Save Nickname", tint = Color.White)
                            }
                        }
                    }
                }

                if (aliases.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        aliases.forEach { alias ->
                            Row(
                                modifier = Modifier
                                    .claySoftSurface(palette, cornerRadius = 12.dp)
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "\"${alias.alias}\" -> ${alias.targetName}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                    color = palette.ink
                                )
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Delete nickname ${alias.alias}",
                                    tint = palette.terracottaAccentText,
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clayTactileClickable(cornerRadius = 7.dp) {
                                            pendingConfirm = ContactsInlineConfirm.DeleteAlias(alias)
                                        }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Search Field (uses Indic Phonetic ContactResolver)
        item(key = "contacts_search_field") {
            ClayTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = "Search name, nickname, phone, or phonetic (e.g. Provat)...",
                inputTestTag = "contacts_search_input",
                leading = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        tint = palette.inkMuted,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailing = if (search.isNotEmpty()) {
                    {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Clear search",
                            tint = palette.inkMuted,
                            modifier = Modifier
                                .size(18.dp)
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
                        text = "Try a different name, spoken nickname, phonetic spelling, or phone digits.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        if (displayedRows.isNotEmpty()) {
            item(key = "contacts_list_label") {
                ClaySectionLabel(
                    text = if (search.isBlank()) {
                        "All Contacts (${contacts.size})"
                    } else {
                        "Matching Contacts (${displayedRows.size})"
                    }
                )
            }
        }

        items(displayedRows, key = { it.contact.id }) { row ->
            val contact = row.contact
            val nicks = remember(contact.nickname) { contact.nicknameList() }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 20.dp, elevationDp = 4.dp)
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = contact.name,
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp),
                                color = palette.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (row.matchKind == ContactMatchKind.PHONETIC) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(palette.tealMid.copy(alpha = 0.16f))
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

                        val metaLine = listOfNotNull(
                            contact.organization.takeIf { it.isNotBlank() },
                            contact.jobTitle.takeIf { it.isNotBlank() },
                            contact.email.takeIf { it.isNotBlank() }
                        ).joinToString(" · ")
                        if (metaLine.isNotBlank()) {
                            Text(
                                text = metaLine,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                color = palette.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Terracotta spoken nickname pills (exact v87 visual polish)
                if (nicks.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        nicks.forEach { nick ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(palette.terracottaMid.copy(alpha = 0.15f))
                                    .padding(horizontal = 9.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = "\"$nick\"",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = palette.terracottaAccentText
                                )
                            }
                        }
                    }
                }

                // 4 Sculpted v87 Action Buttons: Call, WhatsApp, Edit, Delete
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp),
                        tone = ClayTone.TEAL,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = { if (contact.phone.isNotBlank()) onCallContact(contact.phone) }
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Call,
                                contentDescription = "Call ${contact.name}",
                                tint = Color.White,
                                modifier = Modifier.size(15.dp)
                            )
                            Text("Call", style = MaterialTheme.typography.labelMedium, color = Color.White)
                        }
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = { if (contact.phone.isNotBlank()) onWhatsAppContact(contact.phone) }
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ChatBubbleOutline,
                                contentDescription = "WhatsApp ${contact.name}",
                                tint = palette.tealAccentText,
                                modifier = Modifier.size(15.dp)
                            )
                            Text("WhatsApp", style = MaterialTheme.typography.labelMedium, color = palette.ink)
                        }
                    }

                    ClayButtonContainer(
                        modifier = Modifier.size(38.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = { openEditContactForm(contact) }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = "Edit ${contact.name}",
                            tint = palette.inkSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    ClayButtonContainer(
                        modifier = Modifier.size(38.dp),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = { pendingConfirm = ContactsInlineConfirm.DeleteContact(contact) }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = "Delete ${contact.name}",
                            tint = palette.terracottaAccentText,
                            modifier = Modifier.size(16.dp)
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
