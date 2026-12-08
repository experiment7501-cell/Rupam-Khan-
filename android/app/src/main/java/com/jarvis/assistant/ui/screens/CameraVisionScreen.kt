package com.jarvis.assistant.ui.screens

import android.view.ViewGroup
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jarvis.assistant.data.LiveSessionUiState
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.vision.CameraVisionController
import java.util.Locale

@Composable
fun CameraVisionScreen(
    hasCameraPermission: Boolean,
    liveState: LiveSessionUiState,
    isTorchOn: Boolean,
    cameraController: CameraVisionController,
    onRequestCameraPermission: () -> Unit,
    onFrameForGemini: (String) -> Unit,
    onToggleLiveVision: () -> Unit,
    onToggleTorch: () -> Unit,
    onCaptureSnapshotToChat: () -> Unit
) {
    val palette = JarvisTheme.clay
    val lifecycleOwner = LocalLifecycleOwner.current
    val zoomRatio by cameraController.zoomRatio.collectAsState()
    val framesStreamed by cameraController.framesStreamed.collectAsState()
    var useFrontCamera by remember { mutableStateOf(false) }
    var isExpandedViewfinder by remember { mutableStateOf(true) }
    var frameIntervalMs by remember { mutableLongStateOf(CameraVisionController.DEFAULT_FRAME_INTERVAL_MS) }

    val framePadding by animateDpAsState(
        targetValue = if (isExpandedViewfinder) 4.dp else 18.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy),
        label = "cameraFramePadding"
    )
    val frameCorner by animateDpAsState(
        targetValue = if (isExpandedViewfinder) 28.dp else 36.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy),
        label = "cameraFrameCorner"
    )

    DisposableEffect(Unit) {
        onDispose {
            cameraController.unbind()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 102.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Live Camera Vision",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.ink
                )
                val fpsLabel = if (frameIntervalMs <= 1000L) "1 FPS" else "0.5 FPS"
                Text(
                    text = if (liveState.isActive) {
                        "Streaming $fpsLabel · ${String.format(Locale.US, "%.1fx", zoomRatio)} · $framesStreamed frames"
                    } else {
                        "Tap Start Vision to talk while JARVIS sees ($fpsLabel)"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (liveState.isActive) palette.tealAccentText else palette.inkMuted
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ClayButtonContainer(
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("camera_fps_toggle_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 15.dp,
                    onClick = {
                        val next = if (frameIntervalMs <= 1000L) 2000L else 1000L
                        frameIntervalMs = next
                        cameraController.setFrameIntervalMs(next)
                    }
                ) {
                    Text(
                        text = if (frameIntervalMs <= 1000L) "1 FPS" else "0.5 FPS",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.ink,
                        modifier = Modifier.padding(horizontal = 10.dp)
                    )
                }
                ClayButtonContainer(
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("camera_expand_toggle_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 15.dp,
                    onClick = { isExpandedViewfinder = !isExpandedViewfinder }
                ) {
                    Icon(
                        imageVector = if (isExpandedViewfinder) Icons.Filled.CloseFullscreen else Icons.Filled.OpenInFull,
                        contentDescription = if (isExpandedViewfinder) "Compact Viewfinder" else "Expand Viewfinder",
                        tint = palette.ink,
                        modifier = Modifier.size(19.dp)
                    )
                }
                ClayButtonContainer(
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("camera_torch_button"),
                    tone = if (isTorchOn) ClayTone.PRIMARY else ClayTone.SOFT,
                    cornerRadius = 15.dp,
                    enabled = !useFrontCamera,
                    onClick = onToggleTorch
                ) {
                    Icon(
                        imageVector = if (isTorchOn) Icons.Filled.FlashlightOn else Icons.Filled.FlashlightOff,
                        contentDescription = "Toggle Flashlight",
                        tint = if (isTorchOn) Color.White else palette.ink,
                        modifier = Modifier.size(20.dp)
                    )
                }
                ClayButtonContainer(
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("camera_flip_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 15.dp,
                    onClick = { useFrontCamera = !useFrontCamera }
                ) {
                    Icon(
                        imageVector = Icons.Filled.Cameraswitch,
                        contentDescription = "Flip Camera",
                        tint = palette.ink,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // Sculpted Clay CameraX Viewfinder Frame
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = framePadding)
                .claySurface(palette, cornerRadius = frameCorner)
                .padding(6.dp)
                .clip(RoundedCornerShape((frameCorner.value - 5f).coerceAtLeast(16f).dp)),
            contentAlignment = Alignment.Center
        ) {
            if (!hasCameraPermission) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Camera permission needed",
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.ink
                    )
                    Text(
                        text = "Allow Camera access so JARVIS can read documents, identify objects, and guide you live.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.inkSecondary
                    )
                    ClayButtonContainer(
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("camera_grant_permission_button"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 16.dp,
                        onClick = onRequestCameraPermission
                    ) {
                        Text(
                            text = "Allow Camera",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 20.dp)
                        )
                    }
                }
            } else {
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
                        if (cameraController.isUsingFrontCamera.value != useFrontCamera || !cameraController.isBound.value) {
                            cameraController.bind(
                                lifecycleOwner = lifecycleOwner,
                                previewView = previewView,
                                useFrontCamera = useFrontCamera,
                                onJpegFrame = onFrameForGemini
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, _, zoom, _ ->
                                if (zoom != 1f) {
                                    cameraController.applyPinchZoom(zoom)
                                }
                            }
                        }
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                cameraController.tapToFocus(offset.x, offset.y)
                            }
                        }
                )

                // Live AI Vision Caption Overlay at bottom of viewfinder
                if (liveState.liveAssistantTranscript.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(12.dp)
                            .claySurface(palette, cornerRadius = 18.dp)
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = liveState.liveAssistantTranscript,
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.ink,
                            maxLines = 3
                        )
                    }
                }
            }
        }

        // Bottom Camera Action Strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ClayButtonContainer(
                modifier = Modifier
                    .weight(1f)
                    .height(54.dp)
                    .testTag("camera_toggle_live_vision_button"),
                tone = if (liveState.isActive) ClayTone.DANGER else ClayTone.TEAL,
                cornerRadius = 18.dp,
                hapticStyle = HapticStyle.MEDIUM,
                onClick = onToggleLiveVision
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (liveState.isActive) Icons.Filled.CallEnd else Icons.Filled.Mic,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = if (liveState.isActive) "Stop Live Vision" else "Start Live Vision",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White
                    )
                }
            }

            ClayButtonContainer(
                modifier = Modifier
                    .height(54.dp)
                    .testTag("camera_snapshot_to_chat_button"),
                tone = ClayTone.SOFT,
                cornerRadius = 18.dp,
                enabled = hasCameraPermission,
                onClick = onCaptureSnapshotToChat
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.CameraAlt,
                        contentDescription = "Snapshot to Chat",
                        tint = palette.ink,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Snap",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.ink
                    )
                }
            }
        }
    }
}
