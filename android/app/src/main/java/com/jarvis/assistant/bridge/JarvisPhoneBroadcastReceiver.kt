package com.jarvis.assistant.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.jarvis.assistant.autopilot.UserConfigRepository
import com.jarvis.assistant.autopilot.UserPersonalizationConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Fallback BroadcastReceiver for Dual-Layer IPC Reliability with **Jarvis-Dialer / JARVIS Phone** (`com.rupam.jarvis.phone`).
 * Listens for:
 * - `com.rupam.jarvis.bridge.ACTION_AI_EVENT` (`ON_INCOMING_CALL`, `ON_CALL_STATE_CHANGED`,
 *   `ON_AI_HANDOVER_REQUESTED`, `ON_USER_MANUAL_TAKEOVER`, `ON_RECORDING_COMPLETED`)
 * - `com.rupam.jarvis.bridge.ACTION_DISCOVER_PHONE_BRIDGE` (Discovery beacon from Jarvis-Dialer)
 * - `com.rupam.jarvis.phone.EVENT_CALL_STATE`
 * - `com.rupam.jarvis.phone.EVENT_RECORDING_SAVED`
 * to wake up JARVIS AI Assistant immediately if Android paused the bound AIDL service.
 *
 * Hardened for Android 14–15+ background restrictions using `goAsync()` and optional pairing token verification.
 */
class JarvisPhoneBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val appCtx = context?.applicationContext ?: return
        val safeIntent = intent ?: return
        val action = safeIntent.action ?: return

        // Validate optional pairing token if included in broadcast intent extras
        val incomingToken = (safeIntent.getStringExtra("pairingToken")
            ?: safeIntent.getStringExtra("token")
            ?: "").trim()
        if (incomingToken.isNotEmpty()) {
            val expectedToken = UserConfigRepository.getInstance(appCtx)
                .currentConfig
                .pairingToken
                .trim()
                .ifEmpty { UserPersonalizationConfig.DEFAULT_PAIRING_TOKEN }
            if (incomingToken != expectedToken) {
                return
            }
        }

        val pendingResult = try {
            goAsync()
        } catch (_: Exception) {
            null
        }

        receiverScope.launch {
            try {
                val bridgeClient = JarvisPhoneBridgeClient.getInstance(appCtx)
                when (action) {
                    JarvisPhoneBridgeClient.ACTION_JARVIS_AI_DISCOVERY -> {
                        val phonePkg = safeIntent.getStringExtra("phonePackage")?.trim().orEmpty()
                        if (phonePkg.isNotEmpty()) {
                            val repo = UserConfigRepository.getInstance(appCtx)
                            if (repo.currentConfig.companionPackage.isBlank()) {
                                repo.updateCallBridgeSettings(
                                    null,
                                    null,
                                    phonePkg,
                                    null
                                )
                            }
                        }
                        bridgeClient.ensureBound(forceReconnect = false)
                    }

                    JarvisPhoneBridgeClient.ACTION_AI_BROADCAST_EVENT -> {
                        val eventType = safeIntent.getStringExtra("event")?.trim()?.uppercase().orEmpty()
                        val callId = safeIntent.getStringExtra("callId")?.trim().orEmpty()
                            .ifEmpty { "call_${System.currentTimeMillis()}" }
                        val arg1 = safeIntent.getStringExtra("arg1")?.trim().orEmpty()
                        val arg2 = safeIntent.getStringExtra("arg2")?.trim().orEmpty()

                        when (eventType) {
                            "ON_INCOMING_CALL" -> {
                                if (!bridgeClient.isConnected()) {
                                    bridgeClient.onFallbackBroadcastCallState(
                                        callId = callId,
                                        state = "INCOMING_RINGING",
                                        phoneNumber = arg1,
                                        contactName = arg2,
                                        simSlot = 1
                                    )
                                } else {
                                    bridgeClient.ensureBound(forceReconnect = false)
                                }
                            }

                            "ON_CALL_STATE_CHANGED" -> {
                                val isAiHandled = arg2.equals("ACTIVE_AI_HANDOVER", ignoreCase = true)
                                if (!bridgeClient.isConnected() || isAiHandled || arg2.equals("ACTIVE_HUMAN_TAKEOVER", ignoreCase = true)) {
                                    bridgeClient.onFallbackBroadcastCallState(
                                        callId = callId,
                                        state = arg2,
                                        phoneNumber = arg1,
                                        contactName = "",
                                        simSlot = 1,
                                        isAiHandled = isAiHandled
                                    )
                                } else {
                                    bridgeClient.ensureBound(forceReconnect = false)
                                }
                            }

                            "ON_AI_HANDOVER_REQUESTED" -> {
                                if (!bridgeClient.isConnected()) {
                                    bridgeClient.onFallbackBroadcastCallState(
                                        callId = callId,
                                        state = "AI_HANDOVER",
                                        phoneNumber = arg1,
                                        contactName = arg2,
                                        simSlot = 1,
                                        isAiHandled = true
                                    )
                                } else {
                                    bridgeClient.ensureBound(forceReconnect = false)
                                }
                            }

                            "ON_USER_MANUAL_TAKEOVER" -> {
                                bridgeClient.onFallbackBroadcastCallState(
                                    callId = callId,
                                    state = "USER_TAKEOVER",
                                    phoneNumber = arg1,
                                    contactName = "",
                                    simSlot = 1,
                                    isAiHandled = false
                                )
                            }

                            "ON_RECORDING_COMPLETED" -> {
                                val durationMs = arg2.toLongOrNull() ?: 0L
                                bridgeClient.ensureBound(forceReconnect = false)
                                bridgeClient.onRecordingCompletedFromCompanion(
                                    callId = callId,
                                    filePath = arg1,
                                    durationMs = durationMs
                                )
                            }

                            else -> {
                                bridgeClient.ensureBound(forceReconnect = false)
                            }
                        }
                    }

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
                        val simSlot = safeIntent.getIntExtra("simSlot", 1)
                        val isAiHandled = safeIntent.getBooleanExtra("isAiHandled", false)

                        if (state.isNotEmpty() && !bridgeClient.isConnected()) {
                            bridgeClient.onFallbackBroadcastCallState(
                                callId = callId,
                                state = state,
                                phoneNumber = phoneNumber,
                                contactName = contactName,
                                simSlot = simSlot,
                                isAiHandled = isAiHandled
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
            } catch (_: Exception) {
            } finally {
                try {
                    pendingResult?.finish()
                } catch (_: Exception) {
                }
            }
        }
    }

    companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
