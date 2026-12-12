package com.jarvis.assistant.autoreply

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles AlarmManager commitment triggers and interactive notification actions
 * (`Mark Resolved`, `Snooze 10m`, `Snooze 30m`).
 *
 * CRITICAL ANDROID COMPLIANCE:
 * Never initializes TextToSpeech or blocks on audio playback inside `onReceive()`.
 * All spoken playback is delegated to the short-lived `CommitmentReminderPlaybackService`.
 */
class CommitmentReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val followUpId = intent.getStringExtra(CommitmentReminderScheduler.EXTRA_FOLLOW_UP_ID)?.trim().orEmpty()
        if (followUpId.isEmpty()) return
        val isTestReminder = intent.getBooleanExtra(CommitmentReminderScheduler.EXTRA_IS_TEST_REMINDER, false)

        val appCtx = context.applicationContext
        val pendingResult = goAsync()
        receiverScope.launch {
            try {
                when (action) {
                    CommitmentReminderScheduler.ACTION_FIRE_COMMITMENT -> {
                        CommitmentReminderPlaybackService.startForCommitment(
                            context = appCtx,
                            followUpId = followUpId,
                            isTestReminder = isTestReminder
                        )
                    }

                    CommitmentReminderScheduler.ACTION_MARK_RESOLVED -> {
                        val db = JarvisAutonomousDatabase.getInstance(appCtx)
                        db.resolveCommitment(followUpId)
                        CommitmentReminderScheduler.cancelFollowUp(appCtx, followUpId)
                        CommitmentReminderNotificationHelper.cancelForFollowUp(appCtx, followUpId)
                        CommitmentReminderPlaybackService.stopIfPlaying(appCtx, followUpId)
                    }

                    CommitmentReminderScheduler.ACTION_SNOOZE_10M -> {
                        handleSnooze(appCtx, followUpId, CommitmentReminderScheduler.SNOOZE_10M_MS)
                    }

                    CommitmentReminderScheduler.ACTION_SNOOZE_30M -> {
                        handleSnooze(appCtx, followUpId, CommitmentReminderScheduler.SNOOZE_30M_MS)
                    }
                }
            } catch (ex: Exception) {
                Log.w(TAG, "CommitmentReminderReceiver error for $action ($followUpId): ${ex.message}")
            } finally {
                runCatching { pendingResult.finish() }
            }
        }
    }

    private fun handleSnooze(context: Context, followUpId: String, deltaMillis: Long) {
        val db = JarvisAutonomousDatabase.getInstance(context)
        val snoozed = db.snoozeCommitment(followUpId, deltaMillis)
        CommitmentReminderNotificationHelper.cancelForFollowUp(context, followUpId)
        CommitmentReminderPlaybackService.stopIfPlaying(context, followUpId)
        if (snoozed != null) {
            CommitmentReminderScheduler.scheduleFollowUp(
                context = context,
                followUp = snoozed,
                bypassEnabledCheck = true
            )
        }
    }

    companion object {
        private const val TAG = "CommitReminderReceiver"
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
