package com.jarvis.assistant.autopilot

import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService

/**
 * Native Android CallScreeningService for JARVIS Bidirectional AI Calling Engine.
 *
 * Triggered by Android Telecom the instant an incoming call begins ringing (strictly BEFORE
 * STATE_ACTIVE). Immediately executes PreCallGeoLanguageResolver to identify the caller's
 * geographic telecom circle and pre-warm the regional opening language in JarvisCallManager.
 */
class JarvisCallScreeningService : CallScreeningService() {

    override fun onScreenCall(callDetails: Call.Details) {
        try {
            val rawNumber = callDetails.handle?.schemeSpecificPart ?: ""
            val isOutgoing = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                callDetails.callDirection == Call.Details.DIRECTION_OUTGOING
            } else {
                false
            }

            // Pre-resolve telecom circle and opening language before the call connects
            val geoResolution = PreCallGeoLanguageResolver.resolvePreCallRegionAndLanguage(
                context = applicationContext,
                phoneNumberRaw = rawNumber,
                explicitLanguageOverride = null
            )

            val callManager = JarvisCallManager.getInstance(applicationContext)
            callManager.onPreCallRegionResolved(
                phoneNumber = rawNumber,
                direction = if (isOutgoing) "OUTBOUND" else "INBOUND",
                resolution = geoResolution
            )
        } catch (_: Exception) {
            // Never delay or drop incoming call signaling if DB/storage is temporarily unavailable
        } finally {
            try {
                val response = CallResponse.Builder()
                    .setDisallowCall(false)
                    .setRejectCall(false)
                    .setSkipCallLog(false)
                    .setSkipNotification(false)
                    .build()
                respondToCall(callDetails, response)
            } catch (_: Exception) {
            }
        }
    }
}
