package com.jarvis.assistant.qa

import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.CompanionStatus
import com.jarvis.assistant.data.DevicePermissionsHealth
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.data.LiveSessionUiState
import com.jarvis.assistant.ui.screens.HomeHubScreen
import com.jarvis.assistant.ui.screens.LiveVoiceScreen
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.vision.ScreenVisionState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies Web v87 Live Voice Mic Mute 1:1 parity across both LiveVoiceScreen and HomeHubScreen:
 * - Muting transitions caption to "Microphone muted" and button to "Unmute"
 * - Speaking while muted switches caption to "JARVIS is speaking..." and returns to "Microphone muted" when done
 * - Minimized Home Hub displays "Live Voice Muted" pill, companion 1-tap mute button, "Muted" orb core, and unmute subtitle
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveVoiceMuteParityComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun liveVoiceScreen_muteToggleAndSpeakingTransition_matchWebV87Parity(): Unit {
        val stateHolder = mutableStateOf(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LISTENING,
                isMuted = false,
                screenVisionActive = true,
                sessionStartedAtMs = System.currentTimeMillis() - 3_000L
            )
        )

        composeRule.setContent {
            JarvisClayTheme(themeMode = "light") {
                val level = remember { mutableFloatStateOf(0.25f) }
                LiveVoiceScreen(
                    liveState = stateHolder.value,
                    screenVisionState = ScreenVisionState(active = true, framesStreamed = 55),
                    language = AssistantLanguage.ENGLISH,
                    audioLevelState = level,
                    onStartLive = {},
                    onStopLive = {},
                    onToggleMute = {
                        stateHolder.value = stateHolder.value.copy(isMuted = !stateHolder.value.isMuted)
                    },
                    onToggleCaptions = {},
                    onToggleScreenVision = {},
                    onSwitchToCamera = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Listening to your voice...").assertIsDisplayed()
        composeRule.onNodeWithText("Mute").assertIsDisplayed()
        composeRule.onNodeWithTag("live_screen_vision_badge").assertDoesNotExist()
        composeRule.onNodeWithTag("screen_share_incognito_pill").assertDoesNotExist()

        // Tap Mute -> switches to Web v87 muted state ("Microphone muted" + "Unmute")
        composeRule.onNodeWithTag("live_mute_button").performClick()
        composeRule.waitForIdle()
        assertTrue(stateHolder.value.isMuted)
        composeRule.onNodeWithText("Microphone muted").assertIsDisplayed()
        composeRule.onNodeWithText("Unmute").assertIsDisplayed()

        // While muted, JARVIS speaks -> switches cleanly to speaking state, then back to muted
        composeRule.runOnIdle {
            stateHolder.value = stateHolder.value.copy(connectionState = LiveConnectionState.SPEAKING)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("JARVIS is speaking...").assertIsDisplayed()

        composeRule.runOnIdle {
            stateHolder.value = stateHolder.value.copy(connectionState = LiveConnectionState.LISTENING)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Microphone muted").assertIsDisplayed()

        // Tap Unmute -> returns to live listening state
        composeRule.onNodeWithTag("live_mute_button").performClick()
        composeRule.waitForIdle()
        assertFalse(stateHolder.value.isMuted)
        composeRule.onNodeWithText("Listening to your voice...").assertIsDisplayed()
        composeRule.onNodeWithText("Mute").assertIsDisplayed()
    }

    @Test
    fun homeHubScreen_whenLiveVoiceMuted_mirrorsWebV87AndSupportsOneTapUnmute(): Unit {
        val stateHolder = mutableStateOf(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LISTENING,
                isMuted = true,
                screenVisionActive = true,
                sessionStartedAtMs = System.currentTimeMillis() - 5_000L
            )
        )

        composeRule.setContent {
            JarvisClayTheme(themeMode = "light") {
                val level = remember { mutableFloatStateOf(0.15f) }
                HomeHubScreen(
                    settings = JarvisSettings(allTimeBgVoice = true),
                    userName = "Sir",
                    permissions = DevicePermissionsHealth(),
                    liveState = stateHolder.value,
                    audioLevelState = level,
                    companionStatus = CompanionStatus(),
                    screenVisionState = ScreenVisionState(active = true, framesStreamed = 55),
                    pendingRemindersCount = 0,
                    memoriesCount = 0,
                    contactsCount = 0,
                    onOrbTap = {
                        if (stateHolder.value.isActive && stateHolder.value.isMuted) {
                            stateHolder.value = stateHolder.value.copy(isMuted = false)
                        }
                    },
                    onToggleAllTimeVoice = {},
                    onSelectTab = {},
                    onOpenSheet = {},
                    onQuickPrompt = {},
                    onToggleLiveMute = {
                        stateHolder.value = stateHolder.value.copy(isMuted = !stateHolder.value.isMuted)
                    }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Live Voice Muted").assertIsDisplayed()
        composeRule.onNodeWithText("Live Voice muted — tap orb to unmute").assertIsDisplayed()
        composeRule.onNodeWithText("Muted").assertIsDisplayed()
        composeRule.onNodeWithTag("home_live_mute_toggle_button").assertIsDisplayed()
        composeRule.onNodeWithTag("home_incognito_toggle_button").assertDoesNotExist()

        // Tapping companion mute toggle unmutes live voice immediately
        composeRule.onNodeWithTag("home_live_mute_toggle_button").performClick()
        composeRule.waitForIdle()
        assertFalse(stateHolder.value.isMuted)
        composeRule.onNodeWithText("All-Time Voice Active").assertIsDisplayed()
        composeRule.onNodeWithText("Listening").assertIsDisplayed()
    }
}
