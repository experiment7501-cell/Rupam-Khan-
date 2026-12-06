/**
 * Audio-Safe Reminder Alert Manager & Voice Engine Bridge
 *
 * - Pure Web Audio API synthetic chime & looping alarm generator (100% offline, zero MP3 dependencies).
 * - Active Session Coexistence: When Live Voice Call, Live Vision, or active microphone recording
 *   is running, plays ONLY a subtle non-blocking chime and shows the visual toast — NEVER cuts off
 *   audio streams, never interrupts the mic, and never talks over the active call.
 * - For `'alarm'` / `'urgent'` reminders while idle, loops a tasteful synthetic alert tone that
 *   auto-silences after 60 seconds.
 */

import type { AssistantLanguage } from './assistantPersonality';
import type { ReminderItem } from './reminderStore';

export interface ActiveReminderAlert {
  reminder: ReminderItem;
  instanceId: string;
  firedAtMs: number;
  mutedForActiveCall: boolean;
}

export interface ReminderAlertHooks {
  isMediaSessionActive: () => boolean;
  speakReminder: (text: string) => void;
  getAssistantLanguage: () => AssistantLanguage;
}

type AlertListener = (alerts: ActiveReminderAlert[]) => void;

const activeAlerts: ActiveReminderAlert[] = [];
const alertListeners = new Set<AlertListener>();

let hooks: ReminderAlertHooks = {
  isMediaSessionActive: () => false,
  speakReminder: () => {},
  getAssistantLanguage: () => 'hinglish',
};

let sharedAudioCtx: AudioContext | null = null;
let audioUnlockArmed = false;
let alarmLoopIntervalId: ReturnType<typeof setInterval> | null = null;
let alarmAutoSilenceTimeoutId: ReturnType<typeof setTimeout> | null = null;
let pendingSpeechTimeoutId: ReturnType<typeof setTimeout> | null = null;

function notifyAlertListeners(): void {
  const snapshot = [...activeAlerts];
  for (const fn of alertListeners) {
    try {
      fn(snapshot);
    } catch {
      // isolate subscriber errors
    }
  }
}

export function configureReminderAlertHooks(nextHooks: Partial<ReminderAlertHooks>): void {
  hooks = { ...hooks, ...nextHooks };
}

export function getActiveReminderAlerts(): ActiveReminderAlert[] {
  return [...activeAlerts];
}

export function subscribeActiveReminderAlerts(listener: AlertListener): () => void {
  alertListeners.add(listener);
  try {
    listener([...activeAlerts]);
  } catch {
    // ignore
  }
  return () => {
    alertListeners.delete(listener);
  };
}

function getOrCreateAudioContext(): AudioContext | null {
  if (typeof window === 'undefined') return null;
  const AudioCtx =
    window.AudioContext ||
    (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
  if (!AudioCtx) return null;
  try {
    if (!sharedAudioCtx || sharedAudioCtx.state === 'closed') {
      sharedAudioCtx = new AudioCtx();
    }
    if (sharedAudioCtx.state === 'suspended') {
      void sharedAudioCtx.resume().catch(() => {});
    }
    return sharedAudioCtx;
  } catch {
    return null;
  }
}

/**
 * Installs a one-time passive user-gesture listener so Web Audio unlocks cleanly
 * on iOS Safari, Android WebViews (API 23–35), and Desktop Chrome/Edge/Firefox.
 */
export function armReminderAudioUnlock(): void {
  if (audioUnlockArmed || typeof window === 'undefined') return;
  audioUnlockArmed = true;

  const unlock = () => {
    try {
      const ctx = getOrCreateAudioContext();
      if (ctx && ctx.state === 'suspended') {
        void ctx.resume().catch(() => {});
      }
    } catch {
      // ignore
    }
    window.removeEventListener('pointerdown', unlock);
    window.removeEventListener('touchstart', unlock);
    window.removeEventListener('keydown', unlock);
  };

  window.addEventListener('pointerdown', unlock, { passive: true, once: true });
  window.addEventListener('touchstart', unlock, { passive: true, once: true });
  window.addEventListener('keydown', unlock, { passive: true, once: true });
}

/**
 * Plays a gentle, non-intrusive dual-harmonic chime via Web Audio API.
 * Safe to play during active calls or idle state without external audio assets.
 */
export function playSubtleChime(volume = 0.14): void {
  const ctx = getOrCreateAudioContext();
  if (!ctx) return;
  try {
    const now = ctx.currentTime;
    const tones = [
      { freq: 880, start: 0, dur: 0.22, gain: volume },
      { freq: 1174.66, start: 0.14, dur: 0.36, gain: volume * 0.85 },
    ];
    for (const t of tones) {
      const osc = ctx.createOscillator();
      const amp = ctx.createGain();
      osc.type = 'sine';
      osc.frequency.setValueAtTime(t.freq, now + t.start);
      amp.gain.setValueAtTime(0.0001, now + t.start);
      amp.gain.exponentialRampToValueAtTime(Math.max(0.001, t.gain), now + t.start + 0.025);
      amp.gain.exponentialRampToValueAtTime(0.0001, now + t.start + t.dur);
      osc.connect(amp);
      amp.connect(ctx.destination);
      osc.start(now + t.start);
      osc.stop(now + t.start + t.dur + 0.02);
    }
  } catch {
    // Ignore autoplay restriction errors silently
  }
}

function playAlarmPulse(): void {
  const ctx = getOrCreateAudioContext();
  if (!ctx) return;
  try {
    const now = ctx.currentTime;
    const notes = [
      { freq: 783.99, start: 0, dur: 0.18 },
      { freq: 1046.5, start: 0.22, dur: 0.22 },
      { freq: 1318.51, start: 0.48, dur: 0.28 },
    ];
    for (const n of notes) {
      const osc = ctx.createOscillator();
      const amp = ctx.createGain();
      osc.type = 'triangle';
      osc.frequency.setValueAtTime(n.freq, now + n.start);
      amp.gain.setValueAtTime(0.0001, now + n.start);
      amp.gain.exponentialRampToValueAtTime(0.18, now + n.start + 0.02);
      amp.gain.exponentialRampToValueAtTime(0.0001, now + n.start + n.dur);
      osc.connect(amp);
      amp.connect(ctx.destination);
      osc.start(now + n.start);
      osc.stop(now + n.start + n.dur + 0.02);
    }
  } catch {
    // ignore
  }
}

export function stopAlertAudio(): void {
  if (alarmLoopIntervalId) {
    clearInterval(alarmLoopIntervalId);
    alarmLoopIntervalId = null;
  }
  if (alarmAutoSilenceTimeoutId) {
    clearTimeout(alarmAutoSilenceTimeoutId);
    alarmAutoSilenceTimeoutId = null;
  }
  if (pendingSpeechTimeoutId) {
    clearTimeout(pendingSpeechTimeoutId);
    pendingSpeechTimeoutId = null;
  }
}

/**
 * Starts a subtle looping alarm tone (Web Audio API) that auto-silences after `maxSeconds` (default 60s).
 */
export function startAlarmLoop(maxSeconds = 60): void {
  stopAlertAudio();
  playAlarmPulse();
  alarmLoopIntervalId = setInterval(() => {
    // Auto-silence immediately if user enters an active voice/vision call mid-alarm
    if (hooks.isMediaSessionActive()) {
      stopAlertAudio();
      return;
    }
    playAlarmPulse();
  }, 2400);

  alarmAutoSilenceTimeoutId = setTimeout(() => {
    stopAlertAudio();
  }, Math.max(5, maxSeconds) * 1000);
}

/**
 * Builds a concise, natural spoken announcement matching JARVIS's active assistant language.
 */
export function buildSpokenReminderText(
  reminder: ReminderItem,
  language: AssistantLanguage = hooks.getAssistantLanguage()
): string {
  const title = reminder.title.trim();
  if (language === 'english') {
    if (reminder.kind === 'alarm') return `Sir, alarm: ${title}.`;
    if (reminder.kind === 'timer') return `Sir, timer finished: ${title}.`;
    return `Sir, reminder: ${title}.`;
  }
  if (language === 'benglish') {
    if (reminder.kind === 'alarm') return `Sir, alarm bajche: ${title}.`;
    if (reminder.kind === 'timer') return `Sir, timer shesh hoyeche: ${title}.`;
    return `Sir, reminder ache: ${title}.`;
  }
  // Default Hinglish / Hindi
  if (reminder.kind === 'alarm') return `Sir, alarm baj raha hai: ${title}.`;
  if (reminder.kind === 'timer') return `Sir, timer complete ho gaya hai: ${title}.`;
  return `Sir, reminder hai: ${title}.`;
}

/**
 * Triggers a foreground reminder alert with full active-session coexistence protection.
 */
export function triggerForegroundReminderAlert(
  reminder: ReminderItem,
  instanceId: string
): ActiveReminderAlert {
  const mediaActive = Boolean(hooks.isMediaSessionActive());

  // Prevent duplicate active toast entries for the same reminder/instance
  const existingIdx = activeAlerts.findIndex(
    (a) => a.reminder.id === reminder.id || a.instanceId === instanceId
  );
  const entry: ActiveReminderAlert = {
    reminder,
    instanceId,
    firedAtMs: Date.now(),
    mutedForActiveCall: mediaActive,
  };

  if (existingIdx >= 0) {
    activeAlerts[existingIdx] = entry;
  } else {
    activeAlerts.unshift(entry);
  }
  notifyAlertListeners();

  if (mediaActive) {
    // Active Live Voice / Live Vision / Dictation coexistence:
    // Play a quiet, brief chime ONLY — never speak aloud or disrupt mic/audio streams.
    playSubtleChime(0.11);
    return entry;
  }

  const isUrgentLoop = reminder.kind === 'alarm' || reminder.priority === 'urgent';
  if (isUrgentLoop) {
    startAlarmLoop(60);
  } else {
    playSubtleChime(0.16);
  }

  if (reminder.speakAloud) {
    const spoken = buildSpokenReminderText(reminder, hooks.getAssistantLanguage());
    if (pendingSpeechTimeoutId) {
      clearTimeout(pendingSpeechTimeoutId);
    }
    pendingSpeechTimeoutId = setTimeout(() => {
      pendingSpeechTimeoutId = null;
      // Re-check right before speaking in case user opened a call during the 350ms gap
      if (hooks.isMediaSessionActive()) return;
      try {
        hooks.speakReminder(spoken);
      } catch {
        // ignore TTS failure
      }
    }, 350);
  }

  return entry;
}

export function dismissActiveReminderAlert(reminderId: string): void {
  const idx = activeAlerts.findIndex((a) => a.reminder.id === reminderId);
  if (idx >= 0) {
    activeAlerts.splice(idx, 1);
  }
  const hasRemainingUrgent = activeAlerts.some(
    (a) => !a.mutedForActiveCall && (a.reminder.kind === 'alarm' || a.reminder.priority === 'urgent')
  );
  if (!hasRemainingUrgent) {
    stopAlertAudio();
  }
  notifyAlertListeners();
}

export function clearAllActiveReminderAlerts(): void {
  activeAlerts.length = 0;
  stopAlertAudio();
  notifyAlertListeners();
}
