package com.jarvis.assistant.ui.sheets

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.data.MemoryItem
import com.jarvis.assistant.data.NavigationGuideItem
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.claySurface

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
    var showGuidesTab by remember { mutableStateOf(false) }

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
                Text("Edit Memory", style = MaterialTheme.typography.titleLarge, color = palette.ink)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MemoryCategory.entries.forEach { cat ->
                            val active = editCategoryDraft == cat
                            ClayButtonContainer(
                                modifier = Modifier.height(40.dp),
                                tone = if (active) ClayTone.ESPRESSO else ClayTone.SOFT,
                                cornerRadius = 12.dp,
                                onClick = { editCategoryDraft = cat }
                            ) {
                                Text(
                                    cat.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) Color.White else palette.ink,
                                    modifier = Modifier.padding(horizontal = 10.dp)
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = editFactDraft,
                        onValueChange = { editFactDraft = it },
                        label = { Text("Memory fact") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    ImportanceSelectorRow(
                        importance = editImportanceDraft,
                        onSelect = { editImportanceDraft = it }
                    )
                }
            },
            confirmButton = {
                ClayButtonContainer(
                    modifier = Modifier.height(48.dp).testTag("memory_edit_confirm_button"),
                    tone = ClayTone.PRIMARY,
                    cornerRadius = 14.dp,
                    onClick = {
                        if (editFactDraft.isNotBlank()) {
                            onUpdateMemory(target.id, editFactDraft.trim(), editCategoryDraft, editImportanceDraft)
                            editingMemory = null
                        }
                    }
                ) {
                    Text(
                        "Save",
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
                        "Cancel",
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
                    Text("Memory Bank & Guides", style = MaterialTheme.typography.titleLarge, color = palette.ink)
                    Text(
                        text = "Smart Recall Top-K active · Auto-backed up on edits",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = palette.ink)
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                ClayButtonContainer(
                    modifier = Modifier.weight(1f).height(48.dp),
                    tone = if (!showGuidesTab) ClayTone.PRIMARY else ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    onClick = { showGuidesTab = false }
                ) {
                    Text(
                        "Memories (${memories.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (!showGuidesTab) Color.White else palette.ink
                    )
                }
                ClayButtonContainer(
                    modifier = Modifier.weight(1f).height(48.dp),
                    tone = if (showGuidesTab) ClayTone.TEAL else ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    onClick = { showGuidesTab = true }
                ) {
                    Text(
                        "App Guides (${guides.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (showGuidesTab) Color.White else palette.ink
                    )
                }
            }
        }

        if (!showGuidesTab) {
            // Add New Memory Input Card
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 20.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MemoryCategory.entries.forEach { cat ->
                            val active = selectedCategory == cat
                            ClayButtonContainer(
                                modifier = Modifier.height(40.dp),
                                tone = if (active) ClayTone.ESPRESSO else ClayTone.SOFT,
                                cornerRadius = 12.dp,
                                onClick = { selectedCategory = cat }
                            ) {
                                Text(
                                    cat.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) Color.White else palette.ink,
                                    modifier = Modifier.padding(horizontal = 12.dp)
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = factDraft,
                        onValueChange = { factDraft = it },
                        label = { Text("Add a persistent memory for JARVIS...") },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth().testTag("memory_draft_input")
                    )
                }
            }

            // Recall Priority & Save Action Card (separate compact item for reliable scroll-into-view)
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 20.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ImportanceSelectorRow(
                        importance = selectedImportance,
                        onSelect = { selectedImportance = it }
                    )
                    ClayButtonContainer(
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("memory_save_button"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 14.dp,
                        onClick = {
                            if (factDraft.isNotBlank()) {
                                onAddMemory(factDraft.trim(), selectedCategory, selectedImportance)
                                factDraft = ""
                                selectedImportance = 3
                            }
                        }
                    ) {
                        Text("Save Memory", style = MaterialTheme.typography.labelLarge, color = Color.White)
                    }
                }
            }

            // Search + Category Filter Strip
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text("Search memories...") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = palette.inkMuted) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("memory_search_input")
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier.height(40.dp),
                            tone = if (filterCategory == null) ClayTone.TEAL else ClayTone.SOFT,
                            cornerRadius = 12.dp,
                            onClick = { filterCategory = null }
                        ) {
                            Text(
                                "All (${memories.size})",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (filterCategory == null) Color.White else palette.ink,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                        MemoryCategory.entries.forEach { cat ->
                            val active = filterCategory == cat
                            val count = memories.count { it.category == cat }
                            ClayButtonContainer(
                                modifier = Modifier.height(40.dp),
                                tone = if (active) ClayTone.TEAL else ClayTone.SOFT,
                                cornerRadius = 12.dp,
                                onClick = { filterCategory = if (active) null else cat }
                            ) {
                                Text(
                                    "${cat.label} ($count)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) Color.White else palette.ink,
                                    modifier = Modifier.padding(horizontal = 12.dp)
                                )
                            }
                        }
                    }
                }
            }

            items(filteredMemories, key = { it.id }) { mem ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 18.dp)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${mem.category.label.uppercase()} · P${mem.importance}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (mem.importance >= 4) palette.terracottaAccentText else palette.tealAccentText
                        )
                        Text(mem.fact, style = MaterialTheme.typography.bodyLarge, color = palette.ink)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                editingMemory = mem
                                editFactDraft = mem.fact
                                editCategoryDraft = mem.category
                                editImportanceDraft = mem.importance.coerceIn(1, 5)
                            }
                        ) {
                            Icon(Icons.Filled.Edit, contentDescription = "Edit Memory", tint = palette.inkSecondary, modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = { onDeleteMemory(mem.id) }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete Memory", tint = palette.inkMuted, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        } else {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 20.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = guideApp,
                        onValueChange = { guideApp = it },
                        label = { Text("App Name (e.g. WhatsApp)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = guideTrigger,
                        onValueChange = { guideTrigger = it },
                        label = { Text("When I say...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = guideSteps,
                        onValueChange = { guideSteps = it },
                        label = { Text("Navigation steps for JARVIS") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    ClayButtonContainer(
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        tone = ClayTone.TEAL,
                        cornerRadius = 14.dp,
                        onClick = {
                            if (guideApp.isNotBlank() && guideSteps.isNotBlank()) {
                                onAddGuide(guideApp, guideTrigger, guideSteps)
                                guideApp = ""
                                guideTrigger = ""
                                guideSteps = ""
                            }
                        }
                    ) {
                        Text("Save Navigation Guide", style = MaterialTheme.typography.labelLarge, color = Color.White)
                    }
                }
            }

            items(guides, key = { it.id }) { guide ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySurface(palette, cornerRadius = 18.dp)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${guide.appName} · ${guide.trigger}", style = MaterialTheme.typography.titleMedium, color = palette.ink)
                        Text(guide.steps, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                    }
                    IconButton(onClick = { onDeleteGuide(guide.id) }) {
                        Icon(Icons.Filled.Delete, contentDescription = "Delete Guide", tint = palette.inkMuted)
                    }
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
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
                    modifier = Modifier.size(width = 40.dp, height = 40.dp),
                    tone = if (active) ClayTone.PRIMARY else ClayTone.SOFT,
                    cornerRadius = 11.dp,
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
