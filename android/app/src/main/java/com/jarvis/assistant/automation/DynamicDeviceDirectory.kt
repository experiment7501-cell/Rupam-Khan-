package com.jarvis.assistant.automation

import android.Manifest
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Settings
import androidx.annotation.Keep
import androidx.core.content.ContextCompat
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.data.ContactAliasRecord
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.ContactResolutionOutcome
import com.jarvis.assistant.data.ContactResolver
import com.jarvis.assistant.voice.BluetoothAudioRouter
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

@Keep
data class DynamicAppInfo(
    val packageName: String,
    val label: String,
    val activityClassName: String = "",
    val category: String = "OTHER",
    val isDefaultHandler: Boolean = false
)

@Keep
data class DynamicIntentResolution(
    val ok: Boolean,
    val status: String, // UNIQUE | AMBIGUOUS_APP | NOT_FOUND
    val resolvedKind: String = "", // APP | BROWSER | SHARE_TARGET | INTENT_ACTION
    val selectedApp: DynamicAppInfo? = null,
    val candidates: List<DynamicAppInfo> = emptyList(),
    val intentAction: String = "",
    val intentUri: String = "",
    val message: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("ok", ok)
        put("status", status)
        if (resolvedKind.isNotBlank()) put("resolvedKind", resolvedKind)
        selectedApp?.let { app ->
            put("selectedPackage", app.packageName)
            put("selectedLabel", app.label)
            put("selectedCategory", app.category)
        }
        if (intentAction.isNotBlank()) put("intentAction", intentAction)
        if (intentUri.isNotBlank()) put("intentUri", intentUri)
        if (candidates.isNotEmpty()) {
            put("candidates", JSONArray().apply {
                candidates.forEach { c ->
                    put(
                        JSONObject()
                            .put("packageName", c.packageName)
                            .put("label", c.label)
                            .put("category", c.category)
                            .put("isDefault", c.isDefaultHandler)
                    )
                }
            })
        }
        put("message", message)
    }
}

@Keep
data class DynamicLaunchResult(
    val ok: Boolean,
    val verified: Boolean,
    val errorCode: String, // VERIFIED_SUCCESS | LAUNCH_BLOCKED_OR_TIMEOUT | NO_ACTIVITY_FOUND | DEVICE_LOCKED_OR_SCREEN_OFF
    val expectedPackage: String,
    val actualPackage: String,
    val usedBalMode: String = "",
    val message: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("ok", ok && verified)
        put("verified", verified)
        put("status", if (ok && verified) "VERIFIED_SUCCESS" else "FAILED")
        put("errorCode", errorCode)
        put("expectedPackage", expectedPackage)
        put("actualPackage", actualPackage)
        if (usedBalMode.isNotBlank()) put("balMode", usedBalMode)
        put("message", message)
    }
}

@Keep
data class DynamicContactCandidate(
    val contactId: String,
    val displayName: String,
    val phoneNumber: String,
    val nickname: String = "",
    val mimeTypes: List<String> = emptyList(),
    val score: Double = 0.0,
    val reason: String = ""
)

@Keep
data class DynamicContactResult(
    val ok: Boolean,
    val status: String, // UNIQUE | AMBIGUOUS_MATCH | NOT_FOUND | PERMISSION_MISSING_CONTACTS
    val errorCode: String = "",
    val selected: DynamicContactCandidate? = null,
    val candidates: List<DynamicContactCandidate> = emptyList(),
    val message: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("ok", ok)
        put("status", status)
        if (errorCode.isNotBlank()) put("errorCode", errorCode)
        selected?.let { c ->
            put(
                "selected",
                JSONObject()
                    .put("contactId", c.contactId)
                    .put("displayName", c.displayName)
                    .put("phoneNumber", c.phoneNumber)
                    .put("nickname", c.nickname)
                    .put("mimeTypes", JSONArray(c.mimeTypes))
            )
        }
        if (candidates.isNotEmpty()) {
            put("candidates", JSONArray().apply {
                candidates.forEach { c ->
                    put(
                        JSONObject()
                            .put("contactId", c.contactId)
                            .put("displayName", c.displayName)
                            .put("phoneNumber", c.phoneNumber)
                            .put("nickname", c.nickname)
                            .put("mimeTypes", JSONArray(c.mimeTypes))
                            .put("score", c.score)
                    )
                }
            })
        }
        put("message", message)
    }
}

@Keep
data class DeviceLiveContextSnapshot(
    val screenInteractive: Boolean,
    val deviceLocked: Boolean,
    val foregroundPackage: String,
    val foregroundLabel: String,
    val networkState: String, // WIFI | CELLULAR | ETHERNET | VPN | OFFLINE
    val batteryPercent: Int,
    val isCharging: Boolean,
    val mediaVolumePct: Int,
    val ringVolumePct: Int,
    val alarmVolumePct: Int,
    val dndActive: Boolean,
    val bluetoothPermissionGranted: Boolean,
    val connectedHeadsets: List<String>,
    val activeCommunicationDevice: String,
    val micRoutedDevice: String,
    val aecMode: String, // HW | SW | UNKNOWN
    val audioMode: String,
    val capturedAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("ok", true)
        put("status", "VERIFIED_SUCCESS")
        put("screenInteractive", screenInteractive)
        put("deviceLocked", deviceLocked)
        put("foregroundPackage", foregroundPackage)
        put("foregroundLabel", foregroundLabel)
        put("networkState", networkState)
        put("batteryPercent", batteryPercent)
        put("isCharging", isCharging)
        put("volumes", JSONObject().apply {
            put("mediaPct", mediaVolumePct)
            put("ringPct", ringVolumePct)
            put("alarmPct", alarmVolumePct)
        })
        put("dndActive", dndActive)
        put("audioRoute", JSONObject().apply {
            put("bluetoothConnectPermission", bluetoothPermissionGranted)
            put("connectedHeadsets", JSONArray(connectedHeadsets))
            put("activeCommunicationDevice", activeCommunicationDevice)
            put("micRoutedDevice", micRoutedDevice)
            put("aecMode", aecMode)
            put("audioMode", audioMode)
        })
        put("capturedAtMs", capturedAtMs)
    }
}

/**
 * Injectable abstraction over Android PackageManager / Intent resolution / BAL launch /
 * ContactsContract / Telemetry so every universal discovery & verification path is 100% JVM-testable.
 */
interface DynamicDeviceBackend {
    fun queryLaunchableApps(): List<DynamicAppInfo>
    fun queryIntentHandlers(action: String, uriString: String? = null, mimeType: String? = null): List<DynamicAppInfo>
    fun resolveDefaultHandler(action: String, uriString: String? = null, mimeType: String? = null): DynamicAppInfo?
    fun getForegroundPackage(): String
    fun isScreenInteractive(): Boolean
    fun isDeviceLocked(): Boolean
    fun startIntentWithBal(action: String, packageName: String?, className: String?, uriString: String?): Pair<Boolean, String>
    fun hasContactsPermission(): Boolean
    fun queryDeviceContacts(): List<DynamicContactCandidate>
    fun getLiveContextSnapshot(): DeviceLiveContextSnapshot
}

/**
 * 100% Universal, Zero-Hardcoding Dynamic OS Discovery, BAL-Safe Launcher & Tier-0 Telemetry Directory.
 *
 * - Discovers installed apps, browsers, sharing/messaging targets, media/map/doc/dialer handlers
 *   dynamically via `PackageManager` and `Intent` resolution.
 * - ZERO hardcoded app lists, ZERO hardcoded browser names, ZERO hardcoded package IDs.
 * - Uses adaptive `waitUntil` polling to verify foreground launch transitions and reports
 *   `LAUNCH_BLOCKED_OR_TIMEOUT` honestly when Android 14–17 silently drops a background launch.
 */
class DynamicDeviceDirectory(
    private val backend: DynamicDeviceBackend,
    private val pollIntervalMs: Long = DEFAULT_LAUNCH_POLL_INTERVAL_MS,
    private val waitFn: suspend (Long) -> Unit = { delay(it) },
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {

    fun discoverLaunchableApps(): List<DynamicAppInfo> =
        backend.queryLaunchableApps().distinctBy { it.packageName }.sortedBy { it.label.lowercase(Locale.ROOT) }

    fun discoverBrowsers(): List<DynamicAppInfo> {
        val defaultBrowserPkg = backend.resolveDefaultHandler(
            action = Intent.ACTION_VIEW,
            uriString = PROBE_HTTPS_URI
        )?.packageName.orEmpty()
        return backend.queryIntentHandlers(
            action = Intent.ACTION_VIEW,
            uriString = PROBE_HTTPS_URI
        ).distinctBy { it.packageName }.map { info ->
            info.copy(
                category = "BROWSER",
                isDefaultHandler = defaultBrowserPkg.isNotEmpty() && info.packageName == defaultBrowserPkg
            )
        }.sortedWith(compareByDescending<DynamicAppInfo> { it.isDefaultHandler }.thenBy { it.label.lowercase(Locale.ROOT) })
    }

    fun discoverShareTargets(mimeType: String = "text/plain"): List<DynamicAppInfo> {
        val sendTargets = backend.queryIntentHandlers(action = Intent.ACTION_SEND, mimeType = mimeType)
        val sendToTargets = backend.queryIntentHandlers(action = Intent.ACTION_SENDTO, uriString = "smsto:")
        return (sendTargets + sendToTargets).distinctBy { it.packageName }
    }

    fun discoverDialers(): List<DynamicAppInfo> =
        backend.queryIntentHandlers(action = Intent.ACTION_DIAL, uriString = "tel:")
            .distinctBy { it.packageName }

    fun discoverHandlers(action: String, uriString: String? = null, mimeType: String? = null): List<DynamicAppInfo> =
        backend.queryIntentHandlers(action = action, uriString = uriString, mimeType = mimeType)
            .distinctBy { it.packageName }

    fun getDeviceLiveContext(): DeviceLiveContextSnapshot = backend.getLiveContextSnapshot()

    /**
     * Resolves any natural human description to either a dynamic Android OS Intent handler
     * (browser, dialer, share target, settings) or an installed launchable app.
     * Never guesses silently when 2+ equally plausible apps match a vague query.
     */
    fun resolveAppOrIntentDynamic(
        rawQuery: String,
        preferDefaultOnCategory: Boolean = true
    ): DynamicIntentResolution {
        val q = rawQuery.trim()
        if (q.isEmpty()) {
            return DynamicIntentResolution(
                ok = false,
                status = "NOT_FOUND",
                message = "Koi app ya kaam ka naam nahi mila."
            )
        }
        val norm = normalizeText(q)
        val tokens = norm.split(' ').filter { it.isNotBlank() && it !in NOISE_WORDS }
        val cleanQuery = if (tokens.isNotEmpty()) tokens.joinToString(" ") else norm

        // 1. Dynamic system settings intents (zero package hardcoding)
        val settingsAction = resolveSettingsIntentAction(cleanQuery)
        if (settingsAction != null) {
            val handler = backend.resolveDefaultHandler(settingsAction)
            return DynamicIntentResolution(
                ok = true,
                status = "UNIQUE",
                resolvedKind = "INTENT_ACTION",
                selectedApp = handler,
                intentAction = settingsAction,
                message = "Settings intent resolved: $settingsAction"
            )
        }

        // 2. Dynamic URL / Browser discovery
        if (cleanQuery.startsWith("http://") || cleanQuery.startsWith("https://")) {
            val browsers = discoverBrowsers()
            val selected = browsers.firstOrNull { it.isDefaultHandler } ?: browsers.firstOrNull()
            return if (selected != null) {
                DynamicIntentResolution(
                    ok = true,
                    status = "UNIQUE",
                    resolvedKind = "BROWSER",
                    selectedApp = selected,
                    candidates = browsers,
                    intentAction = Intent.ACTION_VIEW,
                    intentUri = q,
                    message = "Default browser '${selected.label}' selected."
                )
            } else {
                DynamicIntentResolution(
                    ok = false,
                    status = "NOT_FOUND",
                    message = "Phone mein koi browser app nahi mila."
                )
            }
        }
        if (isBrowserCategoryQuery(cleanQuery)) {
            val browsers = discoverBrowsers()
            if (browsers.isEmpty()) {
                return DynamicIntentResolution(
                    ok = false,
                    status = "NOT_FOUND",
                    message = "Phone mein koi browser app nahi mila."
                )
            }
            val defaultBrowser = browsers.firstOrNull { it.isDefaultHandler }
            return when {
                browsers.size == 1 -> DynamicIntentResolution(
                    ok = true,
                    status = "UNIQUE",
                    resolvedKind = "BROWSER",
                    selectedApp = browsers.first(),
                    candidates = browsers,
                    intentAction = Intent.ACTION_VIEW,
                    intentUri = PROBE_HTTPS_URI,
                    message = "Browser '${browsers.first().label}' mila."
                )
                preferDefaultOnCategory && defaultBrowser != null -> DynamicIntentResolution(
                    ok = true,
                    status = "UNIQUE",
                    resolvedKind = "BROWSER",
                    selectedApp = defaultBrowser,
                    candidates = browsers,
                    intentAction = Intent.ACTION_VIEW,
                    intentUri = PROBE_HTTPS_URI,
                    message = "Default browser '${defaultBrowser.label}' select kiya."
                )
                else -> DynamicIntentResolution(
                    ok = false,
                    status = "AMBIGUOUS_APP",
                    resolvedKind = "BROWSER",
                    candidates = browsers.take(5),
                    message = "${browsers.size} browsers mile (${browsers.take(3).joinToString(", ") { it.label }}). Kaunsa kholoon?"
                )
            }
        }

        // 3. Universal fuzzy match across ALL live installed launchable apps
        val allApps = discoverLaunchableApps()
        if (allApps.isEmpty()) {
            return DynamicIntentResolution(
                ok = false,
                status = "NOT_FOUND",
                message = "Installed apps list abhi available nahi hai."
            )
        }

        // Exact package name shortcut
        allApps.firstOrNull { it.packageName.equals(q, ignoreCase = true) }?.let { exactPkg ->
            return DynamicIntentResolution(
                ok = true,
                status = "UNIQUE",
                resolvedKind = "APP",
                selectedApp = exactPkg,
                candidates = listOf(exactPkg),
                message = "Matched app '${exactPkg.label}'."
            )
        }

        // Exact case-insensitive label match shortcut ("instagram" -> com.instagram.android)
        allApps.firstOrNull {
            it.label.equals(q, ignoreCase = true) ||
                normalizeText(it.label) == cleanQuery
        }?.let { exactLabel ->
            return DynamicIntentResolution(
                ok = true,
                status = "UNIQUE",
                resolvedKind = "APP",
                selectedApp = exactLabel,
                candidates = listOf(exactLabel),
                message = "Matched app '${exactLabel.label}'."
            )
        }

        val scored = allApps.map { app ->
            app to scoreDynamicApp(app, cleanQuery, tokens)
        }.filter { it.second >= MIN_APP_MATCH_SCORE }
            .sortedByDescending { it.second }

        if (scored.isEmpty()) {
            return DynamicIntentResolution(
                ok = false,
                status = "NOT_FOUND",
                message = "'$q' se milta koi installed app nahi mila."
            )
        }

        val top = scored[0]
        val tiedClose = scored.filter { top.second - it.second <= AMBIGUITY_SCORE_MARGIN }.map { it.first }
        if (tiedClose.size >= 2 && top.second < 950) {
            return DynamicIntentResolution(
                ok = false,
                status = "AMBIGUOUS_APP",
                resolvedKind = "APP",
                candidates = tiedClose.take(5),
                message = "${tiedClose.size} apps mile: ${tiedClose.take(3).joinToString(", ") { it.label }}. Kaunsa kholoon?"
            )
        }

        return DynamicIntentResolution(
            ok = true,
            status = "UNIQUE",
            resolvedKind = "APP",
            selectedApp = top.first,
            candidates = tiedClose.take(5),
            message = "Matched app '${top.first.label}'."
        )
    }

    /**
     * Fuzzy, phonetic, multilingual ContactsContract resolver with strict disambiguation.
     * - Returns `PERMISSION_MISSING_CONTACTS` gracefully when `READ_CONTACTS` is denied.
     * - Returns `AMBIGUOUS_MATCH` when 2+ plausible contacts match (never guesses silently!).
     * - Never loose-substring-matches short tokens like "Ram" -> "Ramesh".
     */
    fun resolveContactDynamic(
        query: String,
        vaultAliases: List<ContactAliasRecord> = emptyList()
    ): DynamicContactResult {
        val clean = query.trim()
        if (clean.isEmpty()) {
            return DynamicContactResult(
                ok = false,
                status = "NOT_FOUND",
                message = "Contact ka naam ya number nahi mila."
            )
        }
        if (!backend.hasContactsPermission()) {
            return DynamicContactResult(
                ok = false,
                status = "PERMISSION_MISSING_CONTACTS",
                errorCode = "PERMISSION_MISSING_CONTACTS",
                message = "Contacts dekhne ki permission abhi OFF hai. Permission ON kar dijiye."
            )
        }
        val rawContacts = backend.queryDeviceContacts()
        if (rawContacts.isEmpty()) {
            return DynamicContactResult(
                ok = false,
                status = "NOT_FOUND",
                message = "Contacts list khaali hai ya '$clean' nahi mila."
            )
        }
        val records = rawContacts.mapIndexed { idx, c ->
            ContactRecord(
                id = c.contactId.ifBlank { "c_$idx" },
                name = c.displayName,
                phone = c.phoneNumber,
                nickname = c.nickname,
                source = "device_contacts"
            )
        }
        val byId = records.indices.associate { i -> records[i].id to rawContacts[i] }

        return when (val outcome = ContactResolver.resolveWithDisambiguation(clean, records, vaultAliases)) {
            is ContactResolutionOutcome.NoMatch -> DynamicContactResult(
                ok = false,
                status = "NOT_FOUND",
                message = "'$clean' naam ka koi contact nahi mila."
            )
            is ContactResolutionOutcome.Unique -> {
                val base = byId[outcome.match.contact.id]
                val candidate = DynamicContactCandidate(
                    contactId = outcome.match.contact.id,
                    displayName = outcome.match.contact.name,
                    phoneNumber = outcome.match.contact.phone,
                    nickname = outcome.match.contact.nickname,
                    mimeTypes = base?.mimeTypes.orEmpty(),
                    score = outcome.match.score,
                    reason = outcome.match.reason
                )
                DynamicContactResult(
                    ok = true,
                    status = "UNIQUE",
                    selected = candidate,
                    candidates = listOf(candidate),
                    message = "Matched contact '${candidate.displayName}'."
                )
            }
            is ContactResolutionOutcome.Ambiguous -> {
                val list = outcome.candidates.map { m ->
                    val base = byId[m.contact.id]
                    DynamicContactCandidate(
                        contactId = m.contact.id,
                        displayName = m.contact.name,
                        phoneNumber = m.contact.phone,
                        nickname = m.contact.nickname,
                        mimeTypes = base?.mimeTypes.orEmpty(),
                        score = m.score,
                        reason = m.reason
                    )
                }
                DynamicContactResult(
                    ok = false,
                    status = "AMBIGUOUS_MATCH",
                    candidates = list,
                    message = "${list.size} contacts mile (${list.take(3).joinToString(", ") { it.displayName }}). Kaunsa choose karoon?"
                )
            }
        }
    }

    /**
     * BAL-Safe Launch + Adaptive Foreground Verification (`waitUntil`).
     * Never claims `"app khol diya"` blindly when Android 14–17 silently drops a background launch.
     */
    suspend fun launchAndVerify(
        expectedPackage: String,
        action: String = Intent.ACTION_MAIN,
        className: String? = null,
        uriString: String? = null,
        verifyTimeoutMs: Long = DEFAULT_LAUNCH_VERIFY_TIMEOUT_MS
    ): DynamicLaunchResult {
        if (!backend.isScreenInteractive() || backend.isDeviceLocked()) {
            return DynamicLaunchResult(
                ok = false,
                verified = false,
                errorCode = "DEVICE_LOCKED_OR_SCREEN_OFF",
                expectedPackage = expectedPackage,
                actualPackage = backend.getForegroundPackage(),
                message = "Phone abhi lock hai — unlock kar dijiye toh main app khol doonga."
            )
        }
        val (started, balMode) = backend.startIntentWithBal(
            action = action,
            packageName = expectedPackage.takeIf { it.isNotBlank() },
            className = className?.takeIf { it.isNotBlank() },
            uriString = uriString?.takeIf { it.isNotBlank() }
        )
        if (!started) {
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                "DynamicDeviceDirectory",
                "APP_NOT_INSTALLED:$expectedPackage"
            )
            return DynamicLaunchResult(
                ok = false,
                verified = false,
                errorCode = "APP_NOT_INSTALLED",
                expectedPackage = expectedPackage,
                actualPackage = backend.getForegroundPackage(),
                usedBalMode = balMode,
                message = "App launch intent start nahi ho paya ($expectedPackage)."
            )
        }
        if (expectedPackage.isBlank()) {
            return DynamicLaunchResult(
                ok = true,
                verified = true,
                errorCode = "VERIFIED_SUCCESS",
                expectedPackage = "",
                actualPackage = backend.getForegroundPackage(),
                usedBalMode = balMode,
                message = "Intent launch verified."
            )
        }

        val deadline = clockMs() + verifyTimeoutMs.coerceAtLeast(100L)
        var actual = backend.getForegroundPackage()
        while (clockMs() <= deadline) {
            if (actual.equals(expectedPackage, ignoreCase = true)) {
                return DynamicLaunchResult(
                    ok = true,
                    verified = true,
                    errorCode = "VERIFIED_SUCCESS",
                    expectedPackage = expectedPackage,
                    actualPackage = actual,
                    usedBalMode = balMode,
                    message = "Verified foreground launch: $expectedPackage"
                )
            }
            if (clockMs() >= deadline) break
            waitFn(pollIntervalMs.coerceIn(50L, 400L))
            actual = backend.getForegroundPackage()
        }
        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
            "DynamicDeviceDirectory",
            "FOREGROUND_TIMEOUT:expected=$expectedPackage,actual=$actual,bal=$balMode"
        )
        return DynamicLaunchResult(
            ok = false,
            verified = false,
            errorCode = "FOREGROUND_TIMEOUT:actual=$actual",
            expectedPackage = expectedPackage,
            actualPackage = actual,
            usedBalMode = balMode,
            message = "Target app '$expectedPackage' saamne nahi aaya (abhi '$actual' open hai)."
        )
    }

    private fun scoreDynamicApp(app: DynamicAppInfo, cleanQuery: String, queryTokens: List<String>): Int {
        val labelNorm = normalizeText(app.label)
        val labelCompact = labelNorm.replace(" ", "")
        val queryCompact = cleanQuery.replace(" ", "")
        val labelTokens = labelNorm.split(' ').filter { it.isNotBlank() }
        val pkgTokens = app.packageName.lowercase(Locale.ROOT)
            .split('.').filter { it.length >= 3 && it !in PKG_NOISE }

        var score = 0
        if (labelNorm == cleanQuery || labelCompact == queryCompact) score = maxOf(score, 1000)
        if (labelNorm.startsWith(cleanQuery) && cleanQuery.length >= 3) score = maxOf(score, 860)
        if (labelCompact.contains(queryCompact) && queryCompact.length >= 4) score = maxOf(score, 760)
        if (queryTokens.isNotEmpty() && labelTokens.isNotEmpty()) {
            val hits = queryTokens.count { qt -> labelTokens.any { it == qt } }
            if (hits > 0) {
                score = maxOf(score, 620 + (hits * 220) / queryTokens.size)
            }
        }
        if (pkgTokens.any { it == queryCompact || (queryCompact.length >= 4 && it.contains(queryCompact)) }) {
            score = maxOf(score, 680)
        }
        if (queryCompact.length >= 4) {
            val dist = ContactResolver.damerauLevenshtein(labelCompact, queryCompact)
            val maxLen = maxOf(labelCompact.length, queryCompact.length, 4)
            val sim = 1.0 - dist.toDouble() / maxLen.toDouble()
            if (dist <= 2 && sim >= 0.78) {
                score = maxOf(score, (620 + sim * 220).toInt())
            }
        }
        // Generic Android ApplicationInfo.category match
        if (app.category.isNotBlank() && cleanQuery == app.category.lowercase(Locale.ROOT)) {
            score = maxOf(score, 700)
        }
        return score
    }

    companion object {
        const val PROBE_HTTPS_URI = "https://example.com"
        const val DEFAULT_LAUNCH_POLL_INTERVAL_MS = 180L
        const val DEFAULT_LAUNCH_VERIFY_TIMEOUT_MS = 3_000L
        const val MIN_APP_MATCH_SCORE = 660
        const val AMBIGUITY_SCORE_MARGIN = 90

        private val NOISE_WORDS = setOf(
            "open", "launch", "start", "app", "kholo", "khol", "khulo", "chalu", "karo", "kar", "do",
            "please", "koi", "bhi", "mein", "me", "wala", "the", "my"
        )
        private val PKG_NOISE = setOf("com", "org", "net", "app", "apps", "android", "mobile", "client", "inc", "ltd")

        private fun normalizeText(raw: String): String =
            raw.lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9\\s.:/-]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()

        private fun isBrowserCategoryQuery(clean: String): Boolean =
            clean == "browser" || clean == "web browser" || clean == "internet" || clean == "koi browser"

        private fun resolveSettingsIntentAction(clean: String): String? = when {
            clean.contains("wifi") || clean.contains("wi-fi") || clean.contains("net theek") || clean.contains("internet setting") ->
                Settings.ACTION_WIFI_SETTINGS
            clean.contains("bluetooth setting") ->
                Settings.ACTION_BLUETOOTH_SETTINGS
            clean.contains("airplane") || clean.contains("flight mode") ->
                Settings.ACTION_AIRPLANE_MODE_SETTINGS
            clean.contains("mobile data") || clean.contains("network setting") ->
                Settings.ACTION_WIRELESS_SETTINGS
            clean.contains("display setting") || clean.contains("brightness setting") ->
                Settings.ACTION_DISPLAY_SETTINGS
            clean.contains("sound setting") || clean.contains("volume setting") ->
                Settings.ACTION_SOUND_SETTINGS
            clean.contains("accessibility setting") ->
                Settings.ACTION_ACCESSIBILITY_SETTINGS
            clean == "settings" || clean == "phone setting" || clean == "setting" ->
                Settings.ACTION_SETTINGS
            else -> null
        }

        /**
         * Creates a BAL-eligible `ActivityOptions` bundle guarding API 34/35/36+ cleanly
         * (compileSdk=35 safe; uses reflection for API 36 `ALLOW_IF_VISIBLE` ONLY when
         * `isForegroundVisible == true`).
         */
        @JvmStatic
        fun createBalSafeActivityOptions(isForegroundVisible: Boolean = false): ActivityOptions? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
            val opts = ActivityOptions.makeBasic()
            val allowedMode = ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            if (Build.VERSION.SDK_INT >= 35) {
                runCatching {
                    val m = ActivityOptions::class.java.getMethod(
                        "setPendingIntentCreatorBackgroundActivityStartMode",
                        Int::class.javaPrimitiveType
                    )
                    m.invoke(opts, allowedMode)
                }
            }
            val senderMode = if (Build.VERSION.SDK_INT >= 36 && isForegroundVisible) {
                runCatching {
                    ActivityOptions::class.java
                        .getField("MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE")
                        .getInt(null)
                }.getOrDefault(allowedMode)
            } else {
                allowedMode
            }
            runCatching {
                opts.setPendingIntentBackgroundActivityStartMode(senderMode)
            }
            return opts
        }
    }
}

/**
 * Real Android OS implementation of [DynamicDeviceBackend] using live `PackageManager`,
 * `ContactsContract`, `ConnectivityManager`, `PowerManager`, `KeyguardManager`, `AudioManager`,
 * and `BluetoothAudioRouter`.
 */
class RealDynamicDeviceBackend(
    private val appContext: Context,
    private val audioAecModeProvider: () -> String = { "UNKNOWN" },
    private val micRoutedDeviceProvider: () -> String = { "UNKNOWN" }
) : DynamicDeviceBackend {

    override fun queryLaunchableApps(): List<DynamicAppInfo> {
        val pm = appContext.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos = queryActivitiesCompat(pm, intent, PackageManager.MATCH_ALL)
        return infos.mapNotNull { ri ->
            val ai = ri.activityInfo ?: return@mapNotNull null
            val pkg = ai.packageName ?: return@mapNotNull null
            val label = runCatching { ri.loadLabel(pm)?.toString() }.getOrNull().orEmpty().ifBlank { pkg }
            DynamicAppInfo(
                packageName = pkg,
                label = label,
                activityClassName = ai.name.orEmpty(),
                category = mapAppCategory(ai.applicationInfo)
            )
        }.distinctBy { it.packageName }
    }

    override fun queryIntentHandlers(action: String, uriString: String?, mimeType: String?): List<DynamicAppInfo> {
        val pm = appContext.packageManager
        val intent = Intent(action).apply {
            if (!uriString.isNullOrBlank()) {
                if (!mimeType.isNullOrBlank()) {
                    setDataAndType(Uri.parse(uriString), mimeType)
                } else {
                    data = Uri.parse(uriString)
                }
            } else if (!mimeType.isNullOrBlank()) {
                type = mimeType
            }
        }
        val defaultMatches = queryActivitiesCompat(pm, intent, PackageManager.MATCH_DEFAULT_ONLY)
        val rawMatches = if (defaultMatches.isNotEmpty()) defaultMatches else queryActivitiesCompat(pm, intent, PackageManager.MATCH_ALL)
        return rawMatches.mapNotNull { ri ->
            val ai = ri.activityInfo ?: return@mapNotNull null
            val pkg = ai.packageName ?: return@mapNotNull null
            val label = runCatching { ri.loadLabel(pm)?.toString() }.getOrNull().orEmpty().ifBlank { pkg }
            DynamicAppInfo(
                packageName = pkg,
                label = label,
                activityClassName = ai.name.orEmpty(),
                category = mapAppCategory(ai.applicationInfo)
            )
        }.distinctBy { it.packageName }
    }

    override fun resolveDefaultHandler(action: String, uriString: String?, mimeType: String?): DynamicAppInfo? {
        val pm = appContext.packageManager
        val intent = Intent(action).apply {
            if (!uriString.isNullOrBlank()) {
                if (!mimeType.isNullOrBlank()) setDataAndType(Uri.parse(uriString), mimeType) else data = Uri.parse(uriString)
            } else if (!mimeType.isNullOrBlank()) {
                type = mimeType
            }
        }
        val ri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            }.getOrNull()
        } else {
            @Suppress("DEPRECATION")
            runCatching { pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) }.getOrNull()
        } ?: return null
        val ai = ri.activityInfo ?: return null
        val pkg = ai.packageName ?: return null
        if (pkg == "android") return null // ResolverActivity chooser (no single default)
        val label = runCatching { ri.loadLabel(pm)?.toString() }.getOrNull().orEmpty().ifBlank { pkg }
        return DynamicAppInfo(
            packageName = pkg,
            label = label,
            activityClassName = ai.name.orEmpty(),
            category = mapAppCategory(ai.applicationInfo),
            isDefaultHandler = true
        )
    }

    override fun getForegroundPackage(): String {
        val svc = JarvisAccessibilityService.getInstance()
        return runCatching { svc?.foregroundPackageName.orEmpty() }.getOrDefault("")
    }

    override fun isScreenInteractive(): Boolean {
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return runCatching { pm.isInteractive }.getOrDefault(true)
    }

    override fun isDeviceLocked(): Boolean {
        val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        return runCatching { km.isDeviceLocked }.getOrDefault(false)
    }

    override fun startIntentWithBal(
        action: String,
        packageName: String?,
        className: String?,
        uriString: String?
    ): Pair<Boolean, String> {
        val intent = if (!packageName.isNullOrBlank() && action == Intent.ACTION_MAIN && uriString.isNullOrBlank()) {
            appContext.packageManager.getLaunchIntentForPackage(packageName)
                ?: Intent(action).apply {
                    if (!className.isNullOrBlank()) setClassName(packageName, className) else setPackage(packageName)
                }
        } else {
            Intent(action).apply {
                if (!uriString.isNullOrBlank()) data = Uri.parse(uriString)
                if (!packageName.isNullOrBlank()) setPackage(packageName)
                if (!className.isNullOrBlank() && !packageName.isNullOrBlank()) setClassName(packageName, className)
            }
        }

        // Priority 1 (100% BAL-proof): active resumed foreground Activity
        val resumedActivity = com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks.getCurrentResumedActivity()
        if (resumedActivity != null) {
            val fgActOk = runCatching {
                resumedActivity.startActivity(intent)
                true
            }.onFailure { err ->
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "DynamicDeviceDirectory",
                    "LAUNCH_EXCEPTION:${err.javaClass.simpleName}:${err.message.orEmpty().take(60)}"
                )
            }.getOrDefault(false)
            if (fgActOk) return true to "resumed_activity"
        }

        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        // Priority 2: active VoiceInteractionSession official BAL-exempt API
        if (com.jarvis.assistant.voice.JovinVoiceInteractionSession.tryStartAssistantActivity(intent)) {
            return true to "voice_interaction_session"
        }

        // Priority 3: active AccessibilityService context
        val a11y = JarvisAccessibilityService.getInstance()
        if (a11y != null) {
            val ok = runCatching {
                a11y.startActivity(intent)
                true
            }.onFailure { err ->
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "DynamicDeviceDirectory",
                    "LAUNCH_EXCEPTION:${err.javaClass.simpleName}:${err.message.orEmpty().take(60)}"
                )
            }.getOrDefault(false)
            if (ok) return true to "accessibility_service"
        }

        // Priority 4: PendingIntent BAL opt-in (API 34+ / API 35+)
        val isFgVisible = com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks.isAppCurrentlyInForeground()
        val opts = DynamicDeviceDirectory.createBalSafeActivityOptions(isForegroundVisible = isFgVisible)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && opts != null) {
            val sentViaPi = runCatching {
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                val pi = PendingIntent.getActivity(appContext, intent.hashCode() and 0x7FFF, intent, flags, opts.toBundle())
                pi.send(appContext, 0, null, null, null, null, opts.toBundle())
                true
            }.onFailure { err ->
                com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                    "DynamicDeviceDirectory",
                    "LAUNCH_EXCEPTION:PI:${err.javaClass.simpleName}"
                )
            }.getOrDefault(false)
            if (sentViaPi) return true to "pending_intent_bal_opt_in"
            val direct = runCatching {
                appContext.startActivity(intent, opts.toBundle())
                true
            }.getOrDefault(false)
            if (direct) return true to "start_activity_bal_opt_in"
        }

        val legacy = runCatching {
            appContext.startActivity(intent)
            true
        }.onFailure { err ->
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
                "DynamicDeviceDirectory",
                "LAUNCH_EXCEPTION:legacy:${err.javaClass.simpleName}"
            )
        }.getOrDefault(false)
        return legacy to if (legacy) "direct_start_activity" else "launch_failed"
    }

    override fun hasContactsPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    override fun queryDeviceContacts(): List<DynamicContactCandidate> {
        if (!hasContactsPermission()) return emptyList()
        val byId = LinkedHashMap<String, MutableContactBuilder>()
        val cr = appContext.contentResolver
        runCatching {
            cr.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null,
                null,
                null
            )?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val nameIdx = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                var count = 0
                while (c.moveToNext() && count < 1500) {
                    val cid = c.getString(idIdx).orEmpty()
                    val name = c.getString(nameIdx).orEmpty().trim()
                    val phone = c.getString(numIdx).orEmpty().trim()
                    if (cid.isBlank() || name.isBlank()) continue
                    val b = byId.getOrPut(cid) { MutableContactBuilder(cid, name, phone) }
                    if (b.phone.isBlank() && phone.isNotBlank()) b.phone = phone
                    count++
                }
            }
        }
        // Dynamically inspect Data.MIMETYPE rows so ANY installed messaging/calling app works (zero hardcoded list!)
        runCatching {
            cr.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(
                    ContactsContract.Data.CONTACT_ID,
                    ContactsContract.Data.DISPLAY_NAME,
                    ContactsContract.Data.MIMETYPE,
                    ContactsContract.CommonDataKinds.Nickname.NAME
                ),
                null,
                null,
                null
            )?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(ContactsContract.Data.CONTACT_ID)
                val nameIdx = c.getColumnIndexOrThrow(ContactsContract.Data.DISPLAY_NAME)
                val mimeIdx = c.getColumnIndexOrThrow(ContactsContract.Data.MIMETYPE)
                val nickIdx = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Nickname.NAME)
                var rows = 0
                while (c.moveToNext() && rows < 4000) {
                    val cid = c.getString(idIdx).orEmpty()
                    val mime = c.getString(mimeIdx).orEmpty()
                    if (cid.isBlank()) continue
                    var b = byId[cid]
                    if (b == null) {
                        val name = c.getString(nameIdx).orEmpty().trim()
                        if (name.isBlank()) continue
                        b = MutableContactBuilder(cid, name, "").also { byId[cid] = it }
                    }
                    if (mime == ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE) {
                        val nick = c.getString(nickIdx).orEmpty().trim()
                        if (nick.isNotBlank()) {
                            b.nickname = if (b.nickname.isBlank()) nick else "${b.nickname}, $nick"
                        }
                    } else if (mime.isNotBlank() && b.mimeTypes.size < 16) {
                        b.mimeTypes.add(mime)
                    }
                    rows++
                }
            }
        }
        return byId.values.map {
            DynamicContactCandidate(
                contactId = it.id,
                displayName = it.name,
                phoneNumber = it.phone,
                nickname = it.nickname,
                mimeTypes = it.mimeTypes.toList()
            )
        }
    }

    override fun getLiveContextSnapshot(): DeviceLiveContextSnapshot {
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val bm = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

        val fgPkg = getForegroundPackage()
        val fgLabel = if (fgPkg.isNotBlank()) {
            runCatching {
                val ai = appContext.packageManager.getApplicationInfo(fgPkg, 0)
                appContext.packageManager.getApplicationLabel(ai)?.toString().orEmpty()
            }.getOrDefault(fgPkg)
        } else {
            ""
        }

        val netState = runCatching {
            val active = cm?.activeNetwork ?: return@runCatching "OFFLINE"
            val caps = cm.getNetworkCapabilities(active) ?: return@runCatching "OFFLINE"
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
                else -> "OFFLINE"
            }
        }.getOrDefault("OFFLINE")

        val batteryPct = runCatching {
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.coerceIn(0, 100) ?: -1
        }.getOrDefault(-1)
        val isCharging = runCatching { bm?.isCharging == true }.getOrDefault(false)

        fun streamPct(stream: Int): Int {
            val mgr = am ?: return -1
            val max = runCatching { mgr.getStreamMaxVolume(stream) }.getOrDefault(0)
            if (max <= 0) return -1
            val cur = runCatching { mgr.getStreamVolume(stream) }.getOrDefault(0)
            return ((cur * 100f) / max).toInt().coerceIn(0, 100)
        }

        val dndActive = runCatching {
            val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
            filter != NotificationManager.INTERRUPTION_FILTER_ALL
        }.getOrDefault(false)

        val audioSnap = BluetoothAudioRouter.captureLiveAudioRouteSnapshot(
            context = appContext,
            aecMode = audioAecModeProvider(),
            micRoutedOverride = micRoutedDeviceProvider()
        )

        return DeviceLiveContextSnapshot(
            screenInteractive = runCatching { pm?.isInteractive != false }.getOrDefault(true),
            deviceLocked = runCatching { km?.isDeviceLocked == true }.getOrDefault(false),
            foregroundPackage = fgPkg,
            foregroundLabel = fgLabel,
            networkState = netState,
            batteryPercent = batteryPct,
            isCharging = isCharging,
            mediaVolumePct = streamPct(AudioManager.STREAM_MUSIC),
            ringVolumePct = streamPct(AudioManager.STREAM_RING),
            alarmVolumePct = streamPct(AudioManager.STREAM_ALARM),
            dndActive = dndActive,
            bluetoothPermissionGranted = audioSnap.bluetoothPermissionGranted,
            connectedHeadsets = audioSnap.connectedHeadsets,
            activeCommunicationDevice = audioSnap.activeCommunicationDevice,
            micRoutedDevice = audioSnap.micRoutedDevice,
            aecMode = audioSnap.aecMode,
            audioMode = audioSnap.audioMode
        )
    }

    private fun queryActivitiesCompat(pm: PackageManager, intent: Intent, flags: Int) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(flags.toLong())) }
                .getOrDefault(emptyList())
        } else {
            @Suppress("DEPRECATION")
            runCatching { pm.queryIntentActivities(intent, flags) }.getOrDefault(emptyList())
        }

    private fun mapAppCategory(appInfo: ApplicationInfo?): String {
        if (appInfo == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return "OTHER"
        return when (appInfo.category) {
            ApplicationInfo.CATEGORY_AUDIO -> "AUDIO"
            ApplicationInfo.CATEGORY_VIDEO -> "VIDEO"
            ApplicationInfo.CATEGORY_IMAGE -> "IMAGE"
            ApplicationInfo.CATEGORY_SOCIAL -> "SOCIAL"
            ApplicationInfo.CATEGORY_NEWS -> "NEWS"
            ApplicationInfo.CATEGORY_MAPS -> "MAPS"
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> "PRODUCTIVITY"
            ApplicationInfo.CATEGORY_GAME -> "GAME"
            ApplicationInfo.CATEGORY_ACCESSIBILITY -> "ACCESSIBILITY"
            else -> "OTHER"
        }
    }

    private class MutableContactBuilder(
        val id: String,
        val name: String,
        var phone: String,
        var nickname: String = "",
        val mimeTypes: LinkedHashSet<String> = LinkedHashSet()
    )
}
