package com.jarvis.assistant.voice

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics

/**
 * Android 14-17 Safe Digital Assistant (`VoiceInteractionService`) for Power-Button launch.
 *
 * ZERO 24x7 background wake-word ML or speaker-ID polling — activated exclusively by the
 * user's explicit system Power-Button / Digital Assistant gesture.
 */
class JovinVoiceInteractionService : VoiceInteractionService() {
    companion object {
        private const val UI_PREFS_NAME = "jovin_ui_prefs"
        private const val KEY_QUICK_SETUP_DISMISSED = "quick_setup_card_dismissed"

        fun isDefaultAssistant(context: Context): Boolean {
            return runCatching {
                val pkg = context.packageName
                val activeServiceOk = runCatching {
                    VoiceInteractionService.isActiveService(
                        context,
                        ComponentName(context, JovinVoiceInteractionService::class.java)
                    )
                }.getOrDefault(false)
                val roleHeldOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    runCatching {
                        val rm = context.getSystemService(RoleManager::class.java)
                        rm?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
                    }.getOrDefault(false)
                } else {
                    false
                }
                val activeAssistant = Settings.Secure.getString(
                    context.contentResolver,
                    "assistant"
                ).orEmpty()
                val activeVoiceSvc = Settings.Secure.getString(
                    context.contentResolver,
                    "voice_interaction_service"
                ).orEmpty()
                evaluateDefaultAssistantStatus(
                    packageName = pkg,
                    isActiveVoiceService = activeServiceOk,
                    isAssistantRoleHeld = roleHeldOk,
                    secureAssistantSetting = activeAssistant,
                    secureVoiceInteractionSetting = activeVoiceSvc
                )
            }.getOrDefault(false)
        }

        /** Pure JVM-testable 3-check official default digital assistant detector. */
        @JvmStatic
        fun evaluateDefaultAssistantStatus(
            packageName: String,
            isActiveVoiceService: Boolean,
            isAssistantRoleHeld: Boolean,
            secureAssistantSetting: String,
            secureVoiceInteractionSetting: String
        ): Boolean {
            if (isActiveVoiceService || isAssistantRoleHeld) return true
            if (packageName.isBlank()) return false
            return secureAssistantSetting.contains(packageName) ||
                secureVoiceInteractionSetting.contains(packageName)
        }

        /**
         * Opens 1-tap `RoleManager.ROLE_ASSISTANT` prompt on API 29+ when available,
         * falling back cleanly to `Settings.ACTION_VOICE_INPUT_SETTINGS`.
         */
        fun buildDefaultAssistantRequestIntent(context: Context): Intent {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val roleIntent = runCatching {
                    val rm = context.getSystemService(RoleManager::class.java)
                    if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && !rm.isRoleHeld(RoleManager.ROLE_ASSISTANT)) {
                        rm.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
                    } else {
                        null
                    }
                }.getOrNull()
                if (roleIntent != null) return roleIntent
            }
            return Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        fun openDefaultAssistantSettings(
            context: Context,
            roleRequestLauncher: ((Intent) -> Unit)? = null
        ): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && roleRequestLauncher != null) {
                val roleIntent = runCatching {
                    val rm = context.getSystemService(RoleManager::class.java)
                    if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && !rm.isRoleHeld(RoleManager.ROLE_ASSISTANT)) {
                        rm.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
                    } else {
                        null
                    }
                }.getOrNull()
                if (roleIntent != null) {
                    return runCatching {
                        roleRequestLauncher.invoke(roleIntent)
                        true
                    }.getOrDefault(false)
                }
            }
            return runCatching {
                val intent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        }

        fun isQuickSetupDismissed(context: Context): Boolean =
            runCatching {
                context.applicationContext
                    .getSharedPreferences(UI_PREFS_NAME, Context.MODE_PRIVATE)
                    .getBoolean(KEY_QUICK_SETUP_DISMISSED, false)
            }.getOrDefault(false)

        fun setQuickSetupDismissed(context: Context, dismissed: Boolean) {
            runCatching {
                context.applicationContext
                    .getSharedPreferences(UI_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_QUICK_SETUP_DISMISSED, dismissed)
                    .apply()
            }
        }
    }
}

class JovinVoiceInteractionSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return JovinVoiceInteractionSession(this)
    }
}

/**
 * Android 14-17 (SDK 34-37) Zero-Flash, Zero-App-Kick-Out `VoiceInteractionSession`.
 *
 * - Calls `setUiEnabled(false)` strictly inside [onPrepareShow] (AOSP requirement for
 *   `startAssistantActivity` with no ghost session window flash).
 * - Fires immediate tactile haptic, closes system dialogs safely, launches translucent
 *   [AssistTriggerActivity] via `startAssistantActivity`, and posts a delayed `hide()`
 *   (~350ms) instead of calling `finish()` synchronously (which aborts the launch!).
 */
class JovinVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val delayedHideRunnable = Runnable {
        runCatching { hide() }
    }

    @Volatile
    internal var lastPrepareShowDisabledUi: Boolean = false
        private set

    @Volatile
    internal var lastShowUsedStartAssistantActivity: Boolean = false
        private set

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        // Official AOSP requirement: hide default VoiceInteractionSession window before startAssistantActivity.
        setUiEnabled(false)
        lastPrepareShowDisabledUi = true
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        activeSessionRef = java.lang.ref.WeakReference(this)
        mainHandler.removeCallbacks(delayedHideRunnable)

        // Instant tactile confirmation when Power Button triggers Jovin.
        runCatching {
            JarvisHaptics.perform(context, HapticStyle.MEDIUM)
        }
        runCatching {
            closeSystemDialogs()
        }

        val launchIntent = buildAssistLaunchIntent(context, args)
        val launchedViaAssistantApi = launchAssistantUiSafely(
            intent = launchIntent,
            startAssistant = { startAssistantActivity(it) },
            fallbackStart = {
                val a11y = JarvisAccessibilityService.getInstance()
                if (a11y != null) {
                    a11y.startActivity(it)
                } else {
                    context.startActivity(it)
                }
            },
            scheduleDelayedHide = { delayMs ->
                mainHandler.postDelayed(delayedHideRunnable, delayMs)
            }
        )
        lastShowUsedStartAssistantActivity = launchedViaAssistantApi
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(delayedHideRunnable)
        if (activeSessionRef?.get() === this) {
            activeSessionRef = null
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_LAUNCHED_FROM_ASSISTANT = "jovin_launched_from_power_button_assist"
        const val HANDOFF_HIDE_DELAY_MS = 350L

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
            return Intent(context, AssistTriggerActivity::class.java).apply {
                action = Intent.ACTION_ASSIST
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
                putExtra(EXTRA_LAUNCHED_FROM_ASSISTANT, true)
                putExtra(
                    AssistTriggerActivity.EXTRA_TRIGGER_SOURCE,
                    AssistTriggerActivity.SOURCE_POWER_BUTTON
                )
                if (args != null) {
                    putExtras(args)
                }
            }
        }

        /**
         * Pure JVM-testable launcher invoking official `startAssistantActivity` first,
         * falling back cleanly on failure, and scheduling delayed `hide()` instead of
         * calling `finish()` synchronously (which aborts launches on Android 14-17).
         */
        fun launchAssistantUiSafely(
            intent: Intent,
            startAssistant: (Intent) -> Unit,
            fallbackStart: (Intent) -> Unit = {},
            scheduleDelayedHide: (Long) -> Unit = {}
        ): Boolean {
            return try {
                startAssistant(intent)
                true
            } catch (e: Exception) {
                JarvisPipelineDiagnostics.recordError(
                    "JovinVoiceInteractionSession",
                    "startAssistantActivity failed; attempting fallback launch",
                    e
                )
                runCatching { fallbackStart(intent) }
                false
            } finally {
                runCatching { scheduleDelayedHide(HANDOFF_HIDE_DELAY_MS) }
            }
        }
    }
}
