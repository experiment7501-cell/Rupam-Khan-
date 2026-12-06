import React, { useCallback, useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { AnimatePresence, motion } from 'motion/react';
import { Check, ChevronDown } from 'lucide-react';
import { haptics } from '../lib/haptics';
import { EASE_OUT_EXPO, SPRING_SNAPPY } from '../lib/motion';

export interface ClaySelectOption<T extends string | number> {
  value: T;
  label: string;
  badge?: string;
  description?: string;
  icon?: React.ReactNode;
}

interface ClaySelectProps<T extends string | number> {
  value: T;
  options: ReadonlyArray<ClaySelectOption<T>>;
  onChange: (value: NoInfer<T>) => void;
  ariaLabel: string;
  compact?: boolean;
  variant?: 'surface' | 'inset';
  className?: string;
}

interface MenuCoords {
  top: number;
  left: number;
  width: number;
  openUpward: boolean;
}

export function ClaySelect<T extends string | number>({
  value,
  options,
  onChange,
  ariaLabel,
  compact = false,
  variant = 'surface',
  className = '',
}: ClaySelectProps<T>) {
  const [open, setOpen] = useState(false);
  const [coords, setCoords] = useState<MenuCoords | null>(null);
  const [highlightedIndex, setHighlightedIndex] = useState<number>(() => {
    const idx = options.findIndex((opt) => opt.value === value);
    return idx >= 0 ? idx : 0;
  });
  const triggerRef = useRef<HTMLButtonElement | null>(null);
  const listboxRef = useRef<HTMLDivElement | null>(null);
  const listboxId = useId();

  const selectedIndex = Math.max(
    0,
    options.findIndex((opt) => opt.value === value)
  );
  const selectedOption = options[selectedIndex] ?? options[0];

  const hasDescriptions = options.some((opt) => Boolean(opt.description));

  const computePosition = useCallback(() => {
    const el = triggerRef.current;
    if (!el || typeof window === 'undefined') return;
    const rect = el.getBoundingClientRect();
    const rowHeight = hasDescriptions ? 54 : 44;
    const estimatedHeight = Math.min(310, options.length * rowHeight + 16);
    const spaceBelow = window.innerHeight - rect.bottom - 16;
    const spaceAbove = rect.top - 16;
    const openUpward = spaceBelow < estimatedHeight && spaceAbove > spaceBelow;

    const menuWidth = Math.min(window.innerWidth - 24, Math.max(rect.width, hasDescriptions ? 248 : 204));
    const maxLeft = window.innerWidth - menuWidth - 12;
    const clampedLeft = Math.max(12, Math.min(rect.left, maxLeft));

    const top = openUpward
      ? Math.max(12, rect.top - estimatedHeight - 6)
      : Math.min(window.innerHeight - estimatedHeight - 12, rect.bottom + 6);

    setCoords({
      top,
      left: clampedLeft,
      width: menuWidth,
      openUpward,
    });
  }, [hasDescriptions, options.length]);

  useLayoutEffect(() => {
    if (!open) return;
    computePosition();
    setHighlightedIndex(selectedIndex);
  }, [open, computePosition, selectedIndex]);

  const handleSelect = useCallback(
    (nextValue: T) => {
      haptics.light();
      onChange(nextValue);
      setOpen(false);
      triggerRef.current?.focus();
    },
    [onChange]
  );

  useEffect(() => {
    if (!open) return;
    const onResizeOrScroll = () => computePosition();
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.preventDefault();
        setOpen(false);
        triggerRef.current?.focus();
        return;
      }
      if (e.key === 'ArrowDown') {
        e.preventDefault();
        setHighlightedIndex((prev) => (prev + 1) % Math.max(1, options.length));
        return;
      }
      if (e.key === 'ArrowUp') {
        e.preventDefault();
        setHighlightedIndex((prev) => (prev - 1 + options.length) % Math.max(1, options.length));
        return;
      }
      if (e.key === 'Home') {
        e.preventDefault();
        setHighlightedIndex(0);
        return;
      }
      if (e.key === 'End') {
        e.preventDefault();
        setHighlightedIndex(Math.max(0, options.length - 1));
        return;
      }
      if (e.key === 'Enter' || e.key === ' ') {
        e.preventDefault();
        const target = options[highlightedIndex];
        if (target) {
          handleSelect(target.value);
        }
      }
    };
    window.addEventListener('resize', onResizeOrScroll);
    window.addEventListener('scroll', onResizeOrScroll, true);
    window.addEventListener('keydown', onKeyDown);
    return () => {
      window.removeEventListener('resize', onResizeOrScroll);
      window.removeEventListener('scroll', onResizeOrScroll, true);
      window.removeEventListener('keydown', onKeyDown);
    };
  }, [open, computePosition, options, highlightedIndex, handleSelect]);

  const handleTriggerKeyDown = (e: React.KeyboardEvent<HTMLButtonElement>) => {
    if (!open && (e.key === 'ArrowDown' || e.key === 'ArrowUp')) {
      e.preventDefault();
      haptics.light();
      setOpen(true);
    }
  };

  const handleToggle = () => {
    haptics.light();
    setOpen((prev) => !prev);
  };

  const triggerBaseClass =
    variant === 'inset'
      ? 'clay-input'
      : 'clay-surface-soft';

  const menuPortal =
    typeof document !== 'undefined'
      ? createPortal(
          <AnimatePresence>
            {open && coords && (
              <div className="fixed inset-0 z-[220]" aria-hidden={false}>
                {/* Dismiss scrim */}
                <motion.div
                  initial={{ opacity: 0 }}
                  animate={{ opacity: 1 }}
                  exit={{ opacity: 0 }}
                  transition={{ duration: 0.14 }}
                  onClick={() => setOpen(false)}
                  className="fixed inset-0 bg-[#1F1B18]/18 dark:bg-black/45"
                />

                {/* Theme-synced Sculpted Clay Popover Menu */}
                <motion.div
                  ref={listboxRef}
                  id={listboxId}
                  role="listbox"
                  aria-label={ariaLabel}
                  initial={{
                    opacity: 0,
                    scale: 0.96,
                    y: coords.openUpward ? 6 : -6,
                  }}
                  animate={{ opacity: 1, scale: 1, y: 0 }}
                  exit={{
                    opacity: 0,
                    scale: 0.96,
                    y: coords.openUpward ? 4 : -4,
                  }}
                  transition={{ duration: 0.16, ease: EASE_OUT_EXPO }}
                  style={{
                    position: 'fixed',
                    top: coords.top,
                    left: coords.left,
                    width: coords.width,
                  }}
                  className="clay-card rounded-2xl p-1.5 shadow-[0_18px_40px_rgba(31,27,24,0.18),0_2px_8px_rgba(31,27,24,0.08)] dark:shadow-[0_20px_44px_rgba(0,0,0,0.64),0_2px_10px_rgba(0,0,0,0.4)] transform-gpu will-change-transform"
                >
                  <div className="space-y-0.5 max-h-[280px] overflow-y-auto custom-scrollbar pr-0.5">
                    {options.map((opt, idx) => {
                      const isSelected = opt.value === value;
                      const isHighlighted = idx === highlightedIndex;
                      return (
                        <button
                          key={String(opt.value)}
                          type="button"
                          role="option"
                          aria-selected={isSelected}
                          onMouseEnter={() => setHighlightedIndex(idx)}
                          onClick={() => handleSelect(opt.value)}
                          className={`w-full ${
                            opt.description ? 'min-h-[48px] py-2' : 'min-h-[41px] py-2'
                          } px-3 rounded-xl text-left flex items-center justify-between gap-2.5 transition-all ${
                            isSelected
                              ? 'bg-[#DC5537]/12 dark:bg-[#F07A5B]/16 text-[#B63E23] dark:text-[#F5A087] font-semibold shadow-[inset_0_1px_0_rgba(255,255,255,0.45)] dark:shadow-none'
                              : isHighlighted
                                ? 'bg-[#1F1B18]/[0.06] dark:bg-[#F4EEE6]/[0.08] text-[#1F1B18] dark:text-[#F4EEE6] font-medium'
                                : 'text-[#1F1B18] dark:text-[#F4EEE6] hover:bg-[#1F1B18]/[0.05] dark:hover:bg-[#F4EEE6]/[0.07] font-medium'
                          }`}
                        >
                          <div className="flex items-center gap-2.5 min-w-0 flex-1">
                            {opt.icon && (
                              <span
                                className={`shrink-0 flex items-center justify-center w-6 h-6 rounded-lg ${
                                  isSelected
                                    ? 'bg-[#DC5537]/15 dark:bg-[#F07A5B]/20 text-[#C94B30] dark:text-[#F5A087]'
                                    : 'bg-[#1F1B18]/[0.05] dark:bg-[#F4EEE6]/[0.06] text-[#7A7066] dark:text-[#A89C8E]'
                                }`}
                              >
                                {opt.icon}
                              </span>
                            )}
                            <div className="min-w-0 flex-1">
                              <div className="flex items-center gap-1.5">
                                <span className="text-xs truncate">{opt.label}</span>
                                {opt.badge && (
                                  <span
                                    className={`text-[10px] font-medium shrink-0 ${
                                      isSelected
                                        ? 'text-[#B63E23]/80 dark:text-[#F5A087]/80'
                                        : 'text-[#8A8075] dark:text-[#9A8E80]'
                                    }`}
                                  >
                                    · {opt.badge}
                                  </span>
                                )}
                              </div>
                              {opt.description && (
                                <p className="text-[10.5px] leading-snug text-[#7A7066] dark:text-[#9A8E80] truncate mt-0.5 font-normal">
                                  {opt.description}
                                </p>
                              )}
                            </div>
                          </div>
                          {isSelected && (
                            <Check
                              size={14}
                              className="shrink-0 text-[#C94B30] dark:text-[#F07A5B]"
                            />
                          )}
                        </button>
                      );
                    })}
                  </div>
                </motion.div>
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
        role="combobox"
        aria-label={ariaLabel}
        aria-expanded={open}
        aria-haspopup="listbox"
        aria-controls={open ? listboxId : undefined}
        onClick={handleToggle}
        onKeyDown={handleTriggerKeyDown}
        className={`w-full ${
          compact ? 'min-h-[38px]' : 'min-h-[42px]'
        } rounded-xl ${triggerBaseClass} transition-all px-3 flex items-center justify-between gap-2 text-left outline-none ${
          open
            ? '!border-[#2C6769]/55 dark:!border-[#63BEB9]/55 ring-2 ring-[#2C6769]/15 dark:ring-[#63BEB9]/18'
            : ''
        } ${className}`}
      >
        <span className="flex items-center gap-2 min-w-0">
          {selectedOption?.icon && (
            <span className="text-[#2C6769] dark:text-[#63BEB9] shrink-0 flex items-center">
              {selectedOption.icon}
            </span>
          )}
          <span className="text-xs font-medium text-[#1F1B18] dark:text-[#F4EEE6] truncate">
            {selectedOption?.label}
            {selectedOption?.badge ? ` · ${selectedOption.badge}` : ''}
          </span>
        </span>
        <motion.span
          animate={{ rotate: open ? 180 : 0 }}
          transition={SPRING_SNAPPY}
          className="text-[#7A7066] dark:text-[#9A8E80] shrink-0 flex items-center"
        >
          <ChevronDown size={14} />
        </motion.span>
      </button>
      {menuPortal}
    </>
  );
}
