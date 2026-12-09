package com.jarvis.assistant.ui.sheets

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.data.MemoryItem
import com.jarvis.assistant.data.NavigationGuideItem
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClaySectionLabel
import com.jarvis.assistant.ui.theme.ClaySegmentedBar
import com.jarvis.assistant.ui.theme.ClaySheetHeader
import com.jarvis.assistant.ui.theme.ClayTextField
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface

private enum class MemorySheetTab {
    MEMORIES,
    NAVIGATION
}

@Composable
fun MemoryAndGuidesSheet(
    memories: List<MemoryItem>,
    guides: List<NavigationGuideItem>,
    onDismiss: () -> Unit,
    onAddMemory: (String, MemoryCategory, Int) -> Unit,
    onUpdateMemory: (String, String, MemoryCategory, Int) -> Unit,
    onDeleteMemory: (String) -> Unit,
    onAddGuide: (String, String, String) -> Unit,
    onDeleteGuide: (String) -> Unit
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    var activeTab by remember { mutableStateOf(MemorySheetTab.MEMORIES) }

    // Create draft state
    var factDraft by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf(MemoryCategory.FACTS) }
    var selectedImportance by remember { mutableIntStateOf(3) }

    // Search & filter state
    var searchQuery by remember { mutableStateOf("") }
    var filterCategory by remember { mutableStateOf<MemoryCategory?>(null) }

    // Edit modal state
    var editingMemory by remember { mutableStateOf<MemoryItem?>(null) }
    var editFactDraft by remember { mutableStateOf("") }
    var editCategoryDraft by remember { mutableStateOf(MemoryCategory.FACTS) }
    var editImportanceDraft by remember { mutableIntStateOf(3) }

    // Guides draft state
    var guideApp by remember { mutableStateOf("") }
    var guideTrigger by remember { mutableStateOf("") }
    var guideSteps by remember { mutableStateOf("") }

    val filteredMemories by remember(memories, searchQuery, filterCategory) {
        derivedStateOf {
            val q = searchQuery.trim().lowercase()
            memories.filter { item ->
                val catOk = filterCategory == null || item.category == filterCategory
                val queryOk = q.isEmpty() ||
                    item.fact.lowercase().contains(q) ||
                    item.category.label.lowercase().contains(q)
                catOk && queryOk
            }
        }
    }

    editingMemory?.let { target ->
        AlertDialog(
            onDismissRequest = { editingMemory = null },
            containerColor = palette.canvas,
            shape = RoundedCornerShape(26.dp),
            title = {
                Text(
                    text = "Edit Memory",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.ink
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MemoryCategory.entries.forEach { cat ->
                            val active = editCategoryDraft == cat
                            ClayButtonContainer(
                                modifier = Modifier.height(38.dp),
                                tone = if (active) ClayTone.ESPRESSO else ClayTone.SOFT,
                                cornerRadius = 12.dp,
                                enforceMinTouchTarget = false,
                                onClick = { editCategoryDraft = cat }
                            ) {
                                Text(
                                    text = cat.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) Color.White else palette.ink,
                                    modifier = Modifier.padding(horizontal = 10.dp)
                                )
                            }
                        }
                    }
                    ClayTextField(
                        value = editFactDraft,
                        onValueChange = { editFactDraft = it },
                        placeholder = "Update persistent memory...",
                        singleLine = false,
                        maxLines = 4,
                        minHeight = 64.dp
                    )
                    ImportanceSelectorRow(
                        importance = editImportanceDraft,
                        onSelect = { editImportanceDraft = it }
                    )
                }
            },
            confirmButton = {
                ClayButtonContainer(
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("memory_edit_confirm_button"),
                    tone = ClayTone.PRIMARY,
                    cornerRadius = 14.dp,
                    onClick = {
                        if (editFactDraft.isNotBlank()) {
                            onUpdateMemory(
                                target.id,
                                editFactDraft.trim(),
                                editCategoryDraft,
                                editImportanceDraft
                            )
                            editingMemory = null
                        }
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
                    modifier = Modifier.height(48.dp),
                    tone = ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    onClick = { editingMemory = null }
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

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("memory_lazy_list"),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            ClaySheetHeader(
                title = "Memory Bank & Guides",
                subtitle = "Smart Recall Top-K active · ${memories.size} memories · ${guides.size} guides",
                onDismiss = onDismiss
            )
        }

        // Recessed 2-Tab Segmented Switcher matching MemoryBankCard.tsx
        item {
            ClaySegmentedBar(
                items = MemorySheetTab.entries,
                selected = activeTab,
                onSelect = { activeTab = it },
                activeLabelColor = if (activeTab == MemorySheetTab.MEMORIES) {
                    palette.terracottaAccentText
                } else {
                    palette.tealAccentText
                },
                labelProvider = { tab ->
                    when (tab) {
                        MemorySheetTab.MEMORIES -> "Memories (${memories.size})"
                        MemorySheetTab.NAVIGATION -> "Navigation (${guides.size})"
                    }
                },
                leadingIcon = { tab, _ ->
                    when (tab) {
                        MemorySheetTab.MEMORIES -> Icon(
                            imageVector = Icons.Outlined.Psychology,
                            contentDescription = null,
                            tint = palette.terracottaAccentText,
                            modifier = Modifier.size(14.dp)
                        )
                        MemorySheetTab.NAVIGATION -> Icon(
                            imageVector = Icons.Filled.Explore,
                            contentDescription = null,
                            tint = palette.tealAccentText,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            )
        }

        if (activeTab == MemorySheetTab.MEMORIES) {
            // Add New Memory Input Card
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ClaySectionLabel(text = "New Persistent Memory")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MemoryCategory.entries.forEach { cat ->
                            val active = selectedCategory == cat
                            ClayButtonContainer(
                                modifier = Modifier.height(38.dp),
                                tone = if (active) ClayTone.ESPRESSO else ClayTone.SOFT,
                                cornerRadius = 12.dp,
                                enforceMinTouchTarget = false,
                                onClick = { selectedCategory = cat }
                            ) {
                                Text(
                                    text = cat.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) Color.White else palette.ink,
                                    modifier = Modifier.padding(horizontal = 12.dp)
                                )
                            }
                        }
                    }
                    ClayTextField(
                        value = factDraft,
                        onValueChange = { factDraft = it },
                        placeholder = memoryPlaceholderFor(selectedCategory),
                        inputTestTag = "memory_draft_input",
                        singleLine = false,
                        maxLines = 3,
                        minHeight = 62.dp
                    )
                }
            }

            // Recall Priority & Save Action Card (separate compact item for reliable scroll-into-view)
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ImportanceSelectorRow(
                        importance = selectedImportance,
                        onSelect = { selectedImportance = it }
                    )
                    ClayButtonContainer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("memory_save_button"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 15.dp,
                        onClick = {
                            if (factDraft.isNotBlank()) {
                                onAddMemory(factDraft.trim(), selectedCategory, selectedImportance)
                                factDraft = ""
                                selectedImportance = 3
                            }
                        }
                    ) {
                        Text(
                            text = "Save Memory",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White
                        )
                    }
                }
            }

            // Search + Category Filter Strip
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClayTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = "Search memories...",
                        inputTestTag = "memory_search_input",
                        singleLine = true,
                        leading = {
                            Icon(
                                imageVector = Icons.Filled.Search,
                                contentDescription = null,
                                tint = palette.inkMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier.height(38.dp),
                            tone = if (filterCategory == null) ClayTone.TEAL else ClayTone.SOFT,
                            cornerRadius = 12.dp,
                            enforceMinTouchTarget = false,
                            onClick = { filterCategory = null }
                        ) {
                            Text(
                                text = "All (${memories.size})",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (filterCategory == null) Color.White else palette.ink,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                        MemoryCategory.entries.forEach { cat ->
                            val active = filterCategory == cat
                            val count = memories.count { it.category == cat }
                            ClayButtonContainer(
                                modifier = Modifier.height(38.dp),
                                tone = if (active) ClayTone.TEAL else ClayTone.SOFT,
                                cornerRadius = 12.dp,
                                enforceMinTouchTarget = false,
                                onClick = { filterCategory = if (active) null else cat }
                            ) {
                                Text(
                                    text = "${cat.label} ($count)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) Color.White else palette.ink,
                                    modifier = Modifier.padding(horizontal = 12.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (filteredMemories.isEmpty()) {
                item {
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
                                imageVector = Icons.Outlined.Psychology,
                                contentDescription = null,
                                tint = palette.terracottaAccentText,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Text(
                            text = if (memories.isEmpty()) "No memories saved yet" else "No matching memories",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        Text(
                            text = if (memories.isEmpty()) {
                                "Tell JARVIS to remember preferences, facts, or routines — or add one above."
                            } else {
                                "Try a different search keyword or switch the category filter."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                items(filteredMemories, key = { it.id }) { mem ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 19.dp)
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = "${mem.category.label.uppercase()} · P${mem.importance}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = if (mem.importance >= 4) {
                                    palette.terracottaAccentText
                                } else {
                                    palette.tealAccentText
                                }
                            )
                            Text(
                                text = mem.fact,
                                style = MaterialTheme.typography.bodyLarge,
                                color = palette.ink
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ClayButtonContainer(
                                modifier = Modifier.size(36.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 11.dp,
                                enforceMinTouchTarget = false,
                                onClick = {
                                    editingMemory = mem
                                    editFactDraft = mem.fact
                                    editCategoryDraft = mem.category
                                    editImportanceDraft = mem.importance.coerceIn(1, 5)
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Edit,
                                    contentDescription = "Edit Memory",
                                    tint = palette.inkSecondary,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                            ClayButtonContainer(
                                modifier = Modifier.size(36.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 11.dp,
                                enforceMinTouchTarget = false,
                                onClick = { onDeleteMemory(mem.id) }
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Delete,
                                    contentDescription = "Delete Memory",
                                    tint = palette.inkMuted,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }
                }
            }
        } else {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 22.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ClaySectionLabel(text = "Teach App Navigation")
                    ClayTextField(
                        value = guideApp,
                        onValueChange = { guideApp = it },
                        placeholder = "App name (e.g. WhatsApp, Instagram)",
                        singleLine = true
                    )
                    ClayTextField(
                        value = guideTrigger,
                        onValueChange = { guideTrigger = it },
                        placeholder = "Task (e.g. Open Saved Reels)",
                        singleLine = true
                    )
                    ClayTextField(
                        value = guideSteps,
                        onValueChange = { guideSteps = it },
                        placeholder = "Navigation steps (one per line)",
                        singleLine = false,
                        maxLines = 4,
                        minHeight = 76.dp
                    )
                    ClayButtonContainer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        tone = ClayTone.TEAL,
                        cornerRadius = 15.dp,
                        onClick = {
                            if (guideApp.isNotBlank() && guideSteps.isNotBlank()) {
                                onAddGuide(guideApp.trim(), guideTrigger.trim(), guideSteps.trim())
                                guideApp = ""
                                guideTrigger = ""
                                guideSteps = ""
                            }
                        }
                    ) {
                        Text(
                            text = "Save Navigation Guide",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White
                        )
                    }
                }
            }

            if (guides.isEmpty()) {
                item {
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
                                imageVector = Icons.Filled.Explore,
                                contentDescription = null,
                                tint = palette.tealAccentText,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Text(
                            text = "No navigation guides yet",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        Text(
                            text = "Teach JARVIS step-by-step UI paths inside your favorite apps so screen control works reliably.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                items(guides, key = { it.id }) { guide ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySurface(palette, cornerRadius = 19.dp)
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = listOf(guide.appName, guide.trigger)
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · "),
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.ink
                            )
                            Text(
                                text = guide.steps,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary
                            )
                        }
                        ClayButtonContainer(
                            modifier = Modifier.size(36.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 11.dp,
                            enforceMinTouchTarget = false,
                            onClick = { onDeleteGuide(guide.id) }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Delete,
                                contentDescription = "Delete Guide",
                                tint = palette.inkMuted,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}

private fun memoryPlaceholderFor(category: MemoryCategory): String = when (category) {
    MemoryCategory.USER_PROFILE -> "Save a profile detail — preferred name, role, or location"
    MemoryCategory.PREFERENCES -> "Set a response style — language, tone, or formatting"
    MemoryCategory.HABITS_ROUTINES -> "Note a recurring routine, schedule, or daily workflow"
    MemoryCategory.FACTS -> "Record a key fact, project detail, or important reference"
    MemoryCategory.SAVED -> "Store a saved note, link, or quick reference for JARVIS"
    MemoryCategory.CORRECTIONS -> "Add a permanent correction JARVIS should always follow"
}

@Composable
private fun ImportanceSelectorRow(
    importance: Int,
    onSelect: (Int) -> Unit
) {
    val palette = JarvisTheme.clay
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Recall Priority",
            style = MaterialTheme.typography.labelLarge,
            color = palette.inkSecondary
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (1..5).forEach { level ->
                val active = importance == level
                ClayButtonContainer(
                    modifier = Modifier.size(width = 38.dp, height = 38.dp),
                    tone = if (active) ClayTone.PRIMARY else ClayTone.SOFT,
                    cornerRadius = 11.dp,
                    enforceMinTouchTarget = false,
                    onClick = { onSelect(level) }
                ) {
                    Text(
                        text = "$level",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (active) Color.White else palette.ink
                    )
                }
            }
        }
    }
}
