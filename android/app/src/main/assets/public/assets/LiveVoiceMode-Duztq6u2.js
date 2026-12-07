import { r as reactExports, j as jsxRuntimeExports, m as motion, A as AnimatePresence } from "./vendor-motion-DP5w9-55.js";
import { b as buildRichLocalTimeContext, g as getLockedAssistantLanguage, s as subscribeAssistantLanguage, i as isNativeApp, a as setNativeReplyAudioDucking, c as stopNativeScreenShare, h as haptics, d as startNativeScreenShare, e as isAffirmativeConfirmationUtterance, f as isMandatoryAppCloseToolCall, j as isNegativeCancelUtterance, k as isSensitiveVoiceToolCall, l as isLikelyBackgroundMusicHallucination, m as isCoherentVoiceCommand, n as executeAutomationAction, o as isSafeNativeLaunchUri, p as isSafeWebLaunchUrl, q as formatVerifiedDiagnosticReportMarkdown, r as stopSpokenReply, t as setNativeAudioFocusAndCommMode, u as setNativeHandsFreeBackgroundService, v as shouldAcceptBackgroundUtterance, w as detectLanguageSwitchCommand, x as setLockedAssistantLanguage, y as formatAcousticVerifyTag, L as LiveAudioEngine, z as getSpeechRecognitionLocale, A as createStreamingSpeechSession, B as speakReply, C as selectBestSpeechTranscript, D as transliterateIndicTranscriptToRoman, E as recordDiagnosticEvent, F as getCustomApiKey, G as connectDirectLiveSession, H as resolveWsUrl, I as playWakeAcknowledgementTone, J as subscribeNativeAudioStream, K as subscribeNativeBackgroundCommands, M as subscribeNativeScreenFrames, N as subscribeNativeScreenShareState, O as getAutoScreenVisionEnabled, P as checkNativeAccessibilityEnabled, Q as EASE_OUT_EXPO, R as JarvisMark, S as SPRING_SNAPPY, T as formatActionDisplayLabel, U as streamChat } from "./index-DXM0gEnr.js";
import { a4 as Captions, a5 as ChevronDown, u as RotateCcw, Z as Zap, E as Settings, U as Users, H as ExternalLink, k as MicOff, l as Mic, a6 as Monitor, a7 as MonitorOff, c as PhoneOff, h as Camera } from "./vendor-icons-gne75OZr.js";
import "./vendor-genai-CH9seXaF.js";
import "./vendor-markdown-Ck1ooA-F.js";
function getSpeechRecognitionCtor() {
  if (typeof window === "undefined") return null;
  const w = window;
  return w.SpeechRecognition || w.webkitSpeechRecognition || null;
}
const LiveVoiceMode = ({
  memoryContext,
  webSearchEnabled = false,
  voiceEngine = "gemini",
  autoStartedFromUrl = false,
  presentationMode = "fullscreen",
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
  onSwitchToCamera
}) => {
  const [status, setStatus] = reactExports.useState(paused ? "paused" : "connecting");
  const [transportMode, setTransportMode] = reactExports.useState("live_api");
  const [errorMsg, setErrorMsg] = reactExports.useState(null);
  const [isMuted, setIsMuted] = reactExports.useState(false);
  const [showCaptions, setShowCaptions] = reactExports.useState(true);
  const [elapsedSeconds, setElapsedSeconds] = reactExports.useState(0);
  const [inputLevel, setInputLevel] = reactExports.useState(0);
  const [outputLevel, setOutputLevel] = reactExports.useState(0);
  const [userCaption, setUserCaption] = reactExports.useState("");
  const [aiCaption, setAiCaption] = reactExports.useState("");
  const [needsGestureOverlay, setNeedsGestureOverlay] = reactExports.useState(false);
  const [toolStatusBanner, setToolStatusBanner] = reactExports.useState(null);
  const [pendingLaunchAction, setPendingLaunchAction] = reactExports.useState(
    null
  );
  const [isScreenSharing, setIsScreenSharing] = reactExports.useState(false);
  const [screenShareMode, setScreenShareMode] = reactExports.useState("none");
  const wsRef = reactExports.useRef(null);
  const directSessionRef = reactExports.useRef(null);
  const audioEngineRef = reactExports.useRef(null);
  const webScreenStreamRef = reactExports.useRef(null);
  const webScreenVideoRef = reactExports.useRef(null);
  const webScreenTimerRef = reactExports.useRef(null);
  const nativeScreenStartedByCallRef = reactExports.useRef(false);
  const mountedRef = reactExports.useRef(true);
  const intentionalCloseRef = reactExports.useRef(false);
  const sessionReadyRef = reactExports.useRef(false);
  const isMutedRef = reactExports.useRef(false);
  const connectTimeoutRef = reactExports.useRef(null);
  const toolBannerTimerRef = reactExports.useRef(null);
  const launchActionTimerRef = reactExports.useRef(null);
  const lastMeterUpdateRef = reactExports.useRef(0);
  const lastInputMeterUpdateRef = reactExports.useRef(0);
  const memoryContextRef = reactExports.useRef(memoryContext);
  const webSearchEnabledRef = reactExports.useRef(webSearchEnabled);
  const voiceEngineRef = reactExports.useRef(voiceEngine);
  const onScheduleTimerRef = reactExports.useRef(onScheduleTimer);
  const onOpenSettingsRef = reactExports.useRef(onOpenSettings);
  const onOpenContactsRef = reactExports.useRef(onOpenContacts);
  const onPostDiagnosticToChatRef = reactExports.useRef(onPostDiagnosticToChat);
  const onStatusSnapshotRef = reactExports.useRef(onStatusSnapshot);
  const onRecordLiveTurnRef = reactExports.useRef(onRecordLiveTurn);
  const latestUserUtteranceRef = reactExports.useRef("");
  const latestUserUtteranceAtRef = reactExports.useRef(0);
  const fullTurnUserTranscriptRef = reactExports.useRef("");
  const fullTurnAiTranscriptRef = reactExports.useRef("");
  const webSearchWatchdogTimerRef = reactExports.useRef(null);
  const pendingWebSearchNoticeRef = reactExports.useRef(null);
  const pausedRef = reactExports.useRef(paused);
  const presentationModeRef = reactExports.useRef(presentationMode);
  const resumeTimerRef = reactExports.useRef(null);
  const hasEverStartedRef = reactExports.useRef(false);
  const prevMuteSignalRef = reactExports.useRef(muteToggleSignal);
  const prevInterruptSignalRef = reactExports.useRef(interruptSignal);
  const prevUnlockSignalRef = reactExports.useRef(unlockAudioSignal);
  const speechLoopActiveRef = reactExports.useRef(false);
  const loopRecRef = reactExports.useRef(null);
  const loopRecRunningRef = reactExports.useRef(false);
  const loopTurnInProgressRef = reactExports.useRef(false);
  const loopHistoryRef = reactExports.useRef([]);
  const loopChatAbortRef = reactExports.useRef(null);
  const loopSilenceTimerRef = reactExports.useRef(null);
  const loopRestartTimerRef = reactExports.useRef(null);
  const loopOutputMeterIntervalRef = reactExports.useRef(null);
  const loopInterimTextRef = reactExports.useRef("");
  const loopInterimMetaRef = reactExports.useRef(void 0);
  const activeTurnLowConfidenceRef = reactExports.useRef(false);
  const pendingHighNoiseToolRef = reactExports.useRef(null);
  const liveTurnSeqRef = reactExports.useRef(0);
  const activeAiOutputTextRef = reactExports.useRef("");
  const prevTurnAiAskedCloseConfirmAtRef = reactExports.useRef(0);
  const pendingAppCloseConfirmRef = reactExports.useRef(null);
  const lastInteractionAtRef = reactExports.useRef(0);
  const liveReplyDuckActiveRef = reactExports.useRef(false);
  const liveReplyDuckWatchdogRef = reactExports.useRef(null);
  const liveServerTurnDoneRef = reactExports.useRef(true);
  const latestScreenFrameRef = reactExports.useRef(null);
  const isScreenSharingRef = reactExports.useRef(false);
  const pendingForegroundLiveRestartRef = reactExports.useRef(false);
  const liveHadConnectedRef = reactExports.useRef(false);
  const liveReconnectCountRef = reactExports.useRef(0);
  const liveReconnectTimerRef = reactExports.useRef(null);
  const pendingLiveTextCommandRef = reactExports.useRef(null);
  const startSpeechLoopListeningRef = reactExports.useRef(null);
  const dispatchSpokenTurnRef = reactExports.useRef(null);
  reactExports.useEffect(() => {
    isScreenSharingRef.current = isScreenSharing;
    if (!isScreenSharing) {
      latestScreenFrameRef.current = null;
    }
  }, [isScreenSharing]);
  const pushLiveContextUpdate = reactExports.useCallback(() => {
    if (!sessionReadyRef.current || speechLoopActiveRef.current) return;
    const payload = {
      memoryContext: memoryContextRef.current || "",
      webSearchEnabled: webSearchEnabledRef.current,
      language: getLockedAssistantLanguage(),
      localTime: buildRichLocalTimeContext()
    };
    if (directSessionRef.current) {
      directSessionRef.current.updateContext(payload);
      return;
    }
    const ws = wsRef.current;
    if (ws && ws.readyState === WebSocket.OPEN) {
      try {
        ws.send(JSON.stringify({ type: "context_update", ...payload }));
      } catch {
      }
    }
  }, []);
  reactExports.useEffect(() => {
    memoryContextRef.current = memoryContext;
    webSearchEnabledRef.current = webSearchEnabled;
    pushLiveContextUpdate();
  }, [memoryContext, webSearchEnabled, pushLiveContextUpdate]);
  reactExports.useEffect(() => {
    voiceEngineRef.current = voiceEngine;
  }, [voiceEngine]);
  reactExports.useEffect(() => {
    onStatusSnapshotRef.current = onStatusSnapshot;
    onRecordLiveTurnRef.current = onRecordLiveTurn;
  }, [onStatusSnapshot, onRecordLiveTurn]);
  reactExports.useEffect(() => {
    presentationModeRef.current = presentationMode;
  }, [presentationMode]);
  reactExports.useEffect(() => {
    onScheduleTimerRef.current = onScheduleTimer;
    onOpenSettingsRef.current = onOpenSettings;
    onOpenContactsRef.current = onOpenContacts;
    onPostDiagnosticToChatRef.current = onPostDiagnosticToChat;
  }, [onScheduleTimer, onOpenSettings, onOpenContacts, onPostDiagnosticToChat]);
  const clearWebSearchWatchdog = reactExports.useCallback(() => {
    if (webSearchWatchdogTimerRef.current !== null) {
      window.clearTimeout(webSearchWatchdogTimerRef.current);
      webSearchWatchdogTimerRef.current = null;
    }
    pendingWebSearchNoticeRef.current = null;
  }, []);
  const flushCompletedLiveTurn = reactExports.useCallback(() => {
    var _a;
    const userText = fullTurnUserTranscriptRef.current.trim();
    const aiText = fullTurnAiTranscriptRef.current.trim();
    fullTurnUserTranscriptRef.current = "";
    fullTurnAiTranscriptRef.current = "";
    if (!userText && !aiText) return;
    const mode = presentationModeRef.current === "background" ? "background_voice" : "live_voice";
    (_a = onRecordLiveTurnRef.current) == null ? void 0 : _a.call(onRecordLiveTurnRef, {
      mode,
      userText,
      aiText,
      timestamp: Date.now()
    });
  }, []);
  const armWebSearchDeliveryWatchdog = reactExports.useCallback(
    (report) => {
      clearWebSearchWatchdog();
      pendingWebSearchNoticeRef.current = report;
      webSearchWatchdogTimerRef.current = window.setTimeout(() => {
        webSearchWatchdogTimerRef.current = null;
        const pending = pendingWebSearchNoticeRef.current;
        pendingWebSearchNoticeRef.current = null;
        if (!pending || !mountedRef.current || intentionalCloseRef.current || !sessionReadyRef.current) {
          return;
        }
        const noticeText = pending.status === "web_search_disabled" ? `[URGENT VOICE NOTICE — SPEAK RIGHT NOW]: Tell the user immediately in 1 short sentence in your ACTIVE LOCKED LANGUAGE that the Web Search toggle is currently OFF, so you could not search for "${pending.query}". Ask them to turn Web Search ON if they want you to search.` : !pending.ok ? `[URGENT VOICE NOTICE — SPEAK RIGHT NOW EVEN MID-CONVERSATION]: Your web search for "${pending.query}" FAILED (${pending.error || "search unavailable"}). Politely interject right now in 1 concise sentence in your ACTIVE LOCKED LANGUAGE and tell the user honestly that you could not complete the web search right now.` : `[URGENT VOICE NOTICE — DELIVER SEARCH RESULT NOW]: Your web search for "${pending.query}" finished with this verified answer: "${(pending.answer || "").slice(0, 380)}". Briefly share this result aloud right now in your ACTIVE LOCKED LANGUAGE so the user is not left waiting.`;
        if (directSessionRef.current) {
          directSessionRef.current.sendText(noticeText);
        } else if (wsRef.current && wsRef.current.readyState === WebSocket.OPEN) {
          try {
            wsRef.current.send(JSON.stringify({ text: noticeText }));
          } catch {
          }
        }
      }, 3200);
    },
    [clearWebSearchWatchdog]
  );
  reactExports.useEffect(() => {
    return subscribeAssistantLanguage(() => {
      var _a;
      if (!mountedRef.current || intentionalCloseRef.current) return;
      if (isNativeApp()) {
        void setNativeHandsFreeBackgroundService(
          true,
          "Live Voice Call active — continuous listening",
          !isMutedRef.current && !pausedRef.current,
          true,
          getSpeechRecognitionLocale()
        );
      }
      if (speechLoopActiveRef.current && loopRecRunningRef.current && !loopTurnInProgressRef.current) {
        try {
          (_a = loopRecRef.current) == null ? void 0 : _a.stop();
        } catch {
        }
      }
    });
  }, []);
  const releaseLiveReplyDucking = reactExports.useCallback(() => {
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
  const engageLiveReplyDucking = reactExports.useCallback(() => {
    if (liveReplyDuckWatchdogRef.current !== null) {
      window.clearTimeout(liveReplyDuckWatchdogRef.current);
    }
    liveReplyDuckWatchdogRef.current = window.setTimeout(() => {
      liveReplyDuckWatchdogRef.current = null;
      releaseLiveReplyDucking();
    }, 45e3);
    if (liveReplyDuckActiveRef.current) return;
    liveReplyDuckActiveRef.current = true;
    if (isNativeApp()) {
      void setNativeReplyAudioDucking(true);
    }
  }, [releaseLiveReplyDucking]);
  const setOutputLevelThrottled = reactExports.useCallback((lvl) => {
    var _a;
    if (lvl === 0 && liveServerTurnDoneRef.current && !((_a = audioEngineRef.current) == null ? void 0 : _a.hasActiveOutput())) {
      releaseLiveReplyDucking();
    }
    const now = performance.now();
    if (lvl === 0 || now - lastMeterUpdateRef.current >= 65) {
      lastMeterUpdateRef.current = now;
      if (mountedRef.current) setOutputLevel(lvl);
    }
  }, [releaseLiveReplyDucking]);
  const setInputLevelThrottled = reactExports.useCallback((lvl) => {
    if (presentationModeRef.current === "background") return;
    const now = performance.now();
    if (lvl === 0 || now - lastInputMeterUpdateRef.current >= 65) {
      lastInputMeterUpdateRef.current = now;
      if (mountedRef.current) setInputLevel(lvl);
    }
  }, []);
  const showTransientToolBanner = reactExports.useCallback((text) => {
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
  const pushVideoFrameToLiveSession = reactExports.useCallback((imageBase64) => {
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
      }
    }
  }, []);
  const stopWebScreenShare = reactExports.useCallback(() => {
    if (webScreenTimerRef.current !== null) {
      window.clearInterval(webScreenTimerRef.current);
      webScreenTimerRef.current = null;
    }
    if (webScreenStreamRef.current) {
      webScreenStreamRef.current.getTracks().forEach((t) => {
        try {
          t.stop();
        } catch {
        }
      });
      webScreenStreamRef.current = null;
    }
    if (webScreenVideoRef.current) {
      try {
        webScreenVideoRef.current.srcObject = null;
      } catch {
      }
      webScreenVideoRef.current = null;
    }
  }, []);
  const stopAnyScreenShare = reactExports.useCallback(async () => {
    stopWebScreenShare();
    if (isNativeApp()) {
      nativeScreenStartedByCallRef.current = false;
      await stopNativeScreenShare();
    }
    if (mountedRef.current) {
      setIsScreenSharing(false);
      setScreenShareMode("none");
    }
  }, [stopWebScreenShare]);
  const toggleScreenShare = reactExports.useCallback(async () => {
    var _a;
    haptics.medium();
    if (isScreenSharing) {
      await stopAnyScreenShare();
      showTransientToolBanner("Screen sharing stopped");
      return;
    }
    if (isNativeApp()) {
      const res = await startNativeScreenShare("auto", 1400);
      if (res.success && mountedRef.current) {
        nativeScreenStartedByCallRef.current = true;
        setIsScreenSharing(true);
        setScreenShareMode(
          res.mode === "media_projection" ? "media_projection" : "accessibility"
        );
        showTransientToolBanner("Live Screen Vision active");
        haptics.success();
      } else {
        showTransientToolBanner(res.message || "Enable Screen Control or allow screen capture");
        haptics.error();
      }
      return;
    }
    if (!((_a = navigator.mediaDevices) == null ? void 0 : _a.getDisplayMedia)) {
      showTransientToolBanner("Screen sharing is not supported in this browser");
      haptics.error();
      return;
    }
    try {
      const stream = await navigator.mediaDevices.getDisplayMedia({
        video: { frameRate: { ideal: 2, max: 5 }, width: { ideal: 1280 } },
        audio: false
      });
      if (!mountedRef.current || intentionalCloseRef.current) {
        stream.getTracks().forEach((t) => t.stop());
        return;
      }
      webScreenStreamRef.current = stream;
      const video = document.createElement("video");
      video.srcObject = stream;
      video.muted = true;
      video.playsInline = true;
      webScreenVideoRef.current = video;
      await video.play();
      const canvas = document.createElement("canvas");
      const ctx = canvas.getContext("2d");
      const captureAndSend = () => {
        if (!ctx || !video.videoWidth || !video.videoHeight) return;
        const maxW = 960;
        const scale = Math.min(1, maxW / video.videoWidth);
        canvas.width = Math.max(1, Math.round(video.videoWidth * scale));
        canvas.height = Math.max(1, Math.round(video.videoHeight * scale));
        ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
        const dataUrl = canvas.toDataURL("image/jpeg", 0.72);
        const comma = dataUrl.indexOf(",");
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
            setScreenShareMode("none");
          }
        };
      }
      setIsScreenSharing(true);
      setScreenShareMode("web");
      showTransientToolBanner("Live PC Screen sharing active");
      haptics.success();
      captureAndSend();
      webScreenTimerRef.current = window.setInterval(captureAndSend, 1500);
    } catch {
      stopWebScreenShare();
      showTransientToolBanner("Screen sharing cancelled");
    }
  }, [isScreenSharing, stopAnyScreenShare, showTransientToolBanner, pushVideoFrameToLiveSession, stopWebScreenShare]);
  const executeLiveToolCalls = reactExports.useCallback(
    async (calls) => {
      var _a;
      const responses = [];
      const diagnosticArtifacts = [];
      const acousticTelemetry = (_a = audioEngineRef.current) == null ? void 0 : _a.getAcousticTelemetry();
      const uncertainAudio = Boolean(
        (acousticTelemetry == null ? void 0 : acousticTelemetry.isHighNoise) || activeTurnLowConfidenceRef.current
      );
      const nowMs = Date.now();
      const utteranceText = latestUserUtteranceRef.current.trim();
      const lastUtteranceAt = latestUserUtteranceAtRef.current;
      const userConfirmedNow = isAffirmativeConfirmationUtterance(utteranceText);
      for (const call of calls) {
        const callName = call.name || "unknown_tool";
        const callArgs = call.args || {};
        const label = formatActionDisplayLabel(callName);
        const closeGate = isMandatoryAppCloseToolCall(callName, callArgs);
        if (closeGate.required) {
          const pending = pendingAppCloseConfirmRef.current;
          const isMatchingPending = Boolean(pending) && pending.actionKey === closeGate.actionKey && nowMs - pending.requestedAt <= 3e4;
          const isSubsequentTurn = isMatchingPending && (liveTurnSeqRef.current > pending.turnSeq || lastUtteranceAt > pending.requestedAt);
          if (isMatchingPending && isSubsequentTurn && isNegativeCancelUtterance(utteranceText)) {
            pendingAppCloseConfirmRef.current = null;
            responses.push({
              id: call.id,
              name: callName,
              response: {
                status: "cancelled_by_user",
                result: "The user declined/cancelled closing or clearing apps. Confirm briefly by voice in your ACTIVE LOCKED LANGUAGE that nothing was closed."
              }
            });
            continue;
          }
          const priorAiAskedCloseConfirm = prevTurnAiAskedCloseConfirmAtRef.current > 0 && nowMs - prevTurnAiAskedCloseConfirmAtRef.current <= 3e4;
          const confirmedByVoice = !isNegativeCancelUtterance(utteranceText) && (isSubsequentTurn && (userConfirmedNow || Boolean(callArgs.user_confirmed) && liveTurnSeqRef.current > pending.turnSeq && utteranceText.length === 0) || priorAiAskedCloseConfirm && (userConfirmedNow || Boolean(callArgs.user_confirmed) && utteranceText.length === 0));
          if (!confirmedByVoice) {
            pendingAppCloseConfirmRef.current = {
              actionKey: closeGate.actionKey,
              displayTarget: closeGate.displayTarget,
              requestedAt: nowMs,
              turnSeq: liveTurnSeqRef.current
            };
            prevTurnAiAskedCloseConfirmAtRef.current = 0;
            setPendingLaunchAction(null);
            responses.push({
              id: call.id,
              name: callName,
              response: {
                status: "voice_confirmation_required",
                target: closeGate.displayTarget,
                result: closeGate.isClearAll ? "MANDATORY VOICE-ONLY CONFIRMATION REQUIRED: Do NOT clear recent apps yet and do NOT show or mention any on-screen button. Ask the user ONE brief spoken confirmation question in your ACTIVE LOCKED LANGUAGE (e.g., whether to close all other recent apps while keeping JARVIS running) and wait for their spoken Yes/Haan." : `MANDATORY VOICE-ONLY CONFIRMATION REQUIRED: Do NOT close ${closeGate.displayTarget} yet and do NOT show or mention any on-screen button. Ask the user ONE brief spoken confirmation question in your ACTIVE LOCKED LANGUAGE (e.g., whether to close ${closeGate.displayTarget}) and wait for their spoken Yes/Haan.`
              }
            });
            continue;
          }
          pendingAppCloseConfirmRef.current = null;
          prevTurnAiAskedCloseConfirmAtRef.current = 0;
        }
        if (uncertainAudio && isSensitiveVoiceToolCall(callName, callArgs)) {
          const pendingAsk = pendingHighNoiseToolRef.current;
          const hasFreshUtterance = Boolean(pendingAsk) && pendingAsk.tool === callName && nowMs - pendingAsk.at <= 25e3 && lastUtteranceAt > pendingAsk.at;
          const freshExplicitRepeat = hasFreshUtterance && !activeTurnLowConfidenceRef.current && !isLikelyBackgroundMusicHallucination(utteranceText) && isCoherentVoiceCommand(utteranceText) && utteranceText.toLowerCase() !== pendingAsk.utterance.toLowerCase();
          const confirmedAfterAsk = hasFreshUtterance && (userConfirmedNow || freshExplicitRepeat);
          if (!confirmedAfterAsk) {
            pendingHighNoiseToolRef.current = {
              tool: callName,
              at: nowMs,
              utterance: utteranceText
            };
            showTransientToolBanner("Verifying noisy voice command...");
            responses.push({
              id: call.id,
              name: callName,
              response: {
                status: "high_noise_confirmation_required",
                snr_db: (acousticTelemetry == null ? void 0 : acousticTelemetry.snrDb) ?? null,
                result: "Background noise/music is high or speech clarity is low. Do NOT execute this action yet. Ask the user 1 crisp confirmation sentence in your ACTIVE LOCKED LANGUAGE before proceeding."
              }
            });
            continue;
          }
          pendingHighNoiseToolRef.current = null;
        }
        showTransientToolBanner(`Executing ${label}...`);
        haptics.medium();
        const execResult = await executeAutomationAction(callName, callArgs, {
          onScheduleTimer: (durationSeconds, labelText) => {
            var _a2;
            (_a2 = onScheduleTimerRef.current) == null ? void 0 : _a2.call(onScheduleTimerRef, durationSeconds, labelText);
          },
          onOpenContacts: (query) => {
            var _a2;
            (_a2 = onOpenContactsRef.current) == null ? void 0 : _a2.call(onOpenContactsRef, query);
          },
          webSearchEnabled: webSearchEnabledRef.current,
          userUtterance: latestUserUtteranceRef.current
        });
        if (callName === "web_search" && !speechLoopActiveRef.current) {
          armWebSearchDeliveryWatchdog({
            query: String(callArgs.query || callArgs.q || "").trim() || "your query",
            ok: execResult.ok,
            status: String(execResult.response.status || (execResult.ok ? "success" : "web_search_failed")),
            error: typeof execResult.response.error === "string" ? execResult.response.error : void 0,
            answer: typeof execResult.response.answer === "string" ? execResult.response.answer : void 0
          });
        }
        if (execResult.inlineImageBase64) {
          pushVideoFrameToLiveSession(execResult.inlineImageBase64);
        }
        showTransientToolBanner(`${label}: ${execResult.summary}`);
        const launchAct = execResult.launchAction;
        const isInAppLaunch = (launchAct == null ? void 0 : launchAct.actionType) === "open_settings" || (launchAct == null ? void 0 : launchAct.actionType) === "open_contacts";
        const shouldShowLaunchButton = !closeGate.required && Boolean(launchAct) && (isInAppLaunch || (launchAct == null ? void 0 : launchAct.requiresTap) !== false && (isSafeNativeLaunchUri(launchAct == null ? void 0 : launchAct.uri) || (launchAct == null ? void 0 : launchAct.actionType) === "web_url" && isSafeWebLaunchUrl(launchAct == null ? void 0 : launchAct.uri)));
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
          }, 15e3);
        }
        if (execResult.ok) {
          haptics.success();
        } else {
          haptics.error();
        }
        if (callName === "get_self_diagnostics" || callName === "inspect_own_codebase") {
          diagnosticArtifacts.push({
            toolName: callName,
            args: callArgs,
            response: execResult.response
          });
        }
        responses.push({
          id: call.id,
          name: callName,
          response: {
            ...execResult.response,
            status: execResult.ok ? execResult.response.status || "executed" : execResult.response.status || "failed",
            result: execResult.summary
          },
          ...execResult.inlineImageBase64 ? { inlineImageBase64: execResult.inlineImageBase64 } : {}
        });
      }
      if (diagnosticArtifacts.length > 0 && onPostDiagnosticToChatRef.current) {
        try {
          const fullReport = formatVerifiedDiagnosticReportMarkdown(
            diagnosticArtifacts,
            utteranceText
          );
          onPostDiagnosticToChatRef.current(fullReport, utteranceText || void 0);
        } catch {
        }
      }
      return responses;
    },
    [showTransientToolBanner, pushVideoFrameToLiveSession, armWebSearchDeliveryWatchdog]
  );
  const clearConnectTimeout = reactExports.useCallback(() => {
    if (connectTimeoutRef.current !== null) {
      window.clearTimeout(connectTimeoutRef.current);
      connectTimeoutRef.current = null;
    }
  }, []);
  const clearLoopTimers = reactExports.useCallback(() => {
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
  const stopLoopRecognition = reactExports.useCallback(() => {
    var _a;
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
        (_a = rec.abort) == null ? void 0 : _a.call(rec);
      } catch {
      }
      loopRecRef.current = null;
    }
    loopRecRunningRef.current = false;
  }, []);
  const closeTransportOnly = reactExports.useCallback(() => {
    clearConnectTimeout();
    clearWebSearchWatchdog();
    sessionReadyRef.current = false;
    if (directSessionRef.current) {
      try {
        directSessionRef.current.close();
      } catch {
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
      }
      wsRef.current = null;
    }
  }, [clearConnectTimeout, clearWebSearchWatchdog]);
  const suspendForPause = reactExports.useCallback(() => {
    var _a;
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
    (_a = loopChatAbortRef.current) == null ? void 0 : _a.abort();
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
      void setNativeHandsFreeBackgroundService(false);
    }
    if (mountedRef.current) {
      setInputLevel(0);
      setOutputLevel(0);
      setStatus("paused");
    }
  }, [clearLoopTimers, stopLoopRecognition, closeTransportOnly, releaseLiveReplyDucking]);
  const cleanupAll = reactExports.useCallback(() => {
    var _a;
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
    (_a = loopChatAbortRef.current) == null ? void 0 : _a.abort();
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
    releaseLiveReplyDucking
  ]);
  const runSpokenCommandTurn = reactExports.useCallback(
    async (spokenText, speechMeta, fromNativeBackground = false) => {
      var _a, _b, _c, _d;
      const cleaned = spokenText.trim();
      if (!cleaned || !mountedRef.current || intentionalCloseRef.current || loopTurnInProgressRef.current) {
        return;
      }
      if (!fromNativeBackground && !speechLoopActiveRef.current) {
        return;
      }
      const withinRecentInteraction = Date.now() - lastInteractionAtRef.current <= 2e4;
      const acousticTelemetry = (_a = audioEngineRef.current) == null ? void 0 : _a.getAcousticTelemetry();
      if (!shouldAcceptBackgroundUtterance(cleaned, {
        mediaActive: speechMeta == null ? void 0 : speechMeta.mediaActive,
        isHighNoise: acousticTelemetry == null ? void 0 : acousticTelemetry.isHighNoise,
        confidence: speechMeta == null ? void 0 : speechMeta.confidence,
        hasExplicitConfidence: speechMeta == null ? void 0 : speechMeta.hasExplicitConfidence,
        isLowConfidence: speechMeta == null ? void 0 : speechMeta.isLowConfidence,
        withinRecentInteraction,
        rawTranscript: speechMeta == null ? void 0 : speechMeta.rawTranscript
      })) {
        return;
      }
      lastInteractionAtRef.current = Date.now();
      liveTurnSeqRef.current += 1;
      loopInterimTextRef.current = "";
      loopInterimMetaRef.current = void 0;
      activeTurnLowConfidenceRef.current = Boolean(speechMeta == null ? void 0 : speechMeta.isLowConfidence);
      latestUserUtteranceRef.current = cleaned;
      latestUserUtteranceAtRef.current = Date.now();
      if (isNegativeCancelUtterance(cleaned)) {
        pendingAppCloseConfirmRef.current = null;
      }
      setUserCaption(cleaned);
      setAiCaption("");
      const langCmd = detectLanguageSwitchCommand(cleaned);
      if ((langCmd == null ? void 0 : langCmd.kind) === "switch") {
        setLockedAssistantLanguage(langCmd.language);
      }
      const shouldTagLowConfidence = Boolean(speechMeta == null ? void 0 : speechMeta.isLowConfidence) && !isAffirmativeConfirmationUtterance(cleaned);
      const modelTurnText = shouldTagLowConfidence ? formatAcousticVerifyTag(cleaned, speechMeta) : cleaned;
      if (!speechLoopActiveRef.current && sessionReadyRef.current) {
        const directSession = directSessionRef.current;
        const liveWs = wsRef.current;
        const hasOpenLiveSession = Boolean(directSession) || Boolean(liveWs && liveWs.readyState === WebSocket.OPEN);
        if (hasOpenLiveSession) {
          (_b = audioEngineRef.current) == null ? void 0 : _b.ensureOutputContext();
          if ((_c = audioEngineRef.current) == null ? void 0 : _c.isAudioSuspended()) {
            void audioEngineRef.current.unlockAudio().catch(() => {
            });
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
      if (fromNativeBackground) {
        pendingLiveTextCommandRef.current = modelTurnText;
        if (!audioEngineRef.current) {
          const engine = new LiveAudioEngine();
          engine.ensureOutputContext();
          audioEngineRef.current = engine;
        } else {
          audioEngineRef.current.ensureOutputContext();
          if (audioEngineRef.current.isAudioSuspended()) {
            void audioEngineRef.current.unlockAudio().catch(() => {
            });
          }
        }
        speechLoopActiveRef.current = false;
        liveReconnectCountRef.current = 0;
        const hasPendingConnect = connectTimeoutRef.current !== null || Boolean(wsRef.current && wsRef.current.readyState === WebSocket.CONNECTING);
        if (!hasPendingConnect) {
          openLiveConnection();
        }
        return;
      }
      loopTurnInProgressRef.current = true;
      stopLoopRecognition();
      if (isNativeApp() && document.visibilityState === "hidden") {
        void setNativeHandsFreeBackgroundService(
          true,
          "JARVIS speaking...",
          false,
          true,
          getSpeechRecognitionLocale()
        );
      }
      setInputLevel(0);
      const controller = new AbortController();
      loopChatAbortRef.current = controller;
      const userParts = [{ text: modelTurnText }];
      if (isScreenSharingRef.current && latestScreenFrameRef.current) {
        userParts.push({
          inlineData: {
            mimeType: "image/jpeg",
            data: latestScreenFrameRef.current
          }
        });
      }
      const userTurn = {
        role: "user",
        parts: userParts
      };
      const turnsForCall = [...loopHistoryRef.current.slice(-6), userTurn];
      let replyText = "";
      let detectedToolCalls = [];
      let capturedModelContent = null;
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
        onError: (msg) => showTransientToolBanner(msg)
      });
      const runStreamWithSingleRetry = async (contentsToSend, handlers, canRetry) => {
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
              onToolCall: handlers.onToolCall
            });
            return;
          } catch (err) {
            if (attempt === 0 && !controller.signal.aborted && !intentionalCloseRef.current && mountedRef.current && canRetry()) {
              await new Promise((resolve) => {
                const timer = window.setTimeout(resolve, 450);
                controller.signal.addEventListener(
                  "abort",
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
            }
          },
          () => replyText.trim().length === 0 && detectedToolCalls.length === 0
        );
        if (!mountedRef.current || intentionalCloseRef.current || controller.signal.aborted) {
          streamingSpeech.cancel();
          return;
        }
        if (detectedToolCalls.length > 0) {
          const functionResponses = await executeLiveToolCalls(detectedToolCalls);
          const modelCallParts = [];
          if (replyText.trim()) {
            modelCallParts.push({ text: replyText.trim() });
          }
          for (const call of detectedToolCalls) {
            modelCallParts.push({
              functionCall: {
                id: call.id,
                name: call.name,
                args: call.args || {}
              }
            });
          }
          const assistantTurnForFollowUp = capturedModelContent || {
            role: "model",
            parts: modelCallParts
          };
          const functionResponseParts = [];
          for (const fr of functionResponses) {
            functionResponseParts.push({
              functionResponse: {
                id: fr.id,
                name: fr.name,
                response: fr.response
              }
            });
            if (fr.inlineImageBase64) {
              functionResponseParts.push({
                inlineData: {
                  mimeType: "image/jpeg",
                  data: fr.inlineImageBase64
                }
              });
            }
          }
          const followUpContents = [
            ...turnsForCall,
            assistantTurnForFollowUp,
            { role: "user", parts: functionResponseParts }
          ];
          const replyLenBeforeFollowUp = replyText.length;
          let needsFollowUpSpacer = replyText.trim().length > 0 && !/\s$/.test(replyText);
          await runStreamWithSingleRetry(
            followUpContents,
            {
              onDelta: (chunk) => {
                if (!mountedRef.current || intentionalCloseRef.current) return;
                if (needsFollowUpSpacer && chunk && !/^\s/.test(chunk)) {
                  replyText += " ";
                }
                needsFollowUpSpacer = false;
                replyText += chunk;
                setAiCaption(replyText.slice(-260));
                streamingSpeech.pushStreamingText(replyText);
              }
            },
            () => replyText.length === replyLenBeforeFollowUp
          );
          if (!replyText.trim() && functionResponses.length > 0) {
            replyText = `Done sir, ${String(functionResponses[0].response.result || "action completed")}.`;
            setAiCaption(replyText);
            streamingSpeech.pushStreamingText(replyText);
          }
        }
        if (replyText.trim()) {
          loopHistoryRef.current = [
            ...turnsForCall,
            { role: "model", parts: [{ text: replyText.trim() }] }
          ];
          (_d = onRecordLiveTurnRef.current) == null ? void 0 : _d.call(onRecordLiveTurnRef, {
            mode: presentationModeRef.current === "background" ? "background_voice" : "live_voice",
            userText: spokenText.trim(),
            aiText: replyText.trim(),
            timestamp: Date.now()
          });
          await streamingSpeech.finalizeAndAwait(replyText);
        } else {
          streamingSpeech.cancel();
        }
      } catch {
        streamingSpeech.cancel();
        if (mountedRef.current && !intentionalCloseRef.current && !controller.signal.aborted) {
          const lang = getLockedAssistantLanguage();
          const briefErrorAlert = lang === "english" ? "Sorry sir, connection issue prevented that command. Please try again." : lang === "benglish" ? "Sorry sir, network issue er jonno command ta complete holo na." : "Sorry sir, network issue ki wajah se command complete nahi ho paya.";
          setAiCaption(briefErrorAlert);
          if (isNativeApp() && document.visibilityState === "hidden") {
            void setNativeHandsFreeBackgroundService(
              true,
              "Connection issue — say your command again",
              false,
              true,
              getSpeechRecognitionLocale()
            );
          }
          try {
            await speakReply(briefErrorAlert, voiceEngineRef.current, {
              onError: (msg) => showTransientToolBanner(msg)
            });
          } catch {
          }
        }
      } finally {
        stopMeter();
        if (loopChatAbortRef.current === controller) {
          loopChatAbortRef.current = null;
        }
        activeTurnLowConfidenceRef.current = false;
        latestUserUtteranceRef.current = "";
        latestUserUtteranceAtRef.current = 0;
        loopTurnInProgressRef.current = false;
        if (mountedRef.current && !intentionalCloseRef.current && !isMutedRef.current && !pausedRef.current) {
          setUserCaption("");
          if (isNativeApp() && document.visibilityState === "hidden") {
            void setNativeHandsFreeBackgroundService(
              true,
              "All-Time Listening active — no wake word needed",
              true,
              true,
              getSpeechRecognitionLocale()
            );
          } else if (speechLoopActiveRef.current) {
            loopRestartTimerRef.current = window.setTimeout(() => {
              var _a2;
              (_a2 = startSpeechLoopListeningRef.current) == null ? void 0 : _a2.call(startSpeechLoopListeningRef);
            }, 180);
          }
        }
      }
    },
    [stopLoopRecognition, executeLiveToolCalls, pushVideoFrameToLiveSession]
  );
  dispatchSpokenTurnRef.current = runSpokenCommandTurn;
  const startSpeechLoopListening = reactExports.useCallback(() => {
    if (!mountedRef.current || intentionalCloseRef.current || !speechLoopActiveRef.current || isMutedRef.current || loopTurnInProgressRef.current) {
      return;
    }
    if (isNativeApp() && document.visibilityState === "hidden") {
      stopLoopRecognition();
      void setNativeAudioFocusAndCommMode({ active: false });
      void setNativeHandsFreeBackgroundService(
        true,
        "All-Time Listening active — no wake word needed",
        true,
        true,
        getSpeechRecognitionLocale()
      );
      return;
    }
    const SpeechRec = getSpeechRecognitionCtor();
    if (!SpeechRec) return;
    stopLoopRecognition();
    loopInterimTextRef.current = "";
    loopInterimMetaRef.current = void 0;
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
    rec.onresult = (event) => {
      if (!mountedRef.current || isMutedRef.current || loopTurnInProgressRef.current) return;
      let interim = "";
      let finalChunk = "";
      let latestMeta;
      for (let i = event.resultIndex; i < event.results.length; i += 1) {
        const res = event.results[i];
        const selection = selectBestSpeechTranscript(res);
        if (!selection.transcript) continue;
        const normalizedChunk = transliterateIndicTranscriptToRoman(selection.transcript);
        if (!normalizedChunk) continue;
        if (res.isFinal) {
          if (selection.isLikelyNoisePhantom) continue;
          finalChunk += (finalChunk ? " " : "") + normalizedChunk;
          latestMeta = {
            confidence: selection.confidence,
            hasExplicitConfidence: selection.hasExplicitConfidence,
            isLowConfidence: selection.isLowConfidence
          };
        } else {
          interim += (interim ? " " : "") + normalizedChunk;
          if (!finalChunk) {
            latestMeta = {
              confidence: selection.confidence,
              hasExplicitConfidence: selection.hasExplicitConfidence,
              isLowConfidence: selection.isLowConfidence
            };
          }
        }
      }
      const activeText = (finalChunk || interim).trim();
      if (activeText) {
        loopInterimTextRef.current = activeText;
        loopInterimMetaRef.current = latestMeta;
        setUserCaption(activeText.slice(-180));
        setInputLevel(0.25 + Math.min(0.65, activeText.length % 12 * 0.05));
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
    rec.onerror = (event) => {
      loopRecRunningRef.current = false;
      if (mountedRef.current) setInputLevel(0);
      const errCode = typeof (event == null ? void 0 : event.error) === "string" ? event.error : "";
      if (errCode && errCode !== "no-speech" && errCode !== "aborted") {
        recordDiagnosticEvent({
          category: errCode === "not-allowed" || errCode === "audio-capture" ? "audio_mic_error" : "speech_error",
          source: "LiveVoiceMode.speechLoop",
          message: `Live speech loop recognition error: ${errCode}`
        });
      }
      if (isNativeApp() && document.visibilityState === "hidden" && !isMutedRef.current && !pausedRef.current) {
        void setNativeHandsFreeBackgroundService(
          true,
          "All-Time Listening active — no wake word needed",
          true,
          true,
          getSpeechRecognitionLocale()
        );
        return;
      }
      if (autoStartedFromUrl && (event == null ? void 0 : event.error) && (event.error === "not-allowed" || event.error === "aborted")) {
        setNeedsGestureOverlay(true);
      }
    };
    rec.onend = () => {
      loopRecRunningRef.current = false;
      if (mountedRef.current) setInputLevel(0);
      if (!mountedRef.current || intentionalCloseRef.current || !speechLoopActiveRef.current || isMutedRef.current || loopTurnInProgressRef.current) {
        return;
      }
      const pending = loopInterimTextRef.current.trim();
      const pendingMeta = loopInterimMetaRef.current;
      if (pending) {
        void runSpokenCommandTurn(pending, pendingMeta, false);
        return;
      }
      if (isNativeApp() && document.visibilityState === "hidden") {
        void setNativeHandsFreeBackgroundService(
          true,
          "All-Time Listening active — no wake word needed",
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
      if (isNativeApp() && document.visibilityState === "hidden") {
        void setNativeHandsFreeBackgroundService(
          true,
          "All-Time Listening active — no wake word needed",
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
  const activateSpeechLoopFallback = reactExports.useCallback(
    (fallbackNotice) => {
      if (!mountedRef.current || intentionalCloseRef.current) return;
      if (speechLoopActiveRef.current) return;
      closeTransportOnly();
      if (audioEngineRef.current) {
        audioEngineRef.current.dispose();
        audioEngineRef.current = null;
      }
      const SpeechRec = getSpeechRecognitionCtor();
      if (!SpeechRec && !isNativeApp()) {
        const msg = fallbackNotice || "Live Voice API is unavailable and SpeechRecognition is not supported in this browser.";
        recordDiagnosticEvent({
          category: "speech_error",
          source: "LiveVoiceMode.fallback",
          message: msg
        });
        setStatus("error");
        setErrorMsg(msg);
        haptics.error();
        return;
      }
      if (isNativeApp() && typeof document !== "undefined" && document.visibilityState === "hidden") {
        pendingForegroundLiveRestartRef.current = true;
      }
      speechLoopActiveRef.current = true;
      sessionReadyRef.current = true;
      setTransportMode("speech_loop");
      setStatus("connected");
      setErrorMsg(null);
      if (typeof document === "undefined" || document.visibilityState === "visible") {
        haptics.success();
      }
      window.setTimeout(() => {
        startSpeechLoopListening();
      }, 150);
    },
    [closeTransportOnly, startSpeechLoopListening]
  );
  const openLiveConnection = reactExports.useCallback(() => {
    closeTransportOnly();
    if (liveReconnectTimerRef.current !== null) {
      window.clearTimeout(liveReconnectTimerRef.current);
      liveReconnectTimerRef.current = null;
    }
    if (!mountedRef.current || intentionalCloseRef.current) return;
    setStatus("connecting");
    setErrorMsg(null);
    const handleLiveDropOrError = (reason) => {
      if (!mountedRef.current || intentionalCloseRef.current || speechLoopActiveRef.current) {
        return;
      }
      const lower = (reason || "").toLowerCase();
      const isFatalAuth = lower.includes("api_key_invalid") || lower.includes("api key") || lower.includes("permission_denied") || lower.includes("403") || lower.includes("unauthorized");
      if (!isFatalAuth && (liveHadConnectedRef.current || isNativeApp()) && liveReconnectCountRef.current < 15 && audioEngineRef.current) {
        liveReconnectCountRef.current += 1;
        const delayMs = Math.min(4e3, 650 + liveReconnectCountRef.current * 400);
        closeTransportOnly();
        setStatus("reconnecting");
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
    if (savedApiKey) {
      connectTimeoutRef.current = window.setTimeout(() => {
        connectTimeoutRef.current = null;
        if (!sessionReadyRef.current) {
          handleLiveDropOrError("Live connection timed out");
        }
      }, 6500);
      void connectDirectLiveSession({
        apiKey: savedApiKey,
        mode: "voice",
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
            setTransportMode("live_api");
            setStatus("connected");
            setErrorMsg(null);
            if (presentationModeRef.current !== "background") {
              haptics.success();
            }
          },
          onAudio: (data) => {
            var _a, _b;
            if (!mountedRef.current) return;
            clearWebSearchWatchdog();
            liveServerTurnDoneRef.current = false;
            engageLiveReplyDucking();
            if ((_a = audioEngineRef.current) == null ? void 0 : _a.isAudioSuspended()) {
              setNeedsGestureOverlay(true);
            }
            (_b = audioEngineRef.current) == null ? void 0 : _b.enqueueOutputChunk(data, setOutputLevelThrottled);
          },
          onInterrupted: () => {
            var _a;
            if (!mountedRef.current) return;
            liveServerTurnDoneRef.current = true;
            releaseLiveReplyDucking();
            (_a = audioEngineRef.current) == null ? void 0 : _a.interrupt();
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
                if ((detected == null ? void 0 : detected.kind) === "switch") {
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
            var _a;
            liveServerTurnDoneRef.current = true;
            liveTurnSeqRef.current += 1;
            const spokenOut = activeAiOutputTextRef.current.trim();
            activeAiOutputTextRef.current = "";
            flushCompletedLiveTurn();
            if (spokenOut && /\b(?:close|clear|band\s+kar|bondho|confirm|recent\s+app|background\s+app)\b/i.test(spokenOut) && /(?:\?|\bkya\s+main\b|\bshould\s+i\b|\bshall\s+i\b|\bconfirm\b|\bki\s+ami\b)/i.test(spokenOut)) {
              prevTurnAiAskedCloseConfirmAtRef.current = Date.now();
            }
            if (!((_a = audioEngineRef.current) == null ? void 0 : _a.hasActiveOutput())) {
              releaseLiveReplyDucking();
            }
            latestUserUtteranceRef.current = "";
            latestUserUtteranceAtRef.current = 0;
            activeTurnLowConfidenceRef.current = false;
            if (mountedRef.current) setUserCaption("");
          },
          onToolCall: (calls) => {
            if (!mountedRef.current || intentionalCloseRef.current) return;
            void executeLiveToolCalls(calls).then((functionResponses) => {
              var _a;
              if (!mountedRef.current || intentionalCloseRef.current) return;
              (_a = directSessionRef.current) == null ? void 0 : _a.sendToolResponse(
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
          }
        }
      }).then((controller) => {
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
      }).catch((err) => {
        if (!mountedRef.current || intentionalCloseRef.current) return;
        clearConnectTimeout();
        handleLiveDropOrError(err instanceof Error ? err.message : void 0);
      });
      return;
    }
    const memParam = (latestMemoryContext == null ? void 0 : latestMemoryContext.trim()) ? `&memory=${encodeURIComponent(latestMemoryContext.trim().slice(0, 1800))}` : "";
    const langParam = `&lang=${encodeURIComponent(lockedLanguage)}`;
    const searchParam = `&search=${webSearchEnabledRef.current ? "1" : "0"}`;
    const timeParam = `&localTime=${encodeURIComponent(buildRichLocalTimeContext())}`;
    const keyParam = savedApiKey ? `&key=${encodeURIComponent(savedApiKey)}` : "";
    let ws;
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
      var _a, _b, _c, _d, _e;
      if (!mountedRef.current || speechLoopActiveRef.current) return;
      try {
        const msg = JSON.parse(event.data);
        if (msg.type === "connected") {
          clearConnectTimeout();
          liveHadConnectedRef.current = true;
          liveReconnectCountRef.current = 0;
          sessionReadyRef.current = true;
          setTransportMode("live_api");
          setStatus("connected");
          setErrorMsg(null);
          if (presentationModeRef.current !== "background") {
            haptics.success();
          }
          if (ws.readyState === WebSocket.OPEN && (((_a = memoryContextRef.current) == null ? void 0 : _a.length) || 0) > 1800) {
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
        } else if (msg.type === "audio" && msg.data) {
          clearWebSearchWatchdog();
          liveServerTurnDoneRef.current = false;
          engageLiveReplyDucking();
          if ((_b = audioEngineRef.current) == null ? void 0 : _b.isAudioSuspended()) {
            setNeedsGestureOverlay(true);
          }
          (_c = audioEngineRef.current) == null ? void 0 : _c.enqueueOutputChunk(msg.data, setOutputLevelThrottled);
        } else if (msg.type === "interrupted") {
          liveServerTurnDoneRef.current = true;
          releaseLiveReplyDucking();
          (_d = audioEngineRef.current) == null ? void 0 : _d.interrupt();
          setOutputLevel(0);
          flushCompletedLiveTurn();
        } else if (msg.type === "input_transcript" && msg.text) {
          latestUserUtteranceAtRef.current = Date.now();
          fullTurnUserTranscriptRef.current = `${fullTurnUserTranscriptRef.current}${msg.text}`.slice(-500);
          setUserCaption((prev) => {
            const next = `${prev}${msg.text}`.slice(-180);
            latestUserUtteranceRef.current = next;
            const detected = detectLanguageSwitchCommand(next);
            if ((detected == null ? void 0 : detected.kind) === "switch") {
              setLockedAssistantLanguage(detected.language);
            }
            return next;
          });
        } else if (msg.type === "output_transcript" && msg.text) {
          clearWebSearchWatchdog();
          activeAiOutputTextRef.current = `${activeAiOutputTextRef.current}${msg.text}`.slice(-320);
          fullTurnAiTranscriptRef.current = `${fullTurnAiTranscriptRef.current}${msg.text}`.slice(-600);
          setAiCaption((prev) => `${prev}${msg.text}`.slice(-240));
        } else if (msg.type === "turn_complete") {
          liveServerTurnDoneRef.current = true;
          liveTurnSeqRef.current += 1;
          const spokenOut = activeAiOutputTextRef.current.trim();
          activeAiOutputTextRef.current = "";
          flushCompletedLiveTurn();
          if (spokenOut && /\b(?:close|clear|band\s+kar|bondho|confirm|recent\s+app|background\s+app)\b/i.test(spokenOut) && /(?:\?|\bkya\s+main\b|\bshould\s+i\b|\bshall\s+i\b|\bconfirm\b|\bki\s+ami\b)/i.test(spokenOut)) {
            prevTurnAiAskedCloseConfirmAtRef.current = Date.now();
          }
          if (!((_e = audioEngineRef.current) == null ? void 0 : _e.hasActiveOutput())) {
            releaseLiveReplyDucking();
          }
          latestUserUtteranceRef.current = "";
          latestUserUtteranceAtRef.current = 0;
          activeTurnLowConfidenceRef.current = false;
          setUserCaption("");
        } else if (msg.type === "tool_call" && Array.isArray(msg.calls)) {
          void executeLiveToolCalls(msg.calls).then((functionResponses) => {
            if (!mountedRef.current || intentionalCloseRef.current) return;
            if (ws.readyState === WebSocket.OPEN) {
              ws.send(
                JSON.stringify({
                  type: "tool_response",
                  functionResponses: functionResponses.map(({ id, name, response }) => ({
                    id,
                    name,
                    response
                  }))
                })
              );
            }
          });
        } else if (msg.type === "error" || msg.type === "closed") {
          clearConnectTimeout();
          handleLiveDropOrError(msg.message);
        }
      } catch {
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
    setOutputLevelThrottled
  ]);
  const startSession = reactExports.useCallback(async () => {
    var _a;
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
    setStatus("connecting");
    setTransportMode("live_api");
    setErrorMsg(null);
    setElapsedSeconds(0);
    setUserCaption("");
    setAiCaption("");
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
        "Live Voice Call active — continuous listening",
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
      if (err instanceof DOMException && err.name === "NotAllowedError") {
        (_a = audioEngineRef.current) == null ? void 0 : _a.dispose();
        audioEngineRef.current = null;
        if (autoStartedFromUrl || presentationModeRef.current === "background") {
          setNeedsGestureOverlay(true);
          return;
        }
        cleanupAll();
        recordDiagnosticEvent({
          category: "audio_mic_error",
          source: "LiveVoiceMode.startSession",
          message: "Microphone access was denied (NotAllowedError) during Live Voice call."
        });
        setStatus("error");
        setErrorMsg("Microphone access was denied. Allow mic permission to start a voice call.");
        haptics.error();
        return;
      }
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
    setInputLevelThrottled
  ]);
  const handleOneTapAutoplayUnlock = reactExports.useCallback(async () => {
    if (presentationModeRef.current !== "background") {
      haptics.medium();
      playWakeAcknowledgementTone();
    }
    setNeedsGestureOverlay(false);
    if (audioEngineRef.current) {
      const unlocked = await audioEngineRef.current.unlockAudio();
      if (unlocked && (sessionReadyRef.current || status === "connecting")) {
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
  reactExports.useEffect(() => {
    mountedRef.current = true;
    void setNativeHandsFreeBackgroundService(
      true,
      "Live Voice Call active — continuous listening",
      !isMutedRef.current && !pausedRef.current,
      true,
      getSpeechRecognitionLocale()
    );
    if (!pausedRef.current) {
      hasEverStartedRef.current = true;
      void startSession();
    }
    let visibilityRecoveryTimer = null;
    const handleVisibilityChange = () => {
      var _a;
      if (intentionalCloseRef.current) return;
      if (document.visibilityState === "hidden") {
        if (visibilityRecoveryTimer !== null) {
          window.clearTimeout(visibilityRecoveryTimer);
          visibilityRecoveryTimer = null;
        }
        if (isNativeApp() && !pausedRef.current) {
          stopLoopRecognition();
          void setNativeAudioFocusAndCommMode({ active: false });
          void setNativeHandsFreeBackgroundService(
            true,
            "Live Voice Call active — continuous listening",
            !isMutedRef.current,
            true,
            getSpeechRecognitionLocale()
          );
        }
        return;
      }
      if (document.visibilityState !== "visible" || pausedRef.current) return;
      if (isNativeApp()) {
        void setNativeHandsFreeBackgroundService(
          true,
          "Live Voice Call active — continuous listening",
          !isMutedRef.current,
          true,
          getSpeechRecognitionLocale()
        );
      }
      if ((_a = audioEngineRef.current) == null ? void 0 : _a.isAudioSuspended()) {
        void audioEngineRef.current.unlockAudio().catch(() => {
        });
      }
      if (visibilityRecoveryTimer !== null) {
        window.clearTimeout(visibilityRecoveryTimer);
      }
      visibilityRecoveryTimer = window.setTimeout(() => {
        visibilityRecoveryTimer = null;
        if (!mountedRef.current || intentionalCloseRef.current || pausedRef.current || document.visibilityState !== "visible") {
          return;
        }
        if (pendingForegroundLiveRestartRef.current) {
          pendingForegroundLiveRestartRef.current = false;
          void startSession();
          return;
        }
        if (!isNativeApp()) {
          if (speechLoopActiveRef.current && !isMutedRef.current && !loopTurnInProgressRef.current && !loopRecRunningRef.current) {
            startSpeechLoopListening();
          } else if (!speechLoopActiveRef.current && audioEngineRef.current && !isMutedRef.current) {
            if (audioEngineRef.current.hasMicCallback()) {
              void audioEngineRef.current.resumeMicCapture().catch(() => {
              });
            }
          }
        }
      }, 220);
    };
    const unsubNativeAudio = subscribeNativeAudioStream((event) => {
      var _a;
      if (!mountedRef.current || intentionalCloseRef.current || pausedRef.current || isMutedRef.current || speechLoopActiveRef.current) {
        return;
      }
      (_a = audioEngineRef.current) == null ? void 0 : _a.ingestExternalPcm16Chunk(
        event.audioBase64,
        event.rms,
        event.activeSpeech
      );
    });
    const unsubNativeCommands = subscribeNativeBackgroundCommands((commandText, meta) => {
      if (!mountedRef.current || intentionalCloseRef.current || pausedRef.current || isMutedRef.current) {
        return;
      }
      const speechMeta = meta ? {
        confidence: meta.confidence,
        hasExplicitConfidence: meta.hasExplicitConfidence,
        isLowConfidence: meta.isLowConfidence,
        mediaActive: meta.mediaActive,
        rawTranscript: meta.rawTranscript
      } : void 0;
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
      setScreenShareMode(active ? event.mode : "none");
      if (!active) {
        latestScreenFrameRef.current = null;
      }
    });
    if (isNativeApp() && getAutoScreenVisionEnabled()) {
      void checkNativeAccessibilityEnabled().then((accOn) => {
        if (!accOn || !mountedRef.current || intentionalCloseRef.current) return;
        void startNativeScreenShare("accessibility", 1600).then((res) => {
          if (res.success && mountedRef.current) {
            nativeScreenStartedByCallRef.current = true;
            setIsScreenSharing(true);
            setScreenShareMode("accessibility");
          }
        });
      });
    }
    document.addEventListener("visibilitychange", handleVisibilityChange);
    window.addEventListener("pageshow", handleVisibilityChange);
    window.addEventListener("focus", handleVisibilityChange);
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
      document.removeEventListener("visibilitychange", handleVisibilityChange);
      window.removeEventListener("pageshow", handleVisibilityChange);
      window.removeEventListener("focus", handleVisibilityChange);
      cleanupAll();
      void setNativeHandsFreeBackgroundService(false);
    };
  }, [
    startSession,
    cleanupAll,
    stopLoopRecognition,
    startSpeechLoopListening,
    runSpokenCommandTurn,
    pushVideoFrameToLiveSession
  ]);
  reactExports.useEffect(() => {
    if (!isNativeApp()) return;
    void setNativeAudioFocusAndCommMode({ active: false });
  }, [presentationMode, paused, isMuted, transportMode]);
  reactExports.useEffect(() => {
    const wasPaused = pausedRef.current;
    pausedRef.current = paused;
    if (paused) {
      if (!wasPaused || status !== "paused") {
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
  reactExports.useEffect(() => {
    if (presentationMode !== "background" || !needsGestureOverlay || paused) return;
    const onFirstGesture = () => {
      void handleOneTapAutoplayUnlock();
    };
    window.addEventListener("pointerdown", onFirstGesture, { capture: true, once: true, passive: true });
    window.addEventListener("keydown", onFirstGesture, { capture: true, once: true });
    return () => {
      window.removeEventListener("pointerdown", onFirstGesture, { capture: true });
      window.removeEventListener("keydown", onFirstGesture, { capture: true });
    };
  }, [presentationMode, needsGestureOverlay, paused, handleOneTapAutoplayUnlock]);
  const isAiSpeaking = outputLevel > 0.04;
  reactExports.useEffect(() => {
    var _a;
    (_a = onStatusSnapshotRef.current) == null ? void 0 : _a.call(onStatusSnapshotRef, {
      status: paused ? "paused" : status,
      transportMode,
      isMuted,
      isListening: !paused && status === "connected" && !isMuted && !isAiSpeaking,
      isSpeaking: !paused && status === "connected" && isAiSpeaking,
      userCaption,
      aiCaption,
      toolStatusBanner,
      needsAudioUnlock: needsGestureOverlay,
      errorMsg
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
    errorMsg
  ]);
  reactExports.useEffect(() => {
    if (status !== "connected" || presentationMode === "background") return;
    const interval = window.setInterval(() => {
      setElapsedSeconds((s) => s + 1);
    }, 1e3);
    return () => window.clearInterval(interval);
  }, [status, presentationMode]);
  const handleInterruptOrOrbTap = reactExports.useCallback(() => {
    var _a;
    if (speechLoopActiveRef.current) {
      if (loopTurnInProgressRef.current) {
        haptics.light();
        (_a = loopChatAbortRef.current) == null ? void 0 : _a.abort();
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
  const toggleMute = reactExports.useCallback(() => {
    var _a;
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
            "Live Voice muted",
            false,
            true,
            getSpeechRecognitionLocale()
          );
        }
      } else if (!loopTurnInProgressRef.current) {
        startSpeechLoopListening();
      }
    } else {
      (_a = audioEngineRef.current) == null ? void 0 : _a.setMuted(next);
      if (next) {
        setInputLevel(0);
        if (isNativeApp()) {
          void setNativeHandsFreeBackgroundService(
            true,
            "Live Voice muted",
            false,
            true,
            getSpeechRecognitionLocale()
          );
        }
      } else if (isNativeApp() && !pausedRef.current) {
        void setNativeHandsFreeBackgroundService(
          true,
          "Live Voice Call active — continuous listening",
          true,
          true,
          getSpeechRecognitionLocale()
        );
      }
    }
  }, [stopLoopRecognition, startSpeechLoopListening]);
  reactExports.useEffect(() => {
    if (muteToggleSignal !== prevMuteSignalRef.current) {
      prevMuteSignalRef.current = muteToggleSignal;
      toggleMute();
    }
  }, [muteToggleSignal, toggleMute]);
  reactExports.useEffect(() => {
    if (interruptSignal !== prevInterruptSignalRef.current) {
      prevInterruptSignalRef.current = interruptSignal;
      handleInterruptOrOrbTap();
    }
  }, [interruptSignal, handleInterruptOrOrbTap]);
  reactExports.useEffect(() => {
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
  const formatDuration = (total) => {
    const mins = Math.floor(total / 60);
    const secs = total % 60;
    return `${String(mins).padStart(2, "0")}:${String(secs).padStart(2, "0")}`;
  };
  const activeLevel = Math.max(inputLevel, outputLevel);
  const bars = [0.42, 0.72, 1, 0.84, 0.56, 0.92, 0.68, 0.44];
  const statusText = status === "connecting" ? "Connecting live voice..." : status === "reconnecting" ? "Reconnecting automatically..." : isMuted ? "Microphone muted" : isAiSpeaking ? transportMode === "speech_loop" ? "JARVIS is speaking · Tap orb to interrupt" : "JARVIS is speaking" : transportMode === "speech_loop" ? "Listening · Continuous Voice Loop" : "Listening";
  if (presentationMode === "background") {
    return null;
  }
  const isInlineStage = presentationMode === "inline";
  return /* @__PURE__ */ jsxRuntimeExports.jsxs(
    motion.div,
    {
      initial: { opacity: 0, scale: 0.975 },
      animate: { opacity: 1, scale: 1 },
      exit: { opacity: 0, scale: 0.98 },
      transition: { duration: 0.28, ease: EASE_OUT_EXPO },
      className: isInlineStage ? "relative h-full w-full cotton-canvas text-[#1F1B18] dark:text-[#F4EEE6] flex flex-col justify-between overflow-hidden" : "fixed inset-0 z-[100] cotton-canvas text-[#1F1B18] dark:text-[#F4EEE6] flex flex-col justify-between pt-safe pb-safe",
      children: [
        /* @__PURE__ */ jsxRuntimeExports.jsxs("header", { className: "px-5 pt-4 pb-3 flex items-center justify-between", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-9 h-9 rounded-2xl clay-card flex items-center justify-center text-[#C94B30] dark:text-[#F07A5B]", children: /* @__PURE__ */ jsxRuntimeExports.jsx(JarvisMark, { size: 18 }) }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "font-display font-semibold text-base tracking-tight text-[#1F1B18] dark:text-[#F4EEE6]", children: "JARVIS" })
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2", children: [
            isScreenSharing && /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "px-2.5 py-1 rounded-xl bg-[#EAF5F2] dark:bg-[#192F2B] border border-[#A6D3C9] dark:border-[#2F5E56] text-[11px] font-semibold text-[#1E5950] dark:text-[#63BEB9] flex items-center gap-1.5", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "w-1.5 h-1.5 rounded-full bg-[#2C6E63] dark:bg-[#63BEB9] animate-pulse" }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: screenShareMode === "web" ? "PC Screen" : "Screen Vision" })
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-xs font-mono tabular-nums font-medium text-[#6B6259] dark:text-[#A89C8E]", children: status === "connected" ? formatDuration(elapsedSeconds) : status === "reconnecting" ? "Reconnecting" : status === "connecting" ? "Connecting" : "Paused" }),
            /* @__PURE__ */ jsxRuntimeExports.jsx(
              motion.button,
              {
                type: "button",
                whileTap: { scale: 0.93 },
                transition: SPRING_SNAPPY,
                onClick: () => {
                  haptics.light();
                  setShowCaptions((v) => !v);
                },
                "aria-label": "Toggle live captions",
                className: `min-h-[44px] min-w-[44px] rounded-2xl flex items-center justify-center ${showCaptions ? "clay-btn-teal" : "clay-btn-soft text-[#6B6259] dark:text-[#A89C8E]"}`,
                children: /* @__PURE__ */ jsxRuntimeExports.jsx(Captions, { size: 18 })
              }
            ),
            /* @__PURE__ */ jsxRuntimeExports.jsx(
              motion.button,
              {
                type: "button",
                whileTap: { scale: 0.93 },
                transition: SPRING_SNAPPY,
                onClick: handleMinimizeToBackground,
                "aria-label": "Keep live voice running in background",
                className: "min-h-[44px] min-w-[44px] rounded-2xl clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center",
                children: /* @__PURE__ */ jsxRuntimeExports.jsx(ChevronDown, { size: 20 })
              }
            )
          ] })
        ] }),
        /* @__PURE__ */ jsxRuntimeExports.jsxs(
          "main",
          {
            className: isInlineStage ? "flex-1 flex flex-col lg:grid lg:grid-cols-[1.35fr_1fr] items-center justify-center gap-8 px-6 max-w-5xl mx-auto w-full overflow-y-auto" : "flex-1 flex flex-col items-center justify-center px-6",
            children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { mode: "wait", children: status === "error" ? /* @__PURE__ */ jsxRuntimeExports.jsxs(
                motion.div,
                {
                  initial: { opacity: 0, y: 12, scale: 0.96 },
                  animate: { opacity: 1, y: 0, scale: 1 },
                  exit: { opacity: 0, y: -8, scale: 0.96 },
                  transition: { duration: 0.26, ease: EASE_OUT_EXPO },
                  className: "max-w-xs w-full rounded-3xl clay-card p-6 text-center space-y-4",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-base font-display font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Voice call unavailable" }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm text-[#6B6259] dark:text-[#A89C8E] leading-relaxed", children: errorMsg }),
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex gap-2.5 pt-1", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(
                        "button",
                        {
                          type: "button",
                          onClick: handleEndCall,
                          className: "flex-1 min-h-[46px] rounded-2xl clay-btn-soft text-sm font-medium text-[#1F1B18] dark:text-[#F4EEE6]",
                          children: "Close"
                        }
                      ),
                      /* @__PURE__ */ jsxRuntimeExports.jsxs(
                        "button",
                        {
                          type: "button",
                          onClick: () => {
                            haptics.medium();
                            void startSession();
                          },
                          className: "flex-1 min-h-[46px] rounded-2xl clay-btn-primary text-sm font-semibold flex items-center justify-center gap-1.5",
                          children: [
                            /* @__PURE__ */ jsxRuntimeExports.jsx(RotateCcw, { size: 15 }),
                            "Retry"
                          ]
                        }
                      )
                    ] })
                  ]
                },
                "voice-error"
              ) : /* @__PURE__ */ jsxRuntimeExports.jsxs(
                motion.div,
                {
                  initial: { opacity: 0, scale: 0.94 },
                  animate: { opacity: 1, scale: 1 },
                  exit: { opacity: 0, scale: 0.96 },
                  transition: { duration: 0.34, ease: EASE_OUT_EXPO },
                  className: "flex flex-col items-center w-full",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsxs(
                      "div",
                      {
                        onClick: handleInterruptOrOrbTap,
                        className: "relative flex items-center justify-center cursor-pointer",
                        children: [
                          /* @__PURE__ */ jsxRuntimeExports.jsx(
                            "div",
                            {
                              "aria-hidden": "true",
                              style: {
                                transform: `translate3d(0, 0, 0) scale(${(1.04 + Math.min(0.24, activeLevel * 0.28)).toFixed(3)})`,
                                opacity: activeLevel > 0.03 ? 0.55 : 0.22
                              },
                              className: `absolute w-56 h-56 rounded-full border pointer-events-none transition-[transform,opacity] duration-100 ease-out will-change-transform ${isAiSpeaking ? "border-[#317474]/45 bg-[#317474]/8" : isMuted ? "border-[#8A8075]/20 bg-transparent" : "border-[#DC5537]/40 bg-[#DC5537]/8"}`
                            }
                          ),
                          /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-52 h-52 rounded-full clay-inset flex items-center justify-center p-5 relative z-10", children: /* @__PURE__ */ jsxRuntimeExports.jsx(
                            "div",
                            {
                              style: {
                                transform: `translate3d(0, 0, 0) scale(${(1 + Math.min(0.14, activeLevel * 0.16)).toFixed(3)})`
                              },
                              className: `w-full h-full rounded-full flex items-center justify-center transition-transform duration-75 ease-out will-change-transform ${isAiSpeaking ? "clay-btn-teal clay-orb-teal" : isMuted ? "clay-btn-soft clay-orb-soft" : "clay-btn-primary clay-orb"}`,
                              children: /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "flex items-center gap-1.5 h-16", children: bars.map((weight, i) => {
                                const barScale = Math.max(0.16, Math.min(1, 0.18 + activeLevel * 0.96 * weight));
                                return /* @__PURE__ */ jsxRuntimeExports.jsx(
                                  "div",
                                  {
                                    style: {
                                      transform: `translate3d(0, 0, 0) scaleY(${barScale.toFixed(3)})`
                                    },
                                    className: `w-1.5 h-14 rounded-full origin-center transition-transform duration-75 ease-out will-change-transform ${isMuted ? "bg-[#8A8075]" : "bg-[#FFFDF9]"}`
                                  },
                                  i
                                );
                              }) })
                            }
                          ) })
                        ]
                      }
                    ),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "mt-7 h-5 flex items-center justify-center overflow-hidden relative", children: /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { mode: "popLayout", initial: false, children: /* @__PURE__ */ jsxRuntimeExports.jsx(
                      motion.p,
                      {
                        initial: { opacity: 0, y: 5 },
                        animate: { opacity: 1, y: 0 },
                        exit: { opacity: 0, y: -5 },
                        transition: { duration: 0.14, ease: EASE_OUT_EXPO },
                        className: "text-sm font-medium text-[#5E544B] dark:text-[#D4C9BC] transform-gpu",
                        children: statusText
                      },
                      statusText
                    ) }) }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { children: toolStatusBanner && /* @__PURE__ */ jsxRuntimeExports.jsxs(
                      motion.div,
                      {
                        initial: { opacity: 0, y: 6, scale: 0.96 },
                        animate: { opacity: 1, y: 0, scale: 1 },
                        exit: { opacity: 0, y: -4, scale: 0.96 },
                        transition: { duration: 0.2, ease: EASE_OUT_EXPO },
                        className: "mt-3 px-3.5 py-1.5 rounded-2xl clay-surface-soft text-[#1F1B18] dark:text-[#F4EEE6] text-xs font-medium flex items-center gap-1.5 max-w-xs text-center",
                        children: [
                          /* @__PURE__ */ jsxRuntimeExports.jsx(Zap, { size: 13, className: "shrink-0 text-[#C94B30] dark:text-[#F07A5B]" }),
                          /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "truncate", children: toolStatusBanner })
                        ]
                      }
                    ) }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { children: pendingLaunchAction && (pendingLaunchAction.actionType === "open_settings" || pendingLaunchAction.actionType === "open_contacts" && Boolean(onOpenContacts) ? /* @__PURE__ */ jsxRuntimeExports.jsxs(
                      motion.button,
                      {
                        type: "button",
                        onClick: () => {
                          var _a, _b;
                          haptics.medium();
                          const actType = pendingLaunchAction.actionType;
                          setPendingLaunchAction(null);
                          if (actType === "open_settings") {
                            (_a = onOpenSettingsRef.current) == null ? void 0 : _a.call(onOpenSettingsRef);
                          } else if (actType === "open_contacts") {
                            (_b = onOpenContactsRef.current) == null ? void 0 : _b.call(onOpenContactsRef);
                          }
                        },
                        initial: { opacity: 0, y: 8, scale: 0.95 },
                        animate: { opacity: 1, y: 0, scale: 1 },
                        exit: { opacity: 0, y: -4, scale: 0.95 },
                        transition: { duration: 0.2, ease: EASE_OUT_EXPO },
                        className: "mt-2.5 min-h-[42px] px-4 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-2 active:scale-[0.97]",
                        children: [
                          pendingLaunchAction.actionType === "open_settings" ? /* @__PURE__ */ jsxRuntimeExports.jsx(Settings, { size: 14, className: "shrink-0" }) : /* @__PURE__ */ jsxRuntimeExports.jsx(Users, { size: 14, className: "shrink-0" }),
                          /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: pendingLaunchAction.label })
                        ]
                      },
                      pendingLaunchAction.uri
                    ) : isSafeNativeLaunchUri(pendingLaunchAction.uri) || pendingLaunchAction.actionType === "web_url" && isSafeWebLaunchUrl(pendingLaunchAction.uri) ? /* @__PURE__ */ jsxRuntimeExports.jsxs(
                      motion.a,
                      {
                        href: pendingLaunchAction.uri,
                        ...pendingLaunchAction.actionType === "web_url" ? { target: "_blank", rel: "noopener noreferrer" } : {},
                        onClick: () => {
                          haptics.medium();
                          setPendingLaunchAction(null);
                        },
                        initial: { opacity: 0, y: 8, scale: 0.95 },
                        animate: { opacity: 1, y: 0, scale: 1 },
                        exit: { opacity: 0, y: -4, scale: 0.95 },
                        transition: { duration: 0.2, ease: EASE_OUT_EXPO },
                        className: "mt-2.5 min-h-[42px] px-4 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-2 active:scale-[0.97]",
                        children: [
                          /* @__PURE__ */ jsxRuntimeExports.jsx(ExternalLink, { size: 14, className: "shrink-0" }),
                          /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: pendingLaunchAction.label })
                        ]
                      },
                      pendingLaunchAction.uri
                    ) : null) }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { children: showCaptions && (userCaption || aiCaption) && /* @__PURE__ */ jsxRuntimeExports.jsxs(
                      motion.div,
                      {
                        initial: { opacity: 0, y: 10, scale: 0.98 },
                        animate: { opacity: 1, y: 0, scale: 1 },
                        exit: { opacity: 0, y: 6, scale: 0.98 },
                        transition: { duration: 0.24, ease: EASE_OUT_EXPO },
                        className: `mt-6 w-full max-w-md rounded-3xl clay-card px-4 py-3.5 space-y-2 text-left ${isInlineStage ? "lg:hidden" : ""}`,
                        children: [
                          userCaption && /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] leading-relaxed", children: [
                            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "font-semibold text-[#5E544B] dark:text-[#D4C9BC] mr-1.5", children: "You:" }),
                            userCaption
                          ] }),
                          aiCaption && /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm text-[#1F1B18] dark:text-[#F4EEE6] font-medium leading-relaxed", children: aiCaption })
                        ]
                      }
                    ) })
                  ]
                },
                "voice-active"
              ) }),
              isInlineStage && status !== "error" && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "hidden lg:flex flex-col w-full max-w-md rounded-2xl clay-card p-5 space-y-4 self-center border border-[#1F1B18]/8 dark:border-white/10", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between border-b border-[#1F1B18]/8 dark:border-white/8 pb-3", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx(
                      "span",
                      {
                        className: `w-2 h-2 rounded-full ${status === "connected" ? isAiSpeaking ? "bg-[#317474] animate-pulse" : isMuted ? "bg-amber-400" : "bg-emerald-400 animate-pulse" : "bg-amber-400 animate-pulse"}`
                      }
                    ),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-xs font-mono uppercase tracking-wider font-semibold text-[#6B6259] dark:text-[#A89C8E]", children: "Live Call Transcript" })
                  ] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] font-mono px-2 py-0.5 rounded-md bg-[#1F1B18]/6 dark:bg-white/6 text-[#6B6259] dark:text-[#A89C8E]", children: transportMode === "live_api" ? "Gemini Live PCM" : "Continuous Loop" })
                ] }),
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-h-[150px] max-h-[240px] overflow-y-auto space-y-3 pr-1", children: [
                  userCaption ? /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-xl clay-surface-soft px-3.5 py-2.5", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[10px] font-mono uppercase tracking-wider text-[#8A7E72] dark:text-[#9E9285] mb-1", children: "User Input" }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#1F1B18] dark:text-[#F4EEE6] leading-relaxed", children: userCaption })
                  ] }) : null,
                  aiCaption ? /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-xl bg-[#C94B30]/8 dark:bg-[#E85D2A]/12 border border-[#C94B30]/20 dark:border-[#E85D2A]/25 px-3.5 py-2.5", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[10px] font-mono uppercase tracking-wider text-[#C94B30] dark:text-[#FF7E52] mb-1", children: "JARVIS Response" }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm font-medium text-[#1F1B18] dark:text-[#F4EEE6] leading-relaxed", children: aiCaption })
                  ] }) : null,
                  !userCaption && !aiCaption && /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "h-[140px] flex flex-col items-center justify-center text-center px-4", children: /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-medium text-[#6B6259] dark:text-[#A89C8E]", children: isMuted ? "Microphone is muted. Unmute below to speak with JARVIS." : "Speak naturally — real-time voice transcription and tool actions will appear here." }) })
                ] }),
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "pt-2 border-t border-[#1F1B18]/8 dark:border-white/8 flex items-center justify-between text-[11px] text-[#6B6259] dark:text-[#A89C8E]", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Click orb to interrupt speech" }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "font-mono", children: isScreenSharing ? "Screen Vision Active" : "Audio-Only Stream" })
                ] })
              ] })
            ]
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsx("footer", { className: "px-5 pb-8 pt-4", children: /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "max-w-sm mx-auto flex items-center justify-around", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsxs(
            motion.button,
            {
              type: "button",
              whileTap: { scale: 0.92 },
              transition: SPRING_SNAPPY,
              onClick: toggleMute,
              "aria-label": isMuted ? "Unmute microphone" : "Mute microphone",
              className: "flex flex-col items-center gap-2",
              children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "span",
                  {
                    className: `w-14 h-14 rounded-full flex items-center justify-center ${isMuted ? "clay-btn-primary" : "clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6]"}`,
                    children: isMuted ? /* @__PURE__ */ jsxRuntimeExports.jsx(MicOff, { size: 20 }) : /* @__PURE__ */ jsxRuntimeExports.jsx(Mic, { size: 20 })
                  }
                ),
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-xs font-medium text-[#6B6259] dark:text-[#A89C8E]", children: isMuted ? "Unmute" : "Mute" })
              ]
            }
          ),
          /* @__PURE__ */ jsxRuntimeExports.jsxs(
            motion.button,
            {
              type: "button",
              whileTap: { scale: 0.92 },
              transition: SPRING_SNAPPY,
              onClick: () => void toggleScreenShare(),
              "aria-label": isScreenSharing ? "Stop screen sharing" : "Share live screen",
              className: "flex flex-col items-center gap-2",
              children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "span",
                  {
                    className: `w-14 h-14 rounded-full flex items-center justify-center ${isScreenSharing ? "clay-btn-teal" : "clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6]"}`,
                    children: isScreenSharing ? /* @__PURE__ */ jsxRuntimeExports.jsx(Monitor, { size: 20 }) : /* @__PURE__ */ jsxRuntimeExports.jsx(MonitorOff, { size: 20 })
                  }
                ),
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-xs font-medium text-[#6B6259] dark:text-[#A89C8E]", children: isScreenSharing ? "Sharing" : "Screen" })
              ]
            }
          ),
          /* @__PURE__ */ jsxRuntimeExports.jsxs(
            motion.button,
            {
              type: "button",
              whileTap: { scale: 0.92 },
              transition: SPRING_SNAPPY,
              onClick: handleEndCall,
              "aria-label": "End voice call",
              className: "flex flex-col items-center gap-2",
              children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "w-16 h-16 rounded-full clay-btn-danger flex items-center justify-center", children: /* @__PURE__ */ jsxRuntimeExports.jsx(PhoneOff, { size: 24 }) }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-xs font-medium text-[#6B6259] dark:text-[#A89C8E]", children: "End" })
              ]
            }
          ),
          /* @__PURE__ */ jsxRuntimeExports.jsxs(
            motion.button,
            {
              type: "button",
              whileTap: { scale: 0.92 },
              transition: SPRING_SNAPPY,
              onClick: handleSwitchCamera,
              "aria-label": "Switch to live camera",
              className: "flex flex-col items-center gap-2",
              children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "w-14 h-14 rounded-full clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center", children: /* @__PURE__ */ jsxRuntimeExports.jsx(Camera, { size: 20 }) }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-xs font-medium text-[#6B6259] dark:text-[#A89C8E]", children: "Camera" })
              ]
            }
          )
        ] }) }),
        /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { children: needsGestureOverlay && /* @__PURE__ */ jsxRuntimeExports.jsx(
          motion.div,
          {
            initial: { opacity: 0 },
            animate: { opacity: 1 },
            exit: { opacity: 0 },
            transition: { duration: 0.2, ease: EASE_OUT_EXPO },
            onClick: () => void handleOneTapAutoplayUnlock(),
            role: "button",
            tabIndex: 0,
            onKeyDown: (e) => {
              if (e.key === "Enter" || e.key === " ") {
                e.preventDefault();
                void handleOneTapAutoplayUnlock();
              }
            },
            "aria-label": "Tap anywhere to connect Jarvis",
            className: `${isInlineStage ? "absolute" : "fixed"} inset-0 z-[120] bg-[#F6F2EA]/96 dark:bg-[#191512]/96 flex flex-col items-center justify-center px-6 text-center cursor-pointer`,
            children: /* @__PURE__ */ jsxRuntimeExports.jsxs(
              motion.div,
              {
                initial: { scale: 0.92, opacity: 0 },
                animate: { scale: 1, opacity: 1 },
                transition: SPRING_SNAPPY,
                className: "max-w-xs w-full rounded-3xl clay-card p-6 space-y-4",
                children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-20 h-20 mx-auto rounded-full clay-btn-primary clay-orb flex items-center justify-center", children: /* @__PURE__ */ jsxRuntimeExports.jsx(Mic, { size: 28 }) }),
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-1.5", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "font-display text-lg font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Tap anywhere to connect Jarvis" }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] leading-relaxed", children: "Android blocked background autoplay audio. Tap once to unlock live microphone & speaker output." })
                  ] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "min-h-[44px] rounded-2xl clay-btn-teal text-xs font-semibold flex items-center justify-center", children: "Connect Live Voice" })
                ]
              }
            )
          }
        ) })
      ]
    }
  );
};
export {
  LiveVoiceMode
};
