/**
 * Durable Reminder, Alarm & Scheduled Alert Store + Drift-Free Recurrence Engine
 *
 * - Stores canonical UTC ISO timestamps (`triggerAtUtc` & recurring anchor `baseTriggerAtUtc`)
 *   alongside IANA timezone metadata (e.g. "Asia/Kolkata").
 * - Uses atomic versioned localStorage persistence (100% offline-capable) with event
 *   subscriptions so UI, Android Capacitor Local Notifications, and Windows PC Bridge
 *   remain instantaneously synchronized.
 * - Enforces deterministic single-fire deduplication via `instanceId = "${id}_${epochMs}"`.
 */

export type ReminderKind = 'reminder' | 'alarm' | 'timer';

export type ReminderRecurrence =
  | 'none'
  | 'daily'
  | 'weekdays'
  | 'weekends'
  | 'weekly'
  | 'monthly'
  | 'interval';

export type ReminderStatus =
  | 'scheduled'
  | 'ringing'
  | 'snoozed'
  | 'completed'
  | 'missed'
  | 'cancelled';

export type ReminderPriority = 'normal' | 'urgent';

export interface ReminderItem {
  id: string;
  title: string;
  notes?: string;
  kind: ReminderKind;
  /** Canonical UTC ISO timestamp for the next active firing time */
  triggerAtUtc: string;
  /** Canonical UTC ISO anchor for recurring series so snoozing never shifts future occurrences */
  baseTriggerAtUtc: string;
  createdAtUtc: string;
  updatedAtUtc: string;
  /** IANA timezone identifier captured at creation/update (e.g., "Asia/Kolkata") */
  timezone: string;
  recurrence: ReminderRecurrence;
  /** Optional 0 (Sun) - 6 (Sat) days for weekly/custom weekday recurrence */
  daysOfWeek?: number[];
  /** Optional interval in minutes when recurrence === 'interval' */
  intervalMinutes?: number;
  status: ReminderStatus;
  snoozeCount: number;
  lastFiredInstanceId?: string;
  speakAloud: boolean;
  priority: ReminderPriority;
  /** Deterministic positive 32-bit integer hash used by Android LocalNotifications */
  nativeNotificationId: number;
}

export interface CreateReminderInput {
  title: string;
  notes?: string;
  kind?: ReminderKind;
  triggerAtUtc: string;
  timezone?: string;
  recurrence?: ReminderRecurrence;
  daysOfWeek?: number[];
  intervalMinutes?: number;
  speakAloud?: boolean;
  priority?: ReminderPriority;
}

export interface UpdateReminderInput {
  title?: string;
  notes?: string;
  kind?: ReminderKind;
  triggerAtUtc?: string;
  timezone?: string;
  recurrence?: ReminderRecurrence;
  daysOfWeek?: number[];
  intervalMinutes?: number;
  speakAloud?: boolean;
  priority?: ReminderPriority;
  status?: ReminderStatus;
}

interface StoredReminderEnvelope {
  schemaVersion: 1;
  reminders: ReminderItem[];
}

export const STORAGE_REMINDERS_KEY = 'jarvis_reminders_v1';
const STORAGE_FIRED_INSTANCES_KEY = 'jarvis_reminder_fired_instances_v1';
const MAX_REMINDERS = 250;
const MAX_FIRED_INSTANCE_IDS = 300;

type ReminderStoreListener = (reminders: ReminderItem[]) => void;
const listeners = new Set<ReminderStoreListener>();

let memoryRemindersCache: ReminderItem[] | null = null;
let memoryFiredInstancesCache: string[] | null = null;

export function getLocalTimezone(): string {
  try {
    const tz = Intl.DateTimeFormat().resolvedOptions().timeZone;
    if (tz && typeof tz === 'string') return tz;
  } catch {
    // ignore
  }
  return 'UTC';
}

/**
 * Generates exact structured local date, weekday, clock time, UTC ISO, and IANA timezone
 * for injection into every Chat, Live Voice, Background Voice, and Live Vision prompt.
 */
export function buildRichLocalTimeContext(now = new Date()): string {
  const tz = getLocalTimezone();
  try {
    const weekday = new Intl.DateTimeFormat('en-US', { weekday: 'long', timeZone: tz }).format(now);
    const localDate = new Intl.DateTimeFormat('en-CA', {
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      timeZone: tz,
    }).format(now);
    const localTime12 = new Intl.DateTimeFormat('en-US', {
      hour: 'numeric',
      minute: '2-digit',
      second: '2-digit',
      hour12: true,
      timeZone: tz,
    }).format(now);
    const localTime24 = new Intl.DateTimeFormat('en-GB', {
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
      hour12: false,
      timeZone: tz,
    }).format(now);
    const offsetMin = -now.getTimezoneOffset();
    const sign = offsetMin >= 0 ? '+' : '-';
    const absMin = Math.abs(offsetMin);
    const offH = String(Math.floor(absMin / 60)).padStart(2, '0');
    const offM = String(absMin % 60).padStart(2, '0');
    return `${weekday}, ${localDate} ${localTime12} (${localTime24} GMT${sign}${offH}:${offM}) | IANA Timezone: ${tz} | UTC ISO: ${now.toISOString()}`;
  } catch {
    return `${now.toLocaleString()} | IANA Timezone: ${tz} | UTC ISO: ${now.toISOString()}`;
  }
}

/**
 * Deterministic local parser for HTML `<input type="datetime-local">` strings (`YYYY-MM-DDTHH:mm` or `:ss`).
 * Avoids the well-known bug in older Android WebViews (API 23-27) & some Safari versions where
 * `new Date("YYYY-MM-DDTHH:mm")` parses as UTC instead of local wall-clock time.
 */
export function parseDateTimeLocalInput(value: string): Date | null {
  if (typeof value !== 'string') return null;
  const match = value
    .trim()
    .match(/^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})(?::(\d{2}))?$/);
  if (!match) return null;
  const year = Number(match[1]);
  const month = Number(match[2]);
  const day = Number(match[3]);
  const hour = Number(match[4]);
  const minute = Number(match[5]);
  const second = match[6] ? Number(match[6]) : 0;
  if (
    month < 1 ||
    month > 12 ||
    day < 1 ||
    day > 31 ||
    hour < 0 ||
    hour > 23 ||
    minute < 0 ||
    minute > 59 ||
    second < 0 ||
    second > 59
  ) {
    return null;
  }
  const d = new Date(year, month - 1, day, hour, minute, second, 0);
  // Reject overflowed calendar dates like Feb 31
  if (
    !Number.isFinite(d.getTime()) ||
    d.getFullYear() !== year ||
    d.getMonth() !== month - 1 ||
    d.getDate() !== day
  ) {
    return null;
  }
  return d;
}

/**
 * Deterministic positive 32-bit integer hash in [10000, 2147480000] for Android Notification IDs.
 */
export function computeNativeNotificationId(reminderId: string): number {
  let hash = 2166136261;
  for (let i = 0; i < reminderId.length; i += 1) {
    hash ^= reminderId.charCodeAt(i);
    hash = Math.imul(hash, 16777619);
  }
  const positive = Math.abs(hash | 0);
  return 10000 + (positive % 2147460000);
}

/**
 * Canonical single-fire instance identifier for cross-layer deduplication.
 */
export function computeReminderInstanceId(
  reminderId: string,
  triggerAtUtcOrMs: string | number
): string {
  const epochMs =
    typeof triggerAtUtcOrMs === 'number'
      ? Math.floor(triggerAtUtcOrMs)
      : Date.parse(triggerAtUtcOrMs);
  const safeEpoch = Number.isFinite(epochMs) ? epochMs : 0;
  return `${reminderId}_${safeEpoch}`;
}

function createReminderId(): string {
  return `rem_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 7)}`;
}

function sanitizeKind(raw: unknown): ReminderKind {
  return raw === 'alarm' || raw === 'timer' ? raw : 'reminder';
}

function sanitizePriority(raw: unknown, kind: ReminderKind): ReminderPriority {
  if (raw === 'urgent') return 'urgent';
  if (raw === 'normal') return 'normal';
  return kind === 'alarm' ? 'urgent' : 'normal';
}

function sanitizeRecurrence(raw: unknown): ReminderRecurrence {
  switch (raw) {
    case 'daily':
    case 'weekdays':
    case 'weekends':
    case 'weekly':
    case 'monthly':
    case 'interval':
      return raw;
    default:
      return 'none';
  }
}

function sanitizeStatus(raw: unknown): ReminderStatus {
  switch (raw) {
    case 'scheduled':
    case 'ringing':
    case 'snoozed':
    case 'completed':
    case 'missed':
    case 'cancelled':
      return raw;
    default:
      return 'scheduled';
  }
}

function sanitizeDaysOfWeek(raw: unknown): number[] | undefined {
  if (!Array.isArray(raw)) return undefined;
  const set = new Set<number>();
  for (const item of raw) {
    const n = Number(item);
    if (Number.isInteger(n) && n >= 0 && n <= 6) set.add(n);
  }
  const arr = Array.from(set).sort((a, b) => a - b);
  return arr.length > 0 ? arr : undefined;
}

function sanitizeReminder(raw: unknown): ReminderItem | null {
  if (!raw || typeof raw !== 'object') return null;
  const r = raw as Partial<ReminderItem>;
  const id = typeof r.id === 'string' && r.id.trim() ? r.id.trim() : createReminderId();
  const title = typeof r.title === 'string' ? r.title.trim().slice(0, 180) : '';
  if (!title) return null;

  const triggerMs = typeof r.triggerAtUtc === 'string' ? Date.parse(r.triggerAtUtc) : NaN;
  if (!Number.isFinite(triggerMs)) return null;

  const baseMs = typeof r.baseTriggerAtUtc === 'string' ? Date.parse(r.baseTriggerAtUtc) : NaN;
  const createdMs = typeof r.createdAtUtc === 'string' ? Date.parse(r.createdAtUtc) : Date.now();
  const updatedMs = typeof r.updatedAtUtc === 'string' ? Date.parse(r.updatedAtUtc) : createdMs;

  const kind = sanitizeKind(r.kind);
  const recurrence = sanitizeRecurrence(r.recurrence);
  const intervalMinutes =
    recurrence === 'interval'
      ? Math.max(1, Math.min(10080, Math.round(Number(r.intervalMinutes) || 60)))
      : undefined;

  return {
    id,
    title,
    ...(typeof r.notes === 'string' && r.notes.trim() ? { notes: r.notes.trim().slice(0, 400) } : {}),
    kind,
    triggerAtUtc: new Date(triggerMs).toISOString(),
    baseTriggerAtUtc: new Date(Number.isFinite(baseMs) ? baseMs : triggerMs).toISOString(),
    createdAtUtc: new Date(Number.isFinite(createdMs) ? createdMs : Date.now()).toISOString(),
    updatedAtUtc: new Date(Number.isFinite(updatedMs) ? updatedMs : Date.now()).toISOString(),
    timezone: typeof r.timezone === 'string' && r.timezone.trim() ? r.timezone.trim() : getLocalTimezone(),
    recurrence,
    ...(recurrence === 'weekly' ? { daysOfWeek: sanitizeDaysOfWeek(r.daysOfWeek) } : {}),
    ...(intervalMinutes ? { intervalMinutes } : {}),
    status: sanitizeStatus(r.status),
    snoozeCount: Math.max(0, Math.round(Number(r.snoozeCount) || 0)),
    ...(typeof r.lastFiredInstanceId === 'string' && r.lastFiredInstanceId.trim()
      ? { lastFiredInstanceId: r.lastFiredInstanceId.trim() }
      : {}),
    speakAloud: typeof r.speakAloud === 'boolean' ? r.speakAloud : true,
    priority: sanitizePriority(r.priority, kind),
    nativeNotificationId:
      typeof r.nativeNotificationId === 'number' && Number.isInteger(r.nativeNotificationId) && r.nativeNotificationId > 0
        ? r.nativeNotificationId
        : computeNativeNotificationId(id),
  };
}

function sortReminders(items: ReminderItem[]): ReminderItem[] {
  const rank = (status: ReminderStatus): number => {
    switch (status) {
      case 'ringing':
        return 0;
      case 'missed':
        return 1;
      case 'snoozed':
        return 2;
      case 'scheduled':
        return 3;
      case 'completed':
        return 4;
      case 'cancelled':
        return 5;
      default:
        return 6;
    }
  };
  return [...items].sort((a, b) => {
    const rDiff = rank(a.status) - rank(b.status);
    if (rDiff !== 0) return rDiff;
    const aMs = Date.parse(a.triggerAtUtc) || 0;
    const bMs = Date.parse(b.triggerAtUtc) || 0;
    // Upcoming ascending; completed/cancelled newest first
    if (rank(a.status) <= 3) return aMs - bMs;
    return bMs - aMs;
  });
}

function readFiredInstances(): string[] {
  if (memoryFiredInstancesCache) return memoryFiredInstancesCache;
  if (typeof window === 'undefined') {
    memoryFiredInstancesCache = [];
    return memoryFiredInstancesCache;
  }
  try {
    const raw = window.localStorage.getItem(STORAGE_FIRED_INSTANCES_KEY);
    if (!raw) {
      memoryFiredInstancesCache = [];
      return memoryFiredInstancesCache;
    }
    const parsed = JSON.parse(raw);
    memoryFiredInstancesCache = Array.isArray(parsed)
      ? parsed.filter((x): x is string => typeof x === 'string' && x.length > 0).slice(-MAX_FIRED_INSTANCE_IDS)
      : [];
  } catch {
    memoryFiredInstancesCache = [];
  }
  return memoryFiredInstancesCache;
}

function persistFiredInstances(ids: string[]): void {
  const trimmed = ids.slice(-MAX_FIRED_INSTANCE_IDS);
  memoryFiredInstancesCache = trimmed;
  if (typeof window !== 'undefined') {
    try {
      window.localStorage.setItem(STORAGE_FIRED_INSTANCES_KEY, JSON.stringify(trimmed));
    } catch {
      // ignore storage quota
    }
  }
}

export function hasInstanceFired(instanceId: string): boolean {
  if (!instanceId) return false;
  return readFiredInstances().includes(instanceId);
}

/**
 * Atomically claims a reminder instanceId so it fires at most once across
 * Foreground Scheduler, Android Local Notifications, and Windows PC Bridge.
 * Returns `true` if newly claimed, `false` if already claimed.
 */
export function claimFiredInstance(instanceId: string): boolean {
  if (!instanceId) return false;
  const current = readFiredInstances();
  if (current.includes(instanceId)) {
    return false;
  }
  persistFiredInstances([...current, instanceId]);
  return true;
}

export function getClaimedInstanceIds(): string[] {
  return [...readFiredInstances()];
}

export function loadReminders(bypassCache = false): ReminderItem[] {
  if (!bypassCache && memoryRemindersCache) {
    return memoryRemindersCache;
  }
  if (typeof window === 'undefined') {
    memoryRemindersCache = memoryRemindersCache ?? [];
    return memoryRemindersCache;
  }
  try {
    const raw = window.localStorage.getItem(STORAGE_REMINDERS_KEY);
    if (!raw) {
      memoryRemindersCache = [];
      return memoryRemindersCache;
    }
    const parsed = JSON.parse(raw) as StoredReminderEnvelope | ReminderItem[];
    const list = Array.isArray(parsed)
      ? parsed
      : parsed && typeof parsed === 'object' && Array.isArray(parsed.reminders)
        ? parsed.reminders
        : [];
    const cleaned = sortReminders(
      list
        .map(sanitizeReminder)
        .filter((item): item is ReminderItem => Boolean(item))
        .slice(0, MAX_REMINDERS)
    );
    memoryRemindersCache = cleaned;
    return cleaned;
  } catch {
    memoryRemindersCache = [];
    return memoryRemindersCache;
  }
}

function persistAndNotify(items: ReminderItem[]): ReminderItem[] {
  const sorted = sortReminders(items).slice(0, MAX_REMINDERS);
  memoryRemindersCache = sorted;
  if (typeof window !== 'undefined') {
    try {
      const envelope: StoredReminderEnvelope = {
        schemaVersion: 1,
        reminders: sorted,
      };
      window.localStorage.setItem(STORAGE_REMINDERS_KEY, JSON.stringify(envelope));
    } catch {
      // ignore storage quota errors
    }
  }
  listeners.forEach((listener) => {
    try {
      listener(sorted);
    } catch {
      // isolate subscriber errors
    }
  });
  return sorted;
}

export function subscribeReminders(listener: ReminderStoreListener): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

/**
 * Reset in-memory caches (useful for tests or after vault restore).
 */
export function reloadRemindersFromStorage(): ReminderItem[] {
  memoryRemindersCache = null;
  memoryFiredInstancesCache = null;
  const loaded = loadReminders(true);
  listeners.forEach((listener) => {
    try {
      listener(loaded);
    } catch {
      // ignore
    }
  });
  return loaded;
}

/**
 * Helper to extract local wall-clock calendar parts in a given IANA timezone.
 */
function getZonedWallParts(
  date: Date,
  timeZone: string
): { year: number; month: number; day: number; hour: number; minute: number; second: number; weekday: number } {
  try {
    const fmt = new Intl.DateTimeFormat('en-US', {
      timeZone,
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
      weekday: 'short',
      hour12: false,
    });
    const parts = fmt.formatToParts(date);
    const map: Record<string, string> = {};
    for (const p of parts) {
      if (p.type !== 'literal') map[p.type] = p.value;
    }
    const wdMap: Record<string, number> = {
      Sun: 0,
      Mon: 1,
      Tue: 2,
      Wed: 3,
      Thu: 4,
      Fri: 5,
      Sat: 6,
    };
    return {
      year: Number(map.year) || date.getFullYear(),
      month: Number(map.month) || date.getMonth() + 1,
      day: Number(map.day) || date.getDate(),
      hour: Number(map.hour) % 24,
      minute: Number(map.minute) || 0,
      second: Number(map.second) || 0,
      weekday: wdMap[map.weekday] ?? date.getDay(),
    };
  } catch {
    return {
      year: date.getFullYear(),
      month: date.getMonth() + 1,
      day: date.getDate(),
      hour: date.getHours(),
      minute: date.getMinutes(),
      second: date.getSeconds(),
      weekday: date.getDay(),
    };
  }
}

/**
 * Converts a target wall-clock date/time in `timeZone` back into an exact UTC epoch ms
 * (handling DST transitions without wall-clock drift).
 */
function zonedWallToUtcMs(
  parts: { year: number; month: number; day: number; hour: number; minute: number; second: number },
  timeZone: string
): number {
  const utcGuess = Date.UTC(
    parts.year,
    parts.month - 1,
    parts.day,
    parts.hour,
    parts.minute,
    parts.second,
    0
  );
  // Two-pass fixed-point refinement resolves IANA timezone offset accurately even across DST boundaries
  let candidate = utcGuess;
  for (let pass = 0; pass < 2; pass += 1) {
    const actual = getZonedWallParts(new Date(candidate), timeZone);
    const actualAsUtc = Date.UTC(
      actual.year,
      actual.month - 1,
      actual.day,
      actual.hour,
      actual.minute,
      actual.second,
      0
    );
    const diff = utcGuess - actualAsUtc;
    if (diff === 0) break;
    candidate += diff;
  }
  return candidate;
}

function daysInMonth(year: number, month1Based: number): number {
  return new Date(Date.UTC(year, month1Based, 0)).getUTCDate();
}

function addCalendarDays(
  parts: { year: number; month: number; day: number },
  deltaDays: number
): { year: number; month: number; day: number; weekday: number } {
  const d = new Date(Date.UTC(parts.year, parts.month - 1, parts.day + deltaDays));
  return {
    year: d.getUTCFullYear(),
    month: d.getUTCMonth() + 1,
    day: d.getUTCDate(),
    weekday: d.getUTCDay(),
  };
}

/**
 * Deterministic, drift-free recurrence calculator.
 * Always computes from `reminder.baseTriggerAtUtc` (original series wall-clock anchor),
 * guaranteeing that snoozing one occurrence NEVER shifts future scheduled times.
 */
export function computeNextOccurrence(
  reminder: Pick<
    ReminderItem,
    'baseTriggerAtUtc' | 'triggerAtUtc' | 'timezone' | 'recurrence' | 'daysOfWeek' | 'intervalMinutes'
  >,
  afterDateMs = Date.now()
): string | null {
  if (reminder.recurrence === 'none') return null;

  const anchorMs = Date.parse(reminder.baseTriggerAtUtc || reminder.triggerAtUtc);
  if (!Number.isFinite(anchorMs)) return null;

  const tz = reminder.timezone || getLocalTimezone();

  // Interval recurrence: advance by exact multiples of intervalMinutes from anchor without drift
  if (reminder.recurrence === 'interval') {
    const stepMs = Math.max(1, Math.round(reminder.intervalMinutes || 60)) * 60_000;
    if (anchorMs > afterDateMs) {
      return new Date(anchorMs).toISOString();
    }
    const steps = Math.floor((afterDateMs - anchorMs) / stepMs) + 1;
    return new Date(anchorMs + steps * stepMs).toISOString();
  }

  const anchorWall = getZonedWallParts(new Date(anchorMs), tz);
  const afterWall = getZonedWallParts(new Date(afterDateMs), tz);

  if (reminder.recurrence === 'monthly') {
    const anchorDay = anchorWall.day;
    let totalMonths =
      Math.max(
        anchorWall.year * 12 + (anchorWall.month - 1),
        afterWall.year * 12 + (afterWall.month - 1)
      );

    for (let guard = 0; guard < 24; guard += 1) {
      const year = Math.floor(totalMonths / 12);
      const month = (totalMonths % 12) + 1;
      const clampedDay = Math.min(anchorDay, daysInMonth(year, month));
      const candidateMs = zonedWallToUtcMs(
        {
          year,
          month,
          day: clampedDay,
          hour: anchorWall.hour,
          minute: anchorWall.minute,
          second: anchorWall.second,
        },
        tz
      );
      if (candidateMs > afterDateMs) {
        return new Date(candidateMs).toISOString();
      }
      totalMonths += 1;
    }
    return null;
  }

  // Daily, Weekdays, Weekends, Weekly
  const allowedWeekdays: Set<number> =
    reminder.recurrence === 'daily'
      ? new Set([0, 1, 2, 3, 4, 5, 6])
      : reminder.recurrence === 'weekdays'
        ? new Set([1, 2, 3, 4, 5])
        : reminder.recurrence === 'weekends'
          ? new Set([0, 6])
          : new Set(
              reminder.daysOfWeek && reminder.daysOfWeek.length > 0
                ? reminder.daysOfWeek
                : [anchorWall.weekday]
            );

  // Start checking from max(anchor date, afterDate's local date) so large gaps compute in O(1)
  const startBase =
    anchorMs > afterDateMs
      ? { year: anchorWall.year, month: anchorWall.month, day: anchorWall.day }
      : { year: afterWall.year, month: afterWall.month, day: afterWall.day };

  for (let delta = 0; delta <= 14; delta += 1) {
    const cal = addCalendarDays(startBase, delta);
    if (!allowedWeekdays.has(cal.weekday)) continue;
    const candidateMs = zonedWallToUtcMs(
      {
        year: cal.year,
        month: cal.month,
        day: cal.day,
        hour: anchorWall.hour,
        minute: anchorWall.minute,
        second: anchorWall.second,
      },
      tz
    );
    if (candidateMs > afterDateMs) {
      return new Date(candidateMs).toISOString();
    }
  }
  return null;
}

export function createReminder(input: CreateReminderInput): {
  reminder: ReminderItem;
  deduplicated: boolean;
} {
  const title = input.title.trim().slice(0, 180);
  if (!title) {
    throw new Error('Reminder title cannot be empty.');
  }
  const triggerMs = Date.parse(input.triggerAtUtc);
  if (!Number.isFinite(triggerMs)) {
    throw new Error('Invalid trigger timestamp.');
  }
  const now = Date.now();
  if (triggerMs <= now - 5_000) {
    throw new Error('Trigger time must be in the future.');
  }

  const existing = loadReminders();
  const normalizedTitle = title.toLowerCase();

  // Guard against duplicate rapid requests (same title within 60 seconds of same trigger time)
  const duplicate = existing.find(
    (item) =>
      (item.status === 'scheduled' || item.status === 'snoozed') &&
      item.title.toLowerCase() === normalizedTitle &&
      Math.abs(Date.parse(item.triggerAtUtc) - triggerMs) <= 60_000
  );
  if (duplicate) {
    return { reminder: duplicate, deduplicated: true };
  }

  const id = createReminderId();
  const kind = sanitizeKind(input.kind);
  const recurrence = sanitizeRecurrence(input.recurrence);
  const nowIso = new Date(now).toISOString();
  const triggerIso = new Date(triggerMs).toISOString();
  const tz = input.timezone?.trim() || getLocalTimezone();

  const reminder: ReminderItem = {
    id,
    title,
    ...(input.notes?.trim() ? { notes: input.notes.trim().slice(0, 400) } : {}),
    kind,
    triggerAtUtc: triggerIso,
    baseTriggerAtUtc: triggerIso,
    createdAtUtc: nowIso,
    updatedAtUtc: nowIso,
    timezone: tz,
    recurrence,
    ...(recurrence === 'weekly' && input.daysOfWeek?.length
      ? { daysOfWeek: sanitizeDaysOfWeek(input.daysOfWeek) }
      : {}),
    ...(recurrence === 'interval'
      ? { intervalMinutes: Math.max(1, Math.min(10080, Math.round(Number(input.intervalMinutes) || 60))) }
      : {}),
    status: 'scheduled',
    snoozeCount: 0,
    speakAloud: typeof input.speakAloud === 'boolean' ? input.speakAloud : true,
    priority: sanitizePriority(input.priority, kind),
    nativeNotificationId: computeNativeNotificationId(id),
  };

  persistAndNotify([reminder, ...existing]);
  return { reminder, deduplicated: false };
}

export function updateReminder(id: string, patch: UpdateReminderInput): ReminderItem | null {
  const existing = loadReminders();
  const idx = existing.findIndex((r) => r.id === id);
  if (idx === -1) return null;

  const current = existing[idx];
  let nextTriggerIso = current.triggerAtUtc;
  let nextBaseIso = current.baseTriggerAtUtc;

  if (typeof patch.triggerAtUtc === 'string') {
    const parsedMs = Date.parse(patch.triggerAtUtc);
    if (!Number.isFinite(parsedMs)) {
      throw new Error('Invalid trigger timestamp.');
    }
    if (parsedMs <= Date.now() - 5_000) {
      throw new Error('Updated trigger time must be in the future.');
    }
    nextTriggerIso = new Date(parsedMs).toISOString();
    // Explicit user reschedule updates the series anchor as well
    nextBaseIso = nextTriggerIso;
  }

  const nextKind = patch.kind !== undefined ? sanitizeKind(patch.kind) : current.kind;
  const nextRecurrence =
    patch.recurrence !== undefined ? sanitizeRecurrence(patch.recurrence) : current.recurrence;

  const updated: ReminderItem = {
    ...current,
    ...(patch.title !== undefined && patch.title.trim()
      ? { title: patch.title.trim().slice(0, 180) }
      : {}),
    ...(patch.notes !== undefined
      ? patch.notes.trim()
        ? { notes: patch.notes.trim().slice(0, 400) }
        : { notes: undefined }
      : {}),
    kind: nextKind,
    triggerAtUtc: nextTriggerIso,
    baseTriggerAtUtc: nextBaseIso,
    timezone: patch.timezone?.trim() || current.timezone,
    recurrence: nextRecurrence,
    daysOfWeek:
      nextRecurrence === 'weekly'
        ? patch.daysOfWeek !== undefined
          ? sanitizeDaysOfWeek(patch.daysOfWeek)
          : current.daysOfWeek
        : undefined,
    intervalMinutes:
      nextRecurrence === 'interval'
        ? Math.max(
            1,
            Math.min(10080, Math.round(Number(patch.intervalMinutes ?? current.intervalMinutes) || 60))
          )
        : undefined,
    speakAloud: typeof patch.speakAloud === 'boolean' ? patch.speakAloud : current.speakAloud,
    priority: patch.priority !== undefined ? sanitizePriority(patch.priority, nextKind) : current.priority,
    status:
      patch.status !== undefined
        ? sanitizeStatus(patch.status)
        : patch.triggerAtUtc !== undefined
          ? 'scheduled'
          : current.status,
    updatedAtUtc: new Date().toISOString(),
  };

  const next = [...existing];
  next[idx] = updated;
  persistAndNotify(next);
  return updated;
}

/**
 * Snoozes a single occurrence by `minutes` WITHOUT shifting `baseTriggerAtUtc`,
 * so recurring schedules stay locked to their original time of day.
 */
export function snoozeReminder(id: string, minutes = 10, nowMs = Date.now()): ReminderItem | null {
  const existing = loadReminders();
  const idx = existing.findIndex((r) => r.id === id);
  if (idx === -1) return null;

  const current = existing[idx];
  const clampedMins = Math.max(1, Math.min(1440, Math.round(minutes)));
  const snoozedIso = new Date(nowMs + clampedMins * 60_000).toISOString();

  const updated: ReminderItem = {
    ...current,
    triggerAtUtc: snoozedIso,
    // Intentionally preserve current.baseTriggerAtUtc so recurring schedules NEVER drift
    status: 'snoozed',
    snoozeCount: current.snoozeCount + 1,
    updatedAtUtc: new Date(nowMs).toISOString(),
  };

  const next = [...existing];
  next[idx] = updated;
  persistAndNotify(next);
  return updated;
}

/**
 * Marks a reminder done. If recurring, automatically advances to the next drift-free
 * future occurrence anchored to `baseTriggerAtUtc`.
 */
export function completeReminder(
  id: string,
  nowMs = Date.now()
): { reminder: ReminderItem | null; advancedToNext: boolean } {
  const existing = loadReminders();
  const idx = existing.findIndex((r) => r.id === id);
  if (idx === -1) return { reminder: null, advancedToNext: false };

  const current = existing[idx];
  const instanceId = computeReminderInstanceId(current.id, current.triggerAtUtc);
  claimFiredInstance(instanceId);

  if (current.recurrence !== 'none') {
    const nextUtc = computeNextOccurrence(current, nowMs);
    if (nextUtc) {
      const updated: ReminderItem = {
        ...current,
        triggerAtUtc: nextUtc,
        status: 'scheduled',
        snoozeCount: 0,
        lastFiredInstanceId: instanceId,
        updatedAtUtc: new Date(nowMs).toISOString(),
      };
      const next = [...existing];
      next[idx] = updated;
      persistAndNotify(next);
      return { reminder: updated, advancedToNext: true };
    }
  }

  const updated: ReminderItem = {
    ...current,
    status: 'completed',
    lastFiredInstanceId: instanceId,
    updatedAtUtc: new Date(nowMs).toISOString(),
  };
  const next = [...existing];
  next[idx] = updated;
  persistAndNotify(next);
  return { reminder: updated, advancedToNext: false };
}

export function markReminderRinging(id: string, instanceId: string): ReminderItem | null {
  const existing = loadReminders();
  const idx = existing.findIndex((r) => r.id === id);
  if (idx === -1) return null;

  const current = existing[idx];
  const updated: ReminderItem = {
    ...current,
    status: 'ringing',
    lastFiredInstanceId: instanceId,
    updatedAtUtc: new Date().toISOString(),
  };
  const next = [...existing];
  next[idx] = updated;
  persistAndNotify(next);
  return updated;
}

export function markReminderMissed(id: string): ReminderItem | null {
  const existing = loadReminders();
  const idx = existing.findIndex((r) => r.id === id);
  if (idx === -1) return null;

  const current = existing[idx];
  const instanceId = computeReminderInstanceId(current.id, current.triggerAtUtc);
  claimFiredInstance(instanceId);

  const updated: ReminderItem = {
    ...current,
    status: 'missed',
    lastFiredInstanceId: instanceId,
    updatedAtUtc: new Date().toISOString(),
  };
  const next = [...existing];
  next[idx] = updated;
  persistAndNotify(next);
  return updated;
}

export function deleteReminder(id: string): ReminderItem | null {
  const existing = loadReminders();
  const target = existing.find((r) => r.id === id) || null;
  if (!target) return null;
  const next = existing.filter((r) => r.id !== id);
  persistAndNotify(next);
  return target;
}

export function clearMissedReminders(nowMs = Date.now()): ReminderItem[] {
  const existing = loadReminders();
  let changed = false;
  const next = existing.map((item) => {
    if (item.status !== 'missed') return item;
    changed = true;
    if (item.recurrence !== 'none') {
      const nextUtc = computeNextOccurrence(item, nowMs);
      if (nextUtc) {
        return {
          ...item,
          triggerAtUtc: nextUtc,
          status: 'scheduled' as const,
          snoozeCount: 0,
          updatedAtUtc: new Date(nowMs).toISOString(),
        };
      }
    }
    return {
      ...item,
      status: 'completed' as const,
      updatedAtUtc: new Date(nowMs).toISOString(),
    };
  });
  return changed ? persistAndNotify(next) : existing;
}

export type ReminderListFilter = 'upcoming' | 'today' | 'missed' | 'completed' | 'all';

export function filterReminders(
  reminders: ReminderItem[],
  filter: ReminderListFilter = 'upcoming',
  nowMs = Date.now()
): ReminderItem[] {
  const tz = getLocalTimezone();
  const todayParts = getZonedWallParts(new Date(nowMs), tz);

  switch (filter) {
    case 'upcoming':
      return reminders.filter(
        (r) => r.status === 'scheduled' || r.status === 'snoozed' || r.status === 'ringing'
      );
    case 'today':
      return reminders.filter((r) => {
        if (r.status === 'cancelled') return false;
        const p = getZonedWallParts(new Date(Date.parse(r.triggerAtUtc)), tz);
        return (
          p.year === todayParts.year &&
          p.month === todayParts.month &&
          p.day === todayParts.day
        );
      });
    case 'missed':
      return reminders.filter((r) => r.status === 'missed');
    case 'completed':
      return reminders.filter((r) => r.status === 'completed');
    case 'all':
    default:
      return reminders.filter((r) => r.status !== 'cancelled');
  }
}

/**
 * Matches a reminder by exact ID or smart fuzzy title search across active/missed reminders.
 */
export function findRemindersByIdOrQuery(
  idOrQuery: string,
  includeCompleted = false
): { exactMatch: ReminderItem | null; matches: ReminderItem[] } {
  const q = idOrQuery.trim();
  if (!q) return { exactMatch: null, matches: [] };

  const all = loadReminders();
  const pool = includeCompleted
    ? all.filter((r) => r.status !== 'cancelled')
    : all.filter((r) => r.status !== 'cancelled' && r.status !== 'completed');

  const byId = all.find((r) => r.id === q);
  if (byId) return { exactMatch: byId, matches: [byId] };

  const qLower = q.toLowerCase();
  const exactTitle = pool.filter((r) => r.title.toLowerCase() === qLower);
  if (exactTitle.length === 1) {
    return { exactMatch: exactTitle[0], matches: exactTitle };
  }
  if (exactTitle.length > 1) {
    return { exactMatch: null, matches: exactTitle };
  }

  const qTokens = qLower
    .replace(/[^a-z0-9\u0900-\u097f\u0980-\u09ff\s]/g, ' ')
    .split(/\s+/)
    .filter((t) => t.length >= 2);

  const scored = pool
    .map((item) => {
      const hay = `${item.title} ${item.notes || ''}`.toLowerCase();
      let score = 0;
      if (hay.includes(qLower)) score += 10;
      for (const tok of qTokens) {
        if (hay.includes(tok)) score += 3;
      }
      return { item, score };
    })
    .filter((s) => s.score > 0)
    .sort((a, b) => b.score - a.score);

  if (scored.length === 0) return { exactMatch: null, matches: [] };
  if (scored.length === 1) return { exactMatch: scored[0].item, matches: [scored[0].item] };
  // Clear leader if top score significantly outperforms runner-up
  if (scored[0].score >= scored[1].score + 6) {
    return { exactMatch: scored[0].item, matches: scored.map((s) => s.item) };
  }
  return { exactMatch: null, matches: scored.slice(0, 5).map((s) => s.item) };
}

export function formatReminderLocalTime(isoUtc: string, timezone?: string): string {
  const ms = Date.parse(isoUtc);
  if (!Number.isFinite(ms)) return isoUtc;
  const tz = timezone || getLocalTimezone();
  const d = new Date(ms);
  const now = new Date();
  const nowParts = getZonedWallParts(now, tz);
  const targetParts = getZonedWallParts(d, tz);
  const tomorrow = addCalendarDays(nowParts, 1);

  try {
    const timeStr = new Intl.DateTimeFormat('en-US', {
      hour: 'numeric',
      minute: '2-digit',
      hour12: true,
      timeZone: tz,
    }).format(d);

    if (
      targetParts.year === nowParts.year &&
      targetParts.month === nowParts.month &&
      targetParts.day === nowParts.day
    ) {
      return `Today, ${timeStr}`;
    }
    if (
      targetParts.year === tomorrow.year &&
      targetParts.month === tomorrow.month &&
      targetParts.day === tomorrow.day
    ) {
      return `Tomorrow, ${timeStr}`;
    }
    const dateStr = new Intl.DateTimeFormat('en-IN', {
      weekday: 'short',
      day: '2-digit',
      month: 'short',
      timeZone: tz,
    }).format(d);
    return `${dateStr}, ${timeStr}`;
  } catch {
    return d.toLocaleString();
  }
}

export function formatReminderCountdown(isoUtc: string, nowMs = Date.now()): string {
  const ms = Date.parse(isoUtc);
  if (!Number.isFinite(ms)) return '';
  const diffSec = Math.round((ms - nowMs) / 1000);
  if (diffSec <= 0) return 'Due now';
  if (diffSec < 60) return `in ${diffSec}s`;
  const mins = Math.floor(diffSec / 60);
  if (mins < 60) return `in ${mins}m`;
  const hrs = Math.floor(mins / 60);
  const remMins = mins % 60;
  if (hrs < 24) return remMins > 0 ? `in ${hrs}h ${remMins}m` : `in ${hrs}h`;
  const days = Math.floor(hrs / 24);
  const remHrs = hrs % 24;
  return remHrs > 0 ? `in ${days}d ${remHrs}h` : `in ${days}d`;
}

export function formatRecurrenceLabel(
  recurrence: ReminderRecurrence,
  intervalMinutes?: number
): string {
  switch (recurrence) {
    case 'daily':
      return 'Daily';
    case 'weekdays':
      return 'Weekdays';
    case 'weekends':
      return 'Weekends';
    case 'weekly':
      return 'Weekly';
    case 'monthly':
      return 'Monthly';
    case 'interval':
      return intervalMinutes && intervalMinutes % 60 === 0
        ? `Every ${intervalMinutes / 60}h`
        : `Every ${intervalMinutes || 60}m`;
    default:
      return 'One-time';
  }
}
