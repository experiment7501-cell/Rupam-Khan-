package com.jarvis.assistant.autoreply

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.jarvis.assistant.automation.AccessibilityHealthState
import com.jarvis.assistant.automation.AccessibilityServiceHealth
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class OemPermissionCheckItem(
    val key: String,
    val title: String,
    val granted: Boolean,
    val description: String
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("key", key)
            put("title", title)
            put("granted", granted)
            put("description", description)
        }
    }
}

data class OemCompatibilityReport(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val sdkInt: Int,
    val oemFamily: String,
    val guidanceSummary: String,
    val allCriticalReady: Boolean,
    val checks: List<OemPermissionCheckItem>,
    val notificationListenerPermissionGranted: Boolean = false,
    val isNotificationListenerBound: Boolean = false
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("manufacturer", manufacturer)
            put("brand", brand)
            put("model", model)
            put("sdkInt", sdkInt)
            put("oemFamily", oemFamily)
            put("guidanceSummary", guidanceSummary)
            put("allCriticalReady", allCriticalReady)
            put("notificationListenerPermissionGranted", notificationListenerPermissionGranted)
            put("isNotificationListenerBound", isNotificationListenerBound)
            val arr = JSONArray()
            checks.forEach { arr.put(it.toJsonObject()) }
            put("checks", arr)
        }
    }
}

/**
 * Universal Android 10 to Android 16+ Cross-OEM Compatibility & Deep-Link Router.
 * Handles Stock Android/Motorola, Samsung One UI, Xiaomi/HyperOS, Realme UI, Oppo ColorOS,
 * Vivo FuntouchOS, and OnePlus OxygenOS without any third-party helper apps.
 */
object OemCompatibilityWizard {

    private fun resolveOemFamilyAndGuidance(): Pair<String, String> {
        val manufacturer = Build.MANUFACTURER ?: "Generic"
        val brand = Build.BRAND ?: manufacturer
        val lowerMfg = "$manufacturer $brand".lowercase(Locale.ROOT)
        return when {
            lowerMfg.contains("xiaomi") || lowerMfg.contains("redmi") || lowerMfg.contains("poco") ->
                "XIAOMI_HYPEROS" to "Xiaomi/HyperOS detected: Enable Background Autostart, set Battery Saver to 'No Restrictions', and grant 'Display pop-up windows while running in the background'."

            lowerMfg.contains("samsung") ->
                "SAMSUNG_ONEUI" to "Samsung One UI detected: Set Battery usage to 'Unrestricted' and add JARVIS to 'Never auto sleeping apps' in Device Care."

            lowerMfg.contains("oppo") ->
                "OPPO_COLOROS" to "Oppo ColorOS detected: Enable 'Allow Auto-launch' and 'Allow Background Activity' in App Management -> Battery Usage."

            lowerMfg.contains("realme") ->
                "REALME_UI" to "Realme UI detected: Enable 'Auto-launch' and 'Allow foreground & background activity' under App Battery Management."

            lowerMfg.contains("vivo") || lowerMfg.contains("iqoo") ->
                "VIVO_FUNTOUCHOS" to "Vivo FuntouchOS detected: Enable 'Autostart' and 'High Background Power Consumption' in iManager -> App Manager."

            lowerMfg.contains("oneplus") ->
                "ONEPLUS_OXYGENOS" to "OnePlus OxygenOS detected: Set Battery Optimization to 'Don't optimize' and enable 'Allow background activity'."

            lowerMfg.contains("motorola") || lowerMfg.contains("moto") ->
                "MOTOROLA_HELLO_UI" to "Motorola Hello UI detected: Set App Battery Usage to 'Unrestricted', allow restricted settings if sideloaded, and keep Accessibility & Notification Listener enabled."

            else ->
                "ANDROID_STOCK" to "Android detected: Set App Battery Usage to 'Unrestricted' and keep Accessibility & Notification Listener enabled."
        }
    }

    @JvmStatic
    fun defaultReportPlaceholder(): OemCompatibilityReport {
        val manufacturer = Build.MANUFACTURER ?: "Generic"
        val brand = Build.BRAND ?: manufacturer
        val model = Build.MODEL ?: "Android"
        val (oemFamily, guidance) = resolveOemFamilyAndGuidance()
        return OemCompatibilityReport(
            manufacturer = manufacturer,
            brand = brand,
            model = model,
            sdkInt = Build.VERSION.SDK_INT,
            oemFamily = oemFamily,
            guidanceSummary = guidance,
            allCriticalReady = false,
            checks = emptyList()
        )
    }

    @JvmStatic
    fun inspectDeviceCompatibility(context: Context): OemCompatibilityReport {
        val appCtx = context.applicationContext
        val manufacturer = Build.MANUFACTURER ?: "Generic"
        val brand = Build.BRAND ?: manufacturer
        val model = Build.MODEL ?: "Android"
        val sdkInt = Build.VERSION.SDK_INT
        val (oemFamily, guidance) = resolveOemFamilyAndGuidance()

        val voiceAndDialGranted = hasPermission(appCtx, Manifest.permission.CALL_PHONE) &&
            hasPermission(appCtx, Manifest.permission.RECORD_AUDIO)

        val contactsGranted = hasPermission(appCtx, Manifest.permission.READ_CONTACTS)

        val notificationsGranted = if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(appCtx, Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }

        val accessibilityEnabled = isAccessibilityServiceEnabled(appCtx)
        val notificationListenerPermGranted = isNotificationListenerPermissionGranted(appCtx)
        val notificationListenerBound = JarvisNotificationListenerService.isNotificationListenerBound()
        if (notificationListenerPermGranted && !notificationListenerBound) {
            JarvisNotificationListenerService.requestRebindIfPermitted(appCtx)
        }
        val notificationListenerReady = notificationListenerPermGranted && notificationListenerBound
        val batteryUnrestricted = isIgnoringBatteryOptimizations(appCtx)
        val overlayGranted = Settings.canDrawOverlays(appCtx)

        val nlsDescription = when {
            notificationListenerReady ->
                "Binder live & actively monitoring incoming chat messages"
            notificationListenerPermGranted ->
                "Permission granted, but Android detached the binder (common after APK update). Tap Fix or Rebind."
            else ->
                "Monitors incoming chat messages and filters out story likes/emoji reactions"
        }

        val checks = listOf(
            OemPermissionCheckItem(
                key = "voice_and_dial",
                title = "Microphone & Direct Dialing",
                granted = voiceAndDialGranted,
                description = "Supports Gemini Live voice sessions and direct outbound dialing via Android Phone"
            ),
            OemPermissionCheckItem(
                key = "contacts_lookup",
                title = "Contacts Lookup",
                granted = contactsGranted,
                description = "Resolves contact names and nicknames for direct voice dialing and messaging"
            ),
            OemPermissionCheckItem(
                key = "accessibility_service",
                title = "JARVIS Accessibility Service (Messaging Automation)",
                granted = accessibilityEnabled,
                description = "Automates WhatsApp, Telegram, and Instagram message flows and screen vision"
            ),
            OemPermissionCheckItem(
                key = "notification_listener",
                title = "Notification Listener (Messaging Auto-Reply)",
                granted = notificationListenerReady,
                description = nlsDescription
            ),
            OemPermissionCheckItem(
                key = "battery_unrestricted",
                title = "Unrestricted Battery & OEM Auto-Start",
                granted = batteryUnrestricted,
                description = "Prevents OEM battery killers from interrupting background Message Auto-Reply"
            ),
            OemPermissionCheckItem(
                key = "overlay_and_notifications",
                title = "HUD Overlay & Foreground Notifications",
                granted = overlayGranted && notificationsGranted,
                description = "Displays live Voice Override & Auto-Reply notification status"
            )
        )

        val allCritical = voiceAndDialGranted && accessibilityEnabled && notificationListenerReady && batteryUnrestricted

        return OemCompatibilityReport(
            manufacturer = manufacturer,
            brand = brand,
            model = model,
            sdkInt = sdkInt,
            oemFamily = oemFamily,
            guidanceSummary = guidance,
            allCriticalReady = allCritical,
            checks = checks,
            notificationListenerPermissionGranted = notificationListenerPermGranted,
            isNotificationListenerBound = notificationListenerBound
        )
    }

    @JvmStatic
    fun openOemScreenByKey(context: Context, screenKey: String): Boolean {
        return when (screenKey.trim().lowercase(Locale.ROOT)) {
            "autostart", "oem_autostart" -> openVendorAutoStartSettings(context)
            "notification_listener", "notifications" -> openNotificationListenerSettings(context)
            "accessibility", "accessibility_service" -> openAccessibilitySettings(context)
            "battery", "battery_unrestricted" -> openBatteryUnrestrictedSettings(context)
            "overlay", "overlay_and_notifications" -> openOverlayPermissionSettings(context)
            else -> openAppDetailsSettings(context)
        }
    }

    @JvmStatic
    fun openVendorAutoStartSettings(context: Context): Boolean {
        val pkg = context.packageName
        val vendorIntents = listOf(
            // Xiaomi MIUI / HyperOS AutoStart & PermEditor
            Intent().setComponent(
                ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"
                )
            ),
            Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                setClassName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.permissions.PermissionsEditorActivity"
                )
                putExtra("extra_pkgname", pkg)
            },
            // Samsung One UI Device Care Battery
            Intent().setComponent(
                ComponentName(
                    "com.samsung.android.lool",
                    "com.samsung.android.sm.battery.ui.BatteryActivity"
                )
            ),
            // Oppo ColorOS & Realme UI Startup Manager
            Intent().setComponent(
                ComponentName(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.permission.startup.StartupAppListActivity"
                )
            ),
            Intent().setComponent(
                ComponentName(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.startupapp.StartupAppListActivity"
                )
            ),
            // Vivo FuntouchOS Background Startup
            Intent().setComponent(
                ComponentName(
                    "com.iqoo.secure",
                    "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"
                )
            ),
            Intent().setComponent(
                ComponentName(
                    "com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
                )
            ),
            // OnePlus OxygenOS
            Intent().setComponent(
                ComponentName(
                    "com.oneplus.security",
                    "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"
                )
            )
        )

        for (candidate in vendorIntents) {
            if (tryStartIntent(context, candidate)) {
                return true
            }
        }
        return openBatteryUnrestrictedSettings(context)
    }

    @JvmStatic
    fun openNotificationListenerSettings(context: Context): Boolean {
        if (!JarvisNotificationListenerService.isNotificationListenerBound()) {
            JarvisNotificationListenerService.requestRebindIfPermitted(context)
        }
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        return tryStartIntent(context, intent) || openAppDetailsSettings(context)
    }

    @JvmStatic
    fun openAccessibilitySettings(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        return tryStartIntent(context, intent) || openAppDetailsSettings(context)
    }

    @JvmStatic
    fun openBatteryUnrestrictedSettings(context: Context): Boolean {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val directRequest = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri)
        if (tryStartIntent(context, directRequest)) return true

        val listIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        return tryStartIntent(context, listIntent) || openAppDetailsSettings(context)
    }

    @JvmStatic
    fun openOverlayPermissionSettings(context: Context): Boolean {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri)
        return tryStartIntent(context, intent) || openAppDetailsSettings(context)
    }

    @JvmStatic
    fun openAppDetailsSettings(context: Context): Boolean {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
        return tryStartIntent(context, intent)
    }

    private fun tryStartIntent(context: Context, intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun hasPermission(context: Context, permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun isAccessibilityServiceEnabled(context: Context): Boolean {
        return AccessibilityServiceHealth.inspectHealthState(context) == AccessibilityHealthState.ACTIVE
    }

    private fun isNotificationListenerPermissionGranted(context: Context): Boolean {
        return JarvisNotificationListenerService.isPermissionGranted(context) ||
            JarvisNotificationListenerService.isNotificationListenerBound()
    }

    private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        } catch (_: Exception) {
            false
        }
    }

}
