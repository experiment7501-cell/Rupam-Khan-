import React, { useState, useEffect, useCallback, useMemo, useRef } from 'react';
import { AnimatePresence, motion } from 'motion/react';
import {
  PhoneCall,
  PhoneOutgoing,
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
  MapPin,
  Languages,
  ListChecks,
  User,
  Smartphone,
  ArrowLeft,
  Users,
  AlertCircle,
} from 'lucide-react';
import {
  loadAutoPilotState,
  saveAutoPilotConfig,
  evaluateVoiceOverrideCommand,
  controlCallRecordingPlayback,
  openOemPermissionScreen,
  openNativeAutoPilotSettingsScreen,
  buildPersonalizedCallGreeting,
  resolvePreCallRegionAndLanguage,
  startOutboundAutonomousAiCall,
  loadContactLanguageMemories,
  type AutoPilotConfigState,
  type PreCallGeoLanguageResolution,
  type ContactLanguageMemoryItem,
} from '../lib/automationBridge';
import { getLocalContacts, type ContactRecord } from '../lib/googleContacts';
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

type SectionTab = 'controls' | 'calls' | 'identity' | 'permissions';

const HONORIFIC_OPTIONS = ['Sir', "Ma'am", 'Bhai', 'Boss', 'None'] as const;

const SUPPORTED_CHAT_APPS = [
  { pkg: 'com.whatsapp', label: 'WhatsApp' },
  { pkg: 'com.whatsapp.w4b', label: 'WhatsApp Business' },
  { pkg: 'org.telegram.messenger', label: 'Telegram' },
  { pkg: 'com.instagram.android', label: 'Instagram' },
  { pkg: 'com.facebook.katana', label: 'Facebook' },
  { pkg: 'com.google.android.apps.messaging', label: 'Google Messages' },
  { pkg: 'com.samsung.android.messaging', label: 'Samsung Messages' },
] as const;

const LANGUAGE_OVERRIDE_OPTIONS: ReadonlyArray<ClaySelectOption<string>> = [
  { value: '', label: 'Automatic', badge: 'From number', description: 'Detect language from caller region or history' },
  { value: 'hi-IN', label: 'Hindi', badge: 'IN' },
  { value: 'bn-IN', label: 'Bengali', badge: 'IN' },
  { value: 'en-IN', label: 'English', badge: 'IN' },
  { value: 'mr-IN', label: 'Marathi', badge: 'IN' },
  { value: 'ta-IN', label: 'Tamil', badge: 'IN' },
  { value: 'gu-IN', label: 'Gujarati', badge: 'IN' },
  { value: 'te-IN', label: 'Telugu', badge: 'IN' },
  { value: 'kn-IN', label: 'Kannada', badge: 'IN' },
  { value: 'ml-IN', label: 'Malayalam', badge: 'IN' },
  { value: 'pa-IN', label: 'Punjabi', badge: 'IN' },
  { value: 'or-IN', label: 'Odia', badge: 'IN' },
];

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
  <p className="px-1.5 text-[11px] font-semibold uppercase tracking-wider text-[#7A7066] dark:text-[#9A8E80]">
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

  // Outbound call composer state (clean empty initial values — zero fake defaults)
  const [targetContactInput, setTargetContactInput] = useState('');
  const [phoneInput, setPhoneInput] = useState('');
  const [goalInput, setGoalInput] = useState('');
  const [languageOverrideInput, setLanguageOverrideInput] = useState('');
  const [selectedContactId, setSelectedContactId] = useState('');
  const [callValidationError, setCallValidationError] = useState<string | null>(null);
  const [isLaunchingCall, setIsLaunchingCall] = useState(false);

  const [geoPreview, setGeoPreview] = useState<PreCallGeoLanguageResolution | null>(null);
  const [contactMemories, setContactMemories] = useState<ContactLanguageMemoryItem[]>([]);
  const [syncedContacts, setSyncedContacts] = useState<ContactRecord[]>([]);

  const nativeAndroid = isNativeApp();

  const refreshState = useCallback(async () => {
    const loaded = await loadAutoPilotState();
    setState(loaded);
    if (!identityInitializedRef.current) {
      setNameInput(loaded.userName || '');
      setHonorificInput(loaded.userHonorific || 'None');
      setAssistantInput(loaded.assistantName || 'JARVIS');
      identityInitializedRef.current = true;
    }
    setContactMemories(loadContactLanguageMemories());
  }, []);

  useEffect(() => {
    if (!isOpen) return;
    setSyncedContacts(
      getLocalContacts().filter((c) => Boolean(c.phones?.[0]?.value?.trim()))
    );
    void refreshState();
    const timer = window.setInterval(() => {
      void refreshState();
    }, 4000);
    return () => window.clearInterval(timer);
  }, [isOpen, refreshState]);

  const phoneDigitCount = useMemo(() => phoneInput.replace(/\D/g, '').length, [phoneInput]);

  useEffect(() => {
    if (!isOpen) return;
    if (phoneDigitCount < 4 && !languageOverrideInput) {
      setGeoPreview(null);
      return;
    }
    let active = true;
    const debounceId = window.setTimeout(() => {
      void resolvePreCallRegionAndLanguage(phoneInput, languageOverrideInput || null).then(
        (res) => {
          if (active) setGeoPreview(res);
        }
      );
    }, 160);
    return () => {
      active = false;
      window.clearTimeout(debounceId);
    };
  }, [isOpen, phoneInput, phoneDigitCount, languageOverrideInput, contactMemories.length]);

  const contactPickerOptions = useMemo<ReadonlyArray<ClaySelectOption<string>>>(() => {
    if (syncedContacts.length === 0) return [];
    return [
      { value: '', label: 'Select a saved contact' },
      ...syncedContacts.slice(0, 60).map((c) => {
        const primaryPhone = c.phones?.[0]?.value?.trim() || '';
        return {
          value: c.resourceName,
          label: c.displayName || primaryPhone,
          description: primaryPhone,
          icon: <Users size={13} />,
        };
      }),
    ];
  }, [syncedContacts]);

  const handleSelectSavedContact = (contactId: string) => {
    setSelectedContactId(contactId);
    setCallValidationError(null);
    if (!contactId) return;
    const found = syncedContacts.find((c) => c.resourceName === contactId);
    if (found) {
      const primaryPhone = found.phones?.[0]?.value?.trim() || '';
      setTargetContactInput(found.displayName || '');
      setPhoneInput(primaryPhone);
    }
  };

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
    await controlCallRecordingPlayback(action, recordingId);
    await refreshState();
  };

  const handleStartOutboundAiCall = async (e: React.FormEvent) => {
    e.preventDefault();
    const cleanPhone = phoneInput.trim();
    const cleanName = targetContactInput.trim();
    const cleanGoal = goalInput.trim();

    if (!cleanPhone || cleanPhone.replace(/\D/g, '').length < 4) {
      haptics.error();
      setCallValidationError('Enter a valid phone number before placing an autonomous call.');
      return;
    }

    setCallValidationError(null);
    setIsLaunchingCall(true);
    haptics.medium();
    try {
      await startOutboundAutonomousAiCall({
        targetContact: cleanName || cleanPhone,
        phoneNumber: cleanPhone,
        conversationGoal: cleanGoal,
        explicitLanguageOverride: languageOverrideInput || undefined,
      });
      onClose();
    } finally {
      setIsLaunchingCall(false);
    }
  };

  const unbriefedCount = state?.briefing?.unbriefedCount || 0;
  const recentCalls = state?.briefing?.recentCalls || [];
  const isOverrideOn = Boolean(state?.voiceOverrideActive);
  const pickupDelaySeconds = state?.pickupDelaySeconds ?? 12;
  const delaySliderPct = `${((pickupDelaySeconds - 5) / 20) * 100}%`;
  const enabledAppCount = state?.whitelistedPackages?.length ?? 0;

  const tabOptions = useMemo<ReadonlyArray<ClaySegmentOption<SectionTab>>>(
    () => [
      { value: 'controls', label: 'Controls', icon: <Sliders size={12} /> },
      {
        value: 'calls',
        label: 'Calls',
        icon: <Volume2 size={12} />,
        badge: unbriefedCount > 0 ? String(unbriefedCount) : undefined,
      },
      { value: 'identity', label: 'Identity', icon: <User size={12} /> },
      { value: 'permissions', label: 'Device', icon: <ShieldCheck size={12} /> },
    ],
    [unbriefedCount]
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
          size="md"
        />

        {/* TAB 1: CONTROLS */}
        {activeTab === 'controls' && (
          <div className="space-y-5">
            {/* Place Outbound Autonomous Call */}
            <section className="space-y-2">
              <SectionLabel>Outbound Call</SectionLabel>
              <form
                onSubmit={(e) => void handleStartOutboundAiCall(e)}
                className="rounded-3xl clay-card p-4 space-y-3.5"
              >
                <div className="flex items-center gap-3">
                  <div className="w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0">
                    <PhoneOutgoing size={16} />
                  </div>
                  <div className="min-w-0">
                    <h3 className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                      Place Autonomous Call
                    </h3>
                    <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5">
                      Adapts language automatically to the recipient&apos;s region
                    </p>
                  </div>
                </div>

                {contactPickerOptions.length > 0 && (
                  <div className="space-y-1.5">
                    <label className="text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]">
                      Saved Contacts
                    </label>
                    <ClaySelect
                      value={selectedContactId}
                      options={contactPickerOptions}
                      onChange={handleSelectSavedContact}
                      ariaLabel="Select a saved contact"
                      variant="inset"
                    />
                  </div>
                )}

                <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                  <div className="space-y-1.5">
                    <label
                      htmlFor="auto-call-contact"
                      className="text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]"
                    >
                      Contact Name
                    </label>
                    <input
                      id="auto-call-contact"
                      type="text"
                      value={targetContactInput}
                      onChange={(e) => {
                        setTargetContactInput(e.target.value);
                        setSelectedContactId('');
                      }}
                      placeholder="Enter contact name"
                      className="w-full min-h-[44px] px-3.5 py-2 rounded-2xl text-sm clay-input"
                    />
                  </div>

                  <div className="space-y-1.5">
                    <label
                      htmlFor="auto-call-phone"
                      className="text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]"
                    >
                      Phone Number
                    </label>
                    <input
                      id="auto-call-phone"
                      type="tel"
                      inputMode="tel"
                      value={phoneInput}
                      onChange={(e) => {
                        setPhoneInput(e.target.value);
                        setSelectedContactId('');
                        if (callValidationError) setCallValidationError(null);
                      }}
                      placeholder="Enter phone number"
                      className="w-full min-h-[44px] px-3.5 py-2 rounded-2xl text-sm font-mono clay-input"
                    />
                  </div>
                </div>

                {/* Live Detected Region & Language (only shown once user enters a number or chooses a language) */}
                {geoPreview && (
                  <div className="rounded-2xl clay-inset px-3.5 py-2.5 flex flex-wrap items-center justify-between gap-2 text-xs">
                    <div className="inline-flex items-center gap-1.5 text-[#1F1B18] dark:text-[#F4EEE6]">
                      <MapPin size={14} className="text-[#2C6769] dark:text-[#63BEB9] shrink-0" />
                      <span className="font-medium">{geoPreview.telecomCircle}</span>
                    </div>
                    <div className="inline-flex items-center gap-1.5 text-[#2C6769] dark:text-[#63BEB9]">
                      <Languages size={14} className="shrink-0" />
                      <span className="font-semibold">{geoPreview.languageLabel}</span>
                    </div>
                  </div>
                )}

                <div className="space-y-1.5">
                  <label
                    htmlFor="auto-call-goal"
                    className="text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]"
                  >
                    Call Objective
                  </label>
                  <input
                    id="auto-call-goal"
                    type="text"
                    value={goalInput}
                    onChange={(e) => setGoalInput(e.target.value)}
                    placeholder="Describe what JARVIS should convey or ask"
                    className="w-full min-h-[44px] px-3.5 py-2 rounded-2xl text-sm clay-input"
                  />
                </div>

                <div className="space-y-1.5">
                  <label className="text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]">
                    Call Language
                  </label>
                  <ClaySelect
                    value={languageOverrideInput}
                    options={LANGUAGE_OVERRIDE_OPTIONS}
                    onChange={setLanguageOverrideInput}
                    ariaLabel="Select call language"
                    variant="inset"
                  />
                </div>

                {callValidationError && (
                  <div className="rounded-2xl px-3.5 py-2.5 bg-[#DC5537]/10 dark:bg-[#F07A5B]/14 border border-[#DC5537]/25 flex items-center gap-2 text-xs text-[#B63E23] dark:text-[#F5A087]">
                    <AlertCircle size={14} className="shrink-0" />
                    <span>{callValidationError}</span>
                  </div>
                )}

                <button
                  type="submit"
                  disabled={isLaunchingCall}
                  className="w-full min-h-[48px] px-4 rounded-2xl clay-btn-primary text-sm font-semibold inline-flex items-center justify-center gap-2 disabled:opacity-60"
                >
                  <PhoneOutgoing size={16} />
                  <span>{isLaunchingCall ? 'Starting Call...' : 'Start Autonomous Call'}</span>
                </button>
              </form>
            </section>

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
                    title="Autonomous Inbound Calls"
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
                              className={`min-h-[34px] rounded-xl text-xs font-mono tabular-nums font-semibold transition-colors ${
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

        {/* TAB 2: CALLS & RECORDINGS */}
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
                      className="min-h-[42px] px-2.5 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-1.5"
                    >
                      <Play size={13} />
                      <span>Play</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => void handlePlaybackCommand('pause')}
                      className="min-h-[42px] px-2.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-1.5"
                    >
                      <Pause size={13} />
                      <span>Pause</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => void handlePlaybackCommand('replay')}
                      className="min-h-[42px] px-2.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-1.5"
                    >
                      <RotateCcw size={13} />
                      <span>Replay</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => void handlePlaybackCommand('next')}
                      className="min-h-[42px] px-2.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-1.5"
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
              {recentCalls.length === 0 ? (
                <ClayEmptyState
                  icon={<PhoneCall size={20} />}
                  title="No autonomous calls recorded yet"
                  description="Completed inbound and outbound autonomous calls will appear here with recordings and action items."
                  accent="teal"
                />
              ) : (
                <div className="space-y-3">
                  {recentCalls.map((rec) => (
                    <div key={rec.id} className="rounded-3xl clay-card p-4 space-y-2.5">
                      <div className="flex items-start justify-between gap-3">
                        <div className="min-w-0 space-y-0.5">
                          <div className="flex items-center gap-2 flex-wrap">
                            <span className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                              {rec.callerName || rec.phoneNumber}
                            </span>
                            <span className="text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9]">
                              {rec.direction === 'OUTBOUND' ? 'Outbound' : 'Inbound'}
                            </span>
                            <span className="text-[11px] font-mono tabular-nums text-[#7A7066] dark:text-[#9A8E80]">
                              · {rec.durationSeconds}s
                            </span>
                            {!rec.isBriefed && (
                              <span className="text-[11px] font-semibold text-[#C94B30] dark:text-[#F5A087]">
                                · New
                              </span>
                            )}
                          </div>
                          <p className="text-xs text-[#6B6259] dark:text-[#A89C8E]">
                            {rec.phoneNumber} · {rec.telecomCircle || 'Regional'} ·{' '}
                            {rec.detectedLanguage} · SIM {rec.simSlot}
                          </p>
                        </div>

                        <div className="flex items-center gap-2 shrink-0">
                          <button
                            type="button"
                            onClick={() => void handlePlaybackCommand('play', rec.id)}
                            aria-label="Play call recording"
                            className="w-10 h-10 rounded-xl clay-btn-teal flex items-center justify-center"
                          >
                            <Play size={15} />
                          </button>
                          <button
                            type="button"
                            onClick={() => void handlePlaybackCommand('delete', rec.id)}
                            aria-label="Delete call recording"
                            className="w-10 h-10 rounded-xl clay-btn-soft flex items-center justify-center text-[#6B6259] hover:text-[#CA3838] dark:text-[#A89C8E] dark:hover:text-[#F58585]"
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
                    </div>
                  ))}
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
                            void openOemPermissionScreen(chk.key);
                          }}
                          className={`min-h-[38px] px-3.5 rounded-xl text-xs font-semibold whitespace-nowrap shrink-0 ${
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
