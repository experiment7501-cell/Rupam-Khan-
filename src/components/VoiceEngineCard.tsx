import React, { useEffect, useState } from 'react';
import { AnimatePresence, motion } from 'motion/react';
import {
  Check,
  Cloud,
  Cpu,
  Download,
  RefreshCw,
  Trash2,
  Volume2,
} from 'lucide-react';
import type { VoiceEngineType } from '../types';
import { haptics } from '../lib/haptics';
import { EASE_OUT_EXPO, SPRING_SNAPPY } from '../lib/motion';
import {
  checkPiperModelCached,
  downloadPiperVoiceModel,
  getPiperEngineSnapshot,
  removeCachedPiperVoiceModel,
  subscribePiperEngine,
  type PiperEngineSnapshot,
} from '../lib/piperTts';

interface VoiceEngineCardProps {
  selectedEngine: VoiceEngineType;
  onChangeEngine: (engine: VoiceEngineType) => void;
  onPreviewVoice?: (engine: VoiceEngineType) => void;
  isPreviewing?: boolean;
  previewError?: string | null;
}

const ENGINE_OPTIONS: Array<{
  id: VoiceEngineType;
  title: string;
  subtitle: string;
  icon: typeof Cpu;
}> = [
  {
    id: 'gemini',
    title: 'JARVIS Original (Gemini AI)',
    subtitle: 'Authentic Gemini studio voice · Default',
    icon: Cloud,
  },
  {
    id: 'piper',
    title: 'Offline Neural',
    subtitle: 'Runs on device · No API usage',
    icon: Cpu,
  },
  {
    id: 'browser',
    title: 'System Voice',
    subtitle: 'Built-in speech · Instant',
    icon: Volume2,
  },
];

function formatMegabytes(bytes: number): string {
  const mb = Math.max(0, bytes) / (1024 * 1024);
  return `${mb.toFixed(1)} MB`;
}

export const VoiceEngineCard: React.FC<VoiceEngineCardProps> = ({
  selectedEngine,
  onChangeEngine,
  onPreviewVoice,
  isPreviewing = false,
  previewError = null,
}) => {
  const [piperState, setPiperState] = useState<PiperEngineSnapshot>(() =>
    getPiperEngineSnapshot()
  );

  useEffect(() => {
    const unsub = subscribePiperEngine(setPiperState);
    void checkPiperModelCached().then((isCached) => {
      if (!isCached && selectedEngine === 'piper') {
        void downloadPiperVoiceModel();
      }
    });
    return unsub;
  }, [selectedEngine]);

  const isDownloading = piperState.status === 'downloading';
  const isCached = piperState.status === 'cached';
  const isBusyTesting =
    isPreviewing ||
    (selectedEngine === 'piper' && (isDownloading || piperState.isSynthesizing));
  const showOfflineModelPanel = selectedEngine === 'piper' || isDownloading;

  return (
    <div className="rounded-3xl clay-card p-4 space-y-3">
      <div className="flex items-center justify-between gap-3">
        <div className="min-w-0">
          <h3 className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">Voice Engine</h3>
          <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 truncate">
            Choose how JARVIS speaks
          </p>
        </div>

        {onPreviewVoice && (
          <motion.button
            type="button"
            disabled={isBusyTesting}
            whileTap={{ scale: 0.94 }}
            transition={SPRING_SNAPPY}
            onClick={() => {
              haptics.light();
              onPreviewVoice(selectedEngine);
            }}
            className="min-h-[38px] px-3 rounded-xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] flex items-center gap-1.5 whitespace-nowrap shrink-0 disabled:opacity-65"
          >
            {isBusyTesting ? (
              <>
                <RefreshCw size={13} className="text-[#2C6769] dark:text-[#63BEB9] animate-spin" />
                <span>{isDownloading ? `${piperState.progressPercent}%` : 'Playing...'}</span>
              </>
            ) : (
              <>
                <Volume2 size={13} className="text-[#2C6769] dark:text-[#63BEB9]" />
                <span>Preview</span>
              </>
            )}
          </motion.button>
        )}
      </div>

      {previewError && (
        <p className="text-[11px] font-medium text-[#C94B30] dark:text-[#F07A5B] px-1 leading-relaxed">
          {previewError}
        </p>
      )}

      {/* Three Voice Engine Options */}
      <div className="space-y-2" role="radiogroup" aria-label="Voice Engine">
        {ENGINE_OPTIONS.map((opt) => {
          const Icon = opt.icon;
          const isSelected = selectedEngine === opt.id;
          return (
            <motion.button
              key={opt.id}
              type="button"
              role="radio"
              aria-checked={isSelected}
              whileTap={{ scale: 0.985 }}
              transition={SPRING_SNAPPY}
              onClick={() => {
                haptics.light();
                onChangeEngine(opt.id);
                if (opt.id === 'piper' && !isCached && !isDownloading) {
                  void downloadPiperVoiceModel();
                }
              }}
              className={`w-full min-h-[56px] px-3.5 py-2.5 rounded-2xl flex items-center justify-between gap-3 text-left transition-colors ${
                isSelected ? 'clay-inset border border-[#2C6769]/25 dark:border-[#63BEB9]/35' : 'clay-btn-soft'
              }`}
            >
              <div className="flex items-center gap-3 min-w-0">
                <div
                  className={`w-9 h-9 rounded-xl flex items-center justify-center shrink-0 ${
                    isSelected
                      ? 'clay-btn-teal text-white'
                      : 'clay-inset text-[#5A5148] dark:text-[#C9BEB0]'
                  }`}
                >
                  <Icon size={16} />
                </div>
                <div className="min-w-0">
                  <p className="text-xs sm:text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                    {opt.title}
                  </p>
                  <p className="text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate mt-0.5">
                    {opt.subtitle}
                  </p>
                </div>
              </div>

              <div
                className={`w-5 h-5 rounded-full flex items-center justify-center shrink-0 transition-colors ${
                  isSelected
                    ? 'bg-[#2C6769] dark:bg-[#4BA3A0] text-white'
                    : 'border border-[#1F1B18]/20 dark:border-[#F4EEE6]/25 bg-transparent'
                }`}
              >
                {isSelected && <Check size={12} strokeWidth={2.6} />}
              </div>
            </motion.button>
          );
        })}
      </div>

      {/* Offline Model Storage Status (only shown when Offline Neural is active or downloading) */}
      {showOfflineModelPanel && (
        <div className="rounded-2xl clay-inset p-3 space-y-2.5">
          <div className="flex items-center justify-between gap-2 text-xs">
            <span className="font-medium text-[#1F1B18] dark:text-[#F4EEE6] truncate">
              Offline Voice Pack
            </span>
            <span className="text-[11px] text-[#6B6259] dark:text-[#A89C8E] font-mono tabular-nums whitespace-nowrap shrink-0">
              {isCached
                ? formatMegabytes(piperState.totalBytes)
                : isDownloading
                  ? `${piperState.progressPercent}%`
                  : '~60 MB'}
            </span>
          </div>

          <AnimatePresence initial={false}>
            {isDownloading && (
              <motion.div
                key="piper-progress"
                initial={{ opacity: 0, height: 0 }}
                animate={{ opacity: 1, height: 'auto' }}
                exit={{ opacity: 0, height: 0 }}
                transition={{ duration: 0.16, ease: EASE_OUT_EXPO }}
                className="overflow-hidden"
              >
                <div className="w-full h-2 rounded-full bg-[#1F1B18]/10 dark:bg-[#F4EEE6]/12 overflow-hidden">
                  <motion.div
                    initial={{ scaleX: 0.03 }}
                    animate={{ scaleX: Math.max(0.03, piperState.progressPercent / 100) }}
                    transition={{ duration: 0.16, ease: 'easeOut' }}
                    className="w-full h-full rounded-full clay-btn-teal origin-left will-change-transform"
                  />
                </div>
                <p className="text-[11px] text-[#6B6259] dark:text-[#A89C8E] mt-1.5">
                  Downloading voice model ({formatMegabytes(piperState.loadedBytes)} /{' '}
                  {formatMegabytes(piperState.totalBytes)}).
                </p>
              </motion.div>
            )}
          </AnimatePresence>

          {piperState.errorMessage && !isDownloading && (
            <p className="text-[11px] text-[#C94B30] dark:text-[#F07A5B] leading-relaxed">
              {piperState.errorMessage}
            </p>
          )}

          {!isCached ? (
            <motion.button
              type="button"
              disabled={isDownloading}
              whileTap={{ scale: 0.97 }}
              transition={SPRING_SNAPPY}
              onClick={() => {
                haptics.medium();
                void downloadPiperVoiceModel();
              }}
              className="w-full min-h-[40px] px-3.5 rounded-xl clay-btn-teal text-white text-xs font-semibold flex items-center justify-center gap-2 disabled:opacity-60"
            >
              {isDownloading ? (
                <>
                  <RefreshCw size={13} className="animate-spin" />
                  <span>Downloading ({piperState.progressPercent}%)...</span>
                </>
              ) : (
                <>
                  <Download size={13} />
                  <span>Download Offline Voice</span>
                </>
              )}
            </motion.button>
          ) : (
            <div className="flex items-center justify-between gap-2">
              <span className="text-[11px] text-[#2C6769] dark:text-[#63BEB9] font-medium">
                Ready for offline use
              </span>
              <motion.button
                type="button"
                whileTap={{ scale: 0.95 }}
                transition={SPRING_SNAPPY}
                onClick={() => {
                  haptics.light();
                  void removeCachedPiperVoiceModel();
                }}
                aria-label="Clear offline voice cache"
                className="min-h-[34px] px-2.5 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#6B6259] hover:text-[#C94B30] dark:text-[#A89C8E] dark:hover:text-[#F07A5B] flex items-center gap-1.5 whitespace-nowrap shrink-0"
              >
                <Trash2 size={12} />
                <span>Clear</span>
              </motion.button>
            </div>
          )}
        </div>
      )}
    </div>
  );
};
