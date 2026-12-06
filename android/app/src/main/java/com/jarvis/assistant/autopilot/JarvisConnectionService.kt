package com.jarvis.assistant.autopilot

import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.os.Build
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager

/**
 * Native Android ConnectionService & RoleManager Helper for JARVIS Standalone Telecom Control.
 */
class JarvisConnectionService : ConnectionService() {

    override fun onCreateIncomingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ): Connection {
        return JarvisNativeConnection().apply {
            setRinging()
        }
    }

    override fun onCreateOutgoingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ): Connection {
        return JarvisNativeConnection().apply {
            setDialing()
        }
    }

    private class JarvisNativeConnection : Connection() {
        override fun onAnswer() {
            super.onAnswer()
            setActive()
        }

        override fun onDisconnect() {
            super.onDisconnect()
            setDisconnected(DisconnectCause(DisconnectCause.LOCAL))
            destroy()
        }

        override fun onReject() {
            super.onReject()
            setDisconnected(DisconnectCause(DisconnectCause.REJECTED))
            destroy()
        }
    }

    companion object {
        const val REQUEST_CODE_ROLE_DIALER = 4410
        const val REQUEST_CODE_ROLE_CALL_SCREENING = 4411

        @JvmStatic
        fun isCallScreeningRoleHeld(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
            return try {
                val rm = context.getSystemService(Context.ROLE_SERVICE) as? RoleManager
                rm?.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) ?: false
            } catch (_: Exception) {
                false
            }
        }

        @JvmStatic
        fun isDialerRoleHeld(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
            return try {
                val rm = context.getSystemService(Context.ROLE_SERVICE) as? RoleManager
                rm?.isRoleHeld(RoleManager.ROLE_DIALER) ?: false
            } catch (_: Exception) {
                false
            }
        }

        @JvmStatic
        fun requestDialerRoleIfNeeded(activity: Activity): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
            return try {
                val rm = activity.getSystemService(Context.ROLE_SERVICE) as? RoleManager ?: return false
                if (rm.isRoleAvailable(RoleManager.ROLE_DIALER) &&
                    !rm.isRoleHeld(RoleManager.ROLE_DIALER)
                ) {
                    val intent = rm.createRequestRoleIntent(RoleManager.ROLE_DIALER)
                    activity.startActivityForResult(intent, REQUEST_CODE_ROLE_DIALER)
                    true
                } else {
                    false
                }
            } catch (_: Exception) {
                false
            }
        }

        @JvmStatic
        fun requestCallScreeningRoleIfNeeded(activity: Activity): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
            return try {
                val rm = activity.getSystemService(Context.ROLE_SERVICE) as? RoleManager ?: return false
                if (rm.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) &&
                    !rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
                ) {
                    val intent = rm.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
                    activity.startActivityForResult(intent, REQUEST_CODE_ROLE_CALL_SCREENING)
                    true
                } else {
                    false
                }
            } catch (_: Exception) {
                false
            }
        }
    }
}
