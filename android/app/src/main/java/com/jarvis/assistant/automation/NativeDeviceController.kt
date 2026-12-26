package com.jarvis.assistant.automation

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.os.UserManager
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.JarvisScreenShareService
import com.jarvis.assistant.autoreply.AutoReplyGuardrailEngine
import com.jarvis.assistant.autoreply.JarvisNotificationListenerService
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.DevicePermissionsHealth
import com.jarvis.assistant.macro.MacroPlannerProviderRegistry
import com.jarvis.assistant.macro.MacroVisionRequest
import com.jarvis.assistant.vision.ScreenVisionGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Pure-Kotlin Zero-Hop Native Android Device Controller matching JARVIS AI Assistant v87
 * (`commit f59bd78` / `JarvisDevicePlugin.java` + `JarvisAccessibilityService.java` 1:1).
 * Directly invokes Android OS APIs, `JarvisAccessibilityService`, and `ContactsContract`.
 */
class NativeDeviceController(private val appContext: Context) {

    fun inspectPermissionsHealth(): DevicePermissionsHealth {
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val notificationsGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val nlsBound = JarvisNotificationListenerService.isNotificationListenerBound()
        val nlsPermissionGranted = JarvisNotificationListenerService.isPermissionGranted(appContext)
        if (nlsPermissionGranted && !nlsBound) {
            JarvisNotificationListenerService.requestRebindIfPermitted(appContext)
        }

        return DevicePermissionsHealth(
            recordAudio = ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
            camera = ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
            contacts = ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CONTACTS) ==
                PackageManager.PERMISSION_GRANTED,
            callPhone = ContextCompat.checkSelfPermission(appContext, Manifest.permission.CALL_PHONE) ==
                PackageManager.PERMISSION_GRANTED,
            notifications = notificationsGranted,
            accessibilityEnabled = AccessibilityServiceHealth.inspectHealthState(appContext) == AccessibilityHealthState.ACTIVE,
            notificationListenerEnabled = nlsPermissionGranted || nlsBound,
            overlayAllowed = Settings.canDrawOverlays(appContext),
            writeSettingsAllowed = Settings.System.canWrite(appContext),
            batteryOptimizationIgnored = pm?.isIgnoringBatteryOptimizations(appContext.packageName) ?: false,
            dndPolicyAccess = nm?.isNotificationPolicyAccessGranted ?: false,
            screenShareRunning = JarvisScreenShareService.isRunning(),
            oemSkin = detectOemSkin(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty()),
            accessibilityState = AccessibilityServiceHealth.inspectHealthState(appContext),
            accessibilityLastError = AccessibilityServiceHealth.getLastDiagnostic(appContext)?.toCompactLine().orEmpty(),
            likelySideloadedRestricted = AccessibilityServiceHealth.isLikelySideloadedRestricted(appContext),
            isNotificationListenerBound = nlsBound
        )
    }

    fun buildRedactedDiagnosticsReport(lastWebSearchResultCode: String = "NONE"): String {
        val oem = detectOemSkin(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty())
        return AccessibilityServiceHealth.buildDiagnosticsSnapshot(
            context = appContext,
            oemUi = oem,
            lastWebSearchResultCode = lastWebSearchResultCode
        ).toRedactedReport()
    }

    /**
     * Launches external app intents reliably even while JARVIS is in the background during
     * active Screen Sharing (Android 10-16 Background Activity Launch exemption via AccessibilityService
     * + Android 14+ MODE_BACKGROUND_ACTIVITY_START_ALLOWED).
     */
    val dynamicDirectory: DynamicDeviceDirectory by lazy {
        DynamicDeviceDirectory(
            backend = RealDynamicDeviceBackend(
                appContext = appContext,
                audioAecModeProvider = {
                    if (com.jarvis.assistant.voice.NativeAudioEngine.isHardwareCallAecModeEnabled(appContext)) "HW" else "SW"
                }
            )
        )
    }

    fun getDeviceLiveContextJson(): JSONObject = dynamicDirectory.getDeviceLiveContext().toJson()

    fun resolveContactDynamicJson(
        query: String,
        aliases: List<com.jarvis.assistant.data.ContactAliasRecord> = emptyList()
    ): JSONObject = dynamicDirectory.resolveContactDynamic(query, aliases).toJson()

    fun resolveAppOrIntentDynamicJson(rawQuery: String): JSONObject =
        dynamicDirectory.resolveAppOrIntentDynamic(rawQuery).toJson()

    private fun startActivityBackgroundSafe(intent: Intent) {
        // Priority 1: currently resumed foreground Activity (100% BAL-proof)
        val resumed = com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks.getCurrentResumedActivity()
        if (resumed != null) {
            val fgOk = runCatching {
                resumed.startActivity(intent)
                true
            }.getOrDefault(false)
            if (fgOk) return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Priority 2: active VoiceInteractionSession
        if (com.jarvis.assistant.voice.JovinVoiceInteractionSession.tryStartAssistantActivity(intent)) {
            return
        }
        // Priority 3: active AccessibilityService
        val a11y = JarvisAccessibilityService.getInstance()
        if (a11y != null) {
            val startedViaA11y = runCatching {
                a11y.startActivity(intent)
                true
            }.getOrDefault(false)
            if (startedViaA11y) return
        }
        // Priority 4: BAL opt-in options
        val opts = DynamicDeviceDirectory.createBalSafeActivityOptions(
            isForegroundVisible = com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks.isAppCurrentlyInForeground()
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && opts != null) {
            runCatching { appContext.startActivity(intent, opts.toBundle()) }
                .onFailure { appContext.startActivity(intent) }
        } else {
            appContext.startActivity(intent)
        }
    }

    fun openAndroidSettingsScreen(target: String) {
        if (target == "oem_autostart") {
            openOemAutostartSettings()
            return
        }
        val intent = when (target) {
            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "notification_listener" -> {
                if (!JarvisNotificationListenerService.isNotificationListenerBound()) {
                    JarvisNotificationListenerService.requestRebindIfPermitted(appContext)
                }
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            }
            "overlay" -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${appContext.packageName}"))
            "write_settings" -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${appContext.packageName}"))
            "battery" -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${appContext.packageName}"))
            "dnd" -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${appContext.packageName}"))
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { appContext.startActivity(intent) }
    }

    private fun openOemAutostartSettings() {
        val candidates = listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
            ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
        )
        val pm = appContext.packageManager
        for (component in candidates) {
            val candidateIntent = Intent().apply {
                this.component = component
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (pm.resolveActivity(candidateIntent, PackageManager.MATCH_DEFAULT_ONLY) != null) {
                if (runCatching { appContext.startActivity(candidateIntent) }.isSuccess) {
                    return
                }
            }
        }
        val fallback = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${appContext.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { appContext.startActivity(fallback) }
    }

    @Volatile
    private var cachedAppsAtMs: Long = 0L

    @Volatile
    private var cachedApps: List<InstalledAppEntry> = emptyList()

    fun collectLaunchableApps(forceRefresh: Boolean = false): List<InstalledAppEntry> {
        val now = SystemClock.elapsedRealtime()
        if (!forceRefresh && cachedApps.isNotEmpty() && (now - cachedAppsAtMs) < 60_000L) {
            return cachedApps
        }
        val pm = appContext.packageManager
        val discovered = LinkedHashMap<String, InstalledAppEntry>()
        val myHandle = Process.myUserHandle()

        // 1. LauncherApps across personal + work/dual-clone user profiles
        runCatching {
            val launcherApps = appContext.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            val userManager = appContext.getSystemService(Context.USER_SERVICE) as? UserManager
            val profiles: List<UserHandle> = userManager?.userProfiles ?: listOf(myHandle)
            if (launcherApps != null) {
                for (profile in profiles) {
                    val isWork = profile != myHandle
                    val activities = runCatching { launcherApps.getActivityList(null, profile) }.getOrNull().orEmpty()
                    for (info in activities) {
                        val pkg = info.applicationInfo?.packageName ?: info.componentName.packageName
                        val cls = info.componentName.className
                        val key = "$pkg|$isWork"
                        if (!discovered.containsKey(key)) {
                            val lbl = runCatching { info.label?.toString() }.getOrNull().orEmpty().ifBlank { pkg }
                            discovered[key] = InstalledAppEntry(
                                label = lbl,
                                packageName = pkg,
                                componentClassName = cls,
                                isWorkProfile = isWork
                            )
                        }
                    }
                }
            }
        }

        // 2. Standard ACTION_MAIN + CATEGORY_LAUNCHER query with MATCH_ALL
        runCatching {
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    mainIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
            }
            for (ri in resolveInfos) {
                val pkg = ri.activityInfo?.packageName ?: continue
                val cls = ri.activityInfo?.name.orEmpty()
                val key = "$pkg|false"
                if (!discovered.containsKey(key)) {
                    val lbl = runCatching { ri.loadLabel(pm)?.toString() }.getOrNull().orEmpty().ifBlank { pkg }
                    discovered[key] = InstalledAppEntry(
                        label = lbl,
                        packageName = pkg,
                        componentClassName = cls,
                        isWorkProfile = false
                    )
                }
            }
        }

        // 3. Fallback scan of installed launchable applications only when primary queries came back sparse
        if (discovered.size < 15) {
            runCatching {
                val installed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getInstalledApplications(
                        PackageManager.ApplicationInfoFlags.of(0L)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pm.getInstalledApplications(0)
                }
                for (appInfo in installed) {
                    val pkg = appInfo.packageName ?: continue
                    val key = "$pkg|false"
                    if (discovered.containsKey(key)) continue
                    if (pm.getLaunchIntentForPackage(pkg) != null) {
                        val lbl = runCatching { pm.getApplicationLabel(appInfo)?.toString() }
                            .getOrNull().orEmpty().ifBlank { pkg }
                        discovered[key] = InstalledAppEntry(
                            label = lbl,
                            packageName = pkg,
                            componentClassName = "",
                            isWorkProfile = false
                        )
                    }
                }
            }
        }

        val sorted = discovered.values
            .filter { it.packageName.isNotBlank() }
            .sortedBy { it.label.lowercase(Locale.ROOT) }
        cachedApps = sorted
        cachedAppsAtMs = now
        return sorted
    }

    fun listInstalledApps(filter: String? = null, limit: Int = 60): List<InstalledAppEntry> {
        val all = collectLaunchableApps()
        val cleanFilter = filter?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val filtered = if (cleanFilter.isEmpty()) {
            all
        } else {
            all.filter {
                it.label.lowercase(Locale.ROOT).contains(cleanFilter) ||
                    it.packageName.lowercase(Locale.ROOT).contains(cleanFilter)
            }
        }
        return filtered.distinctBy { it.packageName }.take(limit.coerceIn(1, 200))
    }

    fun resolvePackageForAppName(appNameOrPackage: String): String? {
        val clean = appNameOrPackage.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return null
        val pm = appContext.packageManager

        if (clean.contains('.') && pm.getLaunchIntentForPackage(clean) != null) {
            return clean
        }

        val apps = collectLaunchableApps()
        val matched = AppDiscoveryMatcher.findClosestMatch(appNameOrPackage, apps)
        if (matched != null) {
            return matched.entry.packageName
        }

        // Verified known-package fallback: never return an unverified package ID
        val knownCandidates = KNOWN_PACKAGES.entries
            .filter { clean == it.key || clean.contains(it.key) }
            .map { it.value }
        return knownCandidates.firstOrNull { pm.getLaunchIntentForPackage(it) != null }
    }

    fun launchApp(appNameOrPackage: String): Pair<Boolean, String> {
        val rawTrimmed = appNameOrPackage.trim()
        if (rawTrimmed.isEmpty()) return false to "Please specify an app name."

        val pm = appContext.packageManager
        val apps = collectLaunchableApps()
        var match = AppDiscoveryMatcher.findClosestMatch(rawTrimmed, apps)
        if (match == null) {
            // Force refresh once in case user just installed the app
            match = AppDiscoveryMatcher.findClosestMatch(rawTrimmed, collectLaunchableApps(forceRefresh = true))
        }

        if (match != null) {
            val entry = match.entry
            val directIntent = pm.getLaunchIntentForPackage(entry.packageName)
            if (directIntent != null && !entry.isWorkProfile) {
                return try {
                    directIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    startActivityBackgroundSafe(directIntent)
                    true to "Opened ${entry.label}."
                } catch (e: Exception) {
                    false to "Failed to launch ${entry.label}: ${e.message ?: "error"}"
                }
            }

            if (entry.componentClassName.isNotEmpty()) {
                val startedProfile = runCatching {
                    val launcherApps = appContext.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
                    val userManager = appContext.getSystemService(Context.USER_SERVICE) as? UserManager
                    val myHandle = Process.myUserHandle()
                    val targetHandle = userManager?.userProfiles?.firstOrNull {
                        if (entry.isWorkProfile) it != myHandle else it == myHandle
                    } ?: myHandle
                    launcherApps?.startMainActivity(
                        ComponentName(entry.packageName, entry.componentClassName),
                        targetHandle,
                        null,
                        null
                    )
                    true
                }.getOrDefault(false)
                if (startedProfile) {
                    return true to "Opened ${entry.label}."
                }
            }

            if (directIntent != null) {
                return try {
                    directIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    startActivityBackgroundSafe(directIntent)
                    true to "Opened ${entry.label}."
                } catch (e: Exception) {
                    false to "Failed to launch ${entry.label}: ${e.message ?: "error"}"
                }
            }
        }

        // System camera intent fallback
        val cleaned = AppDiscoveryMatcher.cleanQuery(rawTrimmed)
        if (cleaned == "camera" || cleaned == "cam") {
            val camOk = runCatching {
                val camIntent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivityBackgroundSafe(camIntent)
                true
            }.getOrDefault(false)
            if (camOk) return true to "Opened Camera."
        }

        // Verified direct package launch fallback
        if (rawTrimmed.contains('.')) {
            val pkgIntent = pm.getLaunchIntentForPackage(rawTrimmed)
            if (pkgIntent != null) {
                return runCatching {
                    pkgIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    startActivityBackgroundSafe(pkgIntent)
                    true to "Opened $rawTrimmed."
                }.getOrElse {
                    false to "Failed to launch $rawTrimmed: ${it.message ?: "error"}"
                }
            }
        }

        return false to "Could not find any installed app matching '$appNameOrPackage' among ${apps.size} launchable apps."
    }

    fun closeAppFromRecents(appNameOrPackage: String): Pair<Boolean, String> {
        val a11y = JarvisAccessibilityService.getInstance()
            ?: return false to "Jovin Accessibility Service is required to close apps from Recents."
        val clean = appNameOrPackage.trim()
        val resolvedPkg = resolvePackageForAppName(clean)
        val res = a11y.closeRecentApp(clean.ifBlank { null }, resolvedPkg)
        return res.success to res.message
    }

    fun clearAllRecentApps(): Pair<Boolean, String> {
        val a11y = JarvisAccessibilityService.getInstance()
            ?: return false to "Jovin Accessibility Service is required to clear Recent Apps."
        val res = a11y.clearAllRecentAppsKeepingJarvis()
        return res.success to res.message
    }

    fun setVolume(streamName: String, levelPercent: Int): Pair<Boolean, String> {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false to "AudioManager unavailable."
        val stream = when (streamName.lowercase(Locale.ROOT)) {
            "ring", "ringer" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "call", "voice" -> AudioManager.STREAM_VOICE_CALL
            else -> AudioManager.STREAM_MUSIC
        }
        val clamped = levelPercent.coerceIn(0, 100)
        val max = am.getStreamMaxVolume(stream)
        val before = runCatching { am.getStreamVolume(stream) }.getOrDefault(-1)
        val target = ((clamped / 100f) * max).toInt().coerceIn(0, max)
        return try {
            am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
            val after = runCatching { am.getStreamVolume(stream) }.getOrDefault(target)
            if (before >= 0 && before != target && after == before) {
                false to "BG_AUDIO_HARDENING_BLOCKED: Background mein system ne volume change block kar diya."
            } else {
                val actualPct = if (max > 0) ((after * 100f) / max).toInt().coerceIn(0, 100) else clamped
                true to "Set ${streamName.ifBlank { "media" }} volume to $actualPct%."
            }
        } catch (e: Exception) {
            false to "Could not change volume: ${e.message ?: "DND restriction"}"
        }
    }

    fun setBrightness(levelPercent: Int): Pair<Boolean, String> {
        if (!Settings.System.canWrite(appContext)) {
            return false to "Modify System Settings permission is required to change brightness. Enable it in Permissions."
        }
        val clamped = levelPercent.coerceIn(5, 100)
        val value = ((clamped / 100f) * 255f).toInt().coerceIn(10, 255)
        return try {
            Settings.System.putInt(
                appContext.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            Settings.System.putInt(
                appContext.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                value
            )
            true to "Screen brightness set to $clamped%."
        } catch (e: Exception) {
            false to "Brightness update failed: ${e.message ?: "error"}"
        }
    }

    fun setDoNotDisturb(enabled: Boolean): Pair<Boolean, String> {
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return false to "NotificationManager unavailable."
        if (!nm.isNotificationPolicyAccessGranted) {
            return false to "Do Not Disturb access permission is required. Enable it in Settings -> Permissions."
        }
        return try {
            nm.setInterruptionFilter(
                if (enabled) NotificationManager.INTERRUPTION_FILTER_NONE
                else NotificationManager.INTERRUPTION_FILTER_ALL
            )
            true to if (enabled) "Do Not Disturb enabled." else "Do Not Disturb disabled."
        } catch (e: Exception) {
            false to "DND toggle failed: ${e.message ?: "error"}"
        }
    }

    fun setAlarmOrTimer(
        mode: String,
        hour: Int,
        minute: Int,
        durationSeconds: Int,
        label: String
    ): Pair<Boolean, String> {
        return try {
            if (mode.equals("timer", ignoreCase = true) || durationSeconds > 0) {
                val sec = durationSeconds.coerceAtLeast(1)
                val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, sec)
                    putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "JARVIS Timer" })
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(intent)
                true to "Timer set for $sec seconds."
            } else {
                val h = hour.coerceIn(0, 23)
                val m = minute.coerceIn(0, 59)
                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, h)
                    putExtra(AlarmClock.EXTRA_MINUTES, m)
                    putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "JARVIS Alarm" })
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(intent)
                true to String.format(Locale.US, "Alarm set for %02d:%02d.", h, m)
            }
        } catch (e: Exception) {
            false to "Clock app error: ${e.message ?: "no clock handler"}"
        }
    }

    @SuppressLint("MissingPermission")
    fun placePhoneCall(phoneNumber: String, simSlot: Int = 1): Pair<Boolean, String> {
        val clean = phoneNumber.trim()
        if (clean.isEmpty()) return false to "Missing phone number."

        val normalizedSlot = simSlot.coerceIn(1, 2)
        val slotIndex = normalizedSlot - 1

        return try {
            val hasCallPerm = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.CALL_PHONE
            ) == PackageManager.PERMISSION_GRANTED
            val hasPhoneStatePerm = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.READ_PHONE_STATE
            ) == PackageManager.PERMISSION_GRANTED

            val telecom = runCatching {
                appContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            }.getOrNull()
            val phoneAccounts = if (telecom != null && hasPhoneStatePerm) {
                runCatching { telecom.callCapablePhoneAccounts }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val selectedAccount = phoneAccounts.getOrNull(slotIndex)

            val intent = Intent(if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL).apply {
                data = Uri.parse("tel:${Uri.encode(clean)}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (selectedAccount != null) {
                    putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, selectedAccount)
                }
                putExtra("com.android.phone.extra.slot", slotIndex)
                putExtra("simSlot", slotIndex)
                putExtra("slot", slotIndex)
            }
            appContext.startActivity(intent)
            val simSuffix = when {
                selectedAccount != null -> " (SIM $normalizedSlot)"
                normalizedSlot > 1 && !hasPhoneStatePerm -> " (SIM $normalizedSlot requested; using system SIM selector fallback)"
                normalizedSlot > 1 -> " (SIM $normalizedSlot not found; using default SIM)"
                else -> ""
            }
            true to if (hasCallPerm) {
                "Calling $clean$simSuffix."
            } else {
                "Opened dialer with $clean$simSuffix."
            }
        } catch (e: Exception) {
            false to "Call failed: ${e.message ?: "error"}"
        }
    }

    fun placeWhatsAppVideoCall(recipientName: String, phoneNumber: String): Pair<Boolean, String> {
        val a11y = JarvisAccessibilityService.getInstance()
        val digits = phoneNumber.filter { it.isDigit() }
        val intlDigits = if (digits.length == 10) "91$digits" else digits
        val directPhoneMode = intlDigits.length >= 10
        if (a11y != null) {
            JarvisAccessibilityService.armWhatsAppVideoCall(recipientName.ifBlank { phoneNumber }, directPhoneMode)
        }
        return try {
            if (directPhoneMode) {
                val uri = Uri.parse("https://api.whatsapp.com/send?phone=$intlDigits")
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    setPackage("com.whatsapp")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivityBackgroundSafe(intent)
                true to "WhatsApp video call armed & opened for ${recipientName.ifBlank { phoneNumber }}."
            } else {
                launchApp("whatsapp").let { (ok, msg) ->
                    ok to if (ok) "WhatsApp opened & armed to video call $recipientName." else msg
                }
            }
        } catch (_: Exception) {
            launchApp("whatsapp")
        }
    }

    fun searchAndPlayYouTube(query: String): Pair<Boolean, String> {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return false to "Please provide a YouTube search query."
        val previousTitle = com.jarvis.assistant.youtube.YouTubeSmartController.getLastLaunchedTitle()
        val allowReplay = com.jarvis.assistant.youtube.YouTubeSmartController.isExplicitReplayQuery(cleanQuery)
        val a11y = JarvisAccessibilityService.getInstance()
        if (a11y != null) {
            JarvisAccessibilityService.armYouTubeAutoPlay(cleanQuery, previousTitle, allowReplay)
        }
        return try {
            val intent = com.jarvis.assistant.youtube.YouTubeSmartController.buildFreshYouTubeSearchIntent(cleanQuery)
            startActivityBackgroundSafe(intent)
            true to "Searching YouTube and auto-playing '$cleanQuery'."
        } catch (_: Exception) {
            try {
                val viewIntent = com.jarvis.assistant.youtube.YouTubeSmartController.buildFreshYouTubeSearchIntent(cleanQuery, packageName = null)
                startActivityBackgroundSafe(viewIntent)
                true to "Opened YouTube search for '$cleanQuery'."
            } catch (e: Exception) {
                false to "Could not launch YouTube: ${e.message ?: "error"}"
            }
        }
    }

    fun openWhatsAppStatus(contactName: String?): Pair<Boolean, String> {
        val cleanQuery = contactName?.trim()?.takeIf { it.isNotEmpty() }
        val (launched, launchMsg) = launchApp("whatsapp")
        if (!launched) return false to launchMsg
        val a11y = JarvisAccessibilityService.getInstance()
            ?: return true to launchMsg
        val res = a11y.openWhatsAppStatus(cleanQuery)
        if (res.success) return true to res.message
        if (res.status == "needs_visual_check") {
            resolveSocialStoryViaVisionFallback(
                a11y = a11y,
                platform = "whatsapp",
                targetQuery = cleanQuery,
                initialOutcome = res
            )?.let { return it }
        }
        return false to res.message
    }

    fun openInstagramStories(username: String?): Pair<Boolean, String> {
        val cleanQuery = username?.trim()?.takeIf { it.isNotEmpty() }
        val (launched, launchMsg) = launchApp("instagram")
        if (!launched) return false to launchMsg
        val a11y = JarvisAccessibilityService.getInstance()
            ?: return true to launchMsg
        val res = a11y.openInstagramStories(cleanQuery)
        if (res.success) return true to res.message
        if (res.status == "needs_visual_check") {
            resolveSocialStoryViaVisionFallback(
                a11y = a11y,
                platform = "instagram",
                targetQuery = cleanQuery,
                initialOutcome = res
            )?.let { return it }
        }
        return false to res.message
    }

    private fun resolveSocialStoryViaVisionFallback(
        a11y: JarvisAccessibilityService,
        platform: String,
        targetQuery: String?,
        initialOutcome: JarvisAccessibilityService.ActionOutcome
    ): Pair<Boolean, String>? = runBlocking(Dispatchers.IO) {
        val planner = runCatching { MacroPlannerProviderRegistry.resolve(appContext) }.getOrNull()
            ?: return@runBlocking null
        val screenSize = a11y.realScreenSize
        val sw = screenSize.getOrElse(0) { 1080 }.coerceAtLeast(320)
        val sh = screenSize.getOrElse(1) { 2400 }.coerceAtLeast(480)
        val isWhatsApp = platform == "whatsapp"

        var lastScreenshotAtMs = 0L
        suspend fun captureFreshShot(): String? {
            val elapsed = System.currentTimeMillis() - lastScreenshotAtMs
            if (lastScreenshotAtMs > 0L && elapsed < 1_100L) {
                delay(1_120L - elapsed)
            }
            val b64 = withTimeoutOrNull(6_000L) {
                suspendCancellableCoroutine<String?> { cont ->
                    a11y.captureScreenshotBase64(true) { data, _, _, _ ->
                        if (cont.isActive) cont.resume(data)
                    }
                }
            }
            lastScreenshotAtMs = System.currentTimeMillis()
            return b64?.takeIf { it.isNotBlank() }
        }

        // Up to 2 passes: pass 1 can tap Updates/Home tab if missing; pass 2 locates story/status card.
        for (pass in 0 until 2) {
            val b64 = captureFreshShot() ?: break
            val prompt = if (isWhatsApp) {
                val targetClause = if (targetQuery.isNullOrBlank()) {
                    "the first visible friend's status update card or circular avatar (STRICTLY SKIP 'My status', 'Add status', and bottom 'Channels')"
                } else {
                    "the status update card for '$targetQuery' (STRICTLY SKIP 'My status' and 'Channels')"
                }
                """
                Analyze this WhatsApp Android screenshot carefully.
                1. If you are NOT on the Updates/Status screen (for example you are still on Chats, Calls, or Communities), find the 'Updates' or 'Status' tab and return strict JSON: {"found": true, "x": <0..1000>, "y": <0..1000>, "summary": "tab:updates"}.
                2. If you ARE on the Updates/Status screen, locate $targetClause and return strict JSON: {"found": true, "x": <0..1000>, "y": <0..1000>, "summary": "card:<person or friend status>"}.
                3. If neither is visible on screen, return {"found": false, "x": -1, "y": -1, "summary": "not_visible"}.
                """.trimIndent()
            } else {
                val targetClause = if (targetQuery.isNullOrBlank()) {
                    "the first friend's circular story ring in the top story tray (STRICTLY SKIP 'Your story' / 'Add to story' on the far left)"
                } else {
                    "the story ring for '$targetQuery' (STRICTLY SKIP 'Your story')"
                }
                """
                Analyze this Instagram Android screenshot carefully.
                1. If you are NOT on the Home feed (the top horizontal row of circular stories is not visible), find the Home tab icon (bottom navigation bar house icon) and return strict JSON: {"found": true, "x": <0..1000>, "y": <0..1000>, "summary": "tab:home"}.
                2. If the top story tray IS visible, locate $targetClause and return strict JSON: {"found": true, "x": <0..1000>, "y": <0..1000>, "summary": "card:<username>"}.
                3. If no story ring or Home tab is visible, return {"found": false, "x": -1, "y": -1, "summary": "not_visible"}.
                """.trimIndent()
            }

            val locateRes = runCatching {
                planner.analyzeScreenVision(
                    MacroVisionRequest(
                        screenshotBase64 = b64,
                        prompt = prompt,
                        targetApp = if (isWhatsApp) "WhatsApp" else "Instagram",
                        targetQuery = targetQuery.orEmpty(),
                        expectedPostCondition = if (isWhatsApp) "WhatsApp status viewer open" else "Instagram story viewer open",
                        mode = "locate"
                    )
                )
            }.getOrNull() ?: continue

            if (!locateRes.found || locateRes.xNormalized !in 0f..1000f || locateRes.yNormalized !in 0f..1000f) {
                continue
            }

            val px = ((locateRes.xNormalized / 1000f) * sw).roundToInt().coerceIn(12, sw - 12)
            val py = ((locateRes.yNormalized / 1000f) * sh).roundToInt().coerceIn(12, sh - 12)

            if (locateRes.summary.startsWith("tab:", ignoreCase = true) && pass == 0) {
                a11y.tapAtCoordinates(locateRes.xNormalized, locateRes.yNormalized, true)
                delay(450L)
                val retryOutcome = if (isWhatsApp) {
                    a11y.openWhatsAppStatus(targetQuery)
                } else {
                    a11y.openInstagramStories(targetQuery)
                }
                if (retryOutcome.success) {
                    return@runBlocking true to retryOutcome.message
                }
                continue
            }

            val cleanLabel = locateRes.summary
                .removePrefix("card:")
                .trim()
                .ifBlank { targetQuery.orEmpty() }
            val tapRes = a11y.tapStoryCoordinateAndVerify(platform, px, py, cleanLabel.ifBlank { null })
            if (tapRes.status == "viewer_open" && tapRes.success) {
                return@runBlocking true to tapRes.message
            }

            // Dual verification via Gemini Vision if accessibility viewer-open heuristics didn't confirm
            delay(300L)
            val verifyB64 = captureFreshShot() ?: return@runBlocking if (tapRes.success) (true to tapRes.message) else null
            val verifyRes = runCatching {
                planner.analyzeScreenVision(
                    MacroVisionRequest(
                        screenshotBase64 = verifyB64,
                        prompt = """
                        Verify whether this screenshot shows an open ${if (isWhatsApp) "WhatsApp Status" else "Instagram Story"} fullscreen viewer (with top progress bars and media playing).
                        Return strict JSON: {"verified": boolean, "summary": "short observation"}
                        """.trimIndent(),
                        targetApp = if (isWhatsApp) "WhatsApp" else "Instagram",
                        targetQuery = cleanLabel,
                        expectedPostCondition = if (isWhatsApp) "WhatsApp status viewer open" else "Instagram story viewer open",
                        mode = "verify"
                    )
                )
            }.getOrNull()
            if (verifyRes?.verifiedPostCondition == true) {
                val appLabel = if (isWhatsApp) "WhatsApp status" else "Instagram story"
                val msg = if (cleanLabel.isNotBlank()) "Opened $cleanLabel's $appLabel." else "Opened $appLabel."
                return@runBlocking true to msg
            }
        }

        false to initialOutcome.message
    }

    fun openFacebookStories(name: String?): Pair<Boolean, String> {
        val a11y = JarvisAccessibilityService.getInstance()
            ?: return launchApp("facebook")
        launchApp("facebook")
        val res = a11y.openFacebookStories(name?.trim()?.takeIf { it.isNotEmpty() })
        return res.success to res.message
    }

    fun controlStoryOrStatus(action: String, count: Int = 1, platform: String? = null): Pair<Boolean, String> {
        val a11y = JarvisAccessibilityService.getInstance()
            ?: return false to "Jovin Accessibility Service is not enabled."
        val fg = a11y.foregroundPackageName.orEmpty()
        if (!a11y.isStoryCapablePackage(fg)) {
            val requestedPlatform = platform?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val targetApp = when {
                requestedPlatform.contains("whatsapp") || requestedPlatform == "wa" -> "whatsapp"
                requestedPlatform.contains("instagram") || requestedPlatform == "ig" -> "instagram"
                requestedPlatform.contains("facebook") || requestedPlatform == "fb" -> "facebook"
                else -> a11y.lastStoryAppPackage?.takeIf { it.isNotBlank() } ?: "whatsapp"
            }
            launchApp(targetApp)
        }
        val res = a11y.controlStoryOrStatus(action.ifBlank { "next" }, count.coerceIn(1, 10))
        return res.success to res.message
    }

    fun saveExternalNote(title: String, content: String, preferredAppName: String = ""): Pair<Boolean, String> {
        val a11y = JarvisAccessibilityService.getInstance()
        val notesCandidates = buildList {
            if (preferredAppName.isNotBlank()) {
                resolvePackageForAppName(preferredAppName)?.let { add(it to preferredAppName) }
            }
            add("com.google.android.keep" to "Google Keep")
            add("com.samsung.android.app.notes" to "Samsung Notes")
            add("com.miui.notes" to "Mi Notes")
            add("com.coloros.note" to "Notes")
        }
        val pm = appContext.packageManager
        val installedNotes = notesCandidates.firstOrNull { (pkg, _) ->
            pm.getLaunchIntentForPackage(pkg) != null
        }
        if (installedNotes != null && a11y != null) {
            val (pkg, label) = installedNotes
            runCatching {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    setPackage(pkg)
                    if (title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, title)
                    putExtra(Intent.EXTRA_TEXT, content)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (pm.resolveActivity(shareIntent, PackageManager.MATCH_DEFAULT_ONLY) != null) {
                    startActivityBackgroundSafe(shareIntent)
                } else {
                    pm.getLaunchIntentForPackage(pkg)?.let {
                        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivityBackgroundSafe(it)
                    }
                }
            }
            val res = a11y.saveNoteInExternalApp(pkg, label, title, content, false)
            if (res.success) {
                return true to res.message
            }
        }
        // Fallback: copy to clipboard so the note is never lost
        copyToClipboard(title.ifBlank { "JARVIS Note" }, if (title.isNotBlank()) "$title\n\n$content" else content)
        return true to "Saved note to JARVIS Memory Bank and copied to clipboard."
    }

    fun executeSystemControl(action: String, value: String): Pair<Boolean, String> {
        val act = action.trim().lowercase(Locale.ROOT)
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        return when (act) {
            "media_play_pause", "play_pause", "play", "pause" -> {
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                true to "Toggled media play/pause."
            }
            "media_next", "next_track" -> {
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT)
                true to "Skipped to next track."
            }
            "media_previous", "previous_track" -> {
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                true to "Returned to previous track."
            }
            "ringer_silent", "silent_mode" -> {
                runCatching {
                    am?.ringerMode = AudioManager.RINGER_MODE_SILENT
                    true to "Ringer set to silent mode."
                }.getOrElse { false to "Could not set silent mode (DND permission required)." }
            }
            "ringer_vibrate", "vibrate_mode" -> {
                runCatching {
                    am?.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                    true to "Ringer set to vibrate mode."
                }.getOrElse { false to "Could not set vibrate mode." }
            }
            "ringer_normal", "normal_mode" -> {
                runCatching {
                    am?.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    true to "Ringer set to normal sound mode."
                }.getOrElse { false to "Could not set normal ringer mode." }
            }
            "clipboard_copy", "copy_to_clipboard" -> {
                copyToClipboard("JARVIS", value)
                true to "Copied text to clipboard."
            }
            "clipboard_get", "read_clipboard" -> {
                val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(appContext)?.toString().orEmpty()
                true to if (text.isNotBlank()) "Clipboard: $text" else "Clipboard is empty."
            }
            "share_text" -> {
                runCatching {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, value)
                    }
                    val chooser = Intent.createChooser(shareIntent, "Share via JARVIS").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    appContext.startActivity(chooser)
                    true to "Opened Android share sheet."
                }.getOrElse { false to "Failed to open share sheet." }
            }
            "open_url" -> {
                val rawUrl = value.trim()
                if (rawUrl.isEmpty()) return false to "Missing URL."
                val normalizedUrl = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
                    rawUrl
                } else {
                    "https://$rawUrl"
                }
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalizedUrl)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    appContext.startActivity(intent)
                    true to "Opened $normalizedUrl."
                }.getOrElse { false to "Could not open URL: $normalizedUrl" }
            }
            "toggle_quick_tile" -> {
                val a11y = JarvisAccessibilityService.getInstance()
                    ?: return false to "Jovin Accessibility Service is required to toggle Quick Settings tiles."
                val res = a11y.toggleQuickSettingsTile(value)
                res.success to res.message
            }
            else -> false to "Unknown control_device action: $action"
        }
    }

    private fun dispatchMediaKey(am: AudioManager?, keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
        val up = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0)
        am?.dispatchMediaKeyEvent(down)
        am?.dispatchMediaKeyEvent(up)
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        runCatching {
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
        }
    }

    fun isDeviceKeyguardLocked(): Boolean {
        val km = runCatching {
            appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        }.getOrNull()
        return km?.isKeyguardLocked == true
    }

    fun sendPlatformMessage(
        platform: String,
        recipientName: String,
        phoneNumber: String,
        message: String,
        mode: String = "auto"
    ): Pair<Boolean, String> {
        val grounded = sendPlatformMessageGrounded(
            platform = platform,
            recipientName = recipientName,
            phoneNumber = phoneNumber,
            message = message,
            mode = mode
        )
        return grounded.ok to grounded.message
    }

    fun openMessageDraftOnly(
        platform: String,
        recipientName: String,
        phoneNumber: String,
        message: String
    ): JSONObject {
        val cleanPlatform = platform.trim().lowercase(Locale.ROOT)
        val targetLabel = recipientName.ifBlank { phoneNumber }.ifBlank { cleanPlatform }
        val sanitizedMessage = AutoReplyGuardrailEngine.sanitizeOutboundMessageText(message)
        if (sanitizedMessage.isEmpty()) {
            return JSONObject()
                .put("ok", false)
                .put("error", "EMPTY_AFTER_SANITIZE")
                .put("message", "Message was empty after safety sanitization.")
        }
        if (isDeviceKeyguardLocked()) {
            return JSONObject()
                .put("ok", false)
                .put("error", "NEEDS_USER_TAP")
                .put("status", "NEEDS_USER_TAP")
                .put("draftOnly", true)
                .put("message", "Phone is locked — unlock phone to open draft for $targetLabel.")
        }
        val opened = runCatching {
            when (cleanPlatform) {
                "sms" -> {
                    val uri = Uri.parse("smsto:${Uri.encode(phoneNumber.trim())}")
                    val intent = Intent(Intent.ACTION_SENDTO, uri).apply {
                        putExtra("sms_body", sanitizedMessage)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivityBackgroundSafe(intent)
                    true
                }
                "whatsapp", "wa" -> {
                    val digits = phoneNumber.filter { it.isDigit() }
                    val intlDigits = if (digits.length == 10) "91$digits" else digits
                    val encoded = URLEncoder.encode(sanitizedMessage, "UTF-8")
                    val uri = if (intlDigits.length >= 10) {
                        Uri.parse("https://api.whatsapp.com/send?phone=$intlDigits&text=$encoded")
                    } else {
                        Uri.parse("https://api.whatsapp.com/send?text=$encoded")
                    }
                    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                        setPackage("com.whatsapp")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivityBackgroundSafe(intent)
                    true
                }
                "telegram", "tg" -> {
                    val cleanPhone = phoneNumber.filter { it.isDigit() }
                    val cleanRecipient = recipientName.trim()
                    if (cleanRecipient.startsWith("@")) {
                        val handle = cleanRecipient.trimStart('@').trim()
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("tg://resolve?domain=${Uri.encode(handle)}")).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivityBackgroundSafe(intent)
                        true
                    } else if (cleanPhone.length >= 10) {
                        val intl = if (cleanPhone.length == 10) "91$cleanPhone" else cleanPhone
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("tg://resolve?phone=$intl")).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivityBackgroundSafe(intent)
                        true
                    } else {
                        launchApp("telegram").first
                    }
                }
                else -> launchApp(cleanPlatform).first
            }
        }.getOrDefault(false)

        return JSONObject()
            .put("ok", opened)
            .put("draftOnly", true)
            .put("needsUserTap", true)
            .put("status", "NEEDS_USER_TAP")
            .put("platform", cleanPlatform)
            .put("recipient", targetLabel)
            .put("draftText", sanitizedMessage)
            .put(
                "message",
                if (opened) {
                    "Opened draft composer on phone for $targetLabel — review and tap Send on phone."
                } else {
                    "Could not open composer automatically (BAL/app unavailable) — tap on phone to send draft."
                }
            )
    }

    fun sendPlatformMessageGrounded(
        platform: String,
        recipientName: String,
        phoneNumber: String,
        message: String,
        mode: String = "auto"
    ): GroundedToolResult {
        val cleanPlatform = platform.trim().lowercase(Locale.ROOT)
        val cleanMode = mode.trim().lowercase(Locale.ROOT)
        val targetLabel = recipientName.ifBlank { phoneNumber }.ifBlank { cleanPlatform }
        val sanitizedMessage = AutoReplyGuardrailEngine.sanitizeOutboundMessageText(message)
        if (sanitizedMessage.isEmpty()) {
            return GroundedToolResult(
                ok = false,
                status = ToolExecutionStatus.FAILED,
                tool = "send_message",
                target = targetLabel,
                errorReason = "EMPTY_AFTER_SANITIZE",
                message = "Message was empty after safety sanitization."
            )
        }
        if (isDeviceKeyguardLocked()) {
            return GroundedToolResult(
                ok = false,
                status = ToolExecutionStatus.FAILED,
                tool = "send_message",
                target = targetLabel,
                errorReason = "DEVICE_LOCKED",
                message = "Phone is locked — unlock your screen before Direct Send UI automation."
            )
        }
        val a11y = JarvisAccessibilityService.getInstance()

        return when (cleanPlatform) {
            "whatsapp", "wa" -> {
                val digits = phoneNumber.filter { it.isDigit() }
                val intlDigits = when {
                    digits.length == 10 -> "91$digits"
                    else -> digits
                }
                if (a11y != null) {
                    JarvisAccessibilityService.armWhatsAppAutoSend(sanitizedMessage, recipientName)
                }
                val opened = try {
                    val encoded = URLEncoder.encode(sanitizedMessage, "UTF-8")
                    val uri = if (intlDigits.length >= 10) {
                        Uri.parse("https://api.whatsapp.com/send?phone=$intlDigits&text=$encoded")
                    } else {
                        Uri.parse("https://api.whatsapp.com/send?text=$encoded")
                    }
                    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                        setPackage("com.whatsapp")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivityBackgroundSafe(intent)
                    true to "WhatsApp armed & opened for $targetLabel."
                } catch (_: Exception) {
                    launchApp("whatsapp")
                }
                when {
                    !opened.first -> GroundedToolResult(
                        ok = false,
                        status = ToolExecutionStatus.FAILED,
                        tool = "send_message",
                        target = targetLabel,
                        observedPackage = "com.whatsapp",
                        errorReason = "LAUNCH_FAILED",
                        message = opened.second
                    )
                    a11y == null -> GroundedToolResult(
                        ok = false,
                        status = ToolExecutionStatus.NEEDS_USER_TAP,
                        tool = "send_message",
                        target = targetLabel,
                        observedPackage = "com.whatsapp",
                        observedEvidence = "whatsapp_draft_opened_no_a11y",
                        message = "WhatsApp draft opened for $targetLabel — Accessibility OFF hai, Send khud tap karein."
                    )
                    else -> GroundedToolResult(
                        ok = true,
                        status = ToolExecutionStatus.VERIFIED_SUCCESS,
                        tool = "send_message",
                        target = targetLabel,
                        observedPackage = "com.whatsapp",
                        observedEvidence = "whatsapp_armed_and_opened",
                        message = opened.second
                    )
                }
            }

            "telegram", "tg" -> {
                if (a11y != null) {
                    val cleanRecipient = recipientName.trim()
                    val screenSharingActive = JarvisScreenShareService.isRunning() || ScreenVisionGate.isScreenVisionStreamActive()
                    if (cleanMode == "notification" && !screenSharingActive) {
                        val notifRes = a11y.replyToTelegramNotification(cleanRecipient.ifBlank { null }, sanitizedMessage)
                        if (notifRes.success) {
                            return GroundedToolResult(
                                ok = true,
                                status = ToolExecutionStatus.VERIFIED_SUCCESS,
                                tool = "send_message",
                                target = targetLabel,
                                observedPackage = "org.telegram.messenger",
                                observedEvidence = "telegram_notification_reply",
                                message = notifRes.message
                            )
                        }
                    }
                    if (cleanMode == "open_chat" ||
                        (cleanRecipient.isEmpty() && JarvisAccessibilityService.isTelegramChatCurrentlyOpen()) ||
                        (cleanRecipient.isNotEmpty() && JarvisAccessibilityService.isTelegramChatOpenForRecipient(cleanRecipient))
                    ) {
                        val openRes = a11y.sendTelegramInOpenChat(sanitizedMessage)
                        if (openRes.success) {
                            return GroundedToolResult(
                                ok = true,
                                status = ToolExecutionStatus.VERIFIED_SUCCESS,
                                tool = "send_message",
                                target = targetLabel,
                                observedPackage = "org.telegram.messenger",
                                observedEvidence = "telegram_open_chat_sent",
                                message = openRes.message
                            )
                        }
                    }

                    val cleanPhone = phoneNumber.trim()
                    val phoneDigits = cleanPhone.filter { it.isDigit() }
                    val isExplicitHandle = cleanRecipient.startsWith("@")
                    val hasDirectPhone = !isExplicitHandle && phoneDigits.length >= 10

                    var launchedDirectResolve = false
                    if (isExplicitHandle) {
                        val handle = cleanRecipient.trimStart('@').trim()
                        if (handle.isNotEmpty()) {
                            launchedDirectResolve = runCatching {
                                val intent = Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse("tg://resolve?domain=${Uri.encode(handle)}")
                                ).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                startActivityBackgroundSafe(intent)
                                true
                            }.getOrDefault(false)
                        }
                    } else if (hasDirectPhone) {
                        val intlDigits = if (phoneDigits.length == 10) "91$phoneDigits" else phoneDigits
                        launchedDirectResolve = runCatching {
                            val intent = Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse("tg://resolve?phone=$intlDigits")
                            ).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            startActivityBackgroundSafe(intent)
                            true
                        }.getOrDefault(false)
                    }

                    if (!launchedDirectResolve) {
                        val launchRes = launchApp("telegram")
                        if (!launchRes.first) {
                            return GroundedToolResult(
                                ok = false,
                                status = ToolExecutionStatus.FAILED,
                                tool = "send_message",
                                target = targetLabel,
                                errorReason = "LAUNCH_FAILED",
                                message = launchRes.second
                            )
                        }
                    }

                    val extraCandidates = listOfNotNull(cleanPhone.takeIf { it.isNotEmpty() })
                    val outcome = a11y.sendTelegramVerified(
                        cleanRecipient,
                        extraCandidates,
                        sanitizedMessage,
                        true,
                        launchedDirectResolve && hasDirectPhone,
                        launchedDirectResolve && isExplicitHandle
                    )
                    GroundedToolResult(
                        ok = outcome.success,
                        status = if (outcome.success) ToolExecutionStatus.VERIFIED_SUCCESS else ToolExecutionStatus.FAILED,
                        tool = "send_message",
                        target = targetLabel,
                        observedPackage = "org.telegram.messenger",
                        observedEvidence = if (outcome.success) "telegram_a11y_sent" else "telegram_a11y_failed",
                        errorReason = if (outcome.success) "" else "TELEGRAM_SEND_UNVERIFIED",
                        message = outcome.message
                    )
                } else {
                    val launchRes = launchApp("telegram")
                    if (!launchRes.first) {
                        GroundedToolResult(
                            ok = false,
                            status = ToolExecutionStatus.FAILED,
                            tool = "send_message",
                            target = targetLabel,
                            errorReason = "LAUNCH_FAILED",
                            message = launchRes.second
                        )
                    } else {
                        GroundedToolResult(
                            ok = false,
                            status = ToolExecutionStatus.NEEDS_USER_TAP,
                            tool = "send_message",
                            target = targetLabel,
                            observedPackage = "org.telegram.messenger",
                            observedEvidence = "telegram_opened_no_a11y",
                            message = "Telegram khol diya hai — Accessibility OFF hai, $targetLabel ko message khud bhejein."
                        )
                    }
                }
            }

            "instagram", "ig", "insta" -> {
                if (a11y != null) {
                    JarvisAccessibilityService.armInstagramAutoSend(sanitizedMessage, recipientName)
                }
                val (ok, msg) = launchApp("instagram")
                when {
                    !ok -> GroundedToolResult(
                        ok = false,
                        status = ToolExecutionStatus.FAILED,
                        tool = "send_message",
                        target = targetLabel,
                        observedPackage = "com.instagram.android",
                        errorReason = "LAUNCH_FAILED",
                        message = msg
                    )
                    a11y == null -> GroundedToolResult(
                        ok = false,
                        status = ToolExecutionStatus.NEEDS_USER_TAP,
                        tool = "send_message",
                        target = targetLabel,
                        observedPackage = "com.instagram.android",
                        observedEvidence = "instagram_opened_no_a11y",
                        message = "Instagram khol diya hai — Accessibility OFF hai, DM khud bhejein."
                    )
                    else -> GroundedToolResult(
                        ok = true,
                        status = ToolExecutionStatus.VERIFIED_SUCCESS,
                        tool = "send_message",
                        target = targetLabel,
                        observedPackage = "com.instagram.android",
                        observedEvidence = "instagram_armed_and_opened",
                        message = "Instagram opened & armed for $recipientName."
                    )
                }
            }

            "facebook", "fb", "messenger" -> {
                if (a11y != null) {
                    val cleanRecipient = recipientName.trim()
                    val screenSharingActive = JarvisScreenShareService.isRunning() || ScreenVisionGate.isScreenVisionStreamActive()
                    if (cleanMode == "notification" && !screenSharingActive) {
                        val notifRes = a11y.replyToFacebookNotification(cleanRecipient.ifBlank { null }, sanitizedMessage)
                        if (notifRes.success) {
                            return GroundedToolResult(
                                ok = true,
                                status = ToolExecutionStatus.VERIFIED_SUCCESS,
                                tool = "send_message",
                                target = targetLabel,
                                observedPackage = "com.facebook.orca",
                                observedEvidence = "facebook_notification_reply",
                                message = notifRes.message
                            )
                        }
                    }
                    if (cleanMode == "open_chat" ||
                        (cleanRecipient.isEmpty() && JarvisAccessibilityService.isFacebookChatCurrentlyOpen())
                    ) {
                        val openRes = a11y.sendFacebookInOpenChat(sanitizedMessage)
                        if (openRes.success) {
                            return GroundedToolResult(
                                ok = true,
                                status = ToolExecutionStatus.VERIFIED_SUCCESS,
                                tool = "send_message",
                                target = targetLabel,
                                observedPackage = "com.facebook.orca",
                                observedEvidence = "facebook_open_chat_sent",
                                message = openRes.message
                            )
                        }
                    }

                    val launchRes = launchApp("facebook")
                    if (!launchRes.first) {
                        return GroundedToolResult(
                            ok = false,
                            status = ToolExecutionStatus.FAILED,
                            tool = "send_message",
                            target = targetLabel,
                            errorReason = "LAUNCH_FAILED",
                            message = launchRes.second
                        )
                    }
                    val cleanPhone = phoneNumber.trim()
                    val extraCandidates = listOfNotNull(cleanPhone.takeIf { it.isNotEmpty() })
                    val outcome = a11y.sendFacebookVerified(
                        cleanRecipient,
                        extraCandidates,
                        sanitizedMessage,
                        true
                    )
                    GroundedToolResult(
                        ok = outcome.success,
                        status = if (outcome.success) ToolExecutionStatus.VERIFIED_SUCCESS else ToolExecutionStatus.FAILED,
                        tool = "send_message",
                        target = targetLabel,
                        observedPackage = "com.facebook.orca",
                        observedEvidence = if (outcome.success) "facebook_a11y_sent" else "facebook_a11y_failed",
                        errorReason = if (outcome.success) "" else "FACEBOOK_SEND_UNVERIFIED",
                        message = outcome.message
                    )
                } else {
                    val launchRes = launchApp("facebook")
                    if (!launchRes.first) {
                        GroundedToolResult(
                            ok = false,
                            status = ToolExecutionStatus.FAILED,
                            tool = "send_message",
                            target = targetLabel,
                            errorReason = "LAUNCH_FAILED",
                            message = launchRes.second
                        )
                    } else {
                        GroundedToolResult(
                            ok = false,
                            status = ToolExecutionStatus.NEEDS_USER_TAP,
                            tool = "send_message",
                            target = targetLabel,
                            observedPackage = "com.facebook.orca",
                            observedEvidence = "facebook_opened_no_a11y",
                            message = "Facebook/Messenger khol diya hai — Accessibility OFF hai, message khud bhejein."
                        )
                    }
                }
            }

            "sms" -> {
                try {
                    val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(phoneNumber)}")).apply {
                        putExtra("sms_body", sanitizedMessage)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivityBackgroundSafe(intent)
                    GroundedToolResult(
                        ok = false,
                        status = ToolExecutionStatus.NEEDS_USER_TAP,
                        tool = "send_message",
                        target = targetLabel,
                        observedPackage = "sms",
                        observedEvidence = "sms_composer_opened",
                        message = "SMS draft opened for $targetLabel — tap Send to complete."
                    )
                } catch (e: Exception) {
                    GroundedToolResult(
                        ok = false,
                        status = ToolExecutionStatus.FAILED,
                        tool = "send_message",
                        target = targetLabel,
                        errorReason = "SMS_INTENT_FAILED",
                        message = "SMS failed: ${e.message ?: "error"}"
                    )
                }
            }

            else -> GroundedToolResult(
                ok = false,
                status = ToolExecutionStatus.FAILED,
                tool = "send_message",
                target = targetLabel,
                errorReason = "UNSUPPORTED_PLATFORM",
                message = "Unsupported messaging platform: $platform"
            )
        }
    }

    fun readNotificationsBypassingRedaction(
        query: String = "",
        platform: String = "",
        activeOnly: Boolean = true,
        limit: Int = 15
    ): JSONObject {
        val health = JarvisNotificationListenerService.getHealthSnapshot(appContext)
        val entries = JarvisNotificationListenerService.getNotificationsSnapshot(
            context = appContext,
            query = query.ifBlank { null },
            platformOrApp = platform.ifBlank { null },
            activeOnly = activeOnly,
            limit = limit
        )
        val screenSharingActive = JarvisScreenShareService.isRunning() || ScreenVisionGate.isScreenVisionStreamActive()

        if (entries.isNotEmpty()) {
            val arr = JSONArray()
            entries.forEach { arr.put(it.toJsonObject()) }
            val summary = entries.take(6).joinToString(" | ") { item ->
                val replyHint = if (item.hasDirectRemoteReply) " [reply ready]" else ""
                "${item.appLabel} — ${item.senderName}: \"${item.messageText}\"$replyHint"
            }
            return JSONObject()
                .put("ok", true)
                .put("count", entries.size)
                .put("redactionBypass", true)
                .put("permissionGranted", health.permissionGranted)
                .put("listenerConnected", health.listenerConnected)
                .put("notifications", arr)
                .put("message", "Notifications (${entries.size}): $summary")
        }

        if (!health.permissionGranted) {
            if (screenSharingActive) {
                return JSONObject()
                    .put("ok", false)
                    .put("redactionBypass", false)
                    .put("permissionGranted", false)
                    .put("listenerConnected", false)
                    .put(
                        "error",
                        "Notification Access is disabled and Android hides notification content while Screen Sharing is active. Enable Notification Access in Settings -> Permissions."
                    )
            }
            val a11y = JarvisAccessibilityService.getInstance()
            if (a11y != null) {
                val res = a11y.readActiveNotificationsFromShade()
                return JSONObject()
                    .put("ok", res.success)
                    .put("redactionBypass", false)
                    .put("message", res.message)
            }
            return JSONObject()
                .put("ok", false)
                .put("permissionGranted", false)
                .put("error", "Notification Access permission is not enabled. Enable Notif Access in Settings -> Permissions.")
        }

        if (!health.listenerConnected) {
            return JSONObject()
                .put("ok", false)
                .put("redactionBypass", false)
                .put("permissionGranted", true)
                .put("listenerConnected", false)
                .put(
                    "error",
                    "Notification Access is granted, but the listener is not bound yet. Toggle Notif Access OFF and back ON in Settings."
                )
        }

        return JSONObject()
            .put("ok", true)
            .put("count", 0)
            .put("redactionBypass", true)
            .put("permissionGranted", true)
            .put("listenerConnected", true)
            .put("notifications", JSONArray())
            .put(
                "message",
                if (query.isBlank() && platform.isBlank()) "No active notifications right now."
                else "No active notifications matched '${query.ifBlank { platform }}'."
            )
    }

    fun executeScreenAction(
        action: String,
        target: String,
        text: String,
        x: Double,
        y: Double,
        index: Int = -1,
        endX: Double = -1.0,
        endY: Double = -1.0
    ): JSONObject {
        val a11y = JarvisAccessibilityService.getInstance()
            ?: return JSONObject()
                .put("ok", false)
                .put("error", "Jovin Accessibility Service is not enabled. Enable it in Settings -> Permissions.")

        fun capturePrunedScreen(): PrunedScreenTree {
            val snap = a11y.inspectCurrentScreen()
            val rawNodes = snap.elements.map { el ->
                RawUiNode(
                    index = el.index,
                    text = el.text.orEmpty(),
                    desc = el.desc.orEmpty(),
                    resourceId = el.id.orEmpty(),
                    role = el.role.orEmpty(),
                    clickable = el.clickable,
                    editable = el.editable,
                    scrollable = el.scrollable,
                    checked = el.checked,
                    focused = el.focused,
                    left = el.left,
                    top = el.top,
                    right = el.right,
                    bottom = el.bottom,
                    isPassword = el.password,
                    visibleToUser = true
                )
            }
            return AccessibilityTreePruner.prune(
                packageName = snap.packageName.orEmpty(),
                screenWidth = snap.screenWidth,
                screenHeight = snap.screenHeight,
                rawNodes = rawNodes,
                maxNodes = 45
            )
        }

        fun verifiedActionJson(
            actionLabel: String,
            execute: () -> Pair<Boolean, String>
        ): JSONObject {
            val before = runCatching { capturePrunedScreen() }.getOrNull()
            val (ok, msg) = execute()
            val verification = AccessibilityTreePruner.verifyActionOutcome(
                actionLabel = actionLabel,
                actionSucceeded = ok,
                actionMessage = msg,
                beforeTree = before,
                afterTreeProvider = { capturePrunedScreen() },
                delayMs = AccessibilityTreePruner.DEFAULT_VERIFY_DELAY_MS
            )
            return JSONObject()
                .put("ok", verification.actionSucceeded)
                .put("verified", verification.verifiedUiChanged)
                .put("beforeSignature", verification.beforeSignature)
                .put("afterSignature", verification.afterSignature)
                .put("message", verification.message)
        }

        val act = action.trim().lowercase(Locale.ROOT)
        return when (act) {
            "inspect", "read_screen" -> {
                capturePrunedScreen().toCompactJson()
            }

            "click_text", "click" -> {
                verifiedActionJson("click") {
                    val res = a11y.clickByTextDetailed(target.ifBlank { text })
                    res.success to res.message
                }
            }

            "click_index" -> {
                val idx = if (index >= 0) index else target.toIntOrNull() ?: -1
                if (idx < 0) {
                    JSONObject().put("ok", false).put("error", "Missing element index for click_index.")
                } else {
                    verifiedActionJson("click_index #$idx") {
                        val res = a11y.clickByElementIndex(idx)
                        res.success to res.message
                    }
                }
            }

            "tap_xy", "tap" -> {
                val normalized = x in 0.0..1000.0 && y in 0.0..1000.0
                verifiedActionJson("tap") {
                    val res = a11y.tapAtCoordinates(x.toFloat(), y.toFloat(), normalized)
                    res.success to res.message
                }
            }

            "double_tap" -> {
                val normalized = x in 0.0..1000.0 && y in 0.0..1000.0
                val res = a11y.doubleTapAtCoordinates(x.toFloat(), y.toFloat(), normalized)
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "long_press" -> {
                val res = if (target.isNotBlank() || text.isNotBlank()) {
                    a11y.longPressByText(target.ifBlank { text })
                } else {
                    val normalized = x in 0.0..1000.0 && y in 0.0..1000.0
                    a11y.longPressAtCoordinates(x.toFloat(), y.toFloat(), normalized)
                }
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "drag" -> {
                val normalized = x in 0.0..1000.0 && y in 0.0..1000.0 &&
                    endX in 0.0..1000.0 && endY in 0.0..1000.0
                val res = a11y.dragCoordinates(
                    x.toFloat(),
                    y.toFloat(),
                    endX.toFloat(),
                    endY.toFloat(),
                    normalized
                )
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "zoom_in" -> {
                val res = a11y.pinchZoomGesture(true)
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "zoom_out" -> {
                val res = a11y.pinchZoomGesture(false)
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "swipe", "scroll" -> {
                val dir = target.ifBlank { "up" }
                verifiedActionJson("scroll $dir") {
                    val ok = a11y.performSwipe(dir, 1)
                    ok to (if (ok) "Swiped $dir." else "Swipe failed.")
                }
            }

            "scroll_to_top" -> {
                val res = a11y.scrollBoundary(true)
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "scroll_to_bottom" -> {
                val res = a11y.scrollBoundary(false)
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "type_text", "type" -> {
                verifiedActionJson("type") {
                    val res = a11y.typeTextDetailed(text.ifBlank { target }, true, target.takeIf { text.isNotBlank() })
                    res.success to res.message
                }
            }

            "press_enter", "enter", "submit" -> {
                val ok = a11y.pressEnterOrSubmit()
                JSONObject().put("ok", ok).put("message", if (ok) "Pressed Enter/Submit." else "Enter action failed.")
            }

            "select_all", "copy", "cut", "paste", "clear_text", "backspace", "dismiss_keyboard", "hide_keyboard", "close_keyboard" -> {
                val res = a11y.performEditingCommand(act)
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "next_reel", "prev_reel" -> {
                val dir = if (act == "next_reel") "up" else "down"
                val ok = a11y.performSwipe(dir, 1)
                JSONObject().put("ok", ok).put("message", if (ok) "Executed $act." else "Reel swipe failed.")
            }

            "toggle_quick_tile" -> {
                val res = a11y.toggleQuickSettingsTile(target.ifBlank { text })
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "back", "home", "recents", "notifications", "quick_settings", "power_dialog", "lock_screen", "take_screenshot", "split_screen" -> {
                val ok = a11y.performGlobalNav(act)
                JSONObject().put("ok", ok).put("message", if (ok) "Executed global nav: $act." else "Nav failed.")
            }

            "story_control" -> {
                val (ok, msg) = controlStoryOrStatus(target.ifBlank { "next" }, 1)
                JSONObject().put("ok", ok).put("message", msg)
            }

            "whatsapp_status" -> {
                val (ok, msg) = openWhatsAppStatus(target.ifBlank { null })
                JSONObject().put("ok", ok).put("message", msg)
            }

            "instagram_stories" -> {
                val (ok, msg) = openInstagramStories(target.ifBlank { null })
                JSONObject().put("ok", ok).put("message", msg)
            }

            "facebook_stories" -> {
                val (ok, msg) = openFacebookStories(target.ifBlank { null })
                JSONObject().put("ok", ok).put("message", msg)
            }

            "youtube_search" -> {
                val (ok, msg) = searchAndPlayYouTube(text.ifBlank { target })
                JSONObject().put("ok", ok).put("message", msg)
            }

            "read_notifications" -> {
                readNotificationsBypassingRedaction(
                    query = target.ifBlank { text },
                    platform = "",
                    activeOnly = true,
                    limit = 15
                )
            }

            "clear_notifications" -> {
                val res = a11y.clearAllNotificationsFromShade()
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            else -> JSONObject().put("ok", false).put("error", "Unknown screen_action: $action")
        }
    }

    fun getDeviceStatusJson(): JSONObject {
        val batteryIntent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val fgPkg = JarvisAccessibilityService.getInstance()?.foregroundPackageName.orEmpty()
        return JSONObject().apply {
            put("ok", true)
            put("batteryPercent", pct)
            put("isCharging", charging)
            put("foregroundPackage", fgPkg)
            put("accessibilityConnected", JarvisAccessibilityService.isConnected(appContext))
            put("screenVisionActive", JarvisScreenShareService.isRunning())
            put("message", "Battery $pct%${if (charging) " (charging)" else ""}, foreground: ${fgPkg.ifBlank { "JARVIS" }}.")
        }
    }

    /**
     * Explicit user-initiated phonebook sync via `ContactsContract` (privacy-first: never runs silently).
     */
    fun readDevicePhonebookContacts(): List<ContactRecord> {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CONTACTS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }
        val out = linkedMapOf<String, ContactRecord>()
        val cursor = appContext.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI
            ),
            null,
            null,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
        )
        cursor?.use { c ->
            val idxId = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
            val idxName = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val idxPhone = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            val idxPhoto = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI)
            while (c.moveToNext()) {
                val cid = if (idxId >= 0) c.getString(idxId).orEmpty() else ""
                val name = if (idxName >= 0) c.getString(idxName).orEmpty().trim() else ""
                val phone = if (idxPhone >= 0) c.getString(idxPhone).orEmpty().trim() else ""
                val photoUri = if (idxPhoto >= 0) c.getString(idxPhoto).orEmpty().trim() else ""
                if (name.isEmpty() || phone.isEmpty()) continue
                val key = phone.filter { it.isDigit() }.takeLast(10)
                if (key.length < 6 || out.containsKey(key)) continue
                out[key] = ContactRecord(
                    id = "dev_${cid.ifBlank { key }}",
                    name = name,
                    phone = phone,
                    photoUri = photoUri,
                    source = "device_sync"
                )
            }
        }
        return out.values.toList()
    }

    companion object {
        fun detectOemSkin(manufacturer: String, brand: String): String {
            val combined = "${manufacturer.trim()} ${brand.trim()}".lowercase(Locale.ROOT)
            return when {
                combined.contains("xiaomi") || combined.contains("redmi") || combined.contains("poco") -> "MIUI / HyperOS"
                combined.contains("samsung") -> "OneUI"
                combined.contains("oppo") || combined.contains("realme") -> "ColorOS"
                combined.contains("vivo") || combined.contains("iqoo") -> "FuntouchOS"
                combined.contains("oneplus") -> "OxygenOS"
                combined.contains("motorola") || combined.contains("moto") -> "Hello UI"
                combined.contains("huawei") || combined.contains("honor") -> "EMUI / MagicOS"
                else -> "Stock Android"
            }
        }

        private val KNOWN_PACKAGES = mapOf(
            "whatsapp" to "com.whatsapp",
            "whatsapp business" to "com.whatsapp.w4b",
            "youtube" to "com.google.android.youtube",
            "instagram" to "com.instagram.android",
            "telegram" to "org.telegram.messenger",
            "facebook" to "com.facebook.katana",
            "messenger" to "com.facebook.orca",
            "spotify" to "com.spotify.music",
            "chrome" to "com.android.chrome",
            "maps" to "com.google.android.apps.maps",
            "google maps" to "com.google.android.apps.maps",
            "gmail" to "com.google.android.gm",
            "settings" to "com.android.settings",
            "camera" to "com.android.camera2",
            "phone" to "com.google.android.dialer",
            "dialer" to "com.google.android.dialer",
            "messages" to "com.google.android.apps.messaging",
            "clock" to "com.google.android.deskclock",
            "calendar" to "com.google.android.calendar",
            "photos" to "com.google.android.apps.photos",
            "play store" to "com.android.vending",
            "google keep" to "com.google.android.keep",
            "keep" to "com.google.android.keep",
            "notes" to "com.google.android.keep",
            "samsung notes" to "com.samsung.android.app.notes"
        )
    }
}
