import React, { useEffect, useMemo, useRef } from 'react';
import {
  AnimatePresence,
  motion,
  useMotionValue,
  useReducedMotion,
} from 'motion/react';
import { X } from 'lucide-react';
import { haptics } from '../lib/haptics';

export interface OriginRect {
  x: number;
  y: number;
  width: number;
  height: number;
}

interface MobileBottomSheetProps {
  isOpen: boolean;
  onClose: () => void;
  title: string;
  subtitle?: string;
  headerAction?: React.ReactNode;
  footer?: React.ReactNode;
  children: React.ReactNode;
  maxHeightClass?: string;
  variant?: 'sheet' | 'water';
  originRect?: OriginRect | null;
}

/**
 * Lightweight pass-through wrappers kept for API compatibility.
 * Previously each child ran an independent Framer Motion spring variant on mount,
 * which caused 15+ simultaneous JS animation frames during Settings sheet open.
 * Rendering a single GPU-composited sheet layer eliminates that open/close jitter.
 */
export const WaterStaggerGroup: React.FC<{
  children: React.ReactNode;
  className?: string;
}> = ({ children, className }) => <div className={className}>{children}</div>;

export const WaterStaggerItem: React.FC<{
  children: React.ReactNode;
  className?: string;
}> = ({ children, className }) => <div className={className}>{children}</div>;

const SHEET_EASE = [0.22, 1, 0.36, 1] as const;

export const MobileBottomSheet: React.FC<MobileBottomSheetProps> = React.memo(
  ({
    isOpen,
    onClose,
    title,
    subtitle,
    headerAction,
    footer,
    children,
    maxHeightClass = 'max-h-[86dvh]',
    variant = 'sheet',
    originRect = null,
  }) => {
    const prefersReduced = useReducedMotion();
    const dragY = useMotionValue(0);
    const activePointerIdRef = useRef<number | null>(null);
    const dragStartYRef = useRef(0);
    const closeLockRef = useRef(false);

    useEffect(() => {
      if (isOpen) {
        closeLockRef.current = false;
        activePointerIdRef.current = null;
        dragY.set(0);
      }
    }, [isOpen, dragY]);

    const onCloseRef = useRef(onClose);
    onCloseRef.current = onClose;

    const triggerSafeClose = () => {
      if (closeLockRef.current) return;
      closeLockRef.current = true;
      haptics.light();
      onCloseRef.current();
    };

    useEffect(() => {
      if (!isOpen) return;
      const onKeyDown = (e: KeyboardEvent) => {
        if (e.key === 'Escape') {
          e.preventDefault();
          if (closeLockRef.current) return;
          closeLockRef.current = true;
          haptics.light();
          onCloseRef.current();
        }
      };
      window.addEventListener('keydown', onKeyDown);
      return () => window.removeEventListener('keydown', onKeyDown);
    }, [isOpen]);

    const handleHeaderPointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
      // Strictly track only the primary finger on the drag handle/header bar
      if (!e.isPrimary || (e.pointerType === 'mouse' && e.button !== 0)) return;
      activePointerIdRef.current = e.pointerId;
      dragStartYRef.current = e.clientY;
      try {
        e.currentTarget.setPointerCapture?.(e.pointerId);
      } catch {
        // Ignore if pointer capture is unavailable
      }
    };

    const handleHeaderPointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
      if (activePointerIdRef.current === null || e.pointerId !== activePointerIdRef.current) {
        return;
      }
      const dy = e.clientY - dragStartYRef.current;
      // Allow downward pull with gentle upward resistance
      dragY.set(dy >= 0 ? dy * 0.85 : dy * 0.08);
    };

    const finishHeaderDrag = (
      e: React.PointerEvent<HTMLDivElement>,
      cancelled: boolean
    ) => {
      if (activePointerIdRef.current === null || e.pointerId !== activePointerIdRef.current) {
        return;
      }
      const capturedId = activePointerIdRef.current;
      activePointerIdRef.current = null;
      try {
        if (e.currentTarget.hasPointerCapture?.(capturedId)) {
          e.currentTarget.releasePointerCapture(capturedId);
        }
      } catch {
        // Ignore
      }

      const pullDistance = e.clientY - dragStartYRef.current;
      if (!cancelled && pullDistance > 88) {
        triggerSafeClose();
      } else {
        dragY.set(0);
      }
    };

    const dropletVector = useMemo(() => {
      if (typeof window === 'undefined') return { dx: 48, dy: -64 };
      const vw = window.innerWidth;
      const vh = window.innerHeight;
      const isDesktop = vw >= 640;
      const sheetCenterX = vw / 2;
      const sheetCenterY = isDesktop ? vh / 2 : vh * 0.56;
      const btnCenterX = originRect ? originRect.x + originRect.width / 2 : vw - 36;
      const btnCenterY = originRect ? originRect.y + originRect.height / 2 : 28;
      return {
        dx: Math.round((btnCenterX - sheetCenterX) * 0.22),
        dy: Math.round((btnCenterY - sheetCenterY) * 0.22),
      };
    }, [originRect]);

    const isWater = variant === 'water';

    return (
      <AnimatePresence>
        {isOpen && (
          <div
            className={`fixed inset-0 z-[90] flex justify-center ${
              isWater
                ? 'items-end sm:items-center p-2.5 sm:p-4'
                : 'items-end sm:items-center sm:p-4'
            }`}
          >
            {/* Single Composited Backdrop Fade */}
            <motion.div
              initial={{ opacity: 0 }}
              animate={{ opacity: 1, transition: { duration: 0.16, ease: SHEET_EASE } }}
              exit={{ opacity: 0, transition: { duration: 0.14, ease: SHEET_EASE } }}
              onClick={triggerSafeClose}
              className={`absolute inset-0 transform-gpu ${
                isWater ? 'water-backdrop' : 'bg-[#1F1B18]/40 dark:bg-black/65'
              }`}
            />

            {/* Outer GPU Enter/Exit Motion Layer (Decoupled from dragY so pull-down never fights spring exit) */}
            <motion.div
              initial={
                prefersReduced
                  ? { opacity: 0 }
                  : isWater
                    ? { x: dropletVector.dx, y: dropletVector.dy, scale: 0.94, opacity: 0 }
                    : { y: '100%', opacity: 0.98 }
              }
              animate={
                prefersReduced
                  ? { opacity: 1, transition: { duration: 0.12 } }
                  : isWater
                    ? {
                        x: 0,
                        y: 0,
                        scale: 1,
                        opacity: 1,
                        transition: {
                          duration: 0.24,
                          ease: SHEET_EASE,
                          opacity: { duration: 0.14, ease: 'easeOut' },
                        },
                      }
                    : {
                        y: 0,
                        opacity: 1,
                        transition: { duration: 0.24, ease: SHEET_EASE },
                      }
              }
              exit={
                prefersReduced
                  ? { opacity: 0, transition: { duration: 0.1 } }
                  : isWater
                    ? {
                        x: dropletVector.dx,
                        y: dropletVector.dy,
                        scale: 0.94,
                        opacity: 0,
                        transition: {
                          duration: 0.16,
                          ease: SHEET_EASE,
                          opacity: { duration: 0.12, ease: 'easeIn' },
                        },
                      }
                    : {
                        y: '100%',
                        opacity: 0.94,
                        transition: { duration: 0.18, ease: SHEET_EASE },
                      }
              }
              className="relative w-full sm:max-w-xl lg:max-w-2xl flex flex-col transform-gpu"
            >
              {/* Inner Pull-to-Dismiss Sheet Surface */}
              <motion.div
                style={{ y: dragY }}
                className={`relative w-full flex flex-col overflow-hidden transform-gpu ${maxHeightClass} ${
                  isWater
                    ? 'water-glass-sheet rounded-[28px]'
                    : 'bg-[#F6F2EA] dark:bg-[#191512] clay-card rounded-t-3xl sm:rounded-3xl'
                }`}
              >
              {/* Drag Handle + Header (Isolated single-pointer pull-down gesture) */}
              <div
                onPointerDown={handleHeaderPointerDown}
                onPointerMove={handleHeaderPointerMove}
                onPointerUp={(e) => finishHeaderDrag(e, false)}
                onPointerCancel={(e) => finishHeaderDrag(e, true)}
                className="touch-none select-none shrink-0 relative z-10"
              >
                <div className="w-full flex justify-center pt-3 pb-1 cursor-grab active:cursor-grabbing">
                  <div className="w-10 h-1.5 rounded-full bg-[#1F1B18]/16 dark:bg-[#F4EEE6]/22" />
                </div>

                <div className="px-5 pt-2 pb-4 border-b border-[#1F1B18]/[0.08] dark:border-[#F4EEE6]/[0.09] flex items-center justify-between gap-3">
                  <div className="min-w-0">
                    <h2 className="text-base font-display font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                      {title}
                    </h2>
                    {subtitle && (
                      <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] truncate mt-0.5">{subtitle}</p>
                    )}
                  </div>
                  <div
                    className="flex items-center gap-1 shrink-0"
                    onPointerDown={(e) => e.stopPropagation()}
                  >
                    {headerAction}
                    <button
                      type="button"
                      onClick={triggerSafeClose}
                      aria-label={`Close ${title}`}
                      className="min-h-[44px] min-w-[44px] rounded-2xl clay-btn-soft flex items-center justify-center text-[#5A5148] dark:text-[#C9BEB0]"
                    >
                      <X size={19} />
                    </button>
                  </div>
                </div>
              </div>

              {/* Scrollable Content — pure native vertical momentum scroll with zero pan-x or containment lock */}
              <div
                data-scroll-container="true"
                className="flex-1 min-h-0 overflow-y-auto overscroll-y-contain touch-pan-y px-5 py-4 custom-scrollbar relative z-10"
                style={{ WebkitOverflowScrolling: 'touch', touchAction: 'pan-y' }}
              >
                <div className={isWater ? 'space-y-4' : ''}>{children}</div>
              </div>

              {/* Pinned Safe-Area Footer */}
              {footer ? (
                <div
                  className="px-5 pt-3 border-t border-[#1F1B18]/[0.08] dark:border-[#F4EEE6]/[0.09] bg-[#F6F2EA] dark:bg-[#191512] shrink-0 relative z-10"
                  style={{ paddingBottom: 'max(env(safe-area-inset-bottom), 1rem)' }}
                >
                  {footer}
                </div>
              ) : (
                <div
                  className="shrink-0"
                  style={{ height: 'env(safe-area-inset-bottom, 0px)' }}
                />
              )}
              </motion.div>
            </motion.div>
          </div>
        )}
      </AnimatePresence>
    );
  }
);

MobileBottomSheet.displayName = 'MobileBottomSheet';
