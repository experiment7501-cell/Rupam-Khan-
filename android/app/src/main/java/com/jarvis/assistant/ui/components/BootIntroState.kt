package com.jarvis.assistant.ui.components

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.jarvis.assistant.audio.JarvisBootSoundEngine
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import kotlinx.coroutines.delay

/**
 * Exact 4-Beat Cold-Launch Choreography Phases matching `JarvisLaunchIntro.tsx`:
 * - BOOT (0ms – 780ms): Top bar fade-in, centered orb scale-in, teal calibration sweep arc,
 *   diagonal specular sheen, terracotta status dot + "Calibrating voice & memory...".
 * - LOCK (780ms – 1160ms): Orb morphs JARVIS -> Mic + "Tap to Speak", status morphs to
 *   teal dot + "Ready when you are", dual coral sonar ripples fire, C5->G5->D6 bell-marimba chime.
 * - READY (1160ms – 1950ms): Greeting + orb glide smoothly into Home Hub resting offset,
 *   top utility pills glide down, lower hub cards cascade (45ms stagger), glass dock rises.
 * - DONE (1950ms+): Settled live interactive state; intro dot fades cleanly away.
 */
enum class BootIntroPhase {
    BOOT,
    LOCK,
    READY,
    DONE;

    val isIntroActive: Boolean get() = this != DONE
    val isSecondaryUiVisible: Boolean get() = this == READY || this == DONE
}

/**
 * Expo ease-out curve matching `EASE_OUT_EXPO = [0.16, 1, 0.3, 1]` from the original app.
 */
val EaseOutExpo = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

/**
 * Session-scoped launch guard so the 1.95s boot choreography & studio sound
 * play on every fresh app launch and reopen after closing, while never replaying
 * on screen rotation, configuration changes, tab switches, or sheet dismissals.
 */
object BootIntroSessionGuard {
    @Volatile
    var hasCompletedColdBootIntro: Boolean = false

    @Volatile
    private var wasBackgrounded: Boolean = false

    @Volatile
    private var suppressNextResumeIntro: Boolean = false

    var launchToken by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    fun onActivityCreated(isFreshLaunch: Boolean) {
        if (isFreshLaunch) {
            hasCompletedColdBootIntro = false
            wasBackgrounded = false
            launchToken++
        }
    }

    fun suppressNextForegroundReplay() {
        suppressNextResumeIntro = true
    }

    fun onActivityStarted() {
        if (wasBackgrounded) {
            wasBackgrounded = false
            if (suppressNextResumeIntro) {
                suppressNextResumeIntro = false
            } else {
                hasCompletedColdBootIntro = false
                launchToken++
            }
        }
    }

    fun onActivityStopped(isConfigurationChange: Boolean) {
        if (!isConfigurationChange) {
            wasBackgrounded = true
        }
    }

    fun onActivityDestroyed(isConfigurationChange: Boolean) {
        if (!isConfigurationChange) {
            hasCompletedColdBootIntro = false
            wasBackgrounded = false
        }
    }

    fun markCompleted() {
        hasCompletedColdBootIntro = true
    }

    fun resetForTesting() {
        hasCompletedColdBootIntro = false
        wasBackgrounded = false
        suppressNextResumeIntro = false
    }
}

/**
 * Returns true when Android Reduced Motion / headless CI test mode has disabled animations
 * (`Settings.Global.ANIMATOR_DURATION_SCALE == 0f`) or when running under Robolectric JVM tests.
 */
fun isReducedMotionEnabled(context: Context): Boolean {
    if (Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) {
        return true
    }
    return runCatching {
        val scale = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        )
        scale == 0f
    }.getOrDefault(false)
}

/**
 * Drives the synchronized 4-beat cold-launch choreography, studio PCM audio signature,
 * and hardware haptics from a single unified clock at the app-shell level.
 */
@Composable
fun rememberBootIntroPhase(): BootIntroPhase {
    val context = LocalContext.current
    val token = BootIntroSessionGuard.launchToken
    val skipImmediately = remember(context, token) {
        BootIntroSessionGuard.hasCompletedColdBootIntro || isReducedMotionEnabled(context)
    }
    var phase by remember(token) {
        mutableStateOf(if (skipImmediately) BootIntroPhase.DONE else BootIntroPhase.BOOT)
    }

    LaunchedEffect(skipImmediately, token) {
        if (skipImmediately) {
            BootIntroSessionGuard.markCompleted()
            phase = BootIntroPhase.DONE
            return@LaunchedEffect
        }

        // Launch the multi-layer Tactile Clay & Quartz stereo PCM engine at t = 0ms
        // (Beat 1 mallet thock fires at 30ms, Beat 2 Cmaj9 bed at 180ms, Beat 3 chime at 820ms)
        JarvisBootSoundEngine.playLaunchIntroSignature(context)

        try {
            // Beat 1 (55ms): Subtle low-intensity haptic pulse as orb settles into its clay well
            delay(55L)
            JarvisHaptics.perform(context, HapticStyle.BOOT_TICK)

            // Beat 2 (780ms): Core lock-in -> sonar ripples + JARVIS->Mic morph + crisp confirmation haptic
            delay(725L)
            phase = BootIntroPhase.LOCK
            JarvisHaptics.perform(context, HapticStyle.BOOT_CONFIRM)

            // Mark process guard once Beat 2 passes so a mid-intro rotation never replays audio
            BootIntroSessionGuard.markCompleted()

            // Beat 3 (1160ms): Greeting + orb settle, top pills & staggered hub cards + dock rise
            delay(380L)
            phase = BootIntroPhase.READY

            // Beat 4 (1950ms): All elements settled into live interactive state
            delay(790L)
            phase = BootIntroPhase.DONE
        } finally {
            BootIntroSessionGuard.markCompleted()
        }
    }

    DisposableEffect(token) {
        onDispose {
            if (phase != BootIntroPhase.DONE) {
                JarvisBootSoundEngine.stopActivePlayback()
            }
        }
    }

    return phase
}
