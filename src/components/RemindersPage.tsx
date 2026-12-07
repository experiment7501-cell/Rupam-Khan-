import React, { useEffect, useMemo, useState } from 'react';
import {
  AlertCircle,
  ArrowLeft,
  Check,
  Clock,
  Pencil,
  Plus,
  Trash2,
  Volume2,
  VolumeX,
  X,
} from 'lucide-react';
import { haptics } from '../lib/haptics';
import {
  filterReminders,
  formatRecurrenceLabel,
  formatReminderCountdown,
  formatReminderLocalTime,
  getLocalTimezone,
  loadReminders,
  parseDateTimeLocalInput,
  subscribeReminders,
  type ReminderItem,
  type ReminderKind,
  type ReminderListFilter,
  type ReminderPriority,
  type ReminderRecurrence,
} from '../lib/reminderStore';
import {
  createAndScheduleReminder,
  getNativeNotificationPermissionState,
  getWebNotificationPermissionState,
  handleClearMissedReminders,
  handleCompleteReminder,
  handleDeleteReminder,
  handleSnoozeReminder,
  requestNativeNotificationPermission,
  requestWebNotificationPermission,
  updateAndScheduleReminder,
  type NativeNotificationPermissionState,
  type WebNotificationPermissionState,
} from '../lib/reminderScheduler';
import {
  getNativePermissionsStatus,
  requestNativeUnrestrictedBattery,
} from '../lib/automationBridge';
import { ClaySegmentedControl, ClayStepper } from './ClayControls';
import { ClayDateTimePicker } from './ClayDateTimePicker';
import { ClayEmptyState } from './ClayEmptyState';
import { ClaySelect, type ClaySelectOption } from './ClaySelect';
import {
  IconAlarmClock,
  IconReminderBell,
  IconRepeatCycle,
} from './DesktopIcons';

export interface RemindersPageProps {
  mode: 'mobile' | 'desktop';
  initialFilter?: ReminderListFilter;
  highlightId?: string | null;
  onBack?: () => void;
}

const FILTER_TABS: Array<{ id: ReminderListFilter; label: string }> = [
  { id: 'upcoming', label: 'Upcoming' },
  { id: 'missed', label: 'Missed' },
  { id: 'completed', label: 'Completed' },
  { id: 'all', label: 'All' },
];

const RECURRENCE_OPTIONS: ReadonlyArray<ClaySelectOption<ReminderRecurrence>> = [
  {
    value: 'none',
    label: 'One-time',
    description: 'Fires once at the chosen time',
    icon: <Clock size={13} />,
  },
  {
    value: 'daily',
    label: 'Daily',
    description: 'Repeats every day',
    icon: <IconRepeatCycle size={13} />,
  },
  {
    value: 'weekdays',
    label: 'Weekdays',
    description: 'Monday through Friday',
    icon: <IconRepeatCycle size={13} />,
  },
  {
    value: 'weekends',
    label: 'Weekends',
    description: 'Saturday & Sunday',
    icon: <IconRepeatCycle size={13} />,
  },
  {
    value: 'weekly',
    label: 'Weekly',
    description: 'Once every week on this day',
    icon: <IconRepeatCycle size={13} />,
  },
  {
    value: 'monthly',
    label: 'Monthly',
    description: 'Same day every month',
    icon: <IconRepeatCycle size={13} />,
  },
  {
    value: 'interval',
    label: 'Custom Interval',
    description: 'Repeat after fixed minutes',
    icon: <IconRepeatCycle size={13} />,
  },
];

const INTERVAL_PRESETS = [
  { value: 15, label: '15m' },
  { value: 30, label: '30m' },
  { value: 60, label: '1h' },
  { value: 120, label: '2h' },
] as const;

function toDateTimeLocalValue(date: Date): string {
  const y = date.getFullYear();
  const m = String(date.getMonth() + 1).padStart(2, '0');
  const d = String(date.getDate()).padStart(2, '0');
  const hh = String(date.getHours()).padStart(2, '0');
  const mm = String(date.getMinutes()).padStart(2, '0');
  return `${y}-${m}-${d}T${hh}:${mm}`;
}

function defaultFutureDateTimeLocal(offsetMinutes = 30): string {
  return toDateTimeLocalValue(new Date(Date.now() + offsetMinutes * 60_000));
}

export const RemindersPage: React.FC<RemindersPageProps> = ({
  mode,
  initialFilter = 'upcoming',
  highlightId = null,
  onBack,
}) => {
  const [reminders, setReminders] = useState<ReminderItem[]>(() => loadReminders());
  const [activeFilter, setActiveFilter] = useState<ReminderListFilter>(initialFilter);
  const [nowMs, setNowMs] = useState<number>(() => Date.now());
  const [nativePerm, setNativePerm] = useState<NativeNotificationPermissionState>('web');
  const [webPerm, setWebPerm] = useState<WebNotificationPermissionState>(() =>
    getWebNotificationPermissionState()
  );
  const [batteryRestricted, setBatteryRestricted] = useState<boolean>(false);
  const [formOpen, setFormOpen] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [snoozeMenuId, setSnoozeMenuId] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  // Form fields
  const [title, setTitle] = useState('');
  const [notes, setNotes] = useState('');
  const [dateTimeLocal, setDateTimeLocal] = useState(() => defaultFutureDateTimeLocal(30));
  const [kind, setKind] = useState<ReminderKind>('reminder');
  const [priority, setPriority] = useState<ReminderPriority>('normal');
  const [recurrence, setRecurrence] = useState<ReminderRecurrence>('none');
  const [intervalMinutes, setIntervalMinutes] = useState<number>(60);
  const [speakAloud, setSpeakAloud] = useState<boolean>(true);

  useEffect(() => {
    setActiveFilter(initialFilter);
  }, [initialFilter]);

  useEffect(() => {
    const unsub = subscribeReminders((next) => setReminders(next));
    void getNativeNotificationPermissionState().then(setNativePerm);
    setWebPerm(getWebNotificationPermissionState());
    void getNativePermissionsStatus().then((status) => {
      if (status) {
        setBatteryRestricted(status.batteryUnrestricted === false);
      }
    });
    return () => {
      unsub();
    };
  }, []);

  // Battery-conscious UI countdown tick: 1s only when an active reminder is within 2 minutes, else 15s
  useEffect(() => {
    const hasImminent = reminders.some((r) => {
      if (r.status !== 'scheduled' && r.status !== 'snoozed' && r.status !== 'ringing') {
        return false;
      }
      const diff = Date.parse(r.triggerAtUtc) - Date.now();
      return diff <= 120_000;
    });
    const intervalMs = hasImminent ? 1000 : 15_000;
    const timer = setInterval(() => setNowMs(Date.now()), intervalMs);
    return () => clearInterval(timer);
  }, [reminders]);

  const counts = useMemo(
    () => ({
      upcoming: filterReminders(reminders, 'upcoming', nowMs).length,
      missed: filterReminders(reminders, 'missed', nowMs).length,
      completed: filterReminders(reminders, 'completed', nowMs).length,
      all: filterReminders(reminders, 'all', nowMs).length,
    }),
    [reminders, nowMs]
  );

  const visibleReminders = useMemo(
    () => filterReminders(reminders, activeFilter, nowMs),
    [reminders, activeFilter, nowMs]
  );

  const resetForm = () => {
    setEditingId(null);
    setTitle('');
    setNotes('');
    setDateTimeLocal(defaultFutureDateTimeLocal(30));
    setKind('reminder');
    setPriority('normal');
    setRecurrence('none');
    setIntervalMinutes(60);
    setSpeakAloud(true);
    setFormError(null);
  };

  const openCreateForm = () => {
    haptics.light();
    resetForm();
    setFormOpen(true);
  };

  const openEditForm = (item: ReminderItem) => {
    haptics.light();
    setEditingId(item.id);
    setTitle(item.title);
    setNotes(item.notes || '');
    const parsedMs = Date.parse(item.triggerAtUtc);
    setDateTimeLocal(
      Number.isFinite(parsedMs) && parsedMs > Date.now()
        ? toDateTimeLocalValue(new Date(parsedMs))
        : defaultFutureDateTimeLocal(15)
    );
    setKind(item.kind);
    setPriority(item.priority);
    setRecurrence(item.recurrence);
    setIntervalMinutes(item.intervalMinutes || 60);
    setSpeakAloud(item.speakAloud);
    setFormError(null);
    setFormOpen(true);
  };

  const handleSave = async (e: React.FormEvent) => {
    e.preventDefault();
    const cleanTitle = title.trim();
    if (!cleanTitle) {
      setFormError('Please enter what you want to be reminded about.');
      return;
    }

    const parsedDate = parseDateTimeLocalInput(dateTimeLocal);
    const triggerMs = parsedDate ? parsedDate.getTime() : NaN;
    if (!parsedDate || !Number.isFinite(triggerMs)) {
      setFormError('Please choose a valid date and time.');
      return;
    }
    if (triggerMs <= Date.now() - 5000) {
      setFormError('Choose a future date and time.');
      return;
    }

    setSaving(true);
    setFormError(null);
    try {
      const triggerAtUtc = parsedDate.toISOString();
      if (editingId) {
        await updateAndScheduleReminder(editingId, {
          title: cleanTitle,
          notes: notes.trim(),
          kind,
          priority,
          recurrence,
          intervalMinutes: recurrence === 'interval' ? intervalMinutes : undefined,
          speakAloud,
          triggerAtUtc,
          timezone: getLocalTimezone(),
          status: 'scheduled',
        });
      } else {
        await createAndScheduleReminder({
          title: cleanTitle,
          notes: notes.trim() || undefined,
          kind,
          priority,
          recurrence,
          intervalMinutes: recurrence === 'interval' ? intervalMinutes : undefined,
          speakAloud,
          triggerAtUtc,
          timezone: getLocalTimezone(),
        });
      }
      haptics.success();
      setFormOpen(false);
      resetForm();
      if (activeFilter === 'completed' || activeFilter === 'missed') {
        setActiveFilter('upcoming');
      }
    } catch (err) {
      setFormError(err instanceof Error ? err.message : 'Unable to save reminder.');
    } finally {
      setSaving(false);
    }
  };

  const handleRequestPerm = async () => {
    haptics.light();
    const next = await requestNativeNotificationPermission();
    setNativePerm(next);
  };

  const handleRequestWebPerm = async () => {
    haptics.light();
    const next = await requestWebNotificationPermission();
    setWebPerm(next);
  };

  const handleAllowUnrestrictedBattery = async () => {
    haptics.light();
    await requestNativeUnrestrictedBattery();
    setTimeout(() => {
      void getNativePermissionsStatus().then((status) => {
        if (status) {
          setBatteryRestricted(status.batteryUnrestricted === false);
        }
      });
    }, 1500);
  };

  const isMobile = mode === 'mobile';

  const filterSegmentOptions = useMemo(
    () =>
      FILTER_TABS.map((tab) => ({
        value: tab.id,
        label: tab.label,
        badge: counts[tab.id] > 0 ? String(counts[tab.id]) : undefined,
      })),
    [counts]
  );

  return (
    <div
      className={`flex flex-col h-full w-full overflow-hidden bg-[#F7F2E9] dark:bg-[#171310] text-[#1F1B18] dark:text-[#F4EEE6] ${
        isMobile ? 'fixed inset-0 z-[60]' : 'relative'
      }`}
    >
      {/* Top Header */}
      <header
        className={`shrink-0 flex items-center justify-between gap-3 border-b border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.08] bg-[#F7F2E9]/95 dark:bg-[#171310]/95 backdrop-blur-md ${
          isMobile
            ? 'px-4 pb-3 pt-[max(0.85rem,env(safe-area-inset-top))]'
            : 'px-7 py-4'
        }`}
      >
        <div className="flex items-center gap-3 min-w-0">
          {isMobile && onBack && (
            <button
              type="button"
              onClick={() => {
                haptics.light();
                onBack();
              }}
              aria-label="Back to Home"
              className="clay-btn-soft w-10 h-10 -ml-1 rounded-xl flex items-center justify-center text-[#1F1B18] dark:text-[#F4EEE6] shrink-0"
            >
              <ArrowLeft size={18} strokeWidth={1.75} />
            </button>
          )}
          <div className="min-w-0">
            <div className="flex items-center gap-2">
              <span className="clay-inset w-7 h-7 rounded-lg flex items-center justify-center text-[#C94B30] dark:text-[#F07A5B] shrink-0">
                <IconReminderBell size={15} />
              </span>
              <h1 className="font-display text-lg font-semibold tracking-tight truncate">
                Reminders
              </h1>
            </div>
            <p className="text-[11px] font-mono tabular-nums text-[#7A7066] dark:text-[#9A8E80] truncate mt-0.5">
              {counts.upcoming} upcoming · {getLocalTimezone()}
            </p>
          </div>
        </div>

        <button
          type="button"
          onClick={
            formOpen
              ? () => {
                  haptics.light();
                  setFormOpen(false);
                  resetForm();
                }
              : openCreateForm
          }
          className={`min-h-[40px] px-3.5 rounded-xl text-xs font-semibold flex items-center gap-1.5 shrink-0 ${
            formOpen ? 'clay-btn-soft text-[#5C5349] dark:text-[#CFC5B8]' : 'clay-btn-primary'
          }`}
        >
          {formOpen ? <X size={15} /> : <Plus size={15} />}
          <span>{formOpen ? 'Close' : 'New Reminder'}</span>
        </button>
      </header>

      {/* Main Scrollable Content */}
      <div
        className={`flex-1 overflow-y-auto custom-scrollbar ${
          isMobile
            ? 'px-4 pt-3.5 pb-[max(1.5rem,env(safe-area-inset-bottom))]'
            : 'px-7 py-5'
        }`}
      >
        <div className="w-full max-w-3xl mx-auto space-y-4">
          {/* Android Notification Permission Banner (ONLY shown when explicitly denied on native Android) */}
          {nativePerm === 'denied' && (
            <div className="clay-card rounded-2xl px-4 py-3 ring-1 ring-[#DC5537]/30 dark:ring-[#F07A5B]/35 flex items-center justify-between gap-3">
              <div className="flex items-start gap-2.5 min-w-0">
                <span className="clay-inset w-8 h-8 rounded-xl flex items-center justify-center text-[#C94B30] dark:text-[#F5A087] shrink-0 mt-0.5">
                  <AlertCircle size={15} />
                </span>
                <div className="min-w-0">
                  <p className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                    Background Android alerts are blocked
                  </p>
                  <p className="text-[11px] text-[#6B6259] dark:text-[#A89C8E] mt-0.5">
                    Allow notifications so reminders still ring when your screen is locked.
                  </p>
                </div>
              </div>
              <button
                type="button"
                onClick={handleRequestPerm}
                className="clay-btn-primary min-h-[36px] px-3.5 rounded-xl text-xs font-semibold shrink-0"
              >
                Enable
              </button>
            </div>
          )}

          {/* Android OEM Battery Optimization Tip (ONLY shown on native Android when battery is restricted) */}
          {nativePerm !== 'denied' && batteryRestricted && (
            <div className="clay-card rounded-2xl px-4 py-3 flex items-center justify-between gap-3">
              <div className="min-w-0">
                <p className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                  Keep alarms reliable in deep sleep
                </p>
                <p className="text-[11px] text-[#6B6259] dark:text-[#9A8E80] mt-0.5">
                  Allow unrestricted background battery so Android battery savers don&apos;t delay scheduled alerts.
                </p>
              </div>
              <button
                type="button"
                onClick={handleAllowUnrestrictedBattery}
                className="clay-btn-teal min-h-[36px] px-3.5 rounded-xl text-xs font-semibold shrink-0"
              >
                Allow
              </button>
            </div>
          )}

          {/* Web Browser Background Alert Prompt */}
          {nativePerm === 'web' && webPerm === 'default' && counts.upcoming > 0 && (
            <div className="clay-surface-soft rounded-2xl px-4 py-3 flex items-center justify-between gap-3">
              <p className="text-xs text-[#5A5148] dark:text-[#C9BEB0] min-w-0">
                Enable browser notifications to get alerts even when this tab is minimized.
              </p>
              <button
                type="button"
                onClick={handleRequestWebPerm}
                className="clay-btn-soft min-h-[34px] px-3 rounded-xl text-xs font-semibold shrink-0"
              >
                Enable
              </button>
            </div>
          )}

          {/* Quick-Add / Edit Form */}
          {formOpen && (
            <form
              onSubmit={handleSave}
              className="clay-card rounded-[24px] p-4 sm:p-5 space-y-4"
            >
              <div className="flex items-center justify-between">
                <div>
                  <p className="text-[10px] font-mono uppercase tracking-[0.14em] text-[#8A8075] dark:text-[#9A8E80]">
                    {editingId ? 'Modify Alert' : 'New Schedule'}
                  </p>
                  <h2 className="text-sm font-semibold tracking-tight mt-0.5">
                    {editingId ? 'Edit Reminder' : 'Schedule New Reminder'}
                  </h2>
                </div>
                <button
                  type="button"
                  onClick={() => {
                    haptics.light();
                    setFormOpen(false);
                    resetForm();
                  }}
                  aria-label="Close form"
                  className="clay-btn-soft w-8 h-8 rounded-xl flex items-center justify-center text-[#6B6259] dark:text-[#9A8E80]"
                >
                  <X size={14} />
                </button>
              </div>

              <div className="space-y-3.5">
                <div>
                  <label className="block text-[11px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#9A8E80] mb-1.5">
                    Title
                  </label>
                  <input
                    type="text"
                    value={title}
                    onChange={(e) => setTitle(e.target.value)}
                    placeholder="e.g., Morning workout, Call Dr. Sen, Take vitamin D"
                    maxLength={180}
                    autoFocus
                    className="clay-input w-full min-h-[44px] px-3.5 rounded-xl text-sm"
                  />
                </div>

                <div>
                  <label className="block text-[11px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#9A8E80] mb-1.5">
                    Notes <span className="font-normal opacity-75">(Optional)</span>
                  </label>
                  <input
                    type="text"
                    value={notes}
                    onChange={(e) => setNotes(e.target.value)}
                    placeholder="Add context or checklist details..."
                    maxLength={300}
                    className="clay-input w-full min-h-[40px] px-3.5 rounded-xl text-xs"
                  />
                </div>

                {/* Custom JARVIS Calendar & Scroll-Snap Clock Wheel Picker */}
                <div>
                  <label className="block text-[11px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#9A8E80] mb-1.5">
                    When
                  </label>
                  <ClayDateTimePicker
                    value={dateTimeLocal}
                    onChange={(next) => {
                      setDateTimeLocal(next);
                      setFormError(null);
                    }}
                    accent={priority === 'urgent' || kind === 'alarm' ? 'coral' : 'teal'}
                  />
                </div>

                {/* Type, Priority, Recurrence Grid */}
                <div className="grid grid-cols-1 sm:grid-cols-3 gap-3">
                  <div>
                    <label className="block text-[11px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#9A8E80] mb-1.5">
                      Type
                    </label>
                    <ClaySegmentedControl
                      ariaLabel="Reminder type"
                      value={kind}
                      accent="coral"
                      size="sm"
                      onChange={(nextKind) => {
                        setKind(nextKind);
                        if (nextKind === 'alarm') setPriority('urgent');
                      }}
                      options={[
                        { value: 'reminder', label: 'Reminder' },
                        { value: 'alarm', label: 'Alarm' },
                        { value: 'timer', label: 'Timer' },
                      ]}
                    />
                  </div>

                  <div>
                    <label className="block text-[11px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#9A8E80] mb-1.5">
                      Priority
                    </label>
                    <ClaySegmentedControl
                      ariaLabel="Reminder priority"
                      value={priority}
                      accent={priority === 'urgent' ? 'coral' : 'teal'}
                      size="sm"
                      onChange={setPriority}
                      options={[
                        { value: 'normal', label: 'Normal' },
                        { value: 'urgent', label: 'Urgent' },
                      ]}
                    />
                  </div>

                  <div>
                    <label className="block text-[11px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#9A8E80] mb-1.5">
                      Repeat
                    </label>
                    <ClaySelect
                      ariaLabel="Recurrence pattern"
                      value={recurrence}
                      variant="inset"
                      onChange={setRecurrence}
                      options={RECURRENCE_OPTIONS}
                    />
                  </div>
                </div>

                {recurrence === 'interval' && (
                  <div className="clay-surface-soft rounded-2xl p-3 space-y-2">
                    <label className="block text-[11px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#9A8E80]">
                      Repeat Interval
                    </label>
                    <ClayStepper
                      ariaLabel="Repeat every minutes"
                      value={intervalMinutes}
                      min={1}
                      max={10080}
                      step={5}
                      unitLabel="minutes"
                      presets={INTERVAL_PRESETS}
                      onChange={setIntervalMinutes}
                    />
                  </div>
                )}

                {/* Speak Aloud toggle + Form Submit */}
                <div className="flex flex-wrap items-center justify-between gap-3 pt-1">
                  <button
                    type="button"
                    role="switch"
                    aria-checked={speakAloud}
                    onClick={() => {
                      haptics.light();
                      setSpeakAloud((v) => !v);
                    }}
                    className="clay-surface-soft min-h-[38px] px-3 py-1.5 rounded-xl flex items-center gap-2 text-xs text-[#4E463E] dark:text-[#D5C9BB]"
                  >
                    {speakAloud ? (
                      <Volume2 size={14} className="text-[#2C6769] dark:text-[#63BEB9]" />
                    ) : (
                      <VolumeX size={14} className="text-[#8E8275]" />
                    )}
                    <span>Speak aloud when idle</span>
                    <span
                      className={`ml-1 w-2 h-2 rounded-full ${
                        speakAloud
                          ? 'bg-[#2C6769] dark:bg-[#63BEB9]'
                          : 'bg-[#8A8075]/40 dark:bg-[#8E8275]/40'
                      }`}
                    />
                  </button>

                  <div className="flex items-center gap-2 ml-auto">
                    <button
                      type="button"
                      onClick={() => {
                        haptics.light();
                        setFormOpen(false);
                        resetForm();
                      }}
                      className="clay-btn-soft min-h-[40px] px-4 rounded-xl text-xs font-medium text-[#5C5349] dark:text-[#CFC5B8]"
                    >
                      Cancel
                    </button>
                    <button
                      type="submit"
                      disabled={saving}
                      className="clay-btn-primary min-h-[40px] px-4 rounded-xl text-xs font-semibold disabled:opacity-60"
                    >
                      {saving ? 'Saving...' : editingId ? 'Save Changes' : 'Schedule'}
                    </button>
                  </div>
                </div>
              </div>

              {formError && (
                <p className="text-xs text-[#C94B30] dark:text-[#F5A087] font-medium">
                  {formError}
                </p>
              )}
            </form>
          )}

          {/* Segmented Filter Tabs */}
          <div className="flex items-center justify-between gap-2 flex-wrap">
            <ClaySegmentedControl
              ariaLabel="Filter reminders"
              value={activeFilter}
              accent="teal"
              size="sm"
              className="w-full sm:w-auto sm:min-w-[340px]"
              onChange={setActiveFilter}
              options={filterSegmentOptions}
            />

            {activeFilter === 'missed' && counts.missed > 0 && (
              <button
                type="button"
                onClick={() => {
                  haptics.medium();
                  void handleClearMissedReminders();
                }}
                className="clay-btn-soft min-h-[36px] px-3.5 rounded-xl text-xs font-semibold text-[#5C5349] dark:text-[#CFC5B8]"
              >
                Clear Missed
              </button>
            )}
          </div>

          {/* Reminders List or Sculpted Empty State */}
          {visibleReminders.length === 0 ? (
            <ClayEmptyState
              accent="coral"
              icon={<IconReminderBell size={22} />}
              title={
                activeFilter === 'upcoming'
                  ? 'No upcoming reminders'
                  : activeFilter === 'missed'
                    ? 'No missed reminders'
                    : activeFilter === 'completed'
                      ? 'No completed reminders yet'
                      : 'No reminders scheduled'
              }
              description={
                activeFilter === 'missed'
                  ? 'Every alert fired on schedule. Any missed alerts while offline appear here.'
                  : 'Schedule manually or tell JARVIS in Chat, Voice, or Camera — for example, "Remind me tomorrow at 7 AM".'
              }
              actionLabel={!formOpen ? 'Schedule Reminder' : undefined}
              actionIcon={<Plus size={14} />}
              onAction={!formOpen ? openCreateForm : undefined}
              secondaryLabel={
                activeFilter !== 'all' && counts.all > 0 ? 'View All' : undefined
              }
              onSecondaryAction={
                activeFilter !== 'all' && counts.all > 0
                  ? () => setActiveFilter('all')
                  : undefined
              }
            />
          ) : (
            <div className="space-y-2.5">
              {visibleReminders.map((item) => {
                const isActive =
                  item.status === 'scheduled' ||
                  item.status === 'snoozed' ||
                  item.status === 'ringing';
                const isHighlighted = highlightId === item.id;
                const isRinging = item.status === 'ringing';
                const isMissed = item.status === 'missed';
                const isCompleted = item.status === 'completed';

                return (
                  <div
                    key={item.id}
                    className={`clay-card rounded-2xl px-4 py-3.5 transition-all ${
                      isRinging || isHighlighted
                        ? 'ring-2 ring-[#DC5537]/45 dark:ring-[#F07A5B]/50'
                        : isMissed
                          ? 'ring-1 ring-[#DC5537]/28 dark:ring-[#F07A5B]/30'
                          : ''
                    }`}
                  >
                    <div className="flex items-start justify-between gap-3">
                      <div className="flex items-start gap-3 min-w-0 flex-1">
                        {/* Quick Complete Medallion */}
                        <button
                          type="button"
                          onClick={() => {
                            haptics.success();
                            void handleCompleteReminder(item.id);
                          }}
                          disabled={isCompleted}
                          aria-label={isCompleted ? 'Completed' : `Mark ${item.title} done`}
                          className={`mt-0.5 w-7 h-7 rounded-full flex items-center justify-center shrink-0 transition-all ${
                            isCompleted
                              ? 'clay-btn-teal'
                              : 'clay-inset text-transparent hover:text-[#2C6769] dark:hover:text-[#63BEB9]'
                          }`}
                        >
                          <Check size={13} strokeWidth={2.5} />
                        </button>

                        <div className="min-w-0 flex-1">
                          <div className="flex items-center gap-2 flex-wrap">
                            {item.kind === 'alarm' ? (
                              <IconAlarmClock
                                size={14}
                                className="text-[#C94B30] dark:text-[#F5A087] shrink-0"
                              />
                            ) : null}
                            <p
                              className={`text-sm font-semibold leading-snug break-words ${
                                isCompleted
                                  ? 'line-through text-[#8E8275]'
                                  : 'text-[#1F1B18] dark:text-[#F4EEE6]'
                              }`}
                            >
                              {item.title}
                            </p>
                            {item.priority === 'urgent' && !isCompleted && (
                              <span className="text-[10px] font-mono uppercase tracking-wider text-[#C94B30] dark:text-[#F5A087] font-semibold">
                                · Urgent
                              </span>
                            )}
                          </div>

                          {item.notes && (
                            <p className="text-xs text-[#6B6259] dark:text-[#9A8E80] mt-0.5 break-words">
                              {item.notes}
                            </p>
                          )}

                          <div className="flex flex-wrap items-center gap-x-3 gap-y-1 mt-1.5 text-[11px] font-mono tabular-nums text-[#6B6259] dark:text-[#9A8E80]">
                            <span className="inline-flex items-center gap-1">
                              <Clock size={11} />
                              {formatReminderLocalTime(item.triggerAtUtc, item.timezone)}
                            </span>

                            {isActive && (
                              <span
                                className={
                                  isRinging
                                    ? 'text-[#C94B30] dark:text-[#F5A087] font-semibold'
                                    : 'text-[#2C6769] dark:text-[#63BEB9] font-medium'
                                }
                              >
                                {isRinging
                                  ? 'Ringing now'
                                  : formatReminderCountdown(item.triggerAtUtc, nowMs)}
                              </span>
                            )}

                            {isMissed && (
                              <span className="text-[#C94B30] dark:text-[#F5A087] font-medium">
                                Missed
                              </span>
                            )}

                            {item.status === 'snoozed' && (
                              <span className="text-[#9A6B2F] dark:text-[#E8B165]">
                                Snoozed ({item.snoozeCount}×)
                              </span>
                            )}

                            {item.recurrence !== 'none' && (
                              <span className="inline-flex items-center gap-1">
                                <IconRepeatCycle size={11} />
                                {formatRecurrenceLabel(item.recurrence, item.intervalMinutes)}
                              </span>
                            )}
                          </div>
                        </div>
                      </div>

                      {/* Row Actions */}
                      <div className="flex items-center gap-1.5 shrink-0">
                        {!isCompleted && (
                          <button
                            type="button"
                            onClick={() => {
                              haptics.light();
                              setSnoozeMenuId((cur) => (cur === item.id ? null : item.id));
                            }}
                            aria-label="Snooze reminder"
                            title="Snooze"
                            className="clay-btn-soft min-h-[34px] px-2.5 rounded-xl text-[11px] font-medium text-[#5A5148] dark:text-[#CFC5B8]"
                          >
                            Snooze
                          </button>
                        )}
                        <button
                          type="button"
                          onClick={() => openEditForm(item)}
                          aria-label={`Edit ${item.title}`}
                          title="Edit"
                          className="clay-btn-soft w-8 h-8 rounded-xl flex items-center justify-center text-[#6B6259] dark:text-[#9A8E80] hover:text-[#1F1B18] dark:hover:text-[#F4EEE6]"
                        >
                          <Pencil size={13} />
                        </button>
                        <button
                          type="button"
                          onClick={() => {
                            haptics.medium();
                            void handleDeleteReminder(item.id);
                          }}
                          aria-label={`Delete ${item.title}`}
                          title="Delete"
                          className="clay-btn-soft w-8 h-8 rounded-xl flex items-center justify-center text-[#6B6259] dark:text-[#9A8E80] hover:text-[#C94B30] dark:hover:text-[#F5A087]"
                        >
                          <Trash2 size={13} />
                        </button>
                      </div>
                    </div>

                    {/* Inline Quick Snooze Drawer */}
                    {snoozeMenuId === item.id && !isCompleted && (
                      <div className="clay-inset mt-3 rounded-xl px-3 py-2 flex items-center justify-between gap-2 flex-wrap">
                        <span className="text-[11px] font-medium text-[#6B6259] dark:text-[#9A8E80]">
                          Snooze by:
                        </span>
                        <div className="flex items-center gap-1.5">
                          {[5, 10, 30].map((mins) => (
                            <button
                              key={mins}
                              type="button"
                              onClick={() => {
                                haptics.light();
                                setSnoozeMenuId(null);
                                void handleSnoozeReminder(item.id, mins);
                              }}
                              className="clay-btn-soft min-h-[30px] px-2.5 rounded-lg text-xs font-mono tabular-nums text-[#1F1B18] dark:text-[#F4EEE6]"
                            >
                              {mins}m
                            </button>
                          ))}
                        </div>
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
          )}
        </div>
      </div>
    </div>
  );
};
