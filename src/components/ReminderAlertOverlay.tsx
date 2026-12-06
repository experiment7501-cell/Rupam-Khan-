import React, { useEffect, useMemo, useRef, useState } from 'react';
import { Check, ChevronRight, Clock, X } from 'lucide-react';
import { haptics } from '../lib/haptics';
import {
  formatReminderCountdown,
  formatReminderLocalTime,
  loadReminders,
  subscribeReminders,
  type ReminderItem,
  type ReminderListFilter,
} from '../lib/reminderStore';
import {
  getActiveReminderAlerts,
  subscribeActiveReminderAlerts,
  type ActiveReminderAlert,
} from '../lib/reminderAlertManager';
import {
  handleClearMissedReminders,
  handleCompleteReminder,
  handleDismissRingingReminder,
  handleSnoozeReminder,
} from '../lib/reminderScheduler';
import { ClayEmptyState } from './ClayEmptyState';
import { IconAlarmClock, IconReminderBell } from './DesktopIcons';

export interface ReminderAlertOverlayProps {
  onOpenReminders: (filter?: ReminderListFilter, highlightId?: string) => void;
}

/**
 * Non-blocking top active alert toast + calm consolidated Missed Reminders banner.
 * Coexists safely over Live Voice Call, Live Vision, Chat, and Home without blocking mic/audio.
 */
export const ReminderAlertOverlay: React.FC<ReminderAlertOverlayProps> = ({
  onOpenReminders,
}) => {
  const [activeAlerts, setActiveAlerts] = useState<ActiveReminderAlert[]>(() =>
    getActiveReminderAlerts()
  );
  const [reminders, setReminders] = useState<ReminderItem[]>(() => loadReminders());
  const [dismissedMissedCount, setDismissedMissedCount] = useState<number>(0);

  useEffect(() => {
    const unsubAlerts = subscribeActiveReminderAlerts(setActiveAlerts);
    const unsubStore = subscribeReminders(setReminders);
    return () => {
      unsubAlerts();
      unsubStore();
    };
  }, []);

  const missedReminders = useMemo(
    () => reminders.filter((r) => r.status === 'missed'),
    [reminders]
  );

  // Re-show banner if new missed reminders arrive later
  useEffect(() => {
    if (missedReminders.length === 0) {
      setDismissedMissedCount(0);
    }
  }, [missedReminders.length]);

  const showMissedBanner =
    activeAlerts.length === 0 &&
    missedReminders.length > 0 &&
    missedReminders.length !== dismissedMissedCount;

  if (activeAlerts.length === 0 && !showMissedBanner) {
    return null;
  }

  return (
    <div
      aria-live="assertive"
      className="fixed top-[max(0.75rem,env(safe-area-inset-top))] left-1/2 -translate-x-1/2 z-[95] w-[calc(100%-1.5rem)] max-w-md pointer-events-none flex flex-col gap-2"
    >
      {/* Active Foreground Ringing Toast(s) */}
      {activeAlerts.slice(0, 2).map(({ reminder, instanceId, mutedForActiveCall }) => (
        <div
          key={instanceId}
          className="clay-card pointer-events-auto rounded-2xl ring-1 ring-[#DC5537]/40 dark:ring-[#F07A5B]/45 shadow-[0_18px_42px_rgba(31,27,24,0.22)] dark:shadow-[0_20px_48px_rgba(0,0,0,0.68)] p-3.5 text-[#1F1B18] dark:text-[#F4EEE6]"
        >
          <div className="flex items-start justify-between gap-2.5">
            <div className="flex items-start gap-2.5 min-w-0">
              <div className="clay-inset w-8 h-8 rounded-xl text-[#C94B30] dark:text-[#F5A087] flex items-center justify-center shrink-0 mt-0.5">
                {reminder.kind === 'alarm' ? (
                  <IconAlarmClock size={16} />
                ) : (
                  <IconReminderBell size={16} />
                )}
              </div>
              <div className="min-w-0">
                <div className="flex items-center gap-2">
                  <span className="text-[10px] font-mono uppercase tracking-wider font-semibold text-[#C94B30] dark:text-[#F5A087]">
                    {reminder.kind === 'alarm'
                      ? 'Alarm'
                      : reminder.kind === 'timer'
                        ? 'Timer'
                        : 'Reminder'}
                  </span>
                  {mutedForActiveCall && (
                    <span className="text-[10px] font-mono text-[#6B6259] dark:text-[#9A8E80]">
                      · Call active
                    </span>
                  )}
                </div>
                <p className="text-sm font-semibold leading-snug break-words mt-0.5">
                  {reminder.title}
                </p>
                {reminder.notes && (
                  <p className="text-xs text-[#6B6259] dark:text-[#9A8E80] truncate mt-0.5">
                    {reminder.notes}
                  </p>
                )}
              </div>
            </div>

            <button
              type="button"
              onClick={() => {
                haptics.light();
                void handleDismissRingingReminder(reminder.id);
              }}
              aria-label="Dismiss reminder"
              className="clay-btn-soft w-8 h-8 rounded-xl flex items-center justify-center text-[#6B6259] dark:text-[#9A8E80] shrink-0"
            >
              <X size={14} />
            </button>
          </div>

          <div className="flex items-center justify-between gap-2 mt-3 pt-2.5 border-t border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.08] flex-wrap">
            <div className="flex items-center gap-1.5">
              {[5, 10, 30].map((mins) => (
                <button
                  key={mins}
                  type="button"
                  onClick={() => {
                    haptics.light();
                    void handleSnoozeReminder(reminder.id, mins);
                  }}
                  className="clay-btn-soft min-h-[32px] px-2.5 rounded-xl text-[11px] font-mono tabular-nums font-medium text-[#4E463E] dark:text-[#D8CFC3]"
                >
                  +{mins}m
                </button>
              ))}
            </div>

            <button
              type="button"
              onClick={() => {
                haptics.success();
                void handleCompleteReminder(reminder.id);
              }}
              className="clay-btn-teal min-h-[34px] px-3.5 rounded-xl text-xs font-semibold flex items-center gap-1.5"
            >
              <Check size={14} strokeWidth={2.5} />
              <span>Done</span>
            </button>
          </div>
        </div>
      ))}

      {/* Consolidated Calm Missed Reminders Summary Banner */}
      {showMissedBanner && (
        <div className="clay-card pointer-events-auto rounded-2xl shadow-[0_14px_32px_rgba(31,27,24,0.18)] dark:shadow-[0_16px_38px_rgba(0,0,0,0.62)] px-3.5 py-2.5 flex items-center justify-between gap-2.5 text-[#1F1B18] dark:text-[#F4EEE6]">
          <button
            type="button"
            onClick={() => {
              haptics.light();
              setDismissedMissedCount(missedReminders.length);
              onOpenReminders('missed');
            }}
            className="flex items-center gap-2.5 min-w-0 text-left flex-1"
          >
            <span className="clay-inset w-8 h-8 rounded-xl text-[#C94B30] dark:text-[#F5A087] flex items-center justify-center shrink-0">
              <IconReminderBell size={14} />
            </span>
            <div className="min-w-0">
              <p className="text-xs font-semibold truncate">
                {missedReminders.length} missed reminder{missedReminders.length === 1 ? '' : 's'}
              </p>
              <p className="text-[11px] text-[#6B6259] dark:text-[#9A8E80] truncate">
                {missedReminders[0]?.title}
              </p>
            </div>
          </button>

          <div className="flex items-center gap-1.5 shrink-0">
            <button
              type="button"
              onClick={() => {
                haptics.light();
                void handleClearMissedReminders();
              }}
              className="clay-btn-soft min-h-[30px] px-2.5 rounded-xl text-[11px] font-medium text-[#5A5148] dark:text-[#CFC5B8]"
            >
              Clear
            </button>
            <button
              type="button"
              onClick={() => setDismissedMissedCount(missedReminders.length)}
              aria-label="Hide missed banner"
              className="clay-btn-soft w-7 h-7 rounded-xl flex items-center justify-center text-[#6B6259] dark:text-[#9A8E80]"
            >
              <X size={13} />
            </button>
          </div>
        </div>
      )}
    </div>
  );
};

export interface ReminderNotificationBellProps {
  onOpenReminders: (filter?: ReminderListFilter, highlightId?: string) => void;
  variant?: 'mobile' | 'desktop';
}

/**
 * Compact Notification Bell for the Home screen top header (Mobile & Desktop).
 * Opens a clean notifications popover listing ringing, due-soon (<15m), and missed reminders.
 */
export const ReminderNotificationBell: React.FC<ReminderNotificationBellProps> = ({
  onOpenReminders,
  variant = 'mobile',
}) => {
  const [open, setOpen] = useState(false);
  const [reminders, setReminders] = useState<ReminderItem[]>(() => loadReminders());
  const [nowMs, setNowMs] = useState<number>(() => Date.now());
  const wrapperRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    const unsub = subscribeReminders(setReminders);
    const timer = setInterval(() => setNowMs(Date.now()), 5000);
    return () => {
      unsub();
      clearInterval(timer);
    };
  }, []);

  useEffect(() => {
    if (!open) return;
    const onPointerDown = (e: MouseEvent) => {
      if (wrapperRef.current && !wrapperRef.current.contains(e.target as Node)) {
        setOpen(false);
      }
    };
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setOpen(false);
    };
    document.addEventListener('mousedown', onPointerDown);
    document.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('mousedown', onPointerDown);
      document.removeEventListener('keydown', onKeyDown);
    };
  }, [open]);

  const { ringing, missed, dueSoon, nextUpcoming } = useMemo(() => {
    const ring = reminders.filter((r) => r.status === 'ringing');
    const miss = reminders.filter((r) => r.status === 'missed');
    const active = reminders.filter(
      (r) => r.status === 'scheduled' || r.status === 'snoozed'
    );
    const soon = active.filter((r) => {
      const diff = Date.parse(r.triggerAtUtc) - nowMs;
      return diff >= 0 && diff <= 15 * 60_000;
    });
    return {
      ringing: ring,
      missed: miss,
      dueSoon: soon,
      nextUpcoming: active.slice(0, 3),
    };
  }, [reminders, nowMs]);

  const alertBadgeCount = ringing.length + missed.length;
  const hasImminent = dueSoon.length > 0;
  const notificationItems = [...ringing, ...missed, ...dueSoon].slice(0, 6);

  return (
    <div ref={wrapperRef} className="relative">
      <button
        type="button"
        onClick={() => {
          haptics.light();
          setOpen((v) => !v);
        }}
        aria-label={
          alertBadgeCount > 0
            ? `Reminder notifications (${alertBadgeCount})`
            : 'Reminder notifications'
        }
        aria-expanded={open}
        title="Reminder Notifications"
        className={
          variant === 'mobile'
            ? 'relative min-h-[40px] min-w-[40px] rounded-xl clay-btn-soft flex items-center justify-center text-[#5A5148] hover:text-[#1F1B18] dark:text-[#C9BEB0] dark:hover:text-[#F4EEE6] transition-colors'
            : 'relative w-8 h-8 rounded-lg hover:bg-[#1F1B18]/[0.06] dark:hover:bg-white/[0.07] flex items-center justify-center text-[#5A5148] dark:text-[#B8ADA0] hover:text-[#1F1B18] dark:hover:text-[#F4EEE6] transition-colors'
        }
      >
        <IconReminderBell size={variant === 'mobile' ? 17 : 15} />
        {alertBadgeCount > 0 ? (
          <span className="absolute -top-0.5 -right-0.5 min-w-[16px] h-[16px] px-1 rounded-full bg-[#C94B30] dark:bg-[#E07855] text-white font-mono text-[9px] font-bold tabular-nums flex items-center justify-center leading-none">
            {alertBadgeCount > 9 ? '9+' : alertBadgeCount}
          </span>
        ) : hasImminent ? (
          <span className="absolute top-1.5 right-1.5 w-2 h-2 rounded-full bg-[#2C6769] dark:bg-[#34A88B]" />
        ) : null}
      </button>

      {open && (
        <div
          role="dialog"
          aria-label="Reminder notifications"
          className="clay-card fixed sm:absolute right-3 sm:right-0 top-[max(3.6rem,calc(env(safe-area-inset-top)+3.2rem))] sm:top-full sm:mt-2 z-[90] w-[calc(100vw-1.5rem)] sm:w-[336px] max-w-[346px] rounded-2xl shadow-[0_20px_48px_rgba(31,27,24,0.22)] dark:shadow-[0_22px_54px_rgba(0,0,0,0.7)] overflow-hidden text-[#1F1B18] dark:text-[#F4EEE6]"
        >
          <div className="px-3.5 py-2.5 border-b border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.08] flex items-center justify-between gap-2">
            <span className="text-xs font-semibold tracking-tight">Notifications</span>
            <div className="flex items-center gap-2">
              {missed.length > 0 && (
                <button
                  type="button"
                  onClick={() => {
                    haptics.light();
                    void handleClearMissedReminders();
                  }}
                  className="text-[11px] font-medium text-[#6B6259] dark:text-[#9A8E80] hover:text-[#1F1B18] dark:hover:text-[#F4EEE6]"
                >
                  Clear missed
                </button>
              )}
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  setOpen(false);
                  onOpenReminders(missed.length > 0 ? 'missed' : 'upcoming');
                }}
                className="text-[11px] font-semibold text-[#C94B30] dark:text-[#F5A087] inline-flex items-center gap-0.5"
              >
                <span>All</span>
                <ChevronRight size={12} />
              </button>
            </div>
          </div>

          <div className="max-h-[300px] overflow-y-auto custom-scrollbar divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.06]">
            {notificationItems.length > 0 ? (
              notificationItems.map((item) => (
                <div key={item.id} className="px-3.5 py-2.5 space-y-2">
                  <div className="flex items-start justify-between gap-2">
                    <div className="min-w-0">
                      <p className="text-xs font-semibold truncate">{item.title}</p>
                      <p className="text-[11px] font-mono tabular-nums text-[#6B6259] dark:text-[#9A8E80] mt-0.5 flex items-center gap-1.5">
                        <Clock size={10} />
                        <span>{formatReminderLocalTime(item.triggerAtUtc, item.timezone)}</span>
                        <span
                          className={
                            item.status === 'missed' || item.status === 'ringing'
                              ? 'text-[#C94B30] dark:text-[#F5A087] font-semibold'
                              : 'text-[#2C6769] dark:text-[#63BEB9]'
                          }
                        >
                          ·{' '}
                          {item.status === 'missed'
                            ? 'Missed'
                            : item.status === 'ringing'
                              ? 'Now'
                              : formatReminderCountdown(item.triggerAtUtc, nowMs)}
                        </span>
                      </p>
                    </div>
                  </div>
                  <div className="flex items-center gap-1.5">
                    <button
                      type="button"
                      onClick={() => {
                        haptics.success();
                        void handleCompleteReminder(item.id);
                      }}
                      className="clay-btn-teal min-h-[30px] px-2.5 rounded-xl text-[11px] font-semibold"
                    >
                      Done
                    </button>
                    <button
                      type="button"
                      onClick={() => {
                        haptics.light();
                        void handleSnoozeReminder(item.id, 10);
                      }}
                      className="clay-btn-soft min-h-[30px] px-2.5 rounded-xl text-[11px] font-mono tabular-nums text-[#5A5148] dark:text-[#CFC5B8]"
                    >
                      Snooze 10m
                    </button>
                  </div>
                </div>
              ))
            ) : nextUpcoming.length > 0 ? (
              <div className="px-3.5 py-2.5 space-y-2">
                <p className="text-[10px] font-mono uppercase tracking-wider text-[#7A7066] dark:text-[#8E8275]">
                  Up Next
                </p>
                {nextUpcoming.map((item) => (
                  <button
                    key={item.id}
                    type="button"
                    onClick={() => {
                      haptics.light();
                      setOpen(false);
                      onOpenReminders('upcoming', item.id);
                    }}
                    className="clay-inset w-full text-left rounded-xl px-2.5 py-2 flex items-center justify-between gap-2 hover:border-[#2C6769]/35 transition-colors"
                  >
                    <span className="text-xs font-medium truncate">{item.title}</span>
                    <span className="text-[11px] font-mono tabular-nums text-[#2C6769] dark:text-[#63BEB9] shrink-0">
                      {formatReminderCountdown(item.triggerAtUtc, nowMs)}
                    </span>
                  </button>
                ))}
              </div>
            ) : (
              <div className="p-3">
                <ClayEmptyState
                  compact
                  accent="teal"
                  icon={<IconReminderBell size={16} />}
                  title="All caught up"
                  description="No urgent or missed reminders right now."
                />
              </div>
            )}
          </div>

          <div className="p-2 border-t border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.08]">
            <button
              type="button"
              onClick={() => {
                haptics.light();
                setOpen(false);
                onOpenReminders('upcoming');
              }}
              className="clay-btn-soft w-full min-h-[36px] rounded-xl text-xs font-semibold text-center text-[#1F1B18] dark:text-[#F4EEE6]"
            >
              Open Reminders
            </button>
          </div>
        </div>
      )}
    </div>
  );
};
