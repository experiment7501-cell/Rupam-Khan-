import React, { useState, useEffect, useRef } from 'react';
import {
  PhoneIncoming,
  PhoneOutgoing,
  PhoneOff,
  UserCheck,
  MapPin,
  Languages,
  Volume2,
  Bot,
  PhoneCall,
} from 'lucide-react';
import {
  subscribeLiveCallHudState,
  getLiveCallHudState,
  letJarvisHandleIncomingCall,
  connectActiveAiCallSession,
  takeOverActiveAiCall,
  endActiveAiCall,
  type AutonomousCallRuntimeSnapshot,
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

  useEffect(() => {
    let active = true;
    const syncHud = () => {
      void getLiveCallHudState().then(({ runtime: latest }) => {
        if (active) setRuntime({ ...latest });
      });
    };
    syncHud();
    const unsub = subscribeLiveCallHudState((next) => {
      if (active) setRuntime({ ...next });
    });
    const nativePoll = isNativeApp() ? window.setInterval(syncHud, 1000) : null;
    return () => {
      active = false;
      unsub();
      if (nativePoll !== null) window.clearInterval(nativePoll);
    };
  }, []);

  const stageStr = runtime ? String(runtime.stage) : 'IDLE';
  const isTerminalStage =
    !runtime ||
    stageStr === 'IDLE' ||
    stageStr === 'FINALIZED_UNBRIEFED' ||
    stageStr === 'DISCONNECTED' ||
    stageStr === 'NO_ANSWER_TIMEOUT';

  useEffect(() => {
    if (isTerminalStage) {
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
  }, [isTerminalStage, runtime?.callStartedAtMs]);

  useEffect(() => {
    transcriptEndRef.current?.scrollIntoView({ behavior: 'smooth', block: 'end' });
  }, [runtime?.transcript?.length]);

  if (isTerminalStage || !runtime) {
    return null;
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

  const handleConnectOutbound = async () => {
    haptics.medium();
    const next = await connectActiveAiCallSession();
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
    setRuntime({ ...next });
  };

  const aiStatusLabel = isUserTakenOver
    ? 'You are in control'
    : isRinging
      ? isOutbound
        ? 'Connecting call'
        : `Auto-answering in ${runtime.countdownRemainingSec}s`
      : runtime.aiVoiceState === 'SPEAKING'
        ? 'JARVIS speaking'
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
              <span className="text-[11px] font-mono tabular-nums text-[#7A7066] dark:text-[#9A8E80]">
                · SIM {runtime.simSlot || 1}
              </span>
            </div>
            <p className="text-sm font-display font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate">
              {runtime.callerName || 'Caller'}
            </p>
            {runtime.phoneNumber && (
              <p className="text-[11px] font-mono text-[#6B6259] dark:text-[#A89C8E] truncate">
                {runtime.phoneNumber}
              </p>
            )}
          </div>
        </div>

        <div className="text-right shrink-0">
          <span className="font-mono tabular-nums text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
            {formatTimer(elapsedSec)}
          </span>
          <p className="text-[11px] text-[#6B6259] dark:text-[#A89C8E] mt-0.5">{aiStatusLabel}</p>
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

      {/* Outbound Call Objective */}
      {isOutbound && runtime.conversationGoal && (
        <div className="px-4 py-2.5 border-b border-[#1F1B18]/[0.06] dark:border-[#F4EEE6]/[0.08] text-xs text-[#5E544B] dark:text-[#D4C9BC]">
          <span className="font-semibold text-[#2C6769] dark:text-[#63BEB9]">Objective: </span>
          {runtime.conversationGoal}
        </div>
      )}

      {/* Live Voice Status Row */}
      <div className="px-4 py-2 border-b border-[#1F1B18]/[0.06] dark:border-[#F4EEE6]/[0.08] flex items-center gap-2 text-xs text-[#6B6259] dark:text-[#A89C8E]">
        <Volume2
          size={14}
          className={`shrink-0 text-[#2C6769] dark:text-[#63BEB9] ${
            !isRinging && !isUserTakenOver ? 'animate-pulse' : ''
          }`}
        />
        <span className="truncate">{aiStatusLabel}</span>
      </div>

      {/* Live Dual-Speaker Transcript */}
      <div className="px-4 py-3 max-h-44 overflow-y-auto custom-scrollbar space-y-2">
        {!runtime.transcript || runtime.transcript.length === 0 ? (
          <div className="rounded-2xl clay-inset px-3.5 py-3 text-xs text-[#6B6259] dark:text-[#A89C8E]">
            {isRinging
              ? 'Waiting for the call to connect...'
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
                        : 'text-[#6B6259] dark:text-[#A89C8E]'
                    }`}
                  >
                    {isJarvis ? 'JARVIS' : runtime.callerName || 'Caller'}
                  </span>
                  <span className="font-mono text-[10px] text-[#7A7066] dark:text-[#9A8E80]">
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

      {/* Bottom Tactile Action Bar */}
      <div className="px-4 py-3.5 border-t border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.09] flex items-center justify-between gap-2.5">
        {isRinging ? (
          isOutbound ? (
            <button
              type="button"
              onClick={() => void handleConnectOutbound()}
              className="flex-1 min-h-[44px] px-3.5 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-1.5"
            >
              <PhoneCall size={15} />
              <span>Mark Connected</span>
            </button>
          ) : (
            <button
              type="button"
              onClick={() => void handleLetJarvisHandle()}
              className="flex-1 min-h-[44px] px-3.5 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-1.5"
            >
              <Bot size={15} />
              <span>Let JARVIS Handle</span>
            </button>
          )
        ) : (
          !isUserTakenOver && (
            <button
              type="button"
              onClick={() => void handleTakeOver()}
              className="flex-1 min-h-[44px] px-3.5 rounded-2xl clay-btn-primary text-xs font-semibold inline-flex items-center justify-center gap-1.5"
            >
              <UserCheck size={15} />
              <span>Take Over Call</span>
            </button>
          )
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
