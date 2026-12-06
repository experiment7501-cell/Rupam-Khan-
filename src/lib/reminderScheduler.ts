/**
 * Multi-Layer Background Reliability & Reminder Scheduling Engine
 *
 * Layer A (Foreground): 1-second precision tick + startup/visibility/resume catch-up recovery.
 *   - Overdue < 2 min -> fires normally (with instanceId dedupe lock).
 *   - Overdue >= 2 min -> marks as 'missed' calmly (consolidated banner, zero alarm spam).
 * Layer B (Android Capacitor Native): High-importance channel (`jarvis_reminders`), exact
 *   `allowWhileIdle: true` scheduling, deterministic 32-bit notification IDs, and inline
 *   `Done` / `Snooze 10m` notification action handlers — safely guarded for Web/Desktop.
 * Layer C (Windows Desktop PC Bridge): Debounced sync of active reminders, claimed instanceIds,
 *   and UI focus heartbeat so Windows fires native toast alerts ONLY when the Desktop UI is
 *   unfocused or closed.
 */

import { Capacitor } from '@capacitor/core';
import { App as CapacitorApp } from '@capacitor/app';
import { LocalNotifications } from '@capacitor/local-notifications';
import {
  claimFiredInstance,
  clearMissedReminders,
  completeReminder,
  computeReminderInstanceId,
  createReminder,
  deleteReminder,
  getClaimedInstanceIds,
  hasInstanceFired,
  loadReminders,
  markReminderMissed,
  markReminderRinging,
  reloadRemindersFromStorage,
  snoozeReminder,
  subscribeReminders,
  updateReminder,
  type CreateReminderInput,
  type ReminderItem,
  type UpdateReminderInput,
} from './reminderStore';
import {
  armReminderAudioUnlock,
  dismissActiveReminderAlert,
  triggerForegroundReminderAlert,
} from './reminderAlertManager';

export const REMINDER_ANDROID_CHANNEL_ID = 'jarvis_reminders';
export const REMINDER_ACTION_TYPE_ID = 'JARVIS_REMINDER_ACTIONS';
export const CATCHUP_FIRE_WINDOW_MS = 120_000; // 2 minutes

export type NativeNotificationPermissionState = 'granted' | 'denied' | 'prompt' | 'web';
export type WebNotificationPermissionState = 'granted' | 'denied' | 'default' | 'unsupported';

export type ReminderBridgeTransport = (
  action: 'sync_reminders' | 'cancel_reminder' | 'claim_reminder_instance',
  params: Record<string, unknown>
) => Promise<boolean>;

let bridgeTransport: ReminderBridgeTransport | null = null;
let openRemindersCallback: ((highlightId?: string) => void) | null = null;

let isStarted = false;
let nextDueTimeoutId: ReturnType<typeof setTimeout> | null = null;
let watchdogIntervalId: ReturnType<typeof setInterval> | null = null;
let bridgeHeartbeatIntervalId: ReturnType<typeof setInterval> | null = null;
let bridgeSyncDebounceId: ReturnType<typeof setTimeout> | null = null;
let unsubscribeStore: (() => void) | null = null;
let nativeChannelInitialized = false;
let nativeListenersRegistered = false;
let visibilityHandler: (() => void) | null = null;
let focusHandler: (() => void) | null = null;
let storageHandler: ((e: StorageEvent) => void) | null = null;
let capacitorResumeHandle: { remove: () => Promise<void> } | null = null;

export function registerReminderBridgeTransport(transport: ReminderBridgeTransport): void {
  bridgeTransport = transport;
  scheduleDebouncedBridgeSync();
}

export function registerOpenRemindersHandler(handler: (highlightId?: string) => void): void {
  openRemindersCallback = handler;
}

function isNativeAndroid(): boolean {
  try {
    return Capacitor.isNativePlatform();
  } catch {
    return false;
  }
}

function isDesktopUiFocused(): boolean {
  if (typeof document === 'undefined') return false;
  try {
    return document.visibilityState === 'visible' && document.hasFocus();
  } catch {
    return false;
  }
}

// ---------------------------------------------------------------------------
// Layer B: Android Capacitor Native Local Notifications
// ---------------------------------------------------------------------------

export async function getNativeNotificationPermissionState(): Promise<NativeNotificationPermissionState> {
  if (!isNativeAndroid()) return 'web';
  try {
    const perm = await LocalNotifications.checkPermissions();
    if (perm.display === 'granted') return 'granted';
    if (perm.display === 'denied') return 'denied';
    return 'prompt';
  } catch {
    return 'prompt';
  }
}

export async function requestNativeNotificationPermission(): Promise<NativeNotificationPermissionState> {
  if (!isNativeAndroid()) return 'web';
  try {
    const res = await LocalNotifications.requestPermissions();
    if (res.display === 'granted') {
      await ensureNativeReminderChannel();
      await syncAllNativeReminders();
      return 'granted';
    }
    return res.display === 'denied' ? 'denied' : 'prompt';
  } catch {
    return 'denied';
  }
}

// ---------------------------------------------------------------------------
// Layer A2: Web Browser Notification API (Desktop & Mobile PWA background tabs)
// ---------------------------------------------------------------------------

export function getWebNotificationPermissionState(): WebNotificationPermissionState {
  if (isNativeAndroid()) return 'unsupported';
  if (typeof window === 'undefined' || typeof Notification === 'undefined') return 'unsupported';
  try {
    return Notification.permission as WebNotificationPermissionState;
  } catch {
    return 'unsupported';
  }
}

export async function requestWebNotificationPermission(): Promise<WebNotificationPermissionState> {
  if (isNativeAndroid()) return 'unsupported';
  if (typeof window === 'undefined' || typeof Notification === 'undefined') return 'unsupported';
  try {
    const res = await Notification.requestPermission();
    return res as WebNotificationPermissionState;
  } catch {
    return 'denied';
  }
}

function fireWebBrowserNotificationIfBackgrounded(
  reminder: ReminderItem,
  instanceId: string
): void {
  if (isNativeAndroid()) return;
  if (typeof window === 'undefined' || typeof document === 'undefined' || typeof Notification === 'undefined') {
    return;
  }
  if (document.visibilityState === 'visible' && isDesktopUiFocused()) return;
  if (Notification.permission !== 'granted') return;

  try {
    const heading =
      reminder.kind === 'alarm'
        ? 'JARVIS Alarm'
        : reminder.kind === 'timer'
          ? 'JARVIS Timer'
          : 'JARVIS Reminder';
    const body = reminder.notes ? `${reminder.title} — ${reminder.notes}` : reminder.title;
    const notif = new Notification(heading, {
      body,
      tag: instanceId,
      requireInteraction: reminder.kind === 'alarm' || reminder.priority === 'urgent',
    });
    notif.onclick = () => {
      try {
        window.focus();
      } catch {
        // ignore
      }
      openRemindersCallback?.(reminder.id);
      notif.close();
    };
  } catch {
    // Ignore restricted WebView / ServiceWorker-only Notification environments
  }
}

async function ensureNativeReminderChannel(): Promise<void> {
  if (!isNativeAndroid() || nativeChannelInitialized) return;
  try {
    await LocalNotifications.createChannel({
      id: REMINDER_ANDROID_CHANNEL_ID,
      name: 'JARVIS Reminders & Alarms',
      description: 'Scheduled reminders, alarms, and timer alerts from JARVIS',
      importance: 5,
      visibility: 1,
      vibration: true,
      lights: true,
    });
    await LocalNotifications.registerActionTypes({
      types: [
        {
          id: REMINDER_ACTION_TYPE_ID,
          actions: [
            { id: 'done', title: 'Done' },
            { id: 'snooze_10', title: 'Snooze 10m' },
          ],
        },
      ],
    });
    nativeChannelInitialized = true;
  } catch {
    // Non-fatal on devices/WebViews that don't expose channels
  }
}

async function cancelNativeNotificationById(nativeId: number): Promise<void> {
  if (!isNativeAndroid()) return;
  try {
    await LocalNotifications.cancel({ notifications: [{ id: nativeId }] });
  } catch {
    // ignore
  }
  try {
    await LocalNotifications.removeDeliveredNotifications({
      notifications: [{ id: nativeId, title: '', body: '' }],
    });
  } catch {
    // ignore
  }
}

async function syncSingleNativeReminder(reminder: ReminderItem): Promise<void> {
  if (!isNativeAndroid()) return;
  await cancelNativeNotificationById(reminder.nativeNotificationId);

  if (reminder.status !== 'scheduled' && reminder.status !== 'snoozed') {
    return;
  }

  const triggerMs = Date.parse(reminder.triggerAtUtc);
  if (!Number.isFinite(triggerMs) || triggerMs <= Date.now() + 1000) {
    return;
  }

  try {
    const perm = await LocalNotifications.checkPermissions();
    if (perm.display !== 'granted') return;
    await ensureNativeReminderChannel();

    const instanceId = computeReminderInstanceId(reminder.id, triggerMs);
    const titlePrefix =
      reminder.kind === 'alarm'
        ? 'JARVIS Alarm'
        : reminder.kind === 'timer'
          ? 'JARVIS Timer'
          : 'JARVIS Reminder';

    const basePayload = {
      id: reminder.nativeNotificationId,
      title: titlePrefix,
      body: reminder.notes ? `${reminder.title} — ${reminder.notes}` : reminder.title,
      channelId: REMINDER_ANDROID_CHANNEL_ID,
      actionTypeId: REMINDER_ACTION_TYPE_ID,
      extra: {
        reminderId: reminder.id,
        instanceId,
        title: reminder.title,
        kind: reminder.kind,
        priority: reminder.priority,
      },
    };

    try {
      // Exact Doze-resistant wake alarm (Android 6–15+ with SCHEDULE_EXACT_ALARM / USE_EXACT_ALARM)
      await LocalNotifications.schedule({
        notifications: [
          {
            ...basePayload,
            schedule: {
              at: new Date(triggerMs),
              allowWhileIdle: true,
            },
          },
        ],
      });
    } catch {
      // Graceful fallback for Android 12–15+ OEMs where user explicitly revoked exact alarm permission
      try {
        await LocalNotifications.schedule({
          notifications: [
            {
              ...basePayload,
              schedule: {
                at: new Date(triggerMs),
                allowWhileIdle: false,
              },
            },
          ],
        });
      } catch {
        // Do not crash app if OS blocks all background scheduling
      }
    }
  } catch {
    // Do not crash app if permissions API throws on older/restricted WebView
  }
}

export async function syncAllNativeReminders(): Promise<void> {
  if (!isNativeAndroid()) return;
  try {
    const perm = await LocalNotifications.checkPermissions();
    if (perm.display !== 'granted') return;
    await ensureNativeReminderChannel();
    const reminders = loadReminders();
    for (const item of reminders) {
      if (item.status === 'scheduled' || item.status === 'snoozed') {
        await syncSingleNativeReminder(item);
      }
    }
  } catch {
    // ignore
  }
}

async function registerNativeNotificationListeners(): Promise<void> {
  if (!isNativeAndroid() || nativeListenersRegistered) return;
  nativeListenersRegistered = true;
  try {
    await LocalNotifications.addListener('localNotificationReceived', (notification) => {
      const extra = (notification.extra || {}) as {
        reminderId?: string;
        instanceId?: string;
      };
      if (!extra.reminderId) return;
      // If foreground tick already claimed & fired this instance, avoid double-firing
      const rem = loadReminders().find((r) => r.id === extra.reminderId);
      if (!rem) return;
      const instanceId =
        extra.instanceId || computeReminderInstanceId(rem.id, rem.triggerAtUtc);
      if (hasInstanceFired(instanceId)) return;
      claimFiredInstance(instanceId);
      const ringing = markReminderRinging(rem.id, instanceId) || rem;
      triggerForegroundReminderAlert(ringing, instanceId);
    });

    await LocalNotifications.addListener('localNotificationActionPerformed', (event) => {
      const extra = (event.notification?.extra || {}) as {
        reminderId?: string;
      };
      const reminderId = extra.reminderId;
      if (!reminderId) return;

      if (event.actionId === 'done') {
        void handleCompleteReminder(reminderId);
      } else if (event.actionId === 'snooze_10') {
        void handleSnoozeReminder(reminderId, 10);
      } else {
        // Default tap: bring user directly to the Reminders page
        openRemindersCallback?.(reminderId);
      }
    });
  } catch {
    // ignore listener errors on unsupported platforms
  }
}

// ---------------------------------------------------------------------------
// Layer C: Windows Desktop PC Bridge Sync
// ---------------------------------------------------------------------------

function buildBridgeSyncPayload(): Record<string, unknown> {
  const reminders = loadReminders();
  const active = reminders
    .filter((r) => r.status === 'scheduled' || r.status === 'snoozed')
    .map((r) => {
      const triggerEpochMs = Date.parse(r.triggerAtUtc);
      return {
        id: r.id,
        title: r.title,
        notes: r.notes || '',
        kind: r.kind,
        priority: r.priority,
        triggerAtUtc: r.triggerAtUtc,
        triggerEpochMs,
        instanceId: computeReminderInstanceId(r.id, triggerEpochMs),
        recurrence: r.recurrence,
        timezone: r.timezone,
      };
    });

  return {
    reminders: active,
    claimedInstanceIds: getClaimedInstanceIds(),
    uiFocused: isDesktopUiFocused(),
    heartbeatAtMs: Date.now(),
  };
}

export function scheduleDebouncedBridgeSync(): void {
  if (!bridgeTransport) return;
  if (bridgeSyncDebounceId) {
    clearTimeout(bridgeSyncDebounceId);
  }
  bridgeSyncDebounceId = setTimeout(() => {
    bridgeSyncDebounceId = null;
    if (!bridgeTransport) return;
    void bridgeTransport('sync_reminders', buildBridgeSyncPayload()).catch(() => {});
  }, 400);
}

function notifyBridgeCancel(reminderId: string): void {
  if (!bridgeTransport) return;
  void bridgeTransport('cancel_reminder', { id: reminderId }).catch(() => {});
}

function notifyBridgeClaimInstance(instanceId: string): void {
  if (!bridgeTransport) return;
  void bridgeTransport('claim_reminder_instance', {
    instanceId,
    uiFocused: isDesktopUiFocused(),
    heartbeatAtMs: Date.now(),
  }).catch(() => {});
}

// ---------------------------------------------------------------------------
// Layer A: Active App Foreground Precision Tick & Catch-Up Recovery
// ---------------------------------------------------------------------------

export function runDueAndCatchUpScan(nowMs = Date.now()): {
  fired: ReminderItem[];
  missed: ReminderItem[];
} {
  const fired: ReminderItem[] = [];
  const missed: ReminderItem[] = [];
  const reminders = loadReminders();

  for (const item of reminders) {
    if (item.status !== 'scheduled' && item.status !== 'snoozed') continue;
    const triggerMs = Date.parse(item.triggerAtUtc);
    if (!Number.isFinite(triggerMs)) continue;

    const overdueMs = nowMs - triggerMs;
    if (overdueMs < 0) continue;

    const instanceId = computeReminderInstanceId(item.id, triggerMs);
    if (hasInstanceFired(instanceId)) continue;

    if (overdueMs < CATCHUP_FIRE_WINDOW_MS) {
      // Missed by < 2 minutes (or exact due tick): claim single-fire lock and fire normally
      claimFiredInstance(instanceId);
      const ringing = markReminderRinging(item.id, instanceId) || item;
      triggerForegroundReminderAlert(ringing, instanceId);
      fireWebBrowserNotificationIfBackgrounded(ringing, instanceId);
      notifyBridgeClaimInstance(instanceId);
      void cancelNativeNotificationById(item.nativeNotificationId);
      fired.push(ringing);
    } else {
      // Missed by >= 2 minutes (e.g., phone off / tab closed): consolidate calmly into Missed
      const updated = markReminderMissed(item.id);
      notifyBridgeClaimInstance(instanceId);
      void cancelNativeNotificationById(item.nativeNotificationId);
      if (updated) missed.push(updated);
    }
  }

  return { fired, missed };
}

/**
 * Adaptive battery-friendly foreground timer:
 * Schedules a single exact drift-compensated `setTimeout` for the next upcoming reminder
 * (capped at 60s to survive system clock jumps / sleep wakeups), eliminating constant 1s idle CPU wakeups.
 */
function armNextDueTimer(): void {
  if (!isStarted) return;
  if (nextDueTimeoutId) {
    clearTimeout(nextDueTimeoutId);
    nextDueTimeoutId = null;
  }

  const now = Date.now();
  const reminders = loadReminders();
  let earliestMs = Infinity;

  for (const item of reminders) {
    if (item.status !== 'scheduled' && item.status !== 'snoozed') continue;
    const ms = Date.parse(item.triggerAtUtc);
    if (Number.isFinite(ms) && ms < earliestMs) {
      earliestMs = ms;
    }
  }

  if (!Number.isFinite(earliestMs)) {
    return;
  }

  const deltaMs = Math.max(100, Math.min(60_000, earliestMs - now + 40));
  nextDueTimeoutId = setTimeout(() => {
    nextDueTimeoutId = null;
    runDueAndCatchUpScan();
    armNextDueTimer();
  }, deltaMs);
}

export function startReminderScheduler(): void {
  if (isStarted) return;
  isStarted = true;

  armReminderAudioUnlock();

  // Immediate startup catch-up scan & adaptive next-due timer
  runDueAndCatchUpScan();
  armNextDueTimer();

  // Lightweight 15-second safety watchdog (handles browser timer throttling & clock drift with minimal battery draw)
  watchdogIntervalId = setInterval(() => {
    runDueAndCatchUpScan();
    armNextDueTimer();
  }, 15_000);

  // Layer B: Android native channel, listeners, and initial sync
  if (isNativeAndroid()) {
    void ensureNativeReminderChannel().then(() => {
      void registerNativeNotificationListeners();
      void syncAllNativeReminders();
    });

    void CapacitorApp.addListener('appStateChange', ({ isActive }) => {
      if (isActive) {
        reloadRemindersFromStorage();
        runDueAndCatchUpScan();
        armNextDueTimer();
        void syncAllNativeReminders();
      }
    })
      .then((handle) => {
        capacitorResumeHandle = handle;
      })
      .catch(() => {});
  }

  // Layer C: Subscribe store changes -> re-arm adaptive timer + debounced bridge sync
  unsubscribeStore = subscribeReminders(() => {
    armNextDueTimer();
    scheduleDebouncedBridgeSync();
  });

  bridgeHeartbeatIntervalId = setInterval(() => {
    if (!bridgeTransport || isNativeAndroid()) return;
    if (!isDesktopUiFocused()) return;
    // Lightweight heartbeat so Windows bridge knows Desktop UI is actively focused
    void bridgeTransport('sync_reminders', buildBridgeSyncPayload()).catch(() => {});
  }, 10_000);

  if (typeof document !== 'undefined') {
    visibilityHandler = () => {
      if (document.visibilityState === 'visible') {
        reloadRemindersFromStorage();
        runDueAndCatchUpScan();
        armNextDueTimer();
      }
      scheduleDebouncedBridgeSync();
    };
    document.addEventListener('visibilitychange', visibilityHandler);
  }

  if (typeof window !== 'undefined') {
    focusHandler = () => {
      reloadRemindersFromStorage();
      runDueAndCatchUpScan();
      armNextDueTimer();
      scheduleDebouncedBridgeSync();
    };
    window.addEventListener('focus', focusHandler);

    // Cross-tab synchronization
    storageHandler = (e: StorageEvent) => {
      if (e.key === 'jarvis_reminders_v1') {
        reloadRemindersFromStorage();
        armNextDueTimer();
      }
    };
    window.addEventListener('storage', storageHandler);
  }

  scheduleDebouncedBridgeSync();
}

export function stopReminderScheduler(): void {
  if (!isStarted) return;
  isStarted = false;

  if (nextDueTimeoutId) {
    clearTimeout(nextDueTimeoutId);
    nextDueTimeoutId = null;
  }
  if (watchdogIntervalId) {
    clearInterval(watchdogIntervalId);
    watchdogIntervalId = null;
  }
  if (bridgeHeartbeatIntervalId) {
    clearInterval(bridgeHeartbeatIntervalId);
    bridgeHeartbeatIntervalId = null;
  }
  if (bridgeSyncDebounceId) {
    clearTimeout(bridgeSyncDebounceId);
    bridgeSyncDebounceId = null;
  }
  if (unsubscribeStore) {
    unsubscribeStore();
    unsubscribeStore = null;
  }
  if (visibilityHandler && typeof document !== 'undefined') {
    document.removeEventListener('visibilitychange', visibilityHandler);
    visibilityHandler = null;
  }
  if (focusHandler && typeof window !== 'undefined') {
    window.removeEventListener('focus', focusHandler);
    focusHandler = null;
  }
  if (storageHandler && typeof window !== 'undefined') {
    window.removeEventListener('storage', storageHandler);
    storageHandler = null;
  }
  if (capacitorResumeHandle) {
    void capacitorResumeHandle.remove().catch(() => {});
    capacitorResumeHandle = null;
  }
}

// ---------------------------------------------------------------------------
// Unified High-Level Actions (Keep Store + Native + PC Bridge 100% Synced)
// ---------------------------------------------------------------------------

export async function createAndScheduleReminder(
  input: CreateReminderInput
): Promise<{ item: ReminderItem; deduplicated: boolean }> {
  const result = createReminder(input);
  await syncSingleNativeReminder(result.reminder);
  armNextDueTimer();
  scheduleDebouncedBridgeSync();
  return { item: result.reminder, deduplicated: result.deduplicated };
}

export async function updateAndScheduleReminder(
  id: string,
  patch: UpdateReminderInput
): Promise<ReminderItem | null> {
  const updated = updateReminder(id, patch);
  if (!updated) return null;
  if (updated.status === 'scheduled' || updated.status === 'snoozed') {
    await syncSingleNativeReminder(updated);
  } else {
    await cancelNativeNotificationById(updated.nativeNotificationId);
    dismissActiveReminderAlert(updated.id);
  }
  scheduleDebouncedBridgeSync();
  return updated;
}

export async function handleSnoozeReminder(
  id: string,
  minutes = 10
): Promise<ReminderItem | null> {
  const updated = snoozeReminder(id, minutes);
  if (!updated) return null;
  dismissActiveReminderAlert(id);
  await syncSingleNativeReminder(updated);
  scheduleDebouncedBridgeSync();
  return updated;
}

export async function handleCompleteReminder(
  id: string
): Promise<{ reminder: ReminderItem | null; advancedToNext: boolean }> {
  const res = completeReminder(id);
  dismissActiveReminderAlert(id);
  if (res.reminder) {
    if (res.advancedToNext) {
      await syncSingleNativeReminder(res.reminder);
    } else {
      await cancelNativeNotificationById(res.reminder.nativeNotificationId);
      notifyBridgeCancel(id);
    }
    scheduleDebouncedBridgeSync();
  }
  return res;
}

export async function handleDismissRingingReminder(id: string): Promise<ReminderItem | null> {
  dismissActiveReminderAlert(id);
  const current = loadReminders().find((r) => r.id === id);
  if (!current) return null;
  if (current.status === 'ringing') {
    const res = await handleCompleteReminder(id);
    return res.reminder;
  }
  return current;
}

export async function handleDeleteReminder(id: string): Promise<ReminderItem | null> {
  const removed = deleteReminder(id);
  dismissActiveReminderAlert(id);
  if (removed) {
    await cancelNativeNotificationById(removed.nativeNotificationId);
    notifyBridgeCancel(id);
    scheduleDebouncedBridgeSync();
  }
  return removed;
}

export async function handleClearMissedReminders(): Promise<ReminderItem[]> {
  const before = loadReminders().filter((r) => r.status === 'missed');
  const next = clearMissedReminders();
  for (const item of before) {
    dismissActiveReminderAlert(item.id);
    const updated = next.find((r) => r.id === item.id);
    if (updated && updated.status === 'scheduled') {
      await syncSingleNativeReminder(updated);
    } else {
      await cancelNativeNotificationById(item.nativeNotificationId);
    }
  }
  scheduleDebouncedBridgeSync();
  return next;
}
