package com.jarvis.assistant.autopilot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager

/**
 * Boot & Telephony Watchdog Receiver registered in AndroidManifest.xml.
 * Ensures JARVIS Autonomous Engine resumes after device reboot, app update, or incoming ring broadcast.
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

        if (action == TelephonyManager.ACTION_PHONE_STATE_CHANGED) {
            val stateStr = safeIntent.getStringExtra(TelephonyManager.EXTRA_STATE)
            @Suppress("DEPRECATION")
            val incomingNumber = safeIntent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
            val callManager = JarvisCallManager.getInstance(appCtx)
            when (stateStr) {
                TelephonyManager.EXTRA_STATE_RINGING -> {
                    JarvisAutonomousCallService.ensureRunning(appCtx)
                    callManager.onCallStateChanged(TelephonyManager.CALL_STATE_RINGING, incomingNumber)
                }
                TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                    callManager.onCallStateChanged(TelephonyManager.CALL_STATE_OFFHOOK, incomingNumber)
                }
                TelephonyManager.EXTRA_STATE_IDLE -> {
                    callManager.onCallStateChanged(TelephonyManager.CALL_STATE_IDLE, incomingNumber)
                }
            }
        }
    }
}
