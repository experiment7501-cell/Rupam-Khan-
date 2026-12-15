package com.jarvis.assistant.vault

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.annotation.Keep
import androidx.biometric.BiometricManager
import com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel
import com.jarvis.assistant.sentinel.IntruderSelfieCaptureEngine
import com.jarvis.assistant.sentinel.SentinelSecurityStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

@Keep
data class PcVaultUiSnapshot(
    val initialized: Boolean = false,
    val unlocked: Boolean = false,
    val activeMode: String = "LOCKED",
    val hasPhoneShareB: Boolean = false,
    val fileCount: Int = 0,
    val disconnectGraceSeconds: Int = SentinelSecurityStore.DEFAULT_VAULT_DISCONNECT_GRACE_SECONDS,
    val idleTimeoutMinutes: Int = SentinelSecurityStore.DEFAULT_VAULT_IDLE_TIMEOUT_MINUTES,
    val pendingOneTimeMnemonic24: String? = null,
    val lastStatusMessage: String = "PC Vault locked"
)

/**
 * JARVIS V6.5 Pillar 3 — Android 2-of-2 Split-Key PC Vault Controller.
 *
 * Security invariants:
 * - Phone Share B is encrypted with hardware-backed AndroidKeyStore AES-256-GCM before storage
 *   and is ONLY released for WSS dispatch after verifying `BIOMETRIC_STRONG` (or verified Master PIN).
 * - The 24-word BIP-39 recovery phrase returned by `#109 vault_init` is held strictly in transient
 *   in-memory UI state for ONE-TIME display and cleared immediately upon user acknowledgement
 *   (`acknowledgeOneTimeMnemonic()`). Never written to disk, Gemini, UnifiedTimelineRepository, or logs.
 * - Default auto-lock timings: 30s phone disconnect grace & 10 min PC idle (configurable in Security Sheet).
 */
object PcVaultController {

    private const val VAULT_PREFS = "jarvis_v65_phone_vault_share_b"
    private const val KEY_SHARE_B_ENC_B64 = "phone_share_b_aes_gcm_b64"
    private val SHARE_B_AAD = "jarvis_v65_phone_share_b".toByteArray(Charsets.UTF_8)

    private val lock = Any()
    private val _snapshot = MutableStateFlow(PcVaultUiSnapshot())
    val snapshot: StateFlow<PcVaultUiSnapshot> = _snapshot.asStateFlow()

    private fun openSharePrefs(context: Context): SharedPreferences {
        return context.applicationContext.getSharedPreferences(VAULT_PREFS, Context.MODE_PRIVATE)
    }

    private fun readDecryptedShareB(context: Context): String {
        val encB64 = openSharePrefs(context).getString(KEY_SHARE_B_ENC_B64, "").orEmpty().trim()
        if (encB64.isEmpty()) return ""
        return runCatching {
            val cipherBytes = Base64.decode(encB64, Base64.NO_WRAP)
            val plainBytes = IntruderSelfieCaptureEngine.decryptBytesAes256Gcm(
                context = context,
                ivPlusCiphertext = cipherBytes,
                aad = SHARE_B_AAD
            )
            String(plainBytes, Charsets.UTF_8).trim()
        }.getOrDefault("")
    }

    fun refreshLocalMetadata(context: Context) = synchronized(lock) {
        val hasShare = !openSharePrefs(context).getString(KEY_SHARE_B_ENC_B64, "").isNullOrBlank()
        _snapshot.value = _snapshot.value.copy(
            hasPhoneShareB = hasShare,
            initialized = hasShare || _snapshot.value.initialized,
            disconnectGraceSeconds = SentinelSecurityStore.getVaultDisconnectGraceSec(context),
            idleTimeoutMinutes = SentinelSecurityStore.getVaultIdleTimeoutMin(context)
        )
    }

    fun storePhoneShareB(context: Context, shareBB64: String) = synchronized(lock) {
        val encrypted = IntruderSelfieCaptureEngine.encryptBytesAes256Gcm(
            context = context,
            plaintext = shareBB64.trim().toByteArray(Charsets.UTF_8),
            aad = SHARE_B_AAD
        )
        val encoded = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        openSharePrefs(context).edit().putString(KEY_SHARE_B_ENC_B64, encoded).commit()
        _snapshot.value = _snapshot.value.copy(hasPhoneShareB = true, initialized = true)
    }

    fun hasPhoneShareB(context: Context): Boolean = synchronized(lock) {
        !openSharePrefs(context).getString(KEY_SHARE_B_ENC_B64, "").isNullOrBlank()
    }

    fun acknowledgeOneTimeMnemonic() = synchronized(lock) {
        _snapshot.value = _snapshot.value.copy(pendingOneTimeMnemonic24 = null)
    }

    suspend fun initializePcVault(
        context: Context,
        realPin: String,
        decoyPin: String? = null
    ): Pair<Boolean, String> {
        val graceSec = SentinelSecurityStore.getVaultDisconnectGraceSec(context)
        val idleMin = SentinelSecurityStore.getVaultIdleTimeoutMin(context)
        val args = JSONObject()
            .put("pin", realPin.trim())
            .put("disconnect_grace_sec", graceSec)
            .put("idle_timeout_min", idleMin)
        if (!decoyPin.isNullOrBlank()) {
            args.put("decoy_pin", decoyPin.trim())
        }
        val resp = ZeroTouchPcTunnel.getInstance(context.applicationContext)
            .invokeCapabilityAction("vault_init", args)
            ?: return false to "PC not connected over local tunnel."
        val ok = resp.optBoolean("ok", false)
        val data = resp.optJSONObject("data") ?: resp
        if (!ok) {
            val msg = resp.optString("message", resp.optString("error", "Vault init failed"))
            _snapshot.value = _snapshot.value.copy(lastStatusMessage = msg)
            return false to msg
        }
        val shareB = data.optString("share_b_b64", "").trim()
        val mnemonic = data.optString("recovery_mnemonic_24", "").trim()
        if (shareB.isNotEmpty()) {
            storePhoneShareB(context, shareB)
        }
        _snapshot.value = _snapshot.value.copy(
            initialized = true,
            unlocked = false,
            activeMode = "LOCKED",
            hasPhoneShareB = shareB.isNotEmpty(),
            pendingOneTimeMnemonic24 = mnemonic.ifBlank { null },
            disconnectGraceSeconds = graceSec,
            idleTimeoutMinutes = idleMin,
            lastStatusMessage = "PC Vault initialized — write down your 24-word recovery phrase once"
        )
        return true to "PC Vault initialized securely."
    }

    suspend fun unlockPcVaultWithPhone2Fa(
        context: Context,
        pin: String,
        biometricClassUsed: Int? = null,
        masterPinVerified: Boolean = false
    ): Pair<Boolean, String> {
        val strongVerified = biometricClassUsed == BiometricManager.Authenticators.BIOMETRIC_STRONG || masterPinVerified
        if (!strongVerified) {
            return false to "Strong biometric or Master Security PIN required to release Phone Share B."
        }
        val shareB = readDecryptedShareB(context)
        if (shareB.isEmpty()) {
            return false to "Phone Share B not enrolled on this device."
        }
        val args = JSONObject()
            .put("pin", pin.trim())
            .put("share_b_b64", shareB)
            .put("disconnect_grace_sec", SentinelSecurityStore.getVaultDisconnectGraceSec(context))
            .put("idle_timeout_min", SentinelSecurityStore.getVaultIdleTimeoutMin(context))

        val resp = ZeroTouchPcTunnel.getInstance(context.applicationContext)
            .invokeCapabilityAction("vault_unlock_split", args)
            ?: return false to "PC not connected over local tunnel."
        val ok = resp.optBoolean("ok", false)
        val data = resp.optJSONObject("data") ?: resp
        if (!ok) {
            val msg = resp.optString("message", "Unlock rejected")
            _snapshot.value = _snapshot.value.copy(lastStatusMessage = msg)
            return false to msg
        }
        _snapshot.value = _snapshot.value.copy(
            initialized = true,
            unlocked = true,
            activeMode = data.optString("mode", "REAL"),
            fileCount = data.optInt("file_count", 0),
            lastStatusMessage = "PC Vault unlocked (auto-locks after ${SentinelSecurityStore.getVaultDisconnectGraceSec(context)}s disconnect or ${SentinelSecurityStore.getVaultIdleTimeoutMin(context)}m idle)"
        )
        return true to "PC Vault unlocked."
    }

    suspend fun panicLockPcVault(context: Context, reason: String = "ANDROID_1TAP_PANIC_LOCK"): Pair<Boolean, String> {
        val resp = ZeroTouchPcTunnel.getInstance(context.applicationContext)
            .invokeCapabilityAction("vault_lock", JSONObject().put("reason", reason))
        _snapshot.value = _snapshot.value.copy(
            unlocked = false,
            activeMode = "LOCKED",
            lastStatusMessage = "PC Vault locked & RAM keys zeroed"
        )
        return if (resp != null && resp.optBoolean("ok", false)) {
            true to "PC Vault locked immediately."
        } else {
            false to "Lock dispatched (verify PC connection)."
        }
    }

    suspend fun recoverPcVaultWithBip39(
        context: Context,
        mnemonic24: String,
        newPin: String
    ): Pair<Boolean, String> {
        val args = JSONObject()
            .put("mnemonic", mnemonic24.trim())
            .put("new_pin", newPin.trim())
        val resp = ZeroTouchPcTunnel.getInstance(context.applicationContext)
            .invokeCapabilityAction("vault_recover_bip39", args)
            ?: return false to "PC not connected over local tunnel."
        val ok = resp.optBoolean("ok", false)
        val data = resp.optJSONObject("data") ?: resp
        if (!ok) {
            return false to resp.optString("message", "BIP-39 recovery failed")
        }
        val newShareB = data.optString("new_share_b_b64", "").trim()
        if (newShareB.isNotEmpty()) {
            storePhoneShareB(context, newShareB)
        }
        _snapshot.value = _snapshot.value.copy(
            initialized = true,
            unlocked = true,
            activeMode = "REAL",
            hasPhoneShareB = newShareB.isNotEmpty(),
            fileCount = data.optInt("file_count", 0),
            lastStatusMessage = "PC Vault recovered offline via 24-word BIP-39 & re-paired to this phone"
        )
        return true to "PC Vault recovered and new Phone Share B enrolled."
    }

    fun clearForTesting(context: Context) = synchronized(lock) {
        openSharePrefs(context).edit().clear().commit()
        _snapshot.value = PcVaultUiSnapshot()
    }
}
