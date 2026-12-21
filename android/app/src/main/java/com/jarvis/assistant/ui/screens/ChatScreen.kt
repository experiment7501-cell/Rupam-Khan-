package com.jarvis.assistant.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import android.view.ViewGroup
import android.widget.MediaController
import android.widget.VideoView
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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.History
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.jarvis.assistant.data.ChatMessageItem
import com.jarvis.assistant.data.LiveHubMode
import com.jarvis.assistant.data.LiveSessionSegmentRecord
import com.jarvis.assistant.data.PendingChatAttachment
import com.jarvis.assistant.data.SessionTitleGenerator
import com.jarvis.assistant.hyperawareness.TypingRhythmSensor
import com.jarvis.assistant.ui.components.ChatCameraCaptureModal
import com.jarvis.assistant.ui.components.EaseOutExpo
import com.jarvis.assistant.ui.components.V45ActiveCoPresencePillsBar
import com.jarvis.assistant.ui.components.formatMediaBytes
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
import java.io.File
import java.util.Locale

@Composable
fun ChatScreen(
    messages: List<ChatMessageItem>,
    isStreaming: Boolean,
    streamingDraft: String,
    hasPendingImage: Boolean,
    pendingAttachment: PendingChatAttachment? = null,
    isOnline: Boolean = true,
    hasGeminiApiKey: Boolean = true,
    onSendMessage: (String) -> Unit,
    onStopGenerating: () -> Unit = {},
    onAttachImageBase64: (String) -> Unit = {},
    onAttachPendingAttachment: (PendingChatAttachment) -> Unit = { att ->
        att.base64Data?.takeIf { !att.isVideo }?.let(onAttachImageBase64)
    },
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
    onStartNewChat: () -> Unit = onClearHistory,
    onOpenInChatCamera: (() -> Unit)? = null,
    externalGalleryPickerTrigger: Int = 0,
    onExternalGalleryPickerConsumed: () -> Unit = {},
    sessionSegments: List<LiveSessionSegmentRecord> = emptyList(),
    chatErrorState: com.jarvis.assistant.ui.ChatErrorBannerState? = null,
    onRetryChatError: () -> Unit = {},
    onDismissChatError: () -> Unit = {},
    thinkDeeperMode: com.jarvis.assistant.ui.ThinkDeeperMode = com.jarvis.assistant.ui.ThinkDeeperMode.OFF,
    onTapThinkDeeper: () -> Unit = {},
    onLongPressThinkDeeper: () -> Unit = {},
    studioPreviewCard: com.jarvis.assistant.studio.StudioArtifactPreviewCard? = null,
    onSwitchStudioTheme: (String) -> Unit = {},
    onExportStudioPdf: () -> Unit = {},
    onDismissStudioPreview: () -> Unit = {}
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    var inputText by rememberSaveable { mutableStateOf("") }
    var editingMessageId by rememberSaveable { mutableStateOf<String?>(null) }
    var isDictating by remember { mutableStateOf(false) }
    var showCameraCaptureModal by rememberSaveable { mutableStateOf(false) }
    var previewMediaMessage by remember { mutableStateOf<ChatMessageItem?>(null) }

    // Zero-permission Android Photo & Video Picker for Paperclip + Gallery shortcut
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            coroutineScope.launch {
                val attachment = withContext(Dispatchers.IO) {
                    runCatching {
                        val resolver = context.contentResolver
                        val mimeType = resolver.getType(uri)?.lowercase().orEmpty()
                        val isVideo = mimeType.startsWith("video/")
                        val cacheDir = File(context.cacheDir, "chat_camera_capture").apply { mkdirs() }
                        if (isVideo) {
                            val ext = when {
                                mimeType.contains("webm") -> "webm"
                                mimeType.contains("quicktime") || mimeType.contains("mov") -> "mp4"
                                else -> "mp4"
                            }
                            val outFile = File(cacheDir, "gallery_vid_${System.currentTimeMillis()}.$ext")
                            resolver.openInputStream(uri)?.use { input ->
                                outFile.outputStream().use { output -> input.copyTo(output) }
                            }
                            if (!outFile.exists() || outFile.length() <= 0L) return@runCatching null

                            var durationSec = 1
                            var thumbPath: String? = null
                            val retriever = MediaMetadataRetriever()
                            try {
                                retriever.setDataSource(outFile.absolutePath)
                                val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                    ?.toLongOrNull() ?: 0L
                                if (durMs > 0L) {
                                    durationSec = ((durMs + 500L) / 1000L).toInt().coerceAtLeast(1)
                                }
                                val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                if (frame != null) {
                                    val thumbFile = File(cacheDir, "gallery_thumb_${System.currentTimeMillis()}.jpg")
                                    thumbFile.outputStream().use { out ->
                                        frame.compress(Bitmap.CompressFormat.JPEG, 82, out)
                                    }
                                    frame.recycle()
                                    thumbPath = thumbFile.absolutePath
                                }
                            } catch (_: Exception) {
                            } finally {
                                runCatching { retriever.release() }
                            }
                            val sizeBytes = outFile.length()
                            val inlineB64 = if (sizeBytes <= 8L * 1024L * 1024L) {
                                Base64.encodeToString(outFile.readBytes(), Base64.NO_WRAP)
                            } else {
                                null
                            }
                            PendingChatAttachment(
                                kind = "video",
                                mimeType = if (mimeType.isNotBlank()) mimeType else "video/mp4",
                                localFilePath = outFile.absolutePath,
                                base64Data = inlineB64,
                                thumbnailFilePath = thumbPath,
                                fileName = outFile.name,
                                sizeBytes = sizeBytes,
                                durationSec = durationSec
                            )
                        } else {
                            resolver.openInputStream(uri)?.use { stream ->
                                val rawBitmap = BitmapFactory.decodeStream(stream) ?: return@use null
                                val maxDim = 1280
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
                                    ).also { if (it !== rawBitmap) rawBitmap.recycle() }
                                } else {
                                    rawBitmap
                                }
                                val out = ByteArrayOutputStream()
                                scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
                                scaled.recycle()
                                val bytes = out.toByteArray()
                                val outFile = File(cacheDir, "gallery_photo_${System.currentTimeMillis()}.jpg")
                                outFile.writeBytes(bytes)
                                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                                PendingChatAttachment(
                                    kind = "image",
                                    mimeType = "image/jpeg",
                                    localFilePath = outFile.absolutePath,
                                    base64Data = b64,
                                    fileName = outFile.name,
                                    sizeBytes = outFile.length()
                                )
                            }
                        }
                    }.getOrNull()
                }
                if (attachment != null) {
                    JarvisHaptics.perform(context, HapticStyle.SUCCESS)
                    onAttachPendingAttachment(attachment)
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

        V45ActiveCoPresencePillsBar()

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
                val segmentsById = remember(sessionSegments) {
                    sessionSegments.associateBy { it.segmentId }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(count = messages.size, key = { idx -> messages[idx].id }) { idx ->
                        val msg = messages[idx]
                        val curSegId = msg.hubSegmentId()
                        val prevSegId = if (idx > 0) messages[idx - 1].hubSegmentId() else null
                        val showSegmentDivider = !curSegId.isNullOrBlank() && curSegId != prevSegId

                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (showSegmentDivider && curSegId != null) {
                                val seg = segmentsById[curSegId]
                                val clock = SessionTitleGenerator.formatHubSegmentClock(
                                    seg?.startedAtMs ?: msg.timestampMs
                                )
                                val mode = seg?.mode
                                    ?: msg.hubModeWire()?.let { LiveHubMode.fromWire(it) }
                                    ?: LiveHubMode.VOICE
                                val durationLabel = if (seg != null) {
                                    " · ${SessionTitleGenerator.formatHubSegmentDuration(seg.startedAtMs, seg.endedAtMs)}"
                                } else {
                                    ""
                                }
                                val dividerText = buildString {
                                    if (clock.isNotBlank()) {
                                        append(clock)
                                        append(" · ")
                                    }
                                    append(mode.label)
                                    append(durationLabel)
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .testTag("hub_segment_divider_$curSegId"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    HorizontalDivider(
                                        modifier = Modifier.weight(1f),
                                        thickness = 0.7.dp,
                                        color = palette.divider
                                    )
                                    Text(
                                        text = dividerText,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Medium
                                        ),
                                        color = palette.inkMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(palette.insetTop)
                                            .padding(horizontal = 10.dp, vertical = 3.dp)
                                    )
                                    HorizontalDivider(
                                        modifier = Modifier.weight(1f),
                                        thickness = 0.7.dp,
                                        color = palette.divider
                                    )
                                }
                            }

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
                                onSpeak = { onSpeakMessage(msg.text) },
                                onInspectMedia = { clickedMsg -> previewMediaMessage = clickedMsg }
                            )
                        }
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

            if (studioPreviewCard != null) {
                com.jarvis.assistant.ui.components.StudioPreviewCard(
                    card = studioPreviewCard,
                    onSwitchTheme = onSwitchStudioTheme,
                    onExportPdf = onExportStudioPdf,
                    onDismiss = onDismissStudioPreview,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }

            if (chatErrorState != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                        .clayInset(palette, cornerRadius = 16.dp)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("chat_error_banner"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.ErrorOutline,
                        contentDescription = "Chat error",
                        tint = palette.terracottaAccentText,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = com.jarvis.assistant.data.JarvisWhiteLabelFormatter.sanitizeUserFacingError(
                                rawError = chatErrorState.message,
                                httpStatus = chatErrorState.httpStatus
                            ),
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = palette.ink,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("chat_error_banner_message")
                        )
                        if (chatErrorState.retryable) {
                            Text(
                                text = "JARVIS Engine · Tap Retry to try again",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp
                                ),
                                color = palette.inkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (chatErrorState.retryable) {
                        ClayButtonContainer(
                            onClick = onRetryChatError,
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 12.dp,
                            enforceMinTouchTarget = true,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("chat_error_retry_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = "Retry message",
                                    tint = Color.White,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = "Retry",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color.White
                                )
                            }
                        }
                    }
                    ClayButtonContainer(
                        onClick = onDismissChatError,
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = true,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("chat_error_dismiss_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Dismiss error",
                            tint = palette.inkMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            // Pending Photo / Video Attachment Preview Chip
            val hasAnyPendingMedia = pendingAttachment != null || hasPendingImage
            if (hasAnyPendingMedia) {
                var pendingThumbBitmap by remember(
                    pendingAttachment?.id,
                    pendingAttachment?.localFilePath,
                    pendingAttachment?.thumbnailFilePath,
                    pendingAttachment?.base64Data
                ) { mutableStateOf<Bitmap?>(null) }

                LaunchedEffect(
                    pendingAttachment?.id,
                    pendingAttachment?.localFilePath,
                    pendingAttachment?.thumbnailFilePath,
                    pendingAttachment?.base64Data
                ) {
                    val att = pendingAttachment
                    pendingThumbBitmap = withContext(Dispatchers.IO) {
                        runCatching {
                            val thumbPath = att?.thumbnailFilePath?.takeIf { it.isNotBlank() }
                            if (thumbPath != null && File(thumbPath).exists()) {
                                return@runCatching BitmapFactory.decodeFile(thumbPath)
                            }
                            if (att != null && !att.isVideo) {
                                val fp = att.localFilePath.takeIf { it.isNotBlank() }
                                if (fp != null && File(fp).exists()) {
                                    return@runCatching BitmapFactory.decodeFile(fp)
                                }
                                val b64 = att.base64Data?.takeIf { it.isNotBlank() }
                                if (b64 != null) {
                                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                                    return@runCatching BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                }
                            }
                            null
                        }.getOrNull()
                    }
                }

                Row(
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .clayInset(palette, cornerRadius = 16.dp)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .testTag("chat_pending_attachment_banner"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(palette.softTop),
                        contentAlignment = Alignment.Center
                    ) {
                        val thumb = pendingThumbBitmap
                        if (thumb != null) {
                            Image(
                                bitmap = thumb.asImageBitmap(),
                                contentDescription = if (pendingAttachment?.isVideo == true) "Attached video thumbnail" else "Attached photo thumbnail",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                            if (pendingAttachment?.isVideo == true) {
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.58f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.PlayArrow,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                            }
                        } else {
                            Icon(
                                imageVector = if (pendingAttachment?.isVideo == true) Icons.Filled.Videocam else Icons.Filled.Image,
                                contentDescription = null,
                                tint = palette.tealAccentText,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                pendingAttachment?.isVideo == true -> {
                                    val dur = formatChatVideoDuration(pendingAttachment.durationSec)
                                    val sz = if (pendingAttachment.sizeBytes > 0L) {
                                        " · ${formatMediaBytes(pendingAttachment.sizeBytes)}"
                                    } else {
                                        ""
                                    }
                                    "Video attached ($dur)$sz"
                                }
                                pendingAttachment != null -> {
                                    val sz = if (pendingAttachment.sizeBytes > 0L) {
                                        " · ${formatMediaBytes(pendingAttachment.sizeBytes)}"
                                    } else {
                                        ""
                                    }
                                    "Photo attached$sz"
                                }
                                else -> "Photo attached"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Ready to analyze with JARVIS",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.inkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    ClayButtonContainer(
                        onClick = onClearPendingImage,
                        tone = ClayTone.SOFT,
                        cornerRadius = 10.dp,
                        enforceMinTouchTarget = false,
                        modifier = Modifier
                            .size(32.dp)
                            .testTag("chat_clear_attachment_button")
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

            // V7.5 Sculpted Clay "Think Deeper" Pill (Tap = 1-turn · Long-Press = Sticky; clean zero-count label)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val thinkActive = thinkDeeperMode != com.jarvis.assistant.ui.ThinkDeeperMode.OFF
                val pillFill by androidx.compose.animation.animateColorAsState(
                    targetValue = if (thinkActive) Color(0xFF185A56) else palette.insetTop,
                    animationSpec = androidx.compose.animation.core.tween(durationMillis = 220),
                    label = "thinkDeeperFill"
                )
                val pillBorder by androidx.compose.animation.animateColorAsState(
                    targetValue = if (thinkActive) Color(0xFF124642) else palette.divider,
                    animationSpec = androidx.compose.animation.core.tween(durationMillis = 220),
                    label = "thinkDeeperBorder"
                )
                val pillContentTint by androidx.compose.animation.animateColorAsState(
                    targetValue = if (thinkActive) Color.White else palette.inkSecondary,
                    animationSpec = androidx.compose.animation.core.tween(durationMillis = 180),
                    label = "thinkDeeperTint"
                )
                val sparkScale by androidx.compose.animation.core.animateFloatAsState(
                    targetValue = if (thinkActive) 1.12f else 1f,
                    animationSpec = androidx.compose.animation.core.spring(
                        dampingRatio = androidx.compose.animation.core.Spring.DampingRatioMediumBouncy,
                        stiffness = androidx.compose.animation.core.Spring.StiffnessMedium
                    ),
                    label = "thinkDeeperSparkScale"
                )
                @OptIn(ExperimentalFoundationApi::class)
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(pillFill)
                        .border(
                            width = 1.dp,
                            color = pillBorder,
                            shape = RoundedCornerShape(999.dp)
                        )
                        .combinedClickable(
                            onClick = onTapThinkDeeper,
                            onLongClick = onLongPressThinkDeeper
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("chat_think_deeper_pill"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = if (thinkActive) "Think Deeper enabled" else "Toggle Think Deeper reasoning",
                        tint = pillContentTint,
                        modifier = Modifier
                            .size(13.dp)
                            .graphicsLayer {
                                scaleX = sparkScale
                                scaleY = sparkScale
                            }
                    )
                    Text(
                        text = "Think Deeper",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = if (thinkActive) FontWeight.SemiBold else FontWeight.Medium,
                            fontSize = 11.5.sp
                        ),
                        color = pillContentTint,
                        maxLines = 1
                    )
                }
            }

            // Sculpted Recessed Clay Composer Bar matching v87
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = 14.dp,
                        end = 14.dp,
                        top = 6.dp,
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
                    // 1. Paperclip Attach button (Zero-permission Android Photo & Video Picker)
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
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                )
                            }.onFailure {
                                if (onOpenInChatCamera != null) {
                                    onOpenInChatCamera()
                                } else {
                                    showCameraCaptureModal = true
                                }
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AttachFile,
                            contentDescription = "Attach photo or video from gallery",
                            tint = palette.ink,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    // 2. Camera Capture button (v87 In-Chat Photo & Video Capture Modal — never opens Live Vision)
                    ClayButtonContainer(
                        modifier = Modifier
                            .size(42.dp)
                            .testTag("chat_camera_attach_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 15.dp,
                        enforceMinTouchTarget = false,
                        onClick = {
                            if (onOpenInChatCamera != null) {
                                onOpenInChatCamera()
                            } else {
                                showCameraCaptureModal = true
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PhotoCamera,
                            contentDescription = "Capture photo or video",
                            tint = palette.ink,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    // 3. Text input with natural companion placeholder & emerald caret
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 6.dp, vertical = 8.dp)
                    ) {
                        if (inputText.isEmpty()) {
                            Text(
                                text = when {
                                    isDictating -> "Listening..."
                                    !isOnline -> "Offline right now"
                                    else -> "Message me anything..."
                                },
                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                                color = if (isDictating) palette.terracottaAccentText else palette.inkMuted.copy(alpha = 0.78f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = inputText,
                            onValueChange = { updated ->
                                TypingRhythmSensor.onDraftChanged(
                                    previousText = inputText,
                                    newText = updated
                                )
                                inputText = updated
                            },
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
                    val hasPayload = inputText.isNotBlank() || hasAnyPendingMedia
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
                                    TypingRhythmSensor.onDraftSubmitted()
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

    LaunchedEffect(externalGalleryPickerTrigger) {
        if (externalGalleryPickerTrigger > 0) {
            onExternalGalleryPickerConsumed()
            runCatching {
                photoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                )
            }
        }
    }

    // Dedicated v87 In-Chat Photo & Video Capture Modal (fallback when not hoisted to JarvisApp overlay)
    if (onOpenInChatCamera == null) {
        ChatCameraCaptureModal(
            isOpen = showCameraCaptureModal,
            hasCustomApiKey = hasGeminiApiKey,
            onClose = { showCameraCaptureModal = false },
            onAttachMedia = { attachment ->
                JarvisHaptics.perform(context, HapticStyle.SUCCESS)
                onAttachPendingAttachment(attachment)
            },
            onPickFromGallery = {
                runCatching {
                    photoPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                    )
                }
            }
        )
    }

    // Fullscreen Sent Photo / Video Preview Dialog
    val activePreviewMsg = previewMediaMessage
    if (activePreviewMsg != null) {
        ChatSentMediaViewerDialog(
            message = activePreviewMsg,
            onDismiss = { previewMediaMessage = null }
        )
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
    onSpeak: () -> Unit,
    onInspectMedia: (ChatMessageItem) -> Unit = {}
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
                        val isVideoMsg = message.isVideoAttachment()
                        if (hasMediaAttachment) {
                            var decodedBitmap by remember(message.id, message.mediaUri, message.metadataJson) {
                                mutableStateOf<Bitmap?>(null)
                            }
                            LaunchedEffect(message.id, message.mediaUri, message.metadataJson, message.attachmentBase64) {
                                val path = message.mediaUri
                                val thumbPath = message.resolvedThumbnailPath()
                                decodedBitmap = withContext(Dispatchers.IO) {
                                    runCatching {
                                        if (isVideoMsg) {
                                            if (!thumbPath.isNullOrBlank() && File(thumbPath).exists()) {
                                                return@runCatching BitmapFactory.decodeFile(thumbPath)
                                            }
                                            if (!path.isNullOrBlank() && File(path).exists()) {
                                                val retriever = MediaMetadataRetriever()
                                                try {
                                                    retriever.setDataSource(path)
                                                    return@runCatching retriever.getFrameAtTime(
                                                        0L,
                                                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                                                    )
                                                } finally {
                                                    runCatching { retriever.release() }
                                                }
                                            }
                                        } else {
                                            if (!path.isNullOrBlank() && File(path).exists()) {
                                                return@runCatching BitmapFactory.decodeFile(path)
                                            }
                                            val b64 = message.attachmentBase64?.takeIf { it.isNotBlank() }
                                            if (b64 != null) {
                                                val bytes = Base64.decode(b64, Base64.DEFAULT)
                                                return@runCatching BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                            }
                                        }
                                        null
                                    }.getOrNull()
                                }
                            }

                            if (isVideoMsg) {
                                val durText = formatChatVideoDuration(message.resolvedVideoDurationSec())
                                val sizeBytes = message.resolvedMediaSizeBytes()
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(164.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color(0xFF14110F))
                                        .clickable(role = Role.Button) { onInspectMedia(message) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    val thumb = decodedBitmap
                                    if (thumb != null) {
                                        Image(
                                            bitmap = thumb.asImageBitmap(),
                                            contentDescription = "Attached video preview",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(46.dp)
                                            .clip(CircleShape)
                                            .background(Color.Black.copy(alpha = 0.56f))
                                            .border(1.dp, Color.White.copy(alpha = 0.28f), CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.PlayArrow,
                                            contentDescription = "Play video",
                                            tint = Color.White,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                    Row(
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(8.dp)
                                            .clip(CircleShape)
                                            .background(Color.Black.copy(alpha = 0.62f))
                                            .padding(horizontal = 8.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Videocam,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(12.dp)
                                        )
                                        Text(
                                            text = if (durText == "00:00") "VIDEO" else "VIDEO · $durText",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.sp
                                            ),
                                            color = Color.White
                                        )
                                    }
                                    if (sizeBytes > 0L) {
                                        Text(
                                            text = formatMediaBytes(sizeBytes),
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.sp
                                            ),
                                            color = Color.White.copy(alpha = 0.90f),
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .padding(8.dp)
                                                .clip(CircleShape)
                                                .background(Color.Black.copy(alpha = 0.58f))
                                                .padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            } else if (decodedBitmap != null) {
                                Image(
                                    bitmap = decodedBitmap!!.asImageBitmap(),
                                    contentDescription = "Attached photo",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(148.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable(role = Role.Button) { onInspectMedia(message) }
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
                                        text = "Attached photo",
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

                    val workbenchPayload = remember(message.text) {
                        com.jarvis.assistant.ui.components.VisualWorkbenchSanitizer
                            .extractFromAssistantText(message.text)
                    }
                    if (workbenchPayload != null) {
                        com.jarvis.assistant.ui.components.VisualWorkbenchCard(
                            payload = workbenchPayload
                        )
                    }

                    // Web Search Grounding Queries & Citation Chips (groundingMetadata)
                    if (message.webSearchQueries.isNotEmpty() || message.groundingSources.isNotEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            HorizontalDivider(thickness = 0.7.dp, color = palette.divider)
                            if (message.webSearchQueries.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    message.webSearchQueries.take(4).forEach { queryText ->
                                        Row(
                                            modifier = Modifier
                                                .clayInset(palette, cornerRadius = 11.dp)
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Search,
                                                contentDescription = "Web search query",
                                                tint = palette.inkMuted,
                                                modifier = Modifier.size(11.dp)
                                            )
                                            Text(
                                                text = queryText.take(38),
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                color = palette.inkSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                            if (message.groundingSources.isNotEmpty()) {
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
                                                contentDescription = "Open source link",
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

private fun formatChatVideoDuration(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    return String.format(Locale.US, "%02d:%02d", safe / 60, safe % 60)
}

@Composable
private fun ChatSentMediaViewerDialog(
    message: ChatMessageItem,
    onDismiss: () -> Unit
) {
    val isVideo = message.isVideoAttachment()
    var photoBitmap by remember(message.id) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(message.id) {
        if (!isVideo) {
            photoBitmap = withContext(Dispatchers.IO) {
                runCatching {
                    val path = message.mediaUri
                    if (!path.isNullOrBlank() && File(path).exists()) {
                        BitmapFactory.decodeFile(path)
                    } else {
                        val b64 = message.attachmentBase64?.takeIf { it.isNotBlank() } ?: return@runCatching null
                        val bytes = Base64.decode(b64, Base64.DEFAULT)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }
                }.getOrNull()
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0E0C0B))
        ) {
            if (isVideo && !message.mediaUri.isNullOrBlank()) {
                var videoViewRef by remember(message.mediaUri) { mutableStateOf<VideoView?>(null) }
                DisposableEffect(message.mediaUri) {
                    onDispose {
                        runCatching { videoViewRef?.stopPlayback() }
                    }
                }
                AndroidView(
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            val controller = MediaController(ctx)
                            controller.setAnchorView(this)
                            setMediaController(controller)
                            setVideoPath(message.mediaUri)
                            setOnPreparedListener { mp ->
                                mp.isLooping = true
                                start()
                            }
                            videoViewRef = this
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 72.dp, bottom = 32.dp, start = 12.dp, end = 12.dp)
                )
            } else if (photoBitmap != null) {
                Image(
                    bitmap = photoBitmap!!.asImageBitmap(),
                    contentDescription = "Full photo preview",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 72.dp, bottom = 32.dp, start = 12.dp, end = 12.dp)
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(16.dp)
                    .size(44.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White.copy(alpha = 0.14f))
                    .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(16.dp))
                    .clickable(role = Role.Button, onClick = onDismiss),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Close media viewer",
                    tint = Color(0xFFF4EEE6),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
