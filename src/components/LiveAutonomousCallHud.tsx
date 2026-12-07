import React, { useState, useEffect, useRef, useCallback } from 'react';
import {
  PhoneIncoming,
  PhoneOutgoing,
  PhoneOff,
  UserCheck,
  MapPin,
  Languages,
  Volume2,
  Bot,
  Users,
  X,
} from 'lucide-react';
import {
  subscribeLiveCallHudState,
  subscribeNativeCallEnded,
  getLiveCallHudState,
  letJarvisHandleIncomingCall,
  connectActiveAiCallSession,
  takeOverActiveAiCall,
  endActiveAiCall,
  selectDisambiguatedOutboundContact,
  cancelDisambiguatedOutboundCall,
  type AutonomousCallRuntimeSnapshot,
  type OutboundCallContactCandidate,
} from '../lib/automationBridge';
import { isNativeApp } from '../lib/apiConfig';
import { haptics } from '../lib/haptics';

interface LiveAutonomousCallHudProps {
  onSpeakText?: (text: string) => void;
}

export const LiveAutonomousCallHud: React.FC<LiveAutonomousCallHudProps> = ({ onSpeakText }) => {
  const [runtime, setRuntime] = useState<AutonomousCallRuntimeSnapshot | null>(null);
  const [elapsedSec, setElapsedSec] = useState(0);
  const transcriptEndRef = useRef<HTMLDivElement | null>(null);

  const stageStr = runtime ? String(runtime.stage) : 'IDLE';
  const isTerminalStage =
    !runtime ||
    stageStr === 'IDLE' ||
    stageStr === 'FINALIZED_UNBRIEFED' ||
    stageStr === 'POLITE_WRAP_UP' ||
    stageStr === 'DISCONNECTED' ||
    stageStr === 'NO_ANSWER_TIMEOUT';

  const syncHud = useCallback(() => {
    if (typeof document !== 'undefined' && document.visibilityState === 'hidden') {
      return;
    }
    void getLiveCallHudState().then(({ runtime: latest }) => {
      setRuntime({ ...latest });
    });
  }, []);

  useEffect(() => {
    let active = true;
    syncHud();
    const unsub = subscribeLiveCallHudState((next) => {
      if (active) setRuntime({ ...next });
    });
    const unsubEnded = subscribeNativeCallEnded(() => {
      if (active) {
        setRuntime(null);
        setElapsedSec(0);
      }
    });
    const onVisibilityChange = () => {
      if (document.visibilityState === 'visible') {
        syncHud();
      }
    };
    document.addEventListener('visibilitychange', onVisibilityChange);
    return () => {
      active = false;
      unsub();
      unsubEnded();
      document.removeEventListener('visibilitychange', onVisibilityChange);
    };
  }, [syncHud]);

  // Adaptive native polling: 900ms during active/ringing calls, 3500ms while idle, paused when hidden
  useEffect(() => {
    if (!isNativeApp()) return;
    const intervalMs = isTerminalStage ? 3500 : 900;
    const nativePoll = window.setInterval(syncHud, intervalMs);
    return () => window.clearInterval(nativePoll);
  }, [isTerminalStage, syncHud]);

  // On web, automatically transition outgoing ringing calls into active AI conversation after a brief ring
  useEffect(() => {
    if (
      isNativeApp() ||
      !runtime ||
      runtime.direction !== 'OUTBOUND' ||
      (runtime.stage !== 'RINGING' && runtime.stage !== 'DIALING')
    ) {
      return;
    }
    const connectTimer = window.setTimeout(() => {
      void connectActiveAiCallSession().then((next) => {
        setRuntime({ ...next });
        if (next.lastSpokenAssistantLine && onSpeakText) {
          onSpeakText(next.lastSpokenAssistantLine);
        }
      });
    }, 2200);
    return () => window.clearTimeout(connectTimer);
  }, [runtime?.stage, runtime?.direction, runtime?.phoneNumber, onSpeakText]);

  useEffect(() => {
    if (isTerminalStage || stageStr === 'DISAMBIGUATING') {
      setElapsedSec(0);
      return;
    }
    const updateTimer = () => {
      const started = runtime?.callStartedAtMs || Date.now();
      setElapsedSec(Math.max(0, Math.floor((Date.now() - started) / 1000)));
    };
    updateTimer();
    const timer = window.setInterval(updateTimer, 1000);
    return () => window.clearInterval(timer);
  }, [isTerminalStage, stageStr, runtime?.callStartedAtMs]);

  useEffect(() => {
    transcriptEndRef.current?.scrollIntoView({ behavior: 'smooth', block: 'end' });
  }, [runtime?.transcript?.length]);

  if (isTerminalStage || !runtime) {
    return null;
  }

  const handleSelectCandidate = async (candidate: OutboundCallContactCandidate) => {
    haptics.medium();
    const next = await selectDisambiguatedOutboundContact(candidate);
    setRuntime({ ...next });
  };

  const handleCancelDisambiguation = async () => {
    haptics.light();
    const next = await cancelDisambiguatedOutboundCall();
    setRuntime({ ...next });
  };

  // Pre-Dial Multi-Contact Disambiguation Card
  if (runtime.stage === 'DISAMBIGUATING' && runtime.disambiguationCandidates?.length) {
    return (
      <div
        className="fixed bottom-4 right-4 left-4 md:left-auto md:w-[420px] z-[85] rounded-3xl clay-card overflow-hidden"
        style={{ marginBottom: 'env(safe-area-inset-bottom, 0px)' }}
      >
        <div className="px-4 py-3.5 border-b border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.09] flex items-center justify-between gap-3">
          <div className="flex items-center gap-3 min-w-0">
            <div className="w-10 h-10 rounded-2xl clay-btn-primary flex items-center justify-center shrink-0">
              <Users size={17} />
            </div>
            <div className="min-w-0">
              <span className="text-[11px] font-semibold uppercase tracking-wider text-[#C94B30] dark:text-[#F07A5B]">
                Choose Contact Before Dialing
              </span>
              <p className="text-sm font-display font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                Which &ldquo;{runtime.disambiguationQuery || runtime.callerName}&rdquo; should JARVIS call?
              </p>
            </div>
          </div>
          <button
            type="button"
            onClick={() => void handleCancelDisambiguation()}
            aria-label="Cancel call disambiguation"
            className="w-11 h-11 rounded-2xl clay-btn-soft flex items-center justify-center text-[#5E544B] dark:text-[#C9BEB0] shrink-0"
          >
            <X size={16} />
          </button>
        </div>

        <div className="p-3.5 space-y-2 max-h-60 overflow-y-auto custom-scrollbar">
          {runtime.disambiguationCandidates.map((candidate) => (
            <button
              key={candidate.id}
              type="button"
              onClick={() => void handleSelectCandidate(candidate)}
              className="w-full min-h-[54px] px-3.5 py-2.5 rounded-2xl clay-btn-soft flex items-center justify-between gap-3 text-left transition-transform active:scale-[0.99]"
            >
              <div className="min-w-0">
                <p className="text-sm font-display font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
                  {candidate.displayName}
                </p>
                <p className="text-xs font-mono tabular-nums text-[#5E544B] dark:text-[#C9BEB0] truncate mt-0.5">
                  {candidate.phoneNumber}
                  {candidate.phoneLabel ? ` · ${candidate.phoneLabel}` : ''}
                </p>
              </div>
              <span className="min-h-[36px] px-3 rounded-xl clay-btn-primary text-xs font-semibold inline-flex items-center gap-1.5 shrink-0">
                <PhoneOutgoing size={13} />
                <span>Call</span>
              </span>
            </button>
          ))}
        </div>
      </div>
    );
  }

  const isOutbound = runtime.direction === 'OUTBOUND';
  const isRinging =
    runtime.stage === 'RINGING' ||
    runtime.stage === 'DIALING' ||
    runtime.stage === 'INCOMING_RINGING' ||
    runtime.stage === 'RINGING_COUNTDOWN' ||
    runtime.stage === 'PRE_RESOLVE_REGION';
  const isUserTakenOver = runtime.stage === 'USER_TAKEN_OVER' || Boolean(runtime.isUserTakenOver);

  const formatTimer = (sec: number): string => {
    const mins = Math.floor(sec / 60);
    const rem = sec % 60;
    return `${String(mins).padStart(2, '0')}:${String(rem).padStart(2, '0')}`;
  };

  const handleLetJarvisHandle = async () => {
    haptics.medium();
    const next = await letJarvisHandleIncomingCall();
    setRuntime({ ...next });
    if (next.lastSpokenAssistantLine && onSpeakText) {
      onSpeakText(next.lastSpokenAssistantLine);
    }
  };

  const handleTakeOver = async () => {
    haptics.medium();
    const next = await takeOverActiveAiCall();
    setRuntime({ ...next });
  };

  const handleEndCall = async () => {
    haptics.medium();
    const next = await endActiveAiCall();
    const nextStage = String(next.stage || 'IDLE');
    if (
      isNativeApp() ||
      nextStage === 'IDLE' ||
      nextStage === 'FINALIZED_UNBRIEFED' ||
      nextStage === 'DISCONNECTED' ||
      nextStage === 'NO_ANSWER_TIMEOUT' ||
      nextStage === 'POLITE_WRAP_UP'
    ) {
      setRuntime(null);
      setElapsedSec(0);
    } else {
      setRuntime({ ...next });
    }
  };

  const aiStatusLabel = isUserTakenOver
    ? 'You are in control'
    : isRinging
      ? isOutbound
        ? 'Ringing · Waiting for answer (JARVIS silent)'
        : `Auto-answering in ${runtime.countdownRemainingSec}s`
      : runtime.aiVoiceState === 'SPEAKING'
        ? 'JARVIS speaking on your behalf'
        : 'JARVIS listening';

  return (
    <div
      className="fixed bottom-4 right-4 left-4 md:left-auto md:w-[420px] z-[85] rounded-3xl clay-card overflow-hidden"
      style={{ marginBottom: 'env(safe-area-inset-bottom, 0px)' }}
    >
      {/* Top Call Header */}
      <div className="px-4 py-3.5 border-b border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.09] flex items-center justify-between gap-3">
        <div className="flex items-center gap-3 min-w-0">
          <div
            className={`w-10 h-10 rounded-2xl flex items-center justify-center shrink-0 ${
              isOutbound ? 'clay-btn-primary' : 'clay-btn-teal'
            }`}
          >
            {isOutbound ? <PhoneOutgoing size={17} /> : <PhoneIncoming size={17} />}
          </div>
          <div className="min-w-0">
            <div className="flex items-center gap-1.5">
              <span className="text-[11px] font-semibold uppercase tracking-wider text-[#2C6769] dark:text-[#63BEB9]">
                {isOutbound ? 'Outgoing Call' : 'Incoming Call'}
              </span>
              <span className="text-[11px] font-mono tabular-nums text-[#5E544B] dark:text-[#C9BEB0]">
                · SIM {runtime.simSlot || 1}
              </span>
            </div>
            <p className="text-sm font-display font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
              {runtime.callerName || 'Caller'}
            </p>
            {runtime.phoneNumber && (
              <p className="text-[11px] font-mono tabular-nums text-[#5E544B] dark:text-[#C9BEB0] truncate">
                {runtime.phoneNumber}
              </p>
            )}
          </div>
        </div>

        <div className="text-right shrink-0">
          <span className="font-mono tabular-nums text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
            {formatTimer(elapsedSec)}
          </span>
          <p className="text-[11px] text-[#5E544B] dark:text-[#C9BEB0] mt-0.5">{aiStatusLabel}</p>
        </div>
      </div>

      {/* Region & Active Language Bar */}
      <div className="px-4 py-2.5 border-b border-[#1F1B18]/[0.06] dark:border-[#F4EEE6]/[0.08] flex flex-wrap items-center justify-between gap-2 text-xs">
        <div className="inline-flex items-center gap-1.5 text-[#5E544B] dark:text-[#D4C9BC]">
          <MapPin size={13} className="text-[#2C6769] dark:text-[#63BEB9] shrink-0" />
          <span className="font-medium">{runtime.telecomCircle || 'Regional'}</span>
        </div>

        <div className="inline-flex items-center gap-1.5">
          <Languages size={13} className="text-[#C94B30] dark:text-[#F07A5B] shrink-0" />
          <span className="font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
            {runtime.languageLabel || runtime.detectedLanguage || runtime.preResolvedLanguage}
          </span>
        </div>
      </div>

      {/* Outgoing Call Objective */}
      {isOutbound && runtime.conversationGoal && (
        <div className="px-4 py-2.5 border-b border-[#1F1B18]/[0.06] dark:border-[#F4EEE6]/[0.08] text-xs text-[#5E544B] dark:text-[#D4C9BC]">
          <span className="font-semibold text-[#2C6769] dark:text-[#63BEB9]">Objective: </span>
          {runtime.conversationGoal}
        </div>
      )}

      {/* Live Voice Status Row */}
      <div className="px-4 py-2 border-b border-[#1F1B18]/[0.06] dark:border-[#F4EEE6]/[0.08] flex items-center justify-between gap-2 text-xs text-[#5E544B] dark:text-[#C9BEB0]">
        <div className="flex items-center gap-2 min-w-0">
          <Volume2 size={14} className="shrink-0 text-[#2C6769] dark:text-[#63BEB9]" />
          <span className="truncate">{aiStatusLabel}</span>
        </div>
        {runtime.speakerphoneActive && (
          <span className="text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9] shrink-0">
            Speakerphone ON
          </span>
        )}
      </div>

      {/* Actionable Voice / Pickup Diagnostic Notice */}
      {runtime.voiceDiagnosticMessage && (
        <div className="px-4 py-2.5 border-b border-[#DC5537]/20 bg-[#DC5537]/10 dark:bg-[#DC5537]/15 text-xs font-medium text-[#B84025] dark:text-[#F5A087] leading-snug">
          {runtime.voiceDiagnosticMessage}
        </div>
      )}

      {/* Live Dual-Speaker Transcript */}
      <div className="px-4 py-3 max-h-44 overflow-y-auto custom-scrollbar space-y-2">
        {!runtime.transcript || runtime.transcript.length === 0 ? (
          <div className="rounded-2xl clay-inset px-3.5 py-3 text-xs text-[#5E544B] dark:text-[#C9BEB0]">
            {isRinging
              ? 'Waiting silently for the call to be answered...'
              : 'Live conversation transcript will appear here.'}
          </div>
        ) : (
          runtime.transcript.map((turn, idx) => {
            const isJarvis = turn.speaker === 'JARVIS';
            return (
              <div
                key={`${turn.timestampMs}-${idx}`}
                className={`p-3 rounded-2xl text-xs leading-relaxed ${
                  isJarvis
                    ? 'clay-surface-soft border border-[#2C6769]/22 dark:border-[#63BEB9]/26 text-[#1F1B18] dark:text-[#F4EEE6]'
                    : 'clay-inset text-[#3A342E] dark:text-[#DED4C8]'
                }`}
              >
                <div className="flex items-center justify-between mb-0.5">
                  <span
                    className={`font-semibold text-[11px] ${
                      isJarvis
                        ? 'text-[#2C6769] dark:text-[#63BEB9]'
                        : 'text-[#5E544B] dark:text-[#C9BEB0]'
                    }`}
                  >
                    {isJarvis ? 'JARVIS' : runtime.callerName || 'Caller'}
                  </span>
                  <span className="font-mono tabular-nums text-[10px] text-[#5E544B] dark:text-[#C9BEB0]">
                    {turn.languageCode}
                  </span>
                </div>
                <p>{turn.text}</p>
              </div>
            );
          })
        )}
        <div ref={transcriptEndRef} />
      </div>

      {/* Bottom Tactile Action Bar — Take Over & End Call */}
      <div className="px-4 py-3.5 border-t border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.09] flex items-center justify-between gap-2.5">
        {isRinging && !isOutbound && (
          <button
            type="button"
            onClick={() => void handleLetJarvisHandle()}
            className="flex-1 min-h-[44px] px-3.5 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-1.5"
          >
            <Bot size={15} />
            <span>Let JARVIS Handle</span>
          </button>
        )}

        {!isUserTakenOver && (
          <button
            type="button"
            onClick={() => void handleTakeOver()}
            className="flex-1 min-h-[44px] px-3.5 rounded-2xl clay-btn-primary text-xs font-semibold inline-flex items-center justify-center gap-1.5"
          >
            <UserCheck size={15} />
            <span>Take Over Call</span>
          </button>
        )}

        <button
          type="button"
          onClick={() => void handleEndCall()}
          className="min-h-[44px] px-4 rounded-2xl clay-btn-danger text-xs font-semibold inline-flex items-center justify-center gap-1.5 shrink-0"
        >
          <PhoneOff size={15} />
          <span>End Call</span>
        </button>
      </div>
    </div>
  );
};

