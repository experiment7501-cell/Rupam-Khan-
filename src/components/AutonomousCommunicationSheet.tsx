import React, { useState, useEffect, useCallback, useMemo, useRef } from 'react';
import { AnimatePresence, motion } from 'motion/react';
import {
  PhoneCall,
  ShieldCheck,
  Volume2,
  Play,
  Pause,
  RotateCcw,
  SkipForward,
  Trash2,
  Sliders,
  Mic,
  ExternalLink,
  ListChecks,
  User,
  Smartphone,
  ArrowLeft,
  MessageSquare,
  Send,
  X,
} from 'lucide-react';
import {
  loadAutoPilotState,
  saveAutoPilotConfig,
  evaluateVoiceOverrideCommand,
  controlCallRecordingPlayback,
  fetchCallRecordingAudioData,
  subscribeNativeCallEnded,
  openOemPermissionScreen,
  openNativeAutoPilotSettingsScreen,
  runCallVoiceSelfTest,
  buildPersonalizedCallGreeting,
  loadContactLanguageMemories,
  getAutonomousMessagesFeed,
  sendAutonomousMessageDraft,
  dismissAutonomousMessageDraft,
  subscribeAutonomousMessages,
  type AutoPilotConfigState,
  type CallRecordingBriefingItem,
  type CallVoiceSelfTestResult,
  type ContactLanguageMemoryItem,
  type AutonomousMessageEventItem,
} from '../lib/automationBridge';
import { isNativeApp } from '../lib/apiConfig';
import { haptics } from '../lib/haptics';
import { EASE_OUT_EXPO, SPRING_SNAPPY } from '../lib/motion';
import { MobileBottomSheet } from './MobileBottomSheet';
import { ClaySegmentedControl, type ClaySegmentOption } from './ClayControls';
import { ClaySelect, type ClaySelectOption } from './ClaySelect';
import { ClayEmptyState } from './ClayEmptyState';

export interface AutonomousCommunicationSheetProps {
  isOpen: boolean;
  onClose: () => void;
  onBackToSettings?: () => void;
  onSpeakText?: (text: string) => void;
}

type SectionTab = 'controls' | 'messages' | 'calls' | 'identity' | 'permissions';

const HONORIFIC_OPTIONS = ['Sir', "Ma'am", 'Bhai', 'Boss', 'None'] as const;

const SUPPORTED_CHAT_APPS = [
  { pkg: 'com.whatsapp', label: 'WhatsApp' },
  { pkg: 'com.whatsapp.w4b', label: 'WhatsApp Business' },
  { pkg: 'com.instagram.android', label: 'Instagram' },
  { pkg: 'com.instagram.lite', label: 'Instagram Lite' },
  { pkg: 'com.facebook.katana', label: 'Facebook' },
  { pkg: 'com.facebook.orca', label: 'Messenger' },
  { pkg: 'com.facebook.mlite', label: 'Messenger Lite' },
  { pkg: 'com.facebook.lite', label: 'Facebook Lite' },
  { pkg: 'org.telegram.messenger', label: 'Telegram' },
  { pkg: 'org.thunderdog.challegram', label: 'Telegram X' },
  { pkg: 'org.telegram.plus', label: 'Plus Messenger' },
  { pkg: 'org.telegram.messenger.web', label: 'Telegram Web' },
  { pkg: 'com.google.android.apps.messaging', label: 'Google Messages' },
  { pkg: 'com.samsung.android.messaging', label: 'Samsung Messages' },
  { pkg: 'org.thoughtcrime.securesms', label: 'Signal' },
  { pkg: 'com.snapchat.android', label: 'Snapchat' },
  { pkg: 'com.linkedin.android', label: 'LinkedIn' },
] as const;

const GREETING_PREVIEW_LANGUAGES: ReadonlyArray<ClaySelectOption<string>> = [
  { value: 'hi-IN', label: 'Hindi' },
  { value: 'bn-IN', label: 'Bengali' },
  { value: 'en-IN', label: 'English' },
  { value: 'mr-IN', label: 'Marathi' },
  { value: 'ta-IN', label: 'Tamil' },
  { value: 'gu-IN', label: 'Gujarati' },
  { value: 'te-IN', label: 'Telugu' },
  { value: 'kn-IN', label: 'Kannada' },
];

const RING_DELAY_PRESETS = [
  { label: '8s', value: 8 },
  { label: '12s', value: 12 },
  { label: '18s', value: 18 },
] as const;

const SectionLabel: React.FC<{ children: React.ReactNode }> = ({ children }) => (
  <p className="px-1.5 text-[11px] font-semibold uppercase tracking-wider text-[#5E544B] dark:text-[#C9BEB0]">
    {children}
  </p>
);

interface ClayToggleRowProps {
  title: string;
  description: string;
  checked: boolean;
  onChange: (next: boolean) => void;
}

const ClayToggleRow: React.FC<ClayToggleRowProps> = React.memo(
  ({ title, description, checked, onChange }) => (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      onClick={() => {
        haptics.light();
        onChange(!checked);
      }}
      className="w-full min-h-[56px] px-4 py-3 flex items-center justify-between gap-4 text-left hover:bg-[#1F1B18]/[0.025] dark:hover:bg-[#F4EEE6]/[0.045] transition-colors"
    >
      <div className="min-w-0 flex-1">
        <p className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">{title}</p>
        <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 leading-snug">
          {description}
        </p>
      </div>
      <span
        className={`w-12 h-7 rounded-full p-1 transition-colors duration-150 shrink-0 flex items-center justify-start ${
          checked ? 'clay-btn-teal' : 'clay-switch-off'
        }`}
      >
        <motion.span
          initial={false}
          animate={{ x: checked ? 20 : 0 }}
          transition={SPRING_SNAPPY}
          className="w-5 h-5 rounded-full bg-[#FFFDF9] dark:bg-[#F4EEE6] shadow-[0_1px_3px_rgba(31,27,24,0.28)] transform-gpu"
        />
      </span>
    </button>
  )
);
ClayToggleRow.displayName = 'ClayToggleRow';

export const AutonomousCommunicationSheet: React.FC<AutonomousCommunicationSheetProps> = ({
  isOpen,
  onClose,
  onBackToSettings,
  onSpeakText,
}) => {
  const [state, setState] = useState<AutoPilotConfigState | null>(null);
  const [nameInput, setNameInput] = useState('');
  const [honorificInput, setHonorificInput] = useState('Sir');
  const [assistantInput, setAssistantInput] = useState('JARVIS');
  const [activeTab, setActiveTab] = useState<SectionTab>('controls');
  const [greetingPreviewLang, setGreetingPreviewLang] = useState('hi-IN');
  const identityInitializedRef = useRef(false);
  const [contactMemories, setContactMemories] = useState<ContactLanguageMemoryItem[]>([]);
  const [playingRecordingId, setPlayingRecordingId] = useState<number | null>(null);
  const [expandedTranscriptIds, setExpandedTranscriptIds] = useState<Record<number, boolean>>({});
  const [playbackNotice, setPlaybackNotice] = useState<string | null>(null);
  const [messagesFeed, setMessagesFeed] = useState<AutonomousMessageEventItem[]>([]);
  const [listenerConnected, setListenerConnected] = useState<boolean>(false);
  const [draftEdits, setDraftEdits] = useState<Record<string, string>>({});
  const [draftBusyKey, setDraftBusyKey] = useState<string | null>(null);
  const [draftNotice, setDraftNotice] = useState<string | null>(null);
  const [voiceTestBusy, setVoiceTestBusy] = useState(false);
  const [voiceTestResult, setVoiceTestResult] = useState<CallVoiceSelfTestResult | null>(null);
  const inlineAudioRef = useRef<HTMLAudioElement | null>(null);
  const inlineAudioUrlRef = useRef<string | null>(null);

  const nativeAndroid = isNativeApp();

  const stopInlineRecordingPlayback = useCallback(() => {
    if (inlineAudioRef.current) {
      try {
        inlineAudioRef.current.onended = null;
        inlineAudioRef.current.onerror = null;
        inlineAudioRef.current.pause();
        inlineAudioRef.current.src = '';
      } catch {
        // ignore
      }
      inlineAudioRef.current = null;
    }
    if (inlineAudioUrlRef.current) {
      try {
        URL.revokeObjectURL(inlineAudioUrlRef.current);
      } catch {
        // ignore
      }
      inlineAudioUrlRef.current = null;
    }
    setPlayingRecordingId(null);
  }, []);

  const refreshState = useCallback(async () => {
    const [loaded, feedRes] = await Promise.all([
      loadAutoPilotState(),
      getAutonomousMessagesFeed(),
    ]);
    setState(loaded);
    setMessagesFeed(feedRes.messages);
    setListenerConnected(feedRes.listenerConnected);
    if (!identityInitializedRef.current) {
      setNameInput(loaded.userName || '');
      setHonorificInput(loaded.userHonorific || 'None');
      setAssistantInput(loaded.assistantName || 'JARVIS');
      identityInitializedRef.current = true;
    }
    setContactMemories(loadContactLanguageMemories());
  }, []);

  useEffect(() => {
    if (!isOpen) {
      stopInlineRecordingPlayback();
      return;
    }
    void refreshState();
    const unsubEnded = subscribeNativeCallEnded(() => {
      void refreshState();
    });
    const unsubMsgs = subscribeAutonomousMessages((incomingItem) => {
      setMessagesFeed((prev) => {
        const filtered = prev.filter(
          (m) => !(m.key === incomingItem.key && m.timestampMs === incomingItem.timestampMs)
        );
        return [incomingItem, ...filtered].slice(0, 40);
      });
    });
    const timer = window.setInterval(() => {
      if (typeof document !== 'undefined' && document.visibilityState === 'hidden') {
        return;
      }
      void refreshState();
    }, 4000);
    const onVisibilityChange = () => {
      if (document.visibilityState === 'visible') {
        void refreshState();
      }
    };
    const onWindowFocus = () => {
      void refreshState();
    };
    document.addEventListener('visibilitychange', onVisibilityChange);
    window.addEventListener('focus', onWindowFocus);
    return () => {
      unsubEnded();
      unsubMsgs();
      window.clearInterval(timer);
      document.removeEventListener('visibilitychange', onVisibilityChange);
      window.removeEventListener('focus', onWindowFocus);
    };
  }, [isOpen, refreshState, stopInlineRecordingPlayback]);

  useEffect(() => () => stopInlineRecordingPlayback(), [stopInlineRecordingPlayback]);

  const handleIdentitySave = async (
    nextName: string,
    nextHon: string,
    nextAssistant: string
  ) => {
    const cleanHon = nextHon === 'None' ? '' : nextHon;
    const updated = await saveAutoPilotConfig({
      userName: nextName,
      userHonorific: cleanHon,
      assistantName: nextAssistant,
    });
    setState(updated);
  };

  const handleToggleMessaging = async (enabled: boolean) => {
    const updated = await saveAutoPilotConfig({ autoPilotEnabled: enabled });
    setState(updated);
  };

  const handleToggleCallAssistant = async (enabled: boolean) => {
    const updated = await saveAutoPilotConfig({ callAssistantEnabled: enabled });
    setState(updated);
  };

  const handleMessagingModeChange = async (
    mode: 'ask_before_replying' | 'full_autonomous'
  ) => {
    const updated = await saveAutoPilotConfig({ messagingMode: mode });
    setState(updated);
  };

  const handlePickupDelayChange = async (seconds: number) => {
    const clamped = Math.max(5, Math.min(25, Math.round(seconds)));
    const updated = await saveAutoPilotConfig({ pickupDelaySeconds: clamped });
    setState(updated);
  };

  const handleToggleAppWhitelist = async (pkg: string) => {
    if (!state) return;
    const exists = state.whitelistedPackages.includes(pkg);
    const nextList = exists
      ? state.whitelistedPackages.filter((item) => item !== pkg)
      : [...state.whitelistedPackages, pkg];
    const updated = await saveAutoPilotConfig({ whitelistedPackages: nextList });
    setState(updated);
  };

  const handleVoiceOverrideToggle = async (activate: boolean) => {
    const res = await evaluateVoiceOverrideCommand({
      active: activate,
      reason: activate
        ? 'Activated from Autonomous Communication settings'
        : 'Deactivated from Autonomous Communication settings',
    });
    setState(res.config);
    if (res.spokenConfirmation && onSpeakText) {
      onSpeakText(res.spokenConfirmation);
    }
  };

  const handlePlaybackCommand = async (action: string, recordingId?: number) => {
    haptics.light();
    if (action === 'pause' || action === 'delete') {
      stopInlineRecordingPlayback();
    }
    await controlCallRecordingPlayback(action, recordingId);
    await refreshState();
  };

  const handleTogglePlayRecording = async (rec: CallRecordingBriefingItem) => {
    haptics.light();
    setPlaybackNotice(null);
    if (playingRecordingId === rec.id) {
      stopInlineRecordingPlayback();
      await controlCallRecordingPlayback('pause', rec.id);
      return;
    }
    stopInlineRecordingPlayback();

    if (nativeAndroid) {
      const audioRes = await fetchCallRecordingAudioData(rec.id, rec.filePath);
      if (audioRes.ok && audioRes.audioBase64) {
        try {
          const bin = atob(audioRes.audioBase64);
          const bytes = new Uint8Array(bin.length);
          for (let i = 0; i < bin.length; i += 1) {
            bytes[i] = bin.charCodeAt(i);
          }
          const blob = new Blob([bytes], { type: audioRes.mimeType || 'audio/wav' });
          const url = URL.createObjectURL(blob);
          inlineAudioUrlRef.current = url;
          const audio = new Audio(url);
          inlineAudioRef.current = audio;
          setPlayingRecordingId(rec.id);
          audio.onended = () => {
            stopInlineRecordingPlayback();
          };
          audio.onerror = () => {
            stopInlineRecordingPlayback();
            void controlCallRecordingPlayback('play', rec.id);
          };
          await audio.play();
          void controlCallRecordingPlayback('mark_briefed', rec.id).then(() => refreshState());
          return;
        } catch {
          stopInlineRecordingPlayback();
        }
      }
    }

    await controlCallRecordingPlayback('play', rec.id);
    if (!nativeAndroid) {
      setPlaybackNotice('Native call audio files are stored on the Android device.');
    }
    await refreshState();
  };

  const toggleTranscriptExpanded = (recId: number) => {
    haptics.light();
    setExpandedTranscriptIds((prev) => ({ ...prev, [recId]: !prev[recId] }));
  };

  const handleApproveDraft = async (item: AutonomousMessageEventItem) => {
    haptics.medium();
    setDraftBusyKey(item.key);
    setDraftNotice(null);
    const edited = (draftEdits[item.key] ?? item.generatedReply).trim();
    const res = await sendAutonomousMessageDraft(item.key, edited);
    setDraftBusyKey(null);
    if (!res.success) {
      setDraftNotice(res.message);
    } else {
      setDraftEdits((prev) => {
        const next = { ...prev };
        delete next[item.key];
        return next;
      });
    }
    await refreshState();
  };

  const handleDismissDraft = async (item: AutonomousMessageEventItem) => {
    haptics.light();
    setDraftBusyKey(item.key);
    await dismissAutonomousMessageDraft(item.key);
    setDraftBusyKey(null);
    await refreshState();
  };

  const unbriefedCount = state?.briefing?.unbriefedCount || 0;
  const recentCalls = state?.briefing?.recentCalls || [];
  const pendingDrafts = useMemo(
    () => messagesFeed.filter((m) => m.status === 'queued_draft'),
    [messagesFeed]
  );
  const messageHistory = useMemo(
    () => messagesFeed.filter((m) => m.status !== 'queued_draft'),
    [messagesFeed]
  );
  const isOverrideOn = Boolean(state?.voiceOverrideActive);
  const pickupDelaySeconds = state?.pickupDelaySeconds ?? 12;
  const delaySliderPct = `${((pickupDelaySeconds - 5) / 20) * 100}%`;
  const enabledAppCount = state?.whitelistedPackages?.length ?? 0;

  const tabOptions = useMemo<ReadonlyArray<ClaySegmentOption<SectionTab>>>(
    () => [
      { value: 'controls', label: 'Rules', icon: <Sliders size={12} /> },
      {
        value: 'messages',
        label: 'Msgs',
        icon: <MessageSquare size={12} />,
        badge: pendingDrafts.length > 0 ? String(pendingDrafts.length) : undefined,
      },
      {
        value: 'calls',
        label: 'Calls',
        icon: <Volume2 size={12} />,
        badge: unbriefedCount > 0 ? String(unbriefedCount) : undefined,
      },
      { value: 'identity', label: 'Profile', icon: <User size={12} /> },
      { value: 'permissions', label: 'Device', icon: <ShieldCheck size={12} /> },
    ],
    [unbriefedCount, pendingDrafts.length]
  );

  const liveGreetingPreview = buildPersonalizedCallGreeting(
    nameInput.trim() || 'User',
    honorificInput === 'None' ? '' : honorificInput,
    assistantInput.trim() || 'JARVIS',
    greetingPreviewLang
  );

  const headerBackButton = onBackToSettings ? (
    <button
      type="button"
      onClick={() => {
        haptics.light();
        onBackToSettings();
      }}
      aria-label="Back to Settings"
      className="min-h-[44px] px-3 rounded-2xl clay-btn-soft flex items-center gap-1.5 text-xs font-semibold text-[#5A5148] dark:text-[#C9BEB0]"
    >
      <ArrowLeft size={15} />
      <span>Settings</span>
    </button>
  ) : undefined;

  return (
    <MobileBottomSheet
      isOpen={isOpen}
      onClose={onClose}
      title="Autonomous Communication"
      subtitle="Voice calls, messaging replies & regional language adaptation"
      headerAction={headerBackButton}
      maxHeightClass="max-h-[88dvh]"
    >
      <div className="space-y-4 pb-2">
        {/* Active Voice Override Banner */}
        <AnimatePresence initial={false}>
          {isOverrideOn && (
            <motion.div
              initial={{ opacity: 0, y: -6 }}
              animate={{ opacity: 1, y: 0 }}
              exit={{ opacity: 0, y: -6 }}
              transition={{ duration: 0.2, ease: EASE_OUT_EXPO }}
              className="rounded-3xl clay-card p-4 border border-[#DC5537]/30 dark:border-[#F07A5B]/35 flex items-center justify-between gap-3"
            >
              <div className="min-w-0 flex-1">
                <p className="text-xs font-semibold text-[#C94B30] dark:text-[#F5A087]">
                  Voice Override Active
                </p>
                <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 leading-snug">
                  {state?.voiceOverrideReason ||
                    'Handling incoming calls and messages autonomously.'}
                </p>
              </div>
              <button
                type="button"
                onClick={() => {
                  haptics.medium();
                  void handleVoiceOverrideToggle(false);
                }}
                className="min-h-[38px] px-3.5 rounded-xl clay-btn-primary text-xs font-semibold whitespace-nowrap shrink-0"
              >
                Turn Off
              </button>
            </motion.div>
          )}
        </AnimatePresence>

        {/* Unbriefed Recordings Alert */}
        {unbriefedCount > 0 && state?.briefing?.proactivePromptText && (
          <div className="rounded-3xl clay-card p-4 border border-[#2C6769]/25 dark:border-[#63BEB9]/30 space-y-2.5">
            <div className="flex items-center justify-between gap-2">
              <p className="text-xs font-semibold text-[#2C6769] dark:text-[#63BEB9]">
                {unbriefedCount} New Recorded Call{unbriefedCount > 1 ? 's' : ''}
              </p>
              <button
                type="button"
                onClick={() => void handlePlaybackCommand('play')}
                className="min-h-[34px] px-3 rounded-xl clay-btn-teal text-xs font-semibold inline-flex items-center gap-1.5 whitespace-nowrap shrink-0"
              >
                <Play size={12} />
                <span>Play</span>
              </button>
            </div>
            <p className="text-xs text-[#5E544B] dark:text-[#D4C9BC] leading-relaxed">
              {state.briefing.proactivePromptText}
            </p>
          </div>
        )}

        {/* Sculpted Clay Segmented Navigation */}
        <ClaySegmentedControl
          value={activeTab}
          options={tabOptions}
          onChange={setActiveTab}
          ariaLabel="Autonomous Communication sections"
          accent="teal"
          size="sm"
        />

        {/* TAB 1: CONTROLS */}
        {activeTab === 'controls' && (
          <div className="space-y-5">
            {/* Autonomous Rules & Toggles */}
            <section className="space-y-2">
              <SectionLabel>Automation Rules</SectionLabel>
              <div className="rounded-3xl clay-card divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.08] overflow-hidden">
                <ClayToggleRow
                  title="Voice Override Mode"
                  description="Immediately handle all calls and messages autonomously, overriding individual toggles"
                  checked={isOverrideOn}
                  onChange={(val) => void handleVoiceOverrideToggle(val)}
                />

                <div>
                  <ClayToggleRow
                    title="Autonomous Messaging"
                    description="Monitor incoming chat notifications and compose context-aware replies"
                    checked={Boolean(state?.autoPilotEnabled)}
                    onChange={(val) => void handleToggleMessaging(val)}
                  />
                  <div className="px-4 pb-3.5 pt-0.5">
                    <ClaySegmentedControl
                      value={state?.messagingMode || 'ask_before_replying'}
                      options={[
                        { value: 'ask_before_replying', label: 'Ask Before Replying' },
                        { value: 'full_autonomous', label: 'Full Auto-Reply' },
                      ]}
                      onChange={(mode) => void handleMessagingModeChange(mode)}
                      ariaLabel="Autonomous messaging reply mode"
                      accent="teal"
                      size="sm"
                    />
                  </div>
                </div>

                <div>
                  <ClayToggleRow
                    title="Autonomous Incoming Calls"
                    description="Answer missed calls automatically and capture a spoken summary"
                    checked={Boolean(state?.callAssistantEnabled)}
                    onChange={(val) => void handleToggleCallAssistant(val)}
                  />
                  <div className="px-4 pb-4 pt-0.5">
                    <div className="rounded-2xl clay-inset px-3.5 py-3 space-y-2.5">
                      <div className="flex items-center justify-between gap-2">
                        <span className="text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]">
                          Auto-Answer Ring Delay
                        </span>
                        <span className="text-[11px] font-mono tabular-nums font-semibold px-2 py-0.5 rounded-lg bg-[#2C6769]/12 dark:bg-[#63BEB9]/16 text-[#2C6769] dark:text-[#63BEB9]">
                          {pickupDelaySeconds}s
                        </span>
                      </div>

                      <div className="py-1 flex items-center">
                        <input
                          type="range"
                          min={5}
                          max={25}
                          step={1}
                          value={pickupDelaySeconds}
                          aria-label="Auto-answer ring delay in seconds"
                          style={
                            {
                              '--slider-pct': delaySliderPct,
                            } as React.CSSProperties
                          }
                          onChange={(e) => void handlePickupDelayChange(Number(e.target.value))}
                          className="clay-slider"
                        />
                      </div>

                      <div className="grid grid-cols-3 gap-1.5">
                        {RING_DELAY_PRESETS.map((preset) => {
                          const isSelected = pickupDelaySeconds === preset.value;
                          return (
                            <button
                              key={preset.value}
                              type="button"
                              onClick={() => {
                                haptics.light();
                                void handlePickupDelayChange(preset.value);
                              }}
                              className={`min-h-[40px] rounded-xl text-xs font-mono tabular-nums font-semibold transition-colors ${
                                isSelected
                                  ? 'clay-btn-teal'
                                  : 'clay-btn-soft text-[#5E544B] dark:text-[#C9BEB0]'
                              }`}
                            >
                              {preset.label}
                            </button>
                          );
                        })}
                      </div>
                    </div>
                  </div>
                </div>
              </div>
            </section>

            {/* Monitored Messaging Apps */}
            <section className="space-y-2">
              <div className="flex items-center justify-between px-1.5">
                <p className="text-[11px] font-semibold uppercase tracking-wider text-[#7A7066] dark:text-[#9A8E80]">
                  Monitored Messaging Apps
                </p>
                <span className="text-[11px] font-mono tabular-nums font-semibold text-[#2C6769] dark:text-[#63BEB9]">
                  {enabledAppCount} active
                </span>
              </div>
              <div className="rounded-3xl clay-card divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.08] overflow-hidden">
                {SUPPORTED_CHAT_APPS.map((app) => {
                  const checked = Boolean(state?.whitelistedPackages.includes(app.pkg));
                  return (
                    <button
                      key={app.pkg}
                      type="button"
                      role="switch"
                      aria-checked={checked}
                      onClick={() => {
                        haptics.light();
                        void handleToggleAppWhitelist(app.pkg);
                      }}
                      className="w-full min-h-[52px] px-4 py-2.5 flex items-center justify-between gap-3 text-left hover:bg-[#1F1B18]/[0.025] dark:hover:bg-[#F4EEE6]/[0.045] transition-colors"
                    >
                      <span className="text-sm font-medium text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                        {app.label}
                      </span>
                      <span
                        className={`w-12 h-7 rounded-full p-1 transition-colors duration-150 shrink-0 flex items-center justify-start ${
                          checked ? 'clay-btn-teal' : 'clay-switch-off'
                        }`}
                      >
                        <motion.span
                          initial={false}
                          animate={{ x: checked ? 20 : 0 }}
                          transition={SPRING_SNAPPY}
                          className="w-5 h-5 rounded-full bg-[#FFFDF9] dark:bg-[#F4EEE6] shadow-[0_1px_3px_rgba(31,27,24,0.28)] transform-gpu"
                        />
                      </span>
                    </button>
                  );
                })}
              </div>
            </section>
          </div>
        )}

        {/* TAB 2: MESSAGES & DRAFTS */}
        {activeTab === 'messages' && (
          <div className="space-y-5">
            {draftNotice && (
              <p className="text-xs text-[#C94B30] dark:text-[#F5A087] px-1.5">{draftNotice}</p>
            )}

            {pendingDrafts.length > 0 && (
              <section className="space-y-2">
                <div className="flex items-center justify-between px-1.5">
                  <SectionLabel>Pending Drafts ({pendingDrafts.length})</SectionLabel>
                  <span className="text-[11px] text-[#5E544B] dark:text-[#C9BEB0]">
                    Roman Hinglish / Benglish / English
                  </span>
                </div>
                <div className="space-y-3">
                  {pendingDrafts.map((item) => {
                    const replyValue = draftEdits[item.key] ?? item.generatedReply;
                    const isBusy = draftBusyKey === item.key;
                    return (
                      <div
                        key={`${item.key}-${item.timestampMs}`}
                        className="rounded-3xl clay-card p-4 space-y-3 border border-[#2C6769]/20 dark:border-[#63BEB9]/25"
                      >
                        <div className="space-y-1">
                          <div className="flex items-center justify-between gap-2">
                            <span className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                              {item.senderName}
                            </span>
                            <span className="text-[11px] font-medium text-[#2C6769] dark:text-[#63BEB9] shrink-0">
                              {item.appLabel}
                            </span>
                          </div>
                          <p className="text-[11px] font-mono tabular-nums text-[#6B6259] dark:text-[#A89C8E]">
                            {item.language} · {item.relationship} · {item.urgency}
                            {item.intent ? ` · ${item.intent}` : ''}
                          </p>
                        </div>

                        <div className="rounded-2xl clay-inset px-3.5 py-2.5">
                          <p className="text-xs text-[#3A342E] dark:text-[#DED4C8] leading-relaxed whitespace-pre-line">
                            {item.messageText}
                          </p>
                        </div>

                        <div className="space-y-1.5">
                          <label
                            htmlFor={`draft-reply-${item.key}`}
                            className="text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]"
                          >
                            JARVIS Analyzed Reply Draft
                          </label>
                          <textarea
                            id={`draft-reply-${item.key}`}
                            rows={2}
                            value={replyValue}
                            onChange={(e) =>
                              setDraftEdits((prev) => ({ ...prev, [item.key]: e.target.value }))
                            }
                            className="w-full px-3.5 py-2.5 rounded-2xl text-xs sm:text-sm clay-input resize-none leading-relaxed"
                          />
                        </div>

                        <div className="flex items-center gap-2">
                          <button
                            type="button"
                            disabled={isBusy || !replyValue.trim()}
                            onClick={() => void handleApproveDraft(item)}
                            className="flex-1 min-h-[44px] px-3.5 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-1.5 disabled:opacity-45"
                          >
                            <Send size={13} />
                            <span>{isBusy ? 'Sending...' : 'Approve & Send'}</span>
                          </button>
                          <button
                            type="button"
                            disabled={isBusy}
                            onClick={() => void handleDismissDraft(item)}
                            aria-label="Dismiss reply draft"
                            className="min-h-[44px] px-3.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#5E544B] dark:text-[#C9BEB0] inline-flex items-center justify-center gap-1"
                          >
                            <X size={13} />
                            <span>Dismiss</span>
                          </button>
                        </div>
                      </div>
                    );
                  })}
                </div>
              </section>
            )}

            <section className="space-y-2">
              <div className="flex items-center justify-between px-1.5">
                <SectionLabel>Smart Messaging Activity</SectionLabel>
                {nativeAndroid && (
                  <span className="text-[11px] text-[#5E544B] dark:text-[#C9BEB0]">
                    {listenerConnected ? 'Monitor Ready' : 'Grant Notification Access'}
                  </span>
                )}
              </div>

              {messageHistory.length === 0 && pendingDrafts.length === 0 ? (
                <ClayEmptyState
                  icon={<MessageSquare size={20} />}
                  title="No autonomous message activity yet"
                  description="Incoming messages across WhatsApp, Instagram, Facebook, Messenger, Telegram, and SMS will be analyzed here in Romanized Hinglish, Benglish, or English—with groups, OTPs, and promos automatically skipped."
                  accent="teal"
                />
              ) : messageHistory.length === 0 ? null : (
                <div className="space-y-3">
                  {messageHistory.map((item) => {
                    const statusText =
                      item.status === 'auto_sent'
                        ? 'Auto-Replied'
                        : item.status === 'approved_sent'
                          ? 'Approved & Sent'
                          : item.status === 'skipped'
                            ? 'Skipped'
                            : 'Received';
                    return (
                      <div
                        key={`${item.key}-${item.timestampMs}`}
                        className="rounded-3xl clay-card p-4 space-y-2"
                      >
                        <div className="flex items-start justify-between gap-2">
                          <div className="min-w-0">
                            <p className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                              {item.senderName}
                            </p>
                            <p className="text-[11px] font-mono tabular-nums text-[#6B6259] dark:text-[#A89C8E]">
                              {item.appLabel} · {item.language} · {item.relationship} ·{' '}
                              <span
                                className={
                                  item.status === 'auto_sent' || item.status === 'approved_sent'
                                    ? 'text-[#2C6769] dark:text-[#63BEB9] font-semibold'
                                    : ''
                                }
                              >
                                {statusText}
                              </span>
                            </p>
                          </div>
                          <span className="text-[11px] font-mono tabular-nums text-[#7A7066] dark:text-[#9A8E80] shrink-0">
                            {new Date(item.timestampMs).toLocaleTimeString([], {
                              hour: '2-digit',
                              minute: '2-digit',
                            })}
                          </span>
                        </div>

                        <p className="text-xs text-[#5E544B] dark:text-[#D4C9BC] leading-relaxed whitespace-pre-line">
                          {item.messageText}
                        </p>

                        {item.generatedReply ? (
                          <div className="rounded-2xl clay-inset px-3.5 py-2.5 space-y-0.5">
                            <p className="text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9]">
                              {assistantInput || 'JARVIS'} Reply
                            </p>
                            <p className="text-xs text-[#1F1B18] dark:text-[#F4EEE6] leading-relaxed">
                              {item.generatedReply}
                            </p>
                          </div>
                        ) : item.skipReason ? (
                          <p className="text-[11px] text-[#7A7066] dark:text-[#9A8E80]">
                            {item.skipReason}
                          </p>
                        ) : null}
                      </div>
                    );
                  })}
                </div>
              )}
            </section>
          </div>
        )}

        {/* TAB 3: CALLS & RECORDINGS */}
        {activeTab === 'calls' && (
          <div className="space-y-5">
            {recentCalls.length > 0 && (
              <section className="space-y-2">
                <SectionLabel>Audio Playback</SectionLabel>
                <div className="rounded-3xl clay-card p-4 space-y-3">
                  <div className="flex items-center justify-between gap-2">
                    <div>
                      <h3 className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                        Call Recordings
                      </h3>
                      <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5">
                        {recentCalls.length} saved recording{recentCalls.length > 1 ? 's' : ''}
                      </p>
                    </div>
                  </div>
                  <div className="grid grid-cols-4 gap-2">
                    <button
                      type="button"
                      onClick={() => void handlePlaybackCommand('play')}
                      className="min-h-[44px] px-2.5 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-1.5"
                    >
                      <Play size={13} />
                      <span>Play</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => void handlePlaybackCommand('pause')}
                      className="min-h-[44px] px-2.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-1.5"
                    >
                      <Pause size={13} />
                      <span>Pause</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => void handlePlaybackCommand('replay')}
                      className="min-h-[44px] px-2.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-1.5"
                    >
                      <RotateCcw size={13} />
                      <span>Replay</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => void handlePlaybackCommand('next')}
                      className="min-h-[44px] px-2.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-1.5"
                    >
                      <SkipForward size={13} />
                      <span>Next</span>
                    </button>
                  </div>
                </div>
              </section>
            )}

            {contactMemories.length > 0 && (
              <section className="space-y-2">
                <div className="flex items-center justify-between px-1.5">
                  <p className="text-[11px] font-semibold uppercase tracking-wider text-[#7A7066] dark:text-[#9A8E80]">
                    Learned Contact Languages
                  </p>
                  <span className="text-[11px] font-mono tabular-nums font-semibold text-[#2C6769] dark:text-[#63BEB9]">
                    {contactMemories.length} saved
                  </span>
                </div>
                <div className="rounded-3xl clay-card divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.08] overflow-hidden">
                  {contactMemories.slice(0, 6).map((mem) => (
                    <div
                      key={mem.normalizedNumber}
                      className="px-4 py-3 flex items-center justify-between gap-3 text-xs"
                    >
                      <div className="min-w-0">
                        <p className="font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                          {mem.contactName || mem.normalizedNumber}
                        </p>
                        <p className="text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate">
                          {mem.telecomCircle}
                        </p>
                      </div>
                      <span className="font-mono text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9] shrink-0">
                        {mem.preferredLanguage} · SIM {mem.lastUsedSimSlot}
                      </span>
                    </div>
                  ))}
                </div>
              </section>
            )}

            <section className="space-y-2">
              <SectionLabel>Call History</SectionLabel>
              {playbackNotice && (
                <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] px-1.5">
                  {playbackNotice}
                </p>
              )}
              {recentCalls.length === 0 ? (
                <ClayEmptyState
                  icon={<PhoneCall size={20} />}
                  title="No autonomous calls recorded yet"
                  description="Completed incoming and outgoing autonomous calls will appear here with recordings and action items."
                  accent="teal"
                />
              ) : (
                <div className="space-y-3">
                  {recentCalls.map((rec) => {
                    const isPlayingThis = playingRecordingId === rec.id;
                    const transcriptList = Array.isArray(rec.transcript) ? rec.transcript : [];
                    const isTranscriptOpen = Boolean(expandedTranscriptIds[rec.id]);
                    return (
                      <div key={rec.id} className="rounded-3xl clay-card p-4 space-y-2.5">
                        <div className="flex items-start justify-between gap-3">
                          <div className="min-w-0 space-y-0.5">
                            <div className="flex items-center gap-2 flex-wrap">
                              <span className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                                {rec.callerName || rec.phoneNumber}
                              </span>
                              <span className="text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9]">
                                {rec.direction === 'OUTBOUND' ? 'Outgoing' : 'Incoming'}
                              </span>
                              <span className="text-[11px] font-mono tabular-nums text-[#5E544B] dark:text-[#C9BEB0]">
                                · {rec.durationSeconds}s
                              </span>
                              {!rec.isBriefed && (
                                <span className="text-[11px] font-semibold text-[#C94B30] dark:text-[#F5A087]">
                                  · New
                                </span>
                              )}
                            </div>
                            <p className="text-xs font-mono tabular-nums text-[#5E544B] dark:text-[#C9BEB0]">
                              {rec.phoneNumber} · {rec.telecomCircle || 'Regional'} ·{' '}
                              {rec.detectedLanguage} · SIM {rec.simSlot}
                            </p>
                          </div>

                          <div className="flex items-center gap-2 shrink-0">
                            <button
                              type="button"
                              onClick={() => void handleTogglePlayRecording(rec)}
                              aria-label={isPlayingThis ? 'Pause call recording' : 'Play call recording'}
                              className="w-11 h-11 rounded-xl clay-btn-teal flex items-center justify-center"
                            >
                              {isPlayingThis ? <Pause size={15} /> : <Play size={15} />}
                            </button>
                            <button
                              type="button"
                              onClick={() => void handlePlaybackCommand('delete', rec.id)}
                              aria-label="Delete call recording"
                              className="w-11 h-11 rounded-xl clay-btn-soft flex items-center justify-center text-[#5E544B] hover:text-[#CA3838] dark:text-[#C9BEB0] dark:hover:text-[#F58585]"
                            >
                              <Trash2 size={15} />
                            </button>
                          </div>
                        </div>

                        {rec.summaryText && (
                          <p className="text-xs text-[#3A342E] dark:text-[#DED4C8] leading-relaxed">
                            {rec.summaryText}
                          </p>
                        )}

                        {Array.isArray(rec.actionItems) && rec.actionItems.length > 0 && (
                          <div className="rounded-2xl clay-inset p-3 space-y-1.5">
                            <div className="flex items-center gap-1.5 text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9]">
                              <ListChecks size={13} />
                              <span>Action Items</span>
                            </div>
                            <ul className="space-y-1 pl-4 list-disc text-xs text-[#5E544B] dark:text-[#D4C9BC]">
                              {rec.actionItems.map((item, idx) => (
                                <li key={idx}>{item}</li>
                              ))}
                            </ul>
                          </div>
                        )}

                        {transcriptList.length > 0 && (
                          <div className="space-y-2">
                            <button
                              type="button"
                              onClick={() => toggleTranscriptExpanded(rec.id)}
                              className="min-h-[34px] px-3 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9]"
                            >
                              {isTranscriptOpen
                                ? `Hide Transcript (${transcriptList.length})`
                                : `View Transcript (${transcriptList.length})`}
                            </button>
                            {isTranscriptOpen && (
                              <div className="rounded-2xl clay-inset p-3 space-y-2 max-h-52 overflow-y-auto custom-scrollbar">
                                {transcriptList.map((turn, tIdx) => (
                                  <div key={`${turn.timestampMs}-${tIdx}`} className="text-xs leading-relaxed">
                                    <span
                                      className={`font-semibold mr-1.5 ${
                                        turn.speaker === 'JARVIS'
                                          ? 'text-[#2C6769] dark:text-[#63BEB9]'
                                          : 'text-[#C94B30] dark:text-[#F07A5B]'
                                      }`}
                                    >
                                      {turn.speaker === 'JARVIS'
                                        ? assistantInput || 'JARVIS'
                                        : rec.callerName || 'Caller'}:
                                    </span>
                                    <span className="text-[#3A342E] dark:text-[#DED4C8]">
                                      {turn.text}
                                    </span>
                                  </div>
                                ))}
                              </div>
                            )}
                          </div>
                        )}
                      </div>
                    );
                  })}
                </div>
              )}
            </section>
          </div>
        )}

        {/* TAB 3: IDENTITY */}
        {activeTab === 'identity' && (
          <div className="space-y-5">
            <section className="space-y-2">
              <SectionLabel>Personalization</SectionLabel>
              <div className="rounded-3xl clay-card p-4 space-y-4">
                <div className="space-y-1.5">
                  <label
                    htmlFor="auto-identity-name"
                    className="text-xs font-semibold text-[#5E544B] dark:text-[#C9BEB0]"
                  >
                    Your Name
                  </label>
                  <input
                    id="auto-identity-name"
                    type="text"
                    value={nameInput}
                    onChange={(e) => {
                      const next = e.target.value;
                      setNameInput(next);
                      void handleIdentitySave(next, honorificInput, assistantInput);
                    }}
                    placeholder="Enter your name"
                    className="w-full min-h-[44px] px-3.5 py-2 rounded-2xl text-sm clay-input"
                  />
                </div>

                <div className="space-y-1.5">
                  <span className="text-xs font-semibold text-[#5E544B] dark:text-[#C9BEB0] block">
                    Preferred Honorific
                  </span>
                  <div className="grid grid-cols-5 gap-1.5">
                    {HONORIFIC_OPTIONS.map((hon) => {
                      const selected =
                        honorificInput.toLowerCase() === hon.toLowerCase() ||
                        (hon === 'None' && !honorificInput);
                      return (
                        <button
                          key={hon}
                          type="button"
                          aria-pressed={selected}
                          onClick={() => {
                            haptics.light();
                            setHonorificInput(hon);
                            void handleIdentitySave(nameInput, hon, assistantInput);
                          }}
                          className={`min-h-[40px] px-2 rounded-xl text-xs font-semibold transition-colors ${
                            selected
                              ? 'clay-btn-teal text-white'
                              : 'clay-btn-soft text-[#4E463F] dark:text-[#D4C9BC]'
                          }`}
                        >
                          {hon}
                        </button>
                      );
                    })}
                  </div>
                </div>

                <div className="space-y-1.5">
                  <label
                    htmlFor="auto-identity-assistant"
                    className="text-xs font-semibold text-[#5E544B] dark:text-[#C9BEB0]"
                  >
                    Assistant Name
                  </label>
                  <input
                    id="auto-identity-assistant"
                    type="text"
                    value={assistantInput}
                    onChange={(e) => {
                      const next = e.target.value;
                      setAssistantInput(next);
                      void handleIdentitySave(nameInput, honorificInput, next);
                    }}
                    placeholder="Enter assistant name"
                    className="w-full min-h-[44px] px-3.5 py-2 rounded-2xl text-sm clay-input"
                  />
                </div>
              </div>
            </section>

            <section className="space-y-2">
              <SectionLabel>Call Opening Preview</SectionLabel>
              <div className="rounded-3xl clay-card p-4 space-y-3">
                <div className="flex items-center justify-between gap-3">
                  <div className="min-w-0 flex-1">
                    <ClaySelect
                      value={greetingPreviewLang}
                      options={GREETING_PREVIEW_LANGUAGES}
                      onChange={setGreetingPreviewLang}
                      ariaLabel="Preview greeting language"
                      variant="inset"
                      compact
                    />
                  </div>
                  {onSpeakText && (
                    <button
                      type="button"
                      onClick={() => {
                        haptics.light();
                        onSpeakText(liveGreetingPreview);
                      }}
                      className="min-h-[38px] px-3.5 rounded-xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center gap-1.5 whitespace-nowrap shrink-0"
                    >
                      <Mic size={13} className="text-[#2C6769] dark:text-[#63BEB9]" />
                      <span>Preview Voice</span>
                    </button>
                  )}
                </div>

                <div className="rounded-2xl clay-inset px-3.5 py-3">
                  <p className="text-xs sm:text-sm text-[#1F1B18] dark:text-[#F4EEE6] leading-relaxed">
                    &ldquo;{liveGreetingPreview}&rdquo;
                  </p>
                </div>

                <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] leading-relaxed">
                  Automatically adapts if the caller replies in a different language during the
                  call.
                </p>
              </div>
            </section>
          </div>
        )}

        {/* TAB 4: DEVICE PERMISSIONS */}
        {activeTab === 'permissions' && (
          <div className="space-y-4">
            {nativeAndroid ? (
              <>
                <section className="space-y-2">
                  <SectionLabel>Device Status</SectionLabel>
                  <div className="rounded-3xl clay-card p-4 flex items-start gap-3">
                    <div className="w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0 mt-0.5">
                      <ShieldCheck size={17} />
                    </div>
                    <div className="min-w-0 flex-1">
                      <h3 className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                        {state?.oem?.manufacturer || 'Android Device'}
                      </h3>
                      <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 leading-relaxed">
                        {state?.oem?.guidanceSummary ||
                          'Configure required Android permissions so autonomous calls and replies remain active in the background.'}
                      </p>
                    </div>
                  </div>
                </section>

                <section className="space-y-2">
                  <SectionLabel>Call Voice &amp; Speaker Check</SectionLabel>
                  <div className="rounded-3xl clay-card p-4 space-y-3">
                    <div className="space-y-0.5">
                      <h3 className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                        Verify Gemini Call Voice &amp; Speakerphone
                      </h3>
                      <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] leading-relaxed">
                        Plays a live Gemini voice line through your device speaker to verify API
                        connectivity and call audio routing before your next call.
                      </p>
                    </div>
                    <button
                      type="button"
                      disabled={voiceTestBusy}
                      onClick={() => {
                        haptics.medium();
                        setVoiceTestBusy(true);
                        void runCallVoiceSelfTest()
                          .then((res) => {
                            setVoiceTestResult(res);
                          })
                          .finally(() => {
                            setVoiceTestBusy(false);
                          });
                      }}
                      className="w-full min-h-[44px] px-4 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-2 disabled:opacity-50"
                    >
                      <Volume2 size={15} />
                      <span>{voiceTestBusy ? 'Testing Gemini Call Voice...' : 'Test Call Voice & Speaker'}</span>
                    </button>
                    {voiceTestResult && (
                      <div
                        className={`rounded-2xl px-3.5 py-2.5 text-xs leading-relaxed ${
                          voiceTestResult.ok
                            ? 'clay-inset text-[#2C6769] dark:text-[#63BEB9]'
                            : 'clay-inset border border-[#DC5537]/30 text-[#C94B30] dark:text-[#F5A087]'
                        }`}
                      >
                        <p className="font-semibold">{voiceTestResult.message}</p>
                        <p className="text-[11px] font-mono tabular-nums text-[#6B6259] dark:text-[#A89C8E] mt-1">
                          Voice: {voiceTestResult.voiceName} · API Key:{' '}
                          {voiceTestResult.hasCustomApiKey ? 'Custom' : 'Server'} · Default Phone:{' '}
                          {voiceTestResult.dialerRoleHeld ? 'ON' : 'Fallback'}
                        </p>
                      </div>
                    )}
                  </div>
                </section>

                <section className="space-y-2">
                  <SectionLabel>Required Permissions</SectionLabel>
                  <div className="rounded-3xl clay-card divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.08] overflow-hidden">
                    {(state?.oem?.checks || []).map((chk) => (
                      <div
                        key={chk.key}
                        className="px-4 py-3.5 flex items-center justify-between gap-3"
                      >
                        <div className="min-w-0 flex-1">
                          <p className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                            {chk.title}
                          </p>
                          <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 leading-snug">
                            {chk.description}
                          </p>
                        </div>
                        <button
                          type="button"
                          onClick={() => {
                            haptics.light();
                            void openOemPermissionScreen(chk.key).then(() => {
                              window.setTimeout(() => void refreshState(), 900);
                            });
                          }}
                          className={`min-h-[44px] px-3.5 rounded-xl text-xs font-semibold whitespace-nowrap shrink-0 ${
                            chk.granted
                              ? 'clay-btn-soft text-[#2C6769] dark:text-[#63BEB9]'
                              : 'clay-btn-primary'
                          }`}
                        >
                          {chk.granted ? 'Granted' : 'Configure'}
                        </button>
                      </div>
                    ))}
                  </div>
                </section>

                <button
                  type="button"
                  onClick={() => {
                    haptics.light();
                    void openNativeAutoPilotSettingsScreen();
                  }}
                  className="w-full min-h-[46px] px-4 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-2"
                >
                  <Sliders size={14} className="text-[#2C6769] dark:text-[#63BEB9]" />
                  <span>Open Native Android Controls</span>
                  <ExternalLink size={13} className="text-[#7A7066] dark:text-[#9A8E80]" />
                </button>
              </>
            ) : (
              <ClayEmptyState
                icon={<Smartphone size={20} />}
                title="Managed on the Android App"
                description="Phone call handling, audio capture, accessibility, and notification permissions are configured directly on your Android device."
                accent="teal"
              />
            )}
          </div>
        )}
      </div>
    </MobileBottomSheet>
  );
};

export default AutonomousCommunicationSheet;
