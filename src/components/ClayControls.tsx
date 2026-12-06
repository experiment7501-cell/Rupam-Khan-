import React, { useId } from 'react';
import { motion } from 'motion/react';
import { Minus, Plus } from 'lucide-react';
import { haptics } from '../lib/haptics';
import { SPRING_SNAPPY } from '../lib/motion';

export interface ClaySegmentOption<T extends string> {
  value: T;
  label: string;
  icon?: React.ReactNode;
  badge?: string;
}

interface ClaySegmentedControlProps<T extends string> {
  value: T;
  options: ReadonlyArray<ClaySegmentOption<T>>;
  onChange: (value: NoInfer<T>) => void;
  ariaLabel: string;
  accent?: 'teal' | 'coral';
  size?: 'sm' | 'md';
  className?: string;
}

export function ClaySegmentedControl<T extends string>({
  value,
  options,
  onChange,
  ariaLabel,
  accent = 'teal',
  size = 'md',
  className = '',
}: ClaySegmentedControlProps<T>) {
  const layoutGroupId = useId();

  return (
    <div
      role="radiogroup"
      aria-label={ariaLabel}
      className={`clay-inset rounded-2xl p-1 flex items-center gap-1 ${className}`}
    >
      {options.map((opt) => {
        const active = opt.value === value;
        return (
          <button
            key={opt.value}
            type="button"
            role="radio"
            aria-checked={active}
            onClick={() => {
              if (!active) {
                haptics.light();
                onChange(opt.value);
              }
            }}
            className={`relative flex-1 ${
              size === 'sm' ? 'min-h-[34px] px-2.5 text-[11px]' : 'min-h-[40px] px-3 text-xs'
            } rounded-xl font-semibold transition-colors flex items-center justify-center gap-1.5 select-none ${
              active
                ? accent === 'coral'
                  ? 'text-[#B63E23] dark:text-[#F5A087]'
                  : 'text-[#1F4E50] dark:text-[#86DAD5]'
                : 'text-[#74695E] dark:text-[#9E9284] hover:text-[#1F1B18] dark:hover:text-[#F4EEE6]'
            }`}
          >
            {active && (
              <motion.span
                layoutId={`clay-seg-${layoutGroupId}`}
                transition={SPRING_SNAPPY}
                className={`absolute inset-0 rounded-xl ${
                  accent === 'coral'
                    ? 'clay-surface-soft ring-1 ring-[#DC5537]/28 dark:ring-[#F07A5B]/30'
                    : 'clay-surface-soft ring-1 ring-[#2C6769]/28 dark:ring-[#63BEB9]/30'
                }`}
              />
            )}
            <span className="relative z-10 flex items-center gap-1.5 truncate">
              {opt.icon && <span className="shrink-0 flex items-center">{opt.icon}</span>}
              <span className="truncate">{opt.label}</span>
              {opt.badge && (
                <span className="text-[10px] font-mono tabular-nums opacity-70">{opt.badge}</span>
              )}
            </span>
          </button>
        );
      })}
    </div>
  );
}

interface ClayStepperProps {
  value: number;
  min?: number;
  max?: number;
  step?: number;
  unitLabel?: string;
  presets?: ReadonlyArray<{ value: number; label: string }>;
  onChange: (nextValue: number) => void;
  ariaLabel: string;
  className?: string;
}

export const ClayStepper: React.FC<ClayStepperProps> = ({
  value,
  min = 1,
  max = 10080,
  step = 5,
  unitLabel = 'min',
  presets,
  onChange,
  ariaLabel,
  className = '',
}) => {
  const clamp = (next: number) => Math.max(min, Math.min(max, Math.round(next)));

  const handleDecrement = () => {
    haptics.light();
    onChange(clamp(value - step));
  };

  const handleIncrement = () => {
    haptics.light();
    onChange(clamp(value + step));
  };

  return (
    <div className={`space-y-2 ${className}`}>
      <div className="clay-inset rounded-2xl p-1.5 flex items-center justify-between gap-2">
        <button
          type="button"
          onClick={handleDecrement}
          disabled={value <= min}
          aria-label={`Decrease ${ariaLabel}`}
          className="clay-btn-soft w-10 h-10 rounded-xl flex items-center justify-center text-[#1F1B18] dark:text-[#F4EEE6] disabled:opacity-35 shrink-0"
        >
          <Minus size={14} />
        </button>

        <div className="flex-1 flex items-baseline justify-center gap-1.5 px-2">
          <input
            type="number"
            inputMode="numeric"
            min={min}
            max={max}
            value={value}
            aria-label={ariaLabel}
            onChange={(e) => {
              const parsed = Number(e.target.value);
              if (Number.isFinite(parsed)) {
                onChange(clamp(parsed));
              }
            }}
            className="no-spinner w-16 text-center bg-transparent text-sm font-mono font-semibold tabular-nums text-[#1F1B18] dark:text-[#F4EEE6] outline-none"
          />
          {unitLabel && (
            <span className="text-[11px] font-medium text-[#7A7066] dark:text-[#9A8E80]">
              {unitLabel}
            </span>
          )}
        </div>

        <button
          type="button"
          onClick={handleIncrement}
          disabled={value >= max}
          aria-label={`Increase ${ariaLabel}`}
          className="clay-btn-soft w-10 h-10 rounded-xl flex items-center justify-center text-[#1F1B18] dark:text-[#F4EEE6] disabled:opacity-35 shrink-0"
        >
          <Plus size={14} />
        </button>
      </div>

      {presets && presets.length > 0 && (
        <div className="flex flex-wrap gap-1.5">
          {presets.map((preset) => {
            const isSelected = value === preset.value;
            return (
              <button
                key={preset.value}
                type="button"
                onClick={() => {
                  haptics.light();
                  onChange(preset.value);
                }}
                className={`min-h-[30px] px-2.5 py-1 rounded-xl text-[11px] font-mono tabular-nums font-medium transition-all ${
                  isSelected
                    ? 'clay-btn-teal'
                    : 'clay-surface-soft text-[#5C5349] dark:text-[#B9AD9F] hover:text-[#1F1B18] dark:hover:text-[#F4EEE6]'
                }`}
              >
                {preset.label}
              </button>
            );
          })}
        </div>
      )}
    </div>
  );
};
