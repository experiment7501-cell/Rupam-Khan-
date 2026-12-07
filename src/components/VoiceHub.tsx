import React, { useCallback, useEffect, useState } from 'react';
import { AnimatePresence, motion, useReducedMotion } from 'motion/react';
import { Mic, MicOff, Phone, Camera, MessageSquare, ChevronRight, Volume2, Radio, Download, ShieldCheck } from 'lucide-react';
import type { ChatMediaAttachment } from '../types';
import { isNativeApp } from '../lib/apiConfig';
import { getNativePermissionsStatus, type NativePermissionsStatus } from '../lib/automationBridge';
import { haptics } from '../lib/haptics';
import { EASE_OUT_EXPO, SPRING_GENTLE, SPRING_SMOOTH, SPRING_SNAPPY } from '../lib/motion';
import {
  PIPER_VOICE_ID,
  getPiperEngineSnapshot,
  subscribePiperEngine,
  type PiperEngineSnapshot,
} from '../lib/piperTts';
import { JarvisMark } from './JarvisMark';
import { CommandInputBar } from './CommandInputBar';
import {
  IconVoiceWave,
  IconVisionFrame,
  IconPromptArrow,
  IconReminderBell,
} from './DesktopIcons';
import type { LiveVoiceBackgroundSnapshot } from './LiveVoiceMode';

export interface SuggestionItem {
  label: string;
  prompt: string;
}

export type LaunchIntroPhase = 'boot' | 'lock' | 'ready' | 'done';

interface VoiceHubProps {
  userName?: string | null;
  introPhase?: LaunchIntroPhase;
  isListening: boolean;
  isProcessing: boolean;
  isSpeakingTts?: boolean;
  liveTranscript: string;
  latestAiMessage?: string;
  hasConversation: boolean;
  isOnline: boolean;
  suggestions: SuggestionItem[];
  wakeWordEnabled?: boolean;
  backgroundVoice?: LiveVoiceBackgroundSnapshot | null;
  onToggleWakeWord?: () => void;
  onToggleBackgroundMute?: () => void;
  onInterruptBackgroundVoice?: () => void;
  onUnlockBackgroundAudio?: () => void;
  onToggleListening: () => void;
  onStopSpeaking?: () => void;
  onOpenLiveVoice: () => void;
  onOpenLiveVision: () => void;
  onOpenReminders?: () => void;
  upcomingRemindersCount?: number;
  missedRemindersCount?: number;
  nextReminderLabel?: string | null;
  onOpenChat: () => void;
  onOpenSettings?: () => void;
  onSelectSuggestion: (prompt: string) => void;
  /** Desktop Command Center mode (>= 768px) */
  isDesktopCommandCenter?: boolean;
  commandInputRef?: React.RefObject<HTMLTextAreaElement | null>;
  attachments?: ChatMediaAttachment[];
  isPreparingMedia?: boolean;
  onSendCommand?: (text: string) => void;
  onStopGeneration?: () => void;
  onSelectMediaFiles?: (files: FileList | File[]) => void;
  onRemoveAttachment?: (id: string) => void;
}

interface MobileHomeActionsProps {
  suggestions: SuggestionItem[];
  onOpenLiveVoice: () => void;
  onOpenLiveVision: () => void;
  onOpenReminders?: () => void;
  upcomingRemindersCount: number;
  missedRemindersCount: number;
  nextReminderLabel: string | null;
  onSelectSuggestion: (prompt: string) => void;
  onOpenChat: () => void;
}

const MobileHomeActions: React.FC<MobileHomeActionsProps> = React.memo(
  ({
    suggestions,
    onOpenLiveVoice,
    onOpenLiveVision,
    onOpenReminders,
    upcomingRemindersCount,
    missedRemindersCount,
    nextReminderLabel,
    onSelectSuggestion,
    onOpenChat,
  }) => (
    <>
      <div className="grid grid-cols-2 gap-3">
        <motion.button
          type="button"
          whileTap={{ scale: 0.965 }}
          transition={SPRING_SNAPPY}
          onClick={() => {
            haptics.medium();
            onOpenLiveVoice();
          }}
          className="min-h-[62px] px-4 py-3 rounded-2xl clay-btn-teal flex items-center gap-3 text-left"
        >
          <div className="w-9 h-9 rounded-xl bg-white/15 flex items-center justify-center shrink-0">
            <Phone size={17} strokeWidth={2} />
          </div>
          <div className="min-w-0">
            <p className="text-sm font-semibold truncate text-white">Voice Call</p>
            <p className="text-[11px] text-white/80 truncate">Live audio</p>
          </div>
        </motion.button>

        <motion.button
          type="button"
          whileTap={{ scale: 0.965 }}
          transition={SPRING_SNAPPY}
          onClick={() => {
            haptics.medium();
            onOpenLiveVision();
          }}
          className="min-h-[62px] px-4 py-3 rounded-2xl clay-btn-soft flex items-center gap-3 text-left"
        >
          <div className="w-9 h-9 rounded-xl clay-inset flex items-center justify-center shrink-0 text-[#C94B30] dark:text-[#F07A5B]">
            <Camera size={17} strokeWidth={2} />
          </div>
          <div className="min-w-0">
            <p className="text-sm font-semibold truncate text-[#1F1B18] dark:text-[#F4EEE6]">Live Camera</p>
            <p className="text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate">Visual assist</p>
          </div>
        </motion.button>
      </div>

      {/* Dedicated Reminders Button directly below Voice Call & Live Camera */}
      {onOpenReminders && (
        <motion.button
          type="button"
          whileTap={{ scale: 0.975 }}
          transition={SPRING_SNAPPY}
          onClick={() => {
            haptics.medium();
            onOpenReminders();
          }}
          className="w-full min-h-[58px] px-4 py-3 rounded-2xl clay-btn-soft flex items-center justify-between gap-3 text-left"
        >
          <div className="flex items-center gap-3 min-w-0">
            <div className="w-9 h-9 rounded-xl clay-inset flex items-center justify-center shrink-0 text-[#C94B30] dark:text-[#E07855]">
              <IconReminderBell size={17} />
            </div>
            <div className="min-w-0">
              <div className="flex items-center gap-2">
                <p className="text-sm font-semibold truncate text-[#1F1B18] dark:text-[#F4EEE6]">
                  Reminders
                </p>
                {missedRemindersCount > 0 ? (
                  <span className="font-mono text-[10px] tabular-nums font-semibold text-[#C94B30] dark:text-[#FF7E52]">
                    {missedRemindersCount} missed
                  </span>
                ) : upcomingRemindersCount > 0 ? (
                  <span className="font-mono text-[10px] tabular-nums text-[#2C6769] dark:text-[#63BEB9]">
                    {upcomingRemindersCount} active
                  </span>
                ) : null}
              </div>
              <p className="text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate">
                {nextReminderLabel || 'Scheduled alerts & alarms'}
              </p>
            </div>
          </div>
          <ChevronRight size={16} className="text-[#8A8075] dark:text-[#8E8275] shrink-0" />
        </motion.button>
      )}

      {/* Sculpted Starter Prompts List */}
      <div className="rounded-3xl clay-card divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.08] overflow-hidden">
        {suggestions.map((item, idx) => (
          <motion.button
            key={idx}
            type="button"
            whileTap={{ scale: 0.99 }}
            transition={SPRING_SNAPPY}
            onClick={() => {
              haptics.light();
              onSelectSuggestion(item.prompt);
            }}
            className="group w-full min-h-[48px] px-4 py-3 hover:bg-[#1F1B18]/[0.03] active:bg-[#1F1B18]/[0.06] dark:hover:bg-[#F4EEE6]/[0.05] dark:active:bg-[#F4EEE6]/[0.08] flex items-center justify-between gap-3 text-left transition-colors"
          >
            <span className="text-sm font-medium text-[#2A2420] dark:text-[#EAE2D7] truncate">{item.label}</span>
            <ChevronRight
              size={15}
              className="text-[#8A8075] dark:text-[#8E8275] shrink-0 transition-transform duration-200 group-hover:translate-x-0.5"
            />
          </motion.button>
        ))}
      </div>

      <button
        type="button"
        onClick={() => {
          haptics.light();
          onOpenChat();
        }}
        className="lg:hidden w-full min-h-[44px] rounded-xl px-3 flex items-center justify-between text-xs font-medium text-[#6B6259] hover:text-[#1F1B18] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6] transition-colors"
      >
        <span className="flex items-center gap-2">
          <MessageSquare size={15} />
          Open full conversation
        </span>
        <ChevronRight size={15} />
      </button>
    </>
  )
);
MobileHomeActions.displayName = 'MobileHomeActions';

export const VoiceHub: React.FC<VoiceHubProps> = React.memo(({
  userName = null,
  introPhase = 'done',
  isListening,
  isProcessing,
  isSpeakingTts = false,
  liveTranscript,
  latestAiMessage,
  hasConversation,
  isOnline,
  suggestions,
  wakeWordEnabled = false,
  backgroundVoice = null,
  onToggleWakeWord,
  onToggleBackgroundMute,
  onInterruptBackgroundVoice,
  onUnlockBackgroundAudio,
  onToggleListening,
  onStopSpeaking,
  onOpenLiveVoice,
  onOpenLiveVision,
  onOpenReminders,
  upcomingRemindersCount = 0,
  missedRemindersCount = 0,
  nextReminderLabel = null,
  onOpenChat,
  onOpenSettings,
  onSelectSuggestion,
  isDesktopCommandCenter = false,
  commandInputRef,
  attachments = [],
  isPreparingMedia = false,
  onSendCommand,
  onStopGeneration,
  onSelectMediaFiles,
  onRemoveAttachment,
}) => {
  const prefersReducedMotion = Boolean(useReducedMotion());
  const isNativeApk = isNativeApp();
  const [nativePerms, setNativePerms] = useState<NativePermissionsStatus | null>(null);
  const [piperState, setPiperState] = useState<PiperEngineSnapshot>(() =>
    getPiperEngineSnapshot()
  );

  const refreshNativePerms = useCallback(() => {
    if (!isNativeApk) return;
    void getNativePermissionsStatus().then((res) => {
      if (res) setNativePerms(res);
    });
  }, [isNativeApk]);

  useEffect(() => {
    return subscribePiperEngine(setPiperState);
  }, []);

  useEffect(() => {
    if (!isNativeApk) return;
    refreshNativePerms();
    window.addEventListener('focus', refreshNativePerms);
    document.addEventListener('visibilitychange', refreshNativePerms);
    return () => {
      window.removeEventListener('focus', refreshNativePerms);
      document.removeEventListener('visibilitychange', refreshNativePerms);
    };
  }, [isNativeApk, refreshNativePerms]);

  const missingCorePerms: string[] = [];
  if (isNativeApk && nativePerms) {
    if (!nativePerms.accessibility) missingCorePerms.push('Screen Control');
    if (!nativePerms.batteryUnrestricted) missingCorePerms.push('Unrestricted Battery');
  }

  const isIntroBoot = introPhase === 'boot';
  const isIntroActive = introPhase !== 'done';
  const showSecondaryDockUi = introPhase === 'ready' || introPhase === 'done' || prefersReducedMotion;

  const bgActive = Boolean(wakeWordEnabled && backgroundVoice && backgroundVoice.status !== 'closed');
  const bgPaused = Boolean(wakeWordEnabled && backgroundVoice?.status === 'paused');
  const bgConnecting = Boolean(
    wakeWordEnabled &&
      (backgroundVoice?.status === 'connecting' ||
        backgroundVoice?.status === 'reconnecting' ||
        !backgroundVoice)
  );
  const bgConnected = Boolean(wakeWordEnabled && backgroundVoice?.status === 'connected');
  const bgMuted = Boolean(bgConnected && backgroundVoice?.isMuted);
  const bgSpeaking = Boolean(bgConnected && backgroundVoice?.isSpeaking);
  const bgListening = Boolean(bgConnected && backgroundVoice?.isListening);
  const bgNeedsAudioUnlock = Boolean(wakeWordEnabled && backgroundVoice?.needsAudioUnlock && !bgPaused);

  const statusLabel = isIntroBoot
    ? 'Calibrating voice & memory...'
    : !isOnline
      ? 'Offline · Cached history ready'
      : isListening
        ? 'Listening to your voice'
        : isSpeakingTts
          ? 'JARVIS is speaking · Tap orb to interrupt'
          : isProcessing
            ? 'Preparing your response'
            : bgSpeaking
              ? 'Live Voice speaking · Tap orb to interrupt'
              : bgMuted
                ? 'Background Live Voice muted · Tap orb to unmute'
                : bgListening
                  ? 'All-Time Listening active · No wake word needed'
                  : bgPaused
                    ? 'Background Live Voice paused · Auto-resumes'
                    : bgConnecting
                      ? 'Connecting background Live Voice...'
                      : piperState.status === 'downloading'
                        ? `Caching offline voice (${piperState.progressPercent}%) · Cloud TTS active`
                        : 'Ready when you are';

  const bgCaption =
    bgActive && !bgPaused
      ? backgroundVoice?.aiCaption || backgroundVoice?.userCaption || backgroundVoice?.toolStatusBanner || ''
      : '';
  const activeCaption = liveTranscript || bgCaption;
  const greetingName = userName?.trim() || 'Sir';
  const isActivelyHearing = !isIntroActive && (isListening || bgListening);
  const isActivelySpeaking = !isIntroActive && (isSpeakingTts || bgSpeaking);

  return (
    <div
      className={`h-full w-full flex flex-col justify-between px-4 sm:px-6 pt-4 overflow-y-auto custom-scrollbar ${
        isDesktopCommandCenter
          ? 'pb-4'
          : 'pb-[calc(80px+env(safe-area-inset-bottom,0px))]'
      }`}
    >
      {/* Top Quick-Toggle Background Live Voice Control + Offline Voice Download Progress Bar */}
      <motion.div
        initial={false}
        animate={{
          opacity: showSecondaryDockUi ? 1 : 0,
          y: showSecondaryDockUi ? 0 : -6,
        }}
        transition={{ duration: 0.36, ease: EASE_OUT_EXPO }}
        className={`flex flex-col items-center gap-2 shrink-0 ${
          showSecondaryDockUi ? '' : 'pointer-events-none'
        }`}
      >
        {onToggleWakeWord && (
          <div className="min-h-[40px] max-w-full flex items-center justify-center gap-2 flex-nowrap">
            <motion.button
              type="button"
              whileTap={{ scale: 0.95 }}
              transition={SPRING_SNAPPY}
              onClick={() => {
                haptics.light();
                onToggleWakeWord();
              }}
              aria-pressed={wakeWordEnabled}
              className={`min-h-[40px] px-3.5 rounded-2xl text-xs font-semibold flex items-center gap-2 transition-colors whitespace-nowrap shrink-0 ${
                bgSpeaking
                  ? 'clay-btn-primary text-white'
                  : wakeWordEnabled && !bgPaused && !bgMuted
                    ? 'clay-btn-teal text-white'
                    : 'clay-btn-soft text-[#5A5148] dark:text-[#D4C9BC]'
              }`}
            >
              {wakeWordEnabled ? <Radio size={14} /> : <MicOff size={14} />}
              <span>
                {!wakeWordEnabled
                  ? 'Enable All-Time Voice'
                  : bgPaused
                    ? 'Live Voice Paused'
                    : bgConnecting
                      ? 'Connecting Live Voice…'
                      : bgMuted
                        ? 'Live Voice Muted'
                        : bgSpeaking
                          ? 'JARVIS Speaking'
                          : 'All-Time Voice'}
              </span>
            </motion.button>

            {wakeWordEnabled && !bgPaused && onToggleBackgroundMute && (
              <motion.button
                type="button"
                whileTap={{ scale: 0.93 }}
                transition={SPRING_SNAPPY}
                onClick={() => {
                  haptics.light();
                  onToggleBackgroundMute();
                }}
                aria-label={bgMuted ? 'Unmute background live voice' : 'Mute background live voice'}
                aria-pressed={bgMuted}
                className={`min-h-[40px] min-w-[40px] px-2.5 rounded-2xl text-xs font-semibold flex items-center justify-center transition-colors shrink-0 ${
                  bgMuted
                    ? 'clay-btn-primary text-white'
                    : 'clay-btn-soft text-[#5A5148] dark:text-[#D4C9BC]'
                }`}
              >
                {bgMuted ? <MicOff size={15} /> : <Mic size={15} />}
              </motion.button>
            )}
          </div>
        )}

        <AnimatePresence initial={false}>
          {bgNeedsAudioUnlock && onUnlockBackgroundAudio && (
            <motion.button
              key="bg-voice-audio-unlock"
              type="button"
              initial={{ opacity: 0, y: -4, scale: 0.96 }}
              animate={{ opacity: 1, y: 0, scale: 1 }}
              exit={{ opacity: 0, y: -4, scale: 0.96 }}
              transition={{ duration: 0.16, ease: EASE_OUT_EXPO }}
              onClick={() => {
                haptics.medium();
                onUnlockBackgroundAudio();
              }}
              className="min-h-[36px] px-3.5 rounded-2xl clay-btn-primary text-[11px] font-semibold text-white flex items-center gap-1.5"
            >
              <Volume2 size={13} />
              <span>Tap to enable Live Voice speaker</span>
            </motion.button>
          )}
        </AnimatePresence>

        <AnimatePresence initial={false}>
          {piperState.status === 'downloading' && (
            <motion.div
              key="voice-bar-piper-progress"
              initial={{ opacity: 0, y: -6, scale: 0.96 }}
              animate={{ opacity: 1, y: 0, scale: 1 }}
              exit={{ opacity: 0, y: -6, scale: 0.96 }}
              transition={{ duration: 0.16, ease: EASE_OUT_EXPO }}
              className="w-full max-w-xs rounded-2xl clay-card px-3.5 py-2 space-y-1.5 transform-gpu"
            >
              <div className="flex items-center justify-between gap-2 text-[11px] font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                <span className="flex items-center gap-1.5 truncate">
                  <Download size={12} className="text-[#2C6769] dark:text-[#63BEB9] shrink-0" />
                  <span className="truncate">Caching {PIPER_VOICE_ID}</span>
                </span>
                <span className="font-mono tabular-nums text-[#2C6769] dark:text-[#63BEB9] shrink-0">
                  {piperState.progressPercent}%
                </span>
              </div>
              <div className="w-full h-1.5 rounded-full bg-[#1F1B18]/10 dark:bg-[#F4EEE6]/12 overflow-hidden">
                <motion.div
                  initial={{ scaleX: 0.03 }}
                  animate={{ scaleX: Math.max(0.03, piperState.progressPercent / 100) }}
                  transition={{ duration: 0.16, ease: 'easeOut' }}
                  className="w-full h-full rounded-full clay-btn-teal origin-left will-change-transform"
                />
              </div>
            </motion.div>
          )}
        </AnimatePresence>

        <AnimatePresence initial={false}>
          {missingCorePerms.length > 0 && onOpenSettings && (
            <motion.button
              key="native-missing-perms-banner"
              type="button"
              initial={{ opacity: 0, y: -4, scale: 0.97 }}
              animate={{ opacity: 1, y: 0, scale: 1 }}
              exit={{ opacity: 0, y: -4, scale: 0.97 }}
              transition={{ duration: 0.16, ease: EASE_OUT_EXPO }}
              onClick={() => {
                haptics.light();
                onOpenSettings();
              }}
              className="min-h-[34px] px-3 rounded-2xl clay-btn-soft text-[11px] font-semibold text-[#C94B30] dark:text-[#F07A5B] flex items-center gap-1.5 max-w-xs"
            >
              <ShieldCheck size={13} className="shrink-0" />
              <span className="truncate">
                Enable {missingCorePerms.join(', ')} in Settings
              </span>
              <ChevronRight size={13} className="shrink-0 opacity-75" />
            </motion.button>
          )}
        </AnimatePresence>
      </motion.div>

      {/* Center Focus: Sculpted Tactile Clay Voice Orb (Single Continuous Instance from Launch to Live) */}
      <div className="flex-1 flex flex-col items-center justify-center py-3">
        <motion.div
          initial={prefersReducedMotion ? { opacity: 1, y: 0 } : { opacity: 0, y: 8 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ delay: 0.12, duration: 0.42, ease: EASE_OUT_EXPO }}
          className="text-center mb-7 transform-gpu"
        >
          <h1 className="font-display text-2xl sm:text-[28px] font-semibold tracking-tight text-[#1F1B18] dark:text-[#F4EEE6] [text-wrap:balance]">
            Good to see you, {greetingName}
          </h1>
          <div className="h-5 mt-1 flex items-center justify-center overflow-hidden relative">
            <AnimatePresence mode="popLayout" initial={false}>
              <motion.p
                key={statusLabel}
                initial={{ opacity: 0, y: 5 }}
                animate={{ opacity: 1, y: 0 }}
                exit={{ opacity: 0, y: -5 }}
                transition={{ duration: 0.18, ease: EASE_OUT_EXPO }}
                className="text-sm text-[#6B6259] dark:text-[#A89C8E] flex items-center justify-center gap-2 transform-gpu"
              >
                {isIntroActive && (
                  <span
                    className={`w-1.5 h-1.5 rounded-full transition-colors duration-300 ${
                      isIntroBoot ? 'bg-[#DC5537]' : 'bg-[#2C6769] dark:bg-[#63BEB9]'
                    }`}
                  />
                )}
                <span>{statusLabel}</span>
              </motion.p>
            </AnimatePresence>
          </div>
        </motion.div>

        {/* Sculpted Clay Recessed Well + Plush 3D Voice Trigger */}
        <div className="relative flex items-center justify-center transform-gpu">
          {/* Ambient Subtle Breathing Ring when Idle */}
          {!isActivelyHearing && !isProcessing && !isActivelySpeaking && (
            <motion.div
              aria-hidden="true"
              initial={{ opacity: 0, scale: 0.92 }}
              animate={{ opacity: 1, scale: 1 }}
              transition={{ duration: 0.5, ease: EASE_OUT_EXPO }}
              className="absolute w-48 h-48 rounded-full border border-[#DC5537]/16 bg-radial from-[#EE7952]/10 to-transparent pointer-events-none orb-ambient-ring"
            />
          )}

          {/* Launch Harmonic Lock-In Acoustic Ripple Ring (fires at 0.78s as JARVIS emblem locks into Mic) */}
          {isIntroActive && !prefersReducedMotion && (
            <motion.div
              aria-hidden="true"
              initial={{ opacity: 0, scale: 0.88 }}
              animate={{
                opacity: [0, 0.46, 0],
                scale: [0.9, 1.24, 1.34],
              }}
              transition={{
                delay: 0.78,
                duration: 0.88,
                ease: EASE_OUT_EXPO,
              }}
              className="absolute w-48 h-48 rounded-full border-2 border-[#DC5537]/38 dark:border-[#F38660]/40 pointer-events-none"
            />
          )}

          {/* Dual Acoustic Ripple Rings when Listening or Speaking (Pure GPU CSS Compositor) */}
          {(isActivelyHearing || isActivelySpeaking) && (
            <>
              <div
                aria-hidden="true"
                className={`absolute w-48 h-48 rounded-full border-2 pointer-events-none orb-ripple-1 ${
                  isActivelySpeaking ? 'border-[#317474]/45' : 'border-[#DC5537]/45'
                }`}
              />
              <div
                aria-hidden="true"
                className={`absolute w-48 h-48 rounded-full border pointer-events-none orb-ripple-2 ${
                  isActivelySpeaking ? 'border-[#317474]/30' : 'border-[#DC5537]/30'
                }`}
              />
            </>
          )}
          {(isProcessing || bgConnecting) && !isIntroActive && !isActivelyHearing && !isActivelySpeaking && (
            <div
              aria-hidden="true"
              className="absolute w-48 h-48 rounded-full border border-[#317474]/40 bg-[#317474]/8 pointer-events-none orb-processing-halo"
            />
          )}

          {/* Outer Sculpted Clay Halo Cradle (w-44 h-44 clay-inset) */}
          <motion.div
            initial={
              prefersReducedMotion
                ? { opacity: 1, scale: 1 }
                : { opacity: 0, scale: 0.86 }
            }
            animate={{ opacity: 1, scale: 1 }}
            transition={SPRING_GENTLE}
            className="w-44 h-44 rounded-full clay-inset flex items-center justify-center p-4 relative z-10"
          >
            {/* Precision Hairline Calibration Arc Around the Inner Well Rim During Intro */}
            <AnimatePresence>
              {isIntroActive && !prefersReducedMotion && (
                <motion.svg
                  key="intro-calibration-arc"
                  viewBox="0 0 156 156"
                  fill="none"
                  aria-hidden="true"
                  initial={{ opacity: 0.8 }}
                  animate={{ opacity: 0.8 }}
                  exit={{ opacity: 0, transition: { duration: 0.35 } }}
                  className="pointer-events-none absolute inset-2.5 w-[calc(100%-20px)] h-[calc(100%-20px)]"
                >
                  <motion.circle
                    cx="78"
                    cy="78"
                    r="72"
                    stroke="currentColor"
                    strokeWidth="1.4"
                    strokeLinecap="round"
                    className="text-[#2C6769]/45 dark:text-[#63BEB9]/55"
                    initial={{ pathLength: 0, opacity: 0.78, rotate: -90 }}
                    animate={{
                      pathLength: [0, 1, 1],
                      opacity: [0.78, 0.78, 0],
                      rotate: -90,
                    }}
                    transition={{
                      duration: 1.28,
                      times: [0, 0.62, 1],
                      ease: EASE_OUT_EXPO,
                    }}
                    style={{ transformOrigin: '78px 78px' }}
                  />
                </motion.svg>
              )}
            </AnimatePresence>

            <div
              className={`w-full h-full rounded-full flex items-center justify-center ${
                isActivelyHearing || isActivelySpeaking
                  ? 'orb-core-pulse-active'
                  : (isProcessing || bgConnecting) && !isIntroActive
                    ? 'orb-core-pulse-thinking'
                    : ''
              }`}
            >
              <motion.button
                type="button"
                initial={
                  prefersReducedMotion
                    ? { scale: 1, opacity: 1 }
                    : { scale: 0.76, opacity: 0, y: 4 }
                }
                animate={{ scale: 1, opacity: 1, y: 0 }}
                whileHover={{ scale: 1.02 }}
                whileTap={{ scale: 0.94 }}
                transition={SPRING_SMOOTH}
                onClick={() => {
                  if (isIntroBoot) return;
                  haptics.medium();
                  if (bgNeedsAudioUnlock && onUnlockBackgroundAudio) {
                    onUnlockBackgroundAudio();
                    return;
                  }
                  if (bgSpeaking && onInterruptBackgroundVoice) {
                    onInterruptBackgroundVoice();
                    return;
                  }
                  if (wakeWordEnabled && !bgPaused && onToggleBackgroundMute) {
                    onToggleBackgroundMute();
                    return;
                  }
                  if (isSpeakingTts && onStopSpeaking) {
                    onStopSpeaking();
                  }
                  onToggleListening();
                }}
                aria-label={
                  bgNeedsAudioUnlock
                    ? 'Enable live voice speaker'
                    : bgSpeaking
                      ? 'Interrupt Jarvis'
                      : wakeWordEnabled && !bgPaused
                        ? bgMuted
                          ? 'Unmute background live voice'
                          : 'Mute background live voice'
                        : isListening
                          ? 'Stop listening'
                          : isSpeakingTts
                            ? 'Interrupt and speak'
                            : 'Tap to speak'
                }
                className={`relative overflow-hidden w-32 h-32 rounded-full flex flex-col items-center justify-center focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#D95336] focus-visible:ring-offset-4 focus-visible:ring-offset-[#F6F2EA] dark:focus-visible:ring-offset-[#191512] ${
                  isListening && !isIntroActive
                    ? 'clay-btn-danger clay-orb'
                    : (isActivelySpeaking || bgListening || isProcessing || bgConnecting) && !isIntroActive
                      ? 'clay-btn-teal clay-orb-teal'
                      : 'clay-btn-primary clay-orb'
                }`}
              >
                {/* Soft Specular Highlight Pass on Launch */}
                {isIntroActive && !prefersReducedMotion && (
                  <motion.div
                    aria-hidden="true"
                    initial={{ x: '-140%', opacity: 0 }}
                    animate={{ x: '140%', opacity: [0, 0.44, 0] }}
                    transition={{
                      delay: 0.4,
                      duration: 0.72,
                      ease: EASE_OUT_EXPO,
                    }}
                    className="pointer-events-none absolute inset-0 -skew-x-12 bg-gradient-to-r from-transparent via-white/55 to-transparent"
                  />
                )}

                <AnimatePresence mode="popLayout" initial={false}>
                  {isIntroBoot ? (
                    <motion.span
                      key="intro-jarvis-emblem"
                      initial={{ opacity: 0, scale: 0.8 }}
                      animate={{ opacity: 1, scale: 1 }}
                      exit={{ opacity: 0, scale: 0.85 }}
                      transition={{ duration: 0.2, ease: EASE_OUT_EXPO }}
                      className="flex items-center justify-center h-7 text-[#FFFDF9]"
                    >
                      <JarvisMark size={30} />
                    </motion.span>
                  ) : isActivelyHearing || isActivelySpeaking ? (
                    <motion.div
                      key="bars"
                      initial={{ opacity: 0, scale: 0.88 }}
                      animate={{ opacity: 1, scale: 1 }}
                      exit={{ opacity: 0, scale: 0.88 }}
                      transition={{ duration: 0.12, ease: EASE_OUT_EXPO }}
                      className="flex items-center gap-1.5 h-7"
                    >
                      {[0, 1, 2, 3, 4].map((bar) => (
                        <span
                          key={bar}
                          style={{ animationDelay: `${bar * 60}ms` }}
                          className="w-1.5 h-6 bg-[#FFFDF9] rounded-full origin-center orb-eq-bar"
                        />
                      ))}
                    </motion.div>
                  ) : isProcessing || bgConnecting ? (
                    <motion.div
                      key="thinking"
                      initial={{ opacity: 0, scale: 0.88 }}
                      animate={{ opacity: 1, scale: 1 }}
                      exit={{ opacity: 0, scale: 0.88 }}
                      transition={{ duration: 0.12, ease: EASE_OUT_EXPO }}
                      className="flex items-center gap-1.5 h-7"
                    >
                      {[0, 1, 2].map((dot) => (
                        <span
                          key={dot}
                          style={{ animationDelay: `${dot * 110}ms` }}
                          className="w-2 h-2 rounded-full bg-[#FFFDF9] orb-thinking-dot"
                        />
                      ))}
                    </motion.div>
                  ) : (
                    <motion.span
                      key="mic"
                      initial={{ opacity: 0, scale: 0.84 }}
                      animate={{ opacity: 1, scale: 1 }}
                      exit={{ opacity: 0, scale: 0.88 }}
                      transition={SPRING_SNAPPY}
                      className="flex items-center justify-center h-7"
                    >
                      {bgMuted ? <MicOff size={28} strokeWidth={1.9} /> : <Mic size={30} strokeWidth={1.9} />}
                    </motion.span>
                  )}
                </AnimatePresence>

                <span className="mt-1.5 text-xs font-semibold tracking-tight text-white/95">
                  {isIntroBoot
                    ? 'JARVIS'
                    : bgNeedsAudioUnlock
                      ? 'Tap Audio'
                      : bgSpeaking
                        ? 'Speaking'
                        : bgMuted
                          ? 'Muted'
                          : bgListening
                            ? 'Live Active'
                            : bgConnecting
                              ? 'Connecting'
                              : isListening
                                ? 'Listening'
                                : isSpeakingTts
                                  ? 'Speaking'
                                  : isProcessing
                                    ? 'Thinking'
                                    : 'Tap to Speak'}
                </span>
              </motion.button>
            </div>
          </motion.div>
        </div>

        {/* Live Transcript or Latest Reply Preview */}
        <motion.div
          initial={false}
          animate={{
            opacity: showSecondaryDockUi ? 1 : 0,
            y: showSecondaryDockUi ? 0 : 6,
          }}
          transition={{ duration: 0.36, ease: EASE_OUT_EXPO }}
          className={`w-full max-w-md mt-7 min-h-[64px] flex items-center justify-center ${
            showSecondaryDockUi ? '' : 'pointer-events-none'
          }`}
        >
          <AnimatePresence mode="popLayout" initial={false}>
            {activeCaption ? (
              <motion.div
                key="caption-card"
                initial={{ opacity: 0, y: 6, scale: 0.985 }}
                animate={{ opacity: 1, y: 0, scale: 1 }}
                exit={{ opacity: 0, y: -4, scale: 0.985 }}
                transition={{ duration: 0.15, ease: EASE_OUT_EXPO }}
                className="w-full rounded-2xl clay-card px-4 py-3 text-center transform-gpu"
              >
                <p className="text-sm font-medium text-[#1F1B18] dark:text-[#F4EEE6] leading-relaxed">
                  &ldquo;{activeCaption}&rdquo;
                </p>
              </motion.div>
            ) : hasConversation && latestAiMessage ? (
              <motion.button
                key="latest-reply"
                type="button"
                initial={{ opacity: 0, y: 6, scale: 0.985 }}
                animate={{ opacity: 1, y: 0, scale: 1 }}
                exit={{ opacity: 0, y: -4, scale: 0.985 }}
                whileTap={{ scale: 0.98 }}
                transition={{ duration: 0.15, ease: EASE_OUT_EXPO }}
                onClick={() => {
                  haptics.light();
                  onOpenChat();
                }}
                className="w-full text-left rounded-2xl clay-btn-soft px-4 py-3 flex items-center gap-3 transform-gpu"
              >
                <div className="w-9 h-9 rounded-xl clay-inset flex items-center justify-center shrink-0 text-[#2C6769] dark:text-[#63BEB9]">
                  <Volume2 size={16} />
                </div>
                <div className="flex-1 min-w-0">
                  <p className="text-xs text-[#6B6259] dark:text-[#A89C8E]">
                    {isDesktopCommandCenter ? 'Latest reply · Click to open Conversation' : 'Latest reply · Swipe left for chat'}
                  </p>
                  <p className="text-sm font-medium text-[#1F1B18] dark:text-[#F4EEE6] truncate mt-0.5">
                    {latestAiMessage}
                  </p>
                </div>
                <ChevronRight size={17} className="text-[#8A8075] dark:text-[#8E8275] shrink-0" />
              </motion.button>
            ) : (
              <motion.p
                key="idle-hint"
                initial={{ opacity: 0 }}
                animate={{ opacity: 1 }}
                exit={{ opacity: 0 }}
                transition={{ duration: 0.14 }}
                className="text-xs text-[#7D7369] dark:text-[#9A8E80] text-center"
              >
                {isDesktopCommandCenter
                  ? 'Type a command below (Ctrl+K), tap the Core Orb, or launch a live stage'
                  : 'Swipe left for keyboard chat, or launch a live session below'}
              </motion.p>
            )}
          </AnimatePresence>
        </motion.div>
      </div>

      {/* Thumb-Zone Sculpted Clay Actions on Mobile / Widescreen Command Center Stage on Desktop */}
      <motion.div
        initial={false}
        animate={{
          opacity: showSecondaryDockUi ? 1 : 0,
          y: showSecondaryDockUi ? 0 : 14,
        }}
        transition={{ duration: 0.42, ease: EASE_OUT_EXPO }}
        className={`w-full mx-auto space-y-3.5 pt-2 transform-gpu ${
          isDesktopCommandCenter ? 'max-w-3xl' : 'max-w-md'
        } ${showSecondaryDockUi ? '' : 'pointer-events-none'}`}
      >
        {isDesktopCommandCenter ? (
          <>
            {/* Widescreen Quick Launch Row: Voice Call & Live Camera */}
            <div className="grid grid-cols-2 gap-3">
              <motion.button
                type="button"
                whileHover={{ y: -1.5 }}
                whileTap={{ scale: 0.985 }}
                transition={SPRING_SNAPPY}
                onClick={() => {
                  haptics.medium();
                  onOpenLiveVoice();
                }}
                className="clay-surface-soft group min-h-[62px] px-4 py-3 rounded-2xl flex items-center justify-between gap-3 text-left transition-all hover:ring-1 hover:ring-[#2C6769]/35 dark:hover:ring-[#63BEB9]/40"
              >
                <div className="flex items-center gap-3 min-w-0">
                  <span className="clay-inset w-9 h-9 rounded-xl flex items-center justify-center shrink-0 text-[#2C6769] dark:text-[#63BEB9] group-hover:scale-105 transition-transform">
                    <IconVoiceWave size={17} />
                  </span>
                  <div className="min-w-0">
                    <p className="text-[13px] font-semibold truncate text-[#1F1B18] dark:text-[#F4EEE6]">
                      Voice Call
                    </p>
                    <p className="text-[11px] text-[#6B6259] dark:text-[#9A8E80] truncate">
                      Live audio &amp; screen vision
                    </p>
                  </div>
                </div>
                <IconPromptArrow
                  size={15}
                  className="text-[#8A8075] dark:text-[#8E8275] group-hover:text-[#1F1B18] dark:group-hover:text-[#F4EEE6] shrink-0 transition-transform duration-150 group-hover:translate-x-0.5"
                />
              </motion.button>

              <motion.button
                type="button"
                whileHover={{ y: -1.5 }}
                whileTap={{ scale: 0.985 }}
                transition={SPRING_SNAPPY}
                onClick={() => {
                  haptics.medium();
                  onOpenLiveVision();
                }}
                className="clay-surface-soft group min-h-[62px] px-4 py-3 rounded-2xl flex items-center justify-between gap-3 text-left transition-all hover:ring-1 hover:ring-[#DC5537]/35 dark:hover:ring-[#F07A5B]/40"
              >
                <div className="flex items-center gap-3 min-w-0">
                  <span className="clay-inset w-9 h-9 rounded-xl flex items-center justify-center shrink-0 text-[#C94B30] dark:text-[#F5A087] group-hover:scale-105 transition-transform">
                    <IconVisionFrame size={17} />
                  </span>
                  <div className="min-w-0">
                    <p className="text-[13px] font-semibold truncate text-[#1F1B18] dark:text-[#F4EEE6]">
                      Live Camera
                    </p>
                    <p className="text-[11px] text-[#6B6259] dark:text-[#9A8E80] truncate">
                      16:9 visual analysis
                    </p>
                  </div>
                </div>
                <IconPromptArrow
                  size={15}
                  className="text-[#8A8075] dark:text-[#8E8275] group-hover:text-[#1F1B18] dark:group-hover:text-[#F4EEE6] shrink-0 transition-transform duration-150 group-hover:translate-x-0.5"
                />
              </motion.button>
            </div>

            {/* Dedicated Reminders Button directly below Voice Call & Live Camera */}
            {onOpenReminders && (
              <motion.button
                type="button"
                whileHover={{ y: -1.5 }}
                whileTap={{ scale: 0.99 }}
                transition={SPRING_SNAPPY}
                onClick={() => {
                  haptics.medium();
                  onOpenReminders();
                }}
                className="clay-surface-soft group w-full min-h-[56px] px-4 py-2.5 rounded-2xl flex items-center justify-between gap-3 text-left transition-all hover:ring-1 hover:ring-[#DC5537]/35 dark:hover:ring-[#F07A5B]/40"
              >
                <div className="flex items-center gap-3 min-w-0">
                  <span className="clay-inset w-8 h-8 rounded-xl flex items-center justify-center shrink-0 text-[#C94B30] dark:text-[#F5A087]">
                    <IconReminderBell size={16} />
                  </span>
                  <div className="min-w-0">
                    <div className="flex items-center gap-2">
                      <p className="text-[13px] font-semibold truncate text-[#1F1B18] dark:text-[#F4EEE6]">
                        Reminders
                      </p>
                      {(upcomingRemindersCount > 0 || missedRemindersCount > 0) && (
                        <span className="font-mono text-[10px] tabular-nums text-[#6B6259] dark:text-[#9A8E80]">
                          ·{' '}
                          {missedRemindersCount > 0
                            ? `${missedRemindersCount} missed`
                            : `${upcomingRemindersCount} active`}
                        </span>
                      )}
                    </div>
                    <p className="text-[11px] text-[#6B6259] dark:text-[#9A8E80] truncate">
                      {nextReminderLabel || 'Scheduled alerts, alarms & recurring tasks'}
                    </p>
                  </div>
                </div>
                <IconPromptArrow
                  size={15}
                  className="text-[#8A8075] dark:text-[#8E8275] group-hover:text-[#1F1B18] dark:group-hover:text-[#F4EEE6] shrink-0 transition-transform duration-150 group-hover:translate-x-0.5"
                />
              </motion.button>
            )}

            {/* Widescreen Smart Suggestions Grid (Sculpted warm prompt tiles, zero Sparkles icons) */}
            <div className="grid grid-cols-1 md:grid-cols-3 gap-2">
              {suggestions.map((item, idx) => (
                <motion.button
                  key={idx}
                  type="button"
                  whileHover={{ y: -1 }}
                  whileTap={{ scale: 0.99 }}
                  transition={SPRING_SNAPPY}
                  onClick={() => {
                    haptics.light();
                    onSelectSuggestion(item.prompt);
                  }}
                  className="clay-inset group rounded-xl px-3.5 py-2.5 text-left flex items-center justify-between gap-2.5 transition-all hover:border-[#C94B30]/35 dark:hover:border-[#F07A5B]/35"
                >
                  <span className="text-xs font-medium text-[#2A2420] dark:text-[#EAE2D7] line-clamp-1">
                    {item.label}
                  </span>
                  <IconPromptArrow
                    size={13}
                    className="text-[#8A8075] dark:text-[#8E8275] group-hover:text-[#C94B30] dark:group-hover:text-[#F5A087] shrink-0 transition-transform duration-150 group-hover:translate-x-0.5"
                  />
                </motion.button>
              ))}
            </div>

            {/* Persistent Desktop Command Bar (Docked Bottom) */}
            {onSendCommand && (
              <div className="pt-1">
                <CommandInputBar
                  inputRef={commandInputRef}
                  isListening={isListening}
                  isProcessing={isProcessing}
                  isPreparingMedia={isPreparingMedia}
                  liveTranscript={liveTranscript}
                  attachments={attachments}
                  onSend={onSendCommand}
                  onToggleListening={onToggleListening}
                  onStopGeneration={onStopGeneration}
                  onSelectMediaFiles={onSelectMediaFiles}
                  onRemoveAttachment={onRemoveAttachment}
                />
              </div>
            )}
          </>
        ) : (
          <MobileHomeActions
            suggestions={suggestions}
            onOpenLiveVoice={onOpenLiveVoice}
            onOpenLiveVision={onOpenLiveVision}
            onOpenReminders={onOpenReminders}
            upcomingRemindersCount={upcomingRemindersCount}
            missedRemindersCount={missedRemindersCount}
            nextReminderLabel={nextReminderLabel}
            onSelectSuggestion={onSelectSuggestion}
            onOpenChat={onOpenChat}
          />
        )}
      </motion.div>
    </div>
  );
});

VoiceHub.displayName = 'VoiceHub';
