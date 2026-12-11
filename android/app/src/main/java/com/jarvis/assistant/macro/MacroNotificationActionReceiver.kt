package com.jarvis.assistant.macro

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Internal non-exported BroadcastReceiver routing Macro notification actions
 * (Pause/Resume, Confirm, Skip, Cancel All) straight into `MacroAgentOrchestrator`.
 */
class MacroNotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val orchestrator = MacroAgentOrchestrator.getInstance(context.applicationContext)
        when (action) {
            MacroNotificationController.ACTION_PAUSE_RESUME -> {
                orchestrator.togglePause()
            }

            MacroNotificationController.ACTION_CANCEL_ALL -> {
                orchestrator.cancelActiveMacro("Cancelled from notification")
            }

            MacroNotificationController.ACTION_CONFIRM_STEP -> {
                orchestrator.submitConfirmation(MacroConfirmationDecision.CONFIRM)
            }

            MacroNotificationController.ACTION_SKIP_STEP -> {
                orchestrator.submitConfirmation(MacroConfirmationDecision.SKIP)
            }
        }
    }
}
