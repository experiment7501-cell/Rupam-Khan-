package com.jarvis.assistant.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.ReminderSpokenMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/**
 * BroadcastReceiver handling OS exact reminder triggers, visual pre-reminder lead alerts,
 * and notification action buttons (`Mark Done`, `Snooze 10m`, `Tap to hear JARVIS`).
 *
 * Enforces:
 * - Timed partial WakeLock (`max 30s`) with guaranteed `finally` release.
 * - Atomic idempotency deduplication via `JarvisVaultDatabase.claimReminderTriggerAtomically`.
 * - Immediate recurrence progression & rescheduling for repeating reminders.
 * - Strict separation between visual-only Lead Alerts and spoken Main Reminder triggers.
 */
class ReminderAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action.orEmpty()
        val reminderId = intent?.getStringExtra(ReminderAlarmScheduler.EXTRA_REMINDER_ID)?.trim().orEmpty()
        if (reminderId.isEmpty()) return

        val pendingResult = goAsync()
        val appCtx = context.applicationContext

        receiverScope.launch {
            val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val wakeLock = runCatching {
                pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:reminder_receiver")?.apply {
                    setReferenceCounted(false)
                    acquire(MAX_WAKELOCK_MS)
                }
            }.getOrNull()

            try {
                when (action) {
                    ReminderAlarmScheduler.ACTION_FIRE_LEAD_ALERT -> handleLeadAlert(appCtx, reminderId)
                    ReminderAlarmScheduler.ACTION_FIRE_REMINDER -> {
                        val triggerMs = intent?.getLongExtra(
                            ReminderAlarmScheduler.EXTRA_TRIGGER_EPOCH_MS,
                            System.currentTimeMillis()
                        ) ?: System.currentTimeMillis()
                        handleMainReminderFire(appCtx, reminderId, triggerMs)
                    }
                    ReminderAlarmScheduler.ACTION_MARK_DONE -> handleMarkDone(appCtx, reminderId)
                    ReminderAlarmScheduler.ACTION_SNOOZE_10M -> handleSnooze10m(appCtx, reminderId)
                    ReminderAlarmScheduler.ACTION_TAP_TO_HEAR -> handleTapToHear(appCtx, reminderId)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error handling reminder action=$action id=$reminderId: ${e.message}")
            } finally {
                runCatching {
                    if (wakeLock != null && wakeLock.isHeld) {
                        wakeLock.release()
                    }
                }
                pendingResult.finish()
            }
        }
    }

    private fun handleLeadAlert(context: Context, reminderId: String) {
        val vault = JarvisVaultDatabase.getInstance(context)
        val reminder = vault.getReminderById(reminderId) ?: return
        if (reminder.completed || reminder.isPaused) return
        // User-confirmed rule: Lead alerts are gentle visual heads-up ONLY (no JARVIS speech)
        ReminderNotificationHelper.postLeadAlertNotification(context, reminder)
    }

    private fun handleMainReminderFire(context: Context, reminderId: String, triggerEpochMs: Long) {
        val vault = JarvisVaultDatabase.getInstance(context)
        val nowMs = System.currentTimeMillis()
        val claimEpoch = if (triggerEpochMs > 0L) triggerEpochMs else nowMs

        // Atomic duplicate-trigger guard (prevents double-fire across alarm/recovery/UI races)
        if (!vault.claimReminderTriggerAtomically(reminderId, claimEpoch)) {
            Log.d(TAG, "Duplicate/stale reminder trigger suppressed for id=$reminderId")
            return
        }

        val current = vault.getReminderById(reminderId) ?: return
        if (current.completed || current.isPaused) return

        // Emit to foreground UI banner if app happens to be open
        ReminderLiveEvents.emitFired(current)

        // Advance repeating schedule immediately so the next trigger is guaranteed even if playback fails
        if (current.isRepeating) {
            val nextOccurrencesFired = current.occurrencesFired + 1
            val next = ReminderRecurrenceEngine.computeNextOccurrenceAfter(
                item = current,
                afterEpochMs = maxOf(claimEpoch, nowMs),
                zoneId = ReminderRecurrenceEngine.resolveZoneId(current.zoneId),
                occurrencesAfterCurrentFire = nextOccurrencesFired
            )
            if (next != null) {
                val updated = vault.upsertReminder(
                    current.copy(
                        dueAtMs = next.triggerEpochMs,
                        localDate = next.localDateIso,
                        localTime = next.localTime24,
                        zoneId = next.zoneId,
                        occurrencesFired = nextOccurrencesFired,
                        isMissed = false
                    )
                )
                ReminderAlarmScheduler.scheduleReminder(context, updated, nowMs)
            } else {
                // Reached End Condition (Until Date or After N Occurrences)
                vault.upsertReminder(
                    current.copy(
                        completed = true,
                        occurrencesFired = nextOccurrencesFired,
                        isMissed = false
                    )
                )
                ReminderAlarmScheduler.cancelReminder(context, current.id)
                ReminderVoiceCacheManager.deleteCacheForReminder(context, current.id)
            }
        } else {
            // One-time reminder remains visible until user taps Done or Snooze
            if (current.isMissed) {
                vault.upsertReminder(current.copy(isMissed = false))
            }
        }

        // Determine whether spoken playback should start
        val shouldSpeak = current.spokenMode != ReminderSpokenMode.NOTIFICATION_ONLY
        if (!shouldSpeak) {
            ReminderNotificationHelper.postMainReminderNotification(
                context = context,
                reminder = current,
                includeTapToHearAction = false
            )
            return
        }

        val startedFgs = ReminderPlaybackService.startForReminder(context, current.id)
        ReminderNotificationHelper.postMainReminderNotification(
            context = context,
            reminder = current,
            subtitleOverride = if (!startedFgs) "Tap to hear JARVIS announce this reminder" else null,
            includeTapToHearAction = !startedFgs
        )
    }

    private fun handleMarkDone(context: Context, reminderId: String) {
        val vault = JarvisVaultDatabase.getInstance(context)
        val current = vault.getReminderById(reminderId)
        if (current != null) {
            vault.upsertReminder(current.copy(completed = true, isMissed = false))
        }
        ReminderAlarmScheduler.cancelReminder(context, reminderId)
        ReminderNotificationHelper.cancelReminderNotification(context, reminderId)
        ReminderVoiceCacheManager.deleteCacheForReminder(context, reminderId)
    }

    private fun handleSnooze10m(context: Context, reminderId: String) {
        val vault = JarvisVaultDatabase.getInstance(context)
        val current = vault.getReminderById(reminderId) ?: return
        val newDueMs = System.currentTimeMillis() + 10L * 60_000L
        val zone = ZoneId.systemDefault()
        val zdt = Instant.ofEpochMilli(newDueMs).atZone(zone)
        val updated = vault.upsertReminder(
            current.copy(
                dueAtMs = newDueMs,
                localDate = ReminderRecurrenceEngine.formatLocalDateIso(zdt.toLocalDate()),
                localTime = ReminderRecurrenceEngine.formatLocalTime24(zdt.toLocalTime()),
                zoneId = zone.id,
                completed = false,
                isPaused = false,
                isMissed = false,
                lastTriggeredEpochMs = 0L
            )
        )
        ReminderNotificationHelper.cancelReminderNotification(context, reminderId)
        ReminderAlarmScheduler.scheduleReminder(context, updated)
    }

    private fun handleTapToHear(context: Context, reminderId: String) {
        ReminderPlaybackService.startForReminder(context, reminderId)
    }

    companion object {
        private const val TAG = "ReminderAlarmReceiver"
        private const val MAX_WAKELOCK_MS = 30_000L
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
