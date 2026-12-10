package com.jarvis.assistant.ui.components

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jarvis.assistant.data.PendingChatAttachment
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

private enum class ChatCaptureMode {
    PHOTO,
    VIDEO
}

private val ModalObsidianBg = Color(0xFF120F0D)
private val ModalStageBg = Color(0xFF0B0908)
private val ModalInk = Color(0xFFF4EEE6)
private val ModalMutedInk = Color(0xFFC9BEB0)
private val ModalWarmCream = Color(0xFFF6F2EA)
private val ModalWarmDark = Color(0xFF1F1B18)
private val ModalTorchGold = Color(0xFFF0B46B)
private val ModalRecordRed = Color(0xFFE5483A)
private val ModalRecordIdleRed = Color(0xFFDC4C3E)
private val ModalRecordPillRed = Color(0xFFC93B3B)
private val ModalGlassFill = Color.White.copy(alpha = 0.12f)
private val ModalGlassBorder = Color.White.copy(alpha = 0.15f)

/**
 * Dedicated In-Chat Photo & Video Capture Modal matching JARVIS v87 (`ChatCameraCaptureModal.tsx`):
 * - Completely independent of Live Camera Vision (`CameraVisionScreen` / `MainTab.CAMERA`).
 * - Supports Photo (`ImageCapture`), Video (`VideoCapture<Recorder>` up to 25s / 60s),
 *   Torch/Flash toggle, Front/Rear lens flip, Gallery picker shortcut, and native System Camera
 *   quick-capture fallback (`TakePicture` / `CaptureVideo` via `FileProvider`).
 * - Always displays a full Post-Capture Preview stage with **Retake** and **Use Photo / Use Video**
 *   buttons before attaching to Chat.
 */
@Composable
fun ChatCameraCaptureModal(
    isOpen: Boolean,
    hasCustomApiKey: Boolean,
    onClose: () -> Unit,
    onAttachMedia: (PendingChatAttachment) -> Unit,
    onPickFromGallery: () -> Unit,
    renderAsFullscreenOverlay: Boolean = false
) {
    if (!isOpen) return

    if (renderAsFullscreenOverlay) {
        BackHandler(enabled = true) {
            onClose()
        }
        ChatCameraCaptureModalContent(
            hasCustomApiKey = hasCustomApiKey,
            onClose = onClose,
            onAttachMedia = onAttachMedia,
            onPickFromGallery = onPickFromGallery
        )
        return
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            decorFitsSystemWindows = false
        )
    ) {
        val dialogView = LocalView.current
        SideEffect {
            val window = (dialogView.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT
            )
            window.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            val controller = WindowCompat.getInsetsController(window, dialogView)
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
        }

        ChatCameraCaptureModalContent(
            hasCustomApiKey = hasCustomApiKey,
            onClose = onClose,
            onAttachMedia = onAttachMedia,
            onPickFromGallery = onPickFromGallery
        )
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun ChatCameraCaptureModalContent(
    hasCustomApiKey: Boolean,
    onClose: () -> Unit,
    onAttachMedia: (PendingChatAttachment) -> Unit,
    onPickFromGallery: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val maxVideoSeconds = if (hasCustomApiKey) 60 else 25

    var mode by remember { mutableStateOf(ChatCaptureMode.PHOTO) }
    var useFrontCamera by remember { mutableStateOf(false) }
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    var isInitializing by remember { mutableStateOf(true) }
    var isViewfinderReady by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var isRecording by remember { mutableStateOf(false) }
    var recordSeconds by remember { mutableIntStateOf(0) }
    var shutterFlash by remember { mutableStateOf(false) }
    var torchSupported by remember { mutableStateOf(false) }
    var torchOn by remember { mutableStateOf(false) }
    var captured by remember { mutableStateOf<PendingChatAttachment?>(null) }
    var previewPhotoBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var bindRetryNonce by remember { mutableIntStateOf(0) }

    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var boundCameraRef by remember { mutableStateOf<Camera?>(null) }
    var imageCaptureRef by remember { mutableStateOf<ImageCapture?>(null) }
    var videoCaptureRef by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var activeRecordingRef by remember { mutableStateOf<Recording?>(null) }
    var pendingSystemCaptureFile by remember { mutableStateOf<File?>(null) }
    var pendingSystemCaptureIsVideo by remember { mutableStateOf(false) }
    val isModalDisposed = remember { java.util.concurrent.atomic.AtomicBoolean(false) }

    fun cleanupDiscardedAttachment(att: PendingChatAttachment?) {
        if (att == null) return
        att.localFilePath.takeIf { it.isNotBlank() }?.let { path ->
            runCatching { File(path).takeIf { it.exists() }?.delete() }
        }
        att.thumbnailFilePath?.takeIf { it.isNotBlank() }?.let { path ->
            runCatching { File(path).takeIf { it.exists() }?.delete() }
        }
    }

    fun releaseCameraBinding() {
        runCatching { activeRecordingRef?.stop() }
        activeRecordingRef = null
        isRecording = false
        recordSeconds = 0
        runCatching { boundCameraRef?.cameraControl?.enableTorch(false) }
        torchOn = false
        torchSupported = false
        boundCameraRef = null
        imageCaptureRef = null
        videoCaptureRef = null
        runCatching { cameraProviderRef?.unbindAll() }
    }

    // Native OS System Camera fallback launchers (Photo & Video via FileProvider)
    val systemPhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val tempFile = pendingSystemCaptureFile
        pendingSystemCaptureFile = null
        if (success && tempFile != null && tempFile.exists() && tempFile.length() > 0L) {
            coroutineScope.launch {
                val processed = withContext(Dispatchers.IO) {
                    processCapturedPhotoFile(context, tempFile, mirrorHorizontal = false)
                }
                if (processed != null) {
                    releaseCameraBinding()
                    captured = processed
                    JarvisHaptics.perform(context, HapticStyle.SUCCESS)
                }
            }
        } else if (tempFile != null) {
            runCatching { tempFile.delete() }
        }
    }

    val systemVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CaptureVideo()
    ) { success ->
        val tempFile = pendingSystemCaptureFile
        pendingSystemCaptureFile = null
        if (success && tempFile != null && tempFile.exists() && tempFile.length() > 0L) {
            coroutineScope.launch {
                val processed = withContext(Dispatchers.IO) {
                    processCapturedVideoFile(context, tempFile, fallbackDurationSec = 0)
                }
                if (processed != null) {
                    releaseCameraBinding()
                    captured = processed
                    JarvisHaptics.perform(context, HapticStyle.SUCCESS)
                }
            }
        } else if (tempFile != null) {
            runCatching { tempFile.delete() }
        }
    }

    fun launchSystemCamera(isVideo: Boolean) {
        JarvisHaptics.perform(context, HapticStyle.LIGHT)
        val cacheDir = File(context.cacheDir, "chat_camera_capture").apply { mkdirs() }
        val ext = if (isVideo) "mp4" else "jpg"
        val outFile = File(cacheDir, "sys_capture_${System.currentTimeMillis()}.$ext")
        val uri: Uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        }.getOrNull() ?: return
        pendingSystemCaptureFile = outFile
        pendingSystemCaptureIsVideo = isVideo
        runCatching {
            if (isVideo) {
                systemVideoLauncher.launch(uri)
            } else {
                systemPhotoLauncher.launch(uri)
            }
        }.onFailure {
            pendingSystemCaptureFile = null
            runCatching { outFile.delete() }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val camGranted = grants[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        hasCameraPermission = camGranted
        hasMicPermission = micGranted
        if (!camGranted) {
            isInitializing = false
            isViewfinderReady = false
            cameraError = "Camera permission was blocked. Allow camera access or use the device camera or gallery below."
        } else {
            cameraError = null
            bindRetryNonce++
        }
    }

    LaunchedEffect(Unit) {
        val permsToAsk = buildList {
            if (!hasCameraPermission) add(Manifest.permission.CAMERA)
            if (!hasMicPermission) add(Manifest.permission.RECORD_AUDIO)
        }
        if (permsToAsk.isNotEmpty()) {
            permissionLauncher.launch(permsToAsk.toTypedArray())
        }
    }

    // Load preview Bitmap for captured Photo stage
    LaunchedEffect(captured?.id, captured?.localFilePath) {
        val att = captured
        if (att != null && !att.isVideo) {
            previewPhotoBitmap = withContext(Dispatchers.IO) {
                runCatching {
                    val f = File(att.localFilePath)
                    if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
                }.getOrNull()
            }
        } else {
            previewPhotoBitmap = null
        }
    }

    // Clear shutter flash pulse
    LaunchedEffect(shutterFlash) {
        if (shutterFlash) {
            delay(160L)
            shutterFlash = false
        }
    }

    // Live recording elapsed timer + automatic cap at maxVideoSeconds
    LaunchedEffect(isRecording) {
        if (!isRecording) return@LaunchedEffect
        recordSeconds = 0
        while (isRecording) {
            delay(1_000L)
            recordSeconds += 1
            if (recordSeconds >= maxVideoSeconds) {
                runCatching { activeRecordingRef?.stop() }
                break
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            isModalDisposed.set(true)
            releaseCameraBinding()
            cleanupDiscardedAttachment(captured)
        }
    }

    fun capturePhoto() {
        val capture = imageCaptureRef ?: return
        JarvisHaptics.perform(context, HapticStyle.MEDIUM)
        shutterFlash = true
        val cacheDir = File(context.cacheDir, "chat_camera_capture").apply { mkdirs() }
        val rawPhotoFile = File(cacheDir, "raw_photo_${System.currentTimeMillis()}.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(rawPhotoFile).build()
        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    if (isModalDisposed.get()) {
                        runCatching { rawPhotoFile.delete() }
                        return
                    }
                    val isFront = useFrontCamera
                    coroutineScope.launch {
                        val processed = withContext(Dispatchers.IO) {
                            processCapturedPhotoFile(context, rawPhotoFile, mirrorHorizontal = isFront)
                        }
                        if (isModalDisposed.get()) {
                            cleanupDiscardedAttachment(processed)
                            return@launch
                        }
                        if (processed != null) {
                            releaseCameraBinding()
                            captured = processed
                        } else {
                            runCatching { rawPhotoFile.delete() }
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    runCatching { rawPhotoFile.delete() }
                    if (!isModalDisposed.get()) {
                        cameraError = "Could not capture photo (${exception.message ?: "camera error"}). Try System Camera below."
                    }
                }
            }
        )
    }

    fun stopVideoRecording() {
        val rec = activeRecordingRef ?: return
        JarvisHaptics.perform(context, HapticStyle.MEDIUM)
        runCatching { rec.stop() }
    }

    fun startVideoRecording() {
        val vidCapture = videoCaptureRef ?: run {
            cameraError = "In-app video recorder is unavailable. Use Record Video via System Camera below."
            return
        }
        val cacheDir = File(context.cacheDir, "chat_camera_capture").apply { mkdirs() }
        val rawVideoFile = File(cacheDir, "vid_${System.currentTimeMillis()}.mp4")
        val fileOutput = FileOutputOptions.Builder(rawVideoFile).build()

        JarvisHaptics.perform(context, HapticStyle.MEDIUM)
        isRecording = true
        recordSeconds = 0

        val pendingRec = vidCapture.output.prepareRecording(context, fileOutput).let { prep ->
            if (hasMicPermission) prep.withAudioEnabled() else prep
        }

        activeRecordingRef = pendingRec.start(ContextCompat.getMainExecutor(context)) { event ->
            if (event is VideoRecordEvent.Finalize) {
                val capturedSec = recordSeconds.coerceAtLeast(1)
                isRecording = false
                activeRecordingRef = null
                if (isModalDisposed.get()) {
                    runCatching { rawVideoFile.delete() }
                    return@start
                }
                if (event.hasError()) {
                    runCatching { rawVideoFile.delete() }
                    cameraError = "Video recording failed. Try System Camera below."
                } else {
                    coroutineScope.launch {
                        val processed = withContext(Dispatchers.IO) {
                            processCapturedVideoFile(context, rawVideoFile, fallbackDurationSec = capturedSec)
                        }
                        if (isModalDisposed.get()) {
                            cleanupDiscardedAttachment(processed)
                            return@launch
                        }
                        if (processed != null) {
                            releaseCameraBinding()
                            captured = processed
                        } else {
                            runCatching { rawVideoFile.delete() }
                        }
                    }
                }
            }
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "recDotPulse")
    val recDotAlpha by pulseTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
        label = "recDotAlpha"
    )
    val progressRatio by animateFloatAsState(
        targetValue = (recordSeconds.toFloat() / maxVideoSeconds.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 300),
        label = "videoRingProgress"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ModalObsidianBg)
            .pointerInput(Unit) {}
            .testTag("chat_camera_capture_modal")
    ) {
        // 1. Top Control Bar (Cleanly outside the 3:4 viewfinder with exact edge-to-edge status bar clearance)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(ModalObsidianBg)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            // Left: 44dp rounded-16dp Close button
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .size(44.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(ModalGlassFill)
                    .border(1.dp, ModalGlassBorder, RoundedCornerShape(16.dp))
                    .clickable(role = Role.Button) {
                        JarvisHaptics.perform(context, HapticStyle.LIGHT)
                        releaseCameraBinding()
                        cleanupDiscardedAttachment(captured)
                        captured = null
                        onClose()
                    }
                    .testTag("chat_camera_close_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Close camera",
                    tint = ModalInk,
                    modifier = Modifier.size(20.dp)
                )
            }

            // Center: Status / Timer / Preview Pill
            Box(modifier = Modifier.align(Alignment.Center)) {
                val activeCapture = captured
                when {
                    isRecording -> {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(ModalRecordPillRed.copy(alpha = 0.90f))
                                .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(Color.White.copy(alpha = recDotAlpha), CircleShape)
                            )
                            Text(
                                text = formatCaptureTimer(recordSeconds),
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp
                                ),
                                color = Color.White
                            )
                            Text(
                                text = "/ ${formatCaptureTimer(maxVideoSeconds)}",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.5.sp
                                ),
                                color = Color.White.copy(alpha = 0.72f)
                            )
                        }
                    }

                    activeCapture != null -> {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(ModalGlassFill)
                                .border(1.dp, ModalGlassBorder, CircleShape)
                                .padding(horizontal = 14.dp, vertical = 7.dp)
                                .testTag("chat_camera_preview_badge"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = if (activeCapture.isVideo) "Video Preview" else "Photo Preview",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = ModalInk
                            )
                            Text(
                                text = "· ${formatMediaBytes(activeCapture.sizeBytes)}",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.sp
                                ),
                                color = ModalMutedInk
                            )
                        }
                    }

                    else -> {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.10f))
                                .border(1.dp, ModalGlassBorder, CircleShape)
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (mode == ChatCaptureMode.PHOTO) Icons.Filled.PhotoCamera else Icons.Filled.Videocam,
                                contentDescription = null,
                                tint = ModalWarmCream,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = if (mode == ChatCaptureMode.PHOTO) "Capture Photo" else "Record Video",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = Color(0xFFEAE2D7)
                            )
                        }
                    }
                }
            }

            // Right: Torch + Flip Camera
            Row(
                modifier = Modifier.align(Alignment.CenterEnd),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (captured == null && torchSupported && !useFrontCamera && cameraError == null) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (torchOn) ModalTorchGold else ModalGlassFill)
                            .border(
                                1.dp,
                                if (torchOn) ModalTorchGold else ModalGlassBorder,
                                RoundedCornerShape(16.dp)
                            )
                            .clickable(role = Role.Button) {
                                val next = !torchOn
                                runCatching {
                                    boundCameraRef?.cameraControl?.enableTorch(next)
                                    torchOn = next
                                    JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                }
                            }
                            .testTag("chat_camera_torch_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (torchOn) Icons.Filled.FlashOn else Icons.Filled.FlashOff,
                            contentDescription = if (torchOn) "Turn flash off" else "Turn flash on",
                            tint = if (torchOn) Color(0xFF1C1612) else ModalInk,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                if (captured == null && !isRecording && cameraError == null && hasCameraPermission) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(ModalGlassFill)
                            .border(1.dp, ModalGlassBorder, RoundedCornerShape(16.dp))
                            .clickable(role = Role.Button) {
                                JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                torchOn = false
                                useFrontCamera = !useFrontCamera
                            }
                            .testTag("chat_camera_flip_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Cameraswitch,
                            contentDescription = "Switch camera",
                            tint = ModalInk,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        }

        // 2. Main 3:4 Framed Viewfinder / Tightly Hugged Post-Capture Preview Stage
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(ModalObsidianBg)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            val stageW = maxWidth
            val stageH = maxHeight
            val ratio3by4 = 3f / 4f
            val framedW = if (stageW > 0.dp && stageH > 0.dp) {
                if (stageW / ratio3by4 <= stageH) stageW else stageH * ratio3by4
            } else {
                stageW
            }
            val framedH = if (framedW > 0.dp) framedW / ratio3by4 else stageH

            val activeCapture = captured
            when {
                activeCapture != null -> {
                    if (!activeCapture.isVideo) {
                        val bmp = previewPhotoBitmap
                        if (bmp != null && bmp.width > 0 && bmp.height > 0) {
                            val bmpRatio = (bmp.width.toFloat() / bmp.height.toFloat()).coerceIn(0.45f, 2.2f)
                            val previewW = if (stageW > 0.dp && stageH > 0.dp) {
                                if (stageW / bmpRatio <= stageH) stageW else stageH * bmpRatio
                            } else {
                                framedW
                            }
                            val previewH = if (previewW > 0.dp) previewW / bmpRatio else framedH

                            Box(
                                modifier = Modifier
                                    .size(width = previewW, height = previewH)
                                    .clip(RoundedCornerShape(24.dp))
                                    .clipToBounds()
                                    .background(ModalStageBg)
                                    .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(24.dp))
                                    .testTag("chat_camera_photo_preview_frame"),
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "Captured photo preview",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(width = framedW, height = framedH)
                                    .clip(RoundedCornerShape(24.dp))
                                    .background(ModalStageBg)
                                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(24.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = ModalTorchGold, modifier = Modifier.size(28.dp))
                            }
                        }
                    } else {
                        CapturedVideoPreviewPlayer(
                            videoPath = activeCapture.localFilePath,
                            modifier = Modifier
                                .size(width = framedW, height = framedH)
                                .testTag("chat_camera_video_preview_frame")
                        )
                    }
                }

                cameraError != null || !hasCameraPermission -> {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 360.dp)
                            .padding(horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color(0xFFC94B30).copy(alpha = 0.20f))
                                .border(1.dp, Color(0xFFF07A5B).copy(alpha = 0.35f), RoundedCornerShape(18.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ErrorOutline,
                                contentDescription = null,
                                tint = Color(0xFFF07A5B),
                                modifier = Modifier.size(26.dp)
                            )
                        }
                        Text(
                            text = "Camera Viewfinder Unavailable",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = ModalInk,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = cameraError ?: "Allow camera permission to use the live viewfinder, or capture directly via System Camera.",
                            style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                            color = Color(0xFFBEB2A4),
                            textAlign = TextAlign.Center
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ClayButtonContainer(
                                modifier = Modifier.height(44.dp),
                                tone = ClayTone.PRIMARY,
                                cornerRadius = 15.dp,
                                onClick = { launchSystemCamera(isVideo = false) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Filled.PhotoCamera, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                    Text("Take Photo", style = MaterialTheme.typography.labelLarge, color = Color.White)
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .height(44.dp)
                                    .clip(RoundedCornerShape(15.dp))
                                    .background(ModalGlassFill)
                                    .border(1.dp, ModalGlassBorder, RoundedCornerShape(15.dp))
                                    .clickable(role = Role.Button) { launchSystemCamera(isVideo = true) }
                                    .padding(horizontal = 14.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Filled.Videocam, contentDescription = null, tint = ModalInk, modifier = Modifier.size(16.dp))
                                    Text("Record Video", style = MaterialTheme.typography.labelLarge, color = ModalInk)
                                }
                            }
                        }
                        Text(
                            text = "Retry viewfinder",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color(0xFFF07A5B),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    if (!hasCameraPermission) {
                                        permissionLauncher.launch(
                                            arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                                        )
                                    } else {
                                        cameraError = null
                                        bindRetryNonce++
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }

                else -> {
                    // Live CameraX PreviewView inside centered 3:4 rounded viewfinder matching 4:3 sensor output
                    Box(
                        modifier = Modifier
                            .size(width = framedW, height = framedH)
                            .clip(RoundedCornerShape(24.dp))
                            .clipToBounds()
                            .background(ModalStageBg)
                            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(24.dp))
                            .testTag("chat_camera_3_4_viewfinder"),
                        contentAlignment = Alignment.Center
                    ) {
                        var previewViewHost by remember { mutableStateOf<PreviewView?>(null) }
                        AndroidView(
                            factory = { ctx ->
                                PreviewView(ctx).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                    scaleType = PreviewView.ScaleType.FILL_CENTER
                                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                    previewStreamState.observe(lifecycleOwner) { streamState ->
                                        if (streamState == PreviewView.StreamState.STREAMING) {
                                            isViewfinderReady = true
                                        }
                                    }
                                    previewViewHost = this
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )

                        LaunchedEffect(previewViewHost, mode, useFrontCamera, hasCameraPermission, bindRetryNonce) {
                            val pv = previewViewHost ?: return@LaunchedEffect
                            if (!hasCameraPermission) return@LaunchedEffect
                            isInitializing = true
                            isViewfinderReady = false
                            val future = ProcessCameraProvider.getInstance(context)
                            future.addListener({
                                try {
                                    val provider = future.get()
                                    cameraProviderRef = provider
                                    provider.unbindAll()

                                    val selector = if (useFrontCamera) {
                                        CameraSelector.DEFAULT_FRONT_CAMERA
                                    } else {
                                        CameraSelector.DEFAULT_BACK_CAMERA
                                    }
                                    if (!provider.hasCamera(selector)) {
                                        isInitializing = false
                                        cameraError = "Selected camera is unavailable on this device. Try System Camera below."
                                        return@addListener
                                    }

                                    val ratio4by3Selector = ResolutionSelector.Builder()
                                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                                        .build()

                                    val previewUseCase = Preview.Builder()
                                        .setResolutionSelector(ratio4by3Selector)
                                        .build()
                                        .also {
                                            it.surfaceProvider = pv.surfaceProvider
                                        }

                                    val camera = if (mode == ChatCaptureMode.PHOTO) {
                                        val imgCap = ImageCapture.Builder()
                                            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                                            .setResolutionSelector(ratio4by3Selector)
                                            .build()
                                        imageCaptureRef = imgCap
                                        videoCaptureRef = null
                                        provider.bindToLifecycle(lifecycleOwner, selector, previewUseCase, imgCap)
                                    } else {
                                        val qualitySelector = QualitySelector.fromOrderedList(
                                            listOf(Quality.HD, Quality.SD),
                                            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
                                        )
                                        val recorder = Recorder.Builder()
                                            .setQualitySelector(qualitySelector)
                                            .setTargetVideoEncodingBitRate(if (hasCustomApiKey) 1_400_000 else 720_000)
                                            .build()
                                        val vidCap = VideoCapture.withOutput(recorder)
                                        videoCaptureRef = vidCap
                                        imageCaptureRef = null
                                        provider.bindToLifecycle(lifecycleOwner, selector, previewUseCase, vidCap)
                                    }

                                    boundCameraRef = camera
                                    torchSupported = !useFrontCamera && camera.cameraInfo.hasFlashUnit()
                                    torchOn = false
                                    cameraError = null
                                    isInitializing = false
                                    isViewfinderReady = true
                                } catch (e: Exception) {
                                    isInitializing = false
                                    cameraError = "Could not start camera viewfinder. Use System Camera or Gallery below."
                                }
                            }, ContextCompat.getMainExecutor(context))
                        }

                        if (isInitializing || !isViewfinderReady) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(ModalStageBg),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    CircularProgressIndicator(
                                        color = Color(0xFFF07A5B),
                                        strokeWidth = 2.5.dp,
                                        modifier = Modifier.size(26.dp)
                                    )
                                    Text(
                                        text = "Starting camera...",
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                        color = Color(0xFFD4C9BC)
                                    )
                                }
                            }
                        }

                        if (mode == ChatCaptureMode.VIDEO && !hasMicPermission && !isInitializing && isViewfinderReady) {
                            Row(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 12.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.65f))
                                    .border(1.dp, ModalGlassBorder, CircleShape)
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.MicOff,
                                    contentDescription = null,
                                    tint = ModalTorchGold,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = "Recording video without audio",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFE6DACB)
                                )
                            }
                        }

                        androidx.compose.animation.AnimatedVisibility(
                            visible = shutterFlash,
                            enter = fadeIn(tween(30)),
                            exit = fadeOut(tween(150))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.White.copy(alpha = 0.85f))
                            )
                        }
                    }
                }
            }
        }

        // 3. Bottom Action Dock (Safely above system navigation bar / gesture pill on every device)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(ModalObsidianBg)
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 18.dp),
            contentAlignment = Alignment.Center
        ) {
            val activeCapture = captured
            if (activeCapture != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 448.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(ModalGlassFill)
                            .border(1.dp, ModalGlassBorder, RoundedCornerShape(16.dp))
                            .clickable(role = Role.Button) {
                                JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                val prev = captured
                                captured = null
                                cleanupDiscardedAttachment(prev)
                            }
                            .testTag("chat_camera_retake_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = null,
                                tint = ModalInk,
                                modifier = Modifier.size(17.dp)
                            )
                            Text(
                                text = "Retake",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = ModalInk
                            )
                        }
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("chat_camera_use_media_button"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 16.dp,
                        hapticStyle = HapticStyle.MEDIUM,
                        onClick = {
                            val toAttach = activeCapture
                            captured = null
                            onAttachMedia(toAttach)
                            onClose()
                        }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = if (activeCapture.isVideo) "Use Video" else "Use Photo",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = Color.White
                            )
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 448.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Photo | Video Pill Switcher
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.10f))
                            .border(1.dp, ModalGlassBorder, CircleShape)
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf(ChatCaptureMode.PHOTO to "Photo", ChatCaptureMode.VIDEO to "Video").forEach { (tabMode, label) ->
                            val selected = mode == tabMode
                            val pillBg by animateColorAsState(
                                targetValue = if (selected) ModalWarmCream else Color.Transparent,
                                animationSpec = tween(160),
                                label = "modePillBg"
                            )
                            val labelColor by animateColorAsState(
                                targetValue = if (selected) ModalWarmDark else Color(0xFFD4C9BC),
                                animationSpec = tween(160),
                                label = "modeLabelColor"
                            )
                            Row(
                                modifier = Modifier
                                    .height(34.dp)
                                    .clip(CircleShape)
                                    .background(pillBg)
                                    .clickable(enabled = !isRecording, role = Role.Tab) {
                                        if (mode != tabMode && !isRecording) {
                                            JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                            mode = tabMode
                                            if (tabMode == ChatCaptureMode.VIDEO && !hasMicPermission) {
                                                permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                                            }
                                        }
                                    }
                                    .padding(horizontal = 16.dp)
                                    .testTag(
                                        if (tabMode == ChatCaptureMode.PHOTO) "chat_camera_mode_photo" else "chat_camera_mode_video"
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = if (tabMode == ChatCaptureMode.PHOTO) Icons.Filled.PhotoCamera else Icons.Filled.Videocam,
                                    contentDescription = null,
                                    tint = labelColor,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = labelColor
                                )
                            }
                        }
                    }

                    // 3-Column Shutter Row: Gallery | 76dp Shutter Ring | System Camera
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Left: 48dp Gallery shortcut
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(ModalGlassFill)
                                .border(1.dp, ModalGlassBorder, RoundedCornerShape(16.dp))
                                .clickable(enabled = !isRecording, role = Role.Button) {
                                    JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                    releaseCameraBinding()
                                    onClose()
                                    onPickFromGallery()
                                }
                                .testTag("chat_camera_gallery_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Image,
                                contentDescription = "Choose from gallery",
                                tint = ModalInk,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        // Center: 76dp Tactile Shutter / Video Record Button
                        val shutterEnabled = !isInitializing && cameraError == null && hasCameraPermission
                        Box(
                            modifier = Modifier
                                .size(76.dp)
                                .clip(CircleShape)
                                .clickable(enabled = shutterEnabled, role = Role.Button) {
                                    when {
                                        mode == ChatCaptureMode.PHOTO -> capturePhoto()
                                        isRecording -> stopVideoRecording()
                                        else -> startVideoRecording()
                                    }
                                }
                                .testTag("chat_camera_shutter_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val strokePx = 3.5.dp.toPx()
                                val inset = strokePx / 2f + 1.dp.toPx()
                                val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                                drawArc(
                                    color = Color.White.copy(alpha = if (shutterEnabled) 0.38f else 0.16f),
                                    startAngle = -90f,
                                    sweepAngle = 360f,
                                    useCenter = false,
                                    topLeft = Offset(inset, inset),
                                    size = arcSize,
                                    style = Stroke(width = strokePx)
                                )
                                if (isRecording) {
                                    drawArc(
                                        color = ModalRecordRed,
                                        startAngle = -90f,
                                        sweepAngle = 360f * progressRatio,
                                        useCenter = false,
                                        topLeft = Offset(inset, inset),
                                        size = arcSize,
                                        style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                                    )
                                }
                            }

                            when {
                                mode == ChatCaptureMode.PHOTO -> {
                                    Box(
                                        modifier = Modifier
                                            .size(58.dp)
                                            .clip(CircleShape)
                                            .background(ModalWarmCream.copy(alpha = if (shutterEnabled) 1f else 0.45f))
                                            .border(1.dp, Color.Black.copy(alpha = 0.10f), CircleShape)
                                    )
                                }
                                isRecording -> {
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(ModalRecordRed)
                                    )
                                }
                                else -> {
                                    Box(
                                        modifier = Modifier
                                            .size(58.dp)
                                            .clip(CircleShape)
                                            .background(ModalRecordIdleRed.copy(alpha = if (shutterEnabled) 1f else 0.45f))
                                            .border(2.dp, ModalWarmCream.copy(alpha = 0.80f), CircleShape)
                                    )
                                }
                            }
                        }

                        // Right: 48dp System Camera quick-capture button
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(ModalGlassFill)
                                .border(1.dp, ModalGlassBorder, RoundedCornerShape(16.dp))
                                .clickable(enabled = !isRecording, role = Role.Button) {
                                    launchSystemCamera(isVideo = mode == ChatCaptureMode.VIDEO)
                                }
                                .testTag("chat_camera_system_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (mode == ChatCaptureMode.VIDEO) Icons.Filled.Videocam else Icons.Filled.PhotoCamera,
                                contentDescription = if (mode == ChatCaptureMode.VIDEO) {
                                    "Record using system camera"
                                } else {
                                    "Take photo using system camera"
                                },
                                tint = ModalInk,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CapturedVideoPreviewPlayer(
    videoPath: String,
    modifier: Modifier = Modifier
) {
    var isPlaying by remember(videoPath) { mutableStateOf(true) }
    var videoViewRef by remember(videoPath) { mutableStateOf<VideoView?>(null) }

    DisposableEffect(videoPath) {
        onDispose {
            runCatching { videoViewRef?.stopPlayback() }
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .background(Color.Black)
            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(24.dp))
            .clickable {
                val vv = videoViewRef ?: return@clickable
                if (vv.isPlaying) {
                    vv.pause()
                    isPlaying = false
                } else {
                    vv.start()
                    isPlaying = true
                }
            },
        contentAlignment = Alignment.Center
    ) {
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
                    setVideoPath(videoPath)
                    setOnPreparedListener { mp ->
                        mp.isLooping = true
                        start()
                        isPlaying = true
                    }
                    videoViewRef = this
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        AnimatedVisibility(
            visible = !isPlaying,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.58f))
                    .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (isPlaying) "Pause preview" else "Play preview",
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
    }
}

private fun formatCaptureTimer(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    val mins = safe / 60
    val secs = safe % 60
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

internal fun formatMediaBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    val kb = bytes / 1024.0
    return if (bytes < 1024L * 1024L) {
        "${kb.coerceAtLeast(1.0).toInt()} KB"
    } else {
        String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}

private fun processCapturedPhotoFile(
    context: Context,
    rawFile: File,
    mirrorHorizontal: Boolean
): PendingChatAttachment? {
    return runCatching {
        if (!rawFile.exists() || rawFile.length() <= 0L) return null
        val exifOrientation = runCatching {
            ExifInterface(rawFile.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val decoded = BitmapFactory.decodeFile(rawFile.absolutePath) ?: return null
        val matrix = Matrix().apply {
            when (exifOrientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    postRotate(90f)
                    postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    postRotate(270f)
                    postScale(-1f, 1f)
                }
            }
            if (mirrorHorizontal) {
                postScale(-1f, 1f)
            }
        }

        val oriented = if (!matrix.isIdentity) {
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                .also { if (it !== decoded) decoded.recycle() }
        } else {
            decoded
        }

        val maxEdge = 1440
        val scale = minOf(
            maxEdge.toFloat() / oriented.width.coerceAtLeast(1),
            maxEdge.toFloat() / oriented.height.coerceAtLeast(1),
            1f
        )
        val finalBitmap = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                oriented,
                (oriented.width * scale).toInt().coerceAtLeast(1),
                (oriented.height * scale).toInt().coerceAtLeast(1),
                true
            ).also { if (it !== oriented) oriented.recycle() }
        } else {
            oriented
        }

        val outBytes = ByteArrayOutputStream()
        finalBitmap.compress(Bitmap.CompressFormat.JPEG, 86, outBytes)
        finalBitmap.recycle()
        val jpegBytes = outBytes.toByteArray()

        val cacheDir = File(context.cacheDir, "chat_camera_capture").apply { mkdirs() }
        val finalFile = File(cacheDir, "photo_${System.currentTimeMillis()}.jpg")
        finalFile.writeBytes(jpegBytes)
        if (rawFile.absolutePath != finalFile.absolutePath) {
            runCatching { rawFile.delete() }
        }

        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        PendingChatAttachment(
            kind = "image",
            mimeType = "image/jpeg",
            localFilePath = finalFile.absolutePath,
            base64Data = b64,
            fileName = finalFile.name,
            sizeBytes = finalFile.length()
        )
    }.getOrNull()
}

private fun processCapturedVideoFile(
    context: Context,
    rawVideoFile: File,
    fallbackDurationSec: Int
): PendingChatAttachment? {
    return runCatching {
        if (!rawVideoFile.exists() || rawVideoFile.length() <= 0L) return null
        val sizeBytes = rawVideoFile.length()
        var durationSec = fallbackDurationSec
        var thumbPath: String? = null

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(rawVideoFile.absolutePath)
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (durMs > 0L) {
                durationSec = ((durMs + 500L) / 1000L).toInt().coerceAtLeast(1)
            }
            val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            if (frame != null) {
                val cacheDir = File(context.cacheDir, "chat_camera_capture").apply { mkdirs() }
                val thumbFile = File(cacheDir, "thumb_${System.currentTimeMillis()}.jpg")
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

        val inlineB64 = if (sizeBytes <= 8L * 1024L * 1024L) {
            Base64.encodeToString(rawVideoFile.readBytes(), Base64.NO_WRAP)
        } else {
            null
        }

        PendingChatAttachment(
            kind = "video",
            mimeType = "video/mp4",
            localFilePath = rawVideoFile.absolutePath,
            base64Data = inlineB64,
            thumbnailFilePath = thumbPath,
            fileName = rawVideoFile.name,
            sizeBytes = sizeBytes,
            durationSec = durationSec.coerceAtLeast(1)
        )
    }.getOrNull()
}
