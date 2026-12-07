package com.jarvis.assistant.autopilot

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
    val defaultPhoneRoleHeld: Boolean = false,
    val callScreeningRoleHeld: Boolean = false,
    val checks: List<OemPermissionCheckItem>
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
            put("defaultPhoneRoleHeld", defaultPhoneRoleHeld)
            put("callScreeningRoleHeld", callScreeningRoleHeld)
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

    @JvmStatic
    fun inspectDeviceCompatibility(context: Context): OemCompatibilityReport {
        val appCtx = context.applicationContext
        val manufacturer = Build.MANUFACTURER ?: "Generic"
        val brand = Build.BRAND ?: manufacturer
        val model = Build.MODEL ?: "Android"
        val sdkInt = Build.VERSION.SDK_INT
        val lowerMfg = "$manufacturer $brand".lowercase(Locale.ROOT)

        val (oemFamily, guidance) = when {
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

            else ->
                "STOCK_MOTOROLA" to "Stock Android / Motorola detected: Set App Battery Usage to 'Unrestricted' and keep Accessibility & Notification Listener enabled."
        }

        val phonePermsGranted = hasPermission(appCtx, Manifest.permission.READ_PHONE_STATE) &&
            hasPermission(appCtx, Manifest.permission.ANSWER_PHONE_CALLS) &&
            hasPermission(appCtx, Manifest.permission.CALL_PHONE) &&
            hasPermission(appCtx, Manifest.permission.RECORD_AUDIO)

        val contactsGranted = hasPermission(appCtx, Manifest.permission.READ_CONTACTS) &&
            hasPermission(appCtx, Manifest.permission.READ_CALL_LOG)

        val notificationsGranted = if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(appCtx, Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }

        val accessibilityEnabled = isAccessibilityServiceEnabled(appCtx)
        val notificationListenerEnabled = isNotificationListenerEnabled(appCtx)
        val batteryUnrestricted = isIgnoringBatteryOptimizations(appCtx)
        val overlayGranted = Settings.canDrawOverlays(appCtx)
        val dialerRoleHeld = JarvisConnectionService.isDialerRoleHeld(appCtx)
        val screeningRoleHeld = JarvisConnectionService.isCallScreeningRoleHeld(appCtx)

        val checks = listOf(
            OemPermissionCheckItem(
                key = "default_phone_role",
                title = "Default Phone App (Recommended)",
                granted = dialerRoleHeld,
                description = "Unlocks OS-level incoming auto-answer, instant pickup detection, loud speakerphone routing, and guaranteed call disconnect"
            ),
            OemPermissionCheckItem(
                key = "call_screening_role",
                title = "Caller ID & Call Screening Role",
                granted = screeningRoleHeld,
                description = "Pre-resolves caller telecom circle and language before the first ring"
            ),
            OemPermissionCheckItem(
                key = "phone_and_audio",
                title = "Phone Calls, Outgoing Dialing & Microphone Recording",
                granted = phonePermsGranted,
                description = "Places outgoing calls, answers ringing calls, and captures live call audio"
            ),
            OemPermissionCheckItem(
                key = "contacts_and_call_log",
                title = "Caller Name Lookup & Call Log",
                granted = contactsGranted,
                description = "Resolves caller names for personalized return audio briefings"
            ),
            OemPermissionCheckItem(
                key = "accessibility_service",
                title = "JARVIS Accessibility Service (Auto-Scroll & Dialer Fallback)",
                granted = accessibilityEnabled,
                description = "Reads stock dialer timer and controls lockscreen fallback when Default Phone role is off"
            ),
            OemPermissionCheckItem(
                key = "notification_listener",
                title = "Notification Listener (Messages & Call Alerts)",
                granted = notificationListenerEnabled,
                description = "Monitors incoming chats and detects ongoing call chronometer alerts"
            ),
            OemPermissionCheckItem(
                key = "battery_unrestricted",
                title = "Unrestricted Battery & OEM Auto-Start",
                granted = batteryUnrestricted,
                description = "Prevents OEM battery killers from stopping background call monitoring"
            ),
            OemPermissionCheckItem(
                key = "overlay_and_notifications",
                title = "HUD Overlay & Foreground Notifications",
                granted = overlayGranted && notificationsGranted,
                description = "Displays live Voice Override & Ring Countdown status"
            )
        )

        val allCritical = phonePermsGranted && accessibilityEnabled && notificationListenerEnabled && batteryUnrestricted

        return OemCompatibilityReport(
            manufacturer = manufacturer,
            brand = brand,
            model = model,
            sdkInt = sdkInt,
            oemFamily = oemFamily,
            guidanceSummary = guidance,
            allCriticalReady = allCritical,
            defaultPhoneRoleHeld = dialerRoleHeld,
            callScreeningRoleHeld = screeningRoleHeld,
            checks = checks
        )
    }

    @JvmStatic
    fun openOemScreenByKey(context: Context, screenKey: String): Boolean {
        return when (screenKey.trim().lowercase(Locale.ROOT)) {
            "default_phone_role", "dialer_role", "dialer" -> openDefaultPhoneRoleRequest(context)
            "call_screening_role", "screening_role", "call_screening" -> openCallScreeningRoleRequest(context)
            "autostart", "oem_autostart" -> openVendorAutoStartSettings(context)
            "notification_listener", "notifications" -> openNotificationListenerSettings(context)
            "accessibility", "accessibility_service" -> openAccessibilitySettings(context)
            "battery", "battery_unrestricted" -> openBatteryUnrestrictedSettings(context)
            "overlay", "overlay_and_notifications" -> openOverlayPermissionSettings(context)
            else -> openAppDetailsSettings(context)
        }
    }

    @JvmStatic
    fun openDefaultPhoneRoleRequest(context: Context): Boolean {
        if (context is Activity) {
            if (JarvisConnectionService.requestDialerRoleIfNeeded(context)) {
                return true
            }
        }
        val intent = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        return tryStartIntent(context, intent) || openAppDetailsSettings(context)
    }

    @JvmStatic
    fun openCallScreeningRoleRequest(context: Context): Boolean {
        if (context is Activity) {
            if (JarvisConnectionService.requestCallScreeningRoleIfNeeded(context)) {
                return true
            }
        }
        val intent = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        return tryStartIntent(context, intent) || openAppDetailsSettings(context)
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
        return try {
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: ""
            enabledServices.contains(context.packageName, ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    private fun isNotificationListenerEnabled(context: Context): Boolean {
        return try {
            val enabledListeners = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: ""
            enabledListeners.contains(context.packageName, ignoreCase = true) ||
                JarvisNotificationListenerService.isConnected()
        } catch (_: Exception) {
            JarvisNotificationListenerService.isConnected()
        }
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
