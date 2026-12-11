package com.jarvis.assistant.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.jarvis.assistant.data.ChatSessionMode
import com.jarvis.assistant.data.ChatSessionRecord
import com.jarvis.assistant.data.HistoryTimeBucket
import com.jarvis.assistant.data.LiveHubMode
import com.jarvis.assistant.data.PendingSessionDelete
import com.jarvis.assistant.data.SessionTitleGenerator
import com.jarvis.assistant.ui.theme.BricolageFontFamily
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySoftSurface
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.ui.theme.clayTactileClickable

/**
 * Gemini-style 100% Local Multi-Session History Left Slide-Out Drawer sculpted in
 * Warm Cotton (Light) & Warm Espresso (Dark) 3D Clay tokens.
 */
@Composable
fun HistoryDrawerContent(
    sessions: List<ChatSessionRecord>,
    allSessionsCount: Int,
    unpinnedCount: Int,
    pinnedCount: Int,
    activeSessionId: String?,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onNewChat: () -> Unit,
    onOpenSession: (String) -> Unit,
    onTogglePin: (String) -> Unit,
    onRenameSession: (String, String) -> Boolean,
    onDeleteSession: (String) -> Unit,
    onDeleteAllUnpinned: () -> Unit,
    onClearAllHistory: () -> Unit,
    onCloseDrawer: () -> Unit
) {
    val palette = JarvisTheme.clay
    var headerMenuExpanded by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<ChatSessionRecord?>(null) }
    var showBulkDeleteUnpinnedDialog by remember { mutableStateOf(false) }
    var showClearAllDialog by remember { mutableStateOf(false) }

    val grouped = remember(sessions) {
        SessionTitleGenerator.groupSessionsChronologically(sessions)
    }

    Column(
        modifier = Modifier
            .fillMaxHeight()
            .widthIn(min = 286.dp, max = 336.dp)
            .background(palette.canvas)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("history_drawer_root"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // ── Top Header Row ─────────────────────────────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clayIconTile(palette, tone = ClayTone.SOFT, cornerRadius = 13.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.History,
                        contentDescription = null,
                        tint = palette.terracottaAccentText,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Text(
                            text = "History",
                            fontFamily = BricolageFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            color = palette.ink
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(palette.insetTop)
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = allSessionsCount.toString(),
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp,
                                color = palette.inkSecondary
                            )
                        }
                    }
                    Text(
                        text = "100% local · offline vault",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkMuted
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Box {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .testTag("history_drawer_overflow")
                            .clayTactileClickable(cornerRadius = 24.dp) {
                                headerMenuExpanded = true
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = "History bulk actions",
                            tint = palette.inkSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    DropdownMenu(
                        expanded = headerMenuExpanded,
                        onDismissRequest = { headerMenuExpanded = false },
                        containerColor = palette.cardTop
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Delete All Unpinned ($unpinnedCount)",
                                    color = if (unpinnedCount > 0) palette.ink else palette.inkMuted,
                                    fontWeight = FontWeight.Medium
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.DeleteSweep,
                                    contentDescription = null,
                                    tint = if (unpinnedCount > 0) palette.terracottaAccentText else palette.inkMuted
                                )
                            },
                            enabled = unpinnedCount > 0,
                            onClick = {
                                headerMenuExpanded = false
                                showBulkDeleteUnpinnedDialog = true
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Clear All Chat History",
                                    color = if (allSessionsCount > 0) palette.dangerMid else palette.inkMuted,
                                    fontWeight = FontWeight.SemiBold
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.DeleteOutline,
                                    contentDescription = null,
                                    tint = if (allSessionsCount > 0) palette.dangerMid else palette.inkMuted
                                )
                            },
                            enabled = allSessionsCount > 0,
                            onClick = {
                                headerMenuExpanded = false
                                showClearAllDialog = true
                            }
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .testTag("history_drawer_close")
                        .clayTactileClickable(cornerRadius = 24.dp) {
                            onCloseDrawer()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Close history drawer",
                        tint = palette.inkSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // ── Prominent + New Chat Terracotta Clay Pill ──────────────────────
        ClayButtonContainer(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .testTag("history_new_chat_button"),
            tone = ClayTone.PRIMARY,
            cornerRadius = 18.dp,
            hapticStyle = HapticStyle.MEDIUM,
            onClick = {
                onNewChat()
                onCloseDrawer()
            }
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                    tint = Color(0xFFFFFDF9),
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "New Chat",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = Color(0xFFFFFDF9)
                )
            }
        }

        // ── Recessed Clay Search Bar ───────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clayInset(palette, cornerRadius = 16.dp, focused = searchQuery.isNotBlank())
                .padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = "Search chat history",
                tint = palette.inkMuted,
                modifier = Modifier.size(18.dp)
            )
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (searchQuery.isEmpty()) {
                    Text(
                        text = "Search chats & messages...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.ink),
                    cursorBrush = SolidColor(palette.terracottaMid),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("history_search_input")
                )
            }
            if (searchQuery.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .testTag("history_search_clear")
                        .clayTactileClickable(cornerRadius = 16.dp) {
                            onSearchQueryChange("")
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Clear search",
                        tint = palette.inkSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        // ── Chronological Session List or Empty State ──────────────────────
        if (grouped.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                if (searchQuery.isNotBlank()) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySoftSurface(palette, cornerRadius = 22.dp)
                            .padding(20.dp)
                            .testTag("history_search_empty")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SearchOff,
                            contentDescription = null,
                            tint = palette.inkMuted,
                            modifier = Modifier.size(30.dp)
                        )
                        Text(
                            text = "No matching conversations found",
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.ink,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Try a different keyword or clear the search filter.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted,
                            textAlign = TextAlign.Center
                        )
                        ClayButtonContainer(
                            modifier = Modifier.height(40.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 14.dp,
                            enforceMinTouchTarget = false,
                            onClick = { onSearchQueryChange("") }
                        ) {
                            Text(
                                text = "Clear search",
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.terracottaAccentText,
                                modifier = Modifier.padding(horizontal = 14.dp)
                            )
                        }
                    }
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySoftSurface(palette, cornerRadius = 22.dp)
                            .padding(22.dp)
                            .testTag("history_empty_state")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.History,
                            contentDescription = null,
                            tint = palette.terracottaAccentText.copy(alpha = 0.7f),
                            modifier = Modifier.size(32.dp)
                        )
                        Text(
                            text = "No conversations yet",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.ink,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Start a chat, voice talk, or live camera session — JARVIS keeps your threads neatly organized right on this device.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("history_sessions_list"),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                grouped.forEach { (bucket, itemsInBucket) ->
                    item(key = "header_${bucket.name}") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp, bottom = 2.dp, start = 4.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (bucket == HistoryTimeBucket.PINNED) {
                                Icon(
                                    imageVector = Icons.Filled.PushPin,
                                    contentDescription = null,
                                    tint = palette.terracottaAccentText,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                            Text(
                                text = bucket.label.uppercase(),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.9.sp,
                                    fontSize = 10.5.sp
                                ),
                                color = if (bucket == HistoryTimeBucket.PINNED) {
                                    palette.terracottaAccentText
                                } else {
                                    palette.inkMuted
                                }
                            )
                        }
                    }

                    items(
                        items = itemsInBucket,
                        key = { it.id }
                    ) { session ->
                        HistorySessionCard(
                            session = session,
                            isActive = session.id == activeSessionId,
                            onOpen = {
                                onOpenSession(session.id)
                                onCloseDrawer()
                            },
                            onTogglePin = { onTogglePin(session.id) },
                            onRequestRename = { renameTarget = session },
                            onDelete = { onDeleteSession(session.id) }
                        )
                    }
                }
            }
        }
    }

    // ── Modals ─────────────────────────────────────────────────────────────
    renameTarget?.let { target ->
        RenameSessionClayDialog(
            session = target,
            onDismiss = { renameTarget = null },
            onConfirmRename = { newTitle ->
                if (onRenameSession(target.id, newTitle)) {
                    renameTarget = null
                }
            }
        )
    }

    if (showBulkDeleteUnpinnedDialog) {
        BulkDeleteUnpinnedClayDialog(
            unpinnedCount = unpinnedCount,
            pinnedCount = pinnedCount,
            onDismiss = { showBulkDeleteUnpinnedDialog = false },
            onConfirm = {
                showBulkDeleteUnpinnedDialog = false
                onDeleteAllUnpinned()
            }
        )
    }

    if (showClearAllDialog) {
        ClearAllHistoryClayDialog(
            totalCount = allSessionsCount,
            onDismiss = { showClearAllDialog = false },
            onConfirm = {
                showClearAllDialog = false
                onClearAllHistory()
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun HistorySessionCard(
    session: ChatSessionRecord,
    isActive: Boolean,
    onOpen: () -> Unit,
    onTogglePin: () -> Unit,
    onRequestRename: () -> Unit,
    onDelete: () -> Unit
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    var menuExpanded by remember { mutableStateOf(false) }

    val displayTitle = remember(
        session.id,
        session.title,
        session.isTitleCustom,
        session.isDailyLiveHub,
        session.dayKey
    ) {
        if (session.isDailyLiveHub && !session.isTitleCustom && session.dayKey.isNotBlank()) {
            SessionTitleGenerator.formatDailyHubDisplayTitle(session.dayKey)
        } else {
            session.title
        }
    }

    val relativeTime = remember(session.updatedAtMs) {
        SessionTitleGenerator.formatRelativeTimestamp(session.updatedAtMs)
    }

    val modeIcon = when {
        session.isDailyLiveHub && session.hubModesUsed.contains(LiveHubMode.CAMERA) -> Icons.Outlined.PhotoCamera
        session.isDailyLiveHub -> Icons.Outlined.Call
        session.mode == ChatSessionMode.VOICE -> Icons.Outlined.Mic
        session.mode == ChatSessionMode.LIVE_CALL -> Icons.Outlined.Call
        session.mode == ChatSessionMode.LIVE_VISION -> Icons.Outlined.PhotoCamera
        else -> Icons.Outlined.ChatBubbleOutline
    }

    val previewText = if (session.isDailyLiveHub) {
        session.hubSummaryPreview.ifBlank { session.lastMessagePreview.ifBlank { "Daily Live Hub" } }
    } else {
        session.lastMessagePreview.ifBlank { session.mode.label }
    }

    val cardShape = RoundedCornerShape(18.dp)
    val baseModifier = if (isActive) {
        Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(palette.terracottaMid.copy(alpha = if (palette.isDark) 0.20f else 0.12f))
            .border(1.4.dp, palette.terracottaMid.copy(alpha = 0.65f), cardShape)
    } else {
        Modifier
            .fillMaxWidth()
            .claySurface(palette, cornerRadius = 18.dp)
    }

    Row(
        modifier = baseModifier
            .clip(cardShape)
            .combinedClickable(
                onClick = {
                    JarvisHaptics.perform(context, HapticStyle.LIGHT)
                    onOpen()
                },
                onLongClick = {
                    JarvisHaptics.perform(context, HapticStyle.MEDIUM)
                    menuExpanded = true
                }
            )
            .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp)
            .testTag("history_session_card_${session.id}")
            .semantics {
                contentDescription = "$displayTitle, ${if (session.isDailyLiveHub) "Daily Live Hub" else session.mode.label}, $relativeTime"
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Mode badge icon
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(
                    when {
                        isActive -> palette.terracottaMid.copy(alpha = 0.22f)
                        session.isDailyLiveHub -> palette.tealMid.copy(alpha = 0.14f)
                        else -> palette.insetTop
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = modeIcon,
                contentDescription = if (session.isDailyLiveHub) "Daily Live Hub" else session.mode.label,
                tint = when {
                    isActive -> palette.terracottaAccentText
                    session.isDailyLiveHub -> palette.tealAccentText
                    session.mode == ChatSessionMode.LIVE_CALL -> palette.tealAccentText
                    session.mode == ChatSessionMode.LIVE_VISION -> palette.terracottaAccentText
                    else -> palette.inkSecondary
                },
                modifier = Modifier.size(17.dp)
            )
        }

        // Title + 1-line preview + relative timestamp + Daily Hub mode pills
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 13.8.sp,
                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold
                    ),
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (session.isDailyLiveHub && session.hubSessionCount > 0) {
                    Text(
                        text = "${session.hubSessionCount}×",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.tealAccentText,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(palette.tealMid.copy(alpha = 0.14f))
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                            .testTag("history_hub_count_${session.id}")
                    )
                }
                if (session.isPinned) {
                    Icon(
                        imageVector = Icons.Filled.PushPin,
                        contentDescription = "Pinned",
                        tint = palette.terracottaAccentText,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = previewText,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.8.sp),
                    color = palette.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (relativeTime.isNotBlank()) {
                    Text(
                        text = relativeTime,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = palette.inkMuted,
                        maxLines = 1
                    )
                }
            }

            if (session.isDailyLiveHub && session.hubModesUsed.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    session.hubModesUsed.forEach { mode ->
                        val pillTint = when (mode) {
                            LiveHubMode.VOICE -> palette.tealAccentText
                            LiveHubMode.CAMERA -> palette.terracottaAccentText
                            LiveHubMode.SCREEN -> palette.inkSecondary
                        }
                        Text(
                            text = mode.shortLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = pillTint,
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(palette.insetTop)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }

        // Trailing Overflow ⋮ menu
        Box {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .testTag("history_item_menu_${session.id}")
                    .clayTactileClickable(cornerRadius = 22.dp) {
                        menuExpanded = true
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = "Chat actions for ${session.title}",
                    tint = palette.inkMuted,
                    modifier = Modifier.size(18.dp)
                )
            }

            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = palette.cardTop
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (session.isPinned) "Unpin" else "Pin to top",
                            color = palette.ink
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (session.isPinned) Icons.Outlined.PushPin else Icons.Filled.PushPin,
                            contentDescription = null,
                            tint = palette.terracottaAccentText
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onTogglePin()
                    }
                )
                DropdownMenuItem(
                    text = { Text(text = "Rename", color = palette.ink) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = null,
                            tint = palette.inkSecondary
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onRequestRename()
                    }
                )
                HorizontalDivider(thickness = 0.6.dp, color = palette.divider)
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "Delete",
                            color = palette.dangerMid,
                            fontWeight = FontWeight.SemiBold
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = null,
                            tint = palette.dangerMid
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onDelete()
                    }
                )
            }
        }
    }
}

/**
 * Floating 4-second Undo Snackbar sculpted in Warm Espresso / Warm Cotton Clay,
 * anchored cleanly above the bottom dock when a single session is soft-deleted.
 */
@Composable
fun UndoDeleteSessionBanner(
    pendingDelete: PendingSessionDelete?,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = JarvisTheme.clay
    AnimatedVisibility(
        visible = pendingDelete != null,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
        modifier = modifier
    ) {
        val target = pendingDelete ?: return@AnimatedVisibility
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .padding(horizontal = 16.dp)
                .claySurface(palette, cornerRadius = 20.dp)
                .border(
                    width = 1.dp,
                    color = palette.terracottaMid.copy(alpha = 0.35f),
                    shape = RoundedCornerShape(20.dp)
                )
                .padding(start = 15.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
                .testTag("history_undo_banner"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.DeleteOutline,
                contentDescription = null,
                tint = palette.terracottaAccentText,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "Deleted \"${target.session.title}\"",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            ClayButtonContainer(
                modifier = Modifier
                    .height(40.dp)
                    .testTag("history_undo_delete_button"),
                tone = ClayTone.PRIMARY,
                cornerRadius = 14.dp,
                enforceMinTouchTarget = false,
                hapticStyle = HapticStyle.MEDIUM,
                onClick = onUndo
            ) {
                Text(
                    text = "UNDO",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp
                    ),
                    color = Color(0xFFFFFDF9),
                    modifier = Modifier.padding(horizontal = 14.dp)
                )
            }
        }
    }
}

@Composable
fun RenameSessionClayDialog(
    session: ChatSessionRecord,
    onDismiss: () -> Unit,
    onConfirmRename: (String) -> Unit
) {
    val palette = JarvisTheme.clay
    var draft by remember(session.id) { mutableStateOf(session.title) }
    var showError by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .claySurface(palette, cornerRadius = 26.dp)
                .padding(20.dp)
                .testTag("rename_session_dialog"),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Rename Chat",
                fontFamily = BricolageFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 19.sp,
                color = palette.ink
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clayInset(palette, cornerRadius = 15.dp, focused = true)
                    .padding(horizontal = 14.dp, vertical = 13.dp)
            ) {
                if (draft.isEmpty()) {
                    Text(
                        text = "Enter chat title...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.inkMuted
                    )
                }
                BasicTextField(
                    value = draft,
                    onValueChange = {
                        draft = it.take(80)
                        if (showError && it.isNotBlank()) showError = false
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.ink),
                    cursorBrush = SolidColor(palette.terracottaMid),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (draft.trim().isBlank()) showError = true
                            else onConfirmRename(draft.trim())
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .testTag("rename_session_input")
                )
            }

            if (showError) {
                Text(
                    text = "Title cannot be empty.",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.dangerMid
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                ClayButtonContainer(
                    modifier = Modifier.height(44.dp),
                    tone = ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    enforceMinTouchTarget = false,
                    onClick = onDismiss
                ) {
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.ink,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                ClayButtonContainer(
                    modifier = Modifier
                        .height(44.dp)
                        .testTag("rename_session_save"),
                    tone = ClayTone.PRIMARY,
                    cornerRadius = 14.dp,
                    enforceMinTouchTarget = false,
                    onClick = {
                        if (draft.trim().isBlank()) {
                            showError = true
                        } else {
                            onConfirmRename(draft.trim())
                        }
                    }
                ) {
                    Text(
                        text = "Save",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color(0xFFFFFDF9),
                        modifier = Modifier.padding(horizontal = 18.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun BulkDeleteUnpinnedClayDialog(
    unpinnedCount: Int,
    pinnedCount: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val palette = JarvisTheme.clay
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .claySurface(palette, cornerRadius = 26.dp)
                .padding(20.dp)
                .testTag("bulk_delete_unpinned_dialog"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Delete Unpinned Chats?",
                fontFamily = BricolageFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 19.sp,
                color = palette.ink
            )
            Text(
                text = buildString {
                    append("This will permanently delete $unpinnedCount unpinned conversation")
                    if (unpinnedCount != 1) append("s")
                    append(".")
                    if (pinnedCount > 0) {
                        append(" Your $pinnedCount pinned chat")
                        if (pinnedCount != 1) append("s")
                        append(" will stay safe.")
                    }
                },
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkSecondary
            )
            MemorySafetyReassurancePill()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.End
            ) {
                ClayButtonContainer(
                    modifier = Modifier.height(44.dp),
                    tone = ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    enforceMinTouchTarget = false,
                    onClick = onDismiss
                ) {
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.ink,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                ClayButtonContainer(
                    modifier = Modifier
                        .height(44.dp)
                        .testTag("confirm_delete_unpinned_button"),
                    tone = ClayTone.DANGER,
                    cornerRadius = 14.dp,
                    enforceMinTouchTarget = false,
                    hapticStyle = HapticStyle.MEDIUM,
                    onClick = onConfirm
                ) {
                    Text(
                        text = "Delete Unpinned",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color(0xFFFFFDF9),
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun ClearAllHistoryClayDialog(
    totalCount: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val palette = JarvisTheme.clay
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .claySurface(palette, cornerRadius = 26.dp)
                .padding(20.dp)
                .testTag("clear_all_history_dialog"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Clear All Chat History?",
                fontFamily = BricolageFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 19.sp,
                color = palette.ink
            )
            Text(
                text = "This permanently deletes all $totalCount local conversation${if (totalCount == 1) "" else "s"}, including pinned chats and attached chat photos.",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkSecondary
            )
            MemorySafetyReassurancePill()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.End
            ) {
                ClayButtonContainer(
                    modifier = Modifier.height(44.dp),
                    tone = ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    enforceMinTouchTarget = false,
                    onClick = onDismiss
                ) {
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.ink,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                ClayButtonContainer(
                    modifier = Modifier
                        .height(44.dp)
                        .testTag("confirm_clear_all_history_button"),
                    tone = ClayTone.DANGER,
                    cornerRadius = 14.dp,
                    enforceMinTouchTarget = false,
                    hapticStyle = HapticStyle.MEDIUM,
                    onClick = onConfirm
                ) {
                    Text(
                        text = "Clear All",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color(0xFFFFFDF9),
                        modifier = Modifier.padding(horizontal = 18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MemorySafetyReassurancePill() {
    val palette = JarvisTheme.clay
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.successSurface)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = Icons.Filled.Shield,
            contentDescription = null,
            tint = palette.successInk,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = "Your saved JARVIS memories will remain safe.",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = palette.successInk
        )
    }
}
