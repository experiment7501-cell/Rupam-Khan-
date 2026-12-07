import React, { useState, useEffect, useCallback, useMemo, useRef } from 'react';
import { AnimatePresence, motion } from 'motion/react';
import {
  PhoneCall,
  ShieldCheck,
  Volume2,
  Play,
  Pause,
  RotateCcw,
  RotateCw,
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
  RefreshCw,
  Share2,
  Plus,
  UserPlus,
  Ear,
  KeyRound,
  Radio,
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
  getJarvisPhoneBridgeStatus,
  reconnectJarvisPhoneBridge,
  openJarvisPhoneCompanionApp,
  syncCallRecordingsFromBridge,
  subscribeJarvisPhoneBridgeStatus,
  subscribeJarvisPhoneRecordingSaved,
  shareCallRecording,
  listNativePhonebookContacts,
  type AutoPilotConfigState,
  type JarvisPhoneBridgeStatus,
  type CallAutoAnswerFilterMode,
  type CallRecordingBriefingItem,
  type CallVoiceSelfTestResult,
  type ContactLanguageMemoryItem,
  type AutonomousMessageEventItem,
  type NativePhonebookContact,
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
  { label: '3s', value: 3 },
  { label: '6s', value: 6 },
  { label: '10s', value: 10 },
  { label: '15s', value: 15 },
] as const;

const CALL_FILTER_OPTIONS: ReadonlyArray<{
  value: CallAutoAnswerFilterMode;
  label: string;
}> = [
  { value: 'all', label: 'All' },
  { value: 'unknown_only', label: 'Unknown Only' },
  { value: 'contacts_only', label: 'Contacts Only' },
  { value: 'vip_exclude', label: 'VIP Exclude' },
];

const PLAYBACK_SPEEDS = [1, 1.5, 2] as const;

const WAVEFORM_BARS = [
  0.34, 0.56, 0.78, 0.45, 0.92, 0.67, 0.38, 0.84, 0.96, 0.62, 0.48, 0.74, 0.89, 0.52,
  0.41, 0.77, 0.94, 0.65, 0.53, 0.82, 0.71, 0.44, 0.86, 0.61, 0.49, 0.73, 0.58, 0.36,
];

function formatAudioSeconds(sec: number): string {
  const safe = Math.max(0, Math.floor(Number.isFinite(sec) ? sec : 0));
  const mins = Math.floor(safe / 60);
  const rem = safe % 60;
  return `${mins}:${rem < 10 ? '0' : ''}${rem}`;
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

export const AutonomousCommunicationSheet: React.FC<AutonomousCommunicationSheetProps> = ({
  isOpen,
  onClose,
  onBackToSettings,
  onSpeakText,
}) => {
  const [state, setState] = useState<AutoPilotConfigState | null>(null);
  const [bridgeStatus, setBridgeStatus] = useState<JarvisPhoneBridgeStatus | null>(null);
  const [nameInput, setNameInput] = useState('');
  const [honorificInput, setHonorificInput] = useState('Sir');
  const [assistantInput, setAssistantInput] = useState('JARVIS');
  const [selfAliasInput, setSelfAliasInput] = useState('');
  const [pairingTokenInput, setPairingTokenInput] = useState('JARVIS_RUPAM_BRIDGE_2026');
  const [companionPkgInput, setCompanionPkgInput] = useState('com.rupam.jarvis.phone');
  const [vipNumberInput, setVipNumberInput] = useState('');
  const [deviceContacts, setDeviceContacts] = useState<NativePhonebookContact[]>([]);
  const [showVipContactPicker, setShowVipContactPicker] = useState(false);
  const [bridgeActionBusy, setBridgeActionBusy] = useState(false);
  const [bridgeActionNotice, setBridgeActionNotice] = useState<string | null>(null);
  const [activeTab, setActiveTab] = useState<SectionTab>('controls');
  const [greetingPreviewLang, setGreetingPreviewLang] = useState('hi-IN');
  const identityInitializedRef = useRef(false);
  const bridgeConfigInitializedRef = useRef(false);
  const [contactMemories, setContactMemories] = useState<ContactLanguageMemoryItem[]>([]);
  const [playingRecordingId, setPlayingRecordingId] = useState<number | null>(null);
  const [activeVaultRecId, setActiveVaultRecId] = useState<number | null>(null);
  const [playbackCurrentSec, setPlaybackCurrentSec] = useState<number>(0);
  const [playbackDurationSec, setPlaybackDurationSec] = useState<number>(0);
  const [playbackSpeed, setPlaybackSpeed] = useState<1 | 1.5 | 2>(1);
  const [speakerOutputRoute, setSpeakerOutputRoute] = useState<boolean>(true);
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
        inlineAudioRef.current.ontimeupdate = null;
        inlineAudioRef.current.onloadedmetadata = null;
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
    const [loaded, feedRes, bridgeRes] = await Promise.all([
      loadAutoPilotState(),
      getAutonomousMessagesFeed(),
      getJarvisPhoneBridgeStatus(),
    ]);
    setState(loaded);
    setBridgeStatus(bridgeRes);
    setMessagesFeed(feedRes.messages);
    setListenerConnected(feedRes.listenerConnected);
    if (!identityInitializedRef.current) {
      setNameInput(loaded.userName || '');
      setHonorificInput(loaded.userHonorific || 'None');
      setAssistantInput(loaded.assistantName || 'JARVIS');
      identityInitializedRef.current = true;
    }
    if (!bridgeConfigInitializedRef.current) {
      setPairingTokenInput(loaded.pairingToken || 'JARVIS_RUPAM_BRIDGE_2026');
      setCompanionPkgInput(loaded.companionPackage || 'com.rupam.jarvis.phone');
      bridgeConfigInitializedRef.current = true;
    }
    if (loaded.briefing?.playbackSpeed) {
      const spd = loaded.briefing.playbackSpeed;
      if (spd === 1 || spd === 1.5 || spd === 2) {
        setPlaybackSpeed(spd);
      }
    }
    if (typeof loaded.briefing?.outputRouteSpeaker === 'boolean') {
      setSpeakerOutputRoute(loaded.briefing.outputRouteSpeaker);
    }
    setContactMemories(loadContactLanguageMemories());
  }, []);

  useEffect(() => {
    if (!isOpen) {
      stopInlineRecordingPlayback();
      return;
    }
    void syncCallRecordingsFromBridge().finally(() => {
      void refreshState();
    });
    const unsubEnded = subscribeNativeCallEnded(() => {
      void syncCallRecordingsFromBridge().finally(() => {
        void refreshState();
      });
    });
    const unsubMsgs = subscribeAutonomousMessages((incomingItem) => {
      setMessagesFeed((prev) => {
        const filtered = prev.filter(
          (m) => !(m.key === incomingItem.key && m.timestampMs === incomingItem.timestampMs)
        );
        return [incomingItem, ...filtered].slice(0, 40);
      });
    });
    const unsubBridgeStatus = subscribeJarvisPhoneBridgeStatus((nextStatus) => {
      setBridgeStatus(nextStatus);
    });
    const unsubRecordingSaved = subscribeJarvisPhoneRecordingSaved(() => {
      void syncCallRecordingsFromBridge().finally(() => {
        void refreshState();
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
      unsubBridgeStatus();
      unsubRecordingSaved();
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
    const clamped = Math.max(3, Math.min(15, Math.round(seconds)));
    const updated = await saveAutoPilotConfig({ pickupDelaySeconds: clamped });
    setState(updated);
  };

  const handleCallFilterModeChange = async (mode: CallAutoAnswerFilterMode) => {
    haptics.light();
    const updated = await saveAutoPilotConfig({ callFilterMode: mode });
    setState(updated);
  };

  const handleAddVipEntry = async (entryRaw: string) => {
    const clean = entryRaw.trim();
    if (!clean || !state) return;
    const current = state.vipExcludedNumbers || [];
    if (current.some((item) => item.toLowerCase() === clean.toLowerCase())) {
      setVipNumberInput('');
      return;
    }
    const updated = await saveAutoPilotConfig({
      vipExcludedNumbers: [...current, clean],
    });
    setState(updated);
    setVipNumberInput('');
  };

  const handleRemoveVipEntry = async (entry: string) => {
    if (!state) return;
    haptics.light();
    const nextList = (state.vipExcludedNumbers || []).filter((item) => item !== entry);
    const updated = await saveAutoPilotConfig({ vipExcludedNumbers: nextList });
    setState(updated);
  };

  const handleOpenVipContactPicker = async () => {
    haptics.light();
    if (!showVipContactPicker && deviceContacts.length === 0) {
      const res = await listNativePhonebookContacts(60);
      setDeviceContacts(res.contacts || []);
    }
    setShowVipContactPicker((prev) => !prev);
  };

  const handleSaveBridgeCredentials = async () => {
    const token = pairingTokenInput.trim() || 'JARVIS_RUPAM_BRIDGE_2026';
    const pkg = companionPkgInput.trim() || 'com.rupam.jarvis.phone';
    const updated = await saveAutoPilotConfig({
      pairingToken: token,
      companionPackage: pkg,
    });
    setState(updated);
  };

  const handleReconnectBridge = async () => {
    haptics.medium();
    setBridgeActionBusy(true);
    setBridgeActionNotice(null);
    try {
      const token = pairingTokenInput.trim() || 'JARVIS_RUPAM_BRIDGE_2026';
      const pkg = companionPkgInput.trim() || 'com.rupam.jarvis.phone';
      await saveAutoPilotConfig({
        pairingToken: token,
        companionPackage: pkg,
      });
      const status = await reconnectJarvisPhoneBridge();
      setBridgeStatus(status);
      await syncCallRecordingsFromBridge();
      await refreshState();
      if (status.status === 'CONNECTED') {
        setBridgeActionNotice('Connected to JARVIS Phone bridge.');
      } else if (status.status === 'APP_NOT_INSTALLED') {
        setBridgeActionNotice(
          `Companion app (${pkg}) is not installed on this device.`
        );
      } else {
        setBridgeActionNotice(
          'Reconnection requested. Ensure JARVIS Phone is installed and running.'
        );
      }
    } finally {
      setBridgeActionBusy(false);
    }
  };

  const handleOpenJarvisPhoneApp = async () => {
    haptics.light();
    setBridgeActionNotice(null);
    const res = await openJarvisPhoneCompanionApp();
    if (!res.success) {
      setBridgeActionNotice(res.message);
    }
  };

  const handleVerifyVoiceAndSpeaker = async () => {
    haptics.medium();
    setVoiceTestBusy(true);
    try {
      const res = await runCallVoiceSelfTest();
      setVoiceTestResult(res);
    } finally {
      setVoiceTestBusy(false);
    }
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

  const handlePlaybackCommand = async (
    action: string,
    recordingId?: number,
    options?: { seekSec?: number; speed?: number; useSpeaker?: boolean }
  ) => {
    haptics.light();
    if (action === 'pause' || action === 'delete') {
      stopInlineRecordingPlayback();
    }
    await controlCallRecordingPlayback(action, recordingId, options);
    await refreshState();
  };

  const handleTogglePlayRecording = async (rec: CallRecordingBriefingItem) => {
    haptics.light();
    setPlaybackNotice(null);
    setActiveVaultRecId(rec.id);

    if (playingRecordingId === rec.id) {
      stopInlineRecordingPlayback();
      await controlCallRecordingPlayback('pause', rec.id);
      return;
    }
    stopInlineRecordingPlayback();
    setPlaybackCurrentSec(0);
    setPlaybackDurationSec(rec.durationSeconds || 0);

    if (nativeAndroid) {
      const audioRes = await fetchCallRecordingAudioData(
        rec.id,
        rec.filePath,
        rec.contentUri
      );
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
          audio.playbackRate = playbackSpeed;
          inlineAudioRef.current = audio;
          setPlayingRecordingId(rec.id);
          audio.onloadedmetadata = () => {
            if (Number.isFinite(audio.duration) && audio.duration > 0) {
              setPlaybackDurationSec(Math.round(audio.duration));
            }
          };
          audio.ontimeupdate = () => {
            setPlaybackCurrentSec(audio.currentTime || 0);
          };
          audio.onended = () => {
            setPlaybackCurrentSec(0);
            stopInlineRecordingPlayback();
          };
          audio.onerror = () => {
            stopInlineRecordingPlayback();
            void controlCallRecordingPlayback('play', rec.id, {
              speed: playbackSpeed,
              useSpeaker: speakerOutputRoute,
            });
          };
          await audio.play();
          void controlCallRecordingPlayback('mark_briefed', rec.id).then(() => refreshState());
          return;
        } catch {
          stopInlineRecordingPlayback();
        }
      }
    }

    setPlayingRecordingId(rec.id);
    await controlCallRecordingPlayback('play', rec.id, {
      speed: playbackSpeed,
      useSpeaker: speakerOutputRoute,
    });
    if (!nativeAndroid) {
      setPlaybackNotice(
        'Call audio recordings from JARVIS Phone play directly via Android ContentResolver on your device.'
      );
    }
    await refreshState();
  };

  const handleSeekOffset = async (rec: CallRecordingBriefingItem, deltaSec: number) => {
    haptics.light();
    const totalDur = Math.max(1, playbackDurationSec || rec.durationSeconds || 1);
    const nextSec = Math.max(0, Math.min(totalDur, playbackCurrentSec + deltaSec));
    setPlaybackCurrentSec(nextSec);

    if (inlineAudioRef.current && playingRecordingId === rec.id) {
      inlineAudioRef.current.currentTime = nextSec;
      return;
    }
    await controlCallRecordingPlayback('seek_by', rec.id, { seekSec: deltaSec });
  };

  const handleScrubToSeconds = async (rec: CallRecordingBriefingItem, targetSec: number) => {
    const totalDur = Math.max(1, playbackDurationSec || rec.durationSeconds || 1);
    const clamped = Math.max(0, Math.min(totalDur, targetSec));
    setPlaybackCurrentSec(clamped);

    if (inlineAudioRef.current && playingRecordingId === rec.id) {
      inlineAudioRef.current.currentTime = clamped;
      return;
    }
    await controlCallRecordingPlayback('seek_to', rec.id, { seekSec: Math.round(clamped) });
  };

  const handleChangePlaybackSpeed = async (
    nextSpeed: 1 | 1.5 | 2,
    recordingId?: number
  ) => {
    haptics.light();
    setPlaybackSpeed(nextSpeed);
    if (inlineAudioRef.current) {
      inlineAudioRef.current.playbackRate = nextSpeed;
    }
    await controlCallRecordingPlayback('set_speed', recordingId, { speed: nextSpeed });
  };

  const handleToggleOutputRoute = async (
    nextSpeaker: boolean,
    recordingId?: number
  ) => {
    haptics.light();
    setSpeakerOutputRoute(nextSpeaker);
    await controlCallRecordingPlayback('set_output_route', recordingId, {
      useSpeaker: nextSpeaker,
    });
  };

  const handleShareRecording = async (rec: CallRecordingBriefingItem) => {
    haptics.medium();
    setPlaybackNotice(null);
    const ok = await shareCallRecording(rec.id);
    setPlaybackNotice(
      ok
        ? 'Opened Android share sheet for call recording.'
        : 'Sharing call audio files requires the Android app.'
    );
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
  const recentCalls = useMemo(() => state?.briefing?.recentCalls || [], [state?.briefing?.recentCalls]);
  const selectedVaultRecording = useMemo(() => {
    if (recentCalls.length === 0) return null;
    if (playingRecordingId !== null) {
      const active = recentCalls.find((r) => r.id === playingRecordingId);
      if (active) return active;
    }
    if (activeVaultRecId !== null) {
      const selected = recentCalls.find((r) => r.id === activeVaultRecId);
      if (selected) return selected;
    }
    return recentCalls[0];
  }, [recentCalls, playingRecordingId, activeVaultRecId]);

  const pendingDrafts = useMemo(
    () => messagesFeed.filter((m) => m.status === 'queued_draft'),
    [messagesFeed]
  );
  const messageHistory = useMemo(
    () => messagesFeed.filter((m) => m.status !== 'queued_draft'),
    [messagesFeed]
  );
  const isOverrideOn = Boolean(state?.voiceOverrideActive);
  const pickupDelaySeconds = Math.max(3, Math.min(15, state?.pickupDelaySeconds ?? 6));
  const delaySliderPct = `${((pickupDelaySeconds - 3) / 12) * 100}%`;
  const callFilterMode: CallAutoAnswerFilterMode = state?.callFilterMode || 'all';
  const vipExcludedNumbers = state?.vipExcludedNumbers || [];
  const enabledAppCount = state?.whitelistedPackages?.length ?? 0;
  const bridgeConnectionStatus =
    bridgeStatus?.status === 'CONNECTED'
      ? 'connected'
      : bridgeStatus?.status === 'APP_NOT_INSTALLED'
        ? 'not_installed'
        : bridgeStatus?.status === 'AUTH_FAILED'
          ? 'auth_failed'
          : 'disconnected';
  const bridgeStatusLabel =
    bridgeConnectionStatus === 'connected'
      ? 'Connected to JARVIS Phone'
      : bridgeConnectionStatus === 'not_installed'
        ? 'App Not Installed'
        : bridgeConnectionStatus === 'auth_failed'
          ? 'Pairing Token Mismatch'
          : 'Disconnected';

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
        label: 'Vault',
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

  const renderJarvisPhoneBridgeCard = () => (
    <section className="space-y-2">
      <div className="flex items-center justify-between px-1.5">
        <SectionLabel>JARVIS Phone Companion Bridge</SectionLabel>
        <span className="text-[11px] font-mono text-[#6B6259] dark:text-[#A89C8E]">
          {companionPkgInput || 'com.rupam.jarvis.phone'}
        </span>
      </div>

      <div className="rounded-3xl clay-card p-4 space-y-4">
        {/* Live Connection Status Header */}
        <div className="flex items-start justify-between gap-3">
          <div className="min-w-0 space-y-1">
            <div className="flex items-center gap-2 flex-wrap">
              <h3 className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                JARVIS Phone Bridge
              </h3>
              <span
                className={`inline-flex items-center gap-1.5 px-2.5 py-1 rounded-xl text-[11px] font-semibold ${
                  bridgeConnectionStatus === 'connected'
                    ? 'bg-[#2C6769]/14 dark:bg-[#63BEB9]/18 text-[#2C6769] dark:text-[#63BEB9]'
                    : bridgeConnectionStatus === 'not_installed' || bridgeConnectionStatus === 'auth_failed'
                      ? 'bg-[#DC5537]/14 dark:bg-[#F07A5B]/18 text-[#C94B30] dark:text-[#F5A087]'
                      : 'clay-inset text-[#5E544B] dark:text-[#C9BEB0]'
                }`}
              >
                <span
                  className={`w-2 h-2 rounded-full ${
                    bridgeConnectionStatus === 'connected'
                      ? 'bg-[#2C6769] dark:bg-[#63BEB9]'
                      : bridgeConnectionStatus === 'not_installed' || bridgeConnectionStatus === 'auth_failed'
                        ? 'bg-[#C94B30] dark:bg-[#F5A087]'
                        : 'bg-[#8C8175]'
                  }`}
                />
                <span>{bridgeStatusLabel}</span>
              </span>
            </div>
            <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] leading-snug">
              Two-way AIDL + Broadcast IPC bridge for zero-hack autonomous call routing, instant
              manual takeover (&lt;150ms), and full audio call recordings.
            </p>
          </div>
        </div>

        {/* Quick Bridge Actions */}
        <div className="grid grid-cols-1 sm:grid-cols-3 gap-2">
          <button
            type="button"
            disabled={bridgeActionBusy}
            onClick={() => void handleReconnectBridge()}
            className="min-h-[42px] px-3 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-1.5 disabled:opacity-50"
          >
            <RefreshCw size={13} className={bridgeActionBusy ? 'animate-spin' : ''} />
            <span>{bridgeActionBusy ? 'Reconnecting...' : 'Reconnect Bridge'}</span>
          </button>

          <button
            type="button"
            onClick={() => void handleOpenJarvisPhoneApp()}
            className="min-h-[42px] px-3 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-1.5"
          >
            <ExternalLink size={13} className="text-[#2C6769] dark:text-[#63BEB9]" />
            <span>Open JARVIS Phone</span>
          </button>

          <button
            type="button"
            disabled={voiceTestBusy}
            onClick={() => void handleVerifyVoiceAndSpeaker()}
            className="min-h-[42px] px-3 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-1.5 disabled:opacity-50"
          >
            <Volume2 size={13} className="text-[#2C6769] dark:text-[#63BEB9]" />
            <span>
              {voiceTestBusy ? 'Testing Speaker...' : 'Verify Voice & Speakerphone'}
            </span>
          </button>
        </div>

        {bridgeStatus?.requiresDefaultDialerRole && (
          <div className="rounded-2xl clay-inset border border-[#C86D51]/40 px-3.5 py-3 space-y-2">
            <p className="text-xs font-semibold text-[#C86D51] dark:text-[#F5A087]">
              Default Phone App Role Required in Jarvis-Dialer
            </p>
            <p className="text-[11px] text-[#5E544B] dark:text-[#C9BEB0] leading-relaxed">
              Jarvis-Dialer returned <span className="font-mono">ERROR_NOT_DEFAULT_DIALER</span>. Set
              Jarvis-Dialer as your Default Phone App so it can answer and place calls directly, while
              JARVIS automatically falls back to direct calling until granted.
            </p>
            <button
              type="button"
              onClick={() => void handleOpenJarvisPhoneApp()}
              className="min-h-[36px] px-3 rounded-xl clay-btn-teal text-[11px] font-semibold inline-flex items-center gap-1.5"
            >
              <ExternalLink size={12} />
              <span>Open Jarvis-Dialer to Grant Role</span>
            </button>
          </div>
        )}

        {bridgeActionNotice && (
          <div className="rounded-2xl clay-inset px-3.5 py-2.5 text-xs text-[#2C6769] dark:text-[#63BEB9]">
            {bridgeActionNotice}
          </div>
        )}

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
              {voiceTestResult.hasCustomApiKey ? 'Custom' : 'Server'} · Bridge:{' '}
              {voiceTestResult.bridgeConnected ? 'Connected' : 'Standby'}
            </p>
          </div>
        )}

        {/* Editable Pairing Token & Package */}
        <div className="rounded-2xl clay-inset p-3.5 space-y-3">
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-2.5">
            <div className="space-y-1">
              <label
                htmlFor="jarvis-bridge-token"
                className="text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0] flex items-center gap-1"
              >
                <KeyRound size={11} />
                <span>Shared Pairing Token</span>
              </label>
              <input
                id="jarvis-bridge-token"
                type="text"
                value={pairingTokenInput}
                onChange={(e) => setPairingTokenInput(e.target.value)}
                onBlur={() => void handleSaveBridgeCredentials()}
                placeholder="JARVIS_RUPAM_BRIDGE_2026"
                className="w-full min-h-[40px] px-3 py-1.5 rounded-xl text-xs font-mono clay-input"
              />
            </div>

            <div className="space-y-1">
              <label
                htmlFor="jarvis-bridge-pkg"
                className="text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0] flex items-center gap-1"
              >
                <Radio size={11} />
                <span>Companion Package</span>
              </label>
              <input
                id="jarvis-bridge-pkg"
                type="text"
                value={companionPkgInput}
                onChange={(e) => setCompanionPkgInput(e.target.value)}
                onBlur={() => void handleSaveBridgeCredentials()}
                placeholder="com.rupam.jarvis.phone"
                className="w-full min-h-[40px] px-3 py-1.5 rounded-xl text-xs font-mono clay-input"
              />
            </div>
          </div>
        </div>

        {/* Autonomous Call Rules inside Bridge Card */}
        <div className="pt-1 border-t border-[#1F1B18]/[0.06] dark:border-[#F4EEE6]/[0.08] space-y-3.5">
          <div className="-mx-4">
            <ClayToggleRow
              title="Autonomous Call Auto-Answer"
              description="Allow JARVIS Phone to hand over unanswered incoming calls to Gemini Live Voice on speakerphone"
              checked={Boolean(state?.callAssistantEnabled)}
              onChange={(val) => void handleToggleCallAssistant(val)}
            />
          </div>

          {/* Ring Delay Slider (3s - 15s) */}
          <div className="rounded-2xl clay-inset px-3.5 py-3 space-y-2.5">
            <div className="flex items-center justify-between gap-2">
              <span className="text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]">
                Auto-Answer Delay (3s – 15s)
              </span>
              <span className="text-[11px] font-mono tabular-nums font-semibold px-2 py-0.5 rounded-lg bg-[#2C6769]/12 dark:bg-[#63BEB9]/16 text-[#2C6769] dark:text-[#63BEB9]">
                {pickupDelaySeconds}s
              </span>
            </div>

            <div className="py-1 flex items-center">
              <input
                type="range"
                min={3}
                max={15}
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

            <div className="grid grid-cols-4 gap-1.5">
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
                    className={`min-h-[38px] rounded-xl text-xs font-mono tabular-nums font-semibold transition-colors ${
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

          {/* Caller Filter Mode */}
          <div className="space-y-2">
            <span className="text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0] block px-0.5">
              Auto-Answer Caller Filter
            </span>
            <div className="grid grid-cols-2 sm:grid-cols-4 gap-1.5">
              {CALL_FILTER_OPTIONS.map((opt) => {
                const selected = callFilterMode === opt.value;
                return (
                  <button
                    key={opt.value}
                    type="button"
                    onClick={() => void handleCallFilterModeChange(opt.value)}
                    className={`min-h-[40px] px-2.5 rounded-xl text-xs font-semibold transition-colors ${
                      selected
                        ? 'clay-btn-teal text-white'
                        : 'clay-btn-soft text-[#4E463F] dark:text-[#D4C9BC]'
                    }`}
                  >
                    {opt.label}
                  </button>
                );
              })}
            </div>
          </div>

          {/* VIP Exclude List Manager */}
          {callFilterMode === 'vip_exclude' && (
            <div className="rounded-2xl clay-inset p-3.5 space-y-3">
              <div className="flex items-center justify-between gap-2">
                <div>
                  <p className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                    VIP Excluded Contacts &amp; Numbers
                  </p>
                  <p className="text-[11px] text-[#6B6259] dark:text-[#A89C8E]">
                    Calls from these contacts or phone numbers will ring normally and never be
                    auto-answered by JARVIS.
                  </p>
                </div>
                <button
                  type="button"
                  onClick={() => void handleOpenVipContactPicker()}
                  className="min-h-[36px] px-2.5 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9] inline-flex items-center gap-1 shrink-0"
                >
                  <UserPlus size={12} />
                  <span>{showVipContactPicker ? 'Close Contacts' : 'Pick Contact'}</span>
                </button>
              </div>

              <div className="flex items-center gap-2">
                <input
                  type="text"
                  value={vipNumberInput}
                  onChange={(e) => setVipNumberInput(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === 'Enter') {
                      e.preventDefault();
                      void handleAddVipEntry(vipNumberInput);
                    }
                  }}
                  placeholder="Enter phone number or contact name..."
                  className="flex-1 min-h-[40px] px-3 py-1.5 rounded-xl text-xs clay-input"
                />
                <button
                  type="button"
                  disabled={!vipNumberInput.trim()}
                  onClick={() => void handleAddVipEntry(vipNumberInput)}
                  className="min-h-[40px] px-3 rounded-xl clay-btn-teal text-xs font-semibold inline-flex items-center gap-1 disabled:opacity-45"
                >
                  <Plus size={13} />
                  <span>Add VIP</span>
                </button>
              </div>

              {showVipContactPicker && (
                <div className="rounded-xl clay-card p-2.5 max-h-44 overflow-y-auto space-y-1.5 custom-scrollbar">
                  {deviceContacts.length === 0 ? (
                    <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] px-2 py-1.5">
                      No contacts loaded or contact permission not granted yet. Type a name or
                      phone number above.
                    </p>
                  ) : (
                    deviceContacts.slice(0, 40).map((c) => {
                      const primaryNum = c.phones[0] || '';
                      const entryLabel = primaryNum
                        ? `${c.displayName} (${primaryNum})`
                        : c.displayName;
                      const alreadyAdded =
                        vipExcludedNumbers.includes(entryLabel) ||
                        (Boolean(primaryNum) && vipExcludedNumbers.includes(primaryNum));
                      return (
                        <button
                          key={`${c.id}-${primaryNum}`}
                          type="button"
                          disabled={alreadyAdded}
                          onClick={() => void handleAddVipEntry(entryLabel)}
                          className="w-full px-2.5 py-2 rounded-lg text-left text-xs flex items-center justify-between gap-2 hover:bg-[#1F1B18]/[0.04] dark:hover:bg-[#F4EEE6]/[0.06] disabled:opacity-45"
                        >
                          <span className="font-medium text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                            {c.displayName}
                          </span>
                          <span className="font-mono text-[11px] text-[#6B6259] dark:text-[#A89C8E] shrink-0">
                            {alreadyAdded ? 'Added' : primaryNum || 'Contact'}
                          </span>
                        </button>
                      );
                    })
                  )}
                </div>
              )}

              {vipExcludedNumbers.length > 0 && (
                <div className="flex flex-wrap gap-1.5">
                  {vipExcludedNumbers.map((vip) => (
                    <span
                      key={vip}
                      className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-xl clay-card text-xs font-medium text-[#1F1B18] dark:text-[#F4EEE6]"
                    >
                      <span>{vip}</span>
                      <button
                        type="button"
                        onClick={() => void handleRemoveVipEntry(vip)}
                        aria-label={`Remove ${vip} from VIP exclusion list`}
                        className="text-[#7A7066] hover:text-[#CA3838] dark:text-[#9A8E80] dark:hover:text-[#F58585]"
                      >
                        <X size={12} />
                      </button>
                    </span>
                  ))}
                </div>
              )}
            </div>
          )}
        </div>
      </div>
    </section>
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
      subtitle="JARVIS Phone Bridge, Audio Recording Vault & regional messaging"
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
                {unbriefedCount} New Recorded Call{unbriefedCount > 1 ? 's' : ''} in Audio Vault
              </p>
              <button
                type="button"
                onClick={() => {
                  setActiveTab('calls');
                  if (recentCalls[0]) {
                    void handleTogglePlayRecording(recentCalls[0]);
                  }
                }}
                className="min-h-[34px] px-3 rounded-xl clay-btn-teal text-xs font-semibold inline-flex items-center gap-1.5 whitespace-nowrap shrink-0"
              >
                <Play size={12} />
                <span>Listen Now</span>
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

        {/* TAB 1: CONTROLS & JARVIS PHONE BRIDGE */}
        {activeTab === 'controls' && (
          <div className="space-y-5">
            {renderJarvisPhoneBridgeCard()}

            {/* Autonomous Messaging Rules & Voice Override */}
            <section className="space-y-2">
              <SectionLabel>Messaging &amp; Override Rules</SectionLabel>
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

        {/* TAB 3: CALL RECORDINGS AUDIO VAULT */}
        {activeTab === 'calls' && (
          <div className="space-y-5">
            {/* Sculpted 3D Clay Audio Player Deck */}
            <section className="space-y-2">
              <div className="flex items-center justify-between px-1.5">
                <SectionLabel>Call Recordings Audio Vault</SectionLabel>
                <button
                  type="button"
                  onClick={() => {
                    haptics.light();
                    void syncCallRecordingsFromBridge().finally(() => void refreshState());
                  }}
                  className="text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9] inline-flex items-center gap-1"
                >
                  <RefreshCw size={11} />
                  <span>Sync JARVIS Phone Vault</span>
                </button>
              </div>

              {selectedVaultRecording ? (
                <div className="rounded-3xl clay-card p-4 space-y-4 border border-[#2C6769]/20 dark:border-[#63BEB9]/25">
                  {/* Active Recording Title & Metadata */}
                  <div className="flex items-start justify-between gap-3">
                    <div className="min-w-0 space-y-0.5">
                      <div className="flex items-center gap-2 flex-wrap">
                        <h3 className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                          {selectedVaultRecording.callerName || selectedVaultRecording.phoneNumber}
                        </h3>
                        <span className="text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9]">
                          {selectedVaultRecording.callType === 'OUTGOING' ||
                          selectedVaultRecording.direction === 'OUTBOUND'
                            ? 'Outgoing'
                            : 'Incoming'}
                        </span>
                        {selectedVaultRecording.aiHandled && (
                          <span className="text-[11px] font-semibold px-2 py-0.5 rounded-lg bg-[#2C6769]/12 dark:bg-[#63BEB9]/18 text-[#2C6769] dark:text-[#63BEB9]">
                            JARVIS AI Handled
                          </span>
                        )}
                      </div>
                      <p className="text-xs font-mono tabular-nums text-[#6B6259] dark:text-[#A89C8E]">
                        {selectedVaultRecording.phoneNumber} ·{' '}
                        {new Date(selectedVaultRecording.timestampMs).toLocaleString([], {
                          month: 'short',
                          day: 'numeric',
                          hour: '2-digit',
                          minute: '2-digit',
                        })}
                      </p>
                    </div>

                    {/* Earpiece / Speaker Output Route Toggle */}
                    <button
                      type="button"
                      onClick={() =>
                        void handleToggleOutputRoute(
                          !speakerOutputRoute,
                          selectedVaultRecording.id
                        )
                      }
                      className={`min-h-[38px] px-3 rounded-xl text-xs font-semibold inline-flex items-center gap-1.5 shrink-0 ${
                        speakerOutputRoute
                          ? 'clay-btn-teal text-white'
                          : 'clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6]'
                      }`}
                    >
                      {speakerOutputRoute ? <Volume2 size={13} /> : <Ear size={13} />}
                      <span>{speakerOutputRoute ? 'Speaker' : 'Earpiece'}</span>
                    </button>
                  </div>

                  {/* Sculpted 3D Clay Waveform & Progress Scrub Bar */}
                  <div className="rounded-2xl clay-inset px-3.5 py-3 space-y-2.5">
                    <div className="h-9 flex items-end justify-between gap-1 px-1">
                      {WAVEFORM_BARS.map((barHeight, idx) => {
                        const activeDuration = Math.max(
                          1,
                          playingRecordingId === selectedVaultRecording.id
                            ? playbackDurationSec || selectedVaultRecording.durationSeconds || 1
                            : selectedVaultRecording.durationSeconds || 1
                        );
                        const activeCurrent =
                          playingRecordingId === selectedVaultRecording.id ? playbackCurrentSec : 0;
                        const progressRatio = Math.min(1, Math.max(0, activeCurrent / activeDuration));
                        const barRatio = idx / WAVEFORM_BARS.length;
                        const isFilled = barRatio <= progressRatio && playingRecordingId === selectedVaultRecording.id;
                        return (
                          <span
                            key={idx}
                            style={{ height: `${Math.round(barHeight * 100)}%` }}
                            className={`flex-1 rounded-full transition-colors duration-150 ${
                              isFilled
                                ? 'bg-[#2C6769] dark:bg-[#63BEB9]'
                                : 'bg-[#1F1B18]/18 dark:bg-[#F4EEE6]/22'
                            }`}
                          />
                        );
                      })}
                    </div>

                    <input
                      type="range"
                      min={0}
                      max={Math.max(
                        1,
                        playingRecordingId === selectedVaultRecording.id
                          ? playbackDurationSec || selectedVaultRecording.durationSeconds || 1
                          : selectedVaultRecording.durationSeconds || 1
                      )}
                      step={1}
                      value={
                        playingRecordingId === selectedVaultRecording.id ? playbackCurrentSec : 0
                      }
                      aria-label="Scrub call recording audio progress"
                      style={
                        {
                          '--slider-pct': `${Math.min(
                            100,
                            Math.max(
                              0,
                              ((playingRecordingId === selectedVaultRecording.id
                                ? playbackCurrentSec
                                : 0) /
                                Math.max(
                                  1,
                                  playingRecordingId === selectedVaultRecording.id
                                    ? playbackDurationSec ||
                                        selectedVaultRecording.durationSeconds ||
                                        1
                                    : selectedVaultRecording.durationSeconds || 1
                                )) *
                                100
                            )
                          )}%`,
                        } as React.CSSProperties
                      }
                      onChange={(e) =>
                        void handleScrubToSeconds(
                          selectedVaultRecording,
                          Number(e.target.value)
                        )
                      }
                      className="clay-slider"
                    />

                    <div className="flex items-center justify-between text-[11px] font-mono tabular-nums text-[#5E544B] dark:text-[#C9BEB0]">
                      <span>
                        {formatAudioSeconds(
                          playingRecordingId === selectedVaultRecording.id ? playbackCurrentSec : 0
                        )}
                      </span>
                      <span>
                        {formatAudioSeconds(
                          playingRecordingId === selectedVaultRecording.id
                            ? playbackDurationSec || selectedVaultRecording.durationSeconds
                            : selectedVaultRecording.durationSeconds
                        )}
                      </span>
                    </div>
                  </div>

                  {/* Primary Transport Controls: -10s, Play/Pause, +10s, Speed (1x/1.5x/2x), Share, Delete */}
                  <div className="flex items-center justify-between gap-2 flex-wrap">
                    <div className="flex items-center gap-2">
                      <button
                        type="button"
                        onClick={() => void handleSeekOffset(selectedVaultRecording, -10)}
                        aria-label="Rewind 10 seconds"
                        className="min-h-[42px] px-3 rounded-2xl clay-btn-soft text-xs font-mono font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center gap-1"
                      >
                        <RotateCcw size={13} />
                        <span>-10s</span>
                      </button>

                      <button
                        type="button"
                        onClick={() => void handleTogglePlayRecording(selectedVaultRecording)}
                        aria-label={
                          playingRecordingId === selectedVaultRecording.id
                            ? 'Pause call recording'
                            : 'Play call recording'
                        }
                        className="min-h-[44px] px-4 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center gap-1.5"
                      >
                        {playingRecordingId === selectedVaultRecording.id ? (
                          <>
                            <Pause size={14} />
                            <span>Pause</span>
                          </>
                        ) : (
                          <>
                            <Play size={14} />
                            <span>Play Audio</span>
                          </>
                        )}
                      </button>

                      <button
                        type="button"
                        onClick={() => void handleSeekOffset(selectedVaultRecording, 10)}
                        aria-label="Fast-forward 10 seconds"
                        className="min-h-[42px] px-3 rounded-2xl clay-btn-soft text-xs font-mono font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center gap-1"
                      >
                        <RotateCw size={13} />
                        <span>+10s</span>
                      </button>
                    </div>

                    {/* Speed Selector: 1x / 1.5x / 2x */}
                    <div className="inline-flex items-center gap-1 rounded-2xl clay-inset p-1">
                      {PLAYBACK_SPEEDS.map((spd) => {
                        const active = playbackSpeed === spd;
                        return (
                          <button
                            key={spd}
                            type="button"
                            onClick={() =>
                              void handleChangePlaybackSpeed(spd, selectedVaultRecording.id)
                            }
                            className={`min-h-[32px] px-2.5 rounded-xl text-xs font-mono font-semibold transition-colors ${
                              active
                                ? 'clay-btn-teal text-white'
                                : 'text-[#5E544B] dark:text-[#C9BEB0]'
                            }`}
                          >
                            {spd}x
                          </button>
                        );
                      })}
                    </div>

                    {/* Share & Delete */}
                    <div className="flex items-center gap-1.5">
                      <button
                        type="button"
                        onClick={() => void handleShareRecording(selectedVaultRecording)}
                        aria-label="Share call recording"
                        className="min-h-[42px] px-3 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center gap-1"
                      >
                        <Share2 size={13} />
                        <span>Share</span>
                      </button>
                      <button
                        type="button"
                        onClick={() =>
                          void handlePlaybackCommand('delete', selectedVaultRecording.id)
                        }
                        aria-label="Delete call recording"
                        className="min-h-[42px] px-3 rounded-2xl clay-btn-soft text-xs font-semibold text-[#5E544B] hover:text-[#CA3838] dark:text-[#C9BEB0] dark:hover:text-[#F58585] inline-flex items-center gap-1"
                      >
                        <Trash2 size={13} />
                        <span>Delete</span>
                      </button>
                    </div>
                  </div>
                </div>
              ) : (
                <ClayEmptyState
                  icon={<PhoneCall size={20} />}
                  title="Audio Vault is empty"
                  description="Full call audio recordings captured by JARVIS Phone and local AI duplex fallback appear here for direct playback."
                  accent="teal"
                />
              )}
            </section>

            {playbackNotice && (
              <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] px-1.5">{playbackNotice}</p>
            )}

            {/* Saved Recordings List (Pure Audio Vault - No Text Summary Boxes) */}
            {recentCalls.length > 0 && (
              <section className="space-y-2">
                <div className="flex items-center justify-between px-1.5">
                  <SectionLabel>Saved Call Recordings ({recentCalls.length})</SectionLabel>
                  <span className="text-[11px] font-mono text-[#6B6259] dark:text-[#A89C8E]">
                    Direct Audio Stream
                  </span>
                </div>

                <div className="space-y-3">
                  {recentCalls.map((rec) => {
                    const isPlayingThis = playingRecordingId === rec.id;
                    const isSelectedInDeck = selectedVaultRecording?.id === rec.id;
                    const transcriptList = Array.isArray(rec.transcript) ? rec.transcript : [];
                    const isTranscriptOpen = Boolean(expandedTranscriptIds[rec.id]);
                    return (
                      <div
                        key={rec.id}
                        onClick={() => setActiveVaultRecId(rec.id)}
                        className={`rounded-3xl clay-card p-4 space-y-2.5 transition-colors cursor-pointer ${
                          isSelectedInDeck
                            ? 'border border-[#2C6769]/35 dark:border-[#63BEB9]/40'
                            : ''
                        }`}
                      >
                        <div className="flex items-start justify-between gap-3">
                          <div className="min-w-0 space-y-0.5">
                            <div className="flex items-center gap-2 flex-wrap">
                              <span className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                                {rec.callerName || rec.phoneNumber}
                              </span>
                              <span className="text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9]">
                                {rec.callType === 'OUTGOING' || rec.direction === 'OUTBOUND'
                                  ? 'Outgoing'
                                  : 'Incoming'}
                              </span>
                              <span className="text-[11px] font-mono tabular-nums text-[#5E544B] dark:text-[#C9BEB0]">
                                · {formatAudioSeconds(rec.durationSeconds)}
                              </span>
                              {rec.aiHandled && (
                                <span className="text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9]">
                                  · AI Handled
                                </span>
                              )}
                              {!rec.isBriefed && (
                                <span className="text-[11px] font-semibold text-[#C94B30] dark:text-[#F5A087]">
                                  · Unplayed
                                </span>
                              )}
                            </div>
                            <p className="text-xs font-mono tabular-nums text-[#5E544B] dark:text-[#C9BEB0]">
                              {rec.phoneNumber} · {rec.telecomCircle || 'Regional'} ·{' '}
                              {rec.detectedLanguage} · SIM {rec.simSlot}
                            </p>
                          </div>

                          <div
                            className="flex items-center gap-1.5 shrink-0"
                            onClick={(e) => e.stopPropagation()}
                          >
                            <button
                              type="button"
                              onClick={() => void handleTogglePlayRecording(rec)}
                              aria-label={
                                isPlayingThis ? 'Pause call recording' : 'Play call recording'
                              }
                              className="w-10 h-10 rounded-xl clay-btn-teal flex items-center justify-center"
                            >
                              {isPlayingThis ? <Pause size={14} /> : <Play size={14} />}
                            </button>
                            <button
                              type="button"
                              onClick={() => void handleShareRecording(rec)}
                              aria-label="Share call recording"
                              className="w-10 h-10 rounded-xl clay-btn-soft flex items-center justify-center text-[#5E544B] dark:text-[#C9BEB0]"
                            >
                              <Share2 size={14} />
                            </button>
                            <button
                              type="button"
                              onClick={() => void handlePlaybackCommand('delete', rec.id)}
                              aria-label="Delete call recording"
                              className="w-10 h-10 rounded-xl clay-btn-soft flex items-center justify-center text-[#5E544B] hover:text-[#CA3838] dark:text-[#C9BEB0] dark:hover:text-[#F58585]"
                            >
                              <Trash2 size={14} />
                            </button>
                          </div>
                        </div>

                        {transcriptList.length > 0 && (
                          <div
                            className="space-y-2 pt-1"
                            onClick={(e) => e.stopPropagation()}
                          >
                            <button
                              type="button"
                              onClick={() => toggleTranscriptExpanded(rec.id)}
                              className="min-h-[32px] px-3 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9]"
                            >
                              {isTranscriptOpen
                                ? `Hide Live Dialogue Log (${transcriptList.length})`
                                : `View Live Dialogue Log (${transcriptList.length})`}
                            </button>
                            {isTranscriptOpen && (
                              <div className="rounded-2xl clay-inset p-3 space-y-2 max-h-52 overflow-y-auto custom-scrollbar">
                                {transcriptList.map((turn, tIdx) => (
                                  <div
                                    key={`${turn.timestampMs}-${tIdx}`}
                                    className="text-xs leading-relaxed"
                                  >
                                    <span
                                      className={`font-semibold mr-1.5 ${
                                        turn.speaker === 'JARVIS'
                                          ? 'text-[#2C6769] dark:text-[#63BEB9]'
                                          : 'text-[#C94B30] dark:text-[#F07A5B]'
                                      }`}
                                    >
                                      {turn.speaker === 'JARVIS'
                                        ? assistantInput || 'JARVIS'
                                        : rec.callerName || 'Caller'}
                                      :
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
          </div>
        )}

        {/* TAB 4: IDENTITY */}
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
                    Auto-detects your system display name plus any custom handle you add (e.g.
                    MR.RUPAM on Instagram or WhatsApp) so JARVIS never replies to its own sent
                    messages.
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
                      placeholder="e.g. MR.RUPAM, @rupam_k"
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

        {/* TAB 5: DEVICE PERMISSIONS */}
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
                          'Configure required Android permissions so the JARVIS Phone Bridge and autonomous messaging replies remain active in the background.'}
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
                description="JARVIS Phone Bridge binding, call audio capture, accessibility, and notification permissions are configured directly on your Android device."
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
