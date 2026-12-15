package com.jarvis.assistant.sentinel

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt

/**
 * JARVIS V6.5 Lock #1 — Biometric (Class-3 BIOMETRIC_STRONG ONLY) + Master Security PIN Fallback
 * for Anti-Theft Alarm Disarm (Zero Owner Lockout).
 *
 * Policy:
 * - Pre-trigger (`ARMED` / `GRACE_COUNTDOWN` before siren triggers): instant 1-tap disarm.
 * - Post-trigger (`ALARM_TRIGGERED`):
 *   - Strictly requires `BiometricManager.Authenticators.BIOMETRIC_STRONG` (weak 2D face unlock
 *     `BIOMETRIC_WEAK` is explicitly rejected).
 *   - ALSO supports verified in-app Master Security PIN fallback so wet hands or 5-attempt Android
 *     biometric lockout NEVER locks out the real owner.
 */
object SentinelDisarmAuthenticator {

    const val REQUIRED_BIOMETRIC_AUTHENTICATOR: Int = BiometricManager.Authenticators.BIOMETRIC_STRONG

    fun canAuthenticateStrongBiometric(context: Context): Boolean {
        val manager = BiometricManager.from(context.applicationContext)
        return manager.canAuthenticate(REQUIRED_BIOMETRIC_AUTHENTICATOR) == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun buildStrongBiometricPromptInfo(
        title: String = "Disarm JARVIS Sentinel Alarm",
        subtitle: String = "Class-3 strong biometric required (or use Master Security PIN)"
    ): BiometricPrompt.PromptInfo {
        return BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(REQUIRED_BIOMETRIC_AUTHENTICATOR)
            .setNegativeButtonText("Use Master PIN")
            .build()
    }

    fun evaluateDisarmAttempt(
        context: Context,
        lifecycleState: SentinelLifecycleState,
        biometricClassUsed: Int? = null,
        masterPinInput: String? = null
    ): DisarmAuthResult {
        // Pre-trigger disarm is always instant via 1-tap tile or Settings toggle
        if (lifecycleState != SentinelLifecycleState.ALARM_TRIGGERED) {
            return DisarmAuthResult(
                allowed = true,
                status = DisarmAuthStatus.DISARMED_PRE_TRIGGER,
                message = "Sentinel disarmed"
            )
        }

        // Post-trigger Path A: Biometric Strong ONLY (explicitly reject BIOMETRIC_WEAK / 2D face)
        if (biometricClassUsed != null) {
            return if (biometricClassUsed == BiometricManager.Authenticators.BIOMETRIC_STRONG) {
                DisarmAuthResult(
                    allowed = true,
                    status = DisarmAuthStatus.DISARMED_BIOMETRIC_STRONG,
                    message = "Sentinel alarm disarmed with strong biometrics"
                )
            } else {
                DisarmAuthResult(
                    allowed = false,
                    status = DisarmAuthStatus.REJECTED_WEAK_BIOMETRIC,
                    message = "Weak biometric rejected — Class-3 strong biometric or Master PIN required"
                )
            }
        }

        // Post-trigger Path B: Verified Master Security PIN fallback (zero owner lockout)
        if (!masterPinInput.isNullOrBlank()) {
            return if (SentinelSecurityStore.verifyMasterPin(context, masterPinInput)) {
                DisarmAuthResult(
                    allowed = true,
                    status = DisarmAuthStatus.DISARMED_MASTER_PIN,
                    message = "Sentinel alarm disarmed with Master Security PIN"
                )
            } else {
                DisarmAuthResult(
                    allowed = false,
                    status = DisarmAuthStatus.REJECTED_INVALID_PIN,
                    message = "Incorrect Master Security PIN"
                )
            }
        }

        return DisarmAuthResult(
            allowed = false,
            status = DisarmAuthStatus.BIOMETRIC_OR_MASTER_PIN_REQUIRED,
            message = "Alarm active — verify with Class-3 strong biometric or Master Security PIN"
        )
    }
}
