package com.jarvis.assistant.macro

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.assistant.MainActivity

/**
 * Notification surface for Phase 2 Macro Agent execution.
 *
 * Strictly adheres to the confirmed no-floating-overlay architecture:
 * - Zero `SYSTEM_ALERT_WINDOW` / `TYPE_APPLICATION_OVERLAY` windows.
 * - Uses an ongoing low-intrusion progress notification (Pause/Resume + Cancel) while steps run.
 * - Uses a high-importance actionable confirmation alert (Confirm, Skip, Cancel All, plus tap to Edit
 *   in the in-app Compose Confirmation Sheet) whenever `MacroSafetyGate` halts a high-impact step.
 */
class MacroNotificationController(private val appContext: Context) {

    fun updateForState(state: MacroExecutionState) {
        if (!canPostNotifications()) return
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        ensureChannels(nm)

        when (state.phase) {
            MacroExecutionPhase.IDLE -> {
                nm.cancel(PROGRESS_NOTIFICATION_ID)
                nm.cancel(CONFIRMATION_NOTIFICATION_ID)
            }

            MacroExecutionPhase.PLANNING,
            MacroExecutionPhase.RUNNING,
            MacroExecutionPhase.PAUSED -> {
                nm.cancel(CONFIRMATION_NOTIFICATION_ID)
                postProgressNotification(nm, state)
            }

            MacroExecutionPhase.AWAITING_CONFIRMATION -> {
                nm.cancel(PROGRESS_NOTIFICATION_ID)
                val req = state.pendingConfirmation
                if (req != null) {
                    postConfirmationNotification(nm, req)
                } else {
                    postProgressNotification(nm, state)
                }
            }

            MacroExecutionPhase.COMPLETED,
            MacroExecutionPhase.CANCELLED,
            MacroExecutionPhase.FAILED -> {
                nm.cancel(PROGRESS_NOTIFICATION_ID)
                nm.cancel(CONFIRMATION_NOTIFICATION_ID)
            }
        }
    }

    fun dismissAll() {
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            nm.cancel(PROGRESS_NOTIFICATION_ID)
            nm.cancel(CONFIRMATION_NOTIFICATION_ID)
        }
    }

    private fun postProgressNotification(nm: NotificationManager, state: MacroExecutionState) {
        runCatching {
            val isPaused = state.phase == MacroExecutionPhase.PAUSED
            val title = when (state.phase) {
                MacroExecutionPhase.PLANNING -> "JARVIS Macro · Planning..."
                MacroExecutionPhase.PAUSED -> "JARVIS Macro Paused · ${state.stepCounterLabel}"
                else -> "JARVIS Macro · ${state.stepCounterLabel}"
            }
            val body = state.statusHeadline.ifBlank {
                state.activePlan?.summary ?: "Running sequential macro..."
            }

            val openIntent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val openPi = PendingIntent.getActivity(
                appContext,
                REQ_OPEN_APP,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val pauseResumePi = PendingIntent.getBroadcast(
                appContext,
                REQ_PAUSE_RESUME,
                Intent(appContext, MacroNotificationActionReceiver::class.java).apply {
                    action = ACTION_PAUSE_RESUME
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val cancelPi = PendingIntent.getBroadcast(
                appContext,
                REQ_CANCEL_ALL,
                Intent(appContext, MacroNotificationActionReceiver::class.java).apply {
                    action = ACTION_CANCEL_ALL
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val builder = NotificationCompat.Builder(appContext, PROGRESS_CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(body)
                .setContentIntent(openPi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .addAction(
                    if (isPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause,
                    if (isPaused) "Resume" else "Pause",
                    pauseResumePi
                )
                .addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    "Cancel",
                    cancelPi
                )

            if (state.totalSteps > 0) {
                builder.setProgress(
                    state.totalSteps,
                    (state.completedStepsCount + state.skippedStepsCount).coerceIn(0, state.totalSteps),
                    state.phase == MacroExecutionPhase.PLANNING
                )
            } else {
                builder.setProgress(0, 0, true)
            }

            nm.notify(
                PROGRESS_NOTIFICATION_ID,
                com.jarvis.assistant.ui.JarvisNotificationBranding.apply(appContext, builder).build()
            )
        }
    }

    private fun postConfirmationNotification(
        nm: NotificationManager,
        req: MacroConfirmationRequest
    ) {
        runCatching {
            val openConfirmIntent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_OPEN_MACRO_CONFIRMATION, true)
            }
            val openConfirmPi = PendingIntent.getActivity(
                appContext,
                REQ_OPEN_CONFIRM,
                openConfirmIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val confirmPi = PendingIntent.getBroadcast(
                appContext,
                REQ_CONFIRM_STEP,
                Intent(appContext, MacroNotificationActionReceiver::class.java).apply {
                    action = ACTION_CONFIRM_STEP
                    putExtra(EXTRA_STEP_ID, req.stepId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val skipPi = PendingIntent.getBroadcast(
                appContext,
                REQ_SKIP_STEP,
                Intent(appContext, MacroNotificationActionReceiver::class.java).apply {
                    action = ACTION_SKIP_STEP
                    putExtra(EXTRA_STEP_ID, req.stepId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val cancelPi = PendingIntent.getBroadcast(
                appContext,
                REQ_CANCEL_CONFIRM,
                Intent(appContext, MacroNotificationActionReceiver::class.java).apply {
                    action = ACTION_CANCEL_ALL
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val title = "Confirm ${req.riskCategory.badgeLabel} · Step ${req.stepNumber}/${req.totalSteps}"
            val summaryLine = buildString {
                if (req.targetApp.isNotBlank()) append(req.targetApp).append(" · ")
                if (req.recipientOrTarget.isNotBlank()) append(req.recipientOrTarget)
            }.ifBlank { req.reason }

            val bigText = buildString {
                append(summaryLine)
                if (req.draftPayload.isNotBlank()) {
                    append("\nDraft: \"").append(req.draftPayload.take(180)).append("\"")
                }
                append("\nTap notification to edit draft in JARVIS.")
            }

            val builder = NotificationCompat.Builder(appContext, CONFIRM_CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(summaryLine)
                .setSubText("Tap to edit draft")
                .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
                .setContentIntent(openConfirmPi)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setOngoing(true)
                .setAutoCancel(false)
                .addAction(android.R.drawable.ic_menu_send, "Confirm", confirmPi)
                .addAction(android.R.drawable.ic_media_next, "Skip", skipPi)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel All", cancelPi)

            nm.notify(
                CONFIRMATION_NOTIFICATION_ID,
                com.jarvis.assistant.ui.JarvisNotificationBranding.apply(appContext, builder).build()
            )
        }
    }

    private fun ensureChannels(nm: NotificationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (nm.getNotificationChannel(PROGRESS_CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    PROGRESS_CHANNEL_ID,
                    "JARVIS Macro Progress",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Ongoing step progress and Pause/Cancel controls during multi-app macros"
                    setShowBadge(false)
                }
            )
        }
        if (nm.getNotificationChannel(CONFIRM_CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CONFIRM_CHANNEL_ID,
                    "JARVIS Macro Confirmations",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Safety confirmation prompts before high-impact macro actions"
                }
            )
        }
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val PROGRESS_CHANNEL_ID = "jarvis_macro_agent_progress"
        const val CONFIRM_CHANNEL_ID = "jarvis_macro_agent_confirm"
        const val PROGRESS_NOTIFICATION_ID = 54_101
        const val CONFIRMATION_NOTIFICATION_ID = 54_102

        const val EXTRA_OPEN_MACRO_CONFIRMATION = "com.jarvis.assistant.EXTRA_OPEN_MACRO_CONFIRMATION"
        const val EXTRA_STEP_ID = "com.jarvis.assistant.EXTRA_MACRO_STEP_ID"

        const val ACTION_PAUSE_RESUME = "com.jarvis.assistant.macro.ACTION_PAUSE_RESUME"
        const val ACTION_CANCEL_ALL = "com.jarvis.assistant.macro.ACTION_CANCEL_ALL"
        const val ACTION_CONFIRM_STEP = "com.jarvis.assistant.macro.ACTION_CONFIRM_STEP"
        const val ACTION_SKIP_STEP = "com.jarvis.assistant.macro.ACTION_SKIP_STEP"

        private const val REQ_OPEN_APP = 54_201
        private const val REQ_PAUSE_RESUME = 54_202
        private const val REQ_CANCEL_ALL = 54_203
        private const val REQ_OPEN_CONFIRM = 54_204
        private const val REQ_CONFIRM_STEP = 54_205
        private const val REQ_SKIP_STEP = 54_206
        private const val REQ_CANCEL_CONFIRM = 54_207
    }
}
