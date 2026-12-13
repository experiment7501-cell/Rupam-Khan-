package com.jarvis.assistant.automation

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityManager
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.autoreply.JarvisNotificationListenerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

enum class AccessibilityHealthState {
    DISABLED,
    MALFUNCTIONING_OR_UNBOUND,
    ACTIVE
}

data class AccessibilityCrashDiagnostic(
    val errorClass: String,
    val errorMessage: String,
    val timestampMs: Long,
    val methodName: String
) {
    fun toCompactLine(): String {
        val cleanClass = errorClass.substringAfterLast('.').ifBlank { "Error" }
        val cleanMethod = methodName.ifBlank { "service" }
        val cleanMsg = errorMessage.trim()
        return if (cleanMsg.isBlank()) {
            "$cleanClass in $cleanMethod"
        } else {
            "$cleanClass in $cleanMethod: $cleanMsg"
        }
    }
}

data class HealthDiagnosticsSnapshot(
    val apiLevel: Int,
    val androidRelease: String,
    val oemUi: String,
    val accessibilityState: AccessibilityHealthState,
    val accessibilityLastError: String,
    val lastWebSearchResultCode: String,
    val notificationListenerPermissionGranted: Boolean = false,
    val isNotificationListenerBound: Boolean = false
) {
    fun toRedactedReport(): String {
        val safeOem = AccessibilityServiceHealth.sanitizeDiagnosticText(oemUi.ifBlank { "Android" }, 48)
        val safeA11yErr = AccessibilityServiceHealth.sanitizeDiagnosticText(accessibilityLastError, 140)
            .ifBlank { "NONE" }
        val safeSearchCode = AccessibilityServiceHealth.sanitizeDiagnosticText(
            lastWebSearchResultCode.ifBlank { "NONE" },
            48
        ).uppercase(Locale.ROOT)
        val safeRelease = AccessibilityServiceHealth.sanitizeDiagnosticText(androidRelease.ifBlank { "?" }, 16)
        val nlsStatus = when {
            isNotificationListenerBound -> "BOUND"
            notificationListenerPermissionGranted -> "DETACHED_UNBOUND"
            else -> "DISABLED"
        }
        return buildString {
            appendLine("JARVIS Android Diagnostics")
            appendLine("API Level: $apiLevel (Android $safeRelease)")
            appendLine("OEM UI: $safeOem")
            appendLine("Accessibility: ${accessibilityState.name}")
            appendLine("Notification Listener: $nlsStatus")
            appendLine("Last A11y Error: $safeA11yErr")
            append("Last Web Search: $safeSearchCode")
        }
    }
}

/**
 * Thread-safe, crash-resilient Accessibility Service binder tracker, 3-state health evaluator,
 * sanitized crash diagnostic store, and one-tap redacted diagnostics formatter.
 */
object AccessibilityServiceHealth {

    private const val TAG = "JarvisA11yHealth"
    private const val PREFS_NAME = "jarvis_accessibility_diag"
    private const val KEY_ERROR_CLASS = "error_class"
    private const val KEY_ERROR_MESSAGE = "error_message"
    private const val KEY_TIMESTAMP_MS = "timestamp_ms"
    private const val KEY_METHOD_NAME = "method_name"

    private val API_KEY_REGEX = Regex("AIza[0-9A-Za-z_\\-]{16,}")
    private val BEARER_REGEX = Regex("(?i)Bearer\\s+[A-Za-z0-9._\\-+/=]+")
    private val KEY_PARAM_REGEX = Regex("(?i)(api[_-]?key|x-goog-api-key|key|token|authorization)\\s*[:=]\\s*[^\\s,&;\"']+")
    private val EMAIL_REGEX = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")
    private val LONG_DIGITS_REGEX = Regex("\\b\\d{10,16}\\b")

    private val _isServiceBound = MutableStateFlow(false)
    val isServiceBound: StateFlow<Boolean> = _isServiceBound.asStateFlow()

    @JvmStatic
    fun markBound(bound: Boolean) {
        _isServiceBound.value = bound
    }

    @JvmStatic
    fun isBound(): Boolean = _isServiceBound.value

    @JvmStatic
    fun recordCrashDiagnostic(context: Context?, methodName: String, throwable: Throwable?) {
        val safeMethod = sanitizeDiagnosticText(methodName, 48).ifBlank { "unknown" }
        val errorClass = throwable?.javaClass?.name ?: "java.lang.Throwable"
        val rawMsg = throwable?.message.orEmpty()
        val safeMsg = sanitizeDiagnosticText(rawMsg, 180)
        val nowMs = System.currentTimeMillis()

        runCatching {
            Log.e(TAG, "Caught throwable in $safeMethod ($errorClass): $safeMsg")
        }

        if (context == null) return
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ERROR_CLASS, errorClass)
                .putString(KEY_ERROR_MESSAGE, safeMsg)
                .putLong(KEY_TIMESTAMP_MS, nowMs)
                .putString(KEY_METHOD_NAME, safeMethod)
                .apply()
        }
    }

    @JvmStatic
    fun getLastDiagnostic(context: Context?): AccessibilityCrashDiagnostic? {
        if (context == null) return null
        return runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val errClass = prefs.getString(KEY_ERROR_CLASS, null)?.trim().orEmpty()
            if (errClass.isEmpty()) return@runCatching null
            AccessibilityCrashDiagnostic(
                errorClass = errClass,
                errorMessage = sanitizeDiagnosticText(prefs.getString(KEY_ERROR_MESSAGE, "").orEmpty(), 180),
                timestampMs = prefs.getLong(KEY_TIMESTAMP_MS, 0L),
                methodName = sanitizeDiagnosticText(prefs.getString(KEY_METHOD_NAME, "").orEmpty(), 48)
            )
        }.getOrNull()
    }

    @JvmStatic
    fun clearDiagnostic(context: Context?) {
        if (context == null) return
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
        }
    }

    /**
     * Pure deterministic 3-state health evaluator:
     * - ACTIVE: In-process binder is live (`onServiceConnected` called and not unbound/destroyed).
     * - MALFUNCTIONING_OR_UNBOUND: OS settings or AccessibilityManager list it as enabled,
     *   but the binder is NOT connected (classic Android `mCrashedServices` / malfunctioning lock).
     * - DISABLED: Not toggled ON in Android Accessibility Settings.
     */
    @JvmStatic
    fun evaluateThreeState(
        isBound: Boolean,
        enabledInSecureSettings: Boolean,
        activeInAccessibilityManager: Boolean
    ): AccessibilityHealthState {
        return when {
            isBound -> AccessibilityHealthState.ACTIVE
            enabledInSecureSettings || activeInAccessibilityManager ->
                AccessibilityHealthState.MALFUNCTIONING_OR_UNBOUND
            else -> AccessibilityHealthState.DISABLED
        }
    }

    @JvmStatic
    fun inspectHealthState(context: Context?): AccessibilityHealthState {
        val boundNow = _isServiceBound.value && JarvisAccessibilityService.getInstance() != null
        if (boundNow) return AccessibilityHealthState.ACTIVE
        if (context == null) return AccessibilityHealthState.DISABLED

        val enabledInSecure = isListedInSecureSettings(context)
        val activeInManager = isListedInAccessibilityManager(context)
        return evaluateThreeState(
            isBound = false,
            enabledInSecureSettings = enabledInSecure,
            activeInAccessibilityManager = activeInManager
        )
    }

    @JvmStatic
    fun isListedInAccessibilityManager(context: Context): Boolean {
        return runCatching {
            val am = context.applicationContext.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
                ?: return@runCatching false
            val enabledList = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                ?: return@runCatching false
            val pkg = context.packageName
            enabledList.any { info ->
                val id = info?.id.orEmpty()
                id.contains(pkg, ignoreCase = true) && id.contains("JarvisAccessibilityService", ignoreCase = true)
            }
        }.getOrDefault(false)
    }

    @JvmStatic
    fun isListedInSecureSettings(context: Context): Boolean {
        return runCatching {
            val resolver = context.applicationContext.contentResolver
            val accessibilityEnabled = Settings.Secure.getInt(
                resolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                0
            )
            if (accessibilityEnabled != 1) return@runCatching false
            val services = Settings.Secure.getString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            if (services.isBlank()) return@runCatching false
            val pkg = context.packageName
            val full = "$pkg/${JarvisAccessibilityService::class.java.name}"
            val shortName = "$pkg/.JarvisAccessibilityService"
            services.split(':').any { entry ->
                entry.equals(full, ignoreCase = true) ||
                    entry.equals(shortName, ignoreCase = true) ||
                    (entry.contains(pkg, ignoreCase = true) && entry.contains("JarvisAccessibilityService", ignoreCase = true))
            }
        }.getOrDefault(false)
    }

    @JvmStatic
    fun sanitizeDiagnosticText(raw: String?, maxLen: Int = 180): String {
        if (raw.isNullOrBlank()) return ""
        var clean = raw
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
        clean = API_KEY_REGEX.replace(clean, "[REDACTED_KEY]")
        clean = BEARER_REGEX.replace(clean, "Bearer [REDACTED]")
        clean = KEY_PARAM_REGEX.replace(clean) { match ->
            val keyName = match.groupValues.getOrNull(1).orEmpty().ifBlank { "secret" }
            "$keyName=[REDACTED]"
        }
        clean = EMAIL_REGEX.replace(clean, "[REDACTED_EMAIL]")
        clean = LONG_DIGITS_REGEX.replace(clean, "[REDACTED_NUM]")
        return if (clean.length <= maxLen) clean else clean.take(maxLen - 1) + "…"
    }

    @JvmStatic
    fun buildDiagnosticsSnapshot(
        context: Context,
        oemUi: String,
        lastWebSearchResultCode: String,
        healthStateOverride: AccessibilityHealthState? = null,
        lastErrorOverride: String? = null,
        notificationListenerGrantedOverride: Boolean? = null,
        notificationListenerBoundOverride: Boolean? = null
    ): HealthDiagnosticsSnapshot {
        val state = healthStateOverride ?: inspectHealthState(context)
        val diagLine = lastErrorOverride ?: getLastDiagnostic(context)?.toCompactLine().orEmpty()
        val nlsGranted = notificationListenerGrantedOverride
            ?: JarvisNotificationListenerService.isPermissionGranted(context)
        val nlsBound = notificationListenerBoundOverride
            ?: JarvisNotificationListenerService.isNotificationListenerBound()
        return HealthDiagnosticsSnapshot(
            apiLevel = Build.VERSION.SDK_INT,
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            oemUi = oemUi,
            accessibilityState = state,
            accessibilityLastError = diagLine,
            lastWebSearchResultCode = lastWebSearchResultCode,
            notificationListenerPermissionGranted = nlsGranted,
            isNotificationListenerBound = nlsBound
        )
    }

    /**
     * Detects Android 13+ sideloaded install sources where Android disables Accessibility
     * behind "Restricted settings" until the user taps the App Info overflow menu.
     */
    @JvmStatic
    fun isLikelySideloadedRestricted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return runCatching {
            val pm = context.applicationContext.packageManager
            val installer = pm.getInstallSourceInfo(context.packageName).installingPackageName.orEmpty()
            installer.isBlank() ||
                installer.contains("packageinstaller", ignoreCase = true) ||
                installer.contains("adb", ignoreCase = true) ||
                installer.contains("shell", ignoreCase = true)
        }.getOrDefault(true)
    }
}
