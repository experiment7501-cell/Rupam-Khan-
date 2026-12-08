package com.jarvis.assistant.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.ChatMessageItem
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisMarkIcon
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySoftSurface
import com.jarvis.assistant.ui.theme.claySurface

@Composable
fun ChatScreen(
    messages: List<ChatMessageItem>,
    isStreaming: Boolean,
    streamingDraft: String,
    hasPendingImage: Boolean,
    isOnline: Boolean = true,
    hasGeminiApiKey: Boolean = true,
    onSendMessage: (String) -> Unit,
    onEditUserMessage: (String, String) -> Unit = { _, text -> onSendMessage(text) },
    onRetryAiMessage: (String) -> Unit = {},
    onSpeakMessage: (String) -> Unit,
    onClearHistory: () -> Unit,
    onClearPendingImage: () -> Unit,
    onOpenCameraTab: () -> Unit,
    onOpenCallTab: () -> Unit,
    onOpenSettings: () -> Unit,
    onCopiedFeedback: () -> Unit
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()
    var inputText by rememberSaveable { mutableStateOf("") }
    var editingMessageId by rememberSaveable { mutableStateOf<String?>(null) }

    val pulseTransition = rememberInfiniteTransition(label = "onlineDotPulse")
    val dotAlpha by pulseTransition.animateFloat(
        initialValue = 0.65f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1300), RepeatMode.Reverse),
        label = "onlineDotAlpha"
    )

    LaunchedEffect(messages.size, streamingDraft.length) {
        val total = messages.size + if (isStreaming) 1 else 0
        if (total > 0) {
            listState.animateScrollToItem(total - 1)
        }
    }

    val isReadyOnline = isOnline && hasGeminiApiKey
    val statusText = when {
        !isOnline -> "JARVIS is offline"
        !hasGeminiApiKey -> "API key required — tap to configure"
        else -> "JARVIS is online"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .testTag("chat_workspace_root")
    ) {
        // Minimal Satin Cotton Subheader matching Image 7 (44dp bar with pulsing teal dot)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = !hasGeminiApiKey) { onOpenSettings() }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .background(
                            color = (if (isReadyOnline) palette.tealAccentText else palette.terracottaAccentText)
                                .copy(alpha = if (isReadyOnline) dotAlpha else 1f),
                            shape = CircleShape
                        )
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = if (isReadyOnline) palette.ink else palette.terracottaAccentText
                )
            }

            if (messages.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .testTag("chat_clear_button")
                        .clickable {
                            JarvisHaptics.perform(context, HapticStyle.MEDIUM)
                            editingMessageId = null
                            onClearHistory()
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = "Clear Chat",
                        tint = palette.inkMuted,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Clear",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.inkMuted
                    )
                }
            }
        }

        HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

        // Message Feed / Empty State matching Image 7
        if (messages.isEmpty() && !isStreaming) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(bottom = 32.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .claySurface(palette, cornerRadius = 16.dp, elevationDp = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ChatBubbleOutline,
                            contentDescription = null,
                            tint = palette.terracottaAccentText,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Text(
                        text = "Start a conversation",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = palette.ink,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "Ask anything in Hindi, Bengali, or English, attach photos or videos, or swipe right to use Voice Hub.",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.5.sp,
                            lineHeight = 20.sp
                        ),
                        color = palette.inkMuted,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(items = messages, key = { it.id }) { msg ->
                    ChatBubbleRow(
                        message = msg,
                        isEditing = msg.role == "user" && editingMessageId == msg.id,
                        isProcessing = isStreaming,
                        onStartEdit = { editingMessageId = msg.id },
                        onCancelEdit = { editingMessageId = null },
                        onCommitEdit = { nextText ->
                            editingMessageId = null
                            onEditUserMessage(msg.id, nextText)
                        },
                        onRetry = { onRetryAiMessage(msg.id) },
                        onCopy = {
                            clipboard.setText(AnnotatedString(msg.text))
                            onCopiedFeedback()
                        },
                        onSpeak = { onSpeakMessage(msg.text) }
                    )
                }

                if (isStreaming) {
                    item(key = "streaming_assistant_bubble") {
                        ChatBubbleRow(
                            message = ChatMessageItem(
                                id = "streaming",
                                role = "assistant",
                                text = streamingDraft.ifBlank { "Thinking..." },
                                isStreaming = true
                            ),
                            isEditing = false,
                            isProcessing = true,
                            onStartEdit = {},
                            onCancelEdit = {},
                            onCommitEdit = {},
                            onRetry = {},
                            onCopy = {},
                            onSpeak = {}
                        )
                    }
                }
            }
        }

        // Pending Snapshot Attachment Indicator
        if (hasPendingImage) {
            Row(
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clayInset(palette, cornerRadius = 16.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Image,
                    contentDescription = null,
                    tint = palette.tealAccentText,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Camera snapshot attached",
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.ink,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onClearPendingImage,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Remove attachment",
                        tint = palette.inkMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        // Sculpted Recessed Clay Composer Bar matching Image 7
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 96.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 448.dp)
                    .clayInset(palette, cornerRadius = 24.dp)
                    .padding(horizontal = 7.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // 1. Paperclip Attach button
                ClayButtonContainer(
                    modifier = Modifier
                        .size(42.dp)
                        .testTag("chat_attach_media_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 15.dp,
                    enforceMinTouchTarget = false,
                    onClick = onOpenCameraTab
                ) {
                    Icon(
                        imageVector = Icons.Filled.AttachFile,
                        contentDescription = "Attach photo or video",
                        tint = palette.ink,
                        modifier = Modifier.size(18.dp)
                    )
                }

                // 2. Camera Capture button
                ClayButtonContainer(
                    modifier = Modifier
                        .size(42.dp)
                        .testTag("chat_camera_attach_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 15.dp,
                    enforceMinTouchTarget = false,
                    onClick = onOpenCameraTab
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PhotoCamera,
                        contentDescription = "Take photo or record video",
                        tint = palette.ink,
                        modifier = Modifier.size(18.dp)
                    )
                }

                // 3. Text input with "At Your Service Sir" placeholder & emerald caret
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 6.dp, vertical = 8.dp)
                ) {
                    if (inputText.isEmpty()) {
                        Text(
                            text = if (!isOnline) "JARVIS is offline" else "At Your Service Sir",
                            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                            color = palette.inkMuted.copy(alpha = 0.78f)
                        )
                    }
                    BasicTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = palette.ink,
                            fontSize = 15.sp
                        ),
                        cursorBrush = SolidColor(palette.emeraldCaret),
                        maxLines = 4,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("chat_message_input")
                    )
                }

                // 4. Dynamic right action: Send when draft/attachment exists, else Mic dictation
                val hasPayload = inputText.isNotBlank() || hasPendingImage
                if (!hasPayload) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .size(42.dp)
                            .testTag("chat_mic_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 15.dp,
                        enforceMinTouchTarget = false,
                        hapticStyle = HapticStyle.MEDIUM,
                        onClick = onOpenCallTab
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Mic,
                            contentDescription = "Voice dictation",
                            tint = palette.ink,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                } else {
                    ClayButtonContainer(
                        modifier = Modifier
                            .size(42.dp)
                            .testTag("chat_send_button"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 15.dp,
                        enforceMinTouchTarget = false,
                        enabled = !isStreaming,
                        hapticStyle = HapticStyle.MEDIUM,
                        onClick = {
                            val toSend = inputText
                            inputText = ""
                            onSendMessage(toSend)
                        }
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send Message",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatBubbleRow(
    message: ChatMessageItem,
    isEditing: Boolean,
    isProcessing: Boolean,
    onStartEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onCommitEdit: (String) -> Unit,
    onRetry: () -> Unit,
    onCopy: () -> Unit,
    onSpeak: () -> Unit
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val isUser = message.role == "user"
    var copied by remember { mutableStateOf(false) }
    var editDraft by remember(message.id, isEditing) { mutableStateOf(message.text) }

    if (isUser) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (isEditing) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 240.dp, max = 320.dp)
                        .claySurface(palette, cornerRadius = 22.dp)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 14.dp, focused = true)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        BasicTextField(
                            value = editDraft,
                            onValueChange = { editDraft = it },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.ink),
                            cursorBrush = SolidColor(palette.emeraldCaret),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier.height(34.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 12.dp,
                            enforceMinTouchTarget = false,
                            onClick = onCancelEdit
                        ) {
                            Text(
                                text = "Cancel",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.inkSecondary,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        ClayButtonContainer(
                            modifier = Modifier.height(34.dp),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 12.dp,
                            enforceMinTouchTarget = false,
                            enabled = editDraft.isNotBlank(),
                            onClick = { onCommitEdit(editDraft) }
                        ) {
                            Text(
                                text = "Save & Send",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    }
                }
            } else {
                // Asymmetric Terracotta User Bubble (`rounded-3xl rounded-tr-md`)
                val userShape = RoundedCornerShape(
                    topStart = 22.dp,
                    topEnd = 6.dp,
                    bottomStart = 22.dp,
                    bottomEnd = 22.dp
                )
                Box(
                    modifier = Modifier
                        .widthIn(max = 310.dp)
                        .clip(userShape)
                        .background(
                            Brush.linearGradient(
                                listOf(palette.terracottaTop, palette.terracottaMid, palette.terracottaBottom)
                            )
                        )
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color(0xFFFFFDF9)
                    )
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            JarvisHaptics.perform(context, HapticStyle.LIGHT)
                            onStartEdit()
                        }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = "Edit message",
                        tint = palette.inkMuted,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = "Edit",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkMuted
                    )
                }
            }
        }
    } else {
        // Assistant message row with left 32dp sculpted JarvisMark avatar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(32.dp)
                    .claySurface(palette, cornerRadius = 11.dp, elevationDp = 3.dp),
                contentAlignment = Alignment.Center
            ) {
                JarvisMarkIcon(size = 17.dp)
            }

            Spacer(Modifier.width(10.dp))

            Column(
                modifier = Modifier.widthIn(max = 310.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val aiShape = RoundedCornerShape(
                    topStart = 6.dp,
                    topEnd = 22.dp,
                    bottomStart = 22.dp,
                    bottomEnd = 22.dp
                )
                Column(
                    modifier = Modifier
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 4.dp)
                        .clip(aiShape)
                        .padding(horizontal = 15.dp, vertical = 13.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (message.toolLogs.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            message.toolLogs.forEach { log ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .claySoftSurface(palette, cornerRadius = 13.dp)
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Build,
                                        contentDescription = null,
                                        tint = if (log.success) palette.tealAccentText else palette.terracottaAccentText,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = "${log.name} · ${log.summary}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.inkSecondary
                                    )
                                }
                            }
                        }
                    }

                    AssistantFormattedBody(
                        rawText = message.text,
                        onCopyCode = { code ->
                            JarvisHaptics.perform(context, HapticStyle.SUCCESS)
                            clipboard.setText(AnnotatedString(code))
                            onCopy()
                        }
                    )
                }

                // Assistant Action Bar: Listen · Retry · Copy
                if (!message.isStreaming) {
                    Row(
                        modifier = Modifier.padding(start = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                    onSpeak()
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = "Listen to reply",
                                tint = palette.inkMuted,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "Listen",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.inkMuted
                            )
                        }

                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(enabled = !isProcessing) {
                                    JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                    onRetry()
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "Retry response",
                                tint = palette.inkMuted,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "Retry",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.inkMuted
                            )
                        }

                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    JarvisHaptics.perform(context, HapticStyle.SUCCESS)
                                    copied = true
                                    onCopy()
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                                contentDescription = "Copy response",
                                tint = if (copied) palette.tealAccentText else palette.inkMuted,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = if (copied) "Copied" else "Copy",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (copied) palette.tealAccentText else palette.inkMuted
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class ChatSegment(
    val isCode: Boolean,
    val lang: String = "",
    val content: String
)

private fun splitMessageCodeSegments(raw: String): List<ChatSegment> {
    if (!raw.contains("```")) return listOf(ChatSegment(isCode = false, content = raw))
    val out = mutableListOf<ChatSegment>()
    val regex = Regex("```([a-zA-Z0-9_+-]*)\\n?([\\s\\S]*?)```")
    var cursor = 0
    for (match in regex.findAll(raw)) {
        val before = raw.substring(cursor, match.range.first).trim()
        if (before.isNotEmpty()) out.add(ChatSegment(isCode = false, content = before))
        val lang = match.groupValues[1].trim()
        val code = match.groupValues[2].trimEnd()
        if (code.isNotEmpty()) out.add(ChatSegment(isCode = true, lang = lang, content = code))
        cursor = match.range.last + 1
    }
    if (cursor < raw.length) {
        val tail = raw.substring(cursor).trim()
        if (tail.isNotEmpty()) out.add(ChatSegment(isCode = false, content = tail))
    }
    return out.ifEmpty { listOf(ChatSegment(isCode = false, content = raw)) }
}

@Composable
private fun AssistantFormattedBody(
    rawText: String,
    onCopyCode: (String) -> Unit
) {
    val palette = JarvisTheme.clay
    val segments = remember(rawText) { splitMessageCodeSegments(rawText) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        segments.forEach { seg ->
            if (!seg.isCode) {
                Text(
                    text = seg.content,
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.ink
                )
            } else {
                var codeCopied by remember(seg.content) { mutableStateOf(false) }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 14.dp)
                        .padding(horizontal = 11.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = seg.lang.ifBlank { "code" }.uppercase(),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp
                            ),
                            color = palette.tealAccentText
                        )
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    codeCopied = true
                                    onCopyCode(seg.content)
                                }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (codeCopied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                                contentDescription = "Copy code",
                                tint = if (codeCopied) palette.tealAccentText else palette.inkMuted,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = if (codeCopied) "Copied" else "Copy",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                color = if (codeCopied) palette.tealAccentText else palette.inkMuted
                            )
                        }
                    }
                    Text(
                        text = seg.content,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        ),
                        color = palette.ink
                    )
                }
            }
        }
    }
}
