import React, { useEffect, useRef, useState } from 'react';
import { AnimatePresence, motion } from 'motion/react';
import {
  Users,
  MessageSquare,
  ChevronRight,
  ChevronDown,
  ChevronUp,
  Monitor,
  Languages,
  History,
  ShieldCheck,
  Trash2,
} from 'lucide-react';
import type {
  AppSettings,
  AssistantLanguage,
  MemoryCategory,
  MemoryItem,
  NavigationGuide,
  VoiceEngineType,
} from '../types';
import {
  ALLOWED_ASSISTANT_LANGUAGES,
  ASSISTANT_LANGUAGE_META,
} from '../lib/assistantPersonality';
import {
  getHapticsIntensity,
  getHapticsIntensityLabel,
  haptics,
  setHapticsIntensity,
} from '../lib/haptics';
import { EASE_OUT_EXPO, SPRING_SNAPPY } from '../lib/motion';
import { getBridgeUrl, DEFAULT_LOCAL_BRIDGE_URL, isAndroidDevice } from '../lib/automationBridge';
import { IconJarvisCore } from './DesktopIcons';
import { PWAInstallButton } from './PWAInstallButton';
import { VoiceEngineCard } from './VoiceEngineCard';
import { MemoryBankCard } from './MemoryBankCard';
import { GeminiApiKeyCard } from './ServerConnectionCard';
import { MobileAutomationBridgeCard } from './MobileAutomationBridgeCard';
import { LocalBridgeCard } from './LocalBridgeCard';
import { DataBackupRestoreCard } from './DataBackupRestoreCard';

interface SettingToggleRowProps {
  title: string;
  description: string;
  checked: boolean;
  onChange: (next: boolean) => void;
}

const SectionLabel: React.FC<{ children: React.ReactNode }> = ({ children }) => (
  <p className="px-1.5 text-[11px] font-semibold uppercase tracking-wider text-[#5E544B] dark:text-[#C9BEB0]">
    {children}
  </p>
);

const SettingToggleRow: React.FC<SettingToggleRowProps> = React.memo(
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
        <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 leading-snug">{description}</p>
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
SettingToggleRow.displayName = 'SettingToggleRow';

export interface SettingsSheetContentProps {
  settings: AppSettings;
  wakeWordSupported: boolean;
  wakeWordPermissionDenied: boolean;
  wakeLockActive: boolean;
  savedUserName: string | null;
  memories: MemoryItem[];
  navigationGuides: NavigationGuide[];
  onUpdateSetting: <K extends keyof AppSettings>(key: K, value: AppSettings[K]) => void;
  onPreviewVoice: (engine: VoiceEngineType) => void;
  onAddMemory: (category: MemoryCategory, content: string, importance: number) => void;
  onUpdateMemory: (
    id: string,
    updates: { category: MemoryCategory; content: string; importance: number }
  ) => void;
  onDeleteMemory: (id: string) => void;
  onClearMemories: () => void;
  onAddNavigationGuide: (input: {
    appName: string;
    taskTitle: string;
    steps: string[];
    notes?: string;
  }) => void;
  onUpdateNavigationGuide: (
    id: string,
    updates: {
      appName: string;
      taskTitle: string;
      steps: string[];
      notes?: string;
    }
  ) => void;
  onDeleteNavigationGuide: (id: string) => void;
  onClearNavigationGuides: () => void;
  onOpenContacts?: () => void;
  onOpenAutonomousCommunication?: () => void;
  isPreviewingVoice?: boolean;
  voicePreviewError?: string | null;
  chatSessionsCount?: number;
  unpinnedSessionsCount?: number;
  chatMessagesCount?: number;
  onRequestBulkClearHistory?: (mode: 'unpinned' | 'all') => void;
}

const SettingsSheetContent: React.FC<SettingsSheetContentProps> = ({
  settings,
  wakeWordSupported,
  wakeWordPermissionDenied,
  wakeLockActive,
  memories,
  navigationGuides,
  onUpdateSetting,
  onPreviewVoice,
  onAddMemory,
  onUpdateMemory,
  onDeleteMemory,
  onClearMemories,
  onAddNavigationGuide,
  onUpdateNavigationGuide,
  onDeleteNavigationGuide,
  onClearNavigationGuides,
  onOpenContacts,
  onOpenAutonomousCommunication,
  isPreviewingVoice = false,
  voicePreviewError = null,
  chatSessionsCount = 0,
  unpinnedSessionsCount = 0,
  chatMessagesCount = 0,
  onRequestBulkClearHistory,
}) => {
  const isDesktopPc = !isAndroidDevice();
  const [showHapticsSlider, setShowHapticsSlider] = useState(false);
  const [hapticsIntensity, setHapticsIntensityState] = useState<number>(() => getHapticsIntensity());
  const latestHapticsIntensityRef = useRef<number>(hapticsIntensity);
  const lastPreviewedIntensityRef = useRef<number | null>(null);
  const lastHapticPreviewRef = useRef(0);
  const trailingHapticTimerRef = useRef<number | null>(null);
  const [showRemoteBridge, setShowRemoteBridge] = useState<boolean>(() => {
    const customBridge = getBridgeUrl().trim();
    return Boolean(customBridge) && customBridge !== DEFAULT_LOCAL_BRIDGE_URL;
  });

  useEffect(() => {
    return () => {
      if (trailingHapticTimerRef.current !== null) {
        window.clearTimeout(trailingHapticTimerRef.current);
        trailingHapticTimerRef.current = null;
      }
    };
  }, []);

  const fireHapticPreview = (value: number) => {
    lastHapticPreviewRef.current = Date.now();
    lastPreviewedIntensityRef.current = value;
    haptics.preview(value);
  };

  const handleHapticsIntensityChange = (nextVal: number, forcePreview = false) => {
    const saved = setHapticsIntensity(nextVal);
    latestHapticsIntensityRef.current = saved;
    setHapticsIntensityState(saved);
    if (!settings.haptics) {
      onUpdateSetting('haptics', true);
    }
    if (trailingHapticTimerRef.current !== null) {
      window.clearTimeout(trailingHapticTimerRef.current);
      trailingHapticTimerRef.current = null;
    }
    const now = Date.now();
    if (forcePreview || now - lastHapticPreviewRef.current >= 95) {
      fireHapticPreview(saved);
    } else {
      trailingHapticTimerRef.current = window.setTimeout(() => {
        trailingHapticTimerRef.current = null;
        fireHapticPreview(latestHapticsIntensityRef.current);
      }, 95);
    }
  };

  const handleHapticsReleasePreview = () => {
    const hadPending = trailingHapticTimerRef.current !== null;
    if (hadPending && trailingHapticTimerRef.current !== null) {
      window.clearTimeout(trailingHapticTimerRef.current);
      trailingHapticTimerRef.current = null;
    }
    const current = latestHapticsIntensityRef.current;
    const elapsed = Date.now() - lastHapticPreviewRef.current;
    // Only fire on release if the latest value hasn't been previewed yet or enough time elapsed
    if (hadPending || lastPreviewedIntensityRef.current !== current || elapsed >= 120) {
      fireHapticPreview(current);
    }
  };

  return (
    <div className="space-y-5 pb-2">
      <PWAInstallButton variant="card" />

      {/* Directory & Communication */}
      {((!isDesktopPc && onOpenContacts) || onOpenAutonomousCommunication) && (
        <section className="space-y-2">
          <SectionLabel>Directory &amp; Communication</SectionLabel>
          <div className="rounded-3xl clay-card divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.08] overflow-hidden">
            {!isDesktopPc && onOpenContacts && (
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  onOpenContacts();
                }}
                className="w-full min-h-[58px] px-4 py-3 flex items-center justify-between gap-3 text-left hover:bg-[#1F1B18]/[0.025] dark:hover:bg-[#F4EEE6]/[0.045] transition-colors"
              >
                <div className="flex items-center gap-3 min-w-0">
                  <div className="w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0">
                    <Users size={17} />
                  </div>
                  <div className="min-w-0">
                    <p className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                      Contacts
                    </p>
                    <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] truncate">
                      Sync, resync, or unsync phone contacts for calls &amp; WhatsApp
                    </p>
                  </div>
                </div>
                <ChevronRight size={16} className="text-[#8A8075] dark:text-[#8E8275] shrink-0" />
              </button>
            )}

            {onOpenAutonomousCommunication && (
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  onOpenAutonomousCommunication();
                }}
                className="w-full min-h-[58px] px-4 py-3 flex items-center justify-between gap-3 text-left hover:bg-[#1F1B18]/[0.025] dark:hover:bg-[#F4EEE6]/[0.045] transition-colors"
              >
                <div className="flex items-center gap-3 min-w-0">
                  <div className="w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0">
                    <MessageSquare size={17} />
                  </div>
                  <div className="min-w-0">
                    <p className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                      Autonomous Communication
                    </p>
                    <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] truncate">
                      Manage message auto-reply, quiet hours &amp; language rules
                    </p>
                  </div>
                </div>
                <ChevronRight size={16} className="text-[#8A8075] dark:text-[#8E8275] shrink-0" />
              </button>
            )}
          </div>
        </section>
      )}

      {/* Core Preferences */}
      <section className="space-y-2">
        <SectionLabel>Preferences</SectionLabel>
        <div className="rounded-3xl clay-card divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.08] overflow-hidden">
          <div className="px-4 py-3.5 space-y-2.5">
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-2 min-w-0">
                <Languages size={15} className="text-[#2C6769] dark:text-[#63BEB9] shrink-0" />
                <div className="min-w-0">
                  <p className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                    Assistant Language
                  </p>
                  <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5">
                    Locked strictly to {ASSISTANT_LANGUAGE_META[settings.language].subtitle}
                  </p>
                </div>
              </div>
            </div>
            <div className="grid grid-cols-3 gap-2">
              {ALLOWED_ASSISTANT_LANGUAGES.map((langId: AssistantLanguage) => {
                const meta = ASSISTANT_LANGUAGE_META[langId];
                const isSelected = settings.language === langId;
                return (
                  <button
                    key={langId}
                    type="button"
                    aria-pressed={isSelected}
                    onClick={() => {
                      haptics.light();
                      onUpdateSetting('language', langId);
                    }}
                    className={`min-h-[42px] px-2.5 py-2 rounded-2xl text-xs font-semibold transition-colors ${
                      isSelected
                        ? 'clay-btn-teal text-white'
                        : 'clay-btn-soft text-[#4E463F] dark:text-[#D4C9BC]'
                    }`}
                  >
                    {meta.label}
                  </button>
                );
              })}
            </div>
          </div>
          <SettingToggleRow
            title="All-Time Background Voice"
            description={
              wakeWordPermissionDenied
                ? 'Microphone permission blocked'
                : 'Always listen across YouTube, Instagram, WhatsApp, JioHotstar & VLC without a wake word'
            }
            checked={settings.wakeWord}
            onChange={(val) => onUpdateSetting('wakeWord', val)}
          />
          <SettingToggleRow
            title="Keep Screen Awake"
            description={
              wakeLockActive
                ? 'Active while listening'
                : 'Prevent screen sleep during voice sessions'
            }
            checked={settings.keepAwake}
            onChange={(val) => onUpdateSetting('keepAwake', val)}
          />
          <SettingToggleRow
            title="Web Search"
            description="Include live Google Search results"
            checked={settings.webSearch}
            onChange={(val) => onUpdateSetting('webSearch', val)}
          />
          <SettingToggleRow
            title="Device Automation"
            description="Allow apps, screen, and hardware actions"
            checked={settings.hardwareTools}
            onChange={(val) => onUpdateSetting('hardwareTools', val)}
          />
          <SettingToggleRow
            title="Memory"
            description="Remember facts and preferences"
            checked={settings.memory}
            onChange={(val) => onUpdateSetting('memory', val)}
          />
          <SettingToggleRow
            title="Spoken Replies"
            description="Read responses aloud automatically"
            checked={settings.spokenReplies}
            onChange={(val) => onUpdateSetting('spokenReplies', val)}
          />
          <div>
            <div className="w-full min-h-[56px] px-4 py-3 flex items-center justify-between gap-3 hover:bg-[#1F1B18]/[0.025] dark:hover:bg-[#F4EEE6]/[0.045] transition-colors">
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  setShowHapticsSlider((prev) => !prev);
                }}
                aria-expanded={showHapticsSlider}
                aria-controls="haptics-intensity-panel"
                className="min-w-0 flex-1 flex items-center justify-between gap-2 text-left"
              >
                <div className="min-w-0">
                  <div className="flex items-center gap-1.5">
                    <p className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">Haptics</p>
                    <motion.span
                      animate={{ rotate: showHapticsSlider ? 180 : 0 }}
                      transition={SPRING_SNAPPY}
                      className="text-[#8A8075] dark:text-[#8E8275] inline-flex"
                    >
                      <ChevronDown size={14} />
                    </motion.span>
                  </div>
                  <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 truncate">
                    {settings.haptics
                      ? `Vibration intensity · ${hapticsIntensity}% (${getHapticsIntensityLabel(hapticsIntensity)})`
                      : 'Tap to adjust vibration intensity'}
                  </p>
                </div>
              </button>

              <button
                type="button"
                role="switch"
                data-no-global-haptic="true"
                aria-label="Toggle haptic feedback"
                aria-checked={settings.haptics}
                onClick={(e) => {
                  e.stopPropagation();
                  const next = !settings.haptics;
                  onUpdateSetting('haptics', next);
                  if (next) {
                    haptics.preview(hapticsIntensity);
                  }
                }}
                className={`w-12 h-7 rounded-full p-1 transition-colors duration-150 shrink-0 flex items-center justify-start ${
                  settings.haptics ? 'clay-btn-teal' : 'clay-switch-off'
                }`}
              >
                <motion.span
                  initial={false}
                  animate={{ x: settings.haptics ? 20 : 0 }}
                  transition={SPRING_SNAPPY}
                  className="w-5 h-5 rounded-full bg-[#FFFDF9] dark:bg-[#F4EEE6] shadow-[0_1px_3px_rgba(31,27,24,0.28)] transform-gpu"
                />
              </button>
            </div>

            <AnimatePresence initial={false}>
              {showHapticsSlider && (
                <motion.div
                  id="haptics-intensity-panel"
                  initial={{ height: 0, opacity: 0 }}
                  animate={{ height: 'auto', opacity: 1 }}
                  exit={{ height: 0, opacity: 0 }}
                  transition={{ duration: 0.22, ease: EASE_OUT_EXPO }}
                  className="overflow-hidden"
                >
                  <div className="px-4 pb-3.5 pt-1 space-y-2.5">
                    <div className="rounded-2xl clay-inset px-3.5 py-3 space-y-2.5">
                      <div className="flex items-center justify-between gap-2">
                        <span className="text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]">
                          Vibration Intensity
                        </span>
                        <span className="text-[11px] font-mono tabular-nums font-semibold px-2 py-0.5 rounded-lg bg-[#2C6769]/12 dark:bg-[#63BEB9]/16 text-[#2C6769] dark:text-[#63BEB9]">
                          {hapticsIntensity}% · {getHapticsIntensityLabel(hapticsIntensity)}
                        </span>
                      </div>

                      <div className="py-1.5 flex items-center">
                        <input
                          type="range"
                          min={10}
                          max={100}
                          step={5}
                          value={hapticsIntensity}
                          aria-label="Haptic vibration intensity"
                          style={
                            {
                              '--slider-pct': `${((hapticsIntensity - 10) / 90) * 100}%`,
                            } as React.CSSProperties
                          }
                          onChange={(e) => handleHapticsIntensityChange(Number(e.target.value))}
                          onPointerUp={handleHapticsReleasePreview}
                          onTouchEnd={handleHapticsReleasePreview}
                          className="clay-slider"
                        />
                      </div>

                      <div className="grid grid-cols-3 gap-1.5">
                        {[
                          { label: 'Gentle', value: 15 },
                          { label: 'Balanced', value: 55 },
                          { label: 'Strong', value: 100 },
                        ].map((preset) => {
                          const isSelected = Math.abs(hapticsIntensity - preset.value) <= 5;
                          return (
                            <button
                              key={preset.label}
                              type="button"
                              onClick={() => handleHapticsIntensityChange(preset.value, true)}
                              className={`min-h-[32px] rounded-xl text-[11px] font-semibold transition-colors ${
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
                </motion.div>
              )}
            </AnimatePresence>
          </div>
        </div>
      </section>

      {/* Voice */}
      <section className="space-y-2">
        <SectionLabel>Voice</SectionLabel>
        <VoiceEngineCard
          selectedEngine={settings.voiceEngine}
          onChangeEngine={(engine) => onUpdateSetting('voiceEngine', engine)}
          onPreviewVoice={onPreviewVoice}
          isPreviewing={isPreviewingVoice}
          previewError={voicePreviewError}
        />
      </section>

      {/* Memory */}
      <section className="space-y-2">
        <SectionLabel>Memory</SectionLabel>
        <MemoryBankCard
          memories={memories}
          onAddMemory={onAddMemory}
          onUpdateMemory={onUpdateMemory}
          onDeleteMemory={onDeleteMemory}
          onClearAll={onClearMemories}
          navigationGuides={navigationGuides}
          onAddNavigationGuide={onAddNavigationGuide}
          onUpdateNavigationGuide={onUpdateNavigationGuide}
          onDeleteNavigationGuide={onDeleteNavigationGuide}
          onClearNavigationGuides={onClearNavigationGuides}
        />
      </section>

      {/* System & API */}
      <section className="space-y-2">
        <SectionLabel>System &amp; API</SectionLabel>
        <div className="space-y-3">
          <MobileAutomationBridgeCard />
          {isDesktopPc && <LocalBridgeCard />}
          <GeminiApiKeyCard />

          {/* Local Chat History Bulk Controls (Strictly isolated from Long-Term Memory) */}
          {onRequestBulkClearHistory && (
            <div className="rounded-3xl clay-card p-4 space-y-3">
              <div className="flex items-start justify-between gap-3">
                <div className="flex items-center gap-2.5 min-w-0">
                  <div className="w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#C94B30] dark:text-[#F07A5B] shrink-0">
                    <History size={17} />
                  </div>
                  <div className="min-w-0">
                    <p className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                      Chat History Storage
                    </p>
                    <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] font-mono tabular-nums truncate">
                      {chatSessionsCount} {chatSessionsCount === 1 ? 'chat' : 'chats'} ·{' '}
                      {chatMessagesCount} {chatMessagesCount === 1 ? 'message' : 'messages'} · 100% local
                    </p>
                  </div>
                </div>
              </div>

              <div className="rounded-2xl clay-inset px-3 py-2 flex items-center gap-2 text-[11px] font-medium text-[#2C6769] dark:text-[#63BEB9]">
                <ShieldCheck size={14} className="shrink-0" />
                <span>Your saved JARVIS memories will remain safe.</span>
              </div>

              <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
                <button
                  type="button"
                  disabled={unpinnedSessionsCount === 0}
                  onClick={() => {
                    haptics.light();
                    onRequestBulkClearHistory('unpinned');
                  }}
                  className="min-h-[42px] px-3 py-2 rounded-2xl text-xs font-semibold clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center gap-1.5 disabled:opacity-45"
                >
                  <Trash2 size={13} className="text-[#C94B30] dark:text-[#F07A5B]" />
                  <span>Delete Unpinned ({unpinnedSessionsCount})</span>
                </button>

                <button
                  type="button"
                  disabled={chatSessionsCount === 0}
                  onClick={() => {
                    haptics.medium();
                    onRequestBulkClearHistory('all');
                  }}
                  className="min-h-[42px] px-3 py-2 rounded-2xl text-xs font-semibold clay-btn-danger flex items-center justify-center gap-1.5 disabled:opacity-45"
                >
                  <Trash2 size={13} />
                  <span>Clear All Chat History</span>
                </button>
              </div>
            </div>
          )}

          <DataBackupRestoreCard />
        </div>
      </section>

      {/* Remote Desktop Bridge (on mobile devices) */}
      {!isDesktopPc && (
        <section className="space-y-2">
          <SectionLabel>Desktop Companion</SectionLabel>
          <div className="rounded-3xl clay-card overflow-hidden">
            <button
              type="button"
              onClick={() => {
                haptics.light();
                setShowRemoteBridge((v) => !v);
              }}
              aria-expanded={showRemoteBridge}
              className="w-full min-h-[56px] px-4 py-3 flex items-center justify-between gap-3 text-left hover:bg-[#1F1B18]/[0.025] dark:hover:bg-[#F4EEE6]/[0.045] transition-colors"
            >
              <div className="flex items-center gap-3 min-w-0">
                <div className="w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0">
                  <Monitor size={16} />
                </div>
                <div className="min-w-0">
                  <p className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                    Remote PC Bridge
                  </p>
                  <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] truncate">
                    Control a Windows, macOS, or Linux PC on your network
                  </p>
                </div>
              </div>
              {showRemoteBridge ? (
                <ChevronUp size={16} className="text-[#8A8075] dark:text-[#8E8275] shrink-0" />
              ) : (
                <ChevronDown size={16} className="text-[#8A8075] dark:text-[#8E8275] shrink-0" />
              )}
            </button>
          </div>

          {showRemoteBridge && (
            <div className="pt-1">
              <LocalBridgeCard />
            </div>
          )}
        </section>
      )}

      {/* About */}
      <section className="space-y-2 pb-1">
        <SectionLabel>About</SectionLabel>
        <div className="rounded-3xl clay-card p-4">
          <div className="flex items-start gap-3">
            <div className="w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0 mt-0.5">
              <IconJarvisCore size={17} />
            </div>
            <div className="min-w-0 flex-1">
              <div className="flex items-center justify-between gap-2">
                <p className="text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                  JARVIS AI Assistant
                </p>
                <span className="text-[11px] font-mono font-semibold text-[#2C6769] dark:text-[#63BEB9] shrink-0">
                  Official
                </span>
              </div>
              <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] mt-1 leading-relaxed">
                Created by{' '}
                <span className="font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                  Rupam Khan
                </span>
                . Continuously updated and upgraded by{' '}
                <span className="font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                  Rupam Khan
                </span>{' '}
                with new intelligence, voice fluency, and automation capabilities.
              </p>
            </div>
          </div>
        </div>
      </section>
    </div>
  );
};

export default SettingsSheetContent;
