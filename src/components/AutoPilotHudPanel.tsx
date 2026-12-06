import React, { useState, useEffect, useCallback, useRef } from 'react';
import {
  PhoneCall,
  PhoneOutgoing,
  PhoneIncoming,
  ShieldCheck,
  Volume2,
  Play,
  Pause,
  RotateCcw,
  SkipForward,
  Trash2,
  Sliders,
  X,
  Mic,
  Check,
  ExternalLink,
  MapPin,
  Languages,
  ListChecks,
} from 'lucide-react';
import {
  loadAutoPilotState,
  saveAutoPilotConfig,
  evaluateVoiceOverrideCommand,
  controlCallRecordingPlayback,
  openOemPermissionScreen,
  openNativeAutoPilotSettingsScreen,
  recordSimulatedAutonomousCallForTesting,
  buildPersonalizedCallGreeting,
  resolvePreCallRegionAndLanguage,
  startOutboundAutonomousAiCall,
  simulateIncomingAiCall,
  loadContactLanguageMemories,
  type AutoPilotConfigState,
  type PreCallGeoLanguageResolution,
  type ContactLanguageMemoryItem,
} from '../lib/automationBridge';
import { isNativeApp } from '../lib/apiConfig';

interface AutoPilotHudPanelProps {
  onSpeakText?: (text: string) => void;
}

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

export const AutoPilotHudPanel: React.FC<AutoPilotHudPanelProps> = ({ onSpeakText }) => {
  const [isOpen, setIsOpen] = useState(false);
  const [state, setState] = useState<AutoPilotConfigState | null>(null);
  const [nameInput, setNameInput] = useState('Rupam');
  const [honorificInput, setHonorificInput] = useState('Sir');
  const [assistantInput, setAssistantInput] = useState('JARVIS');
  const [activeSection, setActiveSection] = useState<'controls' | 'briefing' | 'identity' | 'oem'>(
    'controls'
  );
  const identityInitializedRef = useRef(false);

  // Bidirectional AI Call & Pre-Call Geo-Location Launcher state
  const [targetContactInput, setTargetContactInput] = useState('Arindam Roy');
  const [phoneInput, setPhoneInput] = useState('+91 98300 12345');
  const [goalInput, setGoalInput] = useState('confirm today 5 PM project review meeting');
  const [languageOverrideInput, setLanguageOverrideInput] = useState<string>('');
  const [geoPreview, setGeoPreview] = useState<PreCallGeoLanguageResolution | null>(null);
  const [contactMemories, setContactMemories] = useState<ContactLanguageMemoryItem[]>([]);

  const refreshState = useCallback(async () => {
    const loaded = await loadAutoPilotState();
    setState(loaded);
    if (!identityInitializedRef.current) {
      setNameInput(loaded.userName);
      setHonorificInput(loaded.userHonorific || 'None');
      setAssistantInput(loaded.assistantName);
      identityInitializedRef.current = true;
    }
    setContactMemories(loadContactLanguageMemories());
  }, []);

  useEffect(() => {
    void refreshState();
    const timer = window.setInterval(refreshState, 4000);
    return () => window.clearInterval(timer);
  }, [refreshState]);

  useEffect(() => {
    if (!isOpen) return;
    let active = true;
    const debounceId = window.setTimeout(() => {
      void resolvePreCallRegionAndLanguage(
        phoneInput,
        languageOverrideInput || null
      ).then((res) => {
        if (active) setGeoPreview(res);
      });
    }, 150);
    return () => {
      active = false;
      window.clearTimeout(debounceId);
    };
  }, [isOpen, phoneInput, languageOverrideInput, contactMemories.length]);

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

  const handleToggleAutoPilot = async (enabled: boolean) => {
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
    const updated = await saveAutoPilotConfig({ pickupDelaySeconds: seconds });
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
        ? 'Activated via HUD Voice Override control'
        : 'Cleared via HUD Voice Override control',
    });
    setState(res.config);
    if (res.spokenConfirmation && onSpeakText) {
      onSpeakText(res.spokenConfirmation);
    }
  };

  const handlePlaybackCommand = async (action: string, recordingId?: number) => {
    await controlCallRecordingPlayback(action, recordingId);
    await refreshState();
  };

  const handleStartOutboundAiCall = async () => {
    await startOutboundAutonomousAiCall({
      targetContact: targetContactInput,
      phoneNumber: phoneInput,
      conversationGoal: goalInput,
      explicitLanguageOverride: languageOverrideInput || undefined,
    });
    setIsOpen(false);
  };

  const handleSimulateIncomingRing = async () => {
    await simulateIncomingAiCall({
      callerName: targetContactInput || 'Incoming Caller',
      phoneNumber: phoneInput || '+91 98300 12345',
      simSlot: 1,
    });
    setIsOpen(false);
  };

  const handleSimulateUnbriefedCall = async () => {
    const geo = await resolvePreCallRegionAndLanguage(phoneInput, null);
    recordSimulatedAutonomousCallForTesting({
      direction: 'INBOUND',
      callerName: targetContactInput || 'Rahul Sharma',
      phoneNumber: phoneInput || '+91 98300 12345',
      telecomCircle: geo.telecomCircle,
      preResolvedLanguage: geo.resolvedLanguageCode,
      filePath: '/data/user/0/com.jarvis.assistant/files/jarvis_recordings/call_rahul_silent.wav',
      timestampMs: Date.now(),
      durationSeconds: 38,
      detectedLanguage: geo.resolvedLanguageCode,
      detectedEmotion: 'URGENT_PANICKED',
      simSlot: 1,
      recordingMode: 'STANDALONE_NATIVE_DSP',
      conversationGoal: goalInput,
      summaryText: `Autonomous call with ${targetContactInput || 'Rahul Sharma'} (${geo.telecomCircle}) handled in ${geo.languageLabel}.`,
      actionItems: [
        `Call back ${targetContactInput || 'Rahul Sharma'} regarding: ${goalInput}`,
        `Verified Telecom Circle: ${geo.telecomCircle} (${geo.languageLabel})`,
      ],
      callOutcome: 'COMPLETED',
      isBriefed: false,
    });
    const refreshed = await loadAutoPilotState();
    setState(refreshed);
    setActiveSection('briefing');
    if (refreshed.briefing?.proactivePromptText && onSpeakText) {
      onSpeakText(refreshed.briefing.proactivePromptText);
    }
  };

  const unbriefedCount = state?.briefing?.unbriefedCount || 0;
  const isOverrideOn = Boolean(state?.voiceOverrideActive);
  const isAnyAutoOn =
    Boolean(state?.effectiveAutoPilotActive) || Boolean(state?.effectiveCallAssistantActive);

  const liveGreetingPreview = buildPersonalizedCallGreeting(
    nameInput,
    honorificInput === 'None' ? '' : honorificInput,
    assistantInput,
    geoPreview?.resolvedLanguageCode || 'hi-IN'
  );

  return (
    <>
      {/* Compact Trigger Button + Proactive Return Briefing Banner */}
      <div className="flex items-center gap-2">
        <button
          type="button"
          onClick={() => setIsOpen(true)}
          className={`inline-flex items-center gap-2 px-3 py-1.5 rounded-lg text-xs font-medium border transition-colors whitespace-nowrap shrink-0 ${
            isOverrideOn
              ? 'bg-amber-500/15 text-amber-700 dark:text-amber-300 border-amber-500/40'
              : isAnyAutoOn
                ? 'bg-cyan-500/15 text-cyan-700 dark:text-cyan-300 border-cyan-500/40'
                : 'bg-slate-100 dark:bg-slate-800/90 text-slate-700 dark:text-slate-200 border-slate-200 dark:border-slate-700 hover:bg-slate-200 dark:hover:bg-slate-800'
          }`}
          title="Open JARVIS Autonomous Communication Engine Drawer"
        >
          <PhoneCall className="w-3.5 h-3.5 shrink-0" />
          <span>
            {isOverrideOn
              ? 'Voice Override Active'
              : isAnyAutoOn
                ? `Auto-Pilot (${state?.pickupDelaySeconds ?? 12}s)`
                : 'Auto-Pilot'}
          </span>
          {unbriefedCount > 0 && (
            <span className="font-mono tabular-nums text-[11px] font-semibold text-amber-600 dark:text-amber-400">
              · {unbriefedCount} Call{unbriefedCount > 1 ? 's' : ''}
            </span>
          )}
        </button>
      </div>

      {/* Slide-Over Compact Unified Auto-Pilot HUD Drawer */}
      {isOpen && (
        <div
          className="fixed inset-0 z-50 flex justify-end bg-black/50 backdrop-blur-xs"
          onClick={() => setIsOpen(false)}
        >
          <aside
            className="w-full max-w-md h-full bg-white dark:bg-slate-950 text-slate-900 dark:text-slate-100 border-l border-slate-200 dark:border-slate-800 flex flex-col overflow-hidden"
            onClick={(e) => e.stopPropagation()}
          >
            {/* Top Drawer Header */}
            <div className="flex items-center justify-between px-5 py-4 border-b border-slate-200 dark:border-slate-800">
              <div>
                <h2 className="text-base font-semibold tracking-tight text-slate-900 dark:text-slate-100">
                  Autonomous Bidirectional AI Calling
                </h2>
                <p className="text-xs text-slate-500 dark:text-slate-400">
                  {state?.formattedUserTitle || 'Rupam Sir'} · Pre-Call Geo-Location Engine
                </p>
              </div>
              <button
                type="button"
                onClick={() => setIsOpen(false)}
                className="p-2 rounded-lg text-slate-500 hover:text-slate-900 dark:hover:text-slate-100 hover:bg-slate-100 dark:hover:bg-slate-900 transition-colors"
                aria-label="Close Auto-Pilot Drawer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            {/* Active Voice Override Banner */}
            {isOverrideOn && (
              <div className="px-5 py-3 bg-amber-500/10 border-b border-amber-500/30 flex items-center justify-between gap-3">
                <div className="min-w-0">
                  <p className="text-xs font-semibold text-amber-700 dark:text-amber-300">
                    Voice Override Active · Full Autonomous Mode
                  </p>
                  <p className="text-[11px] text-amber-700/80 dark:text-amber-200/80 truncate">
                    {state?.voiceOverrideReason ||
                      'Activated by voice command — overriding OFF toggles.'}
                  </p>
                </div>
                <button
                  type="button"
                  onClick={() => handleVoiceOverrideToggle(false)}
                  className="px-3 py-1.5 rounded-md text-xs font-medium bg-amber-600 text-white hover:bg-amber-500 transition-colors whitespace-nowrap shrink-0"
                >
                  Clear Override
                </button>
              </div>
            )}

            {/* Proactive Unbriefed Call Audio Return Alert */}
            {unbriefedCount > 0 && state?.briefing?.proactivePromptText && (
              <div className="px-5 py-3 bg-cyan-500/10 border-b border-cyan-500/30 flex flex-col gap-2">
                <div className="flex items-center justify-between">
                  <span className="text-xs font-semibold text-cyan-700 dark:text-cyan-300">
                    Return Audio Briefing Ready · {unbriefedCount} Recorded Call
                    {unbriefedCount > 1 ? 's' : ''}
                  </span>
                  <button
                    type="button"
                    onClick={() => handlePlaybackCommand('play')}
                    className="inline-flex items-center gap-1.5 px-3 py-1 rounded-md text-xs font-medium bg-cyan-600 text-white hover:bg-cyan-500 transition-colors whitespace-nowrap shrink-0"
                  >
                    <Play className="w-3 h-3" />
                    <span>Play Recording</span>
                  </button>
                </div>
                <p className="text-xs text-slate-700 dark:text-slate-200 leading-relaxed">
                  “{state.briefing.proactivePromptText}”
                </p>
              </div>
            )}

            {/* Segmented Section Tabs */}
            <div className="grid grid-cols-4 gap-1 p-2 bg-slate-100 dark:bg-slate-900 border-b border-slate-200 dark:border-slate-800">
              <button
                type="button"
                onClick={() => setActiveSection('controls')}
                className={`px-2.5 py-1.5 text-xs font-medium rounded-md transition-colors whitespace-nowrap ${
                  activeSection === 'controls'
                    ? 'bg-white dark:bg-slate-800 text-slate-900 dark:text-slate-100 shadow-2xs'
                    : 'text-slate-600 dark:text-slate-400 hover:text-slate-900 dark:hover:text-slate-200'
                }`}
              >
                Auto-Pilot
              </button>
              <button
                type="button"
                onClick={() => setActiveSection('briefing')}
                className={`px-2.5 py-1.5 text-xs font-medium rounded-md transition-colors whitespace-nowrap ${
                  activeSection === 'briefing'
                    ? 'bg-white dark:bg-slate-800 text-slate-900 dark:text-slate-100 shadow-2xs'
                    : 'text-slate-600 dark:text-slate-400 hover:text-slate-900 dark:hover:text-slate-200'
                }`}
              >
                Call Audio ({unbriefedCount})
              </button>
              <button
                type="button"
                onClick={() => setActiveSection('identity')}
                className={`px-2.5 py-1.5 text-xs font-medium rounded-md transition-colors whitespace-nowrap ${
                  activeSection === 'identity'
                    ? 'bg-white dark:bg-slate-800 text-slate-900 dark:text-slate-100 shadow-2xs'
                    : 'text-slate-600 dark:text-slate-400 hover:text-slate-900 dark:hover:text-slate-200'
                }`}
              >
                Identity
              </button>
              <button
                type="button"
                onClick={() => setActiveSection('oem')}
                className={`px-2.5 py-1.5 text-xs font-medium rounded-md transition-colors whitespace-nowrap ${
                  activeSection === 'oem'
                    ? 'bg-white dark:bg-slate-800 text-slate-900 dark:text-slate-100 shadow-2xs'
                    : 'text-slate-600 dark:text-slate-400 hover:text-slate-900 dark:hover:text-slate-200'
                }`}
              >
                OEM Health
              </button>
            </div>

            {/* Scrollable Body */}
            <div className="flex-1 overflow-y-auto p-5 space-y-5">
              {activeSection === 'controls' && (
                <>
                  {/* Bidirectional AI Call & Pre-Call Geo-Location Launcher */}
                  <div className="p-4 rounded-xl border border-cyan-500/30 bg-cyan-500/5 space-y-3">
                    <div className="flex items-center justify-between gap-2">
                      <div>
                        <h3 className="text-xs font-semibold text-slate-900 dark:text-slate-100">
                          Bidirectional AI Calling & Pre-Call Geo-Location
                        </h3>
                        <p className="text-[11px] text-slate-500 dark:text-slate-400">
                          Resolves Telecom Circle & pre-warms regional AI voice before STATE_ACTIVE
                        </p>
                      </div>
                    </div>

                    <div className="grid grid-cols-2 gap-2">
                      <div className="space-y-1">
                        <label className="text-[11px] text-slate-500 dark:text-slate-400">
                          Contact Name
                        </label>
                        <input
                          type="text"
                          value={targetContactInput}
                          onChange={(e) => setTargetContactInput(e.target.value)}
                          className="w-full px-2.5 py-1.5 rounded-lg text-xs border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900"
                          placeholder="Arindam Roy"
                        />
                      </div>
                      <div className="space-y-1">
                        <label className="text-[11px] text-slate-500 dark:text-slate-400">
                          Phone Number (Telecom Prefix)
                        </label>
                        <input
                          type="text"
                          value={phoneInput}
                          onChange={(e) => setPhoneInput(e.target.value)}
                          className="w-full px-2.5 py-1.5 rounded-lg text-xs font-mono border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900"
                          placeholder="+91 98300 12345"
                        />
                      </div>
                    </div>

                    {/* Quick Indian Telecom Circle Presets */}
                    <div className="flex flex-wrap gap-1.5">
                      {[
                        { label: 'WB (+91 98300)', num: '+91 98300 12345', name: 'Arindam Roy' },
                        { label: 'Mumbai (+91 98200)', num: '+91 98200 12345', name: 'Vikram Patil' },
                        { label: 'TN (+91 98400)', num: '+91 98400 12345', name: 'Karthik Rajan' },
                        { label: 'Gujarat (+91 98250)', num: '+91 98250 12345', name: 'Chirag Patel' },
                        { label: 'US (+1 415)', num: '+1 415 555 0199', name: 'David Miller' },
                      ].map((preset) => (
                        <button
                          key={preset.label}
                          type="button"
                          onClick={() => {
                            setPhoneInput(preset.num);
                            setTargetContactInput(preset.name);
                          }}
                          className="px-2 py-1 rounded-md text-[11px] border border-slate-200 dark:border-slate-800 hover:bg-slate-100 dark:hover:bg-slate-800 transition-colors"
                        >
                          {preset.label}
                        </button>
                      ))}
                    </div>

                    {/* Live Pre-Call Telecom Circle Resolution Card */}
                    {geoPreview && (
                      <div className="p-2.5 rounded-lg bg-slate-100 dark:bg-slate-900 border border-slate-200 dark:border-slate-800 flex flex-wrap items-center justify-between gap-2 text-xs">
                        <div className="inline-flex items-center gap-1.5">
                          <MapPin className="w-3.5 h-3.5 text-cyan-600 dark:text-cyan-400" />
                          <span className="font-medium">{geoPreview.telecomCircle}</span>
                        </div>
                        <div className="inline-flex items-center gap-1.5">
                          <Languages className="w-3.5 h-3.5 text-amber-600 dark:text-amber-400" />
                          <span className="font-semibold text-cyan-700 dark:text-cyan-300">
                            {geoPreview.languageLabel}
                          </span>
                          <span className="text-[10px] font-mono text-slate-500">
                            ({geoPreview.resolutionSource})
                          </span>
                        </div>
                      </div>
                    )}

                    <div className="grid grid-cols-3 gap-2">
                      <div className="col-span-2 space-y-1">
                        <label className="text-[11px] text-slate-500 dark:text-slate-400">
                          Outbound Conversation Goal / Topic
                        </label>
                        <input
                          type="text"
                          value={goalInput}
                          onChange={(e) => setGoalInput(e.target.value)}
                          className="w-full px-2.5 py-1.5 rounded-lg text-xs border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900"
                          placeholder="ask about 5 PM meeting"
                        />
                      </div>
                      <div className="space-y-1">
                        <label className="text-[11px] text-slate-500 dark:text-slate-400">
                          Override Lang
                        </label>
                        <select
                          value={languageOverrideInput}
                          onChange={(e) => setLanguageOverrideInput(e.target.value)}
                          className="w-full px-2 py-1.5 rounded-lg text-xs border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900"
                        >
                          <option value="">Auto (Geo)</option>
                          <option value="bn-IN">Bengali</option>
                          <option value="hi-IN">Hindi</option>
                          <option value="en-IN">English</option>
                          <option value="mr-IN">Marathi</option>
                          <option value="ta-IN">Tamil</option>
                          <option value="gu-IN">Gujarati</option>
                          <option value="te-IN">Telugu</option>
                          <option value="kn-IN">Kannada</option>
                          <option value="ml-IN">Malayalam</option>
                          <option value="pa-IN">Punjabi</option>
                          <option value="or-IN">Odia</option>
                        </select>
                      </div>
                    </div>

                    <div className="grid grid-cols-2 gap-2 pt-1">
                      <button
                        type="button"
                        onClick={() => void handleStartOutboundAiCall()}
                        className="inline-flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg text-xs font-semibold bg-cyan-600 text-white hover:bg-cyan-500 transition-colors"
                      >
                        <PhoneOutgoing className="w-3.5 h-3.5" />
                        <span>Outbound AI Call</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => void handleSimulateIncomingRing()}
                        className="inline-flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg text-xs font-semibold bg-emerald-600 text-white hover:bg-emerald-500 transition-colors"
                      >
                        <PhoneIncoming className="w-3.5 h-3.5" />
                        <span>Incoming AI Call</span>
                      </button>
                    </div>
                  </div>

                  {/* Voice Command Override Quick Trigger */}
                  <div className="p-4 rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50/70 dark:bg-slate-900/60 space-y-2.5">
                    <div className="flex items-center justify-between gap-2">
                      <div>
                        <h3 className="text-xs font-semibold text-slate-900 dark:text-slate-100">
                          Voice Command Override Engine
                        </h3>
                        <p className="text-[11px] text-slate-500 dark:text-slate-400">
                          Forces Full Autonomous Auto-Reply even when manual toggles are OFF
                        </p>
                      </div>
                      <button
                        type="button"
                        onClick={() => handleVoiceOverrideToggle(!isOverrideOn)}
                        className={`px-3 py-1.5 rounded-lg text-xs font-medium transition-colors whitespace-nowrap shrink-0 ${
                          isOverrideOn
                            ? 'bg-amber-600 text-white hover:bg-amber-500'
                            : 'bg-slate-900 dark:bg-slate-800 text-white hover:bg-slate-800 dark:hover:bg-slate-700'
                        }`}
                      >
                        {isOverrideOn ? 'Deactivate Override' : 'Activate Override'}
                      </button>
                    </div>
                    <p className="text-[11px] text-slate-500 dark:text-slate-400">
                      Voice trigger: “जो भी मैसेज या कॉल आए, तुम खुद देख के रिप्लाई कर देना” or
                      “Call Arindam and talk about the 5 PM meeting”
                    </p>
                  </div>

                  {/* Message Auto-Pilot Master Control */}
                  <div className="p-4 rounded-xl border border-slate-200 dark:border-slate-800 space-y-3">
                    <div className="flex items-center justify-between">
                      <div>
                        <h3 className="text-sm font-semibold text-slate-900 dark:text-slate-100">
                          Message Auto-Pilot Mode
                        </h3>
                        <p className="text-xs text-slate-500 dark:text-slate-400">
                          Monitors notifications, auto-scrolls chat history & replies
                        </p>
                      </div>
                      <button
                        type="button"
                        role="switch"
                        aria-checked={Boolean(state?.autoPilotEnabled)}
                        onClick={() => handleToggleAutoPilot(!state?.autoPilotEnabled)}
                        className={`px-3 py-1.5 rounded-lg text-xs font-medium transition-colors ${
                          state?.autoPilotEnabled
                            ? 'bg-cyan-600 text-white'
                            : 'bg-slate-200 dark:bg-slate-800 text-slate-700 dark:text-slate-300'
                        }`}
                      >
                        {state?.autoPilotEnabled ? 'Enabled' : 'Disabled'}
                      </button>
                    </div>

                    <div className="grid grid-cols-2 gap-2 pt-1">
                      <button
                        type="button"
                        onClick={() => handleMessagingModeChange('full_autonomous')}
                        className={`px-3 py-2 rounded-lg text-xs font-medium border transition-colors whitespace-nowrap ${
                          state?.messagingMode === 'full_autonomous'
                            ? 'bg-cyan-500/15 border-cyan-500/50 text-cyan-700 dark:text-cyan-300'
                            : 'border-slate-200 dark:border-slate-800 text-slate-600 dark:text-slate-400'
                        }`}
                      >
                        Full Auto-Reply
                      </button>
                      <button
                        type="button"
                        onClick={() => handleMessagingModeChange('ask_before_replying')}
                        className={`px-3 py-2 rounded-lg text-xs font-medium border transition-colors whitespace-nowrap ${
                          state?.messagingMode === 'ask_before_replying'
                            ? 'bg-cyan-500/15 border-cyan-500/50 text-cyan-700 dark:text-cyan-300'
                            : 'border-slate-200 dark:border-slate-800 text-slate-600 dark:text-slate-400'
                        }`}
                      >
                        Ask Before Replying
                      </button>
                    </div>
                  </div>

                  {/* Autonomous Call Assistant & Ring Delay Slider */}
                  <div className="p-4 rounded-xl border border-slate-200 dark:border-slate-800 space-y-3">
                    <div className="flex items-center justify-between">
                      <div>
                        <h3 className="text-sm font-semibold text-slate-900 dark:text-slate-100">
                          Autonomous Inbound Call Assistant
                        </h3>
                        <p className="text-xs text-slate-500 dark:text-slate-400">
                          Pre-answer internal silent recording + Pre-Call Geo-Language AI
                        </p>
                      </div>
                      <button
                        type="button"
                        role="switch"
                        aria-checked={Boolean(state?.callAssistantEnabled)}
                        onClick={() => handleToggleCallAssistant(!state?.callAssistantEnabled)}
                        className={`px-3 py-1.5 rounded-lg text-xs font-medium transition-colors ${
                          state?.callAssistantEnabled
                            ? 'bg-cyan-600 text-white'
                            : 'bg-slate-200 dark:bg-slate-800 text-slate-700 dark:text-slate-300'
                        }`}
                      >
                        {state?.callAssistantEnabled ? 'Enabled' : 'Disabled'}
                      </button>
                    </div>

                    <div className="space-y-1.5 pt-1">
                      <div className="flex items-center justify-between text-xs">
                        <span className="text-slate-600 dark:text-slate-300">
                          Auto-Answer Ring Delay
                        </span>
                        <span className="font-mono tabular-nums font-semibold text-cyan-600 dark:text-cyan-400">
                          {state?.pickupDelaySeconds ?? 12}s (5s–25s)
                        </span>
                      </div>
                      <input
                        type="range"
                        min={5}
                        max={25}
                        step={1}
                        value={state?.pickupDelaySeconds ?? 12}
                        onChange={(e) => handlePickupDelayChange(Number(e.target.value))}
                        className="w-full accent-cyan-500"
                      />
                      <p className="text-[11px] text-slate-500 dark:text-slate-400">
                        Starts internal silent recording 450ms before pickup; or tap “Let JARVIS
                        Handle” on any live incoming call.
                      </p>
                    </div>
                  </div>

                  {/* Whitelisted Messaging Apps */}
                  <div className="p-4 rounded-xl border border-slate-200 dark:border-slate-800 space-y-2.5">
                    <h3 className="text-xs font-semibold text-slate-900 dark:text-slate-100">
                      Whitelisted Messaging Apps
                    </h3>
                    <div className="space-y-1.5">
                      {SUPPORTED_CHAT_APPS.map((app) => {
                        const checked = Boolean(state?.whitelistedPackages.includes(app.pkg));
                        return (
                          <button
                            key={app.pkg}
                            type="button"
                            onClick={() => handleToggleAppWhitelist(app.pkg)}
                            className="w-full flex items-center justify-between px-3 py-2 rounded-lg border border-slate-200 dark:border-slate-800 hover:bg-slate-50 dark:hover:bg-slate-900 transition-colors text-left"
                          >
                            <div>
                              <p className="text-xs font-medium text-slate-900 dark:text-slate-100">
                                {app.label}
                              </p>
                              <p className="text-[11px] font-mono text-slate-500">{app.pkg}</p>
                            </div>
                            <span
                              className={`w-5 h-5 rounded-md flex items-center justify-center ${
                                checked
                                  ? 'bg-cyan-600 text-white'
                                  : 'border border-slate-300 dark:border-slate-700'
                              }`}
                            >
                              {checked && <Check className="w-3.5 h-3.5" />}
                            </span>
                          </button>
                        );
                      })}
                    </div>
                  </div>
                </>
              )}

              {activeSection === 'briefing' && (
                <div className="space-y-4">
                  <div className="p-4 rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50/70 dark:bg-slate-900/60 space-y-3">
                    <div className="flex items-center justify-between">
                      <div>
                        <h3 className="text-sm font-semibold text-slate-900 dark:text-slate-100">
                          Recorded Call Audio & Structured Action Items
                        </h3>
                        <p className="text-xs text-slate-500 dark:text-slate-400">
                          Pre-answer WAV audio playback + structured action items & language memory
                        </p>
                      </div>
                      <button
                        type="button"
                        onClick={() => void handleSimulateUnbriefedCall()}
                        className="px-2.5 py-1.5 rounded-lg text-xs font-medium bg-slate-900 dark:bg-slate-800 text-white hover:bg-slate-800 transition-colors whitespace-nowrap shrink-0"
                      >
                        Test Call Arrival
                      </button>
                    </div>

                    {/* Playback Transport Controls */}
                    <div className="flex items-center gap-2 pt-1">
                      <button
                        type="button"
                        onClick={() => handlePlaybackCommand('play')}
                        className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium bg-cyan-600 text-white hover:bg-cyan-500 transition-colors"
                      >
                        <Play className="w-3.5 h-3.5" />
                        <span>Play</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => handlePlaybackCommand('pause')}
                        className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium border border-slate-200 dark:border-slate-800 hover:bg-slate-100 dark:hover:bg-slate-800 transition-colors"
                      >
                        <Pause className="w-3.5 h-3.5" />
                        <span>Pause</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => handlePlaybackCommand('replay')}
                        className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium border border-slate-200 dark:border-slate-800 hover:bg-slate-100 dark:hover:bg-slate-800 transition-colors"
                      >
                        <RotateCcw className="w-3.5 h-3.5" />
                        <span>Replay</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => handlePlaybackCommand('next')}
                        className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium border border-slate-200 dark:border-slate-800 hover:bg-slate-100 dark:hover:bg-slate-800 transition-colors"
                      >
                        <SkipForward className="w-3.5 h-3.5" />
                        <span>Next</span>
                      </button>
                    </div>
                  </div>

                  {/* Learned Contact Language Memory DB */}
                  {contactMemories.length > 0 && (
                    <div className="p-3.5 rounded-xl border border-slate-200 dark:border-slate-800 space-y-2">
                      <div className="flex items-center justify-between">
                        <span className="text-xs font-semibold text-slate-900 dark:text-slate-100">
                          Learned Contact Language Memory (Priority #2)
                        </span>
                        <span className="text-[11px] font-mono text-cyan-600 dark:text-cyan-400">
                          {contactMemories.length} Saved
                        </span>
                      </div>
                      <div className="space-y-1.5">
                        {contactMemories.slice(0, 4).map((mem) => (
                          <div
                            key={mem.normalizedNumber}
                            className="px-2.5 py-1.5 rounded-lg bg-slate-50 dark:bg-slate-900 flex items-center justify-between text-xs"
                          >
                            <span className="font-medium truncate">
                              {mem.contactName || mem.normalizedNumber}{' '}
                              <span className="text-[11px] font-mono text-slate-400">
                                ({mem.telecomCircle})
                              </span>
                            </span>
                            <span className="font-mono text-[11px] font-semibold text-cyan-600 dark:text-cyan-400">
                              {mem.preferredLanguage} · SIM {mem.lastUsedSimSlot}
                            </span>
                          </div>
                        ))}
                      </div>
                    </div>
                  )}

                  {/* Recorded Call & Structured Action Items List */}
                  <div className="space-y-2.5">
                    {(state?.briefing?.recentCalls || []).length === 0 ? (
                      <div className="p-6 rounded-xl border border-slate-200 dark:border-slate-800 text-center space-y-2">
                        <Volume2 className="w-6 h-6 mx-auto text-slate-400" />
                        <p className="text-xs font-medium text-slate-700 dark:text-slate-300">
                          No Autonomous Call Recordings Yet
                        </p>
                        <p className="text-[11px] text-slate-500 dark:text-slate-400">
                          Inbound and outbound AI calls save pre-answer WAV audio plus structured
                          action items here.
                        </p>
                      </div>
                    ) : (
                      (state?.briefing?.recentCalls || []).map((rec) => (
                        <div
                          key={rec.id}
                          className="p-3.5 rounded-xl border border-slate-200 dark:border-slate-800 space-y-2"
                        >
                          <div className="flex items-start justify-between gap-3">
                            <div className="min-w-0 space-y-0.5">
                              <div className="flex items-center gap-2 flex-wrap">
                                <span className="text-[10px] font-semibold uppercase tracking-wider px-1.5 py-0.5 rounded bg-cyan-500/15 text-cyan-700 dark:text-cyan-300">
                                  {rec.direction || 'INBOUND'}
                                </span>
                                <span className="text-xs font-semibold text-slate-900 dark:text-slate-100 truncate">
                                  {rec.callerName}
                                </span>
                                <span className="text-[11px] text-slate-500 font-mono tabular-nums">
                                  · {rec.durationSeconds}s
                                </span>
                                {!rec.isBriefed && (
                                  <span className="text-[11px] font-medium text-amber-600 dark:text-amber-400">
                                    · Unbriefed
                                  </span>
                                )}
                              </div>
                              <p className="text-[11px] text-slate-500 dark:text-slate-400">
                                {rec.phoneNumber} · {rec.telecomCircle || 'India'} ·{' '}
                                {rec.detectedLanguage} · SIM {rec.simSlot}
                              </p>
                            </div>
                            <div className="flex items-center gap-1.5 shrink-0">
                              <button
                                type="button"
                                onClick={() => handlePlaybackCommand('play', rec.id)}
                                className="p-2 rounded-lg bg-cyan-600 text-white hover:bg-cyan-500 transition-colors"
                                title="Play Call Recording"
                              >
                                <Play className="w-3.5 h-3.5" />
                              </button>
                              <button
                                type="button"
                                onClick={() => handlePlaybackCommand('delete', rec.id)}
                                className="p-2 rounded-lg border border-slate-200 dark:border-slate-800 text-slate-500 hover:text-red-600 transition-colors"
                                title="Delete Call Recording"
                              >
                                <Trash2 className="w-3.5 h-3.5" />
                              </button>
                            </div>
                          </div>

                          {rec.summaryText && (
                            <p className="text-xs text-slate-700 dark:text-slate-300 leading-relaxed">
                              {rec.summaryText}
                            </p>
                          )}

                          {Array.isArray(rec.actionItems) && rec.actionItems.length > 0 && (
                            <div className="pt-1 space-y-1">
                              <div className="flex items-center gap-1 text-[11px] font-semibold text-cyan-700 dark:text-cyan-300">
                                <ListChecks className="w-3.5 h-3.5" />
                                <span>Action Items</span>
                              </div>
                              <ul className="space-y-1 pl-4 list-disc text-[11px] text-slate-600 dark:text-slate-300">
                                {rec.actionItems.map((item, idx) => (
                                  <li key={idx}>{item}</li>
                                ))}
                              </ul>
                            </div>
                          )}
                        </div>
                      ))
                    )}
                  </div>
                </div>
              )}

              {activeSection === 'identity' && (
                <div className="space-y-4">
                  <div className="p-4 rounded-xl border border-slate-200 dark:border-slate-800 space-y-3">
                    <h3 className="text-sm font-semibold text-slate-900 dark:text-slate-100">
                      Dynamic Personalization (`{'{{USER_NAME}}'}` & `{'{{HONORIFIC}}'}`)
                    </h3>

                    <div className="space-y-1">
                      <label className="text-xs text-slate-600 dark:text-slate-300">
                        Your Name (`user_name`)
                      </label>
                      <input
                        type="text"
                        value={nameInput}
                        onChange={(e) => {
                          setNameInput(e.target.value);
                          handleIdentitySave(e.target.value, honorificInput, assistantInput);
                        }}
                        className="w-full px-3 py-2 rounded-lg text-xs border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900"
                        placeholder="Rupam"
                      />
                    </div>

                    <div className="space-y-1.5">
                      <label className="text-xs text-slate-600 dark:text-slate-300">
                        Honorific (`user_honorific`)
                      </label>
                      <div className="flex flex-wrap gap-1.5">
                        {HONORIFIC_OPTIONS.map((hon) => {
                          const selected =
                            honorificInput.toLowerCase() === hon.toLowerCase() ||
                            (hon === 'None' && !honorificInput);
                          return (
                            <button
                              key={hon}
                              type="button"
                              onClick={() => {
                                setHonorificInput(hon);
                                handleIdentitySave(nameInput, hon, assistantInput);
                              }}
                              className={`px-3 py-1.5 rounded-lg text-xs font-medium border transition-colors ${
                                selected
                                  ? 'bg-cyan-600 text-white border-cyan-600'
                                  : 'border-slate-200 dark:border-slate-800 text-slate-600 dark:text-slate-300'
                              }`}
                            >
                              {hon}
                            </button>
                          );
                        })}
                      </div>
                    </div>

                    <div className="space-y-1">
                      <label className="text-xs text-slate-600 dark:text-slate-300">
                        Assistant Name (`assistant_name`)
                      </label>
                      <input
                        type="text"
                        value={assistantInput}
                        onChange={(e) => {
                          setAssistantInput(e.target.value);
                          handleIdentitySave(nameInput, honorificInput, e.target.value);
                        }}
                        className="w-full px-3 py-2 rounded-lg text-xs border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900"
                        placeholder="JARVIS"
                      />
                    </div>
                  </div>

                  {/* Live Localized Opening Greeting Preview */}
                  <div className="p-4 rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50/70 dark:bg-slate-900/60 space-y-2">
                    <div className="flex items-center justify-between">
                      <span className="text-xs font-semibold text-cyan-700 dark:text-cyan-300">
                        Live Opening Call Greeting ({geoPreview?.languageLabel || 'Regional'})
                      </span>
                      {onSpeakText && (
                        <button
                          type="button"
                          onClick={() => onSpeakText(liveGreetingPreview)}
                          className="inline-flex items-center gap-1 text-xs font-medium text-cyan-600 dark:text-cyan-400 hover:underline"
                        >
                          <Mic className="w-3 h-3" />
                          <span>Test Voice</span>
                        </button>
                      )}
                    </div>
                    <p className="text-xs text-slate-700 dark:text-slate-200 leading-relaxed">
                      “{liveGreetingPreview}”
                    </p>
                    <p className="text-[11px] text-slate-500 dark:text-slate-400">
                      Pre-determined before STATE_ACTIVE from the phone number’s telecom circle,
                      with automatic mid-call fail-safe language switching.
                    </p>
                  </div>
                </div>
              )}

              {activeSection === 'oem' && (
                <div className="space-y-4">
                  <div className="p-4 rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50/70 dark:bg-slate-900/60 space-y-2">
                    <div className="flex items-center justify-between">
                      <h3 className="text-xs font-semibold text-slate-900 dark:text-slate-100">
                        {state?.oem?.manufacturer || 'Android 10–16'} · Standalone Native Protection
                      </h3>
                      <ShieldCheck className="w-4 h-4 text-emerald-500" />
                    </div>
                    <p className="text-xs text-slate-600 dark:text-slate-300 leading-relaxed">
                      {state?.oem?.guidanceSummary ||
                        '100% standalone native JARVIS engine — zero third-party apps required.'}
                    </p>
                  </div>

                  <div className="space-y-2">
                    {(state?.oem?.checks || []).map((chk) => (
                      <div
                        key={chk.key}
                        className="p-3.5 rounded-xl border border-slate-200 dark:border-slate-800 flex items-center justify-between gap-3"
                      >
                        <div className="space-y-0.5">
                          <p className="text-xs font-semibold text-slate-900 dark:text-slate-100">
                            {chk.title}
                          </p>
                          <p className="text-[11px] text-slate-500 dark:text-slate-400">
                            {chk.description}
                          </p>
                        </div>
                        <button
                          type="button"
                          onClick={() => openOemPermissionScreen(chk.key)}
                          className={`px-2.5 py-1 rounded-md text-xs font-medium whitespace-nowrap shrink-0 ${
                            chk.granted
                              ? 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300'
                              : 'bg-amber-600 text-white hover:bg-amber-500'
                          }`}
                        >
                          {chk.granted ? 'Ready' : 'Configure'}
                        </button>
                      </div>
                    ))}
                  </div>

                  {isNativeApp() && (
                    <button
                      type="button"
                      onClick={() => openNativeAutoPilotSettingsScreen()}
                      className="w-full inline-flex items-center justify-center gap-2 px-4 py-2.5 rounded-xl text-xs font-medium bg-slate-900 dark:bg-slate-800 text-white hover:bg-slate-800 transition-colors"
                    >
                      <Sliders className="w-3.5 h-3.5" />
                      <span>Open Full Native Compose Settings Screen</span>
                      <ExternalLink className="w-3.5 h-3.5" />
                    </button>
                  )}
                </div>
              )}
            </div>
          </aside>
        </div>
      )}
    </>
  );
};
