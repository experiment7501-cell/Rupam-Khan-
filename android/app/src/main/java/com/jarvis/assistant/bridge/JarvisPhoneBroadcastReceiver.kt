package com.jarvis.assistant.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Fallback BroadcastReceiver for Dual-Layer IPC Reliability with **JARVIS Phone** (`com.rupam.jarvis.phone`).
 * Listens for:
 * - `com.rupam.jarvis.phone.EVENT_CALL_STATE`
 * - `com.rupam.jarvis.phone.EVENT_RECORDING_SAVED`
 * to wake up JARVIS AI Assistant immediately if Android paused the bound AIDL service.
 */
class JarvisPhoneBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val appCtx = context?.applicationContext ?: return
        val safeIntent = intent ?: return
        val action = safeIntent.action ?: return

        val bridgeClient = JarvisPhoneBridgeClient.getInstance(appCtx)
        when (action) {
            JarvisPhoneBridgeClient.EVENT_CALL_STATE -> {
                val callId = safeIntent.getStringExtra("callId")
                    ?: safeIntent.getStringExtra("id")
                    ?: "call_${System.currentTimeMillis()}"
                val state = safeIntent.getStringExtra("state") ?: ""
                val phoneNumber = safeIntent.getStringExtra("phoneNumber")
                    ?: safeIntent.getStringExtra("number")
                    ?: ""
                val contactName = safeIntent.getStringExtra("contactName")
                    ?: safeIntent.getStringExtra("callerName")
                    ?: ""
                val simSlot = safeIntent.getIntExtra("simSlot", -1)

                if (state.isNotEmpty() && !bridgeClient.isConnected()) {
                    bridgeClient.onFallbackBroadcastCallState(
                        callId = callId,
                        state = state,
                        phoneNumber = phoneNumber,
                        contactName = contactName,
                        simSlot = simSlot
                    )
                } else {
                    bridgeClient.ensureBound(forceReconnect = false)
                }
            }

            JarvisPhoneBridgeClient.EVENT_RECORDING_SAVED -> {
                val recordingJson = safeIntent.getStringExtra("recordingJson")
                    ?: safeIntent.getStringExtra("recording")
                    ?: ""
                bridgeClient.ensureBound(forceReconnect = false)
                if (recordingJson.isNotBlank()) {
                    bridgeClient.handleBridgeRecordingSavedJson(recordingJson)
                }
            }
        }
    }
}
