package com.jarvis.assistant.voice

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.overlay.SystemOverlayMicroPillController

/**
 * Android 14-17 Translucent Zero-Task-Affinity Power-Button Assist Handoff Activity.
 *
 * - `taskAffinity=""` + `excludeFromRecents="true"` + `noHistory="true"` guarantee ZERO
 *   kick-out of the user's open app (Instagram, Maps, YouTube, etc.).
 * - Acquires a valid `FOREGROUND_SERVICE_TYPE_MICROPHONE` FGS start exemption while visibly
 *   resumed, waits cleanly for FGS `startForeground()` confirmation (bounded 250ms handshake),
 *   reveals the System-Wide Top Micro-Pill over the user's open app, and finishes with zero
 *   transition animation.
 */
class AssistTriggerActivity : Activity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var completedHandoff = false

    private val finishRunnable = Runnable {
        finishWithoutAnimation()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleAssistTrigger(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        completedHandoff = false
        mainHandler.removeCallbacks(finishRunnable)
        handleAssistTrigger(intent)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(finishRunnable)
        super.onDestroy()
    }

    private fun handleAssistTrigger(triggerIntent: Intent?) {
        if (completedHandoff) return
        completedHandoff = true

        val hasMicPermission = ContextCompat.checkSelfPermission(
            this,
            android.Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val hasApiKey = runCatching {
            JarvisSettingsStore.getInstance(applicationContext).current.hasGeminiApiKey
        }.getOrDefault(false)

        val a11yReady = JarvisAccessibilityService.isConnected(applicationContext)

        val isLocked = runCatching {
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.isKeyguardLocked == true
        }.getOrDefault(false)

        // If core setup is missing (Mic / API Key / Accessibility), guide the user cleanly in MainActivity.
        if (!hasMicPermission || !hasApiKey || !a11yReady) {
            openMainActivityForSetupOrFallback(
                triggerSource = triggerIntent?.getStringExtra(EXTRA_TRIGGER_SOURCE) ?: SOURCE_POWER_BUTTON,
                isLocked = isLocked
            )
            finishWithoutAnimation()
            return
        }

        // Toggle or start Live Voice while AssistTriggerActivity is visibly resumed (FGS-safe on Android 14-17).
        val alreadyRunning = JarvisLiveForegroundService.running && JarvisLiveForegroundService.liveVoiceSessionActive
        if (alreadyRunning) {
            runCatching {
                JarvisLiveForegroundService.stop(applicationContext, forceStop = true)
            }
            SystemOverlayMicroPillController.hide(reason = "assist_toggle_off")
            mainHandler.postDelayed(finishRunnable, 120L)
            return
        }

        val startedFgs = JarvisLiveForegroundService.start(
            context = this,
            statusText = if (isLocked) "Hands-free Q&A · Locked" else "Listening live...",
            withCamera = false,
            withScreenProjection = false,
            playbackOnly = false
        )

        if (!startedFgs) {
            openMainActivityForSetupOrFallback(
                triggerSource = triggerIntent?.getStringExtra(EXTRA_TRIGGER_SOURCE) ?: SOURCE_POWER_BUTTON,
                isLocked = isLocked
            )
            finishWithoutAnimation()
            return
        }

        // Notify live controller hook if ViewModel is alive, otherwise launch headless Live Voice via MainActivity fallback.
        val callback = onAssistLiveRequested
        if (callback != null) {
            callback.invoke(
                AssistWakeRequest(
                    source = triggerIntent?.getStringExtra(EXTRA_TRIGGER_SOURCE) ?: SOURCE_POWER_BUTTON,
                    isKeyguardLocked = isLocked
                )
            )
        } else {
            // Cold process launch with zero ViewModel attached yet: open MainActivity cleanly with assist extra.
            openMainActivityForSetupOrFallback(
                triggerSource = triggerIntent?.getStringExtra(EXTRA_TRIGGER_SOURCE) ?: SOURCE_POWER_BUTTON,
                isLocked = isLocked,
                startLiveVoice = true
            )
        }

        // Show system-wide top micro-pill right over the open app (no-op when MainActivity is in foreground).
        SystemOverlayMicroPillController.updateState(
            isLiveActive = true,
            isAgentActive = false,
            statusLabel = if (isLocked) "Hands-free Q&A" else "Listening"
        )

        // Wait until FGS confirms startForeground() is active (bounded 250ms main-thread handshake).
        waitForFgsAndFinish(deadlineMs = System.currentTimeMillis() + FGS_HANDSHAKE_TIMEOUT_MS)
    }

    private fun waitForFgsAndFinish(deadlineMs: Long) {
        val fgsReady = JarvisLiveForegroundService.isMicForegroundConfirmed()
        if (fgsReady || System.currentTimeMillis() >= deadlineMs || isFinishing || isDestroyed) {
            finishWithoutAnimation()
            return
        }
        mainHandler.postDelayed({ waitForFgsAndFinish(deadlineMs) }, FGS_POLL_INTERVAL_MS)
    }

    private fun openMainActivityForSetupOrFallback(
        triggerSource: String,
        isLocked: Boolean,
        startLiveVoice: Boolean = false
    ) {
        runCatching {
            val mainIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
                putExtra(JovinVoiceInteractionSession.EXTRA_LAUNCHED_FROM_ASSISTANT, true)
                putExtra(EXTRA_TRIGGER_SOURCE, triggerSource)
                putExtra(EXTRA_KEYGUARD_LOCKED, isLocked)
                if (startLiveVoice) {
                    putExtra(EXTRA_START_LIVE_VOICE, true)
                }
            }
            startActivity(mainIntent)
        }.onFailure { err ->
            JarvisPipelineDiagnostics.recordError(
                "AssistTriggerActivity",
                "Failed to open MainActivity fallback",
                err
            )
        }
    }

    private fun finishWithoutAnimation() {
        if (isFinishing || isDestroyed) return
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
            }
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    data class AssistWakeRequest(
        val source: String,
        val isKeyguardLocked: Boolean
    )

    companion object {
        const val EXTRA_TRIGGER_SOURCE = "jovin_assist_trigger_source"
        const val EXTRA_KEYGUARD_LOCKED = "jovin_assist_keyguard_locked"
        const val EXTRA_START_LIVE_VOICE = "jovin_assist_start_live_voice"
        const val SOURCE_POWER_BUTTON = "power_button_assist"
        const val FGS_HANDSHAKE_TIMEOUT_MS = 250L
        const val FGS_POLL_INTERVAL_MS = 25L

        const val LOCKED_APP_CONTROL_SPOKEN_PROMPT =
            "Phone unlock kijiye, phir main kar doonga."

        @Volatile
        var onAssistLiveRequested: ((AssistWakeRequest) -> Unit)? = null

        /** Pure JVM-testable helper to decide whether to speak lock-screen unlock guidance. */
        @JvmStatic
        fun resolveLockedActionMessage(isKeyguardLocked: Boolean, isAppControlAction: Boolean): String? {
            return if (isKeyguardLocked && isAppControlAction) LOCKED_APP_CONTROL_SPOKEN_PROMPT else null
        }
    }
}
