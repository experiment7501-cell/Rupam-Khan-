package com.jarvis.assistant.automation

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.JarvisScreenShareService
import com.jarvis.assistant.autopilot.JarvisCallManager
import com.jarvis.assistant.autopilot.JarvisNotificationListenerService
import com.jarvis.assistant.bridge.JarvisPhoneBridgeClient
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.DevicePermissionsHealth
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

/**
 * Pure-Kotlin Zero-Hop Native Android Device Controller replacing Capacitor's Java bridge.
 * Directly invokes Android OS APIs, `JarvisAccessibilityService`, `JarvisPhoneBridgeClient`,
 * `JarvisCallManager`, and `ContactsContract`.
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
            accessibilityEnabled = JarvisAccessibilityService.isConnected(appContext),
            notificationListenerEnabled = JarvisNotificationListenerService.isConnected(),
            overlayAllowed = Settings.canDrawOverlays(appContext),
            writeSettingsAllowed = Settings.System.canWrite(appContext),
            batteryOptimizationIgnored = pm?.isIgnoringBatteryOptimizations(appContext.packageName) ?: false,
            dndPolicyAccess = nm?.isNotificationPolicyAccessGranted ?: false,
            screenShareRunning = JarvisScreenShareService.isRunning(),
            oemSkin = detectOemSkin(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty())
        )
    }

    fun openAndroidSettingsScreen(target: String) {
        if (target == "oem_autostart") {
            openOemAutostartSettings()
            return
        }
        val intent = when (target) {
            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "notification_listener" -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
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
        // Safe fallback to Battery Optimization / App Info settings
        val fallback = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${appContext.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { appContext.startActivity(fallback) }
    }

    fun launchApp(appNameOrPackage: String): Pair<Boolean, String> {
        val clean = appNameOrPackage.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return false to "Please specify an app name."

        val pm = appContext.packageManager
        val knownPkg = KNOWN_PACKAGES[clean]
            ?: KNOWN_PACKAGES.entries.firstOrNull { clean.contains(it.key) }?.value

        val targetPkg = knownPkg ?: resolveInstalledPackageByLabel(clean) ?: clean
        val launchIntent = pm.getLaunchIntentForPackage(targetPkg)
            ?: return false to "Could not find installed app '$appNameOrPackage'."

        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            appContext.startActivity(launchIntent)
            true to "Opened $appNameOrPackage."
        } catch (e: Exception) {
            false to "Failed to launch $appNameOrPackage: ${e.message ?: "error"}"
        }
    }

    private fun resolveInstalledPackageByLabel(queryLower: String): String? {
        return try {
            val pm = appContext.packageManager
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val apps = pm.queryIntentActivities(mainIntent, 0)
            apps.firstOrNull {
                val label = it.loadLabel(pm)?.toString()?.lowercase(Locale.ROOT).orEmpty()
                label == queryLower || label.contains(queryLower)
            }?.activityInfo?.packageName
        } catch (_: Exception) {
            null
        }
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
        val target = ((clamped / 100f) * max).toInt().coerceIn(0, max)
        return try {
            am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
            true to "Set ${streamName.ifBlank { "media" }} volume to $clamped%."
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

        // 1. Prefer JARVIS Phone companion bridge if connected
        val bridge = JarvisPhoneBridgeClient.getInstance(appContext)
        if (bridge.isCompanionAppInstalled()) {
            val outcome = bridge.placeCallWithResult(clean, simSlot)
            if (outcome.placed) {
                return true to "Placing call to $clean via JARVIS Phone (SIM $simSlot)."
            }
        }

        // 2. Fallback to JarvisCallManager or native ACTION_CALL / ACTION_DIAL
        val placedViaManager = JarvisCallManager.getInstance(appContext)
            .placeCallViaBridgeOrFallback(clean, simSlot)
        if (placedViaManager) {
            return true to "Calling $clean now."
        }

        return try {
            val hasCallPerm = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.CALL_PHONE
            ) == PackageManager.PERMISSION_GRANTED
            val intent = Intent(if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL).apply {
                data = Uri.parse("tel:${Uri.encode(clean)}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            true to if (hasCallPerm) "Calling $clean." else "Opened dialer with $clean."
        } catch (e: Exception) {
            false to "Call failed: ${e.message ?: "error"}"
        }
    }

    fun sendPlatformMessage(
        platform: String,
        recipientName: String,
        phoneNumber: String,
        message: String
    ): Pair<Boolean, String> {
        val cleanPlatform = platform.trim().lowercase(Locale.ROOT)
        val a11y = JarvisAccessibilityService.getInstance()

        return when (cleanPlatform) {
            "whatsapp", "wa" -> {
                val digits = phoneNumber.filter { it.isDigit() }
                val intlDigits = when {
                    digits.length == 10 -> "91$digits"
                    else -> digits
                }
                if (a11y != null) {
                    JarvisAccessibilityService.armWhatsAppAutoSend(message, recipientName)
                }
                try {
                    val encoded = URLEncoder.encode(message, "UTF-8")
                    val uri = if (intlDigits.length >= 10) {
                        Uri.parse("https://api.whatsapp.com/send?phone=$intlDigits&text=$encoded")
                    } else {
                        Uri.parse("https://api.whatsapp.com/send?text=$encoded")
                    }
                    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                        setPackage("com.whatsapp")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    appContext.startActivity(intent)
                    true to "WhatsApp armed & opened for ${recipientName.ifBlank { phoneNumber }}."
                } catch (_: Exception) {
                    launchApp("whatsapp")
                }
            }

            "telegram", "tg" -> {
                if (a11y != null) {
                    val cleanRecipient = recipientName.trim()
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
                                appContext.startActivity(intent)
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
                            appContext.startActivity(intent)
                            true
                        }.getOrDefault(false)
                    }

                    if (!launchedDirectResolve) {
                        val launchRes = launchApp("telegram")
                        if (!launchRes.first) {
                            return launchRes
                        }
                    }

                    val extraCandidates = listOfNotNull(cleanPhone.takeIf { it.isNotEmpty() })
                    val outcome = a11y.sendTelegramVerified(
                        /* rawRecipient = */ cleanRecipient,
                        /* extraCandidates = */ extraCandidates,
                        /* message = */ message,
                        /* autoSend = */ true,
                        /* isPhoneLookup = */ launchedDirectResolve && hasDirectPhone,
                        /* isExplicitHandle = */ launchedDirectResolve && isExplicitHandle
                    )
                    outcome.success to outcome.message
                } else {
                    launchApp("telegram")
                }
            }

            "instagram", "ig", "insta" -> {
                if (a11y != null) {
                    JarvisAccessibilityService.armInstagramAutoSend(message, recipientName)
                }
                launchApp("instagram").let { (ok, msg) ->
                    ok to if (ok) "Instagram opened & armed for $recipientName." else msg
                }
            }

            "facebook", "fb", "messenger" -> {
                if (a11y != null) {
                    val launchRes = launchApp("facebook")
                    if (!launchRes.first) {
                        return launchRes
                    }
                    val cleanPhone = phoneNumber.trim()
                    val extraCandidates = listOfNotNull(cleanPhone.takeIf { it.isNotEmpty() })
                    val outcome = a11y.sendFacebookVerified(
                        /* rawRecipient = */ recipientName.trim(),
                        /* extraCandidates = */ extraCandidates,
                        /* message = */ message,
                        /* autoSend = */ true
                    )
                    outcome.success to outcome.message
                } else {
                    launchApp("facebook")
                }
            }

            "sms" -> {
                try {
                    val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(phoneNumber)}")).apply {
                        putExtra("sms_body", message)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    appContext.startActivity(intent)
                    true to "SMS composer opened for ${recipientName.ifBlank { phoneNumber }}."
                } catch (e: Exception) {
                    false to "SMS failed: ${e.message ?: "error"}"
                }
            }

            else -> false to "Unsupported messaging platform: $platform"
        }
    }

    fun executeScreenAction(
        action: String,
        target: String,
        text: String,
        x: Double,
        y: Double
    ): JSONObject {
        val a11y = JarvisAccessibilityService.getInstance()
            ?: return JSONObject()
                .put("ok", false)
                .put("error", "JARVIS Accessibility Service is not enabled. Enable it in Settings -> Permissions.")

        val act = action.trim().lowercase(Locale.ROOT)
        return when (act) {
            "inspect", "read_screen" -> {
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
                        bottom = el.bottom
                    )
                }
                AccessibilityTreePruner.prune(
                    packageName = snap.packageName.orEmpty(),
                    screenWidth = snap.screenWidth,
                    screenHeight = snap.screenHeight,
                    rawNodes = rawNodes,
                    maxNodes = 45
                ).toCompactJson()
            }

            "click_text", "click" -> {
                val res = a11y.clickByTextDetailed(target.ifBlank { text })
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "tap_xy", "tap" -> {
                val normalized = x in 0.0..1000.0 && y in 0.0..1000.0
                val res = a11y.tapAtCoordinates(x.toFloat(), y.toFloat(), normalized)
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "swipe", "scroll" -> {
                val ok = a11y.performSwipe(target.ifBlank { "up" }, 1)
                JSONObject().put("ok", ok).put("message", if (ok) "Swiped ${target.ifBlank { "up" }}." else "Swipe failed.")
            }

            "type_text", "type" -> {
                val res = a11y.typeTextDetailed(text.ifBlank { target }, true, target.takeIf { text.isNotBlank() })
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "back", "home", "recents", "notifications", "quick_settings" -> {
                val ok = a11y.performGlobalNav(act)
                JSONObject().put("ok", ok).put("message", if (ok) "Executed global nav: $act." else "Nav failed.")
            }

            "story_control" -> {
                val res = a11y.controlStoryOrStatus(target.ifBlank { "next" }, 1)
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "whatsapp_status" -> {
                val res = a11y.openWhatsAppStatus(target.ifBlank { null })
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "instagram_stories" -> {
                val res = a11y.openInstagramStories(target.ifBlank { null })
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "facebook_stories" -> {
                val res = a11y.openFacebookStories(target.ifBlank { null })
                JSONObject().put("ok", res.success).put("message", res.message)
            }

            "youtube_search" -> {
                JarvisAccessibilityService.armYouTubeAutoPlay()
                val ok = a11y.searchOnScreen(text.ifBlank { target })
                JSONObject().put("ok", ok).put("message", if (ok) "Searched YouTube for ${text.ifBlank { target }}." else "YouTube search failed.")
            }

            "read_notifications" -> {
                val res = a11y.readActiveNotificationsFromShade()
                JSONObject().put("ok", res.success).put("message", res.message)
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
            "phone" to "com.rupam.jarvis.phone",
            "jarvis phone" to "com.rupam.jarvis.phone",
            "dialer" to "com.rupam.jarvis.phone",
            "messages" to "com.google.android.apps.messaging",
            "clock" to "com.google.android.deskclock",
            "calendar" to "com.google.android.calendar",
            "photos" to "com.google.android.apps.photos",
            "play store" to "com.android.vending"
        )
    }
}
