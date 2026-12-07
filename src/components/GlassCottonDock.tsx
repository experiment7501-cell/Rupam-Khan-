import React, { useEffect, useRef, useState } from 'react';
import { motion, useMotionValue, useSpring, useTransform } from 'motion/react';
import { Home, MessageSquare, Phone, Camera } from 'lucide-react';
import { haptics } from '../lib/haptics';

export type DockTabId = 'hub' | 'chat' | 'voice' | 'camera';

interface GlassCottonDockProps {
  activeTab: DockTabId;
  onSelectTab: (tab: DockTabId) => void;
  isHiddenForIntro?: boolean;
  isTuckedForKeyboard?: boolean;
}

const DOCK_ITEMS: Array<{
  id: DockTabId;
  label: string;
  icon: typeof Home;
  iconStyle: 'primary' | 'teal' | 'espresso';
  activeLabelColor: string;
}> = [
  {
    id: 'hub',
    label: 'Home',
    icon: Home,
    iconStyle: 'primary',
    activeLabelColor: 'text-[#C94B30] dark:text-[#F07A5B]',
  },
  {
    id: 'chat',
    label: 'Chat',
    icon: MessageSquare,
    iconStyle: 'primary',
    activeLabelColor: 'text-[#C94B30] dark:text-[#F07A5B]',
  },
  {
    id: 'voice',
    label: 'Call',
    icon: Phone,
    iconStyle: 'teal',
    activeLabelColor: 'text-[#1F5A5C] dark:text-[#63BEB9]',
  },
  {
    id: 'camera',
    label: 'Camera',
    icon: Camera,
    iconStyle: 'espresso',
    activeLabelColor: 'text-[#231E1A] dark:text-[#F4EEE6]',
  },
];

export const GlassCottonDock: React.FC<GlassCottonDockProps> = React.memo(
  ({ activeTab, onSelectTab, isHiddenForIntro = false, isTuckedForKeyboard = false }) => {
    const trackRef = useRef<HTMLDivElement | null>(null);
    const trackRectRef = useRef<{ left: number; width: number } | null>(null);
    const pointerActiveRef = useRef(false);
    const pointerIdRef = useRef<number | null>(null);
    const startXRef = useRef(0);
    const didScrubRef = useRef(false);
    const suppressNextClickRef = useRef(false);
    const dragIndexRef = useRef<number | null>(null);

    const activeIndex = Math.max(
      0,
      DOCK_ITEMS.findIndex((item) => item.id === activeTab)
    );

    const [dragIndex, setDragIndex] = useState<number | null>(null);

    // Zero-React-rerender GPU MotionValues for silky 60/120fps sliding lens
    const rawSlotOffset = useMotionValue(activeIndex);
    const smoothSlotOffset = useSpring(rawSlotOffset, {
      stiffness: 460,
      damping: 36,
      mass: 0.65,
    });
    const lensX = useTransform(smoothSlotOffset, (v) => `${v * 100}%`);
    const lensScaleX = useMotionValue(1);
    const lensScaleY = useMotionValue(1);

    useEffect(() => {
      if (!didScrubRef.current) {
        rawSlotOffset.set(activeIndex);
      }
    }, [activeIndex, rawSlotOffset]);

    const getProgressFromClientX = (clientX: number): { index: number; progress: number } => {
      let rect = trackRectRef.current;
      if (!rect && trackRef.current) {
        const domRect = trackRef.current.getBoundingClientRect();
        rect = { left: domRect.left, width: domRect.width };
        trackRectRef.current = rect;
      }
      if (!rect) return { index: activeIndex, progress: activeIndex };
      const usableWidth = Math.max(1, rect.width - 12);
      const relativeX = Math.max(0, Math.min(usableWidth, clientX - rect.left - 6));
      const slotWidth = usableWidth / DOCK_ITEMS.length;
      const rawProgress = relativeX / slotWidth - 0.5;
      const clampedProgress = Math.max(0, Math.min(DOCK_ITEMS.length - 1, rawProgress));
      const clampedIndex = Math.max(
        0,
        Math.min(DOCK_ITEMS.length - 1, Math.floor(relativeX / slotWidth))
      );
      return { index: clampedIndex, progress: clampedProgress };
    };

    const handlePointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
      if (!e.isPrimary || (e.button !== 0 && e.pointerType === 'mouse')) return;
      pointerActiveRef.current = true;
      pointerIdRef.current = e.pointerId;
      startXRef.current = e.clientX;
      didScrubRef.current = false;
      if (trackRef.current) {
        const domRect = trackRef.current.getBoundingClientRect();
        trackRectRef.current = { left: domRect.left, width: domRect.width };
      }
    };

    const handlePointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
      if (!pointerActiveRef.current || e.pointerId !== pointerIdRef.current) return;
      const dx = Math.abs(e.clientX - startXRef.current);
      if (!didScrubRef.current) {
        if (dx < 10) return;
        didScrubRef.current = true;
        lensScaleX.set(1.06);
        lensScaleY.set(0.96);
        try {
          e.currentTarget.setPointerCapture?.(e.pointerId);
        } catch {
          // Ignore if capture is unsupported
        }
      }

      const { index, progress } = getProgressFromClientX(e.clientX);
      // Direct MotionValue update -> 0 React re-renders during drag!
      rawSlotOffset.set(progress);
      if (dragIndexRef.current !== index) {
        dragIndexRef.current = index;
        haptics.light();
        setDragIndex(index);
      }
    };

    const finishScrub = (
      pointerId: number,
      commit: boolean,
      clientX?: number,
      currentTarget?: HTMLDivElement
    ) => {
      if (!pointerActiveRef.current || pointerId !== pointerIdRef.current) return;
      pointerActiveRef.current = false;
      trackRectRef.current = null;

      const capturedId = pointerIdRef.current;
      pointerIdRef.current = null;
      if (capturedId !== null && currentTarget) {
        try {
          if (currentTarget.hasPointerCapture?.(capturedId)) {
            currentTarget.releasePointerCapture(capturedId);
          }
        } catch {
          // ignore
        }
      }

      const wasScrubbing = didScrubRef.current;
      didScrubRef.current = false;
      lensScaleX.set(1);
      lensScaleY.set(1);

      if (wasScrubbing) {
        suppressNextClickRef.current = true;
        window.setTimeout(() => {
          suppressNextClickRef.current = false;
        }, 120);
      }

      const finalIdx =
        commit && wasScrubbing
          ? dragIndexRef.current ??
            (clientX !== undefined ? getProgressFromClientX(clientX).index : activeIndex)
          : null;

      dragIndexRef.current = null;
      setDragIndex(null);

      if (finalIdx !== null) {
        rawSlotOffset.set(finalIdx);
        const target = DOCK_ITEMS[finalIdx];
        if (target) {
          if (target.id === 'voice' || target.id === 'camera') {
            haptics.medium();
          } else {
            haptics.light();
          }
          onSelectTab(target.id);
        }
      } else {
        rawSlotOffset.set(activeIndex);
      }
    };

    const lastTabTapAtRef = useRef(0);
    const visualIndex = dragIndex ?? activeIndex;

    return (
      <nav
        aria-label="Primary navigation"
        aria-hidden={isTuckedForKeyboard || isHiddenForIntro || undefined}
        className={`md:hidden fixed bottom-0 left-0 right-0 z-40 px-3 pt-1 pb-[calc(4px+env(safe-area-inset-bottom,0px))] bg-[#F6F2EA] dark:bg-[#191512] transform-gpu transition-[transform,opacity] duration-200 ease-out will-change-transform ${
          isTuckedForKeyboard
            ? 'translate-y-full opacity-0 pointer-events-none'
            : isHiddenForIntro
              ? 'translate-y-3 opacity-0 pointer-events-none'
              : 'translate-y-0 opacity-100'
        }`}
      >
        <div
          ref={trackRef}
          onPointerDown={handlePointerDown}
          onPointerMove={handlePointerMove}
          onPointerUp={(e) => finishScrub(e.pointerId, true, e.clientX, e.currentTarget)}
          onPointerCancel={(e) => finishScrub(e.pointerId, false, undefined, e.currentTarget)}
          className="relative max-w-md mx-auto h-[72px] rounded-[24px] cotton-glass-dock p-1.5 grid grid-cols-4 items-center touch-pan-y select-none overflow-hidden"
        >
          {/* Pure GPU MotionValue Sliding Lens (0 React re-renders while scrubbing) */}
          <motion.div
            aria-hidden="true"
            className="pointer-events-none absolute top-1.5 bottom-1.5 left-1.5 rounded-[20px] cotton-glass-lens transform-gpu"
            style={{
              width: 'calc((100% - 12px) / 4)',
              x: lensX,
              scaleX: lensScaleX,
              scaleY: lensScaleY,
            }}
          />

          {DOCK_ITEMS.map((item, idx) => {
            const Icon = item.icon;
            const isHighlighted = visualIndex === idx;

            // Call keeps its signature teal finish and Camera/Vision keeps its espresso finish;
            // Home & Chat elevate to terracotta only when selected.
            const iconClass =
              item.iconStyle === 'teal'
                ? 'cotton-icon-3d-teal'
                : item.iconStyle === 'espresso'
                  ? 'cotton-icon-3d-espresso'
                  : isHighlighted
                    ? 'cotton-icon-3d-active'
                    : 'cotton-icon-3d';

            const labelClass =
              item.iconStyle === 'teal' || isHighlighted
                ? item.activeLabelColor
                : 'text-[#6B6259] dark:text-[#A89C8E]';

            return (
              <button
                key={item.id}
                type="button"
                onClick={() => {
                  if (suppressNextClickRef.current) {
                    suppressNextClickRef.current = false;
                    return;
                  }
                  const now = Date.now();
                  if (now - lastTabTapAtRef.current < 130) return;
                  lastTabTapAtRef.current = now;

                  if (item.id === 'voice' || item.id === 'camera') {
                    haptics.medium();
                  } else {
                    haptics.light();
                  }
                  onSelectTab(item.id);
                }}
                aria-current={activeTab === item.id ? 'page' : undefined}
                className="relative z-10 h-full min-h-[44px] flex flex-col items-center justify-center gap-1 focus:outline-none active:scale-95 transition-transform duration-100"
              >
                <span
                  className={`w-9 h-9 rounded-[13px] flex items-center justify-center transition-transform duration-150 ease-out ${iconClass} ${
                    isHighlighted ? 'scale-[1.03]' : 'scale-100'
                  }`}
                >
                  <Icon size={17} strokeWidth={2.15} className="cotton-icon-glyph" />
                </span>
                <span
                  className={`text-[11px] leading-none font-semibold tracking-tight transition-colors duration-150 whitespace-nowrap ${labelClass}`}
                >
                  {item.label}
                </span>
              </button>
            );
          })}
        </div>
      </nav>
    );
  }
);

GlassCottonDock.displayName = 'GlassCottonDock';
