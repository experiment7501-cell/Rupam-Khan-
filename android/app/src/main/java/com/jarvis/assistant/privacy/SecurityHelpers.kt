package com.jarvis.assistant.privacy

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Pure-Kotlin secret redaction helper for Logcat, diagnostics, and error summaries.
 *
 * Zero Android dependencies so JVM unit tests execute deterministically without mocks.
 * Single source of truth used by `AccessibilityServiceHealth` and runtime `Log.*` call sites.
 */
object SecretLogRedactor {

    private val GOOGLE_API_KEY_REGEX = Regex("AIza[0-9A-Za-z_\\-]{16,}")
    private val BEARER_TOKEN_REGEX = Regex("(?i)\\bBearer\\s+[A-Za-z0-9._\\-+/=]+")
    private val SENSITIVE_KV_REGEX = Regex(
        "(?i)([?&;\\s,\\{\"]|^)(x-goog-api-key|x-gemini-api-key|authorization|api[_-]?key|pairing[_-]?token|pairingToken|auth[_-]?token|access[_-]?token|refresh[_-]?token|client[_-]?secret|password|secret|token|key)(\\s*[:=]\\s*\"?)(?!Bearer\\s+\\[REDACTED\\])([^\\s,&;\"'\\}]+)"
    )

    @JvmStatic
    fun redact(raw: String?, maxLen: Int = 512): String {
        if (raw.isNullOrBlank()) return ""
        var clean = raw
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
        clean = GOOGLE_API_KEY_REGEX.replace(clean, "[REDACTED_KEY]")
        clean = BEARER_TOKEN_REGEX.replace(clean, "Bearer [REDACTED]")
        clean = SENSITIVE_KV_REGEX.replace(clean) { match ->
            val prefix = match.groupValues.getOrNull(1).orEmpty()
            val keyName = match.groupValues.getOrNull(2).orEmpty().ifBlank { "secret" }
            val sepAndQuote = match.groupValues.getOrNull(3).orEmpty()
            val normalizedSep = if (sepAndQuote.contains(':')) ": " else "="
            val trailingQuote = if (sepAndQuote.endsWith("\"")) "\"" else ""
            "$prefix$keyName$normalizedSep$trailingQuote[REDACTED]"
        }
        return if (maxLen > 0 && clean.length > maxLen) {
            clean.take(maxLen - 1) + "…"
        } else {
            clean
        }
    }
}

/**
 * Outcome of Keystore / encrypted-preferences initialization with bounded single-retry recovery.
 */
data class KeystoreInitResult<T>(
    val value: T,
    val recoveredFromCorruption: Boolean,
    val usedFallback: Boolean
)

/**
 * Thread-safe Android Keystore & encrypted-preferences corruption recovery coordinator.
 *
 * - Serializes initialization under an internal lock to prevent multi-thread Keystore creation races.
 * - Catches ONLY `GeneralSecurityException`, `ProviderException`, and `IOException`
 *   (covering `AEADBadTagException`, `KeyStoreException`, and Tink's protobuf `IOException`
 *   subclass without importing Tink internals).
 * - Performs at most ONE clean recovery attempt (delete corrupted prefs + delete broken alias),
 *   then invokes the caller's truthful fallback if Keystore remains unavailable.
 */
object KeystoreCorruptionRecovery {

    const val ANDROID_KEYSTORE_PROVIDER: String = "AndroidKeyStore"
    private val initLock = Any()

    fun <T> initializeWithRecovery(
        initializer: () -> T,
        deleteCorruptedPrefs: () -> Unit,
        deleteKeystoreAlias: () -> Unit,
        fallback: (Throwable) -> T
    ): KeystoreInitResult<T> = synchronized(initLock) {
        try {
            return@synchronized KeystoreInitResult(
                value = initializer(),
                recoveredFromCorruption = false,
                usedFallback = false
            )
        } catch (firstErr: Throwable) {
            if (!isRecoverableKeystoreFailure(firstErr)) throw firstErr
            runCatching { deleteCorruptedPrefs() }
            runCatching { deleteKeystoreAlias() }
            return@synchronized try {
                KeystoreInitResult(
                    value = initializer(),
                    recoveredFromCorruption = true,
                    usedFallback = false
                )
            } catch (secondErr: Throwable) {
                if (!isRecoverableKeystoreFailure(secondErr)) throw secondErr
                KeystoreInitResult(
                    value = fallback(secondErr),
                    recoveredFromCorruption = false,
                    usedFallback = true
                )
            }
        }
    }

    fun isRecoverableKeystoreFailure(err: Throwable): Boolean =
        err is GeneralSecurityException || err is ProviderException || err is IOException

    fun deletePrefsSafely(context: Context, prefsName: String) {
        if (prefsName.isBlank()) return
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                context.applicationContext.deleteSharedPreferences(prefsName)
            } else {
                context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .apply()
            }
        }
    }

    fun deleteAndroidKeyStoreAliasSafely(alias: String) {
        if (alias.isBlank()) return
        runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER)
            ks.load(null)
            if (ks.containsAlias(alias)) {
                ks.deleteEntry(alias)
            }
        }
    }

    fun getOrCreateAes256GcmKey(
        alias: String,
        randomizedEncryptionRequired: Boolean = true
    ): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER)
        ks.load(null)
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE_PROVIDER)
        gen.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(randomizedEncryptionRequired)
                .build()
        )
        return gen.generateKey()
    }
}
