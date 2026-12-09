package com.jarvis.assistant.autopilot

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.Locale

/**
 * Core State Machine for Voice Command Override Engine:
 *
 *   [SETTINGS_CONTROLLED (Toggles OFF or ON)]
 *             │
 *             ├── Spoken Command: "जो भी मैसेज या कॉल आए, तुम खुद देख के रिप्लाई कर देना"
 *             │   or "Activate Auto-Pilot" / "Handle my calls and messages"
 *             ▼
 *   [VOICE_OVERRIDE_ACTIVE (Full Autonomous Mode Forced ON)]
 *     - Overrides Settings OFF toggles immediately
 *     - Activates Message Auto-Pilot (FULL_AUTONOMOUS) + Call Assistant
 *     - Emits visual "Voice Override Active" badge to HUD & persistent notification
 *             │
 *             ├── Spoken Command: "Stop Auto-Pilot" / "ऑटो पायलट बंद करो"
 *             │   or Manual Settings Reset
 *             ▼
 *   [SETTINGS_CONTROLLED]
 */
data class VoiceOverrideState(
    val active: Boolean = false,
    val triggerUtterance: String = "",
    val activatedAtMs: Long = 0L,
    val spokenConfirmation: String = ""
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("active", active)
            put("triggerUtterance", triggerUtterance)
            put("activatedAtMs", activatedAtMs)
            put("spokenConfirmation", spokenConfirmation)
        }
    }
}

class VoiceOverrideController private constructor(private val appContext: Context) {

    private val configRepo = UserConfigRepository.getInstance(appContext)
    private val _overrideState = MutableStateFlow(
        VoiceOverrideState(
            active = configRepo.currentConfig.voiceOverrideActive,
            triggerUtterance = configRepo.currentConfig.voiceOverrideReason,
            activatedAtMs = configRepo.currentConfig.voiceOverrideUpdatedAtMs
        )
    )
    val overrideState: StateFlow<VoiceOverrideState> = _overrideState.asStateFlow()

    /**
     * Evaluates any user voice/chat transcript for an Auto-Pilot override intent.
     * If matched, immediately activates or deactivates the override state regardless of UI toggles.
     */
    fun evaluateAndApplyVoiceCommand(rawUtterance: String?): VoiceOverrideState? {
        val text = rawUtterance?.trim() ?: return null
        if (text.isEmpty()) return null
        val lower = text.lowercase(Locale.ROOT)

        if (isDeactivationCommand(lower)) {
            return deactivateOverride("Deactivated by voice: \"$text\"")
        }
        if (isActivationCommand(lower)) {
            return activateOverride("Activated by voice: \"$text\"")
        }
        return null
    }

    fun activateOverride(reason: String = "Voice Command Override"): VoiceOverrideState {
        val cfg = configRepo.currentConfig
        configRepo.setVoiceOverride(true, reason)
        JarvisAutonomousCallService.ensureRunning(appContext)

        val confirmation =
            "Ji ${cfg.formattedUserTitle}, Auto-Pilot voice override activate ho gaya hai. Ab jo bhi message ya call aayega, main khud dekh kar sambhal loonga."
        val next = VoiceOverrideState(
            active = true,
            triggerUtterance = reason,
            activatedAtMs = System.currentTimeMillis(),
            spokenConfirmation = confirmation
        )
        _overrideState.value = next
        return next
    }

    fun deactivateOverride(reason: String = "Manual or Voice Stop"): VoiceOverrideState {
        val cfg = configRepo.currentConfig
        configRepo.setVoiceOverride(false, "")
        val confirmation =
            "Ji ${cfg.formattedUserTitle}, Auto-Pilot voice override band kar diya gaya hai."
        val next = VoiceOverrideState(
            active = false,
            triggerUtterance = reason,
            activatedAtMs = System.currentTimeMillis(),
            spokenConfirmation = confirmation
        )
        _overrideState.value = next
        return next
    }

    private fun isActivationCommand(lower: String): Boolean {
        val directPhrases = listOf(
            "activate auto-pilot",
            "activate autopilot",
            "turn on auto-pilot",
            "turn on autopilot",
            "enable auto-pilot",
            "enable autopilot",
            "start auto-pilot",
            "start autopilot",
            "auto pilot on",
            "autopilot on",
            "ऑटो पायलट चालू",
            "ऑटो-पायलट चालू",
            "खुद देख के रिप्लाई",
            "खुद देखकर रिप्लाई",
            "तुम खुद रिप्लाई कर देना",
            "तुम खुद हैंडल कर लेना",
            "khud dekh ke reply",
            "khud handle kar lena",
            "handle my calls and messages",
            "auto reply to all messages and calls"
        )
        if (directPhrases.any { lower.contains(it) }) return true

        val hasMsgOrCall = lower.contains("मैसेज") || lower.contains("कॉल") ||
            lower.contains("message") || lower.contains("call")
        val hasAutonomousVerb = lower.contains("खुद") || lower.contains("khud") ||
            lower.contains("auto") || lower.contains("संभाल") || lower.contains("sambhal")
        val hasReplyOrAnswer = lower.contains("रिप्लाई") || lower.contains("reply") ||
            lower.contains("जवाब") || lower.contains("उठा") || lower.contains("handle")
        return hasMsgOrCall && hasAutonomousVerb && hasReplyOrAnswer
    }

    private fun isDeactivationCommand(lower: String): Boolean {
        val stopPhrases = listOf(
            "stop auto-pilot",
            "stop autopilot",
            "deactivate auto-pilot",
            "deactivate autopilot",
            "turn off auto-pilot",
            "turn off autopilot",
            "disable auto-pilot",
            "disable autopilot",
            "autopilot off",
            "auto-pilot off",
            "ऑटो पायलट बंद",
            "ऑटो-पायलट बंद",
            "ऑटो रिप्लाई बंद",
            "खुद रिप्लाई मत करना",
            "khud reply mat karna"
        )
        return stopPhrases.any { lower.contains(it) }
    }

    companion object {
        @Volatile
        private var INSTANCE: VoiceOverrideController? = null

        @JvmStatic
        fun getInstance(context: Context): VoiceOverrideController {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: VoiceOverrideController(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }
    }
}
