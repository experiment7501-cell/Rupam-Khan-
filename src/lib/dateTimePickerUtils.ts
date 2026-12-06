export interface CalendarCell {
  key: string;
  date: Date;
  dayOfMonth: number;
  isCurrentMonth: boolean;
  isToday: boolean;
  isDisabled: boolean;
}

export function pad2(num: number): string {
  return String(Math.floor(Math.abs(num))).padStart(2, '0');
}

export function startOfLocalDay(date: Date): Date {
  return new Date(date.getFullYear(), date.getMonth(), date.getDate(), 0, 0, 0, 0);
}

export function isSameLocalDay(a: Date, b: Date): boolean {
  return (
    a.getFullYear() === b.getFullYear() &&
    a.getMonth() === b.getMonth() &&
    a.getDate() === b.getDate()
  );
}

export function parseLocalDateTimeValue(value: string): Date | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})$/.exec(value.trim());
  if (!match) return null;
  const year = Number(match[1]);
  const month = Number(match[2]) - 1;
  const day = Number(match[3]);
  const hour = Number(match[4]);
  const minute = Number(match[5]);
  const parsed = new Date(year, month, day, hour, minute, 0, 0);
  if (
    parsed.getFullYear() !== year ||
    parsed.getMonth() !== month ||
    parsed.getDate() !== day ||
    parsed.getHours() !== hour ||
    parsed.getMinutes() !== minute
  ) {
    return null;
  }
  return parsed;
}

export function formatLocalDateTimeValue(date: Date): string {
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}T${pad2(date.getHours())}:${pad2(date.getMinutes())}`;
}

export function to12HourParts(hour24: number): { hour12: number; meridiem: 'AM' | 'PM' } {
  const normalized = ((Math.floor(hour24) % 24) + 24) % 24;
  const meridiem: 'AM' | 'PM' = normalized >= 12 ? 'PM' : 'AM';
  const mod = normalized % 12;
  return {
    hour12: mod === 0 ? 12 : mod,
    meridiem,
  };
}

export function to24Hour(hour12: number, meridiem: 'AM' | 'PM'): number {
  const clamped = Math.max(1, Math.min(12, Math.floor(hour12)));
  if (meridiem === 'AM') {
    return clamped === 12 ? 0 : clamped;
  }
  return clamped === 12 ? 12 : clamped + 12;
}

/**
 * Generates a fixed 42-cell (6 weeks x 7 days, Monday-first) calendar matrix
 * so navigating between months never causes layout height shifts.
 */
export function buildCalendarMonthCells(
  year: number,
  monthIndex: number,
  minDate?: Date
): CalendarCell[] {
  const firstOfMonth = new Date(year, monthIndex, 1, 0, 0, 0, 0);
  // Convert Sunday=0..Saturday=6 into Monday=0..Sunday=6
  const mondayBasedWeekday = (firstOfMonth.getDay() + 6) % 7;
  const gridStart = new Date(year, monthIndex, 1 - mondayBasedWeekday, 0, 0, 0, 0);
  const today = startOfLocalDay(new Date());
  const minDayStart = minDate ? startOfLocalDay(minDate) : null;

  const cells: CalendarCell[] = [];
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
    const isCurrentMonth =
      cellDate.getFullYear() === year && cellDate.getMonth() === monthIndex;
    const isToday = isSameLocalDay(cellDate, today);
    const isDisabled = minDayStart ? cellDate.getTime() < minDayStart.getTime() : false;

    cells.push({
      key,
      date: cellDate,
      dayOfMonth: cellDate.getDate(),
      isCurrentMonth,
      isToday,
      isDisabled,
    });
  }
  return cells;
}

export function clampDateTimeNotBeforeMin(
  candidate: Date,
  minDate: Date
): { date: Date; wasClamped: boolean } {
  const normalizedCandidate = new Date(candidate.getTime());
  normalizedCandidate.setSeconds(0, 0);
  const normalizedMin = new Date(minDate.getTime());
  normalizedMin.setSeconds(0, 0);

  if (normalizedCandidate.getTime() < normalizedMin.getTime()) {
    return { date: normalizedMin, wasClamped: true };
  }
  return { date: normalizedCandidate, wasClamped: false };
}

export function formatRelativeScheduleHint(targetDate: Date, nowMs: number = Date.now()): string {
  const diffMs = targetDate.getTime() - nowMs;
  if (diffMs <= -30_000) return 'Past time';
  if (diffMs <= 60_000) return 'In < 1m';
  const totalMins = Math.round(diffMs / 60_000);
  if (totalMins < 60) return `In ${totalMins}m`;
  const hours = Math.floor(totalMins / 60);
  const mins = totalMins % 60;
  if (hours < 24) {
    return mins > 0 ? `In ${hours}h ${mins}m` : `In ${hours}h`;
  }
  const days = Math.round(hours / 24);
  if (days === 1) return 'Tomorrow';
  return `In ${days}d`;
}
