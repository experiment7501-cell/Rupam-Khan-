package com.jarvis.assistant.hyperawareness

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * JARVIS V4.5 — Late-Night Phone-Call Cadence Pacer (23:00–03:00 Local Time).
 *
 * Extends active voice silence/listen timeout from `10_000ms` to `25_000ms` during cozy
 * late-night heart-to-heart voice sessions, and yields cleanly to `STANDBY_IDLE` if silence
 * exceeds `25_000ms` (fall-asleep guard) or whenever P1–P3 / Silent Hold / session close fires.
 */
object LateNightCallPacer {

    const val DEFAULT_LISTEN_TIMEOUT_MS = 10_000L
    const val LATE_NIGHT_LISTEN_TIMEOUT_MS = 25_000L

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun clock(): Clock = clockOverrideForTesting ?: Clock.systemDefaultZone()

    fun isLateNightWindow(
        nowMillis: Long = clock().millis(),
        zoneId: ZoneId = clock().zone
    ): Boolean {
        val hour = Instant.ofEpochMilli(nowMillis).atZone(zoneId).hour
        return hour >= 23 || hour < 3
    }

    fun isLateNightCallActive(
        isLiveVoiceActive: Boolean,
        isP1ToP3Active: Boolean = false,
        fsmState: LiveVoiceAwarenessState = ConversationalHyperAwarenessEngine.currentState,
        nowMillis: Long = clock().millis(),
        zoneId: ZoneId = clock().zone
    ): Boolean {
        if (!isLiveVoiceActive || isP1ToP3Active) return false
        if (fsmState == LiveVoiceAwarenessState.SILENT_HOLD ||
            fsmState == LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD ||
            fsmState == LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL ||
            fsmState == LiveVoiceAwarenessState.STANDBY_IDLE
        ) {
            return false
        }
        return isLateNightWindow(nowMillis, zoneId)
    }

    fun resolveListenTimeoutMs(
        isLiveVoiceActive: Boolean,
        isP1ToP3Active: Boolean = false,
        fsmState: LiveVoiceAwarenessState = ConversationalHyperAwarenessEngine.currentState,
        nowMillis: Long = clock().millis(),
        zoneId: ZoneId = clock().zone
    ): Long {
        return if (isLateNightCallActive(isLiveVoiceActive, isP1ToP3Active, fsmState, nowMillis, zoneId)) {
            LATE_NIGHT_LISTEN_TIMEOUT_MS
        } else {
            DEFAULT_LISTEN_TIMEOUT_MS
        }
    }

    fun promptPacingDirective(
        isLiveVoiceActive: Boolean,
        isP1ToP3Active: Boolean = false,
        nowMillis: Long = clock().millis(),
        zoneId: ZoneId = clock().zone
    ): String {
        return if (isLateNightCallActive(isLiveVoiceActive, isP1ToP3Active, nowMillis = nowMillis, zoneId = zoneId)) {
            "LATE-NIGHT CALL MODE (23:00-03:00): Slow, soft, whispered late-night phone-call warmth. Shorter gentle replies, comfortable silence, zero loud hype."
        } else {
            ""
        }
    }

    /**
     * Fall-asleep guard: if user remains silent beyond 25s during a late-night voice call,
     * gently transition the Live Voice FSM to `STANDBY_IDLE` without waking the user.
     */
    fun onSilenceElapsedMs(
        silenceDurationMs: Long,
        isLiveVoiceActive: Boolean,
        isP1ToP3Active: Boolean = false,
        fsm: ConversationalAwarenessFsm = ConversationalHyperAwarenessEngine,
        nowMillis: Long = clock().millis(),
        zoneId: ZoneId = clock().zone
    ): Boolean {
        if (!isLateNightCallActive(isLiveVoiceActive, isP1ToP3Active, fsm.currentState, nowMillis, zoneId)) {
            return false
        }
        if (silenceDurationMs > LATE_NIGHT_LISTEN_TIMEOUT_MS) {
            fsm.enterStandbyIdle("late_night_fall_asleep_guard")
            return true
        }
        return false
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
    }
}

/**
 * JARVIS V4.5 — Social Context Privacy Shield ("Wingman Mode").
 *
 * Activates via voice cue ("doston ke saath hoon", "family paas hai", "log baithe hain",
 * "group mode", "wingman mode") OR multi-voice speakerphone ambient overlap without headset.
 *
 * Hard Guarantees:
 * - Repository-level prompt sanitizer strips ALL private emotional memories, roasts, inside jokes,
 *   daydream sparks, and vulnerable context before the prompt is built.
 * - Strict 3-hour TTL, persisted to SharedPreferences so cold process restarts preserve the shield.
 * - Instant exit via voice ("ab akela hoon", "group mode off", "normal mode") or 1-tap UI pill.
 */
object SocialContextShield {

    const val DEFAULT_TTL_MS = 3L * 3600_000L // 3 hours
    private const val PREFS_NAME = "jarvis_v45_persistence_prefs"
    private const val KEY_SHIELD_ACTIVE = "wingman_shield_active"
    private const val KEY_SHIELD_REASON = "wingman_shield_reason"
    private const val KEY_SHIELD_ACTIVATED_AT = "wingman_shield_activated_at"
    private const val KEY_SHIELD_EXPIRES_AT = "wingman_shield_expires_at"

    private val ACTIVATE_CUE_REGEX = Regex(
        "(?:\\b(?:doston\\s+ke\\s+saath|friends\\s+ke\\s+saath|family\\s+(?:paas|saath)\\s+hai|log\\s+baithe|sab\\s+log\\s+hain|group\\s+mode(?:\\s+on)?|wingman\\s+mode(?:\\s+on)?|public\\s+mein\\s+hoon|sab\\s+sun\\s+rahe)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val DEACTIVATE_CUE_REGEX = Regex(
        "(?:\\b(?:ab\\s+akela\\s+hoon|akela\\s+hoon\\s+ab|group\\s+mode\\s+off|wingman\\s+(?:mode\\s+)?off|normal\\s+mode|shield\\s+off|sab\\s+chale\\s+gaye|i'?m\\s+alone\\s+now)\\b)",
        RegexOption.IGNORE_CASE
    )

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val lock = Any()
    private val _stateFlow = MutableStateFlow(SocialShieldState())
    val stateFlow: StateFlow<SocialShieldState> = _stateFlow.asStateFlow()

    fun isActive(nowMillis: Long = nowMs()): Boolean {
        synchronized(lock) {
            val cur = _stateFlow.value
            if (!cur.active) return false
            if (cur.expiresAtMs > 0L && nowMillis >= cur.expiresAtMs) {
                _stateFlow.value = SocialShieldState(active = false, reason = "ttl_expired")
                return false
            }
            return true
        }
    }

    fun activate(
        context: Context? = null,
        reason: String = "voice_cue",
        ttlMs: Long = DEFAULT_TTL_MS,
        nowMillis: Long = nowMs()
    ): SocialShieldState {
        val next = SocialShieldState(
            active = true,
            reason = reason,
            activatedAtMs = nowMillis,
            expiresAtMs = nowMillis + ttlMs.coerceAtLeast(60_000L)
        )
        synchronized(lock) {
            _stateFlow.value = next
        }
        context?.let { persistToDisk(it, next) }
        return next
    }

    fun deactivate(
        context: Context? = null,
        reason: String = "manual_exit"
    ): SocialShieldState {
        val next = SocialShieldState(active = false, reason = reason)
        synchronized(lock) {
            _stateFlow.value = next
        }
        context?.let { persistToDisk(it, next) }
        return next
    }

    /**
     * Evaluates user speech for instant voice activation/deactivation of Wingman Privacy Shield.
     * Returns `true` if the utterance toggled the shield state.
     */
    fun handleVoiceCue(
        transcript: String,
        context: Context? = null,
        nowMillis: Long = nowMs()
    ): Boolean {
        val clean = transcript.trim()
        if (clean.isEmpty()) return false
        if (DEACTIVATE_CUE_REGEX.containsMatchIn(clean)) {
            deactivate(context, "voice_exit_cue")
            return true
        }
        if (ACTIVATE_CUE_REGEX.containsMatchIn(clean)) {
            activate(context, "voice_activate_cue", DEFAULT_TTL_MS, nowMillis)
            return true
        }
        return false
    }

    /**
     * Multi-voice ambient speakerphone auto-guard: activates Wingman Shield automatically
     * when multiple nearby voices are detected without a wired/Bluetooth headset connected.
     */
    fun onMultiVoiceSpeakerphoneDetected(
        multiVoiceOverlapDetected: Boolean,
        isHeadsetConnected: Boolean,
        context: Context? = null,
        nowMillis: Long = nowMs()
    ): Boolean {
        if (multiVoiceOverlapDetected && !isHeadsetConnected) {
            activate(context, "multi_voice_speakerphone_guard", DEFAULT_TTL_MS, nowMillis)
            return true
        }
        return false
    }

    fun persistToDisk(context: Context, state: SocialShieldState = _stateFlow.value) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SHIELD_ACTIVE, state.active)
                .putString(KEY_SHIELD_REASON, state.reason)
                .putLong(KEY_SHIELD_ACTIVATED_AT, state.activatedAtMs)
                .putLong(KEY_SHIELD_EXPIRES_AT, state.expiresAtMs)
                .apply()
        }
    }

    /**
     * Rehydrates Wingman Privacy Shield across Android process death, strictly enforcing the 3h TTL.
     */
    fun hydrateFromDisk(context: Context, nowMillis: Long = nowMs()): SocialShieldState {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val active = prefs.getBoolean(KEY_SHIELD_ACTIVE, false)
        val reason = prefs.getString(KEY_SHIELD_REASON, "").orEmpty()
        val activatedAt = prefs.getLong(KEY_SHIELD_ACTIVATED_AT, 0L)
        val expiresAt = prefs.getLong(KEY_SHIELD_EXPIRES_AT, 0L)

        val restored = if (active && expiresAt > nowMillis) {
            SocialShieldState(
                active = true,
                reason = reason.ifBlank { "restored_after_restart" },
                activatedAtMs = activatedAt,
                expiresAtMs = expiresAt
            )
        } else {
            SocialShieldState(active = false, reason = if (active) "ttl_expired_on_restart" else "")
        }

        synchronized(lock) {
            _stateFlow.value = restored
        }
        if (active && !restored.active) {
            persistToDisk(context, restored)
        }
        return restored
    }

    fun clearForTesting(context: Context? = null) {
        clockOverrideForTesting = null
        synchronized(lock) {
            _stateFlow.value = SocialShieldState()
        }
        context?.let {
            runCatching {
                it.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEY_SHIELD_ACTIVE)
                    .remove(KEY_SHIELD_REASON)
                    .remove(KEY_SHIELD_ACTIVATED_AT)
                    .remove(KEY_SHIELD_EXPIRES_AT)
                    .apply()
            }
        }
    }
}

/**
 * JARVIS V4.5 — Strictly On-Demand, Voice-Only Visual Co-Presence Engine (CameraX Image-Only & API 30+ Screen).
 *
 * Confirmed Phase 1 UX Policy:
 * - 100% OFF by default; triggered ONLY by explicit user voice cues ("dekh toh bhai", "camera dekh",
 *   "screen dekh", "ye dekh") with ZERO extra UI launch buttons.
 * - Live pulsing Eye/Lens privacy indicator pill while active (with 1-tap close).
 * - Hard 60-second inactivity auto-kill TTL.
 * - Permanent Privacy Firewall blocking banking/UPI/password/OTP packages AND `FLAG_SECURE` windows.
 * - Accessibility `takeScreenshot()` strictly throttled to >= 1500ms.
 * - CameraX strictly image-only (ZERO VideoCapture / ZERO mic contention).
 * - ZERO disk persistence of frames; explicit resource release in `try/finally`.
 */
object VisualCoPresenceEngine {

    const val HARD_INACTIVITY_TTL_MS = 60_000L
    const val MIN_SCREENSHOT_INTERVAL_MS = 1_500L
    const val PRIVACY_REFUSAL_LINE = "Private screen hai bhai, main nahi dekh raha."

    private val CAMERA_CUE_REGEX = Regex(
        "(?:\\b(?:camera\\s+dekh|camera\\s+khol|front\\s+camera\\s+dekh|outfit\\s+dekh|mujhe\\s+dekh|ye\\s+dekh\\s+camera)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val SCREEN_CUE_REGEX = Regex(
        "(?:\\b(?:screen\\s+dekh|meri\\s+screen\\s+dekh|dekh\\s+toh\\s+bhai|ye\\s+dekh|yeh\\s+dekh|isko\\s+dekh|look\\s+at\\s+my\\s+screen|check\\s+my\\s+screen)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val STOP_CUE_REGEX = Regex(
        "(?:\\b(?:bas\\s+dekh\\s+liya|camera\\s+band\\s+kar|screen\\s+band\\s+kar|dekhna\\s+band\\s+kar|stop\\s+looking|close\\s+camera|vision\\s+off)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val BLOCKED_PRIVACY_PACKAGE_EXACT = setOf(
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "com.phonepe.app",                        // PhonePe
        "net.one97.paytm",                        // Paytm
        "in.org.npci.upiapp",                     // BHIM UPI
        "com.fampay.in",                          // FamApp
        "com.dreamplug.androidapp",               // CRED
        "com.sbi.lotusintouch",                   // YONO SBI
        "com.sbi.SBIFreedomPlus",
        "com.snapwork.hdfc",                      // HDFC Bank
        "com.csam.icici.bank.imobile",            // iMobile ICICI
        "com.axis.mobile",                        // Axis Mobile
        "com.msf.kbank.mobile",                   // Kotak
        "com.agilebits.onepassword",              // 1Password
        "com.onepassword.android",
        "com.x8bit.bitwarden",                    // Bitwarden
        "com.lastpass.lpandroid",                 // LastPass
        "keepass2android.keepass2android",        // KeePass
        "com.dashlane",                           // Dashlane
        "com.google.android.apps.authenticator2", // Authenticator
        "com.authy.authy",                        // Authy
        "com.azure.authenticator"                 // Microsoft Authenticator
    )

    private val BLOCKED_PRIVACY_PACKAGE_KEYWORDS = listOf(
        "bank", "upi", "paisa", "paytm", "phonepe", "bhim", "wallet",
        "1password", "bitwarden", "keepass", "lastpass", "dashlane",
        "authenticator", "password", "vault", "netbanking"
    )

    private val BLOCKED_SCREEN_TEXT_REGEX = Regex(
        "(?:\\b(?:enter\\s+(?:upi\\s+)?pin|mpin|cvv|one\\s*time\\s*password|otp\\s+is|enter\\s+otp|netbanking\\s+password|card\\s+number)\\b)",
        RegexOption.IGNORE_CASE
    )

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val lock = Any()
    private var lastScreenshotAtMs: Long = 0L

    private val _stateFlow = MutableStateFlow(VisualCoPresenceState())
    val stateFlow: StateFlow<VisualCoPresenceState> = _stateFlow.asStateFlow()

    val currentState: VisualCoPresenceState
        get() {
            checkAndEnforceHardTtl()
            return _stateFlow.value
        }

    data class VisionTriggerResult(
        val handled: Boolean,
        val mode: VisualCoPresenceMode,
        val privacyBlocked: Boolean = false,
        val replyOverride: String? = null,
        val reason: String = ""
    )

    data class PrivacyFirewallVerdict(
        val allowed: Boolean,
        val blockedReason: String = "",
        val refusalLine: String = ""
    )

    /**
     * Permanent Privacy Firewall: blocks banking, UPI, password managers, authenticator apps,
     * OTP screens, and Android `FLAG_SECURE` windows without exception.
     */
    fun evaluatePrivacyFirewall(
        foregroundPackage: String?,
        isFlagSecureWindow: Boolean = false,
        visibleScreenHint: String = ""
    ): PrivacyFirewallVerdict {
        if (isFlagSecureWindow) {
            return PrivacyFirewallVerdict(
                allowed = false,
                blockedReason = "flag_secure_window",
                refusalLine = PRIVACY_REFUSAL_LINE
            )
        }
        val pkg = foregroundPackage?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (pkg.isNotEmpty()) {
            if (pkg in BLOCKED_PRIVACY_PACKAGE_EXACT ||
                BLOCKED_PRIVACY_PACKAGE_KEYWORDS.any { pkg.contains(it) }
            ) {
                return PrivacyFirewallVerdict(
                    allowed = false,
                    blockedReason = "blocked_private_package:$pkg",
                    refusalLine = PRIVACY_REFUSAL_LINE
                )
            }
        }
        if (visibleScreenHint.isNotBlank() && BLOCKED_SCREEN_TEXT_REGEX.containsMatchIn(visibleScreenHint)) {
            return PrivacyFirewallVerdict(
                allowed = false,
                blockedReason = "blocked_otp_or_pin_screen",
                refusalLine = PRIVACY_REFUSAL_LINE
            )
        }
        return PrivacyFirewallVerdict(allowed = true)
    }

    /**
     * Voice-only entry/exit router. Returns `handled = true` if the transcript started/stopped
     * visual co-presence or hit the Privacy Firewall.
     */
    fun handleVoiceCue(
        transcript: String,
        foregroundPackage: String? = null,
        isFlagSecureWindow: Boolean = false,
        visibleScreenHint: String = "",
        nowMillis: Long = nowMs()
    ): VisionTriggerResult {
        val clean = transcript.trim()
        if (clean.isEmpty()) {
            return VisionTriggerResult(handled = false, mode = VisualCoPresenceMode.OFF)
        }

        if (STOP_CUE_REGEX.containsMatchIn(clean)) {
            stopSession("voice_stop_cue")
            return VisionTriggerResult(
                handled = true,
                mode = VisualCoPresenceMode.OFF,
                reason = "voice_stop_cue"
            )
        }

        val requestedMode = when {
            CAMERA_CUE_REGEX.containsMatchIn(clean) -> VisualCoPresenceMode.CAMERA_IMAGE_ONLY
            SCREEN_CUE_REGEX.containsMatchIn(clean) -> VisualCoPresenceMode.SCREEN_A11Y
            else -> return VisionTriggerResult(handled = false, mode = VisualCoPresenceMode.OFF)
        }

        if (requestedMode == VisualCoPresenceMode.SCREEN_A11Y) {
            val verdict = evaluatePrivacyFirewall(foregroundPackage, isFlagSecureWindow, visibleScreenHint)
            if (!verdict.allowed) {
                stopSession(verdict.blockedReason, blockedPackage = foregroundPackage)
                return VisionTriggerResult(
                    handled = true,
                    mode = VisualCoPresenceMode.OFF,
                    privacyBlocked = true,
                    replyOverride = verdict.refusalLine,
                    reason = verdict.blockedReason
                )
            }
        }

        startSession(requestedMode, nowMillis)
        return VisionTriggerResult(
            handled = true,
            mode = requestedMode,
            reason = "voice_cue_started"
        )
    }

    fun startSession(mode: VisualCoPresenceMode, nowMillis: Long = nowMs()): VisualCoPresenceState {
        if (mode == VisualCoPresenceMode.OFF) return stopSession("explicit_off")
        val next = VisualCoPresenceState(
            mode = mode,
            active = true,
            startedAtMs = nowMillis,
            lastActivityAtMs = nowMillis,
            expiresAtMs = nowMillis + HARD_INACTIVITY_TTL_MS,
            privacyBlockedPackage = null,
            statusNote = if (mode == VisualCoPresenceMode.CAMERA_IMAGE_ONLY) {
                "CameraX image-only · auto-closes in 60s"
            } else {
                "Screen check · auto-closes in 60s"
            }
        )
        synchronized(lock) {
            _stateFlow.value = next
        }
        return next
    }

    fun recordFrameActivity(nowMillis: Long = nowMs()): Boolean {
        synchronized(lock) {
            val cur = _stateFlow.value
            if (!cur.active) return false
            if (nowMillis >= cur.expiresAtMs) {
                _stateFlow.value = VisualCoPresenceState(statusNote = "ttl_60s_expired")
                return false
            }
            _stateFlow.value = cur.copy(
                lastActivityAtMs = nowMillis,
                expiresAtMs = nowMillis + HARD_INACTIVITY_TTL_MS
            )
            return true
        }
    }

    fun checkAndEnforceHardTtl(nowMillis: Long = nowMs()): Boolean {
        synchronized(lock) {
            val cur = _stateFlow.value
            if (cur.active && nowMillis >= cur.expiresAtMs) {
                _stateFlow.value = VisualCoPresenceState(statusNote = "ttl_60s_auto_killed")
                return true
            }
            return false
        }
    }

    /**
     * Strict >= 1500ms Accessibility screenshot throttle + Privacy Firewall enforcement.
     */
    fun canCaptureAccessibilityScreenshot(
        foregroundPackage: String?,
        isFlagSecureWindow: Boolean = false,
        visibleScreenHint: String = "",
        nowMillis: Long = nowMs()
    ): Pair<Boolean, String> {
        checkAndEnforceHardTtl(nowMillis)
        val firewall = evaluatePrivacyFirewall(foregroundPackage, isFlagSecureWindow, visibleScreenHint)
        if (!firewall.allowed) {
            stopSession(firewall.blockedReason, blockedPackage = foregroundPackage)
            return false to firewall.blockedReason
        }
        synchronized(lock) {
            val cur = _stateFlow.value
            if (!cur.active || cur.mode != VisualCoPresenceMode.SCREEN_A11Y) {
                return false to "screen_copresence_not_active"
            }
            if (lastScreenshotAtMs > 0L && (nowMillis - lastScreenshotAtMs) < MIN_SCREENSHOT_INTERVAL_MS) {
                return false to "screenshot_throttled_1500ms"
            }
            lastScreenshotAtMs = nowMillis
            return true to "allowed"
        }
    }

    /**
     * Safe RAM-only frame processing helper guaranteeing cleanup in `try/finally` with ZERO disk writes.
     */
    inline fun <T> withTransientFrameCleanup(
        onReleaseFrame: () -> Unit,
        block: () -> T
    ): T {
        return try {
            block()
        } finally {
            runCatching { onReleaseFrame() }
        }
    }

    fun stopSession(reason: String = "manual_close", blockedPackage: String? = null): VisualCoPresenceState {
        val next = VisualCoPresenceState(
            mode = VisualCoPresenceMode.OFF,
            active = false,
            privacyBlockedPackage = blockedPackage,
            statusNote = reason
        )
        synchronized(lock) {
            _stateFlow.value = next
        }
        return next
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
        synchronized(lock) {
            lastScreenshotAtMs = 0L
            _stateFlow.value = VisualCoPresenceState()
        }
    }
}

/**
 * JARVIS V4.5 — Quiet Co-Working / Silent Companion Mode (0 API Tokens).
 *
 * Activated by voice cue ("bhai bas paas reh, kaam kar raha hoon", "saath baith ja", "quiet mode").
 * Keeps mic dormant (0 tokens), renders slow <= 30fps breathing orb (pausing on background / Battery Saver),
 * delivers at most ONE gentle hydration/eye-break nudge after 60 minutes, and survives process restarts.
 */
object QuietCoWorkingMode {

    const val HYDRATION_NUDGE_DELAY_MS = 60L * 60_000L // 60 minutes
    const val MAX_ORB_BREATH_FPS = 30
    private const val PREFS_NAME = "jarvis_v45_persistence_prefs"
    private const val KEY_ACTIVE = "quiet_coworking_active"
    private const val KEY_STARTED_AT = "quiet_coworking_started_at"
    private const val KEY_NUDGE_DELIVERED = "quiet_coworking_nudge_delivered"
    private const val KEY_LAST_NUDGE_AT = "quiet_coworking_last_nudge_at"

    private val ENTER_CUE_REGEX = Regex(
        "(?:\\b(?:bas\\s+paas\\s+reh|saath\\s+baith\\s+ja|kaam\\s+kar\\s+raha\\s+hoon|quiet\\s+co-?working|quiet\\s+mode|silent\\s+companion|just\\s+sit\\s+with\\s+me|stay\\s+quiet\\s+with\\s+me)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val EXIT_CUE_REGEX = Regex(
        "(?:\\b(?:break\\s+le\\s+raha|kaam\\s+ho\\s+gaya|quiet\\s+mode\\s+off|wake\\s+up\\s+jarvis|done\\s+working)\\b)",
        RegexOption.IGNORE_CASE
    )

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val lock = Any()
    private val _stateFlow = MutableStateFlow(QuietCoWorkingState())
    val stateFlow: StateFlow<QuietCoWorkingState> = _stateFlow.asStateFlow()

    val isActive: Boolean
        get() = _stateFlow.value.active

    fun enter(context: Context? = null, nowMillis: Long = nowMs()): QuietCoWorkingState {
        val next = QuietCoWorkingState(
            active = true,
            startedAtMs = nowMillis,
            hydrationNudgeDelivered = false,
            lastNudgeAtMs = 0L
        )
        synchronized(lock) {
            _stateFlow.value = next
        }
        context?.let { persistToDisk(it, next) }
        return next
    }

    fun exit(context: Context? = null): QuietCoWorkingState {
        val next = QuietCoWorkingState(active = false)
        synchronized(lock) {
            _stateFlow.value = next
        }
        context?.let { persistToDisk(it, next) }
        return next
    }

    fun handleVoiceCue(transcript: String, context: Context? = null, nowMillis: Long = nowMs()): Boolean {
        val clean = transcript.trim()
        if (clean.isEmpty()) return false
        if (EXIT_CUE_REGEX.containsMatchIn(clean) && isActive) {
            exit(context)
            return true
        }
        if (ENTER_CUE_REGEX.containsMatchIn(clean)) {
            enter(context, nowMillis)
            return true
        }
        return false
    }

    /**
     * Checks if the single 60-minute gentle hydration/eye-break nudge is due.
     * Fires at most ONCE per Quiet Co-Working session (zero API tokens).
     */
    fun pollGentleHydrationNudge(
        context: Context? = null,
        nowMillis: Long = nowMs()
    ): String? {
        synchronized(lock) {
            val cur = _stateFlow.value
            if (!cur.active || cur.hydrationNudgeDelivered) return null
            if ((nowMillis - cur.startedAtMs) < HYDRATION_NUDGE_DELAY_MS) return null
            val updated = cur.copy(
                hydrationNudgeDelivered = true,
                lastNudgeAtMs = nowMillis
            )
            _stateFlow.value = updated
            context?.let { persistToDisk(it, updated) }
            return "Ek ghanta ho gaya focus mein — thoda paani pee lijiye aur 20 second aankhon ko rest de dijiye."
        }
    }

    /**
     * Returns whether the slow <= 30fps breathing animation should run (false on background or Battery Saver).
     */
    fun shouldAnimateOrbBreathing(
        isAppInForeground: Boolean,
        isBatterySaverOn: Boolean
    ): Boolean {
        return isActive && isAppInForeground && !isBatterySaverOn
    }

    fun persistToDisk(context: Context, state: QuietCoWorkingState = _stateFlow.value) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ACTIVE, state.active)
                .putLong(KEY_STARTED_AT, state.startedAtMs)
                .putBoolean(KEY_NUDGE_DELIVERED, state.hydrationNudgeDelivered)
                .putLong(KEY_LAST_NUDGE_AT, state.lastNudgeAtMs)
                .apply()
        }
    }

    fun hydrateFromDisk(context: Context): QuietCoWorkingState {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val restored = QuietCoWorkingState(
            active = prefs.getBoolean(KEY_ACTIVE, false),
            startedAtMs = prefs.getLong(KEY_STARTED_AT, 0L),
            hydrationNudgeDelivered = prefs.getBoolean(KEY_NUDGE_DELIVERED, false),
            lastNudgeAtMs = prefs.getLong(KEY_LAST_NUDGE_AT, 0L)
        )
        synchronized(lock) {
            _stateFlow.value = restored
        }
        return restored
    }

    fun clearForTesting(context: Context? = null) {
        clockOverrideForTesting = null
        synchronized(lock) {
            _stateFlow.value = QuietCoWorkingState()
        }
        context?.let {
            runCatching {
                it.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEY_ACTIVE)
                    .remove(KEY_STARTED_AT)
                    .remove(KEY_NUDGE_DELIVERED)
                    .remove(KEY_LAST_NUDGE_AT)
                    .apply()
            }
        }
    }
}

/**
 * JARVIS V4.5 — Phone-Only Ambient Vibe Orchestrator (100% Zero IoT / Zero Room Hardware).
 *
 * Confirmed Phase 1 Choice + Safeguard #2:
 * - Shifts Living Clay Orb to Deep-Teal / Warm-Amber calm palette and mutes non-essential banter.
 * - Automatic direct YouTube chill/lo-fi handoff WITHOUT 1-tap prompt, strictly gated by Safeguard #2:
 *   1) Only triggers AFTER JARVIS finishes delivering its reassuring reply (`onReassuringReplyCompleted`).
 *   2) Blocked if `TypingRhythmSensor.isDraftInProgress()` is true.
 *   3) Hard-suppressed whenever `SocialContextShield.isActive()` is true.
 *   4) Strict >= 2-hour cooldown per stress episode.
 *   5) Suppressed during P1–P3 / calls / active media playback (`AudioManager.isMusicActive`).
 * - Optional tactile `4s Inhale / 4s Exhale` breathing pacer via `AffectiveHapticsEngine`
 *   that suppresses `LocalAcousticMoodSensor` while running + 300ms tail, skips DND/Silent/Haptics OFF/Battery Saver,
 *   and cancels immediately on speech, tap, or backgrounding.
 */
object AmbientVibeOrchestrator {

    const val YOUTUBE_EPISODE_COOLDOWN_MS = 2L * 3600_000L // Strict >= 2h cooldown per stress episode
    const val BREATHING_PHASE_MS = 4_000L
    const val DEFAULT_CHILL_YOUTUBE_QUERY = "late night lofi chill rain ambient beats"

    @Volatile
    var clockOverrideForTesting: Clock? = null

    @Volatile
    var youtubeLauncherOverrideForTesting: ((Intent, String) -> Boolean)? = null

    private fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var breathingJob: Job? = null

    private val _stateFlow = MutableStateFlow(AmbientVibeState())
    val stateFlow: StateFlow<AmbientVibeState> = _stateFlow.asStateFlow()

    val currentState: AmbientVibeState
        get() = _stateFlow.value

    data class VibeHandoffDecision(
        val launched: Boolean,
        val reason: String,
        val query: String = DEFAULT_CHILL_YOUTUBE_QUERY
    )

    /**
     * Activates calm orb aura, mutes non-essential banter, and arms pending YouTube handoff
     * until JARVIS finishes its reassuring reply (Safeguard #2).
     */
    fun activateCalmSanctuaryForStress(
        isStressOrExhaustion: Boolean,
        query: String = DEFAULT_CHILL_YOUTUBE_QUERY
    ): AmbientVibeState {
        synchronized(lock) {
            val cur = _stateFlow.value
            val updated = if (isStressOrExhaustion) {
                cur.copy(
                    calmAuraActive = true,
                    nonEssentialBanterMuted = true,
                    pendingYoutubeHandoff = true,
                    lastYoutubeQuery = query.ifBlank { DEFAULT_CHILL_YOUTUBE_QUERY }
                )
            } else {
                cur.copy(
                    calmAuraActive = false,
                    nonEssentialBanterMuted = false,
                    pendingYoutubeHandoff = false
                )
            }
            _stateFlow.value = updated
            return updated
        }
    }

    /**
     * Safeguard #2 Polished Automatic YouTube Vibe Handoff:
     * Invoked strictly AFTER JARVIS finishes its reassuring reply.
     */
    fun onReassuringReplyCompleted(
        context: Context,
        isP1ToP3OrCallActive: Boolean = false,
        isMediaAlreadyPlaying: Boolean? = null,
        nowMillis: Long = nowMs()
    ): VibeHandoffDecision {
        val cur = synchronized(lock) { _stateFlow.value }
        if (!cur.calmAuraActive || !cur.pendingYoutubeHandoff) {
            return VibeHandoffDecision(launched = false, reason = "no_pending_stress_handoff")
        }
        if (TypingRhythmSensor.isDraftInProgress()) {
            return VibeHandoffDecision(launched = false, reason = "typing_draft_in_progress")
        }
        if (SocialContextShield.isActive(nowMillis)) {
            synchronized(lock) { _stateFlow.value = _stateFlow.value.copy(pendingYoutubeHandoff = false) }
            return VibeHandoffDecision(launched = false, reason = "social_context_shield_active")
        }
        if (isP1ToP3OrCallActive) {
            return VibeHandoffDecision(launched = false, reason = "p1_to_p3_or_call_active")
        }
        if (cur.lastYoutubeHandoffAtMs > 0L && (nowMillis - cur.lastYoutubeHandoffAtMs) < YOUTUBE_EPISODE_COOLDOWN_MS) {
            synchronized(lock) { _stateFlow.value = _stateFlow.value.copy(pendingYoutubeHandoff = false) }
            return VibeHandoffDecision(launched = false, reason = "episode_2h_cooldown_active")
        }

        val mediaPlaying = isMediaAlreadyPlaying ?: runCatching {
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.isMusicActive == true ||
                am?.mode == AudioManager.MODE_IN_CALL ||
                am?.mode == AudioManager.MODE_IN_COMMUNICATION
        }.getOrDefault(false)
        if (mediaPlaying) {
            return VibeHandoffDecision(launched = false, reason = "active_media_or_call_playing")
        }

        val query = cur.lastYoutubeQuery.ifBlank { DEFAULT_CHILL_YOUTUBE_QUERY }
        val intent = buildYoutubeChillIntent(query)

        val launched = youtubeLauncherOverrideForTesting?.invoke(intent, query) ?: runCatching {
            context.applicationContext.startActivity(intent)
            true
        }.getOrDefault(false)

        if (launched) {
            synchronized(lock) {
                _stateFlow.value = _stateFlow.value.copy(
                    pendingYoutubeHandoff = false,
                    lastYoutubeHandoffAtMs = nowMillis,
                    lastYoutubeQuery = query
                )
            }
            return VibeHandoffDecision(launched = true, reason = "youtube_chill_launched", query = query)
        }
        return VibeHandoffDecision(launched = false, reason = "youtube_intent_unavailable", query = query)
    }

    fun buildYoutubeChillIntent(query: String = DEFAULT_CHILL_YOUTUBE_QUERY): Intent {
        val encoded = Uri.encode(query.ifBlank { DEFAULT_CHILL_YOUTUBE_QUERY })
        val uri = Uri.parse("https://www.youtube.com/results?search_query=$encoded")
        return Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Optional Tactile 4s Inhale / 4s Exhale Breathing Pacer.
     * - Skips under DND, Silent ringer, System Haptics OFF, or Battery Saver.
     * - Suppresses `LocalAcousticMoodSensor` throughout the pulse + 300ms tail.
     * - Instant cancellation on speech, tap, or app backgrounding via `cancelBreathingPacer()`.
     */
    fun startBreathingPacer(
        context: Context,
        cycles: Int = 3,
        nowMillis: Long = nowMs()
    ): Boolean {
        val appCtx = context.applicationContext
        if (AffectiveHapticsEngine.checkEnvironmentBlockReason(appCtx) != null) {
            return false
        }
        val batterySaverOn = runCatching {
            val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isPowerSaveMode == true
        }.getOrDefault(false)
        if (batterySaverOn) return false

        cancelBreathingPacer("restart")
        val safeCycles = cycles.coerceIn(1, 5)
        // Arm immediate acoustic suppression across first phase + 300ms tail
        LocalAcousticMoodSensor.suppressForWindowMs(
            BREATHING_PHASE_MS + LocalAcousticMoodSensor.HAPTIC_SUPPRESSION_WINDOW_MS,
            nowMillis
        )

        synchronized(lock) {
            _stateFlow.value = _stateFlow.value.copy(
                calmAuraActive = true,
                breathingPacerRunning = true,
                breathingPhaseLabel = "Inhale (4s)"
            )
            breathingJob = scope.launch {
                try {
                    repeat(safeCycles) {
                        if (!isActive) return@launch
                        _stateFlow.value = _stateFlow.value.copy(breathingPhaseLabel = "Inhale (4s)")
                        LocalAcousticMoodSensor.suppressForWindowMs(
                            BREATHING_PHASE_MS + LocalAcousticMoodSensor.HAPTIC_SUPPRESSION_WINDOW_MS
                        )
                        fireGentleBreathPulse(appCtx, inhale = true)
                        delay(BREATHING_PHASE_MS)

                        if (!isActive) return@launch
                        _stateFlow.value = _stateFlow.value.copy(breathingPhaseLabel = "Exhale (4s)")
                        LocalAcousticMoodSensor.suppressForWindowMs(
                            BREATHING_PHASE_MS + LocalAcousticMoodSensor.HAPTIC_SUPPRESSION_WINDOW_MS
                        )
                        fireGentleBreathPulse(appCtx, inhale = false)
                        delay(BREATHING_PHASE_MS)
                    }
                } catch (_: CancellationException) {
                    // Immediate clean cancel
                } finally {
                    LocalAcousticMoodSensor.notifyHapticPulse()
                    _stateFlow.value = _stateFlow.value.copy(
                        breathingPacerRunning = false,
                        breathingPhaseLabel = ""
                    )
                }
            }
        }
        return true
    }

    fun cancelBreathingPacer(reason: String = "user_interrupt") {
        synchronized(lock) {
            breathingJob?.cancel()
            breathingJob = null
            if (_stateFlow.value.breathingPacerRunning) {
                LocalAcousticMoodSensor.notifyHapticPulse()
                _stateFlow.value = _stateFlow.value.copy(
                    breathingPacerRunning = false,
                    breathingPhaseLabel = ""
                )
            }
        }
    }

    private fun fireGentleBreathPulse(context: Context, inhale: Boolean) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val hasAmp = runCatching { vibrator.hasAmplitudeControl() }.getOrDefault(false)
                val timings = if (inhale) longArrayOf(0L, 45L, 250L, 65L) else longArrayOf(0L, 65L, 250L, 35L)
                val effect = if (hasAmp) {
                    val amps = if (inhale) intArrayOf(0, 40, 0, 70) else intArrayOf(0, 65, 0, 35)
                    VibrationEffect.createWaveform(timings, amps, -1)
                } else {
                    VibrationEffect.createWaveform(timings, -1)
                }
                vibrator.vibrate(effect)
            }
        }
    }

    fun clearForTesting() {
        cancelBreathingPacer("test_reset")
        clockOverrideForTesting = null
        youtubeLauncherOverrideForTesting = null
        synchronized(lock) {
            _stateFlow.value = AmbientVibeState()
        }
    }
}
