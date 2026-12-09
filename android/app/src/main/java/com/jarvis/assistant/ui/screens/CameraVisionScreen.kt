package com.jarvis.assistant.ui.screens

import android.view.ViewGroup
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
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
 * Exact 1:1 Fullscreen Live Camera Vision Screen matching reference screenshot Image 40:
 * - Edge-to-edge CameraX viewfinder with top/bottom contrast scrims
 * - Top bar: 48dp circular warm-white clay Close (left), clean centered white status text,
 *   and two 48dp circular warm-white clay Torch + Flip buttons (right)
 * - Non-blocking 1.2s lens switch pill toast
 * - Bottom frosted warm clay caption card + 3 circular sculpted controls (`Mute` 56dp, `End` 64dp crimson, `Ask Photo` 56dp terracotta aperture)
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
    onToggleLiveVision: () -> Unit,
    onToggleTorch: () -> Unit,
    onCaptureSnapshotToChat: () -> Unit
) {
    val palette = JarvisTheme.clay
    val lifecycleOwner = LocalLifecycleOwner.current
    var flipSpinTarget by remember { mutableFloatStateOf(0f) }
    val flipRotation by animateFloatAsState(
        targetValue = flipSpinTarget,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 300f),
        label = "cameraFlipRotation"
    )

    DisposableEffect(Unit) {
        onDispose {
            cameraController.unbind()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF14110F))
            .testTag("camera_vision_fullscreen_root")
    ) {
        // 1. Edge-to-Edge CameraX PreviewView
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
        }

        // 2. Top Contrast Gradient Scrim
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(144.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.65f),
                            Color.Black.copy(alpha = 0.22f),
                            Color.Transparent
                        )
                    )
                )
        )

        // 3. Bottom Contrast Gradient Scrim
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.Black.copy(alpha = 0.45f),
                            Color.Black.copy(alpha = 0.85f)
                        )
                    )
                )
        )

        // 4. Top Overlay Header Bar matching Image 40
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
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

            // Top-Center: Clean crisp white status label matching Image 40
            val statusLabel = when {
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
                else -> "Connecting camera..."
            }

            Text(
                text = statusLabel,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = Color(0xFFFFFDF9),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 10.dp)
            )

            // Top-Right: 48dp Circular Torch + 48dp Circular Flip Buttons
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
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

        // 5. Non-Blocking Centered Lens Switch Pill Toast ("Front camera" / "Rear camera")
        AnimatedVisibility(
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

        // 6. Camera Permission Center Card
        if (!hasCameraPermission) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp)
                    .widthIn(max = 320.dp)
                    .claySurface(palette, cornerRadius = 26.dp)
                    .padding(24.dp),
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

        // 7. Bottom Frosted Caption Card + 3 Circular Sculpted Controls (`Mute`, `End`, `Ask Photo`) matching Image 40
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (liveState.liveUserTranscript.isNotBlank() || liveState.liveAssistantTranscript.isNotBlank()) {
                val captionSurface = if (palette.isDark) Color(0xEB231E1A) else Color(0xF0FCFBF8)
                val captionInk = if (palette.isDark) Color(0xFFF4EEE6) else Color(0xFF1F1B18)
                val captionSub = if (palette.isDark) Color(0xFFA89C8E) else Color(0xFF6B6259)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 420.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(captionSurface)
                        .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(22.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (liveState.liveUserTranscript.isNotBlank()) {
                        Text(
                            text = "You: ${liveState.liveUserTranscript}",
                            style = MaterialTheme.typography.bodySmall,
                            color = captionSub,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (liveState.liveAssistantTranscript.isNotBlank()) {
                        Text(
                            text = liveState.liveAssistantTranscript,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = captionInk,
                            maxLines = 3,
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

                // 2. Center: 64dp Crimson-Red End Button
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
                            onClick = onToggleLiveVision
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
