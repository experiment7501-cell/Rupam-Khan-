import React, { useState, useEffect, useCallback, useMemo, useRef } from 'react';
import { AnimatePresence, motion } from 'motion/react';
import {
  ShieldCheck,
  Trash2,
  Sliders,
  Mic,
  ExternalLink,
  User,
  Smartphone,
  ArrowLeft,
  MessageSquare,
  Send,
  X,
  Plus,
  Clock,
  Check,
  RefreshCw,
} from 'lucide-react';
import {
  loadAutoPilotState,
  saveAutoPilotConfig,
  evaluateVoiceOverrideCommand,
  openOemPermissionScreen,
  openNativeAutoPilotSettingsScreen,
  buildPersonalizedMessageGreeting,
  getAutonomousMessagesFeed,
  sendAutonomousMessageDraft,
  dismissAutonomousMessageDraft,
  clearAutoReplyHistory,
  subscribeAutonomousMessages,
  type AutoPilotConfigState,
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

type SectionTab = 'controls' | 'messages' | 'identity' | 'permissions';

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
  { value: 'hi-IN', label: 'Hinglish' },
  { value: 'bn-IN', label: 'Benglish' },
  { value: 'en-IN', label: 'English' },
  { value: 'ta-IN', label: 'Tamil' },
  { value: 'te-IN', label: 'Telugu' },
  { value: 'mr-IN', label: 'Marathi' },
  { value: 'gu-IN', label: 'Gujarati' },
  { value: 'kn-IN', label: 'Kannada' },
];

function formatHour24(hour: number): string {
  const safe = ((Math.round(hour) % 24) + 24) % 24;
  return `${safe < 10 ? '0' : ''}${safe}:00`;
}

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

interface HourStepperProps {
  label: string;
  hour24: number;
  onChange: (nextHour: number) => void;
}

const HourStepper: React.FC<HourStepperProps> = ({ label, hour24, onChange }) => (
  <div className="flex items-center gap-1.5">
    <span className="text-[11px] font-semibold text-[#6B6259] dark:text-[#A89C8E]">{label}</span>
    <button
      type="button"
      aria-label={`Decrease ${label} hour`}
      onClick={() => {
        haptics.light();
        onChange((hour24 + 23) % 24);
      }}
      className="w-7 h-7 rounded-lg clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center"
    >
      -
    </button>
    <span className="text-xs font-mono tabular-nums font-semibold text-[#1F1B18] dark:text-[#F4EEE6] min-w-[44px] text-center">
      {formatHour24(hour24)}
    </span>
    <button
      type="button"
      aria-label={`Increase ${label} hour`}
      onClick={() => {
        haptics.light();
        onChange((hour24 + 1) % 24);
      }}
      className="w-7 h-7 rounded-lg clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center"
    >
      +
    </button>
  </div>
);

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
  const [selfAliasInput, setSelfAliasInput] = useState('');
  const [customBusyInput, setCustomBusyInput] = useState('');
  const [busyNoteSaved, setBusyNoteSaved] = useState(false);
  const [activeTab, setActiveTab] = useState<SectionTab>('controls');
  const [greetingPreviewLang, setGreetingPreviewLang] = useState('hi-IN');
  const identityInitializedRef = useRef(false);
  const busyInitializedRef = useRef(false);
  const [messagesFeed, setMessagesFeed] = useState<AutonomousMessageEventItem[]>([]);
  const [listenerConnected, setListenerConnected] = useState<boolean>(false);
  const [draftEdits, setDraftEdits] = useState<Record<string, string>>({});
  const [draftBusyKey, setDraftBusyKey] = useState<string | null>(null);
  const [draftNotice, setDraftNotice] = useState<string | null>(null);

  const nativeAndroid = isNativeApp();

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
      setHonorificInput(loaded.userHonorific || (loaded.userName ? 'None' : 'Sir'));
      setAssistantInput(loaded.assistantName || 'JARVIS');
      identityInitializedRef.current = true;
    }
    if (!busyInitializedRef.current) {
      setCustomBusyInput(loaded.customBusyMessage || '');
      busyInitializedRef.current = true;
    }
  }, []);

  useEffect(() => {
    if (!isOpen) return;
    identityInitializedRef.current = false;
    busyInitializedRef.current = false;
    void refreshState();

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
    }, 4500);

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
      unsubMsgs();
      window.clearInterval(timer);
      document.removeEventListener('visibilitychange', onVisibilityChange);
      window.removeEventListener('focus', onWindowFocus);
    };
  }, [isOpen, refreshState]);

  const handleIdentitySave = async (
    nextName: string,
    nextHon: string,
    nextAssistant: string
  ) => {
    const cleanHon = nextHon === 'None' ? '' : nextHon;
    const updated = await saveAutoPilotConfig({
      userName: nextName.trim(),
      userHonorific: cleanHon,
      assistantName: nextAssistant.trim() || 'JARVIS',
    });
    setState(updated);
  };

  const handleAddSelfAlias = async (rawValue: string) => {
    const entries = rawValue
      .split(',')
      .map((s) => s.trim())
      .filter((s) => s.length >= 2);
    if (entries.length === 0) return;
    haptics.light();
    const current = state?.selfAliases || [];
    const seen = new Set(current.map((item) => item.toLowerCase()));
    const nextList = [...current];
    for (const entry of entries) {
      if (!seen.has(entry.toLowerCase())) {
        seen.add(entry.toLowerCase());
        nextList.push(entry);
      }
    }
    const updated = await saveAutoPilotConfig({ selfAliases: nextList });
    setState(updated);
    setSelfAliasInput('');
  };

  const handleRemoveSelfAlias = async (alias: string) => {
    if (!state) return;
    haptics.light();
    const nextList = (state.selfAliases || []).filter((item) => item !== alias);
    const updated = await saveAutoPilotConfig({ selfAliases: nextList });
    setState(updated);
  };

  const handleToggleMessaging = async (enabled: boolean) => {
    const updated = await saveAutoPilotConfig({ autoPilotEnabled: enabled });
    setState(updated);
  };

  const handleMessagingModeChange = async (
    mode: 'ask_before_replying' | 'full_autonomous'
  ) => {
    const updated = await saveAutoPilotConfig({ messagingMode: mode });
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

  const handleToggleQuietHours = async (enabled: boolean) => {
    const updated = await saveAutoPilotConfig({ quietHoursEnabled: enabled });
    setState(updated);
  };

  const handleQuietHourChange = async (field: 'start' | 'end', hour: number) => {
    const updated = await saveAutoPilotConfig(
      field === 'start' ? { quietHoursStartHour: hour } : { quietHoursEndHour: hour }
    );
    setState(updated);
  };

  const handleSaveCustomBusyNote = async () => {
    haptics.light();
    const updated = await saveAutoPilotConfig({ customBusyMessage: customBusyInput.trim() });
    setState(updated);
    setBusyNoteSaved(true);
    window.setTimeout(() => setBusyNoteSaved(false), 1800);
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

  const handleClearMessageLog = async () => {
    haptics.medium();
    await clearAutoReplyHistory();
    setMessagesFeed([]);
    setDraftEdits({});
    await refreshState();
  };

  const pendingDrafts = useMemo(
    () => messagesFeed.filter((m) => m.status === 'queued_draft'),
    [messagesFeed]
  );
  const messageHistory = useMemo(
    () => messagesFeed.filter((m) => m.status !== 'queued_draft'),
    [messagesFeed]
  );
  const isOverrideOn = Boolean(state?.voiceOverrideActive);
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
      { value: 'identity', label: 'Profile', icon: <User size={12} /> },
      { value: 'permissions', label: 'Device', icon: <ShieldCheck size={12} /> },
    ],
    [pendingDrafts.length]
  );

  const liveGreetingPreview = buildPersonalizedMessageGreeting(
    nameInput.trim(),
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
      subtitle="Message Auto-Pilot, Quiet Hours & regional identity"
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
                    'Auto-replying autonomously across whitelisted messaging apps.'}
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

        {/* Sculpted 4-Tab Segmented Navigation */}
        <ClaySegmentedControl
          value={activeTab}
          options={tabOptions}
          onChange={setActiveTab}
          ariaLabel="Autonomous Communication sections"
          accent="teal"
          size="sm"
        />

        {/* TAB 1: RULES (Messaging & Override Rules, Monitored Apps, Quiet Hours & Busy Persona) */}
        {activeTab === 'controls' && (
          <div className="space-y-5">
            <section className="space-y-2">
              <SectionLabel>Messaging &amp; Override Rules</SectionLabel>
              <div className="rounded-3xl clay-card divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.08] overflow-hidden">
                <ClayToggleRow
                  title="Voice Override Mode"
                  description="Instantly forces Full Auto-Reply across whitelisted messaging apps"
                  checked={isOverrideOn}
                  onChange={(val) => void handleVoiceOverrideToggle(val)}
                />

                <div>
                  <ClayToggleRow
                    title="Autonomous Messaging"
                    description="Monitor incoming chat notifications and compose context-aware replies (story likes & emoji reactions silently dropped)"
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
              </div>
            </section>

            {/* Quiet Hours & Busy Persona Card */}
            <section className="space-y-2">
              <SectionLabel>Quiet Hours &amp; Busy Persona</SectionLabel>
              <div className="rounded-3xl clay-card p-4 space-y-3">
                <div className="-mx-4 -mt-1">
                  <ClayToggleRow
                    title="Quiet Hours Schedule"
                    description="Pause automatic replies during sleep hours or share a custom busy status"
                    checked={Boolean(state?.quietHoursEnabled)}
                    onChange={(val) => void handleToggleQuietHours(val)}
                  />
                </div>

                {state?.quietHoursEnabled && (
                  <div className="rounded-2xl clay-inset px-3.5 py-2.5 flex items-center justify-between gap-2 flex-wrap">
                    <div className="flex items-center gap-1.5 text-[#2C6769] dark:text-[#63BEB9]">
                      <Clock size={13} />
                      <HourStepper
                        label="Start"
                        hour24={state.quietHoursStartHour}
                        onChange={(h) => void handleQuietHourChange('start', h)}
                      />
                    </div>
                    <span className="text-[11px] font-medium text-[#6B6259] dark:text-[#A89C8E]">
                      to
                    </span>
                    <HourStepper
                      label="End"
                      hour24={state.quietHoursEndHour}
                      onChange={(h) => void handleQuietHourChange('end', h)}
                    />
                  </div>
                )}

                <div className="flex items-center gap-2">
                  <input
                    id="auto-custom-busy-note"
                    type="text"
                    value={customBusyInput}
                    onChange={(e) => setCustomBusyInput(e.target.value)}
                    onKeyDown={(e) => {
                      if (e.key === 'Enter') {
                        e.preventDefault();
                        void handleSaveCustomBusyNote();
                      }
                    }}
                    placeholder="Custom busy message (e.g. In a meeting, will text back at 6 PM)"
                    className="flex-1 min-w-0 min-h-[42px] px-3.5 py-2 rounded-2xl text-xs sm:text-sm clay-input"
                  />
                  <button
                    type="button"
                    onClick={() => void handleSaveCustomBusyNote()}
                    className="min-h-[42px] px-3.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center gap-1 shrink-0"
                  >
                    {busyNoteSaved ? (
                      <>
                        <Check size={13} className="text-[#2C6769] dark:text-[#63BEB9]" />
                        <span>Saved</span>
                      </>
                    ) : (
                      <span>Save</span>
                    )}
                  </button>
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
              <div className="flex items-center justify-between px-1.5 gap-2">
                <SectionLabel>Auto-Reply History ({messageHistory.length})</SectionLabel>
                <div className="flex items-center gap-2">
                  {nativeAndroid && (
                    <span className="text-[11px] text-[#5E544B] dark:text-[#C9BEB0]">
                      {listenerConnected ? 'Monitor Ready' : 'Grant Notification Access'}
                    </span>
                  )}
                  {messagesFeed.length > 0 && (
                    <button
                      type="button"
                      onClick={() => void handleClearMessageLog()}
                      className="min-h-[32px] px-2.5 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#C94B30] dark:text-[#F5A087] inline-flex items-center gap-1"
                    >
                      <Trash2 size={12} />
                      <span>Clear Log</span>
                    </button>
                  )}
                </div>
              </div>

              {messageHistory.length === 0 && pendingDrafts.length === 0 ? (
                <ClayEmptyState
                  icon={<MessageSquare size={20} />}
                  title="No autonomous message activity yet"
                  description="Incoming messages across WhatsApp, Instagram, Facebook, Messenger, Telegram, and SMS will be analyzed here in Romanized Hinglish, Benglish, or English—with story likes, emoji reactions, groups, OTPs, and promos silently skipped."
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

        {/* TAB 3: PROFILE (Clean-Slate Identity + Echo Guard + 8-Language Message Auto-Reply Preview) */}
        {activeTab === 'identity' && (
          <div className="space-y-5">
            <section className="space-y-2">
              <SectionLabel>Assistant &amp; User Identity</SectionLabel>
              <div className="rounded-3xl clay-card p-4 space-y-4">
                <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] leading-relaxed">
                  Leave Your Name blank to be addressed strictly as &ldquo;Sir&rdquo; until you
                  introduce yourself.
                </p>

                <div className="space-y-1.5">
                  <label
                    htmlFor="auto-identity-name"
                    className="text-xs font-semibold text-[#5E544B] dark:text-[#C9BEB0]"
                  >
                    Your Name (optional)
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
                    placeholder="Your Name (optional)"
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

                <div className="pt-2 border-t border-[#1F1B18]/[0.06] dark:border-[#F4EEE6]/[0.08] space-y-2">
                  <div className="flex items-center justify-between gap-2">
                    <label
                      htmlFor="auto-identity-self-alias"
                      className="text-xs font-semibold text-[#5E544B] dark:text-[#C9BEB0]"
                    >
                      My Chat Handles &amp; Self Aliases
                    </label>
                    <span className="text-[10px] font-semibold uppercase tracking-wide px-2 py-0.5 rounded-full clay-inset text-[#2C6769] dark:text-[#63BEB9]">
                      Echo Guard
                    </span>
                  </div>
                  <p className="text-[11px] text-[#6B6259] dark:text-[#A89C8E] leading-relaxed">
                    Add your own handle or display name (e.g. your Instagram or WhatsApp username)
                    so JARVIS never replies to its own sent messages.
                  </p>
                  <div className="flex items-center gap-2">
                    <input
                      id="auto-identity-self-alias"
                      type="text"
                      value={selfAliasInput}
                      onChange={(e) => setSelfAliasInput(e.target.value)}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter') {
                          e.preventDefault();
                          void handleAddSelfAlias(selfAliasInput);
                        }
                      }}
                      placeholder="e.g. @username, My Display Name"
                      className="flex-1 min-w-0 min-h-[44px] px-3.5 py-2 rounded-2xl text-sm clay-input"
                    />
                    <button
                      type="button"
                      onClick={() => void handleAddSelfAlias(selfAliasInput)}
                      disabled={selfAliasInput.trim().length < 2}
                      className="min-h-[44px] px-4 rounded-2xl clay-btn-teal text-white text-xs font-semibold inline-flex items-center gap-1.5 shrink-0 disabled:opacity-45"
                    >
                      <Plus size={14} />
                      <span>Add</span>
                    </button>
                  </div>
                  {(state?.selfAliases || []).length > 0 ? (
                    <div className="flex flex-wrap gap-1.5 pt-1">
                      {(state?.selfAliases || []).map((alias) => (
                        <span
                          key={alias}
                          className="inline-flex items-center gap-1.5 pl-3 pr-1.5 py-1 rounded-full clay-inset text-xs font-medium text-[#1F1B18] dark:text-[#F4EEE6]"
                        >
                          <span className="max-w-[180px] truncate">{alias}</span>
                          <button
                            type="button"
                            aria-label={`Remove alias ${alias}`}
                            onClick={() => void handleRemoveSelfAlias(alias)}
                            className="w-6 h-6 rounded-full inline-flex items-center justify-center text-[#6B6259] dark:text-[#A89C8E] hover:text-[#B9382C] dark:hover:text-[#F07A68] hover:bg-[#1F1B18]/[0.06] dark:hover:bg-[#F4EEE6]/[0.08] transition-colors"
                          >
                            <X size={12} />
                          </button>
                        </span>
                      ))}
                    </div>
                  ) : (
                    <p className="text-[11px] italic text-[#7A7066] dark:text-[#9A8E80] pt-0.5">
                      No custom handles added yet — automatic display-name detection is active.
                    </p>
                  )}
                </div>
              </div>
            </section>

            <section className="space-y-2">
              <SectionLabel>Message Auto-Reply Preview (8 Languages)</SectionLabel>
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
                  Adapts automatically to the sender&apos;s script and language when replying to
                  incoming chat notifications.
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
                      <div className="flex items-center justify-between gap-2">
                        <h3 className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                          {state?.oem?.manufacturer || 'Android Device'}
                        </h3>
                        <button
                          type="button"
                          onClick={() => {
                            haptics.light();
                            void refreshState();
                          }}
                          aria-label="Refresh device diagnostics"
                          className="w-8 h-8 rounded-xl clay-btn-soft flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9]"
                        >
                          <RefreshCw size={13} />
                        </button>
                      </div>
                      <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 leading-relaxed">
                        {state?.oem?.guidanceSummary ||
                          'Configure required Android notification and battery permissions so autonomous messaging replies stay active in the background.'}
                      </p>
                    </div>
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
                description="Notification Access, Battery Optimization exemptions, and background Message Auto-Pilot dispatch run natively on the JARVIS Android app, while your rules, quiet hours, and profile sync here."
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
