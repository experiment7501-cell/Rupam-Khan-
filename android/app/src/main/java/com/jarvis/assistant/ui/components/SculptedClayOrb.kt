package com.jarvis.assistant.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.data.LiveConnectionState

/**
 * Delegates to `JarvisClayOrb` so all screens (`HomeHubScreen` & `LiveVoiceScreen`)
 * render the unified 1:1 3D Terracotta Sculpted Clay Orb with 5 RMS equalizer bars.
 */
@Composable
fun SculptedClayOrb(
    connectionState: LiveConnectionState,
    audioLevelState: State<Float>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 188.dp,
    isMuted: Boolean = false
) {
    JarvisClayOrb(
        connectionState = connectionState,
        audioLevelState = audioLevelState,
        onClick = onClick,
        modifier = modifier,
        size = size,
        isMuted = isMuted
    )
}
