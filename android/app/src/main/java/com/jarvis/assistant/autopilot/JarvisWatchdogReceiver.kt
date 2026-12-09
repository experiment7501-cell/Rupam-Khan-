package com.jarvis.assistant.autopilot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Boot & Watchdog Receiver registered in AndroidManifest.xml.
 * Ensures JARVIS Message Auto-Pilot Engine resumes after device reboot or app update.
 */
class JarvisWatchdogReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val appCtx = context?.applicationContext ?: return
        val safeIntent = intent ?: return
        val action = safeIntent.action ?: ""

        val isBootOrReplace = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ServiceHealthMonitor.schedulePeriodicWatchdog(
            context = appCtx,
            allowImmediateFgsStart = !isBootOrReplace
        )
    }
}
