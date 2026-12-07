import { r as reactExports, j as jsxRuntimeExports, A as AnimatePresence, m as motion } from "./vendor-motion-DP5w9-55.js";
import { h as haptics, aL as reactDomExports, aM as SPRING_SMOOTH, Q as EASE_OUT_EXPO, aN as IconCalendarGrid, S as SPRING_SNAPPY, aO as loadReminders, aP as getWebNotificationPermissionState, aQ as subscribeReminders, aR as getNativeNotificationPermissionState, a4 as getNativePermissionsStatus, aS as filterReminders, aT as IconReminderBell, aU as getLocalTimezone, aV as handleClearMissedReminders, $ as ClayEmptyState, aW as handleCompleteReminder, aX as IconAlarmClock, aY as formatReminderLocalTime, aZ as formatReminderCountdown, a_ as IconRepeatCycle, a$ as formatRecurrenceLabel, b0 as handleDeleteReminder, b1 as handleSnoozeReminder, b2 as requestNativeNotificationPermission, a8 as requestNativeUnrestrictedBattery, b3 as requestWebNotificationPermission, b4 as parseDateTimeLocalInput, b5 as updateAndScheduleReminder, b6 as createAndScheduleReminder } from "./index-B0NONz9c.js";
import { C as ClaySegmentedControl, a as ClayStepper } from "./ClayControls-CfQOFSlD.js";
import { X, aG as ChevronLeft, p as ChevronRight, v as Clock, C as Check, aF as ArrowLeft, ae as Plus, f as CircleAlert, V as Volume2, aH as VolumeX, w as Pencil, T as Trash2 } from "./vendor-icons-gne75OZr.js";
import { C as ClaySelect } from "./ClaySelect-C8ATXJc7.js";
import "./vendor-genai-CH9seXaF.js";
import "./vendor-markdown-Ck1ooA-F.js";
function pad2(num) {
  return String(Math.floor(Math.abs(num))).padStart(2, "0");
}
function startOfLocalDay(date) {
  return new Date(date.getFullYear(), date.getMonth(), date.getDate(), 0, 0, 0, 0);
}
function isSameLocalDay(a, b) {
  return a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate();
}
function parseLocalDateTimeValue(value) {
  const match = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})$/.exec(value.trim());
  if (!match) return null;
  const year = Number(match[1]);
  const month = Number(match[2]) - 1;
  const day = Number(match[3]);
  const hour = Number(match[4]);
  const minute = Number(match[5]);
  const parsed = new Date(year, month, day, hour, minute, 0, 0);
  if (parsed.getFullYear() !== year || parsed.getMonth() !== month || parsed.getDate() !== day || parsed.getHours() !== hour || parsed.getMinutes() !== minute) {
    return null;
  }
  return parsed;
}
function formatLocalDateTimeValue(date) {
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}T${pad2(date.getHours())}:${pad2(date.getMinutes())}`;
}
function to12HourParts(hour24) {
  const normalized = (Math.floor(hour24) % 24 + 24) % 24;
  const meridiem = normalized >= 12 ? "PM" : "AM";
  const mod = normalized % 12;
  return {
    hour12: mod === 0 ? 12 : mod,
    meridiem
  };
}
function to24Hour(hour12, meridiem) {
  const clamped = Math.max(1, Math.min(12, Math.floor(hour12)));
  if (meridiem === "AM") {
    return clamped === 12 ? 0 : clamped;
  }
  return clamped === 12 ? 12 : clamped + 12;
}
function buildCalendarMonthCells(year, monthIndex, minDate) {
  const firstOfMonth = new Date(year, monthIndex, 1, 0, 0, 0, 0);
  const mondayBasedWeekday = (firstOfMonth.getDay() + 6) % 7;
  const gridStart = new Date(year, monthIndex, 1 - mondayBasedWeekday, 0, 0, 0, 0);
  const today = startOfLocalDay(/* @__PURE__ */ new Date());
  const minDayStart = minDate ? startOfLocalDay(minDate) : null;
  const cells = [];
  for (let i = 0; i < 42; i += 1) {
    const cellDate = new Date(
      gridStart.getFullYear(),
      gridStart.getMonth(),
      gridStart.getDate() + i,
      0,
      0,
      0,
      0
    );
    const key = `${cellDate.getFullYear()}-${pad2(cellDate.getMonth() + 1)}-${pad2(cellDate.getDate())}`;
    const isCurrentMonth = cellDate.getFullYear() === year && cellDate.getMonth() === monthIndex;
    const isToday = isSameLocalDay(cellDate, today);
    const isDisabled = minDayStart ? cellDate.getTime() < minDayStart.getTime() : false;
    cells.push({
      key,
      date: cellDate,
      dayOfMonth: cellDate.getDate(),
      isCurrentMonth,
      isToday,
      isDisabled
    });
  }
  return cells;
}
function clampDateTimeNotBeforeMin(candidate, minDate) {
  const normalizedCandidate = new Date(candidate.getTime());
  normalizedCandidate.setSeconds(0, 0);
  const normalizedMin = new Date(minDate.getTime());
  normalizedMin.setSeconds(0, 0);
  if (normalizedCandidate.getTime() < normalizedMin.getTime()) {
    return { date: normalizedMin, wasClamped: true };
  }
  return { date: normalizedCandidate, wasClamped: false };
}
function formatRelativeScheduleHint(targetDate, nowMs = Date.now()) {
  const diffMs = targetDate.getTime() - nowMs;
  if (diffMs <= -3e4) return "Past time";
  if (diffMs <= 6e4) return "In < 1m";
  const totalMins = Math.round(diffMs / 6e4);
  if (totalMins < 60) return `In ${totalMins}m`;
  const hours = Math.floor(totalMins / 60);
  const mins = totalMins % 60;
  if (hours < 24) {
    return mins > 0 ? `In ${hours}h ${mins}m` : `In ${hours}h`;
  }
  const days = Math.round(hours / 24);
  if (days === 1) return "Tomorrow";
  return `In ${days}d`;
}
const WEEKDAY_LABELS = ["Mo", "Tu", "We", "Th", "Fr", "Sa", "Su"];
const HOURS_12 = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12];
const MINUTES_60 = Array.from({ length: 60 }, (_, idx) => idx);
const QUICK_MINUTE_MARKS = [0, 15, 30, 45];
const WHEEL_ITEM_HEIGHT = 38;
const WHEEL_VISIBLE_ROWS = 3;
const ScrollWheelColumn = ({
  items,
  selectedValue,
  onSelect,
  ariaLabel
}) => {
  const scrollRef = reactExports.useRef(null);
  const scrollTimerRef = reactExports.useRef(null);
  const isProgrammaticRef = reactExports.useRef(false);
  const hasMountedRef = reactExports.useRef(false);
  const selectedIdx = Math.max(0, items.indexOf(selectedValue));
  reactExports.useEffect(() => {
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
      el.scrollTo({ top: targetTop, behavior: "smooth" });
      const timer = window.setTimeout(() => {
        isProgrammaticRef.current = false;
      }, 220);
      return () => window.clearTimeout(timer);
    }
  }, [selectedIdx]);
  reactExports.useEffect(() => {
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
      el.scrollTo({ top: snappedTop, behavior: "smooth" });
    }
    if (nextVal !== void 0 && nextVal !== selectedValue) {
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
  const spacerHeight = (WHEEL_VISIBLE_ROWS - 1) / 2 * WHEEL_ITEM_HEIGHT;
  return /* @__PURE__ */ jsxRuntimeExports.jsxs(
    "div",
    {
      ref: scrollRef,
      role: "listbox",
      "aria-label": ariaLabel,
      onScroll: handleScroll,
      style: { height: WHEEL_VISIBLE_ROWS * WHEEL_ITEM_HEIGHT },
      className: "clay-wheel-col relative w-14 overflow-y-auto select-none cursor-grab active:cursor-grabbing",
      children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx("div", { style: { height: spacerHeight }, "aria-hidden": "true" }),
        items.map((item) => {
          const active = item === selectedValue;
          return /* @__PURE__ */ jsxRuntimeExports.jsx(
            "button",
            {
              type: "button",
              role: "option",
              "aria-selected": active,
              onClick: () => {
                haptics.light();
                onSelect(item);
              },
              style: { height: WHEEL_ITEM_HEIGHT },
              className: `clay-wheel-item w-full flex items-center justify-center font-mono tabular-nums transition-all ${active ? "text-base font-bold text-[#1F1B18] dark:text-[#F4EEE6] scale-105" : "text-xs font-medium text-[#8A8075] dark:text-[#8E8275] hover:text-[#4E463F] dark:hover:text-[#D5C9BB]"}`,
              children: pad2(item)
            },
            item
          );
        }),
        /* @__PURE__ */ jsxRuntimeExports.jsx("div", { style: { height: spacerHeight }, "aria-hidden": "true" })
      ]
    }
  );
};
const ClayDateTimePicker = ({
  value,
  onChange,
  ariaLabel = "Schedule date and time",
  accent = "coral",
  allowPast = false,
  className = ""
}) => {
  const [open, setOpen] = reactExports.useState(false);
  const [coords, setCoords] = reactExports.useState(null);
  const triggerRef = reactExports.useRef(null);
  const parsedValue = reactExports.useMemo(() => {
    const parsed = parseLocalDateTimeValue(value);
    if (parsed) return parsed;
    const fallback = new Date(Date.now() + 30 * 6e4);
    fallback.setSeconds(0, 0);
    return fallback;
  }, [value]);
  const [draftDate, setDraftDate] = reactExports.useState(parsedValue);
  const [viewYear, setViewYear] = reactExports.useState(parsedValue.getFullYear());
  const [viewMonth, setViewMonth] = reactExports.useState(parsedValue.getMonth());
  const [clampedHint, setClampedHint] = reactExports.useState(false);
  const getMinSelectableDate = reactExports.useCallback(() => {
    const min = new Date(Date.now() + 6e4);
    min.setSeconds(0, 0);
    return min;
  }, []);
  const syncDraftFromCurrent = reactExports.useCallback(() => {
    setDraftDate(parsedValue);
    setViewYear(parsedValue.getFullYear());
    setViewMonth(parsedValue.getMonth());
    setClampedHint(false);
  }, [parsedValue]);
  const computeCoords = reactExports.useCallback(() => {
    if (typeof window === "undefined") return;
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
    const top = openUpward ? Math.max(12, rect.top - estimatedHeight - 8) : Math.min(maxTop, rect.bottom + 8);
    const left = Math.max(12, Math.min(rect.left, window.innerWidth - popoverWidth - 12));
    setCoords({ top, left, width: popoverWidth, isMobileSheet: false });
  }, []);
  reactExports.useLayoutEffect(() => {
    if (!open) return;
    computeCoords();
  }, [open, computeCoords]);
  reactExports.useEffect(() => {
    if (!open) return;
    const onResize = () => computeCoords();
    const onKeyDown = (e) => {
      var _a;
      if (e.key === "Escape") {
        e.preventDefault();
        setOpen(false);
        (_a = triggerRef.current) == null ? void 0 : _a.focus();
      }
    };
    window.addEventListener("resize", onResize);
    window.addEventListener("keydown", onKeyDown);
    return () => {
      window.removeEventListener("resize", onResize);
      window.removeEventListener("keydown", onKeyDown);
    };
  }, [open, computeCoords]);
  const applyDraftCandidate = reactExports.useCallback(
    (candidate) => {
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
  const handleSelectDay = (dayCellDate) => {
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
  const handleHourChange = (nextHour12) => {
    const next = new Date(draftDate.getTime());
    next.setHours(to24Hour(nextHour12, meridiem));
    applyDraftCandidate(next);
  };
  const handleMinuteChange = (nextMinute) => {
    const next = new Date(draftDate.getTime());
    next.setMinutes(nextMinute);
    applyDraftCandidate(next);
  };
  const handleMeridiemChange = (nextMeridiem) => {
    if (nextMeridiem === meridiem) return;
    haptics.light();
    const next = new Date(draftDate.getTime());
    next.setHours(to24Hour(hour12, nextMeridiem));
    applyDraftCandidate(next);
  };
  const applyQuickPreset = (preset) => {
    haptics.light();
    const now = /* @__PURE__ */ new Date();
    let target;
    if (preset === "10m") {
      target = new Date(now.getTime() + 10 * 6e4);
    } else if (preset === "30m") {
      target = new Date(now.getTime() + 30 * 6e4);
    } else if (preset === "1h") {
      target = new Date(now.getTime() + 60 * 6e4);
    } else if (preset === "tonight") {
      target = new Date(now.getFullYear(), now.getMonth(), now.getDate(), 20, 0, 0, 0);
      if (target.getTime() <= now.getTime() + 6e4) {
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
  const handleMonthStep = (delta) => {
    haptics.light();
    const next = new Date(viewYear, viewMonth + delta, 1);
    setViewYear(next.getFullYear());
    setViewMonth(next.getMonth());
  };
  const handleCommit = () => {
    var _a;
    haptics.medium();
    const finalDate = allowPast ? draftDate : clampDateTimeNotBeforeMin(draftDate, getMinSelectableDate()).date;
    onChange(formatLocalDateTimeValue(finalDate));
    setOpen(false);
    (_a = triggerRef.current) == null ? void 0 : _a.focus();
  };
  const minDateLimit = reactExports.useMemo(
    () => allowPast ? void 0 : getMinSelectableDate(),
    [allowPast, getMinSelectableDate, open]
  );
  const calendarCells = reactExports.useMemo(
    () => buildCalendarMonthCells(viewYear, viewMonth, minDateLimit),
    [viewYear, viewMonth, minDateLimit]
  );
  const monthHeading = reactExports.useMemo(
    () => new Intl.DateTimeFormat(void 0, {
      month: "long",
      year: "numeric"
    }).format(new Date(viewYear, viewMonth, 1)),
    [viewYear, viewMonth]
  );
  const triggerDateLabel = reactExports.useMemo(
    () => new Intl.DateTimeFormat(void 0, {
      weekday: "short",
      month: "short",
      day: "numeric"
    }).format(parsedValue),
    [parsedValue]
  );
  const triggerTimeLabel = reactExports.useMemo(
    () => new Intl.DateTimeFormat(void 0, {
      hour: "numeric",
      minute: "2-digit",
      hour12: true
    }).format(parsedValue),
    [parsedValue]
  );
  const relativeHint = formatRelativeScheduleHint(parsedValue);
  const activeDayClass = accent === "teal" ? "clay-btn-teal" : "clay-btn-primary";
  const activeDotClass = accent === "teal" ? "bg-[#2C6769] dark:bg-[#63BEB9]" : "bg-[#C94B30] dark:bg-[#F07A5B]";
  const panelBody = /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-3.5", children: [
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[10px] font-semibold uppercase tracking-[0.14em] text-[#8A8075] dark:text-[#9A8E80]", children: "Schedule Time" }),
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-baseline gap-2 mt-0.5", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: new Intl.DateTimeFormat(void 0, {
            weekday: "short",
            month: "short",
            day: "numeric"
          }).format(draftDate) }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "text-sm font-mono font-semibold tabular-nums text-[#C94B30] dark:text-[#F5A087]", children: [
            pad2(hour12),
            ":",
            pad2(minute),
            " ",
            meridiem
          ] })
        ] })
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsx(
        "button",
        {
          type: "button",
          onClick: () => setOpen(false),
          "aria-label": "Close calendar picker",
          className: "clay-btn-soft w-8 h-8 rounded-xl flex items-center justify-center text-[#6B6259] dark:text-[#A89C8E] shrink-0",
          children: /* @__PURE__ */ jsxRuntimeExports.jsx(X, { size: 14 })
        }
      )
    ] }),
    /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "flex items-center gap-1.5 overflow-x-auto pb-0.5 custom-scrollbar", children: [
      { key: "10m", label: "+10m" },
      { key: "30m", label: "+30m" },
      { key: "1h", label: "+1h" },
      { key: "tonight", label: "Tonight 8 PM" },
      { key: "tomorrow9am", label: "Tomorrow 9 AM" }
    ].map((chip) => /* @__PURE__ */ jsxRuntimeExports.jsx(
      "button",
      {
        type: "button",
        onClick: () => applyQuickPreset(chip.key),
        className: "clay-surface-soft shrink-0 min-h-[30px] px-2.5 py-1 rounded-xl text-[11px] font-medium text-[#4E463F] dark:text-[#D5C9BB] hover:text-[#1F1B18] dark:hover:text-[#F4EEE6] active:scale-95 transition-all",
        children: chip.label
      },
      chip.key
    )) }),
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "clay-inset rounded-2xl p-3", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between mb-2.5", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "button",
          {
            type: "button",
            onClick: () => handleMonthStep(-1),
            "aria-label": "Previous month",
            className: "clay-btn-soft w-8 h-8 rounded-xl flex items-center justify-center text-[#1F1B18] dark:text-[#F4EEE6]",
            children: /* @__PURE__ */ jsxRuntimeExports.jsx(ChevronLeft, { size: 14 })
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-xs font-semibold tracking-tight text-[#1F1B18] dark:text-[#F4EEE6]", children: monthHeading }),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "button",
          {
            type: "button",
            onClick: () => handleMonthStep(1),
            "aria-label": "Next month",
            className: "clay-btn-soft w-8 h-8 rounded-xl flex items-center justify-center text-[#1F1B18] dark:text-[#F4EEE6]",
            children: /* @__PURE__ */ jsxRuntimeExports.jsx(ChevronRight, { size: 14 })
          }
        )
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "grid grid-cols-7 gap-1 mb-1", children: WEEKDAY_LABELS.map((dayName) => /* @__PURE__ */ jsxRuntimeExports.jsx(
        "div",
        {
          className: "text-center text-[10px] font-semibold uppercase tracking-[0.08em] text-[#8A8075] dark:text-[#8E8275] py-1",
          children: dayName
        },
        dayName
      )) }),
      /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "grid grid-cols-7 gap-1", children: calendarCells.map((cell) => {
        const isSelected = isSameLocalDay(cell.date, draftDate);
        return /* @__PURE__ */ jsxRuntimeExports.jsxs(
          "button",
          {
            type: "button",
            disabled: cell.isDisabled,
            onClick: () => handleSelectDay(cell.date),
            "aria-label": cell.date.toDateString(),
            "aria-pressed": isSelected,
            className: `relative h-9 rounded-xl text-xs font-mono tabular-nums flex items-center justify-center transition-all select-none ${cell.isDisabled ? "opacity-25 cursor-not-allowed text-[#8A8075] dark:text-[#7D7166]" : isSelected ? `${activeDayClass} font-bold` : cell.isCurrentMonth ? "text-[#1F1B18] dark:text-[#F4EEE6] hover:bg-[#1F1B18]/[0.06] dark:hover:bg-[#F4EEE6]/[0.08] font-medium" : "text-[#9A9085] dark:text-[#6E6359] hover:bg-[#1F1B18]/[0.04] dark:hover:bg-[#F4EEE6]/[0.05]"}`,
            children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: cell.dayOfMonth }),
              cell.isToday && !isSelected && /* @__PURE__ */ jsxRuntimeExports.jsx(
                "span",
                {
                  className: `absolute bottom-1 left-1/2 -translate-x-1/2 w-1 h-1 rounded-full ${activeDotClass}`
                }
              )
            ]
          },
          cell.key
        );
      }) })
    ] }),
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "clay-inset rounded-2xl p-3", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between mb-2", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-1.5 text-[10.5px] font-semibold uppercase tracking-[0.12em] text-[#7A7066] dark:text-[#9A8E80]", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx(Clock, { size: 12 }),
          /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Time Wheel" })
        ] }),
        /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "flex items-center gap-1", children: QUICK_MINUTE_MARKS.map((mark) => {
          const active = minute === mark;
          return /* @__PURE__ */ jsxRuntimeExports.jsxs(
            "button",
            {
              type: "button",
              onClick: () => {
                haptics.light();
                handleMinuteChange(mark);
              },
              className: `px-2 py-0.5 rounded-lg text-[10.5px] font-mono tabular-nums font-medium transition-colors ${active ? "bg-[#DC5537]/14 dark:bg-[#F07A5B]/18 text-[#B63E23] dark:text-[#F5A087]" : "text-[#7A7066] dark:text-[#9A8E80] hover:bg-[#1F1B18]/[0.05] dark:hover:bg-[#F4EEE6]/[0.06]"}`,
              children: [
                ":",
                pad2(mark)
              ]
            },
            mark
          );
        }) })
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "relative flex items-center justify-center gap-3 py-1", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "div",
          {
            "aria-hidden": "true",
            className: "pointer-events-none absolute left-2 right-2 top-1/2 -translate-y-1/2 h-[38px] rounded-xl clay-surface-soft opacity-90"
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "relative z-10 flex items-center gap-1", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx(
            ScrollWheelColumn,
            {
              items: HOURS_12,
              selectedValue: hour12,
              onSelect: handleHourChange,
              ariaLabel: "Hour wheel"
            }
          ),
          /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-base font-mono font-bold text-[#7A7066] dark:text-[#9A8E80] px-0.5", children: ":" }),
          /* @__PURE__ */ jsxRuntimeExports.jsx(
            ScrollWheelColumn,
            {
              items: MINUTES_60,
              selectedValue: minute,
              onSelect: handleMinuteChange,
              ariaLabel: "Minute wheel"
            }
          )
        ] }),
        /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "relative z-10 flex flex-col gap-1.5 pl-1", children: ["AM", "PM"].map((period) => {
          const isSelected = meridiem === period;
          return /* @__PURE__ */ jsxRuntimeExports.jsx(
            "button",
            {
              type: "button",
              "aria-pressed": isSelected,
              onClick: () => handleMeridiemChange(period),
              className: `min-w-[50px] min-h-[38px] px-3 rounded-xl text-xs font-mono font-bold tracking-wider transition-all ${isSelected ? accent === "teal" ? "clay-btn-teal" : "clay-btn-primary" : "clay-surface-soft text-[#6B6259] dark:text-[#A89C8E]"}`,
              children: period
            },
            period
          );
        }) })
      ] }),
      clampedHint && /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "mt-1.5 text-[10.5px] text-center text-[#C94B30] dark:text-[#F5A087]", children: "Adjusted to the earliest upcoming minute so your alert can fire reliably." })
    ] }),
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-end gap-2 pt-0.5", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(
        "button",
        {
          type: "button",
          onClick: () => setOpen(false),
          className: "clay-btn-soft min-h-[40px] px-4 py-2 rounded-xl text-xs font-medium text-[#5C5349] dark:text-[#C4B8AA]",
          children: "Cancel"
        }
      ),
      /* @__PURE__ */ jsxRuntimeExports.jsxs(
        "button",
        {
          type: "button",
          onClick: handleCommit,
          className: `${activeDayClass} min-h-[40px] px-4 py-2 rounded-xl text-xs font-semibold flex items-center gap-1.5`,
          children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(Check, { size: 14 }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Apply Time" })
          ]
        }
      )
    ] })
  ] });
  const portalOverlay = typeof document !== "undefined" ? reactDomExports.createPortal(
    /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { children: open && coords && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "fixed inset-0 z-[230]", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(
        motion.div,
        {
          initial: { opacity: 0 },
          animate: { opacity: 1 },
          exit: { opacity: 0 },
          transition: { duration: 0.16 },
          onClick: () => setOpen(false),
          className: "fixed inset-0 bg-[#1F1B18]/28 dark:bg-black/55"
        }
      ),
      coords.isMobileSheet ? /* @__PURE__ */ jsxRuntimeExports.jsxs(
        motion.div,
        {
          role: "dialog",
          "aria-modal": "true",
          "aria-label": ariaLabel,
          initial: { y: "100%" },
          animate: { y: 0 },
          exit: { y: "100%" },
          transition: SPRING_SMOOTH,
          className: "clay-card fixed inset-x-0 bottom-0 max-h-[90dvh] overflow-y-auto rounded-t-[28px] px-4 pt-3 pb-[calc(1rem+env(safe-area-inset-bottom,0px))] shadow-[0_-18px_42px_rgba(31,27,24,0.22)] dark:shadow-[0_-18px_48px_rgba(0,0,0,0.72)]",
          children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-10 h-1 rounded-full bg-[#1F1B18]/18 dark:bg-[#F4EEE6]/18 mx-auto mb-3" }),
            panelBody
          ]
        }
      ) : /* @__PURE__ */ jsxRuntimeExports.jsx(
        motion.div,
        {
          role: "dialog",
          "aria-modal": "true",
          "aria-label": ariaLabel,
          initial: { opacity: 0, scale: 0.96, y: 6 },
          animate: { opacity: 1, scale: 1, y: 0 },
          exit: { opacity: 0, scale: 0.96, y: 4 },
          transition: { duration: 0.16, ease: EASE_OUT_EXPO },
          style: {
            position: "fixed",
            top: coords.top,
            left: coords.left,
            width: coords.width
          },
          className: "clay-card rounded-[24px] p-4 shadow-[0_22px_52px_rgba(31,27,24,0.22)] dark:shadow-[0_24px_56px_rgba(0,0,0,0.7)]",
          children: panelBody
        }
      )
    ] }) }),
    document.body
  ) : null;
  return /* @__PURE__ */ jsxRuntimeExports.jsxs(jsxRuntimeExports.Fragment, { children: [
    /* @__PURE__ */ jsxRuntimeExports.jsxs(
      "button",
      {
        ref: triggerRef,
        type: "button",
        "aria-label": ariaLabel,
        "aria-expanded": open,
        "aria-haspopup": "dialog",
        onClick: () => {
          haptics.light();
          syncDraftFromCurrent();
          setOpen(true);
        },
        className: `clay-input w-full min-h-[44px] rounded-xl px-3 py-2 flex items-center justify-between gap-2 text-left ${open ? "ring-2 ring-[#2C6769]/20 dark:ring-[#63BEB9]/22" : ""} ${className}`,
        children: [
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5 min-w-0", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "clay-surface-soft w-7 h-7 rounded-lg flex items-center justify-center text-[#C94B30] dark:text-[#F5A087] shrink-0", children: /* @__PURE__ */ jsxRuntimeExports.jsx(IconCalendarGrid, { size: 14 }) }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "min-w-0", children: /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "text-xs sm:text-sm font-medium text-[#1F1B18] dark:text-[#F4EEE6] truncate block", children: [
              triggerDateLabel,
              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "mx-1.5 text-[#8A8075] dark:text-[#8E8275]", children: "·" }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "font-mono font-semibold tabular-nums", children: triggerTimeLabel })
            ] }) })
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2 shrink-0", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] font-mono tabular-nums text-[#7A7066] dark:text-[#9A8E80]", children: relativeHint }),
            /* @__PURE__ */ jsxRuntimeExports.jsx(
              motion.span,
              {
                animate: { rotate: open ? 90 : 0 },
                transition: SPRING_SNAPPY,
                className: "text-[#8A8075] dark:text-[#8E8275]",
                children: /* @__PURE__ */ jsxRuntimeExports.jsx(ChevronRight, { size: 14 })
              }
            )
          ] })
        ]
      }
    ),
    portalOverlay
  ] });
};
const FILTER_TABS = [
  { id: "upcoming", label: "Upcoming" },
  { id: "missed", label: "Missed" },
  { id: "completed", label: "Completed" },
  { id: "all", label: "All" }
];
const RECURRENCE_OPTIONS = [
  {
    value: "none",
    label: "One-time",
    description: "Fires once at the chosen time",
    icon: /* @__PURE__ */ jsxRuntimeExports.jsx(Clock, { size: 13 })
  },
  {
    value: "daily",
    label: "Daily",
    description: "Repeats every day",
    icon: /* @__PURE__ */ jsxRuntimeExports.jsx(IconRepeatCycle, { size: 13 })
  },
  {
    value: "weekdays",
    label: "Weekdays",
    description: "Monday through Friday",
    icon: /* @__PURE__ */ jsxRuntimeExports.jsx(IconRepeatCycle, { size: 13 })
  },
  {
    value: "weekends",
    label: "Weekends",
    description: "Saturday & Sunday",
    icon: /* @__PURE__ */ jsxRuntimeExports.jsx(IconRepeatCycle, { size: 13 })
  },
  {
    value: "weekly",
    label: "Weekly",
    description: "Once every week on this day",
    icon: /* @__PURE__ */ jsxRuntimeExports.jsx(IconRepeatCycle, { size: 13 })
  },
  {
    value: "monthly",
    label: "Monthly",
    description: "Same day every month",
    icon: /* @__PURE__ */ jsxRuntimeExports.jsx(IconRepeatCycle, { size: 13 })
  },
  {
    value: "interval",
    label: "Custom Interval",
    description: "Repeat after fixed minutes",
    icon: /* @__PURE__ */ jsxRuntimeExports.jsx(IconRepeatCycle, { size: 13 })
  }
];
const INTERVAL_PRESETS = [
  { value: 15, label: "15m" },
  { value: 30, label: "30m" },
  { value: 60, label: "1h" },
  { value: 120, label: "2h" }
];
function toDateTimeLocalValue(date) {
  const y = date.getFullYear();
  const m = String(date.getMonth() + 1).padStart(2, "0");
  const d = String(date.getDate()).padStart(2, "0");
  const hh = String(date.getHours()).padStart(2, "0");
  const mm = String(date.getMinutes()).padStart(2, "0");
  return `${y}-${m}-${d}T${hh}:${mm}`;
}
function defaultFutureDateTimeLocal(offsetMinutes = 30) {
  return toDateTimeLocalValue(new Date(Date.now() + offsetMinutes * 6e4));
}
const RemindersPage = ({
  mode,
  initialFilter = "upcoming",
  highlightId = null,
  onBack
}) => {
  const [reminders, setReminders] = reactExports.useState(() => loadReminders());
  const [activeFilter, setActiveFilter] = reactExports.useState(initialFilter);
  const [nowMs, setNowMs] = reactExports.useState(() => Date.now());
  const [nativePerm, setNativePerm] = reactExports.useState("web");
  const [webPerm, setWebPerm] = reactExports.useState(
    () => getWebNotificationPermissionState()
  );
  const [batteryRestricted, setBatteryRestricted] = reactExports.useState(false);
  const [formOpen, setFormOpen] = reactExports.useState(false);
  const [editingId, setEditingId] = reactExports.useState(null);
  const [snoozeMenuId, setSnoozeMenuId] = reactExports.useState(null);
  const [formError, setFormError] = reactExports.useState(null);
  const [saving, setSaving] = reactExports.useState(false);
  const [title, setTitle] = reactExports.useState("");
  const [notes, setNotes] = reactExports.useState("");
  const [dateTimeLocal, setDateTimeLocal] = reactExports.useState(() => defaultFutureDateTimeLocal(30));
  const [kind, setKind] = reactExports.useState("reminder");
  const [priority, setPriority] = reactExports.useState("normal");
  const [recurrence, setRecurrence] = reactExports.useState("none");
  const [intervalMinutes, setIntervalMinutes] = reactExports.useState(60);
  const [speakAloud, setSpeakAloud] = reactExports.useState(true);
  reactExports.useEffect(() => {
    setActiveFilter(initialFilter);
  }, [initialFilter]);
  reactExports.useEffect(() => {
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
  reactExports.useEffect(() => {
    const hasImminent = reminders.some((r) => {
      if (r.status !== "scheduled" && r.status !== "snoozed" && r.status !== "ringing") {
        return false;
      }
      const diff = Date.parse(r.triggerAtUtc) - Date.now();
      return diff <= 12e4;
    });
    const intervalMs = hasImminent ? 1e3 : 15e3;
    const timer = setInterval(() => setNowMs(Date.now()), intervalMs);
    return () => clearInterval(timer);
  }, [reminders]);
  const counts = reactExports.useMemo(
    () => ({
      upcoming: filterReminders(reminders, "upcoming", nowMs).length,
      missed: filterReminders(reminders, "missed", nowMs).length,
      completed: filterReminders(reminders, "completed", nowMs).length,
      all: filterReminders(reminders, "all", nowMs).length
    }),
    [reminders, nowMs]
  );
  const visibleReminders = reactExports.useMemo(
    () => filterReminders(reminders, activeFilter, nowMs),
    [reminders, activeFilter, nowMs]
  );
  const resetForm = () => {
    setEditingId(null);
    setTitle("");
    setNotes("");
    setDateTimeLocal(defaultFutureDateTimeLocal(30));
    setKind("reminder");
    setPriority("normal");
    setRecurrence("none");
    setIntervalMinutes(60);
    setSpeakAloud(true);
    setFormError(null);
  };
  const openCreateForm = () => {
    haptics.light();
    resetForm();
    setFormOpen(true);
  };
  const openEditForm = (item) => {
    haptics.light();
    setEditingId(item.id);
    setTitle(item.title);
    setNotes(item.notes || "");
    const parsedMs = Date.parse(item.triggerAtUtc);
    setDateTimeLocal(
      Number.isFinite(parsedMs) && parsedMs > Date.now() ? toDateTimeLocalValue(new Date(parsedMs)) : defaultFutureDateTimeLocal(15)
    );
    setKind(item.kind);
    setPriority(item.priority);
    setRecurrence(item.recurrence);
    setIntervalMinutes(item.intervalMinutes || 60);
    setSpeakAloud(item.speakAloud);
    setFormError(null);
    setFormOpen(true);
  };
  const handleSave = async (e) => {
    e.preventDefault();
    const cleanTitle = title.trim();
    if (!cleanTitle) {
      setFormError("Please enter what you want to be reminded about.");
      return;
    }
    const parsedDate = parseDateTimeLocalInput(dateTimeLocal);
    const triggerMs = parsedDate ? parsedDate.getTime() : NaN;
    if (!parsedDate || !Number.isFinite(triggerMs)) {
      setFormError("Please choose a valid date and time.");
      return;
    }
    if (triggerMs <= Date.now() - 5e3) {
      setFormError("Choose a future date and time.");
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
          intervalMinutes: recurrence === "interval" ? intervalMinutes : void 0,
          speakAloud,
          triggerAtUtc,
          timezone: getLocalTimezone(),
          status: "scheduled"
        });
      } else {
        await createAndScheduleReminder({
          title: cleanTitle,
          notes: notes.trim() || void 0,
          kind,
          priority,
          recurrence,
          intervalMinutes: recurrence === "interval" ? intervalMinutes : void 0,
          speakAloud,
          triggerAtUtc,
          timezone: getLocalTimezone()
        });
      }
      haptics.success();
      setFormOpen(false);
      resetForm();
      if (activeFilter === "completed" || activeFilter === "missed") {
        setActiveFilter("upcoming");
      }
    } catch (err) {
      setFormError(err instanceof Error ? err.message : "Unable to save reminder.");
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
  const isMobile = mode === "mobile";
  const filterSegmentOptions = reactExports.useMemo(
    () => FILTER_TABS.map((tab) => ({
      value: tab.id,
      label: tab.label,
      badge: counts[tab.id] > 0 ? String(counts[tab.id]) : void 0
    })),
    [counts]
  );
  return /* @__PURE__ */ jsxRuntimeExports.jsxs(
    "div",
    {
      className: `flex flex-col h-full w-full overflow-hidden bg-[#F7F2E9] dark:bg-[#171310] text-[#1F1B18] dark:text-[#F4EEE6] ${isMobile ? "fixed inset-0 z-[60]" : "relative"}`,
      children: [
        /* @__PURE__ */ jsxRuntimeExports.jsxs(
          "header",
          {
            className: `shrink-0 flex items-center justify-between gap-3 border-b border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.08] bg-[#F7F2E9]/95 dark:bg-[#171310]/95 backdrop-blur-md ${isMobile ? "px-4 pb-3 pt-[max(0.85rem,env(safe-area-inset-top))]" : "px-7 py-4"}`,
            children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-3 min-w-0", children: [
                isMobile && onBack && /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "button",
                  {
                    type: "button",
                    onClick: () => {
                      haptics.light();
                      onBack();
                    },
                    "aria-label": "Back to Home",
                    className: "clay-btn-soft w-10 h-10 -ml-1 rounded-xl flex items-center justify-center text-[#1F1B18] dark:text-[#F4EEE6] shrink-0",
                    children: /* @__PURE__ */ jsxRuntimeExports.jsx(ArrowLeft, { size: 18, strokeWidth: 1.75 })
                  }
                ),
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "clay-inset w-7 h-7 rounded-lg flex items-center justify-center text-[#C94B30] dark:text-[#F07A5B] shrink-0", children: /* @__PURE__ */ jsxRuntimeExports.jsx(IconReminderBell, { size: 15 }) }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("h1", { className: "font-display text-lg font-semibold tracking-tight truncate", children: "Reminders" })
                  ] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-[11px] font-mono tabular-nums text-[#7A7066] dark:text-[#9A8E80] truncate mt-0.5", children: [
                    counts.upcoming,
                    " upcoming · ",
                    getLocalTimezone()
                  ] })
                ] })
              ] }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "button",
                {
                  type: "button",
                  onClick: formOpen ? () => {
                    haptics.light();
                    setFormOpen(false);
                    resetForm();
                  } : openCreateForm,
                  className: `min-h-[40px] px-3.5 rounded-xl text-xs font-semibold flex items-center gap-1.5 shrink-0 ${formOpen ? "clay-btn-soft text-[#5C5349] dark:text-[#CFC5B8]" : "clay-btn-primary"}`,
                  children: [
                    formOpen ? /* @__PURE__ */ jsxRuntimeExports.jsx(X, { size: 15 }) : /* @__PURE__ */ jsxRuntimeExports.jsx(Plus, { size: 15 }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: formOpen ? "Close" : "New Reminder" })
                  ]
                }
              )
            ]
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "div",
          {
            className: `flex-1 overflow-y-auto custom-scrollbar ${isMobile ? "px-4 pt-3.5 pb-[max(1.5rem,env(safe-area-inset-bottom))]" : "px-7 py-5"}`,
            children: /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "w-full max-w-3xl mx-auto space-y-4", children: [
              nativePerm === "denied" && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "clay-card rounded-2xl px-4 py-3 ring-1 ring-[#DC5537]/30 dark:ring-[#F07A5B]/35 flex items-center justify-between gap-3", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-start gap-2.5 min-w-0", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "clay-inset w-8 h-8 rounded-xl flex items-center justify-center text-[#C94B30] dark:text-[#F5A087] shrink-0 mt-0.5", children: /* @__PURE__ */ jsxRuntimeExports.jsx(CircleAlert, { size: 15 }) }),
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Background Android alerts are blocked" }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] mt-0.5", children: "Allow notifications so reminders still ring when your screen is locked." })
                  ] })
                ] }),
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "button",
                  {
                    type: "button",
                    onClick: handleRequestPerm,
                    className: "clay-btn-primary min-h-[36px] px-3.5 rounded-xl text-xs font-semibold shrink-0",
                    children: "Enable"
                  }
                )
              ] }),
              nativePerm !== "denied" && batteryRestricted && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "clay-card rounded-2xl px-4 py-3 flex items-center justify-between gap-3", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Keep alarms reliable in deep sleep" }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#6B6259] dark:text-[#9A8E80] mt-0.5", children: "Allow unrestricted background battery so Android battery savers don't delay scheduled alerts." })
                ] }),
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "button",
                  {
                    type: "button",
                    onClick: handleAllowUnrestrictedBattery,
                    className: "clay-btn-teal min-h-[36px] px-3.5 rounded-xl text-xs font-semibold shrink-0",
                    children: "Allow"
                  }
                )
              ] }),
              nativePerm === "web" && webPerm === "default" && counts.upcoming > 0 && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "clay-surface-soft rounded-2xl px-4 py-3 flex items-center justify-between gap-3", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#5A5148] dark:text-[#C9BEB0] min-w-0", children: "Enable browser notifications to get alerts even when this tab is minimized." }),
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "button",
                  {
                    type: "button",
                    onClick: handleRequestWebPerm,
                    className: "clay-btn-soft min-h-[34px] px-3 rounded-xl text-xs font-semibold shrink-0",
                    children: "Enable"
                  }
                )
              ] }),
              formOpen && /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "form",
                {
                  onSubmit: handleSave,
                  className: "clay-card rounded-[24px] p-4 sm:p-5 space-y-4",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[10px] font-mono uppercase tracking-[0.14em] text-[#8A8075] dark:text-[#9A8E80]", children: editingId ? "Modify Alert" : "New Schedule" }),
                        /* @__PURE__ */ jsxRuntimeExports.jsx("h2", { className: "text-sm font-semibold tracking-tight mt-0.5", children: editingId ? "Edit Reminder" : "Schedule New Reminder" })
                      ] }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx(
                        "button",
                        {
                          type: "button",
                          onClick: () => {
                            haptics.light();
                            setFormOpen(false);
                            resetForm();
                          },
                          "aria-label": "Close form",
                          className: "clay-btn-soft w-8 h-8 rounded-xl flex items-center justify-center text-[#6B6259] dark:text-[#9A8E80]",
                          children: /* @__PURE__ */ jsxRuntimeExports.jsx(X, { size: 14 })
                        }
                      )
                    ] }),
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-3.5", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsx("label", { className: "block text-[11px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#9A8E80] mb-1.5", children: "Title" }),
                        /* @__PURE__ */ jsxRuntimeExports.jsx(
                          "input",
                          {
                            type: "text",
                            value: title,
                            onChange: (e) => setTitle(e.target.value),
                            placeholder: "e.g., Morning workout, Call Dr. Sen, Take vitamin D",
                            maxLength: 180,
                            autoFocus: true,
                            className: "clay-input w-full min-h-[44px] px-3.5 rounded-xl text-sm"
                          }
                        )
                      ] }),
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsxs("label", { className: "block text-[11px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#9A8E80] mb-1.5", children: [
                          "Notes ",
                          /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "font-normal opacity-75", children: "(Optional)" })
                        ] }),
                        /* @__PURE__ */ jsxRuntimeExports.jsx(
                          "input",
                          {
                            type: "text",
                            value: notes,
                            onChange: (e) => setNotes(e.target.value),
                            placeholder: "Add context or checklist details...",
                            maxLength: 300,
                            className: "clay-input w-full min-h-[40px] px-3.5 rounded-xl text-xs"
                          }
                        )
                      ] }),
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsx("label", { className: "block text-[11px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#9A8E80] mb-1.5", children: "When" }),
                        /* @__PURE__ */ jsxRuntimeExports.jsx(
                          ClayDateTimePicker,
                          {
                            value: dateTimeLocal,
                            onChange: (next) => {
                              setDateTimeLocal(next);
                              setFormError(null);
                            },
                            accent: priority === "urgent" || kind === "alarm" ? "coral" : "teal"
                          }
                        )
                      ] }),
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "grid grid-cols-1 sm:grid-cols-3 gap-3", children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { children: [
                          /* @__PURE__ */ jsxRuntimeExports.jsx("label", { className: "block text-[11px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#9A8E80] mb-1.5", children: "Type" }),
                          /* @__PURE__ */ jsxRuntimeExports.jsx(
                            ClaySegmentedControl,
                            {
                              ariaLabel: "Reminder type",
                              value: kind,
                              accent: "coral",
                              size: "sm",
                              onChange: (nextKind) => {
                                setKind(nextKind);
                                if (nextKind === "alarm") setPriority("urgent");
                              },
                              options: [
                                { value: "reminder", label: "Reminder" },
                                { value: "alarm", label: "Alarm" },
                                { value: "timer", label: "Timer" }
                              ]
                            }
                          )
                        ] }),
                        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { children: [
                          /* @__PURE__ */ jsxRuntimeExports.jsx("label", { className: "block text-[11px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#9A8E80] mb-1.5", children: "Priority" }),
                          /* @__PURE__ */ jsxRuntimeExports.jsx(
                            ClaySegmentedControl,
                            {
                              ariaLabel: "Reminder priority",
                              value: priority,
                              accent: priority === "urgent" ? "coral" : "teal",
                              size: "sm",
                              onChange: setPriority,
                              options: [
                                { value: "normal", label: "Normal" },
                                { value: "urgent", label: "Urgent" }
                              ]
                            }
                          )
                        ] }),
                        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { children: [
                          /* @__PURE__ */ jsxRuntimeExports.jsx("label", { className: "block text-[11px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#9A8E80] mb-1.5", children: "Repeat" }),
                          /* @__PURE__ */ jsxRuntimeExports.jsx(
                            ClaySelect,
                            {
                              ariaLabel: "Recurrence pattern",
                              value: recurrence,
                              variant: "inset",
                              onChange: setRecurrence,
                              options: RECURRENCE_OPTIONS
                            }
                          )
                        ] })
                      ] }),
                      recurrence === "interval" && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "clay-surface-soft rounded-2xl p-3 space-y-2", children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsx("label", { className: "block text-[11px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#9A8E80]", children: "Repeat Interval" }),
                        /* @__PURE__ */ jsxRuntimeExports.jsx(
                          ClayStepper,
                          {
                            ariaLabel: "Repeat every minutes",
                            value: intervalMinutes,
                            min: 1,
                            max: 10080,
                            step: 5,
                            unitLabel: "minutes",
                            presets: INTERVAL_PRESETS,
                            onChange: setIntervalMinutes
                          }
                        )
                      ] }),
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex flex-wrap items-center justify-between gap-3 pt-1", children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsxs(
                          "button",
                          {
                            type: "button",
                            role: "switch",
                            "aria-checked": speakAloud,
                            onClick: () => {
                              haptics.light();
                              setSpeakAloud((v) => !v);
                            },
                            className: "clay-surface-soft min-h-[38px] px-3 py-1.5 rounded-xl flex items-center gap-2 text-xs text-[#4E463E] dark:text-[#D5C9BB]",
                            children: [
                              speakAloud ? /* @__PURE__ */ jsxRuntimeExports.jsx(Volume2, { size: 14, className: "text-[#2C6769] dark:text-[#63BEB9]" }) : /* @__PURE__ */ jsxRuntimeExports.jsx(VolumeX, { size: 14, className: "text-[#8E8275]" }),
                              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Speak aloud when idle" }),
                              /* @__PURE__ */ jsxRuntimeExports.jsx(
                                "span",
                                {
                                  className: `ml-1 w-2 h-2 rounded-full ${speakAloud ? "bg-[#2C6769] dark:bg-[#63BEB9]" : "bg-[#8A8075]/40 dark:bg-[#8E8275]/40"}`
                                }
                              )
                            ]
                          }
                        ),
                        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2 ml-auto", children: [
                          /* @__PURE__ */ jsxRuntimeExports.jsx(
                            "button",
                            {
                              type: "button",
                              onClick: () => {
                                haptics.light();
                                setFormOpen(false);
                                resetForm();
                              },
                              className: "clay-btn-soft min-h-[40px] px-4 rounded-xl text-xs font-medium text-[#5C5349] dark:text-[#CFC5B8]",
                              children: "Cancel"
                            }
                          ),
                          /* @__PURE__ */ jsxRuntimeExports.jsx(
                            "button",
                            {
                              type: "submit",
                              disabled: saving,
                              className: "clay-btn-primary min-h-[40px] px-4 rounded-xl text-xs font-semibold disabled:opacity-60",
                              children: saving ? "Saving..." : editingId ? "Save Changes" : "Schedule"
                            }
                          )
                        ] })
                      ] })
                    ] }),
                    formError && /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#C94B30] dark:text-[#F5A087] font-medium", children: formError })
                  ]
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2 flex-wrap", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  ClaySegmentedControl,
                  {
                    ariaLabel: "Filter reminders",
                    value: activeFilter,
                    accent: "teal",
                    size: "sm",
                    className: "w-full sm:w-auto sm:min-w-[340px]",
                    onChange: setActiveFilter,
                    options: filterSegmentOptions
                  }
                ),
                activeFilter === "missed" && counts.missed > 0 && /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "button",
                  {
                    type: "button",
                    onClick: () => {
                      haptics.medium();
                      void handleClearMissedReminders();
                    },
                    className: "clay-btn-soft min-h-[36px] px-3.5 rounded-xl text-xs font-semibold text-[#5C5349] dark:text-[#CFC5B8]",
                    children: "Clear Missed"
                  }
                )
              ] }),
              visibleReminders.length === 0 ? /* @__PURE__ */ jsxRuntimeExports.jsx(
                ClayEmptyState,
                {
                  accent: "coral",
                  icon: /* @__PURE__ */ jsxRuntimeExports.jsx(IconReminderBell, { size: 22 }),
                  title: activeFilter === "upcoming" ? "No upcoming reminders" : activeFilter === "missed" ? "No missed reminders" : activeFilter === "completed" ? "No completed reminders yet" : "No reminders scheduled",
                  description: activeFilter === "missed" ? "Every alert fired on schedule. Any missed alerts while offline appear here." : 'Schedule manually or tell JARVIS in Chat, Voice, or Camera — for example, "Remind me tomorrow at 7 AM".',
                  actionLabel: !formOpen ? "Schedule Reminder" : void 0,
                  actionIcon: /* @__PURE__ */ jsxRuntimeExports.jsx(Plus, { size: 14 }),
                  onAction: !formOpen ? openCreateForm : void 0,
                  secondaryLabel: activeFilter !== "all" && counts.all > 0 ? "View All" : void 0,
                  onSecondaryAction: activeFilter !== "all" && counts.all > 0 ? () => setActiveFilter("all") : void 0
                }
              ) : /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "space-y-2.5", children: visibleReminders.map((item) => {
                const isActive = item.status === "scheduled" || item.status === "snoozed" || item.status === "ringing";
                const isHighlighted = highlightId === item.id;
                const isRinging = item.status === "ringing";
                const isMissed = item.status === "missed";
                const isCompleted = item.status === "completed";
                return /* @__PURE__ */ jsxRuntimeExports.jsxs(
                  "div",
                  {
                    className: `clay-card rounded-2xl px-4 py-3.5 transition-all ${isRinging || isHighlighted ? "ring-2 ring-[#DC5537]/45 dark:ring-[#F07A5B]/50" : isMissed ? "ring-1 ring-[#DC5537]/28 dark:ring-[#F07A5B]/30" : ""}`,
                    children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-start justify-between gap-3", children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-start gap-3 min-w-0 flex-1", children: [
                          /* @__PURE__ */ jsxRuntimeExports.jsx(
                            "button",
                            {
                              type: "button",
                              onClick: () => {
                                haptics.success();
                                void handleCompleteReminder(item.id);
                              },
                              disabled: isCompleted,
                              "aria-label": isCompleted ? "Completed" : `Mark ${item.title} done`,
                              className: `mt-0.5 w-7 h-7 rounded-full flex items-center justify-center shrink-0 transition-all ${isCompleted ? "clay-btn-teal" : "clay-inset text-transparent hover:text-[#2C6769] dark:hover:text-[#63BEB9]"}`,
                              children: /* @__PURE__ */ jsxRuntimeExports.jsx(Check, { size: 13, strokeWidth: 2.5 })
                            }
                          ),
                          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0 flex-1", children: [
                            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2 flex-wrap", children: [
                              item.kind === "alarm" ? /* @__PURE__ */ jsxRuntimeExports.jsx(
                                IconAlarmClock,
                                {
                                  size: 14,
                                  className: "text-[#C94B30] dark:text-[#F5A087] shrink-0"
                                }
                              ) : null,
                              /* @__PURE__ */ jsxRuntimeExports.jsx(
                                "p",
                                {
                                  className: `text-sm font-semibold leading-snug break-words ${isCompleted ? "line-through text-[#8E8275]" : "text-[#1F1B18] dark:text-[#F4EEE6]"}`,
                                  children: item.title
                                }
                              ),
                              item.priority === "urgent" && !isCompleted && /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[10px] font-mono uppercase tracking-wider text-[#C94B30] dark:text-[#F5A087] font-semibold", children: "· Urgent" })
                            ] }),
                            item.notes && /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#9A8E80] mt-0.5 break-words", children: item.notes }),
                            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex flex-wrap items-center gap-x-3 gap-y-1 mt-1.5 text-[11px] font-mono tabular-nums text-[#6B6259] dark:text-[#9A8E80]", children: [
                              /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "inline-flex items-center gap-1", children: [
                                /* @__PURE__ */ jsxRuntimeExports.jsx(Clock, { size: 11 }),
                                formatReminderLocalTime(item.triggerAtUtc, item.timezone)
                              ] }),
                              isActive && /* @__PURE__ */ jsxRuntimeExports.jsx(
                                "span",
                                {
                                  className: isRinging ? "text-[#C94B30] dark:text-[#F5A087] font-semibold" : "text-[#2C6769] dark:text-[#63BEB9] font-medium",
                                  children: isRinging ? "Ringing now" : formatReminderCountdown(item.triggerAtUtc, nowMs)
                                }
                              ),
                              isMissed && /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[#C94B30] dark:text-[#F5A087] font-medium", children: "Missed" }),
                              item.status === "snoozed" && /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "text-[#9A6B2F] dark:text-[#E8B165]", children: [
                                "Snoozed (",
                                item.snoozeCount,
                                "×)"
                              ] }),
                              item.recurrence !== "none" && /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "inline-flex items-center gap-1", children: [
                                /* @__PURE__ */ jsxRuntimeExports.jsx(IconRepeatCycle, { size: 11 }),
                                formatRecurrenceLabel(item.recurrence, item.intervalMinutes)
                              ] })
                            ] })
                          ] })
                        ] }),
                        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-1.5 shrink-0", children: [
                          !isCompleted && /* @__PURE__ */ jsxRuntimeExports.jsx(
                            "button",
                            {
                              type: "button",
                              onClick: () => {
                                haptics.light();
                                setSnoozeMenuId((cur) => cur === item.id ? null : item.id);
                              },
                              "aria-label": "Snooze reminder",
                              title: "Snooze",
                              className: "clay-btn-soft min-h-[34px] px-2.5 rounded-xl text-[11px] font-medium text-[#5A5148] dark:text-[#CFC5B8]",
                              children: "Snooze"
                            }
                          ),
                          /* @__PURE__ */ jsxRuntimeExports.jsx(
                            "button",
                            {
                              type: "button",
                              onClick: () => openEditForm(item),
                              "aria-label": `Edit ${item.title}`,
                              title: "Edit",
                              className: "clay-btn-soft w-8 h-8 rounded-xl flex items-center justify-center text-[#6B6259] dark:text-[#9A8E80] hover:text-[#1F1B18] dark:hover:text-[#F4EEE6]",
                              children: /* @__PURE__ */ jsxRuntimeExports.jsx(Pencil, { size: 13 })
                            }
                          ),
                          /* @__PURE__ */ jsxRuntimeExports.jsx(
                            "button",
                            {
                              type: "button",
                              onClick: () => {
                                haptics.medium();
                                void handleDeleteReminder(item.id);
                              },
                              "aria-label": `Delete ${item.title}`,
                              title: "Delete",
                              className: "clay-btn-soft w-8 h-8 rounded-xl flex items-center justify-center text-[#6B6259] dark:text-[#9A8E80] hover:text-[#C94B30] dark:hover:text-[#F5A087]",
                              children: /* @__PURE__ */ jsxRuntimeExports.jsx(Trash2, { size: 13 })
                            }
                          )
                        ] })
                      ] }),
                      snoozeMenuId === item.id && !isCompleted && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "clay-inset mt-3 rounded-xl px-3 py-2 flex items-center justify-between gap-2 flex-wrap", children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] font-medium text-[#6B6259] dark:text-[#9A8E80]", children: "Snooze by:" }),
                        /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "flex items-center gap-1.5", children: [5, 10, 30].map((mins) => /* @__PURE__ */ jsxRuntimeExports.jsxs(
                          "button",
                          {
                            type: "button",
                            onClick: () => {
                              haptics.light();
                              setSnoozeMenuId(null);
                              void handleSnoozeReminder(item.id, mins);
                            },
                            className: "clay-btn-soft min-h-[30px] px-2.5 rounded-lg text-xs font-mono tabular-nums text-[#1F1B18] dark:text-[#F4EEE6]",
                            children: [
                              mins,
                              "m"
                            ]
                          },
                          mins
                        )) })
                      ] })
                    ]
                  },
                  item.id
                );
              }) })
            ] })
          }
        )
      ]
    }
  );
};
export {
  RemindersPage
};
