import React, { useEffect, useRef, useState, useCallback } from 'react';
import { AnimatePresence, motion } from 'motion/react';
import {
  Mic,
  MicOff,
  PhoneOff,
  Camera,
  RotateCcw,
  Subtitles,
  Zap,
  ExternalLink,
  Settings,
  Users,
  Monitor,
  MonitorOff,
  ChevronDown,
} from 'lucide-react';
import type {
  AutomationLaunchAction,
  ChatContentPart,
  ChatContentTurn,
  ToolCallItem,
  VoiceEngineType,
} from '../types';
import { LiveAudioEngine } from '../lib/liveAudioEngine';
import { buildRichLocalTimeContext } from '../lib/reminderStore';
import { haptics } from '../lib/haptics';
import { getCustomApiKey, isNativeApp, resolveWsUrl } from '../lib/apiConfig';
import { connectDirectLiveSession, type DirectLiveController } from '../lib/directGemini';
import {
  checkNativeAccessibilityEnabled,
  executeAutomationAction,
  formatActionDisplayLabel,
  getAutoScreenVisionEnabled,
  getNativeScreenShareStatus,
  isSafeNativeLaunchUri,
  isSafeWebLaunchUrl,
  setNativeAudioFocusAndCommMode,
  setNativeHandsFreeBackgroundService,
  setNativeReplyAudioDucking,
  startNativeScreenShare,
  stopNativeScreenShare,
  subscribeNativeAudioStream,
  subscribeNativeBackgroundCommands,
  subscribeNativeScreenFrames,
  subscribeNativeScreenShareState,
} from '../lib/automationBridge';
import { playWakeAcknowledgementTone } from '../lib/soundEffects';
import { EASE_OUT_EXPO, SPRING_SNAPPY } from '../lib/motion';
import {
  createStreamingSpeechSession,
  speakReply,
  stopSpokenReply,
  streamChat,
} from '../services/jarvisApi';
import { JarvisMark } from './JarvisMark';
import {
  detectLanguageSwitchCommand,
  getLockedAssistantLanguage,
  setLockedAssistantLanguage,
  subscribeAssistantLanguage,
} from '../lib/assistantPersonality';
import {
  formatAcousticVerifyTag,
  getSpeechRecognitionLocale,
  isAffirmativeConfirmationUtterance,
  isCoherentVoiceCommand,
  isLikelyBackgroundMusicHallucination,
  isMandatoryAppCloseToolCall,
  isNegativeCancelUtterance,
  isSensitiveVoiceToolCall,
  selectBestSpeechTranscript,
  shouldAcceptBackgroundUtterance,
} from '../lib/speechConfidence';
import { transliterateIndicTranscriptToRoman } from '../lib/indicToRomanScript';
import type { SpeechDictationMeta } from '../hooks/useSpeechDictation';
import { recordDiagnosticEvent } from '../lib/diagnosticCollector';
import {
  formatVerifiedDiagnosticReportMarkdown,
  type LiveDiagnosticToolArtifact,
} from '../lib/selfInspector';

type LiveSpokenMeta = SpeechDictationMeta & {
  mediaActive?: boolean;
  rawTranscript?: string;
};

export interface LiveVoiceBackgroundSnapshot {
  status: 'connecting' | 'connected' | 'reconnecting' | 'paused' | 'error' | 'closed';
  transportMode: 'live_api' | 'speech_loop';
  isMuted: boolean;
  isListening: boolean;
  isSpeaking: boolean;
  userCaption: string;
  aiCaption: string;
  toolStatusBanner: string | null;
  needsAudioUnlock: boolean;
  errorMsg: string | null;
}

interface LiveVoiceModeProps {
  memoryContext?: string;
  webSearchEnabled?: boolean;
  voiceEngine?: VoiceEngineType;
  autoStartedFromUrl?: boolean;
  presentationMode?: 'fullscreen' | 'inline' | 'background';
  paused?: boolean;
  backgroundKeepAlive?: boolean;
  muteToggleSignal?: number;
  interruptSignal?: number;
  unlockAudioSignal?: number;
  onStatusSnapshot?: (snapshot: LiveVoiceBackgroundSnapshot) => void;
  onRecordLiveTurn?: (turn: {
    mode: 'live_voice' | 'background_voice';
    userText: string;
    aiText: string;
    timestamp: number;
  }) => void;
  onScheduleTimer?: (durationSeconds: number, label: string) => void;
  onOpenSettings?: () => void;
  onOpenContacts?: (query?: string) => void;
  onPostDiagnosticToChat?: (reportMarkdown: string, userQuery?: string) => void;
  onClose: () => void;
  onEndCall?: () => void;
  onSwitchToCamera?: () => void;
}

type ConnectionState = 'connecting' | 'connected' | 'reconnecting' | 'paused' | 'error' | 'closed';
type CallTransportMode = 'live_api' | 'speech_loop';

function getSpeechRecognitionCtor(): (new () => any) | null {
  if (typeof window === 'undefined') return null;
  const w = window as unknown as {
    SpeechRecognition?: new () => any;
    webkitSpeechRecognition?: new () => any;
  };
  return w.SpeechRecognition || w.webkitSpeechRecognition || null;
}

export const LiveVoiceMode: React.FC<LiveVoiceModeProps> = ({
  memoryContext,
  webSearchEnabled = false,
  voiceEngine = 'gemini',
  autoStartedFromUrl = false,
  presentationMode = 'fullscreen',
  paused = false,
  backgroundKeepAlive = false,
  muteToggleSignal = 0,
  interruptSignal = 0,
  unlockAudioSignal = 0,
  onStatusSnapshot,
  onRecordLiveTurn,
  onScheduleTimer,
  onOpenSettings,
  onOpenContacts,
  onPostDiagnosticToChat,
  onClose,
  onEndCall,
  onSwitchToCamera,
}) => {
  const [status, setStatus] = useState<ConnectionState>(paused ? 'paused' : 'connecting');
  const [transportMode, setTransportMode] = useState<CallTransportMode>('live_api');
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [isMuted, setIsMuted] = useState(false);
  const [showCaptions, setShowCaptions] = useState(true);
  const [elapsedSeconds, setElapsedSeconds] = useState(0);
  const [inputLevel, setInputLevel] = useState(0);
  const [outputLevel, setOutputLevel] = useState(0);
  const [userCaption, setUserCaption] = useState('');
  const [aiCaption, setAiCaption] = useState('');
  const [needsGestureOverlay, setNeedsGestureOverlay] = useState(false);
  const [toolStatusBanner, setToolStatusBanner] = useState<string | null>(null);
  const [pendingLaunchAction, setPendingLaunchAction] = useState<AutomationLaunchAction | null>(
    null
  );
  const [isScreenSharing, setIsScreenSharing] = useState(false);
  const [screenShareMode, setScreenShareMode] = useState<'none' | 'accessibility' | 'media_projection' | 'web'>('none');

  const wsRef = useRef<WebSocket | null>(null);
  const directSessionRef = useRef<DirectLiveController | null>(null);
  const audioEngineRef = useRef<LiveAudioEngine | null>(null);
  const webScreenStreamRef = useRef<MediaStream | null>(null);
  const webScreenVideoRef = useRef<HTMLVideoElement | null>(null);
  const webScreenTimerRef = useRef<number | null>(null);
  const nativeScreenStartedByCallRef = useRef(false);
  const mountedRef = useRef(true);
  const intentionalCloseRef = useRef(false);
  const sessionReadyRef = useRef(false);
  const isMutedRef = useRef(false);
  const connectTimeoutRef = useRef<number | null>(null);
  const toolBannerTimerRef = useRef<number | null>(null);
  const launchActionTimerRef = useRef<number | null>(null);
  const lastMeterUpdateRef = useRef(0);
  const lastInputMeterUpdateRef = useRef(0);
  const memoryContextRef = useRef(memoryContext);
  const webSearchEnabledRef = useRef(webSearchEnabled);
  const voiceEngineRef = useRef<VoiceEngineType>(voiceEngine);
  const onScheduleTimerRef = useRef(onScheduleTimer);
  const onOpenSettingsRef = useRef(onOpenSettings);
  const onOpenContactsRef = useRef(onOpenContacts);
  const onPostDiagnosticToChatRef = useRef(onPostDiagnosticToChat);
  const onStatusSnapshotRef = useRef(onStatusSnapshot);
  const onRecordLiveTurnRef = useRef(onRecordLiveTurn);
  const latestUserUtteranceRef = useRef('');
  const latestUserUtteranceAtRef = useRef(0);
  const fullTurnUserTranscriptRef = useRef('');
  const fullTurnAiTranscriptRef = useRef('');
  const webSearchWatchdogTimerRef = useRef<number | null>(null);
  const pendingWebSearchNoticeRef = useRef<{
    query: string;
    ok: boolean;
    status: string;
    error?: string;
    answer?: string;
  } | null>(null);
  const pausedRef = useRef(paused);
  const presentationModeRef = useRef(presentationMode);
  const resumeTimerRef = useRef<number | null>(null);
  const hasEverStartedRef = useRef(false);
  const prevMuteSignalRef = useRef(muteToggleSignal);
  const prevInterruptSignalRef = useRef(interruptSignal);
  const prevUnlockSignalRef = useRef(unlockAudioSignal);

  // Automatic Speech-Loop Fallback refs
  const speechLoopActiveRef = useRef(false);
  const loopRecRef = useRef<any>(null);
  const loopRecRunningRef = useRef(false);
  const loopTurnInProgressRef = useRef(false);
  const loopHistoryRef = useRef<ChatContentTurn[]>([]);
  const loopChatAbortRef = useRef<AbortController | null>(null);
  const loopSilenceTimerRef = useRef<number | null>(null);
  const loopRestartTimerRef = useRef<number | null>(null);
  const loopOutputMeterIntervalRef = useRef<number | null>(null);
  const loopInterimTextRef = useRef('');
  const loopInterimMetaRef = useRef<SpeechDictationMeta | undefined>(undefined);
  const activeTurnLowConfidenceRef = useRef(false);
  const pendingHighNoiseToolRef = useRef<{ tool: string; at: number; utterance: string } | null>(null);
  const liveTurnSeqRef = useRef(0);
  const activeAiOutputTextRef = useRef('');
  const prevTurnAiAskedCloseConfirmAtRef = useRef(0);
  const pendingAppCloseConfirmRef = useRef<{
    actionKey: string;
    displayTarget: string;
    requestedAt: number;
    turnSeq: number;
  } | null>(null);
  const lastInteractionAtRef = useRef(0);
  const liveReplyDuckActiveRef = useRef(false);
  const liveReplyDuckWatchdogRef = useRef<number | null>(null);
  const liveServerTurnDoneRef = useRef(true);
  const latestScreenFrameRef = useRef<string | null>(null);
  const isScreenSharingRef = useRef(false);
  const pendingForegroundLiveRestartRef = useRef(false);
  const liveHadConnectedRef = useRef(false);
  const liveReconnectCountRef = useRef(0);
  const liveReconnectTimerRef = useRef<number | null>(null);
  const pendingLiveTextCommandRef = useRef<string | null>(null);
  const startSpeechLoopListeningRef = useRef<(() => void) | null>(null);
  const dispatchSpokenTurnRef = useRef<
    ((spokenText: string, meta?: LiveSpokenMeta, fromNativeBackground?: boolean) => Promise<void>) | null
  >(null);

  useEffect(() => {
    isScreenSharingRef.current = isScreenSharing;
    if (!isScreenSharing) {
      latestScreenFrameRef.current = null;
    }
  }, [isScreenSharing]);

  const pushLiveContextUpdate = useCallback(() => {
    if (!sessionReadyRef.current || speechLoopActiveRef.current) return;
    const payload = {
      memoryContext: memoryContextRef.current || '',
      webSearchEnabled: webSearchEnabledRef.current,
      language: getLockedAssistantLanguage(),
      localTime: buildRichLocalTimeContext(),
    };
    if (directSessionRef.current) {
      directSessionRef.current.updateContext(payload);
      return;
    }
    const ws = wsRef.current;
    if (ws && ws.readyState === WebSocket.OPEN) {
      try {
        ws.send(JSON.stringify({ type: 'context_update', ...payload }));
      } catch {
        // ignore transient send error
      }
    }
  }, []);

  useEffect(() => {
    memoryContextRef.current = memoryContext;
    webSearchEnabledRef.current = webSearchEnabled;
    pushLiveContextUpdate();
  }, [memoryContext, webSearchEnabled, pushLiveContextUpdate]);

  useEffect(() => {
    voiceEngineRef.current = voiceEngine;
  }, [voiceEngine]);

  useEffect(() => {
    onStatusSnapshotRef.current = onStatusSnapshot;
    onRecordLiveTurnRef.current = onRecordLiveTurn;
  }, [onStatusSnapshot, onRecordLiveTurn]);

  useEffect(() => {
    presentationModeRef.current = presentationMode;
  }, [presentationMode]);

  useEffect(() => {
    onScheduleTimerRef.current = onScheduleTimer;
    onOpenSettingsRef.current = onOpenSettings;
    onOpenContactsRef.current = onOpenContacts;
    onPostDiagnosticToChatRef.current = onPostDiagnosticToChat;
  }, [onScheduleTimer, onOpenSettings, onOpenContacts, onPostDiagnosticToChat]);

  const clearWebSearchWatchdog = useCallback(() => {
    if (webSearchWatchdogTimerRef.current !== null) {
      window.clearTimeout(webSearchWatchdogTimerRef.current);
      webSearchWatchdogTimerRef.current = null;
    }
    pendingWebSearchNoticeRef.current = null;
  }, []);

  const flushCompletedLiveTurn = useCallback(() => {
    const userText = fullTurnUserTranscriptRef.current.trim();
    const aiText = fullTurnAiTranscriptRef.current.trim();
    fullTurnUserTranscriptRef.current = '';
    fullTurnAiTranscriptRef.current = '';
    if (!userText && !aiText) return;
    const mode: 'live_voice' | 'background_voice' =
      presentationModeRef.current === 'background' ? 'background_voice' : 'live_voice';
    onRecordLiveTurnRef.current?.({
      mode,
      userText,
      aiText,
      timestamp: Date.now(),
    });
  }, []);

  const armWebSearchDeliveryWatchdog = useCallback(
    (report: { query: string; ok: boolean; status: string; error?: string; answer?: string }) => {
      clearWebSearchWatchdog();
      pendingWebSearchNoticeRef.current = report;
      webSearchWatchdogTimerRef.current = window.setTimeout(() => {
        webSearchWatchdogTimerRef.current = null;
        const pending = pendingWebSearchNoticeRef.current;
        pendingWebSearchNoticeRef.current = null;
        if (!pending || !mountedRef.current || intentionalCloseRef.current || !sessionReadyRef.current) {
          return;
        }
        const noticeText =
          pending.status === 'web_search_disabled'
            ? `[URGENT VOICE NOTICE — SPEAK RIGHT NOW]: Tell the user immediately in 1 short sentence in your ACTIVE LOCKED LANGUAGE that the Web Search toggle is currently OFF, so you could not search for "${pending.query}". Ask them to turn Web Search ON if they want you to search.`
            : !pending.ok
              ? `[URGENT VOICE NOTICE — SPEAK RIGHT NOW EVEN MID-CONVERSATION]: Your web search for "${pending.query}" FAILED (${pending.error || 'search unavailable'}). Politely interject right now in 1 concise sentence in your ACTIVE LOCKED LANGUAGE and tell the user honestly that you could not complete the web search right now.`
              : `[URGENT VOICE NOTICE — DELIVER SEARCH RESULT NOW]: Your web search for "${pending.query}" finished with this verified answer: "${(pending.answer || '').slice(0, 380)}". Briefly share this result aloud right now in your ACTIVE LOCKED LANGUAGE so the user is not left waiting.`;

        if (directSessionRef.current) {
          directSessionRef.current.sendText(noticeText);
        } else if (wsRef.current && wsRef.current.readyState === WebSocket.OPEN) {
          try {
            wsRef.current.send(JSON.stringify({ text: noticeText }));
          } catch {
            // ignore transient send error
          }
        }
      }, 3200);
    },
    [clearWebSearchWatchdog]
  );

  // Keep native background & speech-loop recognition locale synchronized when language changes mid-call
  useEffect(() => {
    return subscribeAssistantLanguage(() => {
      if (!mountedRef.current || intentionalCloseRef.current) return;
      if (isNativeApp()) {
        void setNativeHandsFreeBackgroundService(
          true,
          'Live Voice Call active — continuous listening',
          !isMutedRef.current && !pausedRef.current,
          true,
          getSpeechRecognitionLocale()
        );
      }
      if (speechLoopActiveRef.current && loopRecRunningRef.current && !loopTurnInProgressRef.current) {
        try {
          loopRecRef.current?.stop();
        } catch {
          // ignore
        }
      }
    });
  }, []);

  const releaseLiveReplyDucking = useCallback(() => {
    if (liveReplyDuckWatchdogRef.current !== null) {
      window.clearTimeout(liveReplyDuckWatchdogRef.current);
      liveReplyDuckWatchdogRef.current = null;
    }
    if (!liveReplyDuckActiveRef.current) return;
    liveReplyDuckActiveRef.current = false;
    if (isNativeApp()) {
      void setNativeReplyAudioDucking(false);
    }
  }, []);

  const engageLiveReplyDucking = useCallback(() => {
    if (liveReplyDuckWatchdogRef.current !== null) {
      window.clearTimeout(liveReplyDuckWatchdogRef.current);
    }
    liveReplyDuckWatchdogRef.current = window.setTimeout(() => {
      liveReplyDuckWatchdogRef.current = null;
      releaseLiveReplyDucking();
    }, 45_000);
    if (liveReplyDuckActiveRef.current) return;
    liveReplyDuckActiveRef.current = true;
    if (isNativeApp()) {
      void setNativeReplyAudioDucking(true);
    }
  }, [releaseLiveReplyDucking]);

  const setOutputLevelThrottled = useCallback((lvl: number) => {
    if (lvl === 0 && liveServerTurnDoneRef.current && !audioEngineRef.current?.hasActiveOutput()) {
      releaseLiveReplyDucking();
    }
    const now = performance.now();
    if (lvl === 0 || now - lastMeterUpdateRef.current >= 65) {
      lastMeterUpdateRef.current = now;
      if (mountedRef.current) setOutputLevel(lvl);
    }
  }, [releaseLiveReplyDucking]);

  const setInputLevelThrottled = useCallback((lvl: number) => {
    if (presentationModeRef.current === 'background') return;
    const now = performance.now();
    if (lvl === 0 || now - lastInputMeterUpdateRef.current >= 65) {
      lastInputMeterUpdateRef.current = now;
      if (mountedRef.current) setInputLevel(lvl);
    }
  }, []);

  const showTransientToolBanner = useCallback((text: string) => {
    if (!mountedRef.current) return;
    setToolStatusBanner(text);
    if (toolBannerTimerRef.current !== null) {
      window.clearTimeout(toolBannerTimerRef.current);
    }
    toolBannerTimerRef.current = window.setTimeout(() => {
      toolBannerTimerRef.current = null;
      if (mountedRef.current) {
        setToolStatusBanner(null);
      }
    }, 5200);
  }, []);

  const pushVideoFrameToLiveSession = useCallback((imageBase64: string) => {
    if (!imageBase64 || !sessionReadyRef.current || speechLoopActiveRef.current) return;
    if (directSessionRef.current) {
      directSessionRef.current.sendVideo(imageBase64);
      return;
    }
    const ws = wsRef.current;
    if (ws && ws.readyState === WebSocket.OPEN) {
      try {
        ws.send(JSON.stringify({ video: imageBase64 }));
      } catch {
        // ignore transient send error
      }
    }
  }, []);

  const stopWebScreenShare = useCallback(() => {
    if (webScreenTimerRef.current !== null) {
      window.clearInterval(webScreenTimerRef.current);
      webScreenTimerRef.current = null;
    }
    if (webScreenStreamRef.current) {
      webScreenStreamRef.current.getTracks().forEach((t) => {
        try {
          t.stop();
        } catch {
          // ignore
        }
      });
      webScreenStreamRef.current = null;
    }
    if (webScreenVideoRef.current) {
      try {
        webScreenVideoRef.current.srcObject = null;
      } catch {
        // ignore
      }
      webScreenVideoRef.current = null;
    }
  }, []);

  const stopAnyScreenShare = useCallback(async () => {
    stopWebScreenShare();
    if (isNativeApp()) {
      nativeScreenStartedByCallRef.current = false;
      await stopNativeScreenShare();
    }
    if (mountedRef.current) {
      setIsScreenSharing(false);
      setScreenShareMode('none');
    }
  }, [stopWebScreenShare]);

  const toggleScreenShare = useCallback(async () => {
    haptics.medium();
    if (isScreenSharing) {
      await stopAnyScreenShare();
      showTransientToolBanner('Screen sharing stopped');
      return;
    }

    if (isNativeApp()) {
      const res = await startNativeScreenShare('auto', 1400);
      if (res.success && mountedRef.current) {
        nativeScreenStartedByCallRef.current = true;
        setIsScreenSharing(true);
        setScreenShareMode(
          res.mode === 'media_projection' ? 'media_projection' : 'accessibility'
        );
        showTransientToolBanner('Live Screen Vision active');
        haptics.success();
      } else {
        showTransientToolBanner(res.message || 'Enable Screen Control or allow screen capture');
        haptics.error();
      }
      return;
    }

    // Desktop/Web browser live screen sharing via getDisplayMedia
    if (!navigator.mediaDevices?.getDisplayMedia) {
      showTransientToolBanner('Screen sharing is not supported in this browser');
      haptics.error();
      return;
    }
    try {
      const stream = await navigator.mediaDevices.getDisplayMedia({
        video: { frameRate: { ideal: 2, max: 5 }, width: { ideal: 1280 } },
        audio: false,
      });
      if (!mountedRef.current || intentionalCloseRef.current) {
        stream.getTracks().forEach((t) => t.stop());
        return;
      }
      webScreenStreamRef.current = stream;
      const video = document.createElement('video');
      video.srcObject = stream;
      video.muted = true;
      video.playsInline = true;
      webScreenVideoRef.current = video;
      await video.play();

      const canvas = document.createElement('canvas');
      const ctx = canvas.getContext('2d');

      const captureAndSend = () => {
        if (!ctx || !video.videoWidth || !video.videoHeight) return;
        const maxW = 960;
        const scale = Math.min(1, maxW / video.videoWidth);
        canvas.width = Math.max(1, Math.round(video.videoWidth * scale));
        canvas.height = Math.max(1, Math.round(video.videoHeight * scale));
        ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
        const dataUrl = canvas.toDataURL('image/jpeg', 0.72);
        const comma = dataUrl.indexOf(',');
        if (comma > 0) {
          pushVideoFrameToLiveSession(dataUrl.slice(comma + 1));
        }
      };

      const track = stream.getVideoTracks()[0];
      if (track) {
        track.onended = () => {
          stopWebScreenShare();
          if (mountedRef.current) {
            setIsScreenSharing(false);
            setScreenShareMode('none');
          }
        };
      }

      setIsScreenSharing(true);
      setScreenShareMode('web');
      showTransientToolBanner('Live PC Screen sharing active');
      haptics.success();
      captureAndSend();
      webScreenTimerRef.current = window.setInterval(captureAndSend, 1500);
    } catch {
      stopWebScreenShare();
      showTransientToolBanner('Screen sharing cancelled');
    }
  }, [isScreenSharing, stopAnyScreenShare, showTransientToolBanner, pushVideoFrameToLiveSession, stopWebScreenShare]);

  const executeLiveToolCalls = useCallback(
    async (
      calls: ToolCallItem[]
    ): Promise<
      Array<{
        id?: string;
        name: string;
        response: Record<string, unknown>;
        inlineImageBase64?: string;
      }>
    > => {
      const responses: Array<{
        id?: string;
        name: string;
        response: Record<string, unknown>;
        inlineImageBase64?: string;
      }> = [];
      const diagnosticArtifacts: LiveDiagnosticToolArtifact[] = [];

      const acousticTelemetry = audioEngineRef.current?.getAcousticTelemetry();
      const uncertainAudio = Boolean(
        acousticTelemetry?.isHighNoise || activeTurnLowConfidenceRef.current
      );
      const nowMs = Date.now();
      const utteranceText = latestUserUtteranceRef.current.trim();
      const lastUtteranceAt = latestUserUtteranceAtRef.current;
      const userConfirmedNow = isAffirmativeConfirmationUtterance(utteranceText);

      for (const call of calls) {
        const callName = call.name || 'unknown_tool';
        const callArgs = (call.args as Record<string, unknown>) || {};
        const label = formatActionDisplayLabel(callName);

        // MANDATORY PURE VOICE-ONLY CONFIRMATION GATE (Live Voice & Background Live Voice):
        // Never renders any on-screen confirmation button; strictly requires fresh spoken confirmation every time.
        const closeGate = isMandatoryAppCloseToolCall(callName, callArgs);
        if (closeGate.required) {
          const pending = pendingAppCloseConfirmRef.current;
          const isMatchingPending =
            Boolean(pending) &&
            pending!.actionKey === closeGate.actionKey &&
            nowMs - pending!.requestedAt <= 30000;
          const isSubsequentTurn =
            isMatchingPending &&
            (liveTurnSeqRef.current > pending!.turnSeq || lastUtteranceAt > pending!.requestedAt);

          if (isMatchingPending && isSubsequentTurn && isNegativeCancelUtterance(utteranceText)) {
            pendingAppCloseConfirmRef.current = null;
            responses.push({
              id: call.id,
              name: callName,
              response: {
                status: 'cancelled_by_user',
                result:
                  'The user declined/cancelled closing or clearing apps. Confirm briefly by voice in your ACTIVE LOCKED LANGUAGE that nothing was closed.',
              },
            });
            continue;
          }

          const priorAiAskedCloseConfirm =
            prevTurnAiAskedCloseConfirmAtRef.current > 0 &&
            nowMs - prevTurnAiAskedCloseConfirmAtRef.current <= 30000;

          const confirmedByVoice =
            !isNegativeCancelUtterance(utteranceText) &&
            ((isSubsequentTurn &&
              (userConfirmedNow ||
                (Boolean(callArgs.user_confirmed) &&
                  liveTurnSeqRef.current > pending!.turnSeq &&
                  utteranceText.length === 0))) ||
              (priorAiAskedCloseConfirm &&
                (userConfirmedNow || (Boolean(callArgs.user_confirmed) && utteranceText.length === 0))));

          if (!confirmedByVoice) {
            pendingAppCloseConfirmRef.current = {
              actionKey: closeGate.actionKey,
              displayTarget: closeGate.displayTarget,
              requestedAt: nowMs,
              turnSeq: liveTurnSeqRef.current,
            };
            prevTurnAiAskedCloseConfirmAtRef.current = 0;
            // Pure voice-only confirmation: explicitly avoid showing any on-screen confirmation button
            setPendingLaunchAction(null);
            responses.push({
              id: call.id,
              name: callName,
              response: {
                status: 'voice_confirmation_required',
                target: closeGate.displayTarget,
                result: closeGate.isClearAll
                  ? 'MANDATORY VOICE-ONLY CONFIRMATION REQUIRED: Do NOT clear recent apps yet and do NOT show or mention any on-screen button. Ask the user ONE brief spoken confirmation question in your ACTIVE LOCKED LANGUAGE (e.g., whether to close all other recent apps while keeping JARVIS running) and wait for their spoken Yes/Haan.'
                  : `MANDATORY VOICE-ONLY CONFIRMATION REQUIRED: Do NOT close ${closeGate.displayTarget} yet and do NOT show or mention any on-screen button. Ask the user ONE brief spoken confirmation question in your ACTIVE LOCKED LANGUAGE (e.g., whether to close ${closeGate.displayTarget}) and wait for their spoken Yes/Haan.`,
              },
            });
            continue;
          }

          // Consume single-use confirmation token immediately so the next request ALWAYS confirms again
          pendingAppCloseConfirmRef.current = null;
          prevTurnAiAskedCloseConfirmAtRef.current = 0;
        }

        if (uncertainAudio && isSensitiveVoiceToolCall(callName, callArgs)) {
          const pendingAsk = pendingHighNoiseToolRef.current;
          const hasFreshUtterance =
            Boolean(pendingAsk) &&
            pendingAsk!.tool === callName &&
            nowMs - pendingAsk!.at <= 25000 &&
            lastUtteranceAt > pendingAsk!.at;
          const freshExplicitRepeat =
            hasFreshUtterance &&
            !activeTurnLowConfidenceRef.current &&
            !isLikelyBackgroundMusicHallucination(utteranceText) &&
            isCoherentVoiceCommand(utteranceText) &&
            utteranceText.toLowerCase() !== pendingAsk!.utterance.toLowerCase();
          const confirmedAfterAsk =
            hasFreshUtterance && (userConfirmedNow || freshExplicitRepeat);

          if (!confirmedAfterAsk) {
            pendingHighNoiseToolRef.current = {
              tool: callName,
              at: nowMs,
              utterance: utteranceText,
            };
            showTransientToolBanner('Verifying noisy voice command...');
            responses.push({
              id: call.id,
              name: callName,
              response: {
                status: 'high_noise_confirmation_required',
                snr_db: acousticTelemetry?.snrDb ?? null,
                result:
                  'Background noise/music is high or speech clarity is low. Do NOT execute this action yet. Ask the user 1 crisp confirmation sentence in your ACTIVE LOCKED LANGUAGE before proceeding.',
              },
            });
            continue;
          }
          pendingHighNoiseToolRef.current = null;
        }

        showTransientToolBanner(`Executing ${label}...`);
        haptics.medium();

        const execResult = await executeAutomationAction(callName, callArgs, {
          onScheduleTimer: (durationSeconds, labelText) => {
            onScheduleTimerRef.current?.(durationSeconds, labelText);
          },
          onOpenContacts: (query) => {
            onOpenContactsRef.current?.(query);
          },
          webSearchEnabled: webSearchEnabledRef.current,
          userUtterance: latestUserUtteranceRef.current,
        });

        if (callName === 'web_search' && !speechLoopActiveRef.current) {
          armWebSearchDeliveryWatchdog({
            query: String(callArgs.query || callArgs.q || '').trim() || 'your query',
            ok: execResult.ok,
            status: String(execResult.response.status || (execResult.ok ? 'success' : 'web_search_failed')),
            error:
              typeof execResult.response.error === 'string' ? execResult.response.error : undefined,
            answer:
              typeof execResult.response.answer === 'string' ? execResult.response.answer : undefined,
          });
        }

        // Push fresh screen/camera snapshot straight into Gemini Live visual context
        if (execResult.inlineImageBase64) {
          pushVideoFrameToLiveSession(execResult.inlineImageBase64);
        }

        showTransientToolBanner(`${label}: ${execResult.summary}`);
        const launchAct = execResult.launchAction;
        const isInAppLaunch =
          launchAct?.actionType === 'open_settings' ||
          launchAct?.actionType === 'open_contacts';
        const shouldShowLaunchButton =
          !closeGate.required &&
          Boolean(launchAct) &&
          (isInAppLaunch ||
            (launchAct?.requiresTap !== false &&
              (isSafeNativeLaunchUri(launchAct?.uri) ||
                (launchAct?.actionType === 'web_url' && isSafeWebLaunchUrl(launchAct?.uri)))));
        if (launchAct && shouldShowLaunchButton) {
          setPendingLaunchAction(launchAct);
          if (launchActionTimerRef.current !== null) {
            window.clearTimeout(launchActionTimerRef.current);
          }
          launchActionTimerRef.current = window.setTimeout(() => {
            launchActionTimerRef.current = null;
            if (mountedRef.current) {
              setPendingLaunchAction(null);
            }
          }, 15000);
        }
        if (execResult.ok) {
          haptics.success();
        } else {
          haptics.error();
        }

        if (callName === 'get_self_diagnostics' || callName === 'inspect_own_codebase') {
          diagnosticArtifacts.push({
            toolName: callName,
            args: callArgs,
            response: execResult.response,
          });
        }

        responses.push({
          id: call.id,
          name: callName,
          response: {
            ...execResult.response,
            status: execResult.ok
              ? execResult.response.status || 'executed'
              : execResult.response.status || 'failed',
            result: execResult.summary,
          },
          ...(execResult.inlineImageBase64 ? { inlineImageBase64: execResult.inlineImageBase64 } : {}),
        });
      }

      if (diagnosticArtifacts.length > 0 && onPostDiagnosticToChatRef.current) {
        try {
          const fullReport = formatVerifiedDiagnosticReportMarkdown(
            diagnosticArtifacts,
            utteranceText
          );
          onPostDiagnosticToChatRef.current(fullReport, utteranceText || undefined);
        } catch {
          // Never interrupt the active voice call if report formatting fails
        }
      }

      return responses;
    },
    [showTransientToolBanner, pushVideoFrameToLiveSession, armWebSearchDeliveryWatchdog]
  );

  const clearConnectTimeout = useCallback(() => {
    if (connectTimeoutRef.current !== null) {
      window.clearTimeout(connectTimeoutRef.current);
      connectTimeoutRef.current = null;
    }
  }, []);

  const clearLoopTimers = useCallback(() => {
    if (loopSilenceTimerRef.current !== null) {
      window.clearTimeout(loopSilenceTimerRef.current);
      loopSilenceTimerRef.current = null;
    }
    if (loopRestartTimerRef.current !== null) {
      window.clearTimeout(loopRestartTimerRef.current);
      loopRestartTimerRef.current = null;
    }
    if (loopOutputMeterIntervalRef.current !== null) {
      window.clearInterval(loopOutputMeterIntervalRef.current);
      loopOutputMeterIntervalRef.current = null;
    }
    if (toolBannerTimerRef.current !== null) {
      window.clearTimeout(toolBannerTimerRef.current);
      toolBannerTimerRef.current = null;
    }
    if (launchActionTimerRef.current !== null) {
      window.clearTimeout(launchActionTimerRef.current);
      launchActionTimerRef.current = null;
    }
  }, []);

  const stopLoopRecognition = useCallback(() => {
    if (loopSilenceTimerRef.current !== null) {
      window.clearTimeout(loopSilenceTimerRef.current);
      loopSilenceTimerRef.current = null;
    }
    if (loopRestartTimerRef.current !== null) {
      window.clearTimeout(loopRestartTimerRef.current);
      loopRestartTimerRef.current = null;
    }
    const rec = loopRecRef.current;
    if (rec) {
      try {
        rec.onstart = null;
        rec.onresult = null;
        rec.onerror = null;
        rec.onend = null;
        rec.abort?.();
      } catch {
        // ignore
      }
      loopRecRef.current = null;
    }
    loopRecRunningRef.current = false;
  }, []);

  const closeTransportOnly = useCallback(() => {
    clearConnectTimeout();
    clearWebSearchWatchdog();
    sessionReadyRef.current = false;
    if (directSessionRef.current) {
      try {
        directSessionRef.current.close();
      } catch {
        // ignore
      }
      directSessionRef.current = null;
    }
    if (wsRef.current) {
      try {
        wsRef.current.onopen = null;
        wsRef.current.onmessage = null;
        wsRef.current.onerror = null;
        wsRef.current.onclose = null;
        wsRef.current.close();
      } catch {
        // ignore
      }
      wsRef.current = null;
    }
  }, [clearConnectTimeout, clearWebSearchWatchdog]);

  const suspendForPause = useCallback(() => {
    if (resumeTimerRef.current !== null) {
      window.clearTimeout(resumeTimerRef.current);
      resumeTimerRef.current = null;
    }
    const wasSpeakingInLoop = speechLoopActiveRef.current && loopTurnInProgressRef.current;
    intentionalCloseRef.current = true;
    speechLoopActiveRef.current = false;
    loopTurnInProgressRef.current = false;
    clearLoopTimers();
    stopLoopRecognition();
    loopChatAbortRef.current?.abort();
    loopChatAbortRef.current = null;
    if (wasSpeakingInLoop) {
      stopSpokenReply();
    }
    closeTransportOnly();
    activeTurnLowConfidenceRef.current = false;
    pendingHighNoiseToolRef.current = null;
    liveServerTurnDoneRef.current = true;
    releaseLiveReplyDucking();
    if (audioEngineRef.current) {
      audioEngineRef.current.dispose();
      audioEngineRef.current = null;
    }
    if (isNativeApp()) {
      void setNativeAudioFocusAndCommMode({ active: false });
      // Release foreground microphone lock cleanly while paused (auto-preserves FGS only if Screen Vision needs it)
      void setNativeHandsFreeBackgroundService(false);
    }
    if (mountedRef.current) {
      setInputLevel(0);
      setOutputLevel(0);
      setStatus('paused');
    }
  }, [clearLoopTimers, stopLoopRecognition, closeTransportOnly, releaseLiveReplyDucking]);

  const cleanupAll = useCallback(() => {
    flushCompletedLiveTurn();
    if (resumeTimerRef.current !== null) {
      window.clearTimeout(resumeTimerRef.current);
      resumeTimerRef.current = null;
    }
    if (liveReconnectTimerRef.current !== null) {
      window.clearTimeout(liveReconnectTimerRef.current);
      liveReconnectTimerRef.current = null;
    }
    const wasSpeakingInLoop = loopTurnInProgressRef.current;
    intentionalCloseRef.current = true;
    speechLoopActiveRef.current = false;
    loopTurnInProgressRef.current = false;
    activeTurnLowConfidenceRef.current = false;
    pendingHighNoiseToolRef.current = null;
    liveServerTurnDoneRef.current = true;
    releaseLiveReplyDucking();
    clearLoopTimers();
    stopLoopRecognition();
    stopWebScreenShare();
    if (isNativeApp()) {
      void setNativeAudioFocusAndCommMode({ active: false });
      if (nativeScreenStartedByCallRef.current) {
        nativeScreenStartedByCallRef.current = false;
        void stopNativeScreenShare();
      }
    }
    loopChatAbortRef.current?.abort();
    loopChatAbortRef.current = null;
    if (wasSpeakingInLoop) {
      stopSpokenReply();
    }
    closeTransportOnly();
    if (audioEngineRef.current) {
      audioEngineRef.current.dispose();
      audioEngineRef.current = null;
    }
  }, [
    flushCompletedLiveTurn,
    clearLoopTimers,
    stopLoopRecognition,
    stopWebScreenShare,
    closeTransportOnly,
    releaseLiveReplyDucking,
  ]);

  // Unified Speech / Native Background Turn Executor
  const runSpokenCommandTurn = useCallback(
    async (
      spokenText: string,
      speechMeta?: LiveSpokenMeta,
      fromNativeBackground = false
    ) => {
      const cleaned = spokenText.trim();
      if (
        !cleaned ||
        !mountedRef.current ||
        intentionalCloseRef.current ||
        loopTurnInProgressRef.current
      ) {
        return;
      }
      if (!fromNativeBackground && !speechLoopActiveRef.current) {
        return;
      }
      const withinRecentInteraction = Date.now() - lastInteractionAtRef.current <= 20000;
      const acousticTelemetry = audioEngineRef.current?.getAcousticTelemetry();
      if (
        !shouldAcceptBackgroundUtterance(cleaned, {
          mediaActive: speechMeta?.mediaActive,
          isHighNoise: acousticTelemetry?.isHighNoise,
          confidence: speechMeta?.confidence,
          hasExplicitConfidence: speechMeta?.hasExplicitConfidence,
          isLowConfidence: speechMeta?.isLowConfidence,
          withinRecentInteraction,
          rawTranscript: speechMeta?.rawTranscript,
        })
      ) {
        return;
      }

      lastInteractionAtRef.current = Date.now();
      liveTurnSeqRef.current += 1;
      loopInterimTextRef.current = '';
      loopInterimMetaRef.current = undefined;
      activeTurnLowConfidenceRef.current = Boolean(speechMeta?.isLowConfidence);
      latestUserUtteranceRef.current = cleaned;
      latestUserUtteranceAtRef.current = Date.now();
      if (isNegativeCancelUtterance(cleaned)) {
        pendingAppCloseConfirmRef.current = null;
      }
      setUserCaption(cleaned);
      setAiCaption('');

      // Instant one-time language switch lock before dispatching the spoken turn
      const langCmd = detectLanguageSwitchCommand(cleaned);
      if (langCmd?.kind === 'switch') {
        setLockedAssistantLanguage(langCmd.language);
      }

      const shouldTagLowConfidence =
        Boolean(speechMeta?.isLowConfidence) && !isAffirmativeConfirmationUtterance(cleaned);
      const modelTurnText = shouldTagLowConfidence
        ? formatAcousticVerifyTag(cleaned, speechMeta)
        : cleaned;

      // PRIMARY PATH: Dispatch background command directly into the active Gemini Live session
      // (`gemini-3.8-live`) so all background conversation and automations run in true Live Voice mode
      // with the original Gemini Live Puck voice instead of falling back to the Chat API!
      if (!speechLoopActiveRef.current && sessionReadyRef.current) {
        const directSession = directSessionRef.current;
        const liveWs = wsRef.current;
        const hasOpenLiveSession =
          Boolean(directSession) || Boolean(liveWs && liveWs.readyState === WebSocket.OPEN);

        if (hasOpenLiveSession) {
          audioEngineRef.current?.ensureOutputContext();
          if (audioEngineRef.current?.isAudioSuspended()) {
            void audioEngineRef.current.unlockAudio().catch(() => {});
          }
          if (isScreenSharingRef.current && latestScreenFrameRef.current) {
            pushVideoFrameToLiveSession(latestScreenFrameRef.current);
          }
          if (directSession) {
            directSession.sendText(modelTurnText);
          } else if (liveWs && liveWs.readyState === WebSocket.OPEN) {
            liveWs.send(JSON.stringify({ text: modelTurnText }));
          }
          return;
        }
      }

      // If a native background command arrives while the Gemini Live session is connecting or had
      // closed during a long background idle, queue it for the Live session and reconnect Live
      // immediately so it never falls back to the Chat version!
      if (fromNativeBackground) {
        pendingLiveTextCommandRef.current = modelTurnText;
        if (!audioEngineRef.current) {
          const engine = new LiveAudioEngine();
          engine.ensureOutputContext();
          audioEngineRef.current = engine;
        } else {
          audioEngineRef.current.ensureOutputContext();
          if (audioEngineRef.current.isAudioSuspended()) {
            void audioEngineRef.current.unlockAudio().catch(() => {});
          }
        }
        speechLoopActiveRef.current = false;
        liveReconnectCountRef.current = 0;
        const hasPendingConnect =
          connectTimeoutRef.current !== null ||
          Boolean(wsRef.current && wsRef.current.readyState === WebSocket.CONNECTING);
        if (!hasPendingConnect) {
          openLiveConnection();
        }
        return;
      }

      loopTurnInProgressRef.current = true;
      stopLoopRecognition();
      if (isNativeApp() && document.visibilityState === 'hidden') {
        void setNativeHandsFreeBackgroundService(
          true,
          'JARVIS speaking...',
          false,
          true,
          getSpeechRecognitionLocale()
        );
      }
      setInputLevel(0);

      const controller = new AbortController();
      loopChatAbortRef.current = controller;

      const userParts: ChatContentPart[] = [{ text: modelTurnText }];
      if (isScreenSharingRef.current && latestScreenFrameRef.current) {
        userParts.push({
          inlineData: {
            mimeType: 'image/jpeg',
            data: latestScreenFrameRef.current,
          },
        });
      }

      const userTurn: ChatContentTurn = {
        role: 'user',
        parts: userParts,
      };
      const turnsForCall = [...loopHistoryRef.current.slice(-6), userTurn];
      let replyText = '';
      let detectedToolCalls: ToolCallItem[] = [];
      let capturedModelContent: ChatContentTurn | null = null;

      const startMeter = () => {
        if (loopOutputMeterIntervalRef.current !== null) return;
        loopOutputMeterIntervalRef.current = window.setInterval(() => {
          if (mountedRef.current) {
            setOutputLevel(0.28 + Math.random() * 0.42);
          }
        }, 110);
      };

      const stopMeter = () => {
        if (loopOutputMeterIntervalRef.current !== null) {
          window.clearInterval(loopOutputMeterIntervalRef.current);
          loopOutputMeterIntervalRef.current = null;
        }
        if (mountedRef.current) {
          setOutputLevel(0);
        }
      };

      const streamingSpeech = createStreamingSpeechSession(voiceEngineRef.current, {
        onStartSpeaking: startMeter,
        onStopSpeaking: stopMeter,
        onError: (msg) => showTransientToolBanner(msg),
      });

      const runStreamWithSingleRetry = async (
        contentsToSend: ChatContentTurn[],
        handlers: {
          onDelta: (chunk: string) => void;
          onToolCall?: (calls: ToolCallItem[], modelContent: ChatContentTurn | null) => void;
        },
        canRetry: () => boolean
      ) => {
        for (let attempt = 0; attempt < 2; attempt += 1) {
          try {
            await streamChat({
              contents: contentsToSend,
              enableSearch: webSearchEnabledRef.current,
              enableHardwareTools: true,
              memoryContext: memoryContextRef.current,
              language: getLockedAssistantLanguage(),
              signal: controller.signal,
              onDelta: handlers.onDelta,
              onToolCall: handlers.onToolCall,
            });
            return;
          } catch (err) {
            if (
              attempt === 0 &&
              !controller.signal.aborted &&
              !intentionalCloseRef.current &&
              mountedRef.current &&
              canRetry()
            ) {
              await new Promise<void>((resolve) => {
                const timer = window.setTimeout(resolve, 450);
                controller.signal.addEventListener(
                  'abort',
                  () => {
                    window.clearTimeout(timer);
                    resolve();
                  },
                  { once: true }
                );
              });
              if (!controller.signal.aborted && !intentionalCloseRef.current && mountedRef.current) {
                continue;
              }
            }
            throw err;
          }
        }
      };

      try {
        await runStreamWithSingleRetry(
          turnsForCall,
          {
            onDelta: (chunk) => {
              if (!mountedRef.current || intentionalCloseRef.current) return;
              replyText += chunk;
              setAiCaption(replyText.slice(-260));
              streamingSpeech.pushStreamingText(replyText);
            },
            onToolCall: (calls, modelContent) => {
              detectedToolCalls = [...detectedToolCalls, ...calls];
              if (modelContent) {
                capturedModelContent = modelContent;
              }
            },
          },
          () => replyText.trim().length === 0 && detectedToolCalls.length === 0
        );

        if (!mountedRef.current || intentionalCloseRef.current || controller.signal.aborted) {
          streamingSpeech.cancel();
          return;
        }

        if (detectedToolCalls.length > 0) {
          const functionResponses = await executeLiveToolCalls(detectedToolCalls);
          const modelCallParts: ChatContentPart[] = [];
          if (replyText.trim()) {
            modelCallParts.push({ text: replyText.trim() });
          }
          for (const call of detectedToolCalls) {
            modelCallParts.push({
              functionCall: {
                id: call.id,
                name: call.name,
                args: (call.args as Record<string, unknown>) || {},
              },
            });
          }
          const assistantTurnForFollowUp: ChatContentTurn = capturedModelContent || {
            role: 'model',
            parts: modelCallParts,
          };

          const functionResponseParts: ChatContentPart[] = [];
          for (const fr of functionResponses) {
            functionResponseParts.push({
              functionResponse: {
                id: fr.id,
                name: fr.name,
                response: fr.response,
              },
            });
            if (fr.inlineImageBase64) {
              functionResponseParts.push({
                inlineData: {
                  mimeType: 'image/jpeg',
                  data: fr.inlineImageBase64,
                },
              });
            }
          }

          const followUpContents: ChatContentTurn[] = [
            ...turnsForCall,
            assistantTurnForFollowUp,
            { role: 'user', parts: functionResponseParts },
          ];

          const replyLenBeforeFollowUp = replyText.length;
          let needsFollowUpSpacer = replyText.trim().length > 0 && !/\s$/.test(replyText);
          await runStreamWithSingleRetry(
            followUpContents,
            {
              onDelta: (chunk) => {
                if (!mountedRef.current || intentionalCloseRef.current) return;
                if (needsFollowUpSpacer && chunk && !/^\s/.test(chunk)) {
                  replyText += ' ';
                }
                needsFollowUpSpacer = false;
                replyText += chunk;
                setAiCaption(replyText.slice(-260));
                streamingSpeech.pushStreamingText(replyText);
              },
            },
            () => replyText.length === replyLenBeforeFollowUp
          );

          if (!replyText.trim() && functionResponses.length > 0) {
            replyText = `Done sir, ${String(functionResponses[0].response.result || 'action completed')}.`;
            setAiCaption(replyText);
            streamingSpeech.pushStreamingText(replyText);
          }
        }

        if (replyText.trim()) {
          loopHistoryRef.current = [
            ...turnsForCall,
            { role: 'model', parts: [{ text: replyText.trim() }] },
          ];
          onRecordLiveTurnRef.current?.({
            mode: presentationModeRef.current === 'background' ? 'background_voice' : 'live_voice',
            userText: spokenText.trim(),
            aiText: replyText.trim(),
            timestamp: Date.now(),
          });
          await streamingSpeech.finalizeAndAwait(replyText);
        } else {
          streamingSpeech.cancel();
        }
      } catch {
        streamingSpeech.cancel();
        if (mountedRef.current && !intentionalCloseRef.current && !controller.signal.aborted) {
          const lang = getLockedAssistantLanguage();
          const briefErrorAlert =
            lang === 'english'
              ? 'Sorry sir, connection issue prevented that command. Please try again.'
              : lang === 'benglish'
                ? 'Sorry sir, network issue er jonno command ta complete holo na.'
                : 'Sorry sir, network issue ki wajah se command complete nahi ho paya.';
          setAiCaption(briefErrorAlert);
          if (isNativeApp() && document.visibilityState === 'hidden') {
            void setNativeHandsFreeBackgroundService(
              true,
              'Connection issue — say your command again',
              false,
              true,
              getSpeechRecognitionLocale()
            );
          }
          try {
            await speakReply(briefErrorAlert, voiceEngineRef.current, {
              onError: (msg) => showTransientToolBanner(msg),
            });
          } catch {
            // ignore TTS fallback failure
          }
        }
      } finally {
        stopMeter();
        if (loopChatAbortRef.current === controller) {
          loopChatAbortRef.current = null;
        }
        activeTurnLowConfidenceRef.current = false;
        latestUserUtteranceRef.current = '';
        latestUserUtteranceAtRef.current = 0;
        loopTurnInProgressRef.current = false;
        if (
          mountedRef.current &&
          !intentionalCloseRef.current &&
          !isMutedRef.current &&
          !pausedRef.current
        ) {
          setUserCaption('');
          if (isNativeApp() && document.visibilityState === 'hidden') {
            void setNativeHandsFreeBackgroundService(
              true,
              'All-Time Listening active — no wake word needed',
              true,
              true,
              getSpeechRecognitionLocale()
            );
          } else if (speechLoopActiveRef.current) {
            loopRestartTimerRef.current = window.setTimeout(() => {
              startSpeechLoopListeningRef.current?.();
            }, 180);
          }
        }
      }
    },
    [stopLoopRecognition, executeLiveToolCalls, pushVideoFrameToLiveSession]
  );

  dispatchSpokenTurnRef.current = runSpokenCommandTurn;

  // Continuous Speech-Loop listener (used when Live WebSocket API is unavailable)
  const startSpeechLoopListening = useCallback(() => {
    if (
      !mountedRef.current ||
      intentionalCloseRef.current ||
      !speechLoopActiveRef.current ||
      isMutedRef.current ||
      loopTurnInProgressRef.current
    ) {
      return;
    }

    // When backgrounded on native Android, JarvisVoiceService runs always-on continuous listening
    // with universal YouTube/Instagram/WhatsApp Status/JioHotstar/VLC dialogue filtering.
    if (isNativeApp() && document.visibilityState === 'hidden') {
      stopLoopRecognition();
      void setNativeAudioFocusAndCommMode({ active: false });
      void setNativeHandsFreeBackgroundService(
        true,
        'All-Time Listening active — no wake word needed',
        true,
        true,
        getSpeechRecognitionLocale()
      );
      return;
    }

    const SpeechRec = getSpeechRecognitionCtor();
    if (!SpeechRec) return;

    stopLoopRecognition();
    loopInterimTextRef.current = '';
    loopInterimMetaRef.current = undefined;

    const rec = new SpeechRec();
    rec.continuous = true;
    rec.interimResults = true;
    rec.maxAlternatives = 5;
    rec.lang = getSpeechRecognitionLocale();
    loopRecRef.current = rec;

    rec.onstart = () => {
      loopRecRunningRef.current = true;
      if (mountedRef.current) {
        setNeedsGestureOverlay(false);
      }
    };

    rec.onresult = (event: any) => {
      if (!mountedRef.current || isMutedRef.current || loopTurnInProgressRef.current) return;

      let interim = '';
      let finalChunk = '';
      let latestMeta: SpeechDictationMeta | undefined;

      for (let i = event.resultIndex; i < event.results.length; i += 1) {
        const res = event.results[i];
        const selection = selectBestSpeechTranscript(res);
        if (!selection.transcript) continue;
        const normalizedChunk = transliterateIndicTranscriptToRoman(selection.transcript);
        if (!normalizedChunk) continue;

        if (res.isFinal) {
          if (selection.isLikelyNoisePhantom) continue;
          finalChunk += (finalChunk ? ' ' : '') + normalizedChunk;
          latestMeta = {
            confidence: selection.confidence,
            hasExplicitConfidence: selection.hasExplicitConfidence,
            isLowConfidence: selection.isLowConfidence,
          };
        } else {
          interim += (interim ? ' ' : '') + normalizedChunk;
          if (!finalChunk) {
            latestMeta = {
              confidence: selection.confidence,
              hasExplicitConfidence: selection.hasExplicitConfidence,
              isLowConfidence: selection.isLowConfidence,
            };
          }
        }
      }

      const activeText = (finalChunk || interim).trim();
      if (activeText) {
        loopInterimTextRef.current = activeText;
        loopInterimMetaRef.current = latestMeta;
        setUserCaption(activeText.slice(-180));
        setInputLevel(0.25 + Math.min(0.65, (activeText.length % 12) * 0.05));
      }

      if (finalChunk) {
        void runSpokenCommandTurn(finalChunk, latestMeta, false);
        return;
      }

      if (loopSilenceTimerRef.current !== null) {
        window.clearTimeout(loopSilenceTimerRef.current);
      }
      if (activeText) {
        loopSilenceTimerRef.current = window.setTimeout(() => {
          loopSilenceTimerRef.current = null;
          const pending = loopInterimTextRef.current.trim();
          const pendingMeta = loopInterimMetaRef.current;
          if (pending) {
            void runSpokenCommandTurn(pending, pendingMeta, false);
          }
        }, 1250);
      }
    };

    rec.onerror = (event: any) => {
      loopRecRunningRef.current = false;
      if (mountedRef.current) setInputLevel(0);
      const errCode = typeof event?.error === 'string' ? event.error : '';
      if (errCode && errCode !== 'no-speech' && errCode !== 'aborted') {
        recordDiagnosticEvent({
          category: errCode === 'not-allowed' || errCode === 'audio-capture' ? 'audio_mic_error' : 'speech_error',
          source: 'LiveVoiceMode.speechLoop',
          message: `Live speech loop recognition error: ${errCode}`,
        });
      }
      if (isNativeApp() && document.visibilityState === 'hidden' && !isMutedRef.current && !pausedRef.current) {
        void setNativeHandsFreeBackgroundService(
          true,
          'All-Time Listening active — no wake word needed',
          true,
          true,
          getSpeechRecognitionLocale()
        );
        return;
      }
      if (
        autoStartedFromUrl &&
        event?.error &&
        (event.error === 'not-allowed' || event.error === 'aborted')
      ) {
        setNeedsGestureOverlay(true);
      }
    };

    rec.onend = () => {
      loopRecRunningRef.current = false;
      if (mountedRef.current) setInputLevel(0);
      if (
        !mountedRef.current ||
        intentionalCloseRef.current ||
        !speechLoopActiveRef.current ||
        isMutedRef.current ||
        loopTurnInProgressRef.current
      ) {
        return;
      }

      const pending = loopInterimTextRef.current.trim();
      const pendingMeta = loopInterimMetaRef.current;
      if (pending) {
        void runSpokenCommandTurn(pending, pendingMeta, false);
        return;
      }

      if (isNativeApp() && document.visibilityState === 'hidden') {
        void setNativeHandsFreeBackgroundService(
          true,
          'All-Time Listening active — no wake word needed',
          true,
          true,
          getSpeechRecognitionLocale()
        );
        return;
      }

      loopRestartTimerRef.current = window.setTimeout(() => {
        startSpeechLoopListening();
      }, 220);
    };

    try {
      rec.start();
    } catch {
      if (isNativeApp() && document.visibilityState === 'hidden') {
        void setNativeHandsFreeBackgroundService(
          true,
          'All-Time Listening active — no wake word needed',
          true,
          true,
          getSpeechRecognitionLocale()
        );
      } else if (autoStartedFromUrl && mountedRef.current) {
        setNeedsGestureOverlay(true);
      }
    }
  }, [stopLoopRecognition, runSpokenCommandTurn, autoStartedFromUrl]);

  startSpeechLoopListeningRef.current = startSpeechLoopListening;

  const activateSpeechLoopFallback = useCallback(
    (fallbackNotice?: string) => {
      if (!mountedRef.current || intentionalCloseRef.current) return;
      if (speechLoopActiveRef.current) return;

      closeTransportOnly();
      // Release raw WebAudio mic stream so SpeechRecognition has exclusive mic access on Android/mobile
      if (audioEngineRef.current) {
        audioEngineRef.current.dispose();
        audioEngineRef.current = null;
      }

      const SpeechRec = getSpeechRecognitionCtor();
      if (!SpeechRec && !isNativeApp()) {
        const msg =
          fallbackNotice ||
          'Live Voice API is unavailable and SpeechRecognition is not supported in this browser.';
        recordDiagnosticEvent({
          category: 'speech_error',
          source: 'LiveVoiceMode.fallback',
          message: msg,
        });
        setStatus('error');
        setErrorMsg(msg);
        haptics.error();
        return;
      }

      if (isNativeApp() && typeof document !== 'undefined' && document.visibilityState === 'hidden') {
        // Idle Live WebSocket drop while backgrounded must NOT permanently lock the user into
        // speech_loop mode; mark for clean Gemini Live restoration upon returning to foreground.
        pendingForegroundLiveRestartRef.current = true;
      }

      speechLoopActiveRef.current = true;
      sessionReadyRef.current = true;
      setTransportMode('speech_loop');
      setStatus('connected');
      setErrorMsg(null);
      if (typeof document === 'undefined' || document.visibilityState === 'visible') {
        haptics.success();
      }

      window.setTimeout(() => {
        startSpeechLoopListening();
      }, 150);
    },
    [closeTransportOnly, startSpeechLoopListening]
  );

  const openLiveConnection = useCallback(() => {
    closeTransportOnly();
    if (liveReconnectTimerRef.current !== null) {
      window.clearTimeout(liveReconnectTimerRef.current);
      liveReconnectTimerRef.current = null;
    }

    if (!mountedRef.current || intentionalCloseRef.current) return;

    setStatus('connecting');
    setErrorMsg(null);

    const handleLiveDropOrError = (reason?: string) => {
      if (!mountedRef.current || intentionalCloseRef.current || speechLoopActiveRef.current) {
        return;
      }
      const lower = (reason || '').toLowerCase();
      const isFatalAuth =
        lower.includes('api_key_invalid') ||
        lower.includes('api key') ||
        lower.includes('permission_denied') ||
        lower.includes('403') ||
        lower.includes('unauthorized');

      // If an established Gemini Live session drops transiently or reaches a WebSocket session
      // boundary (foreground OR background), automatically renew the Gemini Live connection so
      // the persistent AudioRecord stream and Gemini Live Puck voice continue uninterrupted.
      if (
        !isFatalAuth &&
        (liveHadConnectedRef.current || isNativeApp()) &&
        liveReconnectCountRef.current < 15 &&
        audioEngineRef.current
      ) {
        liveReconnectCountRef.current += 1;
        const delayMs = Math.min(4000, 650 + liveReconnectCountRef.current * 400);
        closeTransportOnly();
        setStatus('reconnecting');
        liveReconnectTimerRef.current = window.setTimeout(() => {
          liveReconnectTimerRef.current = null;
          if (!mountedRef.current || intentionalCloseRef.current || speechLoopActiveRef.current) {
            return;
          }
          openLiveConnection();
        }, delayMs);
        return;
      }

      activateSpeechLoopFallback(reason);
    };

    const savedApiKey = getCustomApiKey();
    const latestMemoryContext = memoryContextRef.current;
    const lockedLanguage = getLockedAssistantLanguage();

    // 1. Direct Gemini Live API when custom key is saved
    if (savedApiKey) {
      connectTimeoutRef.current = window.setTimeout(() => {
        connectTimeoutRef.current = null;
        if (!sessionReadyRef.current) {
          handleLiveDropOrError('Live connection timed out');
        }
      }, 6500);

      void connectDirectLiveSession({
        apiKey: savedApiKey,
        mode: 'voice',
        memoryContext: latestMemoryContext,
        language: lockedLanguage,
        webSearchEnabled: webSearchEnabledRef.current,
        localTime: buildRichLocalTimeContext(),
        callbacks: {
          onConnected: () => {
            if (!mountedRef.current || intentionalCloseRef.current) return;
            clearConnectTimeout();
            liveHadConnectedRef.current = true;
            liveReconnectCountRef.current = 0;
            sessionReadyRef.current = true;
            setTransportMode('live_api');
            setStatus('connected');
            setErrorMsg(null);
            if (presentationModeRef.current !== 'background') {
              haptics.success();
            }
          },
          onAudio: (data) => {
            if (!mountedRef.current) return;
            clearWebSearchWatchdog();
            liveServerTurnDoneRef.current = false;
            engageLiveReplyDucking();
            if (audioEngineRef.current?.isAudioSuspended()) {
              setNeedsGestureOverlay(true);
            }
            audioEngineRef.current?.enqueueOutputChunk(data, setOutputLevelThrottled);
          },
          onInterrupted: () => {
            if (!mountedRef.current) return;
            liveServerTurnDoneRef.current = true;
            releaseLiveReplyDucking();
            audioEngineRef.current?.interrupt();
            setOutputLevel(0);
            flushCompletedLiveTurn();
          },
          onInputTranscript: (text) => {
            if (mountedRef.current) {
              latestUserUtteranceAtRef.current = Date.now();
              fullTurnUserTranscriptRef.current = `${fullTurnUserTranscriptRef.current}${text}`.slice(-500);
              setUserCaption((prev) => {
                const next = `${prev}${text}`.slice(-180);
                latestUserUtteranceRef.current = next;
                const detected = detectLanguageSwitchCommand(next);
                if (detected?.kind === 'switch') {
                  setLockedAssistantLanguage(detected.language);
                }
                return next;
              });
            }
          },
          onOutputTranscript: (text) => {
            if (mountedRef.current) {
              clearWebSearchWatchdog();
              activeAiOutputTextRef.current = `${activeAiOutputTextRef.current}${text}`.slice(-320);
              fullTurnAiTranscriptRef.current = `${fullTurnAiTranscriptRef.current}${text}`.slice(-600);
              setAiCaption((prev) => `${prev}${text}`.slice(-240));
            }
          },
          onTurnComplete: () => {
            liveServerTurnDoneRef.current = true;
            liveTurnSeqRef.current += 1;
            const spokenOut = activeAiOutputTextRef.current.trim();
            activeAiOutputTextRef.current = '';
            flushCompletedLiveTurn();
            if (
              spokenOut &&
              /\b(?:close|clear|band\s+kar|bondho|confirm|recent\s+app|background\s+app)\b/i.test(spokenOut) &&
              /(?:\?|\bkya\s+main\b|\bshould\s+i\b|\bshall\s+i\b|\bconfirm\b|\bki\s+ami\b)/i.test(spokenOut)
            ) {
              prevTurnAiAskedCloseConfirmAtRef.current = Date.now();
            }
            if (!audioEngineRef.current?.hasActiveOutput()) {
              releaseLiveReplyDucking();
            }
            latestUserUtteranceRef.current = '';
            latestUserUtteranceAtRef.current = 0;
            activeTurnLowConfidenceRef.current = false;
            if (mountedRef.current) setUserCaption('');
          },
          onToolCall: (calls) => {
            if (!mountedRef.current || intentionalCloseRef.current) return;
            void executeLiveToolCalls(calls).then((functionResponses) => {
              if (!mountedRef.current || intentionalCloseRef.current) return;
              directSessionRef.current?.sendToolResponse(
                functionResponses.map(({ id, name, response }) => ({ id, name, response }))
              );
            });
          },
          onError: (msg) => {
            if (!mountedRef.current || intentionalCloseRef.current) return;
            clearConnectTimeout();
            handleLiveDropOrError(msg);
          },
          onClose: (reason) => {
            if (!mountedRef.current || intentionalCloseRef.current) return;
            clearConnectTimeout();
            if (!speechLoopActiveRef.current) {
              handleLiveDropOrError(reason);
            }
          },
        },
      })
        .then((controller) => {
          if (!mountedRef.current || intentionalCloseRef.current || speechLoopActiveRef.current) {
            controller.close();
            return;
          }
          directSessionRef.current = controller;
          const queuedCmd = pendingLiveTextCommandRef.current;
          if (queuedCmd) {
            pendingLiveTextCommandRef.current = null;
            if (isScreenSharingRef.current && latestScreenFrameRef.current) {
              controller.sendVideo(latestScreenFrameRef.current);
            }
            controller.sendText(queuedCmd);
          }
        })
        .catch((err) => {
          if (!mountedRef.current || intentionalCloseRef.current) return;
          clearConnectTimeout();
          handleLiveDropOrError(err instanceof Error ? err.message : undefined);
        });

      return;
    }

    // 2. Server /api/live WebSocket bridge (with fast auto-fallback to Speech Loop on Vercel/serverless)
    const memParam = latestMemoryContext?.trim()
      ? `&memory=${encodeURIComponent(latestMemoryContext.trim().slice(0, 1800))}`
      : '';
    const langParam = `&lang=${encodeURIComponent(lockedLanguage)}`;
    const searchParam = `&search=${webSearchEnabledRef.current ? '1' : '0'}`;
    const timeParam = `&localTime=${encodeURIComponent(buildRichLocalTimeContext())}`;
    const keyParam = savedApiKey ? `&key=${encodeURIComponent(savedApiKey)}` : '';

    let ws: WebSocket;
    try {
      ws = new WebSocket(
        resolveWsUrl(`/api/live?mode=voice${langParam}${searchParam}${timeParam}${memParam}${keyParam}`)
      );
      wsRef.current = ws;
    } catch {
      activateSpeechLoopFallback();
      return;
    }

    connectTimeoutRef.current = window.setTimeout(() => {
      connectTimeoutRef.current = null;
      if (!sessionReadyRef.current) {
        activateSpeechLoopFallback();
      }
    }, 4500);

    ws.onmessage = (event) => {
      if (!mountedRef.current || speechLoopActiveRef.current) return;
      try {
        const msg = JSON.parse(event.data);
        if (msg.type === 'connected') {
          clearConnectTimeout();
          liveHadConnectedRef.current = true;
          liveReconnectCountRef.current = 0;
          sessionReadyRef.current = true;
          setTransportMode('live_api');
          setStatus('connected');
          setErrorMsg(null);
          if (presentationModeRef.current !== 'background') {
            haptics.success();
          }
          // Push full untruncated memory + timestamped conversation log & search toggle cleanly
          if (ws.readyState === WebSocket.OPEN && (memoryContextRef.current?.length || 0) > 1800) {
            pushLiveContextUpdate();
          }
          const queuedCmd = pendingLiveTextCommandRef.current;
          if (queuedCmd && ws.readyState === WebSocket.OPEN) {
            pendingLiveTextCommandRef.current = null;
            if (isScreenSharingRef.current && latestScreenFrameRef.current) {
              ws.send(JSON.stringify({ video: latestScreenFrameRef.current }));
            }
            ws.send(JSON.stringify({ text: queuedCmd }));
          }
        } else if (msg.type === 'audio' && msg.data) {
          clearWebSearchWatchdog();
          liveServerTurnDoneRef.current = false;
          engageLiveReplyDucking();
          if (audioEngineRef.current?.isAudioSuspended()) {
            setNeedsGestureOverlay(true);
          }
          audioEngineRef.current?.enqueueOutputChunk(msg.data, setOutputLevelThrottled);
        } else if (msg.type === 'interrupted') {
          liveServerTurnDoneRef.current = true;
          releaseLiveReplyDucking();
          audioEngineRef.current?.interrupt();
          setOutputLevel(0);
          flushCompletedLiveTurn();
        } else if (msg.type === 'input_transcript' && msg.text) {
          latestUserUtteranceAtRef.current = Date.now();
          fullTurnUserTranscriptRef.current = `${fullTurnUserTranscriptRef.current}${msg.text}`.slice(-500);
          setUserCaption((prev) => {
            const next = `${prev}${msg.text}`.slice(-180);
            latestUserUtteranceRef.current = next;
            const detected = detectLanguageSwitchCommand(next);
            if (detected?.kind === 'switch') {
              setLockedAssistantLanguage(detected.language);
            }
            return next;
          });
        } else if (msg.type === 'output_transcript' && msg.text) {
          clearWebSearchWatchdog();
          activeAiOutputTextRef.current = `${activeAiOutputTextRef.current}${msg.text}`.slice(-320);
          fullTurnAiTranscriptRef.current = `${fullTurnAiTranscriptRef.current}${msg.text}`.slice(-600);
          setAiCaption((prev) => `${prev}${msg.text}`.slice(-240));
        } else if (msg.type === 'turn_complete') {
          liveServerTurnDoneRef.current = true;
          liveTurnSeqRef.current += 1;
          const spokenOut = activeAiOutputTextRef.current.trim();
          activeAiOutputTextRef.current = '';
          flushCompletedLiveTurn();
          if (
            spokenOut &&
            /\b(?:close|clear|band\s+kar|bondho|confirm|recent\s+app|background\s+app)\b/i.test(spokenOut) &&
            /(?:\?|\bkya\s+main\b|\bshould\s+i\b|\bshall\s+i\b|\bconfirm\b|\bki\s+ami\b)/i.test(spokenOut)
          ) {
            prevTurnAiAskedCloseConfirmAtRef.current = Date.now();
          }
          if (!audioEngineRef.current?.hasActiveOutput()) {
            releaseLiveReplyDucking();
          }
          latestUserUtteranceRef.current = '';
          latestUserUtteranceAtRef.current = 0;
          activeTurnLowConfidenceRef.current = false;
          setUserCaption('');
        } else if (msg.type === 'tool_call' && Array.isArray(msg.calls)) {
          void executeLiveToolCalls(msg.calls as ToolCallItem[]).then((functionResponses) => {
            if (!mountedRef.current || intentionalCloseRef.current) return;
            if (ws.readyState === WebSocket.OPEN) {
              ws.send(
                JSON.stringify({
                  type: 'tool_response',
                  functionResponses: functionResponses.map(({ id, name, response }) => ({
                    id,
                    name,
                    response,
                  })),
                })
              );
            }
          });
        } else if (msg.type === 'error' || msg.type === 'closed') {
          clearConnectTimeout();
          handleLiveDropOrError(msg.message);
        }
      } catch {
        // ignore malformed messages
      }
    };

    ws.onerror = () => {
      clearConnectTimeout();
      if (!speechLoopActiveRef.current) {
        handleLiveDropOrError();
      }
    };

    ws.onclose = () => {
      clearConnectTimeout();
      if (!intentionalCloseRef.current && !speechLoopActiveRef.current) {
        handleLiveDropOrError();
      }
    };
  }, [
    clearConnectTimeout,
    clearWebSearchWatchdog,
    closeTransportOnly,
    activateSpeechLoopFallback,
    executeLiveToolCalls,
    engageLiveReplyDucking,
    flushCompletedLiveTurn,
    pushLiveContextUpdate,
    releaseLiveReplyDucking,
    setOutputLevelThrottled,
  ]);

  const startSession = useCallback(async () => {
    intentionalCloseRef.current = false;
    speechLoopActiveRef.current = false;
    loopTurnInProgressRef.current = false;
    clearLoopTimers();
    stopLoopRecognition();
    closeTransportOnly();
    if (audioEngineRef.current) {
      audioEngineRef.current.dispose();
      audioEngineRef.current = null;
    }

    pendingForegroundLiveRestartRef.current = false;
    setStatus('connecting');
    setTransportMode('live_api');
    setErrorMsg(null);
    setElapsedSeconds(0);
    setUserCaption('');
    setAiCaption('');

    // On Native Android, JarvisVoiceService (FOREGROUND_SERVICE_TYPE_MICROPHONE) maintains a
    // single persistent, open 16kHz PCM16 AudioRecord stream with hardware AEC/NS/AGC across
    // both foreground and background—eliminating SpeechRecognizer loops, system beeps, and dead zones.
    if (isNativeApp()) {
      const engine = new LiveAudioEngine();
      engine.startExternalNativeMic(
        (chunkBase64) => {
          if (!sessionReadyRef.current || speechLoopActiveRef.current) return;
          if (directSessionRef.current) {
            directSessionRef.current.sendAudio(chunkBase64);
            return;
          }
          const ws = wsRef.current;
          if (ws && ws.readyState === WebSocket.OPEN) {
            ws.send(JSON.stringify({ audio: chunkBase64 }));
          }
        },
        (lvl) => {
          if (mountedRef.current && !speechLoopActiveRef.current) {
            setInputLevelThrottled(lvl);
          }
        }
      );
      engine.setMuted(isMutedRef.current);
      audioEngineRef.current = engine;
      setNeedsGestureOverlay(false);

      void setNativeAudioFocusAndCommMode({ active: false });
      void setNativeHandsFreeBackgroundService(
        true,
        'Live Voice Call active — continuous listening',
        !isMutedRef.current && !pausedRef.current,
        true,
        getSpeechRecognitionLocale()
      );
      openLiveConnection();
      return;
    }

    try {
      const engine = new LiveAudioEngine();
      engine.ensureOutputContext();
      audioEngineRef.current = engine;

      await engine.startMic(
        (chunkBase64) => {
          if (!sessionReadyRef.current || speechLoopActiveRef.current) return;
          if (directSessionRef.current) {
            directSessionRef.current.sendAudio(chunkBase64);
            return;
          }
          const ws = wsRef.current;
          if (ws && ws.readyState === WebSocket.OPEN) {
            ws.send(JSON.stringify({ audio: chunkBase64 }));
          }
        },
        (lvl) => {
          if (mountedRef.current && !speechLoopActiveRef.current) {
            setInputLevelThrottled(lvl);
          }
        }
      );

      if (!mountedRef.current || intentionalCloseRef.current) {
        engine.dispose();
        return;
      }

      if (engine.isAudioSuspended()) {
        setNeedsGestureOverlay(true);
      } else {
        setNeedsGestureOverlay(false);
      }

      engine.setMuted(isMutedRef.current);
      openLiveConnection();
    } catch (err) {
      if (!mountedRef.current) return;
      if (err instanceof DOMException && err.name === 'NotAllowedError') {
        audioEngineRef.current?.dispose();
        audioEngineRef.current = null;
        if (autoStartedFromUrl || presentationModeRef.current === 'background') {
          setNeedsGestureOverlay(true);
          return;
        }
        cleanupAll();
        recordDiagnosticEvent({
          category: 'audio_mic_error',
          source: 'LiveVoiceMode.startSession',
          message: 'Microphone access was denied (NotAllowedError) during Live Voice call.',
        });
        setStatus('error');
        setErrorMsg('Microphone access was denied. Allow mic permission to start a voice call.');
        haptics.error();
        return;
      }
      // Fall back to SpeechRecognition loop if WebAudio ScriptProcessor failed
      activateSpeechLoopFallback();
    }
  }, [
    clearLoopTimers,
    stopLoopRecognition,
    closeTransportOnly,
    cleanupAll,
    openLiveConnection,
    activateSpeechLoopFallback,
    autoStartedFromUrl,
    setInputLevelThrottled,
  ]);

  const handleOneTapAutoplayUnlock = useCallback(async () => {
    if (presentationModeRef.current !== 'background') {
      haptics.medium();
      playWakeAcknowledgementTone();
    }
    setNeedsGestureOverlay(false);

    if (audioEngineRef.current) {
      const unlocked = await audioEngineRef.current.unlockAudio();
      if (unlocked && (sessionReadyRef.current || status === 'connecting')) {
        return;
      }
    }

    if (speechLoopActiveRef.current) {
      startSpeechLoopListening();
      return;
    }

    if (!pausedRef.current) {
      void startSession();
    }
  }, [startSession, startSpeechLoopListening, status]);

  useEffect(() => {
    mountedRef.current = true;
    void setNativeHandsFreeBackgroundService(
      true,
      'Live Voice Call active — continuous listening',
      !isMutedRef.current && !pausedRef.current,
      true,
      getSpeechRecognitionLocale()
    );
    if (!pausedRef.current) {
      hasEverStartedRef.current = true;
      void startSession();
    }

    let visibilityRecoveryTimer: number | null = null;
    const handleVisibilityChange = () => {
      if (intentionalCloseRef.current) return;

      if (document.visibilityState === 'hidden') {
        if (visibilityRecoveryTimer !== null) {
          window.clearTimeout(visibilityRecoveryTimer);
          visibilityRecoveryTimer = null;
        }
        if (isNativeApp() && !pausedRef.current) {
          // Keep the persistent JarvisVoiceService AudioRecord stream open continuously
          // across app switches while releasing foreground AudioFocus so YouTube/Instagram/Spotify
          // play smoothly without interruption.
          stopLoopRecognition();
          void setNativeAudioFocusAndCommMode({ active: false });
          void setNativeHandsFreeBackgroundService(
            true,
            'Live Voice Call active — continuous listening',
            !isMutedRef.current,
            true,
            getSpeechRecognitionLocale()
          );
        }
        return;
      }

      if (document.visibilityState !== 'visible' || pausedRef.current) return;

      if (isNativeApp()) {
        void setNativeHandsFreeBackgroundService(
          true,
          'Live Voice Call active — continuous listening',
          !isMutedRef.current,
          true,
          getSpeechRecognitionLocale()
        );
      }

      if (audioEngineRef.current?.isAudioSuspended()) {
        void audioEngineRef.current.unlockAudio().catch(() => {});
      }

      if (visibilityRecoveryTimer !== null) {
        window.clearTimeout(visibilityRecoveryTimer);
      }
      visibilityRecoveryTimer = window.setTimeout(() => {
        visibilityRecoveryTimer = null;
        if (
          !mountedRef.current ||
          intentionalCloseRef.current ||
          pausedRef.current ||
          document.visibilityState !== 'visible'
        ) {
          return;
        }
        if (pendingForegroundLiveRestartRef.current) {
          pendingForegroundLiveRestartRef.current = false;
          void startSession();
          return;
        }
        if (!isNativeApp()) {
          if (
            speechLoopActiveRef.current &&
            !isMutedRef.current &&
            !loopTurnInProgressRef.current &&
            !loopRecRunningRef.current
          ) {
            startSpeechLoopListening();
          } else if (!speechLoopActiveRef.current && audioEngineRef.current && !isMutedRef.current) {
            if (audioEngineRef.current.hasMicCallback()) {
              void audioEngineRef.current.resumeMicCapture().catch(() => {});
            }
          }
        }
      }, 220);
    };

    const unsubNativeAudio = subscribeNativeAudioStream((event) => {
      if (
        !mountedRef.current ||
        intentionalCloseRef.current ||
        pausedRef.current ||
        isMutedRef.current ||
        speechLoopActiveRef.current
      ) {
        return;
      }
      audioEngineRef.current?.ingestExternalPcm16Chunk(
        event.audioBase64,
        event.rms,
        event.activeSpeech
      );
    });

    const unsubNativeCommands = subscribeNativeBackgroundCommands((commandText, meta) => {
      if (!mountedRef.current || intentionalCloseRef.current || pausedRef.current || isMutedRef.current) {
        return;
      }
      const speechMeta: LiveSpokenMeta | undefined = meta
        ? {
            confidence: meta.confidence,
            hasExplicitConfidence: meta.hasExplicitConfidence,
            isLowConfidence: meta.isLowConfidence,
            mediaActive: meta.mediaActive,
            rawTranscript: meta.rawTranscript,
          }
        : undefined;
      void runSpokenCommandTurn(commandText, speechMeta, true);
    });

    const unsubFrames = subscribeNativeScreenFrames((event) => {
      if (!mountedRef.current || intentionalCloseRef.current || pausedRef.current) return;
      if (event.imageBase64) {
        latestScreenFrameRef.current = event.imageBase64;
      }
      pushVideoFrameToLiveSession(event.imageBase64);
    });

    const unsubShareState = subscribeNativeScreenShareState((event) => {
      if (!mountedRef.current) return;
      const active = Boolean(event.active);
      setIsScreenSharing(active);
      setScreenShareMode(active ? event.mode : 'none');
      if (!active) {
        latestScreenFrameRef.current = null;
      }
    });

    // Auto-start zero-popup native Accessibility Screen Vision in Live Call when enabled
    if (isNativeApp() && getAutoScreenVisionEnabled()) {
      void checkNativeAccessibilityEnabled().then((accOn) => {
        if (!accOn || !mountedRef.current || intentionalCloseRef.current) return;
        void startNativeScreenShare('accessibility', 1600).then((res) => {
          if (res.success && mountedRef.current) {
            nativeScreenStartedByCallRef.current = true;
            setIsScreenSharing(true);
            setScreenShareMode('accessibility');
          }
        });
      });
    }

    document.addEventListener('visibilitychange', handleVisibilityChange);
    window.addEventListener('pageshow', handleVisibilityChange);
    window.addEventListener('focus', handleVisibilityChange);

    return () => {
      mountedRef.current = false;
      if (visibilityRecoveryTimer !== null) {
        window.clearTimeout(visibilityRecoveryTimer);
        visibilityRecoveryTimer = null;
      }
      unsubNativeAudio();
      unsubNativeCommands();
      unsubFrames();
      unsubShareState();
      document.removeEventListener('visibilitychange', handleVisibilityChange);
      window.removeEventListener('pageshow', handleVisibilityChange);
      window.removeEventListener('focus', handleVisibilityChange);
      cleanupAll();
      void setNativeHandsFreeBackgroundService(false);
    };
  }, [
    startSession,
    cleanupAll,
    stopLoopRecognition,
    startSpeechLoopListening,
    runSpokenCommandTurn,
    pushVideoFrameToLiveSession,
  ]);

  // Ensure no persistent AudioFocus is held while merely listening on native Android;
  // transient ducking is engaged strictly while JARVIS speaks via setNativeReplyAudioDucking.
  useEffect(() => {
    if (!isNativeApp()) return;
    void setNativeAudioFocusAndCommMode({ active: false });
  }, [presentationMode, paused, isMuted, transportMode]);

  // Deterministic auto-pause & debounced auto-resume for Live Camera and Chat mic exclusivity
  useEffect(() => {
    const wasPaused = pausedRef.current;
    pausedRef.current = paused;

    if (paused) {
      if (!wasPaused || status !== 'paused') {
        suspendForPause();
      }
      return;
    }

    if (wasPaused || !hasEverStartedRef.current) {
      if (resumeTimerRef.current !== null) {
        window.clearTimeout(resumeTimerRef.current);
      }
      const delayMs = hasEverStartedRef.current ? 320 : 0;
      resumeTimerRef.current = window.setTimeout(() => {
        resumeTimerRef.current = null;
        if (!mountedRef.current || pausedRef.current) return;
        hasEverStartedRef.current = true;
        void startSession();
      }, delayMs);
    }

    return () => {
      if (resumeTimerRef.current !== null) {
        window.clearTimeout(resumeTimerRef.current);
        resumeTimerRef.current = null;
      }
    };
  }, [paused, suspendForPause, startSession, status]);

  // Silent first-gesture WebAudio unlock when running in background on cold start
  useEffect(() => {
    if (presentationMode !== 'background' || !needsGestureOverlay || paused) return;
    const onFirstGesture = () => {
      void handleOneTapAutoplayUnlock();
    };
    window.addEventListener('pointerdown', onFirstGesture, { capture: true, once: true, passive: true });
    window.addEventListener('keydown', onFirstGesture, { capture: true, once: true });
    return () => {
      window.removeEventListener('pointerdown', onFirstGesture, { capture: true });
      window.removeEventListener('keydown', onFirstGesture, { capture: true });
    };
  }, [presentationMode, needsGestureOverlay, paused, handleOneTapAutoplayUnlock]);

  const isAiSpeaking = outputLevel > 0.04;

  // Publish compact background voice snapshot to App shell & Home Hub only when semantic state changes
  useEffect(() => {
    onStatusSnapshotRef.current?.({
      status: paused ? 'paused' : status,
      transportMode,
      isMuted,
      isListening: !paused && status === 'connected' && !isMuted && !isAiSpeaking,
      isSpeaking: !paused && status === 'connected' && isAiSpeaking,
      userCaption,
      aiCaption,
      toolStatusBanner,
      needsAudioUnlock: needsGestureOverlay,
      errorMsg,
    });
  }, [
    paused,
    status,
    transportMode,
    isMuted,
    isAiSpeaking,
    userCaption,
    aiCaption,
    toolStatusBanner,
    needsGestureOverlay,
    errorMsg,
  ]);

  useEffect(() => {
    if (status !== 'connected' || presentationMode === 'background') return;
    const interval = window.setInterval(() => {
      setElapsedSeconds((s) => s + 1);
    }, 1000);
    return () => window.clearInterval(interval);
  }, [status, presentationMode]);

  const handleInterruptOrOrbTap = useCallback(() => {
    if (speechLoopActiveRef.current) {
      if (loopTurnInProgressRef.current) {
        haptics.light();
        loopChatAbortRef.current?.abort();
        stopSpokenReply();
        if (loopOutputMeterIntervalRef.current !== null) {
          window.clearInterval(loopOutputMeterIntervalRef.current);
          loopOutputMeterIntervalRef.current = null;
        }
        setOutputLevel(0);
        loopTurnInProgressRef.current = false;
        startSpeechLoopListening();
      }
      return;
    }
    if (audioEngineRef.current) {
      liveServerTurnDoneRef.current = true;
      releaseLiveReplyDucking();
      audioEngineRef.current.interrupt();
      setOutputLevel(0);
    }
  }, [startSpeechLoopListening, releaseLiveReplyDucking]);

  const toggleMute = useCallback(() => {
    haptics.light();
    const next = !isMutedRef.current;
    isMutedRef.current = next;
    setIsMuted(next);

    if (speechLoopActiveRef.current) {
      if (next) {
        stopLoopRecognition();
        setInputLevel(0);
        if (isNativeApp()) {
          void setNativeHandsFreeBackgroundService(
            true,
            'Live Voice muted',
            false,
            true,
            getSpeechRecognitionLocale()
          );
        }
      } else if (!loopTurnInProgressRef.current) {
        startSpeechLoopListening();
      }
    } else {
      audioEngineRef.current?.setMuted(next);
      if (next) {
        setInputLevel(0);
        if (isNativeApp()) {
          void setNativeHandsFreeBackgroundService(
            true,
            'Live Voice muted',
            false,
            true,
            getSpeechRecognitionLocale()
          );
        }
      } else if (isNativeApp() && !pausedRef.current) {
        void setNativeHandsFreeBackgroundService(
          true,
          'Live Voice Call active — continuous listening',
          true,
          true,
          getSpeechRecognitionLocale()
        );
      }
    }
  }, [stopLoopRecognition, startSpeechLoopListening]);

  // External Home-tab control signals (mute, interrupt, audio unlock)
  useEffect(() => {
    if (muteToggleSignal !== prevMuteSignalRef.current) {
      prevMuteSignalRef.current = muteToggleSignal;
      toggleMute();
    }
  }, [muteToggleSignal, toggleMute]);

  useEffect(() => {
    if (interruptSignal !== prevInterruptSignalRef.current) {
      prevInterruptSignalRef.current = interruptSignal;
      handleInterruptOrOrbTap();
    }
  }, [interruptSignal, handleInterruptOrOrbTap]);

  useEffect(() => {
    if (unlockAudioSignal !== prevUnlockSignalRef.current) {
      prevUnlockSignalRef.current = unlockAudioSignal;
      void handleOneTapAutoplayUnlock();
    }
  }, [unlockAudioSignal, handleOneTapAutoplayUnlock]);

  const handleEndCall = () => {
    haptics.medium();
    cleanupAll();
    if (onEndCall) onEndCall();
    else onClose();
  };

  const handleMinimizeToBackground = () => {
    haptics.light();
    onClose();
  };

  const handleSwitchCamera = () => {
    haptics.medium();
    if (!backgroundKeepAlive) {
      cleanupAll();
    }
    if (onSwitchToCamera) onSwitchToCamera();
    else onClose();
  };

  const formatDuration = (total: number) => {
    const mins = Math.floor(total / 60);
    const secs = total % 60;
    return `${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}`;
  };

  const activeLevel = Math.max(inputLevel, outputLevel);
  const bars = [0.42, 0.72, 1.0, 0.84, 0.56, 0.92, 0.68, 0.44];

  const statusText =
    status === 'connecting'
      ? 'Connecting live voice...'
      : status === 'reconnecting'
        ? 'Reconnecting automatically...'
        : isMuted
          ? 'Microphone muted'
          : isAiSpeaking
            ? transportMode === 'speech_loop'
              ? 'JARVIS is speaking · Tap orb to interrupt'
              : 'JARVIS is speaking'
            : transportMode === 'speech_loop'
              ? 'Listening · Continuous Voice Loop'
              : 'Listening';

  // In headless background mode, keep the live audio session active without rendering a fullscreen curtain
  if (presentationMode === 'background') {
    return null;
  }

  const isInlineStage = presentationMode === 'inline';

  return (
    <motion.div
      initial={{ opacity: 0, scale: 0.975 }}
      animate={{ opacity: 1, scale: 1 }}
      exit={{ opacity: 0, scale: 0.98 }}
      transition={{ duration: 0.28, ease: EASE_OUT_EXPO }}
      className={
        isInlineStage
          ? 'relative h-full w-full cotton-canvas text-[#1F1B18] dark:text-[#F4EEE6] flex flex-col justify-between overflow-hidden'
          : 'fixed inset-0 z-[100] cotton-canvas text-[#1F1B18] dark:text-[#F4EEE6] flex flex-col justify-between pt-safe pb-safe'
      }
    >
      {/* Top Call Header */}
      <header className="px-5 pt-4 pb-3 flex items-center justify-between">
        <div className="flex items-center gap-2.5">
          <div className="w-9 h-9 rounded-2xl clay-card flex items-center justify-center text-[#C94B30] dark:text-[#F07A5B]">
            <JarvisMark size={18} />
          </div>
          <span className="font-display font-semibold text-base tracking-tight text-[#1F1B18] dark:text-[#F4EEE6]">
            JARVIS
          </span>
        </div>

        <div className="flex items-center gap-2">
          {isScreenSharing && (
            <span className="px-2.5 py-1 rounded-xl bg-[#EAF5F2] dark:bg-[#192F2B] border border-[#A6D3C9] dark:border-[#2F5E56] text-[11px] font-semibold text-[#1E5950] dark:text-[#63BEB9] flex items-center gap-1.5">
              <span className="w-1.5 h-1.5 rounded-full bg-[#2C6E63] dark:bg-[#63BEB9] animate-pulse" />
              <span>{screenShareMode === 'web' ? 'PC Screen' : 'Screen Vision'}</span>
            </span>
          )}
          <span className="text-xs font-mono tabular-nums font-medium text-[#6B6259] dark:text-[#A89C8E]">
            {status === 'connected'
              ? formatDuration(elapsedSeconds)
              : status === 'reconnecting'
                ? 'Reconnecting'
                : status === 'connecting'
                  ? 'Connecting'
                  : 'Paused'}
          </span>
          <motion.button
            type="button"
            whileTap={{ scale: 0.93 }}
            transition={SPRING_SNAPPY}
            onClick={() => {
              haptics.light();
              setShowCaptions((v) => !v);
            }}
            aria-label="Toggle live captions"
            className={`min-h-[44px] min-w-[44px] rounded-2xl flex items-center justify-center ${
              showCaptions ? 'clay-btn-teal' : 'clay-btn-soft text-[#6B6259] dark:text-[#A89C8E]'
            }`}
          >
            <Subtitles size={18} />
          </motion.button>
          <motion.button
            type="button"
            whileTap={{ scale: 0.93 }}
            transition={SPRING_SNAPPY}
            onClick={handleMinimizeToBackground}
            aria-label="Keep live voice running in background"
            className="min-h-[44px] min-w-[44px] rounded-2xl clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center"
          >
            <ChevronDown size={20} />
          </motion.button>
        </div>
      </header>

      {/* Center Sculpted Clay Voice Orb */}
      <main
        className={
          isInlineStage
            ? 'flex-1 flex flex-col lg:grid lg:grid-cols-[1.35fr_1fr] items-center justify-center gap-8 px-6 max-w-5xl mx-auto w-full overflow-y-auto'
            : 'flex-1 flex flex-col items-center justify-center px-6'
        }
      >
        <AnimatePresence mode="wait">
          {status === 'error' ? (
            <motion.div
              key="voice-error"
              initial={{ opacity: 0, y: 12, scale: 0.96 }}
              animate={{ opacity: 1, y: 0, scale: 1 }}
              exit={{ opacity: 0, y: -8, scale: 0.96 }}
              transition={{ duration: 0.26, ease: EASE_OUT_EXPO }}
              className="max-w-xs w-full rounded-3xl clay-card p-6 text-center space-y-4"
            >
              <p className="text-base font-display font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                Voice call unavailable
              </p>
              <p className="text-sm text-[#6B6259] dark:text-[#A89C8E] leading-relaxed">{errorMsg}</p>
              <div className="flex gap-2.5 pt-1">
                <button
                  type="button"
                  onClick={handleEndCall}
                  className="flex-1 min-h-[46px] rounded-2xl clay-btn-soft text-sm font-medium text-[#1F1B18] dark:text-[#F4EEE6]"
                >
                  Close
                </button>
                <button
                  type="button"
                  onClick={() => {
                    haptics.medium();
                    void startSession();
                  }}
                  className="flex-1 min-h-[46px] rounded-2xl clay-btn-primary text-sm font-semibold flex items-center justify-center gap-1.5"
                >
                  <RotateCcw size={15} />
                  Retry
                </button>
              </div>
            </motion.div>
          ) : (
            <motion.div
              key="voice-active"
              initial={{ opacity: 0, scale: 0.94 }}
              animate={{ opacity: 1, scale: 1 }}
              exit={{ opacity: 0, scale: 0.96 }}
              transition={{ duration: 0.34, ease: EASE_OUT_EXPO }}
              className="flex flex-col items-center w-full"
            >
              {/* Sculpted Cotton Cradle + GPU-Composited Amplitude-Reactive 3D Clay Orb */}
              <div
                onClick={handleInterruptOrOrbTap}
                className="relative flex items-center justify-center cursor-pointer"
              >
                <div
                  aria-hidden="true"
                  style={{
                    transform: `translate3d(0, 0, 0) scale(${(1.04 + Math.min(0.24, activeLevel * 0.28)).toFixed(3)})`,
                    opacity: activeLevel > 0.03 ? 0.55 : 0.22,
                  }}
                  className={`absolute w-56 h-56 rounded-full border pointer-events-none transition-[transform,opacity] duration-100 ease-out will-change-transform ${
                    isAiSpeaking
                      ? 'border-[#317474]/45 bg-[#317474]/8'
                      : isMuted
                        ? 'border-[#8A8075]/20 bg-transparent'
                        : 'border-[#DC5537]/40 bg-[#DC5537]/8'
                  }`}
                />

                <div className="w-52 h-52 rounded-full clay-inset flex items-center justify-center p-5 relative z-10">
                  <div
                    style={{
                      transform: `translate3d(0, 0, 0) scale(${(1 + Math.min(0.14, activeLevel * 0.16)).toFixed(3)})`,
                    }}
                    className={`w-full h-full rounded-full flex items-center justify-center transition-transform duration-75 ease-out will-change-transform ${
                      isAiSpeaking
                        ? 'clay-btn-teal clay-orb-teal'
                        : isMuted
                          ? 'clay-btn-soft clay-orb-soft'
                          : 'clay-btn-primary clay-orb'
                    }`}
                  >
                    <div className="flex items-center gap-1.5 h-16">
                      {bars.map((weight, i) => {
                        const barScale = Math.max(0.16, Math.min(1, 0.18 + activeLevel * 0.96 * weight));
                        return (
                          <div
                            key={i}
                            style={{
                              transform: `translate3d(0, 0, 0) scaleY(${barScale.toFixed(3)})`,
                            }}
                            className={`w-1.5 h-14 rounded-full origin-center transition-transform duration-75 ease-out will-change-transform ${
                              isMuted ? 'bg-[#8A8075]' : 'bg-[#FFFDF9]'
                            }`}
                          />
                        );
                      })}
                    </div>
                  </div>
                </div>
              </div>

              <div className="mt-7 h-5 flex items-center justify-center overflow-hidden relative">
                <AnimatePresence mode="popLayout" initial={false}>
                  <motion.p
                    key={statusText}
                    initial={{ opacity: 0, y: 5 }}
                    animate={{ opacity: 1, y: 0 }}
                    exit={{ opacity: 0, y: -5 }}
                    transition={{ duration: 0.14, ease: EASE_OUT_EXPO }}
                    className="text-sm font-medium text-[#5E544B] dark:text-[#D4C9BC] transform-gpu"
                  >
                    {statusText}
                  </motion.p>
                </AnimatePresence>
              </div>

              {/* Active Android / Device Tool Execution Banner */}
              <AnimatePresence>
                {toolStatusBanner && (
                  <motion.div
                    initial={{ opacity: 0, y: 6, scale: 0.96 }}
                    animate={{ opacity: 1, y: 0, scale: 1 }}
                    exit={{ opacity: 0, y: -4, scale: 0.96 }}
                    transition={{ duration: 0.2, ease: EASE_OUT_EXPO }}
                    className="mt-3 px-3.5 py-1.5 rounded-2xl clay-surface-soft text-[#1F1B18] dark:text-[#F4EEE6] text-xs font-medium flex items-center gap-1.5 max-w-xs text-center"
                  >
                    <Zap size={13} className="shrink-0 text-[#C94B30] dark:text-[#F07A5B]" />
                    <span className="truncate">{toolStatusBanner}</span>
                  </motion.div>
                )}
              </AnimatePresence>

              {/* 1-Tap Native Android App Launch or In-App Setup / Contacts Button */}
              <AnimatePresence>
                {pendingLaunchAction &&
                  (pendingLaunchAction.actionType === 'open_settings' ||
                  (pendingLaunchAction.actionType === 'open_contacts' && Boolean(onOpenContacts)) ? (
                    <motion.button
                      key={pendingLaunchAction.uri}
                      type="button"
                      onClick={() => {
                        haptics.medium();
                        const actType = pendingLaunchAction.actionType;
                        setPendingLaunchAction(null);
                        if (actType === 'open_settings') {
                          onOpenSettingsRef.current?.();
                        } else if (actType === 'open_contacts') {
                          onOpenContactsRef.current?.();
                        }
                      }}
                      initial={{ opacity: 0, y: 8, scale: 0.95 }}
                      animate={{ opacity: 1, y: 0, scale: 1 }}
                      exit={{ opacity: 0, y: -4, scale: 0.95 }}
                      transition={{ duration: 0.2, ease: EASE_OUT_EXPO }}
                      className="mt-2.5 min-h-[42px] px-4 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-2 active:scale-[0.97]"
                    >
                      {pendingLaunchAction.actionType === 'open_settings' ? (
                        <Settings size={14} className="shrink-0" />
                      ) : (
                        <Users size={14} className="shrink-0" />
                      )}
                      <span>{pendingLaunchAction.label}</span>
                    </motion.button>
                  ) : (isSafeNativeLaunchUri(pendingLaunchAction.uri) ||
                      (pendingLaunchAction.actionType === 'web_url' &&
                        isSafeWebLaunchUrl(pendingLaunchAction.uri))) ? (
                    <motion.a
                      key={pendingLaunchAction.uri}
                      href={pendingLaunchAction.uri}
                      {...(pendingLaunchAction.actionType === 'web_url'
                        ? { target: '_blank', rel: 'noopener noreferrer' }
                        : {})}
                      onClick={() => {
                        haptics.medium();
                        setPendingLaunchAction(null);
                      }}
                      initial={{ opacity: 0, y: 8, scale: 0.95 }}
                      animate={{ opacity: 1, y: 0, scale: 1 }}
                      exit={{ opacity: 0, y: -4, scale: 0.95 }}
                      transition={{ duration: 0.2, ease: EASE_OUT_EXPO }}
                      className="mt-2.5 min-h-[42px] px-4 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-2 active:scale-[0.97]"
                    >
                      <ExternalLink size={14} className="shrink-0" />
                      <span>{pendingLaunchAction.label}</span>
                    </motion.a>
                  ) : null)}
              </AnimatePresence>

              {/* Live Captions Card (Mobile / Fullscreen or Tablet) */}
              <AnimatePresence>
                {showCaptions && (userCaption || aiCaption) && (
                  <motion.div
                    initial={{ opacity: 0, y: 10, scale: 0.98 }}
                    animate={{ opacity: 1, y: 0, scale: 1 }}
                    exit={{ opacity: 0, y: 6, scale: 0.98 }}
                    transition={{ duration: 0.24, ease: EASE_OUT_EXPO }}
                    className={`mt-6 w-full max-w-md rounded-3xl clay-card px-4 py-3.5 space-y-2 text-left ${
                      isInlineStage ? 'lg:hidden' : ''
                    }`}
                  >
                    {userCaption && (
                      <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] leading-relaxed">
                        <span className="font-semibold text-[#5E544B] dark:text-[#D4C9BC] mr-1.5">You:</span>
                        {userCaption}
                      </p>
                    )}
                    {aiCaption && (
                      <p className="text-sm text-[#1F1B18] dark:text-[#F4EEE6] font-medium leading-relaxed">{aiCaption}</p>
                    )}
                  </motion.div>
                )}
              </AnimatePresence>
            </motion.div>
          )}
        </AnimatePresence>

        {/* Widescreen Inline Live Transcript & Audio Diagnostics Column (Desktop >= 1024px) */}
        {isInlineStage && status !== 'error' && (
          <div className="hidden lg:flex flex-col w-full max-w-md rounded-2xl clay-card p-5 space-y-4 self-center border border-[#1F1B18]/8 dark:border-white/10">
            <div className="flex items-center justify-between border-b border-[#1F1B18]/8 dark:border-white/8 pb-3">
              <div className="flex items-center gap-2">
                <span
                  className={`w-2 h-2 rounded-full ${
                    status === 'connected'
                      ? isAiSpeaking
                        ? 'bg-[#317474] animate-pulse'
                        : isMuted
                          ? 'bg-amber-400'
                          : 'bg-emerald-400 animate-pulse'
                      : 'bg-amber-400 animate-pulse'
                  }`}
                />
                <span className="text-xs font-mono uppercase tracking-wider font-semibold text-[#6B6259] dark:text-[#A89C8E]">
                  Live Call Transcript
                </span>
              </div>
              <span className="text-[11px] font-mono px-2 py-0.5 rounded-md bg-[#1F1B18]/6 dark:bg-white/6 text-[#6B6259] dark:text-[#A89C8E]">
                {transportMode === 'live_api' ? 'Gemini Live PCM' : 'Continuous Loop'}
              </span>
            </div>

            <div className="min-h-[150px] max-h-[240px] overflow-y-auto space-y-3 pr-1">
              {userCaption ? (
                <div className="rounded-xl clay-surface-soft px-3.5 py-2.5">
                  <p className="text-[10px] font-mono uppercase tracking-wider text-[#8A7E72] dark:text-[#9E9285] mb-1">
                    User Input
                  </p>
                  <p className="text-xs text-[#1F1B18] dark:text-[#F4EEE6] leading-relaxed">{userCaption}</p>
                </div>
              ) : null}

              {aiCaption ? (
                <div className="rounded-xl bg-[#C94B30]/8 dark:bg-[#E85D2A]/12 border border-[#C94B30]/20 dark:border-[#E85D2A]/25 px-3.5 py-2.5">
                  <p className="text-[10px] font-mono uppercase tracking-wider text-[#C94B30] dark:text-[#FF7E52] mb-1">
                    JARVIS Response
                  </p>
                  <p className="text-sm font-medium text-[#1F1B18] dark:text-[#F4EEE6] leading-relaxed">
                    {aiCaption}
                  </p>
                </div>
              ) : null}

              {!userCaption && !aiCaption && (
                <div className="h-[140px] flex flex-col items-center justify-center text-center px-4">
                  <p className="text-xs font-medium text-[#6B6259] dark:text-[#A89C8E]">
                    {isMuted
                      ? 'Microphone is muted. Unmute below to speak with JARVIS.'
                      : 'Speak naturally — real-time voice transcription and tool actions will appear here.'}
                  </p>
                </div>
              )}
            </div>

            <div className="pt-2 border-t border-[#1F1B18]/8 dark:border-white/8 flex items-center justify-between text-[11px] text-[#6B6259] dark:text-[#A89C8E]">
              <span>Click orb to interrupt speech</span>
              <span className="font-mono">
                {isScreenSharing ? 'Screen Vision Active' : 'Audio-Only Stream'}
              </span>
            </div>
          </div>
        )}
      </main>

      {/* Bottom Sculpted Clay Call Controls */}
      <footer className="px-5 pb-8 pt-4">
        <div className="max-w-sm mx-auto flex items-center justify-around">
          <motion.button
            type="button"
            whileTap={{ scale: 0.92 }}
            transition={SPRING_SNAPPY}
            onClick={toggleMute}
            aria-label={isMuted ? 'Unmute microphone' : 'Mute microphone'}
            className="flex flex-col items-center gap-2"
          >
            <span
              className={`w-14 h-14 rounded-full flex items-center justify-center ${
                isMuted ? 'clay-btn-primary' : 'clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6]'
              }`}
            >
              {isMuted ? <MicOff size={20} /> : <Mic size={20} />}
            </span>
            <span className="text-xs font-medium text-[#6B6259] dark:text-[#A89C8E]">
              {isMuted ? 'Unmute' : 'Mute'}
            </span>
          </motion.button>

          <motion.button
            type="button"
            whileTap={{ scale: 0.92 }}
            transition={SPRING_SNAPPY}
            onClick={() => void toggleScreenShare()}
            aria-label={isScreenSharing ? 'Stop screen sharing' : 'Share live screen'}
            className="flex flex-col items-center gap-2"
          >
            <span
              className={`w-14 h-14 rounded-full flex items-center justify-center ${
                isScreenSharing
                  ? 'clay-btn-teal'
                  : 'clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6]'
              }`}
            >
              {isScreenSharing ? <Monitor size={20} /> : <MonitorOff size={20} />}
            </span>
            <span className="text-xs font-medium text-[#6B6259] dark:text-[#A89C8E]">
              {isScreenSharing ? 'Sharing' : 'Screen'}
            </span>
          </motion.button>

          <motion.button
            type="button"
            whileTap={{ scale: 0.92 }}
            transition={SPRING_SNAPPY}
            onClick={handleEndCall}
            aria-label="End voice call"
            className="flex flex-col items-center gap-2"
          >
            <span className="w-16 h-16 rounded-full clay-btn-danger flex items-center justify-center">
              <PhoneOff size={24} />
            </span>
            <span className="text-xs font-medium text-[#6B6259] dark:text-[#A89C8E]">End</span>
          </motion.button>

          <motion.button
            type="button"
            whileTap={{ scale: 0.92 }}
            transition={SPRING_SNAPPY}
            onClick={handleSwitchCamera}
            aria-label="Switch to live camera"
            className="flex flex-col items-center gap-2"
          >
            <span className="w-14 h-14 rounded-full clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center">
              <Camera size={20} />
            </span>
            <span className="text-xs font-medium text-[#6B6259] dark:text-[#A89C8E]">Camera</span>
          </motion.button>
        </div>
      </footer>

      {/* One-Tap Autoplay / Mic Unlock Overlay when auto-launched via ?live=true */}
      <AnimatePresence>
        {needsGestureOverlay && (
          <motion.div
            initial={{ opacity: 0 }}
            animate={{ opacity: 1 }}
            exit={{ opacity: 0 }}
            transition={{ duration: 0.2, ease: EASE_OUT_EXPO }}
            onClick={() => void handleOneTapAutoplayUnlock()}
            role="button"
            tabIndex={0}
            onKeyDown={(e) => {
              if (e.key === 'Enter' || e.key === ' ') {
                e.preventDefault();
                void handleOneTapAutoplayUnlock();
              }
            }}
            aria-label="Tap anywhere to connect Jarvis"
            className={`${
              isInlineStage ? 'absolute' : 'fixed'
            } inset-0 z-[120] bg-[#F6F2EA]/96 dark:bg-[#191512]/96 flex flex-col items-center justify-center px-6 text-center cursor-pointer`}
          >
            <motion.div
              initial={{ scale: 0.92, opacity: 0 }}
              animate={{ scale: 1, opacity: 1 }}
              transition={SPRING_SNAPPY}
              className="max-w-xs w-full rounded-3xl clay-card p-6 space-y-4"
            >
              <div className="w-20 h-20 mx-auto rounded-full clay-btn-primary clay-orb flex items-center justify-center">
                <Mic size={28} />
              </div>
              <div className="space-y-1.5">
                <p className="font-display text-lg font-semibold text-[#1F1B18] dark:text-[#F4EEE6]">
                  Tap anywhere to connect Jarvis
                </p>
                <p className="text-xs text-[#6B6259] dark:text-[#A89C8E] leading-relaxed">
                  Android blocked background autoplay audio. Tap once to unlock live microphone &amp; speaker output.
                </p>
              </div>
              <div className="min-h-[44px] rounded-2xl clay-btn-teal text-xs font-semibold flex items-center justify-center">
                Connect Live Voice
              </div>
            </motion.div>
          </motion.div>
        )}
      </AnimatePresence>
    </motion.div>
  );
};
