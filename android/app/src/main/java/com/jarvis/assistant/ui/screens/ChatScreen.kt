package com.jarvis.assistant.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.History
import com.jarvis.assistant.data.ChatMessageItem
import java.io.File
import com.jarvis.assistant.ui.components.EaseOutExpo
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisMarkIcon
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySoftSurface
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.ui.theme.clayTactileClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

@Composable
fun ChatScreen(
    messages: List<ChatMessageItem>,
    isStreaming: Boolean,
    streamingDraft: String,
    hasPendingImage: Boolean,
    isOnline: Boolean = true,
    hasGeminiApiKey: Boolean = true,
    onSendMessage: (String) -> Unit,
    onStopGenerating: () -> Unit = {},
    onAttachImageBase64: (String) -> Unit = {},
    onEditUserMessage: (String, String) -> Unit = { _, text -> onSendMessage(text) },
    onRetryAiMessage: (String) -> Unit = {},
    onSpeakMessage: (String) -> Unit,
    onClearHistory: () -> Unit,
    onClearPendingImage: () -> Unit,
    onOpenCameraTab: () -> Unit,
    onOpenCallTab: () -> Unit,
    onOpenSettings: () -> Unit,
    onCopiedFeedback: () -> Unit,
    activeSessionTitle: String? = null,
    onOpenHistoryDrawer: () -> Unit = {},
    onStartNewChat: () -> Unit = onClearHistory
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    var inputText by rememberSaveable { mutableStateOf("") }
    var editingMessageId by rememberSaveable { mutableStateOf<String?>(null) }
    var isDictating by remember { mutableStateOf(false) }

    // Zero-permission Android Photo Picker for Paperclip button (v87 parity)
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            coroutineScope.launch {
                val base64 = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            val rawBitmap = BitmapFactory.decodeStream(stream) ?: return@use null
                            val maxDim = 1024
                            val ratio = minOf(
                                maxDim.toFloat() / rawBitmap.width.coerceAtLeast(1),
                                maxDim.toFloat() / rawBitmap.height.coerceAtLeast(1),
                                1f
                            )
                            val scaled = if (ratio < 1f) {
                                Bitmap.createScaledBitmap(
                                    rawBitmap,
                                    (rawBitmap.width * ratio).toInt().coerceAtLeast(1),
                                    (rawBitmap.height * ratio).toInt().coerceAtLeast(1),
                                    true
                                )
                            } else {
                                rawBitmap
                            }
                            val out = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, 84, out)
                            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        }
                    }.getOrNull()
                }
                if (!base64.isNullOrBlank()) {
                    JarvisHaptics.perform(context, HapticStyle.SUCCESS)
                    onAttachImageBase64(base64)
                }
            }
        }
    }

    // Inline SpeechRecognizer voice dictation into the Chat composer field (v87 parity)
    val speechRecognizer = remember {
        runCatching {
            if (SpeechRecognizer.isRecognitionAvailable(context)) {
                SpeechRecognizer.createSpeechRecognizer(context)
            } else {
                null
            }
        }.getOrNull()
    }

    DisposableEffect(speechRecognizer) {
        val listener = object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isDictating = true
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                isDictating = false
            }
            override fun onError(error: Int) {
                isDictating = false
            }
            override fun onResults(results: Bundle?) {
                isDictating = false
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val transcript = matches?.firstOrNull()?.trim().orEmpty()
                if (transcript.isNotEmpty()) {
                    inputText = if (inputText.isBlank()) transcript else "${inputText.trim()} $transcript"
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val partial = matches?.firstOrNull()?.trim().orEmpty()
                if (partial.isNotEmpty() && inputText.isBlank()) {
                    inputText = partial
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        }
        speechRecognizer?.setRecognitionListener(listener)
        onDispose {
            runCatching {
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            }
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "onlineDotPulse")
    val dotAlpha by pulseTransition.animateFloat(
        initialValue = 0.65f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1300), RepeatMode.Reverse),
        label = "onlineDotAlpha"
    )

    val totalItems = messages.size + if (isStreaming) 1 else 0
    val isAtBottom by remember(totalItems) {
        derivedStateOf {
            if (totalItems == 0) {
                true
            } else {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= totalItems - 2
            }
        }
    }

    LaunchedEffect(messages.size, streamingDraft.length) {
        if (totalItems > 0 && isAtBottom) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    // Detect IME keyboard so composer clearance adjusts smoothly when GlassCottonDock hides
    val density = LocalDensity.current
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val isKeyboardOpen = imeBottomPx > with(density) { 80.dp.toPx() }
    val dockClearanceDp by animateDpAsState(
        targetValue = if (isKeyboardOpen) 10.dp else 114.dp,
        animationSpec = tween(durationMillis = 220, easing = EaseOutExpo),
        label = "composerDockClearance"
    )

    val isReadyOnline = isOnline && hasGeminiApiKey
    val statusText = when {
        !isOnline -> "JARVIS is offline"
        !hasGeminiApiKey -> "API key required — tap to configure"
        else -> "JARVIS is online"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("chat_workspace_root")
    ) {
        // Sculpted Satin Cotton Subheader (active session pill + New Chat CTA)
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
                    .weight(1f, fill = false)
                    .clip(RoundedCornerShape(12.dp))
                    .testTag("chat_active_session_pill")
                    .clayTactileClickable(cornerRadius = 12.dp) {
                        if (!hasGeminiApiKey) onOpenSettings() else onOpenHistoryDrawer()
                    }
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                    text = if (!hasGeminiApiKey || !isOnline) {
                        statusText
                    } else {
                        activeSessionTitle?.takeIf { it.isNotBlank() } ?: statusText
                    },
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = if (isReadyOnline) palette.ink else palette.terracottaAccentText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (isReadyOnline && !activeSessionTitle.isNullOrBlank()) {
                    Icon(
                        imageVector = Icons.Outlined.History,
                        contentDescription = "Open chat history",
                        tint = palette.inkMuted,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }

            if (messages.isNotEmpty() || !activeSessionTitle.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .testTag("chat_clear_button")
                        .clayTactileClickable(
                            hapticStyle = HapticStyle.MEDIUM,
                            cornerRadius = 12.dp
                        ) {
                            editingMessageId = null
                            onStartNewChat()
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = "New Chat",
                        tint = palette.terracottaAccentText,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "New Chat",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.terracottaAccentText
                    )
                }
            }
        }

        HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

        // Message Feed / Empty State + Floating Scroll-to-Bottom Pill
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (messages.isEmpty() && !isStreaming) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(bottom = 28.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(54.dp)
                                .clayIconTile(palette, tone = ClayTone.SOFT, cornerRadius = 17.dp),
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
                            text = "Ask anything in Hinglish, Benglish, or English, attach photos or videos, or swipe right to use Voice Hub.",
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
                    modifier = Modifier.fillMaxSize(),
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

            // Floating 3D Scroll-to-Bottom Pill when scrolled up
            androidx.compose.animation.AnimatedVisibility(
                visible = !isAtBottom && totalItems > 1,
                enter = fadeIn() + scaleIn(initialScale = 0.86f),
                exit = fadeOut() + scaleOut(targetScale = 0.86f),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp)
            ) {
                ClayButtonContainer(
                    modifier = Modifier
                        .height(36.dp)
                        .testTag("chat_scroll_to_bottom_pill"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 18.dp,
                    enforceMinTouchTarget = false,
                    onClick = {
                        coroutineScope.launch {
                            if (totalItems > 0) {
                                listState.animateScrollToItem(totalItems - 1)
                            }
                        }
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.KeyboardArrowDown,
                            contentDescription = "Scroll to bottom",
                            tint = palette.terracottaAccentText,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Latest",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                    }
                }
            }
        }

        // Solid Canvas Footer Container with Top 1dp Hairline Divider + Union(IME, NavBar) + Dock Clearance
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.canvas)
                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
        ) {
            HorizontalDivider(thickness = 1.dp, color = palette.divider)

            // Pending Snapshot / Gallery Attachment Indicator
            if (hasPendingImage) {
                Row(
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 6.dp)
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
                        text = "Image attached · Ready to analyze",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.ink,
                        modifier = Modifier.weight(1f)
                    )
                    ClayButtonContainer(
                        onClick = onClearPendingImage,
                        tone = ClayTone.SOFT,
                        cornerRadius = 10.dp,
                        enforceMinTouchTarget = false,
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

            // Sculpted Recessed Clay Composer Bar matching v87
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = 14.dp,
                        end = 14.dp,
                        top = 12.dp,
                        bottom = dockClearanceDp
                    ),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 448.dp)
                        .clayInset(palette, cornerRadius = 24.dp, focused = inputText.isNotEmpty() || isDictating)
                        .padding(horizontal = 7.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // 1. Paperclip Attach button (Zero-permission Android Photo Picker)
                    ClayButtonContainer(
                        modifier = Modifier
                            .size(42.dp)
                            .testTag("chat_file_attach_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 15.dp,
                        enforceMinTouchTarget = false,
                        onClick = {
                            runCatching {
                                photoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            }.onFailure {
                                onOpenCameraTab()
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AttachFile,
                            contentDescription = "Attach photo from gallery",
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
                            contentDescription = "Take photo or use live camera",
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
                                text = when {
                                    isDictating -> "Listening..."
                                    !isOnline -> "JARVIS is offline"
                                    else -> "At Your Service Sir"
                                },
                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                                color = if (isDictating) palette.terracottaAccentText else palette.inkMuted.copy(alpha = 0.78f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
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

                    // 4. Dynamic right action: Stop while streaming -> Send when draft/attachment exists -> Mic dictation
                    val hasPayload = inputText.isNotBlank() || hasPendingImage
                    when {
                        isStreaming -> {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .size(42.dp)
                                    .testTag("chat_stop_generation_button"),
                                tone = ClayTone.DANGER,
                                cornerRadius = 15.dp,
                                enforceMinTouchTarget = false,
                                hapticStyle = HapticStyle.MEDIUM,
                                onClick = onStopGenerating
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Stop,
                                    contentDescription = "Stop generating",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        hasPayload -> {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .size(42.dp)
                                    .testTag("chat_send_button"),
                                tone = ClayTone.PRIMARY,
                                cornerRadius = 15.dp,
                                enforceMinTouchTarget = false,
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
                        else -> {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .size(42.dp)
                                    .testTag("chat_mic_button"),
                                tone = if (isDictating) ClayTone.DANGER else ClayTone.SOFT,
                                cornerRadius = 15.dp,
                                enforceMinTouchTarget = false,
                                hapticStyle = HapticStyle.MEDIUM,
                                onClick = {
                                    if (speechRecognizer != null) {
                                        if (isDictating) {
                                            runCatching { speechRecognizer.stopListening() }
                                            isDictating = false
                                        } else {
                                            runCatching {
                                                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                                    putExtra(
                                                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                                                    )
                                                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                                                }
                                                speechRecognizer.startListening(intent)
                                                isDictating = true
                                            }.onFailure {
                                                onOpenCallTab()
                                            }
                                        }
                                    } else {
                                        onOpenCallTab()
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Mic,
                                    contentDescription = "Voice dictation",
                                    tint = if (isDictating) Color.White else palette.ink,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
    val uriHandler = LocalUriHandler.current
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
                                color = if (editDraft.isNotBlank()) Color.White else palette.inkMuted,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    }
                }
            } else {
                // Sculpted 3D Terracotta User Bubble with crisp 3.0dp physical bottom lip
                Box(
                    modifier = Modifier
                        .widthIn(max = 310.dp)
                        .clayIconTile(palette, tone = ClayTone.PRIMARY, cornerRadius = 21.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val hasMediaAttachment = !message.attachmentBase64.isNullOrBlank() || !message.mediaUri.isNullOrBlank()
                        if (hasMediaAttachment) {
                            var decodedBitmap by remember(message.id, message.mediaUri) { mutableStateOf<Bitmap?>(null) }
                            LaunchedEffect(message.id, message.mediaUri) {
                                val path = message.mediaUri
                                if (!path.isNullOrBlank()) {
                                    decodedBitmap = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val f = File(path)
                                            if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
                                        }.getOrNull()
                                    }
                                }
                            }
                            if (decodedBitmap != null) {
                                Image(
                                    bitmap = decodedBitmap!!.asImageBitmap(),
                                    contentDescription = "Attached photo",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(148.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                )
                            } else {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Image,
                                        contentDescription = null,
                                        tint = Color(0xFFFFFDF9),
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "Attached image",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xE6FFFDF9)
                                    )
                                }
                            }
                        }
                        if (message.text.isNotBlank()) {
                            Text(
                                text = message.text,
                                style = MaterialTheme.typography.bodyLarge,
                                color = Color(0xFFFFFDF9)
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clayTactileClickable(cornerRadius = 10.dp) {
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
        // Assistant message row with left 32dp 3D sculpted JarvisMark avatar tile
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(32.dp)
                    .clayIconTile(palette, tone = ClayTone.SOFT, cornerRadius = 11.dp),
                contentAlignment = Alignment.Center
            ) {
                JarvisMarkIcon(size = 17.dp)
            }

            Spacer(Modifier.width(10.dp))

            Column(
                modifier = Modifier.widthIn(max = 316.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Column(
                    modifier = Modifier
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 4.dp)
                        .padding(horizontal = 15.dp, vertical = 13.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    // 3D Sculpted Automation Execution Card (matching ChatPanel.tsx tool execution steps)
                    if (message.toolLogs.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clayInset(palette, cornerRadius = 14.dp)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            message.toolLogs.forEach { log ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    Icon(
                                        imageVector = if (log.success) {
                                            Icons.Filled.CheckCircle
                                        } else {
                                            Icons.Filled.ErrorOutline
                                        },
                                        contentDescription = null,
                                        tint = if (log.success) palette.tealAccentText else palette.terracottaAccentText,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = log.name.replace('_', ' '),
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 10.5.sp
                                            ),
                                            color = if (log.success) palette.tealAccentText else palette.terracottaAccentText
                                        )
                                        if (log.summary.isNotBlank()) {
                                            Text(
                                                text = log.summary,
                                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                                color = palette.inkSecondary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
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

                    // Web Search Grounding Citation Chips (matching ChatPanel.tsx sources row)
                    if (message.groundingSources.isNotEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            HorizontalDivider(thickness = 0.7.dp, color = palette.divider)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                message.groundingSources.forEach { source ->
                                    Row(
                                        modifier = Modifier
                                            .claySoftSurface(palette, cornerRadius = 11.dp)
                                            .clayTactileClickable(cornerRadius = 11.dp) {
                                                runCatching { uriHandler.openUri(source.url) }
                                            }
                                            .padding(horizontal = 9.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Public,
                                            contentDescription = null,
                                            tint = palette.tealAccentText,
                                            modifier = Modifier.size(11.dp)
                                        )
                                        Text(
                                            text = source.title.take(26),
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                            color = palette.ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                            contentDescription = null,
                                            tint = palette.inkMuted,
                                            modifier = Modifier.size(10.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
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
                                .clayTactileClickable(cornerRadius = 10.dp) {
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
                                .clayTactileClickable(enabled = !isProcessing, cornerRadius = 10.dp) {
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
                                .clayTactileClickable(
                                    hapticStyle = HapticStyle.SUCCESS,
                                    cornerRadius = 10.dp
                                ) {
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
                                .clayTactileClickable(
                                    hapticStyle = HapticStyle.SUCCESS,
                                    cornerRadius = 8.dp
                                ) {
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
