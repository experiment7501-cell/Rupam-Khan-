package com.jarvis.assistant.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics

/**
 * Android 14-17 Safe Digital Assistant (`VoiceInteractionService`) for Power-Button launch.
 *
 * ZERO 24x7 background wake-word ML or speaker-ID polling — activated exclusively by the
 * user's explicit system Power-Button / Digital Assistant gesture.
 */
class JovinVoiceInteractionService : VoiceInteractionService() {
    companion object {
        fun isDefaultAssistant(context: Context): Boolean {
            return runCatching {
                val activeAssistant = android.provider.Settings.Secure.getString(
                    context.contentResolver,
                    "assistant"
                ).orEmpty()
                val activeVoiceSvc = android.provider.Settings.Secure.getString(
                    context.contentResolver,
                    "voice_interaction_service"
                ).orEmpty()
                val pkg = context.packageName
                activeAssistant.startsWith("$pkg/") ||
                    activeVoiceSvc.startsWith("$pkg/")
            }.getOrDefault(false)
        }

        fun openDefaultAssistantSettings(context: Context): Boolean {
            return runCatching {
                val intent = Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        }
    }
}

class JovinVoiceInteractionSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return JovinVoiceInteractionSession(this)
    }
}

/**
 * Android 17 (SDK 37) Recents-Cleared & Zero-Flash compliant `VoiceInteractionSession`.
 *
 * - Calls `setUiEnabled(false)` in [onPrepareShow] so no empty ghost session window flashes.
 * - Launches [MainActivity] via official [startAssistantActivity] (exempt from Android 17
 *   background-activity launch blocks when the app is swiped from Recents).
 */
class JovinVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {

    @Volatile
    internal var lastPrepareShowDisabledUi: Boolean = false
        private set

    @Volatile
    internal var lastShowUsedStartAssistantActivity: Boolean = false
        private set

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        // Zero-flash guard: hide the empty default VoiceInteractionSession window completely.
        setUiEnabled(false)
        lastPrepareShowDisabledUi = true
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        activeSessionRef = java.lang.ref.WeakReference(this)
        val launchIntent = buildAssistLaunchIntent(context, args)
        val launchedViaAssistantApi = launchAssistantUiSafely(
            intent = launchIntent,
            startAssistant = { startAssistantActivity(it) },
            fallbackFinish = { finish() }
        )
        lastShowUsedStartAssistantActivity = launchedViaAssistantApi
    }

    override fun onDestroy() {
        if (activeSessionRef?.get() === this) {
            activeSessionRef = null
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_LAUNCHED_FROM_ASSISTANT = "jovin_launched_from_power_button_assist"

        @Volatile
        private var activeSessionRef: java.lang.ref.WeakReference<JovinVoiceInteractionSession>? = null

        /** Uses the active VoiceInteractionSession's official BAL-exempt API when available. */
        fun tryStartAssistantActivity(intent: Intent): Boolean {
            val session = activeSessionRef?.get() ?: return false
            return runCatching {
                session.startAssistantActivity(intent)
                true
            }.getOrDefault(false)
        }

        fun buildAssistLaunchIntent(context: Context, args: Bundle? = null): Intent {
            return Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_ASSIST
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
                putExtra(EXTRA_LAUNCHED_FROM_ASSISTANT, true)
                if (args != null) {
                    putExtras(args)
                }
            }
        }

        /**
         * Pure JVM-testable launcher invoking official `startAssistantActivity` first so
         * Android 17 never drops the launch with `BAL_BLOCK` when swiped from Recents.
         */
        fun launchAssistantUiSafely(
            intent: Intent,
            startAssistant: (Intent) -> Unit,
            fallbackFinish: () -> Unit
        ): Boolean {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startAssistant(intent)
                    true
                } else {
                    startAssistant(intent)
                    true
                }
            } catch (e: Exception) {
                JarvisPipelineDiagnostics.recordError(
                    "JovinVoiceInteractionSession",
                    "startAssistantActivity failed",
                    e
                )
                false
            } finally {
                runCatching { fallbackFinish() }
            }
        }
    }
}
