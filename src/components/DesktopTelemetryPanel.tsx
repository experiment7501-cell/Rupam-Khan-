import React, { useEffect, useState } from 'react';
import { RefreshCw, ExternalLink, Volume2, Trash2, Check } from 'lucide-react';
import type { ActiveTimerItem } from '../types';
import type { BridgeHealthResult } from '../lib/automationBridge';
import { haptics } from '../lib/haptics';
import {
  formatReminderCountdown,
  formatReminderLocalTime,
  loadReminders,
  subscribeReminders,
  type ReminderItem,
} from '../lib/reminderStore';
import {
  handleCompleteReminder,
  handleSnoozeReminder,
} from '../lib/reminderScheduler';
import {
  IconDesktopBridge,
  IconTerminalPrompt,
  IconAcousticPulse,
  IconMicMono,
  IconMicMutedMono,
  IconPanelDrawer,
  IconHistoryClock,
  IconReminderBell,
} from './DesktopIcons';
import { ClayEmptyState } from './ClayEmptyState';
import type { LiveVoiceBackgroundSnapshot } from './LiveVoiceMode';

export interface DesktopTelemetryPanelProps {
  isOpen: boolean;
  isDrawerMode: boolean;
  bridgeHealth: BridgeHealthResult | null;
  bridgeUrl: string;
  isCheckingBridge: boolean;
  wakeWordEnabled: boolean;
  backgroundVoice: LiveVoiceBackgroundSnapshot | null;
  activeTimers: ActiveTimerItem[];
  onClosePanel: () => void;
  onRefreshBridge: () => void;
  onOpenPcAutomationStage: () => void;
  onOpenReminders?: () => void;
  onToggleWakeWord: () => void;
  onToggleBackgroundMute: () => void;
  onUnlockBackgroundAudio: () => void;
  onDismissTimer: (id: string) => void;
}

export const DesktopTelemetryPanel: React.FC<DesktopTelemetryPanelProps> = React.memo(
  ({
    isOpen,
    isDrawerMode,
    bridgeHealth,
    bridgeUrl,
    isCheckingBridge,
    wakeWordEnabled,
    backgroundVoice,
    activeTimers,
    onClosePanel,
    onRefreshBridge,
    onOpenPcAutomationStage,
    onOpenReminders,
    onToggleWakeWord,
    onToggleBackgroundMute,
    onUnlockBackgroundAudio,
    onDismissTimer,
  }) => {
    const [reminders, setReminders] = useState<ReminderItem[]>(() => loadReminders());
    const [nowMs, setNowMs] = useState<number>(() => Date.now());

    useEffect(() => {
      const unsub = subscribeReminders(setReminders);
      const timer = setInterval(() => setNowMs(Date.now()), 5000);
      return () => {
        unsub();
        clearInterval(timer);
      };
    }, []);

    if (!isOpen) return null;

    const activeReminders = reminders
      .filter(
        (r) =>
          r.status === 'ringing' ||
          r.status === 'missed' ||
          r.status === 'scheduled' ||
          r.status === 'snoozed'
      )
      .slice(0, 4);

    const bridgeOnline = Boolean(bridgeHealth?.online);
    const bgConnected = Boolean(wakeWordEnabled && backgroundVoice?.status === 'connected');
    const bgMuted = Boolean(bgConnected && backgroundVoice?.isMuted);
    const bgSpeaking = Boolean(bgConnected && backgroundVoice?.isSpeaking);
    const bgListening = Boolean(bgConnected && backgroundVoice?.isListening);
    const bgNeedsUnlock = Boolean(wakeWordEnabled && backgroundVoice?.needsAudioUnlock);
    const liveCaption =
      backgroundVoice?.aiCaption ||
      backgroundVoice?.userCaption ||
      backgroundVoice?.toolStatusBanner ||
      '';

    const panelBody = (
      <aside
        aria-label="System Drawer"
        className={`w-[308px] shrink-0 h-full border-l border-[#1F1B18]/[0.08] dark:border-white/[0.08] bg-[#F4EFE6]/95 dark:bg-[#151210]/95 backdrop-blur-xl flex flex-col select-none z-30 ${
          isDrawerMode ? 'shadow-2xl' : ''
        }`}
      >
        {/* Top Header */}
        <div className="px-4 py-3.5 border-b border-[#1F1B18]/[0.07] dark:border-white/[0.07] flex items-center justify-between gap-2">
          <div className="min-w-0">
            <h2 className="text-xs font-semibold uppercase tracking-wider text-[#1F1B18] dark:text-[#F4EEE6]">
              System Controls
            </h2>
            <p className="text-[11px] text-[#6B6259] dark:text-[#9A8E80] truncate">
              PC Bridge, acoustic monitor &amp; timers
            </p>
          </div>
          <button
            type="button"
            onClick={() => {
              haptics.light();
              onClosePanel();
            }}
            title="Hide System Drawer (Ctrl+.)"
            aria-label="Hide system drawer"
            className="h-7 px-2 rounded-lg border border-[#1F1B18]/[0.08] dark:border-white/[0.08] hover:bg-[#1F1B18]/[0.05] dark:hover:bg-white/[0.06] flex items-center gap-1.5 text-[11px] font-medium text-[#5A5148] hover:text-[#1F1B18] dark:text-[#C9BEB0] dark:hover:text-[#F4EEE6] shrink-0 transition-colors"
          >
            <IconPanelDrawer size={13} />
            <span>Hide</span>
          </button>
        </div>

        {/* Practical Live Controls */}
        <div className="flex-1 overflow-y-auto custom-scrollbar p-3.5 space-y-3.5">
          {/* 1. PC Bridge & LAN Telemetry Widget */}
          <section className="rounded-2xl clay-card p-3.5 space-y-3 border border-[#1F1B18]/[0.06] dark:border-white/[0.07]">
            <div className="flex items-start justify-between gap-2">
              <div className="flex items-center gap-2.5 min-w-0">
                <IconDesktopBridge
                  size={17}
                  className={
                    bridgeOnline
                      ? 'text-[#10B981] shrink-0'
                      : 'text-[#C94B30] dark:text-[#FF7E52] shrink-0'
                  }
                />
                <div className="min-w-0">
                  <div className="flex items-center gap-2">
                    <p className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                      Local PC Bridge
                    </p>
                    <span className="inline-flex items-center gap-1 text-[10px] font-mono text-[#6B6259] dark:text-[#9A8E80]">
                      <span
                        className={`w-1.5 h-1.5 rounded-full ${
                          bridgeOnline ? 'bg-[#10B981]' : 'bg-[#8A8075]'
                        }`}
                      />
                      {bridgeOnline ? 'Online' : 'Offline'}
                    </span>
                  </div>
                  <p className="text-[11px] font-mono text-[#6B6259] dark:text-[#9A8E80] truncate mt-0.5">
                    {bridgeHealth?.normalizedUrl || bridgeUrl}
                  </p>
                </div>
              </div>

              <button
                type="button"
                onClick={() => {
                  haptics.light();
                  onRefreshBridge();
                }}
                disabled={isCheckingBridge}
                title="Probe PC Bridge health"
                aria-label="Probe PC Bridge health"
                className="w-7 h-7 rounded-lg border border-[#1F1B18]/[0.08] dark:border-white/[0.08] hover:bg-[#1F1B18]/[0.05] dark:hover:bg-white/[0.06] flex items-center justify-center text-[#6B6259] hover:text-[#1F1B18] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6] shrink-0 transition-colors"
              >
                <RefreshCw size={12} className={isCheckingBridge ? 'animate-spin' : ''} />
              </button>
            </div>

            <div className="grid grid-cols-2 gap-2 pt-0.5">
              <div className="rounded-xl clay-inset px-2.5 py-2">
                <p className="text-[10px] text-[#7A7066] dark:text-[#8E8275]">Latency</p>
                <p className="text-xs font-mono tabular-nums font-semibold text-[#1F1B18] dark:text-[#F4EEE6] mt-0.5">
                  {bridgeOnline && typeof bridgeHealth?.latencyMs === 'number'
                    ? `${bridgeHealth.latencyMs} ms`
                    : '—'}
                </p>
              </div>
              <div className="rounded-xl clay-inset px-2.5 py-2">
                <p className="text-[10px] text-[#7A7066] dark:text-[#8E8275]">Host</p>
                <p className="text-xs font-mono truncate font-semibold text-[#1F1B18] dark:text-[#F4EEE6] mt-0.5">
                  {bridgeOnline
                    ? bridgeHealth?.hostname || bridgeHealth?.platform || 'Local PC'
                    : 'Standby'}
                </p>
              </div>
            </div>

            <button
              type="button"
              onClick={() => {
                haptics.light();
                onOpenPcAutomationStage();
              }}
              className="w-full min-h-[34px] px-3 rounded-xl border border-[#1F1B18]/[0.08] dark:border-white/[0.08] bg-[#1F1B18]/[0.03] dark:bg-white/[0.03] hover:bg-[#1F1B18]/[0.06] dark:hover:bg-white/[0.06] text-xs font-medium text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-between gap-2 transition-colors"
            >
              <span className="flex items-center gap-2 truncate">
                <IconTerminalPrompt size={14} className="text-[#C94B30] dark:text-[#FF7E52]" />
                <span>{bridgeOnline ? 'Manage PC Bridge & Token' : '1-Command PowerShell Setup'}</span>
              </span>
              <ExternalLink size={12} className="text-[#7A7066] dark:text-[#8E8275] shrink-0" />
            </button>
          </section>

          {/* 2. All-Time Voice & Live Acoustic Monitor */}
          <section className="rounded-2xl clay-card p-3.5 space-y-2.5 border border-[#1F1B18]/[0.06] dark:border-white/[0.07]">
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-2 min-w-0">
                <IconAcousticPulse
                  size={15}
                  className={
                    bgSpeaking
                      ? 'text-[#C94B30] dark:text-[#FF7E52]'
                      : bgListening
                        ? 'text-[#10B981]'
                        : 'text-[#7A7066] dark:text-[#8E8275]'
                  }
                />
                <p className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                  All-Time Voice Monitor
                </p>
              </div>

              <div className="flex items-center gap-1.5">
                {wakeWordEnabled && (
                  <button
                    type="button"
                    onClick={() => {
                      haptics.light();
                      onToggleBackgroundMute();
                    }}
                    title={bgMuted ? 'Unmute background mic' : 'Mute background mic'}
                    className={`h-7 px-2 rounded-lg text-[11px] font-medium border flex items-center gap-1 transition-colors ${
                      bgMuted
                        ? 'bg-[#C94B30]/15 border-[#C94B30]/30 text-[#C94B30] dark:text-[#FF7E52]'
                        : 'border-[#1F1B18]/[0.08] dark:border-white/[0.08] text-[#5A5148] dark:text-[#C9BEB0]'
                    }`}
                  >
                    {bgMuted ? <IconMicMutedMono size={12} /> : <IconMicMono size={12} />}
                    <span>{bgMuted ? 'Muted' : 'Live'}</span>
                  </button>
                )}
                <button
                  type="button"
                  onClick={() => {
                    haptics.light();
                    onToggleWakeWord();
                  }}
                  className={`h-7 px-2.5 rounded-lg text-[11px] font-semibold border transition-colors ${
                    wakeWordEnabled
                      ? 'bg-[#10B981]/12 border-[#10B981]/30 text-[#0F766E] dark:text-[#34D399]'
                      : 'border-[#1F1B18]/[0.08] dark:border-white/[0.08] text-[#5A5148] dark:text-[#C9BEB0]'
                  }`}
                >
                  {wakeWordEnabled ? 'ON' : 'OFF'}
                </button>
              </div>
            </div>

            {bgNeedsUnlock && (
              <button
                type="button"
                onClick={() => {
                  haptics.medium();
                  onUnlockBackgroundAudio();
                }}
                className="w-full min-h-[34px] px-3 rounded-xl clay-btn-primary text-[11px] font-semibold text-white flex items-center justify-center gap-1.5"
              >
                <Volume2 size={13} />
                <span>Unlock Live Voice Speaker</span>
              </button>
            )}

            <div className="rounded-xl clay-inset px-3 py-2 text-[11px] text-[#5E544B] dark:text-[#C9BEB0] leading-relaxed">
              {liveCaption ? (
                <p className="line-clamp-3 font-medium text-[#1F1B18] dark:text-[#F4EEE6]">
                  &ldquo;{liveCaption}&rdquo;
                </p>
              ) : (
                <p className="text-[#7A7066] dark:text-[#8E8275]">
                  {wakeWordEnabled
                    ? 'Continuous hands-free listening active across desktop & media.'
                    : 'Enable All-Time Voice for continuous hands-free commands.'}
                </p>
              )}
            </div>
          </section>

          {/* 3. Active Countdown Timers */}
          <section className="rounded-2xl clay-card p-3.5 space-y-2 border border-[#1F1B18]/[0.06] dark:border-white/[0.07]">
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-2">
                <IconHistoryClock size={14} className="text-[#C94B30] dark:text-[#FF7E52]" />
                <p className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                  Active Timers
                </p>
              </div>
              <span className="text-[11px] font-mono tabular-nums text-[#7A7066] dark:text-[#8E8275]">
                {activeTimers.length}
              </span>
            </div>

            {activeTimers.length === 0 ? (
              <ClayEmptyState
                compact
                accent="neutral"
                icon={<IconHistoryClock size={14} />}
                title="No active timers"
                description="Ask JARVIS to start one."
              />
            ) : (
              <div className="space-y-1.5">
                {activeTimers.map((t) => {
                  const remainingSec = Math.max(0, Math.ceil((t.endsAt - Date.now()) / 1000));
                  const mins = Math.floor(remainingSec / 60);
                  const secs = remainingSec % 60;
                  return (
                    <div
                      key={t.id}
                      className="rounded-xl clay-inset px-2.5 py-2 flex items-center justify-between gap-2"
                    >
                      <div className="min-w-0">
                        <p className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                          {t.label}
                        </p>
                        <p className="text-[11px] font-mono tabular-nums text-[#2C6769] dark:text-[#63BEB9]">
                          {t.completed
                            ? 'Completed'
                            : `${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}`}
                        </p>
                      </div>
                      <button
                        type="button"
                        onClick={() => onDismissTimer(t.id)}
                        aria-label={`Dismiss ${t.label}`}
                        className="w-6 h-6 rounded-lg hover:bg-[#1F1B18]/[0.06] dark:hover:bg-white/[0.07] flex items-center justify-center text-[#7A7066] hover:text-[#1F1B18] dark:text-[#9A8E80] dark:hover:text-white transition-colors"
                      >
                        <Trash2 size={12} />
                      </button>
                    </div>
                  );
                })}
              </div>
            )}
          </section>

          {/* 4. Upcoming Reminders Snapshot */}
          <section className="rounded-2xl clay-card p-3.5 space-y-2 border border-[#1F1B18]/[0.06] dark:border-white/[0.07]">
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-2">
                <IconReminderBell size={14} className="text-[#C94B30] dark:text-[#E07855]" />
                <p className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                  Reminders
                </p>
              </div>
              {onOpenReminders && (
                <button
                  type="button"
                  onClick={() => {
                    haptics.light();
                    onOpenReminders();
                  }}
                  className="text-[11px] font-medium text-[#C94B30] dark:text-[#FF7E52] hover:underline"
                >
                  Open
                </button>
              )}
            </div>

            {activeReminders.length === 0 ? (
              <ClayEmptyState
                compact
                accent="coral"
                icon={<IconReminderBell size={14} />}
                title="No upcoming alerts"
                actionLabel={onOpenReminders ? 'Add' : undefined}
                onAction={onOpenReminders}
              />
            ) : (
              <div className="space-y-1.5">
                {activeReminders.map((r) => (
                  <div
                    key={r.id}
                    className="rounded-xl clay-inset px-2.5 py-2 flex items-center justify-between gap-2"
                  >
                    <div className="min-w-0 flex-1">
                      <p className="text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                        {r.title}
                      </p>
                      <p className="text-[10px] font-mono tabular-nums text-[#6B6259] dark:text-[#9A8E80] truncate mt-0.5">
                        {formatReminderLocalTime(r.triggerAtUtc, r.timezone)} ·{' '}
                        <span
                          className={
                            r.status === 'missed' || r.status === 'ringing'
                              ? 'text-[#C94B30] dark:text-[#FF7E52] font-semibold'
                              : 'text-[#2C6769] dark:text-[#63BEB9]'
                          }
                        >
                          {r.status === 'missed'
                            ? 'Missed'
                            : r.status === 'ringing'
                              ? 'Now'
                              : formatReminderCountdown(r.triggerAtUtc, nowMs)}
                        </span>
                      </p>
                    </div>
                    <div className="flex items-center gap-1 shrink-0">
                      <button
                        type="button"
                        onClick={() => {
                          haptics.light();
                          void handleSnoozeReminder(r.id, 10);
                        }}
                        title="Snooze 10m"
                        className="h-6 px-1.5 rounded-md border border-[#1F1B18]/[0.09] dark:border-white/[0.09] text-[10px] font-mono tabular-nums text-[#5A5148] dark:text-[#CFC5B8]"
                      >
                        +10m
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          haptics.success();
                          void handleCompleteReminder(r.id);
                        }}
                        aria-label={`Complete ${r.title}`}
                        title="Mark Done"
                        className="w-6 h-6 rounded-md bg-[#2C6769]/12 dark:bg-[#34A88B]/18 text-[#2C6769] dark:text-[#63BEB9] flex items-center justify-center"
                      >
                        <Check size={11} strokeWidth={2.5} />
                      </button>
                    </div>
                  </div>
                ))}
              </div>
            )}
          </section>
        </div>

        {/* Footer Shortcut Legend */}
        <div className="px-4 py-2.5 border-t border-[#1F1B18]/[0.07] dark:border-white/[0.07] flex items-center justify-between text-[10px] text-[#7A7066] dark:text-[#8E8275] font-mono">
          <span>Prompt: Ctrl+K</span>
          <span>Drawer: Ctrl+.</span>
        </div>
      </aside>
    );

    if (isDrawerMode) {
      return (
        <div className="fixed inset-0 z-50 flex justify-end">
          <div
            onClick={onClosePanel}
            className="fixed inset-0 bg-black/50 backdrop-blur-xs transition-opacity"
          />
          <div className="relative z-10 h-full">{panelBody}</div>
        </div>
      );
    }

    return panelBody;
  }
);

DesktopTelemetryPanel.displayName = 'DesktopTelemetryPanel';
