package com.jarvis.assistant.voice

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.view.accessibility.AccessibilityManager
import com.jarvis.assistant.automation.GroundedUiElement
import com.jarvis.assistant.diagnostics.FlightDomain
import com.jarvis.assistant.diagnostics.FlightSeverity
import com.jarvis.assistant.diagnostics.JovinFlightRecorder
import java.util.Locale

/**
 * Eye-Free Accessibility & Elderly Voice Narrator routed STRICTLY through Gemini Live (`Puck`) —
 * ZERO robotic local `TextToSpeech` and ZERO TalkBack `announceForAccessibility()` clashes!
 *
 * Guarantees:
 * - Queries `AccessibilityManager.isTouchExplorationEnabled` dynamically on every turn (zero listener leaks).
 * - Supports manual "Eye-Free Voice Mode" toggle for low-vision/elderly users.
 * - Self-safe external call courtesy guard: pauses ONLY on `MODE_IN_CALL`, `MODE_RINGTONE`,
 *   `MODE_CALL_SCREENING` (API 30+), OR `MODE_IN_COMMUNICATION` strictly when
 *   `!NativeAudioEngine.isHoldingCommunicationMode()`.
 * - Anti-spam: `>= 2,500ms` cooldown between non-critical milestones + duplicate suppression.
 * - Polite `350ms` settle delay after window/screen transitions when TalkBack is active.
 * - Plain-human screen explainer filtering decorative icons, ad banners, and nav chrome.
 */
object EyeFreeAccessibilityNarrator {

    const val MIN_MILESTONE_COOLDOWN_MS = 2_500L
    const val TALKBACK_SETTLE_DELAY_MS = 350L
    const val PREFS_NAME = "jovin_eye_free_prefs"
    const val KEY_MANUAL_EYE_FREE = "manual_eye_free_voice_mode"

    private val lock = Any()
    private var lastNonCriticalSpokenAtMs: Long = 0L
    private var lastSpokenMessageNormalized: String = ""
    private var lastProgressBucket: Int = -1

    private val DECORATIVE_OR_CHROME_REGEX = Regex(
        "^(?:icon|image|avatar|logo|divider|spacer|shadow|background|back|navigate\\s+up|more\\s+options|menu|home|tab|indicator|badge|close|dismiss|sponsored|ad|advertisement)$",
        RegexOption.IGNORE_CASE
    )
    private val PLAIN_EXPLAIN_REQUEST_REGEX = Regex(
        "(?:screen\\s+(?:pe|par|mein|me)\\s+kya\\s+hai|aasaan\\s+bhasha|simple\\s+(?:language|bhasha)|read\\s+this\\s+screen|explain\\s+this\\s+screen|স্ক্রিনে\\s+কী\\s+আছে|সহজ\\s+ভাষায়|स्क्रीन\\s+पे\\s+क्या\\s+है|आसान\\s+भाषा)",
        RegexOption.IGNORE_CASE
    )

    @JvmStatic
    fun isManualEyeFreeEnabled(context: Context): Boolean = runCatching {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_MANUAL_EYE_FREE, false)
    }.getOrDefault(false)

    @JvmStatic
    fun setManualEyeFreeEnabled(context: Context, enabled: Boolean) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_MANUAL_EYE_FREE, enabled)
                .apply()
        }
    }

    /** Dynamically checks TalkBack touch exploration on every call (zero listener leaks). */
    @JvmStatic
    fun isTouchExplorationEnabled(context: Context): Boolean = runCatching {
        val am = context.applicationContext.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        am?.isTouchExplorationEnabled == true
    }.getOrDefault(false)

    @JvmStatic
    fun isEyeFreeActive(
        context: Context,
        manualToggleOverride: Boolean? = null
    ): Boolean {
        val manual = manualToggleOverride ?: isManualEyeFreeEnabled(context)
        return manual || isTouchExplorationEnabled(context)
    }

    const val MODE_CALL_SCREENING_API30 = 4

    /**
     * Pure testable external-call courtesy guard.
     * NEVER falsely mutes when Jovin itself holds `MODE_IN_COMMUNICATION`!
     */
    @JvmStatic
    fun shouldPauseForExternalCall(
        audioMode: Int,
        jovinOwnsCommunicationMode: Boolean,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): Boolean {
        if (audioMode == AudioManager.MODE_IN_CALL || audioMode == AudioManager.MODE_RINGTONE) {
            return true
        }
        if (sdkInt >= Build.VERSION_CODES.R && audioMode == MODE_CALL_SCREENING_API30) {
            return true
        }
        if (audioMode == AudioManager.MODE_IN_COMMUNICATION && !jovinOwnsCommunicationMode) {
            return true
        }
        return false
    }

    @JvmStatic
    fun isExternalCallActive(context: Context): Boolean = runCatching {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return@runCatching false
        val mode = am.mode
        shouldPauseForExternalCall(
            audioMode = mode,
            jovinOwnsCommunicationMode = NativeAudioEngine.isHoldingCommunicationMode()
        )
    }.getOrDefault(false)

    /** Returns polite settle delay after window transitions when TalkBack is active. */
    @JvmStatic
    fun settleDelayMs(touchExplorationEnabled: Boolean): Long =
        if (touchExplorationEnabled) TALKBACK_SETTLE_DELAY_MS else 0L

    /** Evaluates whether a milestone utterance should be dispatched to Gemini Live (`Puck`). */
    @JvmStatic
    fun tryAcceptMilestone(
        message: String,
        isCritical: Boolean = false,
        eyeFreeActive: Boolean = true,
        externalCallActive: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!eyeFreeActive && !isCritical) return false
        if (externalCallActive && !isCritical) return false
        val clean = message.trim()
        if (clean.isEmpty()) return false
        val normalized = clean.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        synchronized(lock) {
            if (!isCritical) {
                if ((nowMs - lastNonCriticalSpokenAtMs) < MIN_MILESTONE_COOLDOWN_MS) return false
                if (normalized == lastSpokenMessageNormalized) return false
                lastNonCriticalSpokenAtMs = nowMs
            }
            lastSpokenMessageNormalized = normalized
        }
        JovinFlightRecorder.record(
            domain = FlightDomain.AUDIO_TTS,
            severity = FlightSeverity.INFO,
            event = "EYE_FREE_SPOKEN",
            message = "Eye-Free milestone queued via Puck (critical=$isCritical)",
            meta = mapOf("critical" to isCritical.toString(), "len" to clean.length.toString())
        )
        return true
    }

    /** Formats a calm `3-6` word milestone for `Puck`. */
    @JvmStatic
    fun formatMilestone(raw: String): String {
        val words = raw.trim().replace(Regex("\\s+"), " ").split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return ""
        return words.take(6).joinToString(" ")
    }

    /** Filters download/install percentages strictly to `{25, 50, 75, 100}` milestones. */
    @JvmStatic
    fun formatProgressMilestone(percent: Int, stalled: Boolean = false): String? {
        if (stalled) return "Download thoda ruk gaya hai"
        val bucket = when {
            percent >= 100 -> 100
            percent >= 75 -> 75
            percent >= 50 -> 50
            percent >= 25 -> 25
            else -> return null
        }
        synchronized(lock) {
            if (bucket == lastProgressBucket) return null
            lastProgressBucket = bucket
        }
        return if (bucket == 100) "Download complete ho gaya" else "Download $bucket percent ho gaya"
    }

    /** Full-context pre-commit readback BEFORE any Tier-C irreversible action. */
    @JvmStatic
    fun formatPreCommitReadback(
        action: String,
        target: String,
        appLabel: String = ""
    ): String {
        val act = action.trim().ifBlank { "ye action" }
        val tgt = target.trim().ifBlank { "selected item" }
        val appPart = appLabel.trim().takeIf { it.isNotEmpty() }?.let { " $it mein" }.orEmpty()
        return "Confirm kijiye:$appPart '$tgt' par '$act' karoon?"
    }

    @JvmStatic
    fun isPlainExplainScreenRequest(utterance: String): Boolean =
        PLAIN_EXPLAIN_REQUEST_REGEX.containsMatchIn(utterance.trim())

    /**
     * Plain-human 2-3 sentence screen explainer filtering decorative icons, ads, and nav chrome.
     */
    @JvmStatic
    fun explainScreenSimply(
        elements: List<GroundedUiElement>,
        appName: String = ""
    ): String {
        val meaningful = elements
            .filter { !it.isPassword }
            .map { it.label.replace('\n', ' ').trim() }
            .filter { lbl ->
                lbl.length >= 2 &&
                    !DECORATIVE_OR_CHROME_REGEX.matches(lbl) &&
                    !lbl.startsWith("sponsored", ignoreCase = true) &&
                    !lbl.startsWith("ad:", ignoreCase = true)
            }
            .distinct()

        val heading = meaningful.firstOrNull()
        val keyValue = meaningful.drop(1).firstOrNull { txt ->
            Regex("(?:₹|rs\\.?|inr|\\$|error|failed|success|pending|delivered|available|price|total|status)", RegexOption.IGNORE_CASE)
                .containsMatchIn(txt)
        }
        val primaryOptions = elements
            .filter { it.isClickable && !it.isPassword }
            .map { it.label.replace('\n', ' ').trim() }
            .filter { it.length >= 2 && !DECORATIVE_OR_CHROME_REGEX.matches(it) && it != heading && it != keyValue }
            .distinct()
            .take(3)

        if (heading == null && primaryOptions.isEmpty()) {
            return "Abhi screen par zyada text nahi dikh raha, shayad load ho rahi hai."
        }
        val sb = StringBuilder()
        if (appName.isNotBlank()) {
            sb.append(appName.trim()).append(" khula hai. ")
        }
        if (heading != null) {
            sb.append("Mukhya cheez '${heading.take(60)}' hai.")
        }
        if (keyValue != null) {
            sb.append(" Detail: '${keyValue.take(60)}'.")
        }
        if (primaryOptions.isNotEmpty()) {
            sb.append(" Yahan aap ${primaryOptions.joinToString(", ") { "'${it.take(28)}'" }} choose kar sakte hain.")
        }
        return sb.toString().trim()
    }

    /**
     * Dispatches narration strictly via Gemini Live (`Puck`) callback — never local Android TTS.
     * Applies polite `350ms` settle delay when TalkBack touch exploration is enabled.
     */
    @JvmStatic
    fun dispatchViaLivePuck(
        context: Context,
        message: String,
        isCritical: Boolean = false,
        sendToLivePuck: (String) -> Unit,
        scheduleDelayed: (delayMs: Long, block: () -> Unit) -> Unit = { _, b -> b() },
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val touchExplore = isTouchExplorationEnabled(context)
        val eyeFree = touchExplore || isManualEyeFreeEnabled(context)
        val extCall = isExternalCallActive(context)
        val compact = if (isCritical) message.trim() else formatMilestone(message)
        if (!tryAcceptMilestone(compact, isCritical, eyeFree, extCall, nowMs)) return false
        val delay = settleDelayMs(touchExplore)
        if (delay > 0L) {
            scheduleDelayed(delay) { sendToLivePuck(compact) }
        } else {
            sendToLivePuck(compact)
        }
        return true
    }

    @JvmStatic
    fun resetForTesting() {
        synchronized(lock) {
            lastNonCriticalSpokenAtMs = 0L
            lastSpokenMessageNormalized = ""
            lastProgressBucket = -1
        }
    }
}
