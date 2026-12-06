import React from 'react';
import { Sun, Moon, Languages } from 'lucide-react';
import type { AssistantLanguage } from '../types';
import {
  ALLOWED_ASSISTANT_LANGUAGES,
  ASSISTANT_LANGUAGE_META,
} from '../lib/assistantPersonality';
import { haptics } from '../lib/haptics';
import { JarvisMark } from './JarvisMark';
import {
  IconCommandCenter,
  IconConversation,
  IconReminderBell,
  IconVoiceWave,
  IconVisionFrame,
  IconAcousticPulse,
  IconMicMono,
  IconMicMutedMono,
  IconHistoryClock,
  IconSettingsSliders,
  IconSidebarDock,
  type DesktopIconProps,
} from './DesktopIcons';
import type { LiveVoiceBackgroundSnapshot } from './LiveVoiceMode';

export type DesktopStageId = 'hub' | 'chat' | 'reminders' | 'voice' | 'camera';

export interface DesktopSidebarProps {
  activeStage: DesktopStageId;
  collapsed: boolean;
  wakeWordEnabled: boolean;
  backgroundVoice: LiveVoiceBackgroundSnapshot | null;
  language: AssistantLanguage;
  isDark: boolean;
  messageCount: number;
  reminderCount?: number;
  missedReminderCount?: number;
  onSelectStage: (stage: DesktopStageId) => void;
  onToggleCollapse: () => void;
  onToggleWakeWord: () => void;
  onToggleBackgroundMute: () => void;
  onCycleLanguage: (nextLang: AssistantLanguage) => void;
  onOpenHistory: () => void;
  onToggleTheme: () => void;
  onOpenSettings: () => void;
}

const NAV_ITEMS: Array<{
  id: DesktopStageId;
  label: string;
  subtitle: string;
  icon: React.FC<DesktopIconProps>;
}> = [
  {
    id: 'hub',
    label: 'Command Center',
    subtitle: 'Core orb & quick launch',
    icon: IconCommandCenter,
  },
  {
    id: 'chat',
    label: 'Conversation',
    subtitle: 'Full chat & reasoning',
    icon: IconConversation,
  },
  {
    id: 'reminders',
    label: 'Reminders',
    subtitle: 'Scheduled alerts & alarms',
    icon: IconReminderBell,
  },
  {
    id: 'voice',
    label: 'Voice Call',
    subtitle: 'Live audio & screen vision',
    icon: IconVoiceWave,
  },
  {
    id: 'camera',
    label: 'Live Camera',
    subtitle: 'Real-time visual assist',
    icon: IconVisionFrame,
  },
];

export const DesktopSidebar: React.FC<DesktopSidebarProps> = React.memo(
  ({
    activeStage,
    collapsed,
    wakeWordEnabled,
    backgroundVoice,
    language,
    isDark,
    messageCount,
    reminderCount = 0,
    missedReminderCount = 0,
    onSelectStage,
    onToggleCollapse,
    onToggleWakeWord,
    onToggleBackgroundMute,
    onCycleLanguage,
    onOpenHistory,
    onToggleTheme,
    onOpenSettings,
  }) => {
    const bgConnected = Boolean(wakeWordEnabled && backgroundVoice?.status === 'connected');
    const bgMuted = Boolean(bgConnected && backgroundVoice?.isMuted);
    const bgSpeaking = Boolean(bgConnected && backgroundVoice?.isSpeaking);
    const bgListening = Boolean(bgConnected && backgroundVoice?.isListening);

    const handleNextLanguage = () => {
      haptics.light();
      const idx = ALLOWED_ASSISTANT_LANGUAGES.indexOf(language);
      const next =
        ALLOWED_ASSISTANT_LANGUAGES[(idx + 1) % ALLOWED_ASSISTANT_LANGUAGES.length] || 'hinglish';
      onCycleLanguage(next);
    };

    return (
      <aside
        aria-label="Desktop Command Center navigation"
        className={`hidden md:flex flex-col shrink-0 h-full border-r border-[#1F1B18]/[0.08] dark:border-white/[0.08] bg-[#F4EFE6]/90 dark:bg-[#151210]/95 backdrop-blur-xl transition-[width] duration-200 ease-out select-none z-30 ${
          collapsed ? 'w-[68px]' : 'w-[248px]'
        }`}
      >
        {/* Top Brand Area */}
        <div className="px-3 pt-3.5 pb-3 border-b border-[#1F1B18]/[0.07] dark:border-white/[0.07]">
          <div className="flex items-center justify-between gap-2">
            <button
              type="button"
              onClick={() => {
                haptics.light();
                onSelectStage('hub');
              }}
              title="JARVIS Command Center"
              className={`flex items-center gap-2.5 min-h-[40px] text-left ${
                collapsed ? 'mx-auto justify-center' : 'px-1'
              }`}
            >
              <div className="w-8 h-8 rounded-xl clay-btn-primary flex items-center justify-center shrink-0">
                <JarvisMark size={16} />
              </div>
              {!collapsed && (
                <div className="min-w-0">
                  <span className="block font-display text-[13px] font-bold tracking-[0.14em] text-[#1F1B18] dark:text-[#F4EEE6]">
                    JARVIS
                  </span>
                  <p className="text-[11px] text-[#6B6259] dark:text-[#9A8E80] truncate">
                    Desktop Workspace
                  </p>
                </div>
              )}
            </button>

            {!collapsed && (
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  onToggleCollapse();
                }}
                title="Collapse sidebar (Ctrl+B)"
                aria-label="Collapse sidebar"
                className="w-7 h-7 rounded-lg hover:bg-[#1F1B18]/[0.06] dark:hover:bg-white/[0.07] flex items-center justify-center text-[#6B6259] hover:text-[#1F1B18] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6] shrink-0 transition-colors"
              >
                <IconSidebarDock size={15} />
              </button>
            )}
          </div>
        </div>

        {/* Primary Navigation — Linear/Raycast style subtle surface + 2.5px left accent bar */}
        <nav
          aria-label="Workspace views"
          className="flex-1 px-2 py-3 space-y-1 overflow-y-auto custom-scrollbar"
        >
          {!collapsed && (
            <p className="px-2.5 pb-1 text-[10px] font-mono uppercase tracking-wider text-[#7A7066] dark:text-[#8E8275]">
              Workspace
            </p>
          )}
          {NAV_ITEMS.map((item) => {
            const Icon = item.icon;
            const isActive = activeStage === item.id;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => {
                  haptics.light();
                  onSelectStage(item.id);
                }}
                aria-current={isActive ? 'page' : undefined}
                title={collapsed ? `${item.label} — ${item.subtitle}` : undefined}
                className={`group relative w-full rounded-xl transition-colors duration-150 flex items-center ${
                  collapsed ? 'justify-center py-2.5 px-2' : 'px-3 py-2.5 gap-3 text-left'
                } ${
                  isActive
                    ? 'bg-[#1F1B18]/[0.06] dark:bg-white/[0.07] text-[#1F1B18] dark:text-[#F4EEE6]'
                    : 'text-[#5A5148] dark:text-[#B8ADA0] hover:bg-[#1F1B18]/[0.035] dark:hover:bg-white/[0.04] hover:text-[#1F1B18] dark:hover:text-[#F4EEE6]'
                }`}
              >
                {isActive && (
                  <span
                    aria-hidden="true"
                    className="absolute left-0 top-2 bottom-2 w-[2.5px] rounded-r-full bg-[#C94B30] dark:bg-[#E85D2A]"
                  />
                )}

                <span
                  className={`flex items-center justify-center shrink-0 transition-colors ${
                    isActive
                      ? 'text-[#C94B30] dark:text-[#FF7E52]'
                      : 'text-[#7A7066] dark:text-[#8E8275] group-hover:text-[#1F1B18] dark:group-hover:text-[#F4EEE6]'
                  }`}
                >
                  <Icon size={18} />
                </span>

                {!collapsed && (
                  <div className="min-w-0 flex-1">
                    <div className="flex items-center justify-between gap-1.5">
                      <p
                        className={`text-xs truncate ${
                          isActive ? 'font-semibold' : 'font-medium'
                        }`}
                      >
                        {item.label}
                      </p>
                      {item.id === 'chat' && messageCount > 0 && (
                        <span
                          className={`px-1.5 py-0.2 rounded font-mono text-[10px] tabular-nums ${
                            isActive
                              ? 'bg-[#C94B30]/15 dark:bg-[#E85D2A]/20 text-[#C94B30] dark:text-[#FF7E52]'
                              : 'bg-[#1F1B18]/[0.06] dark:bg-white/[0.07] text-[#6B6259] dark:text-[#A89C8E]'
                          }`}
                        >
                          {messageCount}
                        </span>
                      )}
                      {item.id === 'reminders' && (reminderCount > 0 || missedReminderCount > 0) && (
                        <span
                          className={`px-1.5 py-0.2 rounded font-mono text-[10px] tabular-nums ${
                            missedReminderCount > 0
                              ? 'bg-[#C94B30]/18 dark:bg-[#E85D2A]/25 text-[#C94B30] dark:text-[#FF7E52]'
                              : isActive
                                ? 'bg-[#C94B30]/15 dark:bg-[#E85D2A]/20 text-[#C94B30] dark:text-[#FF7E52]'
                                : 'bg-[#1F1B18]/[0.06] dark:bg-white/[0.07] text-[#6B6259] dark:text-[#A89C8E]'
                          }`}
                        >
                          {missedReminderCount > 0 ? `${missedReminderCount}!` : reminderCount}
                        </span>
                      )}
                    </div>
                    <p className="text-[11px] truncate text-[#7A7066] dark:text-[#8E8275]">
                      {item.subtitle}
                    </p>
                  </div>
                )}
              </button>
            );
          })}
        </nav>

        {/* Secondary / Utility Footer */}
        <div className="p-2.5 border-t border-[#1F1B18]/[0.07] dark:border-white/[0.07] space-y-2">
          {/* Quick Toggle for All-Time Voice */}
          <div className={`flex items-center gap-1.5 ${collapsed ? 'flex-col' : ''}`}>
            <button
              type="button"
              onClick={() => {
                haptics.light();
                onToggleWakeWord();
              }}
              aria-pressed={wakeWordEnabled}
              title={
                wakeWordEnabled
                  ? 'All-Time Voice Active (click to disable)'
                  : 'Enable All-Time Background Voice'
              }
              className={`flex-1 min-h-[36px] rounded-xl px-2.5 py-1.5 flex items-center ${
                collapsed ? 'justify-center w-full' : 'justify-between'
              } gap-2 text-xs font-medium border transition-colors ${
                bgSpeaking
                  ? 'bg-[#C94B30]/12 dark:bg-[#E85D2A]/16 border-[#C94B30]/30 dark:border-[#E85D2A]/35 text-[#C94B30] dark:text-[#FF7E52]'
                  : wakeWordEnabled && !bgMuted
                    ? 'bg-[#10B981]/[0.08] border-[#10B981]/25 text-[#0F766E] dark:text-[#34D399]'
                    : 'bg-[#1F1B18]/[0.03] dark:bg-white/[0.03] border-[#1F1B18]/[0.08] dark:border-white/[0.08] text-[#5A5148] dark:text-[#C9BEB0]'
              }`}
            >
              <div className="flex items-center gap-2 min-w-0">
                <span className="relative flex items-center justify-center shrink-0">
                  {wakeWordEnabled ? (
                    <IconAcousticPulse size={15} />
                  ) : (
                    <IconMicMutedMono size={15} />
                  )}
                  {(bgListening || bgSpeaking) && (
                    <span className="absolute -top-0.5 -right-0.5 w-1.5 h-1.5 rounded-full bg-[#10B981]" />
                  )}
                </span>
                {!collapsed && (
                  <span className="truncate text-[11px] font-semibold">
                    {!wakeWordEnabled
                      ? 'All-Time Voice: Off'
                      : bgSpeaking
                        ? 'JARVIS Speaking'
                        : bgMuted
                          ? 'Voice Muted'
                          : 'All-Time Voice: On'}
                  </span>
                )}
              </div>
            </button>

            {wakeWordEnabled && (
              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  onToggleBackgroundMute();
                }}
                title={bgMuted ? 'Unmute All-Time Voice' : 'Mute All-Time Voice'}
                aria-label={bgMuted ? 'Unmute All-Time Voice' : 'Mute All-Time Voice'}
                className={`min-h-[36px] min-w-[36px] rounded-xl border flex items-center justify-center shrink-0 transition-colors ${
                  bgMuted
                    ? 'bg-[#C94B30]/15 border-[#C94B30]/30 text-[#C94B30] dark:text-[#FF7E52]'
                    : 'bg-[#1F1B18]/[0.03] dark:bg-white/[0.03] border-[#1F1B18]/[0.08] dark:border-white/[0.08] text-[#5A5148] dark:text-[#C9BEB0] hover:text-[#1F1B18] dark:hover:text-[#F4EEE6]'
                }`}
              >
                {bgMuted ? <IconMicMutedMono size={14} /> : <IconMicMono size={14} />}
              </button>
            )}
          </div>

          {/* Utility Shortcuts Row: History, Persona/Language, Theme, Settings */}
          <div className={`grid gap-1 ${collapsed ? 'grid-cols-1' : 'grid-cols-4'}`}>
            <button
              type="button"
              onClick={() => {
                haptics.light();
                onOpenHistory();
              }}
              title="Conversation History"
              aria-label="Conversation History"
              className="min-h-[34px] rounded-lg border border-transparent hover:border-[#1F1B18]/[0.08] dark:hover:border-white/[0.08] hover:bg-[#1F1B18]/[0.04] dark:hover:bg-white/[0.05] flex items-center justify-center text-[#5A5148] hover:text-[#1F1B18] dark:text-[#B8ADA0] dark:hover:text-[#F4EEE6] transition-colors"
            >
              <IconHistoryClock size={15} />
            </button>

            <button
              type="button"
              onClick={handleNextLanguage}
              title={`Voice Mode: ${ASSISTANT_LANGUAGE_META[language].label} (click to switch)`}
              aria-label={`Switch language mode (${ASSISTANT_LANGUAGE_META[language].label})`}
              className="min-h-[34px] rounded-lg border border-transparent hover:border-[#1F1B18]/[0.08] dark:hover:border-white/[0.08] hover:bg-[#1F1B18]/[0.04] dark:hover:bg-white/[0.05] flex items-center justify-center gap-1 text-[#2C6769] dark:text-[#63BEB9] font-mono text-[10px] font-bold transition-colors"
            >
              <Languages size={13} />
              {!collapsed && (
                <span>
                  {language === 'hinglish' ? 'HI' : language === 'benglish' ? 'BN' : 'EN'}
                </span>
              )}
            </button>

            <button
              type="button"
              onClick={() => {
                haptics.light();
                onToggleTheme();
              }}
              title={isDark ? 'Switch to Light Theme' : 'Switch to Dark Theme'}
              aria-label={isDark ? 'Switch to Light Theme' : 'Switch to Dark Theme'}
              className="min-h-[34px] rounded-lg border border-transparent hover:border-[#1F1B18]/[0.08] dark:hover:border-white/[0.08] hover:bg-[#1F1B18]/[0.04] dark:hover:bg-white/[0.05] flex items-center justify-center text-[#5A5148] hover:text-[#1F1B18] dark:text-[#F0B46B] dark:hover:text-[#FFD49E] transition-colors"
            >
              {isDark ? <Sun size={14} /> : <Moon size={14} />}
            </button>

            <button
              type="button"
              onClick={() => {
                haptics.light();
                onOpenSettings();
              }}
              title="Settings"
              aria-label="Settings"
              className="min-h-[34px] rounded-lg border border-transparent hover:border-[#1F1B18]/[0.08] dark:hover:border-white/[0.08] hover:bg-[#1F1B18]/[0.04] dark:hover:bg-white/[0.05] flex items-center justify-center text-[#5A5148] hover:text-[#1F1B18] dark:text-[#B8ADA0] dark:hover:text-[#F4EEE6] transition-colors"
            >
              <IconSettingsSliders size={15} />
            </button>
          </div>

          {collapsed && (
            <button
              type="button"
              onClick={() => {
                haptics.light();
                onToggleCollapse();
              }}
              title="Expand sidebar (Ctrl+B)"
              aria-label="Expand sidebar"
              className="w-full min-h-[32px] rounded-lg hover:bg-[#1F1B18]/[0.05] dark:hover:bg-white/[0.06] flex items-center justify-center text-[#6B6259] dark:text-[#9A8E80] transition-colors"
            >
              <IconSidebarDock size={15} />
            </button>
          )}
        </div>
      </aside>
    );
  }
);

DesktopSidebar.displayName = 'DesktopSidebar';
