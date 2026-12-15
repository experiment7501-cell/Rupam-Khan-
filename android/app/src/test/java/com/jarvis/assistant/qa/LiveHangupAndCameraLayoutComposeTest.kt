package com.jarvis.assistant.qa

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.data.LiveSessionUiState
import com.jarvis.assistant.ui.components.ChatCameraCaptureModal
import com.jarvis.assistant.ui.screens.CameraVisionScreen
import com.jarvis.assistant.ui.screens.LiveVoiceScreen
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.vision.CameraVisionController
import com.jarvis.assistant.vision.ScreenVisionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * Verifies:
 * 1. Live Voice double-tap Hang-up behavior:
 *    - Single tap on End stops the active call immediately without exiting to Home Hub.
 *    - Rapid double-tap (within 600ms) cuts everything and invokes onExitToHome without restarting the call.
 *    - Tapping Call after the 600ms window cleanly starts a new session.
 * 2. Live Vision 3:4 Studio Layout & double-tap Hang-up behavior:
 *    - Viewfinder frame enforces an exact 3:4 portrait ratio with top and bottom controls cleanly outside.
 *    - Single tap stops Live Vision; rapid double-tap invokes onExitToHome without restarting.
 * 3. In-Chat Camera Capture Overlay (`renderAsFullscreenOverlay = true`):
 *    - Renders full-screen inside the Activity window with zero clipped bottom shutter/dock controls.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class LiveHangupAndCameraLayoutComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun liveVoiceScreen_singleTapEndsCall_doubleTapExitsToHomeWithoutRestart(): Unit {
        val stateHolder = mutableStateOf(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LISTENING,
                isMuted = false,
                sessionStartedAtMs = System.currentTimeMillis() - 4_000L
            )
        )
        var startCalls = 0
        var stopCalls = 0
        var exitToHomeCalls = 0

        composeRule.setContent {
            JarvisClayTheme(themeMode = "light") {
                val level = remember { mutableFloatStateOf(0.2f) }
                LiveVoiceScreen(
                    liveState = stateHolder.value,
                    screenVisionState = ScreenVisionState(),
                    language = AssistantLanguage.ENGLISH,
                    audioLevelState = level,
                    onStartLive = {
                        startCalls++
                        stateHolder.value = stateHolder.value.copy(
                            connectionState = LiveConnectionState.LISTENING,
                            sessionStartedAtMs = System.currentTimeMillis()
                        )
                    },
                    onStopLive = {
                        stopCalls++
                        stateHolder.value = stateHolder.value.copy(
                            connectionState = LiveConnectionState.IDLE,
                            sessionStartedAtMs = 0L
                        )
                    },
                    onToggleMute = {},
                    onToggleCaptions = {},
                    onToggleScreenVision = {},
                    onSwitchToCamera = {},
                    onMinimize = {},
                    onExitToHome = { exitToHomeCalls++ }
                )
            }
        }

        composeRule.waitForIdle()
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_000L))

        // Tap 1: ends the active call immediately, stays on LiveVoiceScreen
        composeRule.onNodeWithTag("live_call_toggle_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, stopCalls)
        assertEquals(0, exitToHomeCalls)
        assertEquals(0, startCalls)

        // Tap 2 within 600ms: immediately routes to Home Hub without restarting call
        ShadowSystemClock.advanceBy(Duration.ofMillis(180L))
        composeRule.onNodeWithTag("live_call_toggle_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, exitToHomeCalls)
        assertEquals(0, startCalls)

        // After 600ms window clears, tapping Call cleanly starts a new session
        ShadowSystemClock.advanceBy(Duration.ofMillis(750L))
        composeRule.onNodeWithTag("live_call_toggle_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, startCalls)
        assertEquals(1, exitToHomeCalls)
    }

    @Test
    fun cameraVisionScreen_frames3by4ViewfinderOutsideControls_andDoubleTapHangupExitsToHome(): Unit {
        val stateHolder = mutableStateOf(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LISTENING,
                cameraVisionActive = true,
                sessionStartedAtMs = System.currentTimeMillis() - 3_000L
            )
        )
        var toggleCalls = 0
        var exitToHomeCalls = 0
        val controller = CameraVisionController(ApplicationProvider.getApplicationContext())

        composeRule.setContent {
            JarvisClayTheme(themeMode = "dark") {
                Box(modifier = Modifier.size(width = 412.dp, height = 915.dp)) {
                    CameraVisionScreen(
                        hasCameraPermission = false,
                        liveState = stateHolder.value,
                        isTorchOn = false,
                        useFrontCamera = false,
                        cameraController = controller,
                        onRequestCameraPermission = {},
                        onFrameForGemini = {},
                        onFlipCamera = {},
                        onToggleMute = {},
                        onCloseCamera = {},
                        onExitToHome = { exitToHomeCalls++ },
                        onToggleLiveVision = {
                            toggleCalls++
                            val nextActive = !stateHolder.value.isActive
                            stateHolder.value = stateHolder.value.copy(
                                connectionState = if (nextActive) LiveConnectionState.LISTENING else LiveConnectionState.IDLE,
                                cameraVisionActive = nextActive,
                                sessionStartedAtMs = if (nextActive) System.currentTimeMillis() else 0L
                            )
                        },
                        onToggleTorch = {},
                        onCaptureSnapshotToChat = {}
                    )
                }
            }
        }

        composeRule.waitForIdle()

        // Verify 3:4 frame dimensions and that top & bottom controls stay cleanly outside the frame
        val frameBounds = composeRule.onNodeWithTag("camera_vision_3_4_frame")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        val topCloseBounds = composeRule.onNodeWithTag("camera_close_button")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        val bottomEndBounds = composeRule.onNodeWithTag("camera_toggle_live_vision_button")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot

        assertTrue("3:4 frame width should be positive", frameBounds.width > 0f)
        assertTrue("3:4 frame height should be positive", frameBounds.height > 0f)
        val aspectRatio = frameBounds.width / frameBounds.height
        assertEquals("Live Vision frame must be 3:4 portrait", 0.75f, aspectRatio, 0.03f)
        assertTrue("Top controls must sit above 3:4 frame", topCloseBounds.bottom <= frameBounds.top + 2f)
        assertTrue("Bottom controls must sit below 3:4 frame", bottomEndBounds.top >= frameBounds.bottom - 2f)

        // Tap 1 on End: stops live vision immediately without exiting to Home Hub
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_000L))
        composeRule.onNodeWithTag("camera_toggle_live_vision_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, toggleCalls)
        assertEquals(0, exitToHomeCalls)

        // Tap 2 within 600ms: cuts everything and goes straight to Home Hub without restarting
        ShadowSystemClock.advanceBy(Duration.ofMillis(200L))
        composeRule.onNodeWithTag("camera_toggle_live_vision_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, toggleCalls)
        assertEquals(1, exitToHomeCalls)
    }

    @Test
    fun chatCameraCaptureModal_fullscreenOverlayKeepsBottomDockUnclippedAndClosesCleanly(): Unit {
        val isOpenState = mutableStateOf(true)
        var closeCalls = 0

        composeRule.setContent {
            JarvisClayTheme(themeMode = "dark") {
                Box(modifier = Modifier.size(width = 412.dp, height = 915.dp)) {
                    ChatCameraCaptureModal(
                        isOpen = isOpenState.value,
                        hasCustomApiKey = true,
                        onClose = {
                            closeCalls++
                            isOpenState.value = false
                        },
                        onAttachMedia = {},
                        onPickFromGallery = {},
                        renderAsFullscreenOverlay = true
                    )
                }
            }
        }

        composeRule.waitForIdle()

        val rootBounds = composeRule.onNodeWithTag("chat_camera_capture_modal")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        val shutterBounds = composeRule.onNodeWithTag("chat_camera_shutter_button")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        val galleryBounds = composeRule.onNodeWithTag("chat_camera_gallery_button")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        val systemBounds = composeRule.onNodeWithTag("chat_camera_system_button")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot

        // Bottom dock buttons must never clip past the bottom edge of the fullscreen overlay
        assertTrue("Shutter button must stay completely above bottom edge", shutterBounds.bottom <= rootBounds.bottom)
        assertTrue("Gallery button must stay completely above bottom edge", galleryBounds.bottom <= rootBounds.bottom)
        assertTrue("System camera button must stay completely above bottom edge", systemBounds.bottom <= rootBounds.bottom)

        // Closing overlay works cleanly via normal click (no secondary Dialog window drop)
        composeRule.onNodeWithTag("chat_camera_close_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, closeCalls)
        composeRule.onNodeWithTag("chat_camera_capture_modal").assertDoesNotExist()
    }
}
