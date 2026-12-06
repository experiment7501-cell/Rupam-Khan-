import React from 'react';
import { haptics } from '../lib/haptics';

interface ClayEmptyStateProps {
  icon: React.ReactNode;
  title: string;
  description?: string;
  actionLabel?: string;
  onAction?: () => void;
  actionIcon?: React.ReactNode;
  secondaryLabel?: string;
  onSecondaryAction?: () => void;
  compact?: boolean;
  accent?: 'teal' | 'coral' | 'neutral';
  className?: string;
}

export const ClayEmptyState: React.FC<ClayEmptyStateProps> = ({
  icon,
  title,
  description,
  actionLabel,
  onAction,
  actionIcon,
  secondaryLabel,
  onSecondaryAction,
  compact = false,
  accent = 'teal',
  className = '',
}) => {
  const medallionAccentClass =
    accent === 'coral'
      ? 'text-[#C94B30] dark:text-[#F5A087]'
      : accent === 'teal'
        ? 'text-[#2C6769] dark:text-[#63BEB9]'
        : 'text-[#6B6259] dark:text-[#A89C8E]';

  if (compact) {
    return (
      <div
        className={`clay-empty-well rounded-2xl px-3.5 py-3 flex items-center gap-3 ${className}`}
      >
        <div
          className={`clay-surface-soft w-9 h-9 rounded-xl flex items-center justify-center shrink-0 ${medallionAccentClass}`}
        >
          {icon}
        </div>
        <div className="min-w-0 flex-1">
          <p className="text-xs font-medium text-[#3A342E] dark:text-[#E2D8CC] leading-snug">
            {title}
          </p>
          {description && (
            <p className="text-[11px] text-[#7A7066] dark:text-[#9A8E80] leading-snug mt-0.5">
              {description}
            </p>
          )}
        </div>
        {actionLabel && onAction && (
          <button
            type="button"
            onClick={() => {
              haptics.light();
              onAction();
            }}
            className="clay-btn-soft min-h-[34px] px-2.5 py-1 rounded-xl text-[11px] font-semibold text-[#1F1B18] dark:text-[#F4EEE6] flex items-center gap-1 shrink-0"
          >
            {actionIcon}
            <span>{actionLabel}</span>
          </button>
        )}
      </div>
    );
  }

  return (
    <div
      className={`clay-empty-well rounded-[24px] px-5 py-7 flex flex-col items-center text-center ${className}`}
    >
      <div
        className={`clay-card w-12 h-12 rounded-2xl flex items-center justify-center mb-3.5 ${medallionAccentClass}`}
      >
        {icon}
      </div>
      <h4 className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] tracking-tight">
        {title}
      </h4>
      {description && (
        <p className="mt-1.5 max-w-[260px] text-xs leading-relaxed text-[#7A7066] dark:text-[#9A8E80]">
          {description}
        </p>
      )}
      {(actionLabel || secondaryLabel) && (
        <div className="mt-4 flex flex-wrap items-center justify-center gap-2">
          {actionLabel && onAction && (
            <button
              type="button"
              onClick={() => {
                haptics.light();
                onAction();
              }}
              className="clay-btn-primary min-h-[40px] px-4 py-2 rounded-xl text-xs font-semibold flex items-center gap-1.5"
            >
              {actionIcon}
              <span>{actionLabel}</span>
            </button>
          )}
          {secondaryLabel && onSecondaryAction && (
            <button
              type="button"
              onClick={() => {
                haptics.light();
                onSecondaryAction();
              }}
              className="clay-btn-soft min-h-[40px] px-3.5 py-2 rounded-xl text-xs font-medium text-[#5C5349] dark:text-[#C4B8AA]"
            >
              {secondaryLabel}
            </button>
          )}
        </div>
      )}
    </div>
  );
};
