package com.jarvis.assistant.ui.screens

import android.view.ViewGroup
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
 * Fullscreen Live Camera Vision Screen matching `src/components/LiveVisionMode.tsx` 1:1.
 * Edge-to-edge CameraX viewfinder, top/bottom contrast scrims, top status pill,
 * non-blocking 1.2s lens switch pill toast, and 3 circular sculpted controls (`Mute`, `End`, `Ask Photo`).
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
                .height(140.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.68f),
                            Color.Black.copy(alpha = 0.25f),
                            Color.Transparent
                        )
                    )
                )
        )

        // 3. Bottom Contrast Gradient Scrim
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.Black.copy(alpha = 0.55f),
                            Color.Black.copy(alpha = 0.86f)
                        )
                    )
                )
        )

        // 4. Top Overlay Header Bar (Close X · Status Pill · Torch + Flip Camera)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Top-Left: Circular Close Button
            ClayButtonContainer(
                modifier = Modifier
                    .size(44.dp)
                    .testTag("camera_close_button"),
                tone = ClayTone.SOFT,
                cornerRadius = 22.dp,
                onClick = onCloseCamera
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Close live camera",
                    tint = palette.ink,
                    modifier = Modifier.size(20.dp)
                )
            }

            // Top-Center: Clean Single-Line Status Pill
            val statusDotColor = when {
                liveState.connectionState.isTerminalError -> Color(0xFFC93B3B)
                liveState.connectionState == LiveConnectionState.SPEAKING -> Color(0xFF317474)
                liveState.isConnected -> Color(0xFF2C6E63)
                liveState.connectionState == LiveConnectionState.CONNECTING ||
                    liveState.connectionState == LiveConnectionState.RECONNECTING -> Color(0xFFD97706)
                else -> Color(0xFF2C6E63)
            }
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
                else -> "Live Camera · Ready"
            }

            Row(
                modifier = Modifier
                    .padding(horizontal = 8.dp)
                    .widthIn(max = 210.dp)
                    .clip(CircleShape)
                    .background(Color(0xD9191512))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(statusDotColor, CircleShape)
                )
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = Color(0xFFF6F2EA),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Top-Right: Circular Torch Toggle + Circular Camera Flip
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ClayButtonContainer(
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("camera_torch_button"),
                    tone = if (isTorchOn && !useFrontCamera) ClayTone.PRIMARY else ClayTone.SOFT,
                    cornerRadius = 22.dp,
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
                        modifier = Modifier.size(19.dp)
                    )
                }

                ClayButtonContainer(
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("camera_flip_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 22.dp,
                    onClick = onFlipCamera
                ) {
                    Icon(
                        imageVector = Icons.Filled.Cameraswitch,
                        contentDescription = if (useFrontCamera) "Switch to rear camera" else "Switch to front camera",
                        tint = palette.ink,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }

        // 5. Non-Blocking Centered Lens Switch Pill Toast ("Front camera" / "Rear camera", 1.2s)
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

        // 6. Camera Permission or Terminal Error Center Card
        if (!hasCameraPermission) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp)
                    .widthIn(max = 320.dp)
                    .claySurface(palette, cornerRadius = 28.dp)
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
                        cornerRadius = 16.dp,
                        onClick = onCloseCamera
                    ) {
                        Text(
                            text = "Close",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.ink
                        )
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .testTag("camera_grant_permission_button"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 16.dp,
                        onClick = onRequestCameraPermission
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Allow",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }

        // 7. Bottom Captions Overlay + 3 Sculpted Circular Controls (`Mute`, `End`, `Ask Photo`)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 104.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (liveState.liveUserTranscript.isNotBlank() || liveState.liveAssistantTranscript.isNotBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 420.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0xE0191512))
                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(24.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (liveState.liveUserTranscript.isNotBlank()) {
                        Text(
                            text = "You: ${liveState.liveUserTranscript}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFD4C9BC),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (liveState.liveAssistantTranscript.isNotBlank()) {
                        Text(
                            text = liveState.liveAssistantTranscript,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = Color(0xFFF6F2EA),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // 3 Circular Sculpted Controls Row matching LiveVisionMode.tsx footer
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 360.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 1. Left: Mute / Unmute (56dp circular button)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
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
                            imageVector = if (liveState.isMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                            contentDescription = if (liveState.isMuted) "Unmute microphone" else "Mute microphone",
                            tint = if (liveState.isMuted) Color.White else palette.ink,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    Text(
                        text = if (liveState.isMuted) "Unmute" else "Mute",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFEAE2D7)
                    )
                }

                // 2. Center: 64dp Crimson-Red End (or Start Live Vision) Button
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .size(64.dp)
                            .testTag("camera_toggle_live_vision_button"),
                        tone = ClayTone.DANGER,
                        cornerRadius = 32.dp,
                        hapticStyle = HapticStyle.MEDIUM,
                        onClick = onToggleLiveVision
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CallEnd,
                            contentDescription = if (liveState.isActive) "End live camera session" else "Start live camera session",
                            tint = Color.White,
                            modifier = Modifier.size(25.dp)
                        )
                    }
                    Text(
                        text = "End",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFEAE2D7)
                    )
                }

                // 3. Right: 56dp Terracotta "Ask Photo" Button
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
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
                            imageVector = Icons.Filled.CameraAlt,
                            contentDescription = "Ask Photo",
                            tint = Color.White,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    Text(
                        text = "Ask Photo",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFEAE2D7)
                    )
                }
            }
        }
    }
}
