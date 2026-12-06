import React, { useState, useEffect, useRef } from 'react';
import {
  PhoneIncoming,
  PhoneOutgoing,
  PhoneOff,
  UserCheck,
  MapPin,
  Languages,
  Send,
  Volume2,
  Bot,
  Sparkles,
} from 'lucide-react';
import {
  subscribeLiveCallHudState,
  getLiveCallHudState,
  letJarvisHandleIncomingCall,
  connectActiveAiCallSession,
  takeOverActiveAiCall,
  endActiveAiCall,
  injectCallerTurnWithBargeIn,
  type AutonomousCallRuntimeSnapshot,
} from '../lib/automationBridge';
import { isNativeApp } from '../lib/apiConfig';

interface LiveAutonomousCallHudProps {
  onSpeakText?: (text: string) => void;
}

export const LiveAutonomousCallHud: React.FC<LiveAutonomousCallHudProps> = ({ onSpeakText }) => {
  const [runtime, setRuntime] = useState<AutonomousCallRuntimeSnapshot | null>(null);
  const [callerInput, setCallerInput] = useState('');
  const [elapsedSec, setElapsedSec] = useState(0);
  const [isSubmittingTurn, setIsSubmittingTurn] = useState(false);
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
    const next = await letJarvisHandleIncomingCall();
    setRuntime({ ...next });
    if (next.lastSpokenAssistantLine && onSpeakText) {
      onSpeakText(next.lastSpokenAssistantLine);
    }
  };

  const handleConnectOutbound = async () => {
    const next = await connectActiveAiCallSession();
    setRuntime({ ...next });
    if (next.lastSpokenAssistantLine && onSpeakText) {
      onSpeakText(next.lastSpokenAssistantLine);
    }
  };

  const handleTakeOver = async () => {
    const next = await takeOverActiveAiCall();
    setRuntime({ ...next });
  };

  const handleEndCall = async () => {
    const next = await endActiveAiCall();
    setRuntime({ ...next });
  };

  const handleSendCallerTurn = async (textOverride?: string) => {
    const utterance = (textOverride ?? callerInput).trim();
    if (!utterance || isSubmittingTurn) return;
    setIsSubmittingTurn(true);
    setCallerInput('');
    try {
      const next = await injectCallerTurnWithBargeIn(utterance);
      setRuntime({ ...next });
      if (next.lastSpokenAssistantLine && onSpeakText) {
        onSpeakText(next.lastSpokenAssistantLine);
      }
    } finally {
      setIsSubmittingTurn(false);
    }
  };

  const aiStatusLabel = isUserTakenOver
    ? 'User Control Active (AI Silenced)'
    : isRinging
      ? isOutbound
        ? 'Dialing / Ringing (Silent Pre-Warm · Waiting for STATE_ACTIVE)'
        : `Incoming Ringing (${runtime.countdownRemainingSec}s to Auto-Pickup)`
      : runtime.aiVoiceState === 'SPEAKING'
        ? 'Speaking (JARVIS Original AI Voice)'
        : 'Listening (Instant Barge-In Armed)';

  return (
    <div className="fixed bottom-4 right-4 left-4 md:left-auto md:w-[430px] z-50 rounded-2xl bg-slate-950/95 text-slate-100 border border-cyan-500/40 shadow-2xl backdrop-blur-md overflow-hidden">
      {/* Top Call Header Bar */}
      <div className="px-4 py-3 bg-slate-900/90 border-b border-slate-800 flex items-center justify-between gap-3">
        <div className="flex items-center gap-2.5 min-w-0">
          <div
            className={`w-8 h-8 rounded-lg flex items-center justify-center shrink-0 ${
              isOutbound
                ? 'bg-cyan-500/20 text-cyan-300 border border-cyan-500/40'
                : 'bg-emerald-500/20 text-emerald-300 border border-emerald-500/40'
            }`}
          >
            {isOutbound ? (
              <PhoneOutgoing className="w-4 h-4" />
            ) : (
              <PhoneIncoming className="w-4 h-4" />
            )}
          </div>
          <div className="min-w-0">
            <div className="flex items-center gap-2">
              <span className="text-[11px] font-semibold uppercase tracking-wider text-cyan-400">
                {isOutbound ? 'Outbound AI Call' : 'Incoming AI Call'}
              </span>
              <span className="text-[11px] font-mono tabular-nums text-slate-400">
                · SIM {runtime.simSlot || 1}
              </span>
            </div>
            <p className="text-sm font-semibold text-white truncate">
              {runtime.callerName || 'Caller'}{' '}
              <span className="text-xs font-mono text-slate-400">{runtime.phoneNumber}</span>
            </p>
          </div>
        </div>

        <div className="text-right shrink-0">
          <span className="font-mono tabular-nums text-sm font-semibold text-cyan-300">
            {formatTimer(elapsedSec)}
          </span>
          <p className="text-[10px] text-slate-400">
            {runtime.bargeInCount ? `${runtime.bargeInCount} Barge-In` : 'Duplex Audio'}
          </p>
        </div>
      </div>

      {/* Pre-Call Geo-Location & Telecom Circle Language Badges */}
      <div className="px-4 py-2.5 bg-slate-900/50 border-b border-slate-800/80 flex flex-wrap items-center justify-between gap-2 text-xs">
        <div className="inline-flex items-center gap-1.5 text-slate-200">
          <MapPin className="w-3.5 h-3.5 text-cyan-400 shrink-0" />
          <span className="font-medium">{runtime.telecomCircle || 'India'}</span>
        </div>

        <div className="inline-flex items-center gap-1.5">
          <Languages className="w-3.5 h-3.5 text-amber-400 shrink-0" />
          {runtime.languageSwitchedMidCall ? (
            <span className="text-amber-300 font-medium">
              Switched: {runtime.languageLabel || runtime.detectedLanguage}
            </span>
          ) : (
            <span className="text-cyan-300 font-medium">
              Pre-set: {runtime.languageLabel || runtime.preResolvedLanguage}
            </span>
          )}
        </div>
      </div>

      {/* Outbound Conversation Goal Banner */}
      {isOutbound && runtime.conversationGoal && (
        <div className="px-4 py-2 bg-cyan-950/40 border-b border-cyan-500/20 text-xs text-cyan-200">
          <span className="font-semibold text-cyan-400">Call Goal: </span>
          {runtime.conversationGoal}
        </div>
      )}

      {/* Live AI Voice Status Indicator */}
      <div className="px-4 py-2 bg-slate-950 border-b border-slate-800/80 flex items-center justify-between text-xs">
        <div className="flex items-center gap-2 min-w-0">
          <Volume2 className="w-3.5 h-3.5 text-cyan-400 shrink-0 animate-pulse" />
          <span className="text-slate-300 truncate">{aiStatusLabel}</span>
        </div>
        <span className="text-[10px] font-mono text-slate-400 shrink-0">
          {runtime.resolutionSource || 'TELECOM_CIRCLE_GEO'}
        </span>
      </div>

      {/* Real-Time Dual-Speaker Scrolling Transcript */}
      <div className="px-4 py-3 max-h-44 overflow-y-auto space-y-2 bg-slate-950">
        {!runtime.transcript || runtime.transcript.length === 0 ? (
          <p className="text-xs text-slate-400 italic">
            {isRinging
              ? 'Strictly silent during DIALING/RINGING. Pre-warmed STT, LLM & JARVIS original TTS voice ready for STATE_ACTIVE...'
              : 'Waiting for first conversation turn...'}
          </p>
        ) : (
          runtime.transcript.map((turn, idx) => (
            <div
              key={`${turn.timestampMs}-${idx}`}
              className={`p-2.5 rounded-xl text-xs leading-relaxed ${
                turn.speaker === 'JARVIS'
                  ? 'bg-cyan-500/15 border border-cyan-500/30 text-cyan-100'
                  : 'bg-slate-800/90 border border-slate-700 text-slate-200'
              }`}
            >
              <div className="flex items-center justify-between mb-0.5">
                <span className="font-semibold text-[11px] uppercase tracking-wider text-cyan-300">
                  {turn.speaker === 'JARVIS' ? 'JARVIS (Original AI Voice)' : runtime.callerName || 'Caller'}
                </span>
                <span className="font-mono text-[10px] text-slate-400">{turn.languageCode}</span>
              </div>
              <p>{turn.text}</p>
            </div>
          ))
        )}
        <div ref={transcriptEndRef} />
      </div>

      {/* Live Caller Reply / Instant Barge-In & Mid-Call Language Switch Simulator */}
      {!isRinging && !isUserTakenOver && (
        <div className="px-4 py-2.5 bg-slate-900/80 border-t border-slate-800 space-y-2">
          <div className="flex items-center gap-1.5">
            <input
              type="text"
              value={callerInput}
              onChange={(e) => setCallerInput(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === 'Enter') {
                  e.preventDefault();
                  void handleSendCallerTurn();
                }
              }}
              placeholder="Simulate caller speech (triggers instant Barge-In)..."
              className="flex-1 px-2.5 py-1.5 rounded-lg text-xs bg-slate-950 border border-slate-700 text-slate-100 placeholder:text-slate-500"
            />
            <button
              type="button"
              disabled={isSubmittingTurn || !callerInput.trim()}
              onClick={() => void handleSendCallerTurn()}
              className="px-2.5 py-1.5 rounded-lg text-xs font-medium bg-cyan-600 text-white hover:bg-cyan-500 disabled:opacity-40 transition-colors inline-flex items-center gap-1 shrink-0"
            >
              <Send className="w-3 h-3" />
              <span>Speak</span>
            </button>
          </div>
          <div className="flex flex-wrap gap-1.5">
            <button
              type="button"
              onClick={() =>
                void handleSendCallerTurn('अरे भाई आज हिंदी में बात करो, मीटिंग 6 बजे है')
              }
              className="px-2 py-1 rounded-md text-[11px] bg-slate-800 hover:bg-slate-700 text-slate-300 transition-colors"
            >
              Test Hindi Switch (Barge-In)
            </button>
            <button
              type="button"
              onClick={() =>
                void handleSendCallerTurn('হ্যাঁ, আমি বিকেল ৫টার মিটিংয়ে থাকব')
              }
              className="px-2 py-1 rounded-md text-[11px] bg-slate-800 hover:bg-slate-700 text-slate-300 transition-colors"
            >
              Test Bengali Reply
            </button>
            <button
              type="button"
              onClick={() =>
                void handleSendCallerTurn('Hello please speak in English, confirm the schedule tomorrow')
              }
              className="px-2 py-1 rounded-md text-[11px] bg-slate-800 hover:bg-slate-700 text-slate-300 transition-colors"
            >
              Test English Switch
            </button>
          </div>
        </div>
      )}

      {/* Bottom Thumb-Zone Action Controls */}
      <div className="px-4 py-3 bg-slate-900 border-t border-slate-800 flex items-center justify-between gap-2">
        {isRinging ? (
          isOutbound ? (
            <button
              type="button"
              onClick={() => void handleConnectOutbound()}
              className="flex-1 inline-flex items-center justify-center gap-1.5 px-3 py-2 rounded-xl text-xs font-semibold bg-cyan-600 text-white hover:bg-cyan-500 transition-colors"
            >
              <Sparkles className="w-3.5 h-3.5" />
              <span>Recipient Answered (STATE_ACTIVE)</span>
            </button>
          ) : (
            <button
              type="button"
              onClick={() => void handleLetJarvisHandle()}
              className="flex-1 inline-flex items-center justify-center gap-1.5 px-3 py-2 rounded-xl text-xs font-semibold bg-emerald-600 text-white hover:bg-emerald-500 transition-colors"
            >
              <Bot className="w-3.5 h-3.5" />
              <span>Let JARVIS Handle</span>
            </button>
          )
        ) : (
          !isUserTakenOver && (
            <button
              type="button"
              onClick={() => void handleTakeOver()}
              className="flex-1 inline-flex items-center justify-center gap-1.5 px-3 py-2 rounded-xl text-xs font-semibold bg-amber-600 text-white hover:bg-amber-500 transition-colors"
            >
              <UserCheck className="w-3.5 h-3.5" />
              <span>Take Over Call</span>
            </button>
          )
        )}

        <button
          type="button"
          onClick={() => void handleEndCall()}
          className="inline-flex items-center justify-center gap-1.5 px-4 py-2 rounded-xl text-xs font-semibold bg-red-600 text-white hover:bg-red-500 transition-colors shrink-0"
        >
          <PhoneOff className="w-3.5 h-3.5" />
          <span>End Call</span>
        </button>
      </div>
    </div>
  );
};
