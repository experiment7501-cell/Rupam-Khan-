package com.jarvis.assistant.sentinel

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * JARVIS V7 — Smart Phone Guards DeviceAdminReceiver (`<watch-login />`).
 *
 * - Counts consecutive failed lock-screen attempts inside [onPasswordFailed].
 * - Triggers silent local AES-256-GCM Intruder Selfie capture once attempts reach `>= 2`
 *   and `INTRUDER_SELFIE` is enabled (wrapped in strict non-crashing lifecycle/error guards).
 * - Strictly resets failed-attempt counter back to `0` inside [onPasswordSucceeded].
 */
class SmartGuardDeviceAdminReceiver : DeviceAdminReceiver() {

    private val captureScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Deprecated("Handled for universal Android DeviceAdmin compatibility across API 26–36")
    override fun onPasswordFailed(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val count = SentinelSecurityStore.incrementFailedUnlockAttempts(appContext)
        SentinelGuardService.updateFailedUnlockAttempts(appContext, count)

        val enabledModes = SentinelSecurityStore.getEnabledGuardModes(appContext)
        if (SentinelGuardMode.INTRUDER_SELFIE !in enabledModes) return
        if (count < SentinelSecurityStore.INTRUDER_FAILURE_THRESHOLD) return

        val now = System.currentTimeMillis()
        val lastCapture = SentinelSecurityStore.getLastIntruderCaptureMs(appContext)
        if (lastCapture > 0L && (now - lastCapture) < IntruderSelfieCaptureEngine.INTRUDER_INCIDENT_COOLDOWN_MS) {
            Log.d(TAG, "Suppressing duplicate intruder trigger on attempt $count: within 15s incident cooldown")
            return
        }

        val pendingResult = runCatching { goAsync() }.getOrNull()
        captureScope.launch {
            try {
                val record = runCatching {
                    IntruderSelfieCaptureEngine.captureFrontCameraBurstsAndEncryptSafely(
                        context = appContext,
                        triggerMode = SentinelGuardMode.INTRUDER_SELFIE,
                        nowMs = now
                    )
                }.onFailure { err ->
                    Log.w(TAG, "Guarded intruder selfie capture error: ${com.jarvis.assistant.privacy.SecretLogRedactor.redact(err.message)}")
                }.getOrNull()

                if (record != null) {
                    SentinelGuardService.onIntruderEvidenceCaptured(appContext, count)
                }
            } finally {
                runCatching { pendingResult?.finish() }
            }
        }
    }

    @Deprecated("Handled for universal Android DeviceAdmin compatibility across API 26–36")
    override fun onPasswordSucceeded(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        SentinelSecurityStore.resetFailedUnlockAttempts(appContext)
        SentinelGuardService.updateFailedUnlockAttempts(appContext, 0)
    }

    companion object {
        private const val TAG = "SmartGuardDevAdmin"

        fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, SmartGuardDeviceAdminReceiver::class.java)

        fun isAdminActive(context: Context): Boolean = runCatching {
            val dpm = context.applicationContext.getSystemService(DevicePolicyManager::class.java)
            dpm?.isAdminActive(componentName(context)) == true
        }.getOrDefault(false)

        fun buildAddDeviceAdminIntent(context: Context): Intent =
            Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, componentName(context))
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Needed locally to detect 2 consecutive wrong lock-screen unlocks and capture an encrypted intruder selfie on-device."
                )
            }
    }
}
