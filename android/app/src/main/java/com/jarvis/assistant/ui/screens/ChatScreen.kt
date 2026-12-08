package com.jarvis.assistant.ui.screens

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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.data.ChatMessageItem
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface

@Composable
fun ChatScreen(
    messages: List<ChatMessageItem>,
    isStreaming: Boolean,
    streamingDraft: String,
    hasPendingImage: Boolean,
    onSendMessage: (String) -> Unit,
    onSpeakMessage: (String) -> Unit,
    onClearHistory: () -> Unit,
    onClearPendingImage: () -> Unit,
    onOpenCameraTab: () -> Unit,
    onOpenCallTab: () -> Unit,
    onOpenSettings: () -> Unit,
    onCopiedFeedback: () -> Unit
) {
    val palette = JarvisTheme.clay
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()
    var inputText by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(messages.size, streamingDraft.length) {
        val total = messages.size + if (isStreaming) 1 else 0
        if (total > 0) {
            listState.animateScrollToItem(total - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .imePadding()
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "JARVIS Chat",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.ink
                )
                Text(
                    text = if (isStreaming) "Streaming response..." else "${messages.size} messages · Direct Gemini",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (messages.isNotEmpty()) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("chat_clear_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = onClearHistory
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteSweep,
                            contentDescription = "Clear Chat",
                            tint = palette.ink,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                ClayButtonContainer(
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("chat_settings_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 14.dp,
                    onClick = onOpenSettings
                ) {
                    Icon(
                        imageVector = Icons.Filled.Settings,
                        contentDescription = "Settings",
                        tint = palette.ink,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // Messages List
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (messages.isEmpty() && !isStreaming) {
                item(key = "chat_empty") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 48.dp)
                            .claySurface(palette, cornerRadius = 26.dp)
                            .padding(22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Start a conversation",
                            style = MaterialTheme.typography.titleLarge,
                            color = palette.ink
                        )
                        Text(
                            text = "Ask questions, run Android device actions, message contacts, or control your PC Companion.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.inkSecondary
                        )
                    }
                }
            }

            items(items = messages, key = { it.id }) { msg ->
                ChatBubbleRow(
                    message = msg,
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
                        onCopy = {},
                        onSpeak = {}
                    )
                }
            }
        }

        // Pending Snapshot Attachment Indicator
        if (hasPendingImage) {
            Row(
                modifier = Modifier
                    .padding(horizontal = 18.dp, vertical = 4.dp)
                    .clayInset(palette, cornerRadius = 14.dp)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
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
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Remove attachment",
                        tint = palette.inkMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Floating Sculpted Clay Composer Bar (leaves clearance for bottom dock)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 94.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ClayButtonContainer(
                modifier = Modifier
                    .size(48.dp)
                    .testTag("chat_camera_attach_button"),
                tone = ClayTone.SOFT,
                cornerRadius = 16.dp,
                onClick = onOpenCameraTab
            ) {
                Icon(
                    imageVector = Icons.Filled.Videocam,
                    contentDescription = "Attach Camera Snapshot",
                    tint = palette.ink,
                    modifier = Modifier.size(20.dp)
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .clayInset(palette, cornerRadius = 22.dp)
                    .padding(horizontal = 14.dp, vertical = 13.dp)
            ) {
                if (inputText.isEmpty()) {
                    Text(
                        text = "Ask JARVIS anything...",
                        style = MaterialTheme.typography.bodyLarge,
                        color = palette.inkMuted
                    )
                }
                BasicTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.ink),
                    cursorBrush = SolidColor(palette.terracottaMid),
                    maxLines = 4,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("chat_message_input")
                )
            }

            if (inputText.isBlank()) {
                ClayButtonContainer(
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("chat_mic_button"),
                    tone = ClayTone.TEAL,
                    cornerRadius = 16.dp,
                    hapticStyle = HapticStyle.MEDIUM,
                    onClick = onOpenCallTab
                ) {
                    Icon(
                        imageVector = Icons.Filled.Mic,
                        contentDescription = "Switch to Live Voice",
                        tint = Color.White,
                        modifier = Modifier.size(21.dp)
                    )
                }
            } else {
                ClayButtonContainer(
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("chat_send_button"),
                    tone = ClayTone.PRIMARY,
                    cornerRadius = 16.dp,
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
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatBubbleRow(
    message: ChatMessageItem,
    onCopy: () -> Unit,
    onSpeak: () -> Unit
) {
    val palette = JarvisTheme.clay
    val isUser = message.role == "user"

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 310.dp)
                .then(
                    if (isUser) {
                        Modifier.clayInset(palette, cornerRadius = 22.dp)
                    } else {
                        Modifier.claySurface(palette, cornerRadius = 22.dp)
                    }
                )
                .padding(horizontal = 15.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (message.toolLogs.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    message.toolLogs.forEach { log ->
                        Row(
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
                                text = "${log.name}: ${log.summary}",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.inkMuted
                            )
                        }
                    }
                }
            }

            Text(
                text = message.text,
                style = MaterialTheme.typography.bodyLarge,
                color = palette.ink
            )

            if (!isUser && !message.isStreaming) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onCopy,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = "Copy response",
                            tint = palette.inkMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    IconButton(
                        onClick = onSpeak,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = "Read aloud",
                            tint = palette.inkMuted,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }
        }
    }
}
