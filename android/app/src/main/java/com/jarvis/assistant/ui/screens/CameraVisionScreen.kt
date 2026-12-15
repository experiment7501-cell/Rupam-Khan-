package com.jarvis.assistant.ui.screens

import android.os.SystemClock
import android.view.ViewGroup
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Camera
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.data.LiveSessionUiState
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.vision.CameraVisionController

/**
 * Studio-Framed 3:4 Live Camera Vision Screen:
 * - Clean 3-band dark obsidian layout (`#14110F`) respecting status & navigation bar insets:
 *   1. Top header bar outside the viewfinder: Close (48dp), live status text, Torch (48dp), Flip (48dp)
 *   2. Centered 3:4 rounded portrait CameraX viewfinder (`24dp` corners, subtle hairline rim) aligned
 *      with native 4:3 CameraX Preview + ImageCapture + ImageAnalysis streams
 *   3. Bottom dock outside the viewfinder: optional frosted warm transcript card + 3 circular sculpted
 *      controls (`Mute`, crimson `End/Start` with 600ms double-tap-to-Home exit, terracotta `Ask Photo`)
 */
@Composable
fun CameraVisionScreen(
    hasCameraPermission: Boolean,
    liveState: LiveSessionUiState,
    isTorchOn: Boolean,
    useFrontCamera: Boolean = false,
    cameraSwitchNotice: String? = null,
    cameraController: CameraVisionController,
    onRequestCameraPermission: () -> Unit,
    onFrameForGemini: (String) -> Unit,
    onFlipCamera: () -> Unit = {},
    onToggleMute: () -> Unit = {},
    onCloseCamera: () -> Unit = {},
    onExitToHome: () -> Unit = onCloseCamera,
    onToggleLiveVision: () -> Unit,
    onToggleTorch: () -> Unit,
    onCaptureSnapshotToChat: () -> Unit,
    onToggleIncognito: () -> Unit = {}
) {
    val palette = JarvisTheme.clay
    val lifecycleOwner = LocalLifecycleOwner.current
    var flipSpinTarget by remember { mutableFloatStateOf(0f) }
    var lastHangupTapAtMs by remember { mutableLongStateOf(0L) }
    val flipRotation by animateFloatAsState(
        targetValue = flipSpinTarget,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 300f),
        label = "cameraFlipRotation"
    )

    LaunchedEffect(liveState.sessionStartedAtMs) {
        if (liveState.sessionStartedAtMs > 0L) {
            lastHangupTapAtMs = 0L
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            cameraController.unbind()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF14110F))
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("camera_vision_fullscreen_root"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 1. Top Header Bar (Cleanly Outside the 3:4 Viewfinder)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Top-Left: 48dp Circular Warm Clay Close Button
            ClayButtonContainer(
                modifier = Modifier
                    .size(48.dp)
                    .testTag("camera_close_button"),
                tone = ClayTone.SOFT,
                cornerRadius = 24.dp,
                onClick = onCloseCamera
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Close live camera",
                    tint = palette.ink,
                    modifier = Modifier.size(20.dp)
                )
            }

            // Top-Center: Clean crisp white status label
            val isPrivacyPaused by com.jarvis.assistant.privacy.PrivacyShieldFirewall
                .isManuallyPaused.collectAsStateWithLifecycle()
            val statusLabel = when {
                isPrivacyPaused -> "Privacy Shield · Paused"
                !hasCameraPermission -> "Camera permission needed"
                liveState.connectionState.isTerminalError -> "Connection error"
                liveState.connectionState == LiveConnectionState.CONNECTING -> "Connecting camera..."
                liveState.connectionState == LiveConnectionState.RECONNECTING -> "Reconnecting..."
                liveState.connectionState == LiveConnectionState.SPEAKING -> "JARVIS speaking"
                liveState.connectionState == LiveConnectionState.THINKING -> {
                    liveState.activeToolStatus.ifBlank { "Analyzing scene..." }
                }
                liveState.isMuted -> "Live Camera · Muted"
                liveState.isConnected -> "Live Camera · Listening"
                else -> "Live Camera · Ready"
            }

            Text(
                text = statusLabel,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = Color(0xFFFFFDF9),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp)
            )

            // Top-Right: Adaptive 48dp Privacy Shield Pause + Incognito + Torch + Flip Buttons
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ClayButtonContainer(
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("camera_privacy_shield_button"),
                    tone = if (isPrivacyPaused) ClayTone.DANGER else ClayTone.SOFT,
                    cornerRadius = 24.dp,
                    enforceMinTouchTarget = true,
                    onClick = { com.jarvis.assistant.privacy.PrivacyShieldFirewall.toggleManualPause() }
                ) {
                    Icon(
                        imageVector = Icons.Filled.Shield,
                        contentDescription = if (isPrivacyPaused) "Resume Vision Privacy Shield" else "Pause Vision Privacy Shield",
                        tint = if (isPrivacyPaused) Color.White else palette.ink,
                        modifier = Modifier.size(19.dp)
                    )
                }
                AnimatedContent(
                    targetState = liveState.isIncognitoLive,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "cameraIncognitoAdaptive"
                ) { incognitoOn ->
                    if (incognitoOn) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("camera_incognito_button"),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 24.dp,
                            enforceMinTouchTarget = true,
                            onClick = onToggleIncognito
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.VisibilityOff,
                                    contentDescription = "Disable Incognito Live Mode",
                                    tint = Color.White,
                                    modifier = Modifier.size(17.dp)
                                )
                                Text(
                                    text = "Incognito",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp
                                    ),
                                    color = Color.White,
                                    maxLines = 1
                                )
                            }
                        }
                    } else {
                        ClayButtonContainer(
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("camera_incognito_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 24.dp,
                            enforceMinTouchTarget = true,
                            onClick = onToggleIncognito
                        ) {
                            Icon(
                                imageVector = Icons.Filled.VisibilityOff,
                                contentDescription = "Enable Incognito Live Mode",
                                tint = palette.ink,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }

                ClayButtonContainer(
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("camera_torch_button"),
                    tone = if (isTorchOn && !useFrontCamera) ClayTone.PRIMARY else ClayTone.SOFT,
                    cornerRadius = 24.dp,
                    enabled = !useFrontCamera,
                    onClick = onToggleTorch
                ) {
                    Icon(
                        imageVector = if (isTorchOn && !useFrontCamera) {
                            Icons.Filled.FlashlightOn
                        } else {
                            Icons.Filled.FlashlightOff
                        },
                        contentDescription = "Toggle Flashlight",
                        tint = if (isTorchOn && !useFrontCamera) Color.White else palette.ink,
                        modifier = Modifier.size(20.dp)
                    )
                }

                ClayButtonContainer(
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("camera_flip_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 24.dp,
                    onClick = {
                        flipSpinTarget += 180f
                        onFlipCamera()
                    }
                ) {
                    Icon(
                        imageVector = Icons.Filled.Cameraswitch,
                        contentDescription = if (useFrontCamera) "Switch to rear camera" else "Switch to front camera",
                        tint = palette.ink,
                        modifier = Modifier
                            .size(20.dp)
                            .graphicsLayer { rotationZ = flipRotation }
                    )
                }
            }
        }

        // 2. Centered 3:4 Rounded Portrait Camera Stage
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            val targetAspect = 3f / 4f
            val availableW = maxWidth
            val availableH = maxHeight
            val frameWidth = if (availableW > 0.dp && availableH > 0.dp) {
                val widthLimitedHeight = availableW / targetAspect
                if (widthLimitedHeight <= availableH) availableW else availableH * targetAspect
            } else {
                availableW
            }
            val frameHeight = if (frameWidth > 0.dp) frameWidth / targetAspect else availableH

            Box(
                modifier = Modifier
                    .size(width = frameWidth, height = frameHeight)
                    .clip(RoundedCornerShape(24.dp))
                    .clipToBounds()
                    .background(Color(0xFF0B0908))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(24.dp))
                    .testTag("camera_vision_3_4_frame"),
                contentAlignment = Alignment.Center
            ) {
                if (hasCameraPermission) {
                    key(useFrontCamera) {
                        AndroidView(
                            factory = { ctx ->
                                PreviewView(ctx).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                    scaleType = PreviewView.ScaleType.FILL_CENTER
                                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                    cameraController.bind(
                                        lifecycleOwner = lifecycleOwner,
                                        previewView = this,
                                        useFrontCamera = useFrontCamera,
                                        onJpegFrame = onFrameForGemini
                                    )
                                }
                            },
                            update = { previewView ->
                                cameraController.bindIfNeeded(
                                    lifecycleOwner = lifecycleOwner,
                                    previewView = previewView,
                                    useFrontCamera = useFrontCamera,
                                    onJpegFrame = onFrameForGemini
                                )
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(useFrontCamera) {
                                    detectTransformGestures { _, _, zoom, _ ->
                                        if (zoom != 1f) {
                                            cameraController.applyPinchZoom(zoom)
                                        }
                                    }
                                }
                                .pointerInput(useFrontCamera) {
                                    detectTapGestures { offset ->
                                        cameraController.tapToFocus(offset.x, offset.y)
                                    }
                                }
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .padding(horizontal = 20.dp)
                            .widthIn(max = 300.dp)
                            .claySurface(palette, cornerRadius = 24.dp)
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Camera unavailable",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        Text(
                            text = "Allow Camera access so JARVIS can inspect objects, documents, and your surroundings in real time.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary,
                            textAlign = TextAlign.Center
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                                tone = ClayTone.SOFT,
                                cornerRadius = 15.dp,
                                onClick = onCloseCamera
                            ) {
                                Text("Close", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                            }
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .testTag("camera_grant_permission_button"),
                                tone = ClayTone.PRIMARY,
                                cornerRadius = 15.dp,
                                onClick = onRequestCameraPermission
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Filled.Refresh, null, tint = Color.White, modifier = Modifier.size(15.dp))
                                    Text("Allow", style = MaterialTheme.typography.labelLarge, color = Color.White)
                                }
                            }
                        }
                    }
                }

                // Non-Blocking Centered Lens Switch Pill Toast ("Front camera" / "Rear camera")
                androidx.compose.animation.AnimatedVisibility(
                    visible = !cameraSwitchNotice.isNullOrBlank(),
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.Center)
                ) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.74f))
                            .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                            .padding(horizontal = 16.dp, vertical = 9.dp)
                            .testTag("camera_lens_switch_toast"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Cameraswitch,
                            contentDescription = null,
                            tint = Color(0xFFF07A5B),
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = cameraSwitchNotice.orEmpty(),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White
                        )
                    }
                }
            }
        }

        // 3. Bottom Dock (Cleanly Outside the 3:4 Viewfinder): Caption Card + 3 Circular Sculpted Controls
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (liveState.liveUserTranscript.isNotBlank() || liveState.liveAssistantTranscript.isNotBlank()) {
                val captionSurface = if (palette.isDark) Color(0xEB231E1A) else Color(0xF0FCFBF8)
                val captionInk = if (palette.isDark) Color(0xFFF4EEE6) else Color(0xFF1F1B18)
                val captionSub = if (palette.isDark) Color(0xFFA89C8E) else Color(0xFF6B6259)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 420.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(captionSurface)
                        .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(20.dp))
                        .padding(horizontal = 15.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    if (liveState.liveUserTranscript.isNotBlank()) {
                        Text(
                            text = "You: ${liveState.liveUserTranscript}",
                            style = MaterialTheme.typography.bodySmall,
                            color = captionSub,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (liveState.liveAssistantTranscript.isNotBlank()) {
                        Text(
                            text = liveState.liveAssistantTranscript,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = captionInk,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 340.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.Top
            ) {
                // 1. Left: 56dp Circular Warm Clay Mute Button
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(
                        modifier = Modifier.size(64.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .size(56.dp)
                                .testTag("camera_mute_button"),
                            tone = if (liveState.isMuted) ClayTone.PRIMARY else ClayTone.SOFT,
                            cornerRadius = 28.dp,
                            onClick = onToggleMute
                        ) {
                            Icon(
                                imageVector = if (liveState.isMuted) Icons.Outlined.MicOff else Icons.Outlined.Mic,
                                contentDescription = if (liveState.isMuted) "Unmute microphone" else "Mute microphone",
                                tint = if (liveState.isMuted) Color.White else palette.ink,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }
                    Text(
                        text = if (liveState.isMuted) "Unmute" else "Mute",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = Color(0xFFFFFDF9),
                        maxLines = 1
                    )
                }

                // 2. Center: 64dp Crimson-Red End / Start Button (Double-tap cuts session & exits to Home Hub)
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(
                        modifier = Modifier.size(64.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .size(64.dp)
                                .testTag("camera_toggle_live_vision_button"),
                            tone = if (liveState.isActive) ClayTone.DANGER else ClayTone.PRIMARY,
                            cornerRadius = 32.dp,
                            hapticStyle = HapticStyle.MEDIUM,
                            onClick = {
                                val nowMs = SystemClock.uptimeMillis().coerceAtLeast(1L)
                                val withinDoubleTapWindow =
                                    lastHangupTapAtMs > 0L && (nowMs - lastHangupTapAtMs) <= 600L
                                when {
                                    withinDoubleTapWindow -> {
                                        lastHangupTapAtMs = 0L
                                        onExitToHome()
                                    }
                                    liveState.isActive -> {
                                        lastHangupTapAtMs = nowMs
                                        onToggleLiveVision()
                                    }
                                    else -> {
                                        lastHangupTapAtMs = 0L
                                        onToggleLiveVision()
                                    }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (liveState.isActive) Icons.Filled.CallEnd else Icons.Filled.Videocam,
                                contentDescription = if (liveState.isActive) "End live camera session" else "Start live camera session",
                                tint = Color.White,
                                modifier = Modifier.size(25.dp)
                            )
                        }
                    }
                    Text(
                        text = if (liveState.isActive) "End" else "Start",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = Color(0xFFFFFDF9),
                        maxLines = 1
                    )
                }

                // 3. Right: 56dp Terracotta Aperture "Ask Photo" Button
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(
                        modifier = Modifier.size(64.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .size(56.dp)
                                .testTag("camera_snapshot_to_chat_button"),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 28.dp,
                            enabled = hasCameraPermission,
                            hapticStyle = HapticStyle.MEDIUM,
                            onClick = onCaptureSnapshotToChat
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Camera,
                                contentDescription = "Ask Photo",
                                tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Text(
                        text = "Ask Photo",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = Color(0xFFFFFDF9),
                        maxLines = 1
                    )
                }
            }
        }
    }
}
