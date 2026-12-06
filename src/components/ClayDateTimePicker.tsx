import React, { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { AnimatePresence, motion } from 'motion/react';
import { Check, ChevronLeft, ChevronRight, Clock, X } from 'lucide-react';
import { haptics } from '../lib/haptics';
import { EASE_OUT_EXPO, SPRING_SMOOTH, SPRING_SNAPPY } from '../lib/motion';
import {
  buildCalendarMonthCells,
  clampDateTimeNotBeforeMin,
  formatLocalDateTimeValue,
  formatRelativeScheduleHint,
  isSameLocalDay,
  pad2,
  parseLocalDateTimeValue,
  to12HourParts,
  to24Hour,
} from '../lib/dateTimePickerUtils';
import { IconCalendarGrid } from './DesktopIcons';

interface ClayDateTimePickerProps {
  value: string;
  onChange: (nextLocalDateTime: string) => void;
  ariaLabel?: string;
  accent?: 'coral' | 'teal';
  allowPast?: boolean;
  className?: string;
}

interface PopoverCoords {
  top: number;
  left: number;
  width: number;
  isMobileSheet: boolean;
}

const WEEKDAY_LABELS = ['Mo', 'Tu', 'We', 'Th', 'Fr', 'Sa', 'Su'] as const;
const HOURS_12 = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12] as const;
const MINUTES_60 = Array.from({ length: 60 }, (_, idx) => idx);
const QUICK_MINUTE_MARKS = [0, 15, 30, 45] as const;
const WHEEL_ITEM_HEIGHT = 38;
const WHEEL_VISIBLE_ROWS = 3; // 114px drum height => padding = 38px top & bottom

interface ScrollWheelProps {
  items: ReadonlyArray<number>;
  selectedValue: number;
  onSelect: (value: number) => void;
  ariaLabel: string;
}

const ScrollWheelColumn: React.FC<ScrollWheelProps> = ({
  items,
  selectedValue,
  onSelect,
  ariaLabel,
}) => {
  const scrollRef = useRef<HTMLDivElement | null>(null);
  const scrollTimerRef = useRef<number | null>(null);
  const isProgrammaticRef = useRef(false);
  const hasMountedRef = useRef(false);

  const selectedIdx = Math.max(0, items.indexOf(selectedValue));

  useEffect(() => {
    const el = scrollRef.current;
    if (!el) return;
    const targetTop = selectedIdx * WHEEL_ITEM_HEIGHT;
    if (!hasMountedRef.current) {
      hasMountedRef.current = true;
      el.scrollTop = targetTop;
      return;
    }
    if (Math.abs(el.scrollTop - targetTop) > 2) {
      isProgrammaticRef.current = true;
      el.scrollTo({ top: targetTop, behavior: 'smooth' });
      const timer = window.setTimeout(() => {
        isProgrammaticRef.current = false;
      }, 220);
      return () => window.clearTimeout(timer);
    }
  }, [selectedIdx]);

  useEffect(() => {
    return () => {
      if (scrollTimerRef.current !== null) {
        window.clearTimeout(scrollTimerRef.current);
      }
    };
  }, []);

  const commitFromScroll = () => {
    const el = scrollRef.current;
    if (!el) return;
    const rawIndex = Math.round(el.scrollTop / WHEEL_ITEM_HEIGHT);
    const clampedIndex = Math.max(0, Math.min(items.length - 1, rawIndex));
    const nextVal = items[clampedIndex];
    const snappedTop = clampedIndex * WHEEL_ITEM_HEIGHT;
    if (Math.abs(el.scrollTop - snappedTop) > 1) {
      el.scrollTo({ top: snappedTop, behavior: 'smooth' });
    }
    if (nextVal !== undefined && nextVal !== selectedValue) {
      haptics.light();
      onSelect(nextVal);
    }
  };

  const handleScroll = () => {
    if (isProgrammaticRef.current) return;
    if (scrollTimerRef.current !== null) {
      window.clearTimeout(scrollTimerRef.current);
    }
    scrollTimerRef.current = window.setTimeout(() => {
      commitFromScroll();
    }, 85);
  };

  const spacerHeight = ((WHEEL_VISIBLE_ROWS - 1) / 2) * WHEEL_ITEM_HEIGHT;

  return (
    <div
      ref={scrollRef}
      role="listbox"
      aria-label={ariaLabel}
      onScroll={handleScroll}
      style={{ height: WHEEL_VISIBLE_ROWS * WHEEL_ITEM_HEIGHT }}
      className="clay-wheel-col relative w-14 overflow-y-auto select-none cursor-grab active:cursor-grabbing"
    >
      <div style={{ height: spacerHeight }} aria-hidden="true" />
      {items.map((item) => {
        const active = item === selectedValue;
        return (
          <button
            key={item}
            type="button"
            role="option"
            aria-selected={active}
            onClick={() => {
              haptics.light();
              onSelect(item);
            }}
            style={{ height: WHEEL_ITEM_HEIGHT }}
            className={`clay-wheel-item w-full flex items-center justify-center font-mono tabular-nums transition-all ${
              active
                ? 'text-base font-bold text-[#1F1B18] dark:text-[#F4EEE6] scale-105'
                : 'text-xs font-medium text-[#8A8075] dark:text-[#8E8275] hover:text-[#4E463F] dark:hover:text-[#D5C9BB]'
            }`}
          >
            {pad2(item)}
          </button>
        );
      })}
      <div style={{ height: spacerHeight }} aria-hidden="true" />
    </div>
  );
};

export const ClayDateTimePicker: React.FC<ClayDateTimePickerProps> = ({
  value,
  onChange,
  ariaLabel = 'Schedule date and time',
  accent = 'coral',
  allowPast = false,
  className = '',
}) => {
  const [open, setOpen] = useState(false);
  const [coords, setCoords] = useState<PopoverCoords | null>(null);
  const triggerRef = useRef<HTMLButtonElement | null>(null);

  const parsedValue = useMemo(() => {
    const parsed = parseLocalDateTimeValue(value);
    if (parsed) return parsed;
    const fallback = new Date(Date.now() + 30 * 60_000);
    fallback.setSeconds(0, 0);
    return fallback;
  }, [value]);

  const [draftDate, setDraftDate] = useState<Date>(parsedValue);
  const [viewYear, setViewYear] = useState<number>(parsedValue.getFullYear());
  const [viewMonth, setViewMonth] = useState<number>(parsedValue.getMonth());
  const [clampedHint, setClampedHint] = useState(false);

  const getMinSelectableDate = useCallback(() => {
    const min = new Date(Date.now() + 60_000);
    min.setSeconds(0, 0);
    return min;
  }, []);

  const syncDraftFromCurrent = useCallback(() => {
    setDraftDate(parsedValue);
    setViewYear(parsedValue.getFullYear());
    setViewMonth(parsedValue.getMonth());
    setClampedHint(false);
  }, [parsedValue]);

  const computeCoords = useCallback(() => {
    if (typeof window === 'undefined') return;
    const isMobileSheet = window.innerWidth < 640;
    if (isMobileSheet) {
      setCoords({ top: 0, left: 0, width: window.innerWidth, isMobileSheet: true });
      return;
    }
    const el = triggerRef.current;
    if (!el) return;
    const rect = el.getBoundingClientRect();
    const popoverWidth = Math.min(392, window.innerWidth - 24);
    const estimatedHeight = 528;
    const spaceBelow = window.innerHeight - rect.bottom - 12;
    const openUpward = spaceBelow < estimatedHeight && rect.top > spaceBelow;
    const maxTop = Math.max(12, window.innerHeight - estimatedHeight - 12);
    const top = openUpward
      ? Math.max(12, rect.top - estimatedHeight - 8)
      : Math.min(maxTop, rect.bottom + 8);
    const left = Math.max(12, Math.min(rect.left, window.innerWidth - popoverWidth - 12));
    setCoords({ top, left, width: popoverWidth, isMobileSheet: false });
  }, []);

  useLayoutEffect(() => {
    if (!open) return;
    computeCoords();
  }, [open, computeCoords]);

  useEffect(() => {
    if (!open) return;
    const onResize = () => computeCoords();
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.preventDefault();
        setOpen(false);
        triggerRef.current?.focus();
      }
    };
    window.addEventListener('resize', onResize);
    window.addEventListener('keydown', onKeyDown);
    return () => {
      window.removeEventListener('resize', onResize);
      window.removeEventListener('keydown', onKeyDown);
    };
  }, [open, computeCoords]);

  const applyDraftCandidate = useCallback(
    (candidate: Date) => {
      if (allowPast) {
        candidate.setSeconds(0, 0);
        setDraftDate(candidate);
        setClampedHint(false);
        return;
      }
      const { date: clamped, wasClamped } = clampDateTimeNotBeforeMin(
        candidate,
        getMinSelectableDate()
      );
      setDraftDate(clamped);
      setClampedHint(wasClamped);
    },
    [allowPast, getMinSelectableDate]
  );

  const handleSelectDay = (dayCellDate: Date) => {
    haptics.light();
    const next = new Date(
      dayCellDate.getFullYear(),
      dayCellDate.getMonth(),
      dayCellDate.getDate(),
      draftDate.getHours(),
      draftDate.getMinutes(),
      0,
      0
    );
    setViewYear(dayCellDate.getFullYear());
    setViewMonth(dayCellDate.getMonth());
    applyDraftCandidate(next);
  };

  const { hour12, meridiem } = to12HourParts(draftDate.getHours());
  const minute = draftDate.getMinutes();

  const handleHourChange = (nextHour12: number) => {
    const next = new Date(draftDate.getTime());
    next.setHours(to24Hour(nextHour12, meridiem));
    applyDraftCandidate(next);
  };

  const handleMinuteChange = (nextMinute: number) => {
    const next = new Date(draftDate.getTime());
    next.setMinutes(nextMinute);
    applyDraftCandidate(next);
  };

  const handleMeridiemChange = (nextMeridiem: 'AM' | 'PM') => {
    if (nextMeridiem === meridiem) return;
    haptics.light();
    const next = new Date(draftDate.getTime());
    next.setHours(to24Hour(hour12, nextMeridiem));
    applyDraftCandidate(next);
  };

  const applyQuickPreset = (preset: '10m' | '30m' | '1h' | 'tonight' | 'tomorrow9am') => {
    haptics.light();
    const now = new Date();
    let target: Date;
    if (preset === '10m') {
      target = new Date(now.getTime() + 10 * 60_000);
    } else if (preset === '30m') {
      target = new Date(now.getTime() + 30 * 60_000);
    } else if (preset === '1h') {
      target = new Date(now.getTime() + 60 * 60_000);
    } else if (preset === 'tonight') {
      target = new Date(now.getFullYear(), now.getMonth(), now.getDate(), 20, 0, 0, 0);
      if (target.getTime() <= now.getTime() + 60_000) {
        target.setDate(target.getDate() + 1);
      }
    } else {
      target = new Date(now.getFullYear(), now.getMonth(), now.getDate() + 1, 9, 0, 0, 0);
    }
    target.setSeconds(0, 0);
    setViewYear(target.getFullYear());
    setViewMonth(target.getMonth());
    applyDraftCandidate(target);
  };

  const handleMonthStep = (delta: -1 | 1) => {
    haptics.light();
    const next = new Date(viewYear, viewMonth + delta, 1);
    setViewYear(next.getFullYear());
    setViewMonth(next.getMonth());
  };

  const handleCommit = () => {
    haptics.medium();
    const finalDate = allowPast
      ? draftDate
      : clampDateTimeNotBeforeMin(draftDate, getMinSelectableDate()).date;
    onChange(formatLocalDateTimeValue(finalDate));
    setOpen(false);
    triggerRef.current?.focus();
  };

  const minDateLimit = useMemo(
    () => (allowPast ? undefined : getMinSelectableDate()),
    [allowPast, getMinSelectableDate, open]
  );

  const calendarCells = useMemo(
    () => buildCalendarMonthCells(viewYear, viewMonth, minDateLimit),
    [viewYear, viewMonth, minDateLimit]
  );

  const monthHeading = useMemo(
    () =>
      new Intl.DateTimeFormat(undefined, {
        month: 'long',
        year: 'numeric',
      }).format(new Date(viewYear, viewMonth, 1)),
    [viewYear, viewMonth]
  );

  const triggerDateLabel = useMemo(
    () =>
      new Intl.DateTimeFormat(undefined, {
        weekday: 'short',
        month: 'short',
        day: 'numeric',
      }).format(parsedValue),
    [parsedValue]
  );

  const triggerTimeLabel = useMemo(
    () =>
      new Intl.DateTimeFormat(undefined, {
        hour: 'numeric',
        minute: '2-digit',
        hour12: true,
      }).format(parsedValue),
    [parsedValue]
  );

  const relativeHint = formatRelativeScheduleHint(parsedValue);
  const activeDayClass = accent === 'teal' ? 'clay-btn-teal' : 'clay-btn-primary';
  const activeDotClass =
    accent === 'teal'
      ? 'bg-[#2C6769] dark:bg-[#63BEB9]'
      : 'bg-[#C94B30] dark:bg-[#F07A5B]';

  const panelBody = (
    <div className="space-y-3.5">
      {/* Header + Selected Readout */}
      <div className="flex items-center justify-between gap-2">
        <div className="min-w-0">
          <p className="text-[10px] font-semibold uppercase tracking-[0.14em] text-[#8A8075] dark:text-[#9A8E80]">
            Schedule Time
          </p>
          <div className="flex items-baseline gap-2 mt-0.5">
            <span className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
              {new Intl.DateTimeFormat(undefined, {
                weekday: 'short',
                month: 'short',
                day: 'numeric',
              }).format(draftDate)}
            </span>
            <span className="text-sm font-mono font-semibold tabular-nums text-[#C94B30] dark:text-[#F5A087]">
              {pad2(hour12)}:{pad2(minute)} {meridiem}
            </span>
          </div>
        </div>
        <button
          type="button"
          onClick={() => setOpen(false)}
          aria-label="Close calendar picker"
          className="clay-btn-soft w-8 h-8 rounded-xl flex items-center justify-center text-[#6B6259] dark:text-[#A89C8E] shrink-0"
        >
          <X size={14} />
        </button>
      </div>

      {/* Quick Presets */}
      <div className="flex items-center gap-1.5 overflow-x-auto pb-0.5 custom-scrollbar">
        {[
          { key: '10m' as const, label: '+10m' },
          { key: '30m' as const, label: '+30m' },
          { key: '1h' as const, label: '+1h' },
          { key: 'tonight' as const, label: 'Tonight 8 PM' },
          { key: 'tomorrow9am' as const, label: 'Tomorrow 9 AM' },
        ].map((chip) => (
          <button
            key={chip.key}
            type="button"
            onClick={() => applyQuickPreset(chip.key)}
            className="clay-surface-soft shrink-0 min-h-[30px] px-2.5 py-1 rounded-xl text-[11px] font-medium text-[#4E463F] dark:text-[#D5C9BB] hover:text-[#1F1B18] dark:hover:text-[#F4EEE6] active:scale-95 transition-all"
          >
            {chip.label}
          </button>
        ))}
      </div>

      {/* Sculpted Month Calendar */}
      <div className="clay-inset rounded-2xl p-3">
        <div className="flex items-center justify-between mb-2.5">
          <button
            type="button"
            onClick={() => handleMonthStep(-1)}
            aria-label="Previous month"
            className="clay-btn-soft w-8 h-8 rounded-xl flex items-center justify-center text-[#1F1B18] dark:text-[#F4EEE6]"
          >
            <ChevronLeft size={14} />
          </button>
          <span className="text-xs font-semibold tracking-tight text-[#1F1B18] dark:text-[#F4EEE6]">
            {monthHeading}
          </span>
          <button
            type="button"
            onClick={() => handleMonthStep(1)}
            aria-label="Next month"
            className="clay-btn-soft w-8 h-8 rounded-xl flex items-center justify-center text-[#1F1B18] dark:text-[#F4EEE6]"
          >
            <ChevronRight size={14} />
          </button>
        </div>

        <div className="grid grid-cols-7 gap-1 mb-1">
          {WEEKDAY_LABELS.map((dayName) => (
            <div
              key={dayName}
              className="text-center text-[10px] font-semibold uppercase tracking-[0.08em] text-[#8A8075] dark:text-[#8E8275] py-1"
            >
              {dayName}
            </div>
          ))}
        </div>

        <div className="grid grid-cols-7 gap-1">
          {calendarCells.map((cell) => {
            const isSelected = isSameLocalDay(cell.date, draftDate);
            return (
              <button
                key={cell.key}
                type="button"
                disabled={cell.isDisabled}
                onClick={() => handleSelectDay(cell.date)}
                aria-label={cell.date.toDateString()}
                aria-pressed={isSelected}
                className={`relative h-9 rounded-xl text-xs font-mono tabular-nums flex items-center justify-center transition-all select-none ${
                  cell.isDisabled
                    ? 'opacity-25 cursor-not-allowed text-[#8A8075] dark:text-[#7D7166]'
                    : isSelected
                      ? `${activeDayClass} font-bold`
                      : cell.isCurrentMonth
                        ? 'text-[#1F1B18] dark:text-[#F4EEE6] hover:bg-[#1F1B18]/[0.06] dark:hover:bg-[#F4EEE6]/[0.08] font-medium'
                        : 'text-[#9A9085] dark:text-[#6E6359] hover:bg-[#1F1B18]/[0.04] dark:hover:bg-[#F4EEE6]/[0.05]'
                }`}
              >
                <span>{cell.dayOfMonth}</span>
                {cell.isToday && !isSelected && (
                  <span
                    className={`absolute bottom-1 left-1/2 -translate-x-1/2 w-1 h-1 rounded-full ${activeDotClass}`}
                  />
                )}
              </button>
            );
          })}
        </div>
      </div>

      {/* Scroll-Snap Clock Wheel + AM/PM Toggle */}
      <div className="clay-inset rounded-2xl p-3">
        <div className="flex items-center justify-between mb-2">
          <div className="flex items-center gap-1.5 text-[10.5px] font-semibold uppercase tracking-[0.12em] text-[#7A7066] dark:text-[#9A8E80]">
            <Clock size={12} />
            <span>Time Wheel</span>
          </div>
          <div className="flex items-center gap-1">
            {QUICK_MINUTE_MARKS.map((mark) => {
              const active = minute === mark;
              return (
                <button
                  key={mark}
                  type="button"
                  onClick={() => {
                    haptics.light();
                    handleMinuteChange(mark);
                  }}
                  className={`px-2 py-0.5 rounded-lg text-[10.5px] font-mono tabular-nums font-medium transition-colors ${
                    active
                      ? 'bg-[#DC5537]/14 dark:bg-[#F07A5B]/18 text-[#B63E23] dark:text-[#F5A087]'
                      : 'text-[#7A7066] dark:text-[#9A8E80] hover:bg-[#1F1B18]/[0.05] dark:hover:bg-[#F4EEE6]/[0.06]'
                  }`}
                >
                  :{pad2(mark)}
                </button>
              );
            })}
          </div>
        </div>

        <div className="relative flex items-center justify-center gap-3 py-1">
          {/* Center selection lens */}
          <div
            aria-hidden="true"
            className="pointer-events-none absolute left-2 right-2 top-1/2 -translate-y-1/2 h-[38px] rounded-xl clay-surface-soft opacity-90"
          />

          <div className="relative z-10 flex items-center gap-1">
            <ScrollWheelColumn
              items={HOURS_12}
              selectedValue={hour12}
              onSelect={handleHourChange}
              ariaLabel="Hour wheel"
            />
            <span className="text-base font-mono font-bold text-[#7A7066] dark:text-[#9A8E80] px-0.5">
              :
            </span>
            <ScrollWheelColumn
              items={MINUTES_60}
              selectedValue={minute}
              onSelect={handleMinuteChange}
              ariaLabel="Minute wheel"
            />
          </div>

          <div className="relative z-10 flex flex-col gap-1.5 pl-1">
            {(['AM', 'PM'] as const).map((period) => {
              const isSelected = meridiem === period;
              return (
                <button
                  key={period}
                  type="button"
                  aria-pressed={isSelected}
                  onClick={() => handleMeridiemChange(period)}
                  className={`min-w-[50px] min-h-[38px] px-3 rounded-xl text-xs font-mono font-bold tracking-wider transition-all ${
                    isSelected
                      ? accent === 'teal'
                        ? 'clay-btn-teal'
                        : 'clay-btn-primary'
                      : 'clay-surface-soft text-[#6B6259] dark:text-[#A89C8E]'
                  }`}
                >
                  {period}
                </button>
              );
            })}
          </div>
        </div>

        {clampedHint && (
          <p className="mt-1.5 text-[10.5px] text-center text-[#C94B30] dark:text-[#F5A087]">
            Adjusted to the earliest upcoming minute so your alert can fire reliably.
          </p>
        )}
      </div>

      {/* Actions */}
      <div className="flex items-center justify-end gap-2 pt-0.5">
        <button
          type="button"
          onClick={() => setOpen(false)}
          className="clay-btn-soft min-h-[40px] px-4 py-2 rounded-xl text-xs font-medium text-[#5C5349] dark:text-[#C4B8AA]"
        >
          Cancel
        </button>
        <button
          type="button"
          onClick={handleCommit}
          className={`${activeDayClass} min-h-[40px] px-4 py-2 rounded-xl text-xs font-semibold flex items-center gap-1.5`}
        >
          <Check size={14} />
          <span>Apply Time</span>
        </button>
      </div>
    </div>
  );

  const portalOverlay =
    typeof document !== 'undefined'
      ? createPortal(
          <AnimatePresence>
            {open && coords && (
              <div className="fixed inset-0 z-[230]">
                <motion.div
                  initial={{ opacity: 0 }}
                  animate={{ opacity: 1 }}
                  exit={{ opacity: 0 }}
                  transition={{ duration: 0.16 }}
                  onClick={() => setOpen(false)}
                  className="fixed inset-0 bg-[#1F1B18]/28 dark:bg-black/55"
                />

                {coords.isMobileSheet ? (
                  <motion.div
                    role="dialog"
                    aria-modal="true"
                    aria-label={ariaLabel}
                    initial={{ y: '100%' }}
                    animate={{ y: 0 }}
                    exit={{ y: '100%' }}
                    transition={SPRING_SMOOTH}
                    className="clay-card fixed inset-x-0 bottom-0 max-h-[90dvh] overflow-y-auto rounded-t-[28px] px-4 pt-3 pb-[calc(1rem+env(safe-area-inset-bottom,0px))] shadow-[0_-18px_42px_rgba(31,27,24,0.22)] dark:shadow-[0_-18px_48px_rgba(0,0,0,0.72)]"
                  >
                    <div className="w-10 h-1 rounded-full bg-[#1F1B18]/18 dark:bg-[#F4EEE6]/18 mx-auto mb-3" />
                    {panelBody}
                  </motion.div>
                ) : (
                  <motion.div
                    role="dialog"
                    aria-modal="true"
                    aria-label={ariaLabel}
                    initial={{ opacity: 0, scale: 0.96, y: 6 }}
                    animate={{ opacity: 1, scale: 1, y: 0 }}
                    exit={{ opacity: 0, scale: 0.96, y: 4 }}
                    transition={{ duration: 0.16, ease: EASE_OUT_EXPO }}
                    style={{
                      position: 'fixed',
                      top: coords.top,
                      left: coords.left,
                      width: coords.width,
                    }}
                    className="clay-card rounded-[24px] p-4 shadow-[0_22px_52px_rgba(31,27,24,0.22)] dark:shadow-[0_24px_56px_rgba(0,0,0,0.7)]"
                  >
                    {panelBody}
                  </motion.div>
                )}
              </div>
            )}
          </AnimatePresence>,
          document.body
        )
      : null;

  return (
    <>
      <button
        ref={triggerRef}
        type="button"
        aria-label={ariaLabel}
        aria-expanded={open}
        aria-haspopup="dialog"
        onClick={() => {
          haptics.light();
          syncDraftFromCurrent();
          setOpen(true);
        }}
        className={`clay-input w-full min-h-[44px] rounded-xl px-3 py-2 flex items-center justify-between gap-2 text-left ${
          open ? 'ring-2 ring-[#2C6769]/20 dark:ring-[#63BEB9]/22' : ''
        } ${className}`}
      >
        <div className="flex items-center gap-2.5 min-w-0">
          <span className="clay-surface-soft w-7 h-7 rounded-lg flex items-center justify-center text-[#C94B30] dark:text-[#F5A087] shrink-0">
            <IconCalendarGrid size={14} />
          </span>
          <div className="min-w-0">
            <span className="text-xs sm:text-sm font-medium text-[#1F1B18] dark:text-[#F4EEE6] truncate block">
              {triggerDateLabel}
              <span className="mx-1.5 text-[#8A8075] dark:text-[#8E8275]">·</span>
              <span className="font-mono font-semibold tabular-nums">{triggerTimeLabel}</span>
            </span>
          </div>
        </div>
        <div className="flex items-center gap-2 shrink-0">
          <span className="text-[11px] font-mono tabular-nums text-[#7A7066] dark:text-[#9A8E80]">
            {relativeHint}
          </span>
          <motion.span
            animate={{ rotate: open ? 90 : 0 }}
            transition={SPRING_SNAPPY}
            className="text-[#8A8075] dark:text-[#8E8275]"
          >
            <ChevronRight size={14} />
          </motion.span>
        </div>
      </button>
      {portalOverlay}
    </>
  );
};
