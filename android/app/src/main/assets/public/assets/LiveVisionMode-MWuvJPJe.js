import { r as reactExports, j as jsxRuntimeExports, m as motion, A as AnimatePresence } from "./vendor-motion-DP5w9-55.js";
import { b as buildRichLocalTimeContext, g as getLockedAssistantLanguage, i as isNativeApp, n as executeAutomationAction, E as getCustomApiKey, F as connectDirectLiveSession, D as recordDiagnosticEvent, h as haptics, G as resolveWsUrl, L as LiveAudioEngine, P as EASE_OUT_EXPO, S as SPRING_SNAPPY, v as detectLanguageSwitchCommand, w as setLockedAssistantLanguage } from "./index-lYLSSa8p.js";
import { X, a8 as EyeOff, a9 as Flashlight, aa as FlashlightOff, n as SwitchCamera, o as RotateCcw, M as MicOff, f as Mic, a7 as PhoneOff, ab as Aperture } from "./vendor-icons-D755iyGz.js";
import "./vendor-genai-CH9seXaF.js";
import "./vendor-markdown-Ck1ooA-F.js";
const MAX_RECONNECT_ATTEMPTS = 3;
const TRANSPARENT_VIDEO_POSTER = "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7";
const DARK_SAMPLE_W = 32;
const DARK_SAMPLE_H = 18;
const DARK_FRAME_MEAN_LUMA_THRESHOLD = 11;
const DARK_FRAME_LUMA_STDDEV_THRESHOLD = 7;
function isOccludedDarkFrameRgba(rgba) {
  const pixelCount = Math.floor(rgba.length / 4);
  if (pixelCount === 0) return true;
  let sum = 0;
  let sumSq = 0;
  for (let i = 0; i < pixelCount * 4; i += 4) {
    const luma = 0.2126 * rgba[i] + 0.7152 * rgba[i + 1] + 0.0722 * rgba[i + 2];
    sum += luma;
    sumSq += luma * luma;
  }
  const mean = sum / pixelCount;
  if (mean >= DARK_FRAME_MEAN_LUMA_THRESHOLD) return false;
  const variance = Math.max(0, sumSq / pixelCount - mean * mean);
  const stdDev = Math.sqrt(variance);
  return stdDev < DARK_FRAME_LUMA_STDDEV_THRESHOLD;
}
function sleepMs(ms) {
  return new Promise((resolve) => window.setTimeout(resolve, ms));
}
function inferLensFacing(track, fallback) {
  var _a;
  if (!track) return fallback;
  try {
    const settings = (_a = track.getSettings) == null ? void 0 : _a.call(track);
    if ((settings == null ? void 0 : settings.facingMode) === "user") return "user";
    if ((settings == null ? void 0 : settings.facingMode) === "environment") return "environment";
  } catch {
  }
  const label = (track.label || "").toLowerCase();
  if (label.includes("front") || label.includes("user") || label.includes("selfie") || label.includes("facetime")) {
    return "user";
  }
  if (label.includes("back") || label.includes("rear") || label.includes("environment") || label.includes("world")) {
    return "environment";
  }
  return fallback;
}
function isCameraBusyOrAbortError(err) {
  if (!(err instanceof DOMException) && !(err instanceof Error)) return false;
  const name = (err.name || "").toLowerCase();
  const msg = (err.message || "").toLowerCase();
  return name === "notreadableerror" || name === "aborterror" || name === "trackstarterror" || msg.includes("could not start video source") || msg.includes("device in use") || msg.includes("starting videoinput failed");
}
async function enumerateCandidateVideoDeviceIds(targetMode, excludeDeviceId) {
  var _a;
  if (!((_a = navigator.mediaDevices) == null ? void 0 : _a.enumerateDevices)) return [];
  try {
    const devices = await navigator.mediaDevices.enumerateDevices();
    const videoInputs = devices.filter((d) => d.kind === "videoinput" && d.deviceId);
    if (videoInputs.length <= 1) return [];
    const primaryMatches = [];
    const secondaryMatches = [];
    const otherDistinct = [];
    for (const dev of videoInputs) {
      if (excludeDeviceId && dev.deviceId === excludeDeviceId) continue;
      const label = (dev.label || "").toLowerCase();
      const looksFront = label.includes("front") || label.includes("user") || label.includes("selfie") || label.includes("facing front");
      const looksBack = label.includes("back") || label.includes("rear") || label.includes("environment") || label.includes("facing back");
      const looksAuxiliary = label.includes("macro") || label.includes("depth") || label.includes("bokeh") || label.includes("mono") || label.includes("tele") || label.includes("ultra");
      if (targetMode === "user") {
        if (looksFront) {
          primaryMatches.push(dev.deviceId);
        } else if (!looksBack) {
          otherDistinct.push(dev.deviceId);
        }
      } else {
        if (looksBack && !looksAuxiliary) {
          primaryMatches.push(dev.deviceId);
        } else if (looksBack) {
          secondaryMatches.push(dev.deviceId);
        } else if (!looksFront) {
          otherDistinct.push(dev.deviceId);
        }
      }
    }
    const fallbackAnyOther = videoInputs.map((d) => d.deviceId).filter((id) => id !== excludeDeviceId);
    const ordered = [...primaryMatches, ...secondaryMatches, ...otherDistinct, ...fallbackAnyOther];
    return Array.from(new Set(ordered));
  } catch {
    return [];
  }
}
function isFatalLiveReason(reason) {
  const lower = reason.toLowerCase();
  return lower.includes("api_key_invalid") || lower.includes("api key") || lower.includes("permission_denied") || lower.includes("403") || lower.includes("unauthorized") || lower.includes("not found") || lower.includes("404");
}
const LiveVisionMode = ({
  memoryContext,
  webSearchEnabled = false,
  presentationMode = "fullscreen",
  onRecordLiveTurn,
  onClose,
  onCaptureToChat
}) => {
  const [status, setStatus] = reactExports.useState("connecting");
  const [errorMsg, setErrorMsg] = reactExports.useState(null);
  const [cameraNotice, setCameraNotice] = reactExports.useState(null);
  const [isCameraReady, setIsCameraReady] = reactExports.useState(false);
  const [isFlippingCamera, setIsFlippingCamera] = reactExports.useState(false);
  const [flipSpinDeg, setFlipSpinDeg] = reactExports.useState(0);
  const [isMuted, setIsMuted] = reactExports.useState(false);
  const [facingMode, setFacingMode] = reactExports.useState("environment");
  const [torchEnabled, setTorchEnabled] = reactExports.useState(false);
  const [torchSupported, setTorchSupported] = reactExports.useState(true);
  const [torchBusy, setTorchBusy] = reactExports.useState(false);
  const [isDarkFramePaused, setIsDarkFramePaused] = reactExports.useState(false);
  const [caption, setCaption] = reactExports.useState("");
  const videoRef = reactExports.useRef(null);
  const canvasRef = reactExports.useRef(null);
  const lumaCanvasRef = reactExports.useRef(null);
  const darkFrameStreakRef = reactExports.useRef(0);
  const isDarkFramePausedRef = reactExports.useRef(false);
  const cameraStreamRef = reactExports.useRef(null);
  const activeDeviceIdRef = reactExports.useRef(null);
  const cameraSwitchGenRef = reactExports.useRef(0);
  const isFlippingCameraRef = reactExports.useRef(false);
  const cameraNoticeTimerRef = reactExports.useRef(null);
  const frameIntervalRef = reactExports.useRef(null);
  const wsRef = reactExports.useRef(null);
  const directSessionRef = reactExports.useRef(null);
  const audioEngineRef = reactExports.useRef(null);
  const mountedRef = reactExports.useRef(true);
  const intentionalCloseRef = reactExports.useRef(false);
  const sessionReadyRef = reactExports.useRef(false);
  const isMutedRef = reactExports.useRef(false);
  const facingModeRef = reactExports.useRef("environment");
  const torchEnabledRef = reactExports.useRef(false);
  const torchUsedNativeFallbackRef = reactExports.useRef(false);
  const reconnectAttemptsRef = reactExports.useRef(0);
  const reconnectTimerRef = reactExports.useRef(null);
  const connectTimeoutRef = reactExports.useRef(null);
  const memoryContextRef = reactExports.useRef(memoryContext);
  const webSearchEnabledRef = reactExports.useRef(webSearchEnabled);
  const onRecordLiveTurnRef = reactExports.useRef(onRecordLiveTurn);
  const recentInputTranscriptRef = reactExports.useRef("");
  const fullTurnUserTranscriptRef = reactExports.useRef("");
  const fullTurnAiTranscriptRef = reactExports.useRef("");
  const webSearchWatchdogTimerRef = reactExports.useRef(null);
  const pendingWebSearchNoticeRef = reactExports.useRef(null);
  const pushVisionContextUpdate = reactExports.useCallback(() => {
    if (!sessionReadyRef.current) return;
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
    pushVisionContextUpdate();
  }, [memoryContext, webSearchEnabled, pushVisionContextUpdate]);
  reactExports.useEffect(() => {
    onRecordLiveTurnRef.current = onRecordLiveTurn;
  }, [onRecordLiveTurn]);
  const clearWebSearchWatchdog = reactExports.useCallback(() => {
    if (webSearchWatchdogTimerRef.current !== null) {
      window.clearTimeout(webSearchWatchdogTimerRef.current);
      webSearchWatchdogTimerRef.current = null;
    }
    pendingWebSearchNoticeRef.current = null;
  }, []);
  const flushCompletedVisionTurn = reactExports.useCallback(() => {
    var _a;
    const userText = fullTurnUserTranscriptRef.current.trim();
    const aiText = fullTurnAiTranscriptRef.current.trim();
    fullTurnUserTranscriptRef.current = "";
    fullTurnAiTranscriptRef.current = "";
    if (!userText && !aiText) return;
    (_a = onRecordLiveTurnRef.current) == null ? void 0 : _a.call(onRecordLiveTurnRef, {
      mode: "live_vision",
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
        const noticeText = pending.status === "web_search_disabled" ? `[URGENT VOICE NOTICE — SPEAK RIGHT NOW]: Tell the user immediately in 1 short sentence in your ACTIVE LOCKED LANGUAGE that the Web Search toggle is currently OFF, so you could not search for "${pending.query}".` : !pending.ok ? `[URGENT VOICE NOTICE — SPEAK RIGHT NOW EVEN MID-CONVERSATION]: Your web search for "${pending.query}" FAILED (${pending.error || "search unavailable"}). Politely interject right now in 1 concise sentence in your ACTIVE LOCKED LANGUAGE and tell the user honestly that you could not complete the web search right now.` : `[URGENT VOICE NOTICE — DELIVER SEARCH RESULT NOW]: Your web search for "${pending.query}" finished with this verified answer: "${(pending.answer || "").slice(0, 380)}". Briefly share this result aloud right now in your ACTIVE LOCKED LANGUAGE.`;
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
  const showCameraNotice = reactExports.useCallback((message, durationMs = 2600) => {
    if (!mountedRef.current) return;
    if (cameraNoticeTimerRef.current !== null) {
      window.clearTimeout(cameraNoticeTimerRef.current);
      cameraNoticeTimerRef.current = null;
    }
    setCameraNotice(message);
    cameraNoticeTimerRef.current = window.setTimeout(() => {
      cameraNoticeTimerRef.current = null;
      if (mountedRef.current) {
        setCameraNotice(null);
      }
    }, durationMs);
  }, []);
  const clearConnectTimeout = reactExports.useCallback(() => {
    if (connectTimeoutRef.current !== null) {
      window.clearTimeout(connectTimeoutRef.current);
      connectTimeoutRef.current = null;
    }
  }, []);
  const clearReconnectTimer = reactExports.useCallback(() => {
    if (reconnectTimerRef.current !== null) {
      window.clearTimeout(reconnectTimerRef.current);
      reconnectTimerRef.current = null;
    }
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
  const turnOffTorchSilently = reactExports.useCallback(() => {
    var _a;
    const wasOn = torchEnabledRef.current;
    torchEnabledRef.current = false;
    if (mountedRef.current) {
      setTorchEnabled(false);
    }
    const videoTrack = (_a = cameraStreamRef.current) == null ? void 0 : _a.getVideoTracks()[0];
    if (wasOn && videoTrack && videoTrack.readyState === "live") {
      try {
        void videoTrack.applyConstraints({
          advanced: [{ torch: false }]
        }).catch(() => {
        });
      } catch {
      }
    }
    if (wasOn && torchUsedNativeFallbackRef.current && isNativeApp()) {
      torchUsedNativeFallbackRef.current = false;
      void executeAutomationAction("android_system_control", {
        command: "flashlight_off"
      }).catch(() => {
      });
    }
  }, []);
  const stopCameraTracks = reactExports.useCallback(() => {
    turnOffTorchSilently();
    if (mountedRef.current) {
      setIsCameraReady(false);
    }
    if (frameIntervalRef.current !== null) {
      window.clearInterval(frameIntervalRef.current);
      frameIntervalRef.current = null;
    }
    if (cameraStreamRef.current) {
      cameraStreamRef.current.getTracks().forEach((t) => {
        try {
          t.stop();
        } catch {
        }
      });
      cameraStreamRef.current = null;
    }
    if (videoRef.current) {
      try {
        videoRef.current.pause();
      } catch {
      }
      videoRef.current.srcObject = null;
    }
  }, [turnOffTorchSilently]);
  const cleanupAll = reactExports.useCallback(() => {
    flushCompletedVisionTurn();
    intentionalCloseRef.current = true;
    cameraSwitchGenRef.current += 1;
    isFlippingCameraRef.current = false;
    if (cameraNoticeTimerRef.current !== null) {
      window.clearTimeout(cameraNoticeTimerRef.current);
      cameraNoticeTimerRef.current = null;
    }
    clearReconnectTimer();
    stopCameraTracks();
    closeTransportOnly();
    if (audioEngineRef.current) {
      audioEngineRef.current.dispose();
      audioEngineRef.current = null;
    }
  }, [flushCompletedVisionTurn, clearReconnectTimer, stopCameraTracks, closeTransportOnly]);
  const startCameraFeed = reactExports.useCallback(
    async (mode, options) => {
      var _a, _b, _c, _d, _e, _f;
      const isSwitch = Boolean(options == null ? void 0 : options.isSwitch);
      const gen = ++cameraSwitchGenRef.current;
      const isStale = () => !mountedRef.current || intentionalCloseRef.current || gen !== cameraSwitchGenRef.current;
      const prevTrack = (_a = cameraStreamRef.current) == null ? void 0 : _a.getVideoTracks()[0];
      const prevDeviceId = ((_c = (_b = prevTrack == null ? void 0 : prevTrack.getSettings) == null ? void 0 : _b.call(prevTrack)) == null ? void 0 : _c.deviceId) || activeDeviceIdRef.current || null;
      const hadActiveStream = Boolean(cameraStreamRef.current);
      const candidateIds = await enumerateCandidateVideoDeviceIds(mode, isSwitch ? prevDeviceId : null);
      if (isStale()) return;
      stopCameraTracks();
      if (hadActiveStream) {
        await sleepMs(isNativeApp() ? 220 : 140);
        if (isStale()) return;
      }
      const tryAcquire = async (constraints) => {
        for (let attempt = 0; attempt < 2; attempt++) {
          if (isStale()) return null;
          try {
            const s = await navigator.mediaDevices.getUserMedia(constraints);
            if (isStale()) {
              s.getTracks().forEach((t) => t.stop());
              return null;
            }
            return s;
          } catch (err) {
            if (attempt === 0 && isCameraBusyOrAbortError(err)) {
              await sleepMs(240);
              continue;
            }
            return null;
          }
        }
        return null;
      };
      const acceptOrRejectSameLens = (candidate) => {
        var _a2, _b2;
        if (!candidate) return null;
        if (!isSwitch || !prevDeviceId) return candidate;
        const track = candidate.getVideoTracks()[0];
        const openedId = ((_b2 = (_a2 = track == null ? void 0 : track.getSettings) == null ? void 0 : _a2.call(track)) == null ? void 0 : _b2.deviceId) || null;
        if (openedId && openedId === prevDeviceId && candidateIds.length > 0) {
          candidate.getTracks().forEach((t) => t.stop());
          return null;
        }
        return candidate;
      };
      let stream = null;
      stream = acceptOrRejectSameLens(
        await tryAcquire({
          video: { facingMode: { exact: mode }, width: { ideal: 1280 }, height: { ideal: 720 } },
          audio: false
        })
      );
      if (!stream && !isStale()) {
        stream = acceptOrRejectSameLens(
          await tryAcquire({
            video: { facingMode: { exact: mode } },
            audio: false
          })
        );
      }
      if (!stream && !isStale() && candidateIds.length > 0) {
        for (const deviceId of candidateIds) {
          if (isStale()) break;
          const byId = await tryAcquire({
            video: { deviceId: { exact: deviceId } },
            audio: false
          });
          if (byId) {
            stream = byId;
            break;
          }
        }
      }
      if (!stream && !isStale()) {
        stream = acceptOrRejectSameLens(
          await tryAcquire({
            video: { facingMode: { ideal: mode } },
            audio: false
          })
        );
      }
      if (!stream && !isStale() && !isSwitch) {
        stream = await navigator.mediaDevices.getUserMedia({ video: true, audio: false });
      }
      if (isStale()) {
        stream == null ? void 0 : stream.getTracks().forEach((t) => t.stop());
        return;
      }
      if (!stream) {
        throw new Error("Could not acquire requested camera lens.");
      }
      cameraStreamRef.current = stream;
      const videoTrack = stream.getVideoTracks()[0];
      const openedDeviceId = ((_e = (_d = videoTrack == null ? void 0 : videoTrack.getSettings) == null ? void 0 : _d.call(videoTrack)) == null ? void 0 : _e.deviceId) || null;
      activeDeviceIdRef.current = openedDeviceId;
      const actualFacing = inferLensFacing(videoTrack, mode);
      facingModeRef.current = actualFacing;
      setFacingMode(actualFacing);
      let trackHasTorch = false;
      try {
        const caps = (_f = videoTrack == null ? void 0 : videoTrack.getCapabilities) == null ? void 0 : _f.call(videoTrack);
        trackHasTorch = Boolean(caps == null ? void 0 : caps.torch);
      } catch {
        trackHasTorch = false;
      }
      setTorchSupported(actualFacing === "environment" && (trackHasTorch || isNativeApp()));
      torchEnabledRef.current = false;
      setTorchEnabled(false);
      if (videoRef.current) {
        const videoEl = videoRef.current;
        videoEl.srcObject = stream;
        await videoEl.play().catch(() => {
        });
        for (let check = 0; check < 12; check++) {
          if (isStale()) return;
          if (videoEl.readyState >= 2 && videoEl.videoWidth > 0) {
            setIsCameraReady(true);
            break;
          }
          await sleepMs(60);
        }
        if (!isStale() && videoEl.srcObject === stream) {
          setIsCameraReady(true);
        }
      }
      darkFrameStreakRef.current = 0;
      if (isDarkFramePausedRef.current) {
        isDarkFramePausedRef.current = false;
        setIsDarkFramePaused(false);
      }
      frameIntervalRef.current = window.setInterval(() => {
        if (!sessionReadyRef.current) return;
        const direct = directSessionRef.current;
        const ws = wsRef.current;
        const hasOpenTransport = Boolean(direct || ws && ws.readyState === WebSocket.OPEN);
        const video = videoRef.current;
        const canvas = canvasRef.current;
        if (!hasOpenTransport) return;
        if (!video || !canvas || video.videoWidth === 0 || video.videoHeight === 0) return;
        let isDarkNow = false;
        try {
          if (!lumaCanvasRef.current) {
            lumaCanvasRef.current = document.createElement("canvas");
            lumaCanvasRef.current.width = DARK_SAMPLE_W;
            lumaCanvasRef.current.height = DARK_SAMPLE_H;
          }
          const lumaCtx = lumaCanvasRef.current.getContext("2d", { willReadFrequently: true });
          if (lumaCtx) {
            lumaCtx.drawImage(video, 0, 0, DARK_SAMPLE_W, DARK_SAMPLE_H);
            const pixels = lumaCtx.getImageData(0, 0, DARK_SAMPLE_W, DARK_SAMPLE_H).data;
            isDarkNow = isOccludedDarkFrameRgba(pixels);
          }
        } catch {
          isDarkNow = false;
        }
        if (isDarkNow) {
          darkFrameStreakRef.current += 1;
          if (darkFrameStreakRef.current >= 2) {
            if (!isDarkFramePausedRef.current) {
              isDarkFramePausedRef.current = true;
              setIsDarkFramePaused(true);
            }
            return;
          }
        } else {
          darkFrameStreakRef.current = 0;
          if (isDarkFramePausedRef.current) {
            isDarkFramePausedRef.current = false;
            setIsDarkFramePaused(false);
          }
        }
        const targetW = Math.min(768, video.videoWidth);
        const targetH = Math.round(video.videoHeight / video.videoWidth * targetW);
        canvas.width = targetW;
        canvas.height = targetH;
        const ctx = canvas.getContext("2d");
        if (!ctx) return;
        ctx.drawImage(video, 0, 0, targetW, targetH);
        const base64 = canvas.toDataURL("image/jpeg", 0.72).split(",")[1];
        if (!base64) return;
        if (direct) {
          direct.sendVideo(base64);
        } else if (ws && ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({ video: base64 }));
        }
      }, 1e3);
    },
    [stopCameraTracks]
  );
  const openLiveConnection = reactExports.useCallback(
    (isRetry) => {
      clearReconnectTimer();
      closeTransportOnly();
      if (!mountedRef.current || intentionalCloseRef.current) return;
      setStatus(isRetry ? "reconnecting" : "connecting");
      if (!isRetry) setErrorMsg(null);
      let receivedFatalError = false;
      const scheduleReconnect = (fallbackReason) => {
        if (!mountedRef.current || intentionalCloseRef.current || receivedFatalError) return;
        if (reconnectAttemptsRef.current < MAX_RECONNECT_ATTEMPTS) {
          const attempt = reconnectAttemptsRef.current + 1;
          reconnectAttemptsRef.current = attempt;
          const delayMs = attempt === 1 ? 1e3 : attempt === 2 ? 2500 : 5e3;
          setStatus("reconnecting");
          reconnectTimerRef.current = window.setTimeout(() => {
            openLiveConnection(true);
          }, delayMs);
        } else {
          recordDiagnosticEvent({
            category: "api_error",
            source: "LiveVisionMode.reconnect",
            message: fallbackReason
          });
          setStatus("error");
          setErrorMsg(fallbackReason);
          haptics.error();
        }
      };
      const savedApiKey = getCustomApiKey();
      const latestMemoryContext = memoryContextRef.current;
      const lockedLanguage = getLockedAssistantLanguage();
      const handleCameraInputTranscript = (text) => {
        fullTurnUserTranscriptRef.current = `${fullTurnUserTranscriptRef.current}${text}`.slice(-500);
        const merged = `${recentInputTranscriptRef.current}${text}`.slice(-200);
        recentInputTranscriptRef.current = merged;
        const detected = detectLanguageSwitchCommand(merged);
        if ((detected == null ? void 0 : detected.kind) === "switch") {
          setLockedAssistantLanguage(detected.language);
          recentInputTranscriptRef.current = "";
        }
      };
      const executeCameraTools = async (calls) => {
        const responses = [];
        for (const call of calls) {
          const name = (call.name || "").trim();
          if (!name) continue;
          const callArgs = call.args || {};
          if (name === "web_search") {
            showCameraNotice(
              webSearchEnabledRef.current ? "Searching the web..." : "Web Search is OFF"
            );
          } else if (name === "save_memory") {
            showCameraNotice("Saving to memory...");
          } else if (name === "recall_memory") {
            showCameraNotice("Checking memory...");
          } else if (name === "create_reminder") {
            showCameraNotice("Scheduling reminder...");
          } else if (name === "update_reminder" || name === "complete_or_delete_reminder") {
            showCameraNotice("Updating reminder...");
          }
          const result = await executeAutomationAction(name, callArgs, {
            webSearchEnabled: webSearchEnabledRef.current,
            userUtterance: fullTurnUserTranscriptRef.current
          });
          if (name === "web_search") {
            if (!result.ok) {
              showCameraNotice(result.summary, 3600);
            }
            armWebSearchDeliveryWatchdog({
              query: String(callArgs.query || callArgs.q || "").trim() || "your query",
              ok: result.ok,
              status: String(result.response.status || (result.ok ? "success" : "web_search_failed")),
              error: typeof result.response.error === "string" ? result.response.error : void 0,
              answer: typeof result.response.answer === "string" ? result.response.answer : void 0
            });
          } else if (name === "save_memory" && result.ok) {
            showCameraNotice("Memory saved", 2200);
          } else if (name === "create_reminder" && result.ok) {
            showCameraNotice("Reminder scheduled", 2400);
          }
          responses.push({
            ...call.id ? { id: call.id } : {},
            name,
            response: result.response
          });
        }
        return responses;
      };
      if (savedApiKey) {
        connectTimeoutRef.current = window.setTimeout(() => {
          connectTimeoutRef.current = null;
          if (!sessionReadyRef.current) {
            closeTransportOnly();
            scheduleReconnect("Camera connection timed out. Please retry.");
          }
        }, 12e3);
        void connectDirectLiveSession({
          apiKey: savedApiKey,
          mode: "camera",
          memoryContext: latestMemoryContext,
          language: lockedLanguage,
          webSearchEnabled: webSearchEnabledRef.current,
          localTime: buildRichLocalTimeContext(),
          callbacks: {
            onConnected: () => {
              if (!mountedRef.current || intentionalCloseRef.current) return;
              clearConnectTimeout();
              sessionReadyRef.current = true;
              reconnectAttemptsRef.current = 0;
              setStatus("connected");
              setErrorMsg(null);
              haptics.success();
            },
            onAudio: (data) => {
              var _a;
              if (mountedRef.current) {
                clearWebSearchWatchdog();
                (_a = audioEngineRef.current) == null ? void 0 : _a.enqueueOutputChunk(data);
              }
            },
            onInterrupted: () => {
              var _a;
              if (mountedRef.current) {
                (_a = audioEngineRef.current) == null ? void 0 : _a.interrupt();
                flushCompletedVisionTurn();
              }
            },
            onInputTranscript: (text) => {
              if (mountedRef.current) {
                handleCameraInputTranscript(text);
              }
            },
            onOutputTranscript: (text) => {
              if (mountedRef.current) {
                clearWebSearchWatchdog();
                fullTurnAiTranscriptRef.current = `${fullTurnAiTranscriptRef.current}${text}`.slice(-600);
                setCaption((prev) => `${prev}${text}`.slice(-220));
              }
            },
            onTurnComplete: () => {
              flushCompletedVisionTurn();
            },
            onToolCall: (calls) => {
              if (!mountedRef.current || intentionalCloseRef.current) return;
              void executeCameraTools(calls).then((functionResponses) => {
                var _a;
                if (!mountedRef.current || intentionalCloseRef.current) return;
                (_a = directSessionRef.current) == null ? void 0 : _a.sendToolResponse(functionResponses);
              });
            },
            onError: (msg) => {
              if (!mountedRef.current || intentionalCloseRef.current) return;
              clearConnectTimeout();
              sessionReadyRef.current = false;
              const reason = msg || "Live camera session failed.";
              if (isFatalLiveReason(reason)) {
                receivedFatalError = true;
                recordDiagnosticEvent({
                  category: "api_error",
                  source: "LiveVisionMode.direct",
                  message: reason
                });
                setStatus("error");
                setErrorMsg(reason);
                haptics.error();
              } else {
                closeTransportOnly();
                scheduleReconnect(reason);
              }
            },
            onClose: (reason) => {
              if (!mountedRef.current || intentionalCloseRef.current) return;
              clearConnectTimeout();
              sessionReadyRef.current = false;
              flushCompletedVisionTurn();
              if (reason && isFatalLiveReason(reason)) {
                receivedFatalError = true;
                recordDiagnosticEvent({
                  category: "api_error",
                  source: "LiveVisionMode.directClose",
                  message: reason
                });
                setStatus("error");
                setErrorMsg(reason);
                haptics.error();
              } else {
                scheduleReconnect(reason || "Camera session closed. Tap Retry to reconnect.");
              }
            }
          }
        }).then((controller) => {
          if (!mountedRef.current || intentionalCloseRef.current) {
            controller.close();
            return;
          }
          directSessionRef.current = controller;
        }).catch((err) => {
          if (!mountedRef.current || intentionalCloseRef.current) return;
          clearConnectTimeout();
          sessionReadyRef.current = false;
          const reason = err instanceof Error ? err.message : "Live camera session failed.";
          if (isFatalLiveReason(reason)) {
            receivedFatalError = true;
            recordDiagnosticEvent({
              category: "api_error",
              source: "LiveVisionMode.directConnect",
              message: reason
            });
            setStatus("error");
            setErrorMsg(reason);
            haptics.error();
          } else {
            scheduleReconnect(reason);
          }
        });
        return;
      }
      const memParam = (latestMemoryContext == null ? void 0 : latestMemoryContext.trim()) ? `&memory=${encodeURIComponent(latestMemoryContext.trim().slice(0, 1800))}` : "";
      const langParam = `&lang=${encodeURIComponent(lockedLanguage)}`;
      const searchParam = `&search=${webSearchEnabledRef.current ? "1" : "0"}`;
      const timeParam = `&localTime=${encodeURIComponent(buildRichLocalTimeContext())}`;
      const ws = new WebSocket(
        resolveWsUrl(`/api/live?mode=camera${langParam}${searchParam}${timeParam}${memParam}`)
      );
      wsRef.current = ws;
      connectTimeoutRef.current = window.setTimeout(() => {
        connectTimeoutRef.current = null;
        if (!sessionReadyRef.current && ws.readyState !== WebSocket.CLOSED) {
          try {
            ws.close();
          } catch {
          }
          scheduleReconnect(
            "Live WebSocket bridge is unavailable here. Add your Gemini API key in Settings to use Live Camera on Vercel."
          );
        }
      }, 1e4);
      ws.onmessage = (event) => {
        var _a, _b, _c;
        if (!mountedRef.current) return;
        try {
          const msg = JSON.parse(event.data);
          if (msg.type === "connected") {
            clearConnectTimeout();
            sessionReadyRef.current = true;
            reconnectAttemptsRef.current = 0;
            setStatus("connected");
            setErrorMsg(null);
            haptics.success();
            if (ws.readyState === WebSocket.OPEN && (((_a = memoryContextRef.current) == null ? void 0 : _a.length) || 0) > 1800) {
              pushVisionContextUpdate();
            }
          } else if (msg.type === "audio" && msg.data) {
            clearWebSearchWatchdog();
            (_b = audioEngineRef.current) == null ? void 0 : _b.enqueueOutputChunk(msg.data);
          } else if (msg.type === "interrupted") {
            (_c = audioEngineRef.current) == null ? void 0 : _c.interrupt();
            flushCompletedVisionTurn();
          } else if (msg.type === "input_transcript" && msg.text) {
            handleCameraInputTranscript(msg.text);
          } else if (msg.type === "output_transcript" && msg.text) {
            clearWebSearchWatchdog();
            fullTurnAiTranscriptRef.current = `${fullTurnAiTranscriptRef.current}${msg.text}`.slice(-600);
            setCaption((prev) => `${prev}${msg.text}`.slice(-220));
          } else if (msg.type === "turn_complete") {
            flushCompletedVisionTurn();
          } else if (msg.type === "tool_call" && Array.isArray(msg.calls)) {
            void executeCameraTools(msg.calls).then((functionResponses) => {
              if (!mountedRef.current || intentionalCloseRef.current) return;
              if (ws.readyState === WebSocket.OPEN) {
                ws.send(JSON.stringify({ type: "tool_response", functionResponses }));
              }
            });
          } else if (msg.type === "error") {
            clearConnectTimeout();
            sessionReadyRef.current = false;
            const reason = msg.message || "Live camera session failed.";
            if (isFatalLiveReason(reason)) {
              receivedFatalError = true;
              recordDiagnosticEvent({
                category: "api_error",
                source: "LiveVisionMode.ws",
                message: reason
              });
              setStatus("error");
              setErrorMsg(reason);
              haptics.error();
            } else {
              closeTransportOnly();
              scheduleReconnect(reason);
            }
          } else if (msg.type === "closed") {
            clearConnectTimeout();
            sessionReadyRef.current = false;
            flushCompletedVisionTurn();
            scheduleReconnect("Camera session closed. Tap Retry to reconnect.");
          }
        } catch {
        }
      };
      ws.onerror = () => {
        clearConnectTimeout();
        sessionReadyRef.current = false;
      };
      ws.onclose = () => {
        clearConnectTimeout();
        sessionReadyRef.current = false;
        scheduleReconnect(
          "Live camera server unavailable. Add your Gemini API key in Settings to enable Live Camera on Vercel."
        );
      };
    },
    [
      armWebSearchDeliveryWatchdog,
      clearConnectTimeout,
      clearReconnectTimer,
      clearWebSearchWatchdog,
      closeTransportOnly,
      flushCompletedVisionTurn,
      pushVisionContextUpdate,
      showCameraNotice
    ]
  );
  const startSession = reactExports.useCallback(async () => {
    intentionalCloseRef.current = false;
    reconnectAttemptsRef.current = 0;
    clearReconnectTimer();
    stopCameraTracks();
    closeTransportOnly();
    if (audioEngineRef.current) {
      audioEngineRef.current.dispose();
      audioEngineRef.current = null;
    }
    setStatus("connecting");
    setErrorMsg(null);
    setCaption("");
    try {
      await startCameraFeed(facingModeRef.current, { isSwitch: false });
      const engine = new LiveAudioEngine();
      engine.ensureOutputContext();
      audioEngineRef.current = engine;
      await engine.startMic((chunkBase64) => {
        if (!sessionReadyRef.current) return;
        if (directSessionRef.current) {
          directSessionRef.current.sendAudio(chunkBase64);
          return;
        }
        const ws = wsRef.current;
        if (ws && ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({ audio: chunkBase64 }));
        }
      });
      if (!mountedRef.current || intentionalCloseRef.current) {
        engine.dispose();
        return;
      }
      engine.setMuted(isMutedRef.current);
      openLiveConnection(false);
    } catch (err) {
      if (!mountedRef.current) return;
      cleanupAll();
      const message = err instanceof DOMException && err.name === "NotAllowedError" ? "Camera or microphone permission was denied. Please enable access to use Live Camera." : err instanceof Error ? err.message : "Unable to start live camera.";
      recordDiagnosticEvent({
        category: err instanceof DOMException && err.name === "NotAllowedError" ? "audio_mic_error" : "webview_error",
        source: "LiveVisionMode.startSession",
        message,
        stack: err instanceof Error ? err.stack : void 0
      });
      setStatus("error");
      setErrorMsg(message);
      haptics.error();
    }
  }, [clearReconnectTimer, stopCameraTracks, closeTransportOnly, startCameraFeed, openLiveConnection, cleanupAll]);
  reactExports.useEffect(() => {
    mountedRef.current = true;
    void startSession();
    return () => {
      mountedRef.current = false;
      cleanupAll();
    };
  }, [startSession, cleanupAll]);
  const handleToggleTorch = async () => {
    var _a;
    if (facingModeRef.current !== "environment" || torchBusy || isFlippingCameraRef.current) return;
    haptics.light();
    const nextOn = !torchEnabledRef.current;
    setTorchBusy(true);
    let toggled = false;
    const videoTrack = (_a = cameraStreamRef.current) == null ? void 0 : _a.getVideoTracks()[0];
    if (videoTrack && videoTrack.readyState === "live") {
      try {
        await videoTrack.applyConstraints({
          advanced: [{ torch: nextOn }]
        });
        torchUsedNativeFallbackRef.current = false;
        toggled = true;
      } catch {
        toggled = false;
      }
    }
    if (!toggled && isNativeApp()) {
      try {
        const res = await executeAutomationAction("android_system_control", {
          command: nextOn ? "flashlight_on" : "flashlight_off"
        });
        if (res.ok) {
          torchUsedNativeFallbackRef.current = nextOn;
          toggled = true;
        }
      } catch {
        toggled = false;
      }
    }
    if (mountedRef.current) {
      setTorchBusy(false);
      if (toggled) {
        torchEnabledRef.current = nextOn;
        setTorchEnabled(nextOn);
      } else {
        setTorchSupported(false);
        haptics.error();
      }
    }
  };
  const handleFlipCamera = async () => {
    if (isFlippingCameraRef.current || intentionalCloseRef.current) return;
    isFlippingCameraRef.current = true;
    setIsFlippingCamera(true);
    setFlipSpinDeg((deg) => deg + 180);
    haptics.light();
    turnOffTorchSilently();
    const previousMode = facingModeRef.current;
    const nextMode = previousMode === "environment" ? "user" : "environment";
    try {
      await startCameraFeed(nextMode, { isSwitch: true });
      if (mountedRef.current && !intentionalCloseRef.current) {
        showCameraNotice(facingModeRef.current === "user" ? "Front camera" : "Rear camera", 1400);
      }
    } catch {
      haptics.error();
      try {
        await startCameraFeed(previousMode, { isSwitch: false });
        showCameraNotice("Only one camera available or lens busy", 2600);
      } catch (restoreErr) {
        if (mountedRef.current) {
          recordDiagnosticEvent({
            category: "webview_error",
            source: "LiveVisionMode.flipCamera",
            message: restoreErr instanceof Error ? restoreErr.message : "Unable to switch or restore camera lens."
          });
          setStatus("error");
          setErrorMsg("Unable to switch camera on this device. Tap Retry to restart the camera.");
        }
      }
    } finally {
      isFlippingCameraRef.current = false;
      if (mountedRef.current) {
        setIsFlippingCamera(false);
      }
    }
  };
  const handleToggleMute = () => {
    var _a;
    haptics.light();
    const next = !isMutedRef.current;
    isMutedRef.current = next;
    setIsMuted(next);
    (_a = audioEngineRef.current) == null ? void 0 : _a.setMuted(next);
  };
  const handleCaptureSnapshot = () => {
    var _a;
    const video = videoRef.current;
    const canvas = canvasRef.current;
    if (!video || !canvas || video.videoWidth === 0) return;
    haptics.success();
    const w = Math.min(1024, video.videoWidth);
    const h = Math.round(video.videoHeight / video.videoWidth * w);
    canvas.width = w;
    canvas.height = h;
    (_a = canvas.getContext("2d")) == null ? void 0 : _a.drawImage(video, 0, 0, w, h);
    const base64 = canvas.toDataURL("image/jpeg", 0.85).split(",")[1];
    if (base64 && onCaptureToChat) {
      cleanupAll();
      onCaptureToChat(base64);
    }
  };
  const handleClose = () => {
    haptics.medium();
    cleanupAll();
    onClose();
  };
  const stopTouchBubble = (e) => {
    e.stopPropagation();
  };
  const isInlineStage = presentationMode === "inline";
  return /* @__PURE__ */ jsxRuntimeExports.jsxs(
    motion.div,
    {
      initial: { opacity: 0, scale: 0.985 },
      animate: { opacity: 1, scale: 1 },
      exit: { opacity: 0, scale: 0.985 },
      transition: { duration: 0.24, ease: EASE_OUT_EXPO },
      onTouchStart: stopTouchBubble,
      onTouchMove: stopTouchBubble,
      onTouchEnd: stopTouchBubble,
      className: isInlineStage ? "relative h-full w-full isolate bg-[#14110F] text-white flex flex-col justify-between overflow-hidden select-none p-4 lg:p-6" : "fixed inset-0 z-[100] isolate bg-[#181512] text-white flex flex-col justify-between overflow-hidden select-none",
      children: [
        /* @__PURE__ */ jsxRuntimeExports.jsxs(
          "div",
          {
            className: isInlineStage ? "absolute inset-3 lg:inset-5 rounded-2xl border border-white/12 shadow-2xl z-0 pointer-events-none overflow-hidden bg-[#181512]" : "absolute inset-0 z-0 pointer-events-none overflow-hidden",
            children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "video",
                {
                  ref: videoRef,
                  poster: TRANSPARENT_VIDEO_POSTER,
                  muted: true,
                  playsInline: true,
                  autoPlay: true,
                  controls: false,
                  disablePictureInPicture: true,
                  onLoadedMetadata: () => {
                    if (videoRef.current && videoRef.current.videoWidth > 0) {
                      setIsCameraReady(true);
                    }
                  },
                  onLoadedData: () => {
                    if (videoRef.current && videoRef.current.videoWidth > 0) {
                      setIsCameraReady(true);
                    }
                  },
                  onCanPlay: () => {
                    setIsCameraReady(true);
                  },
                  onPlaying: () => {
                    setIsCameraReady(true);
                  },
                  className: `w-full h-full object-cover pointer-events-none ${facingMode === "user" ? "-scale-x-100" : ""}`
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "div",
                {
                  "aria-hidden": "true",
                  className: `absolute inset-0 bg-[#181512] pointer-events-none transition-opacity duration-200 ease-out ${isCameraReady ? "opacity-0" : "opacity-100"}`
                }
              )
            ]
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsx("canvas", { ref: canvasRef, className: "hidden" }),
        /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "absolute inset-x-0 top-0 z-10 h-36 bg-gradient-to-b from-black/75 via-black/35 to-transparent pointer-events-none" }),
        /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "absolute inset-x-0 bottom-0 z-10 h-64 bg-gradient-to-t from-black/85 via-black/45 to-transparent pointer-events-none" }),
        /* @__PURE__ */ jsxRuntimeExports.jsxs(
          "header",
          {
            style: {
              paddingTop: "calc(max(env(safe-area-inset-top, 0px), 16px) + 10px)",
              paddingBottom: "12px"
            },
            className: "relative z-30 [transform:translate3d(0,0,0)] px-4 flex items-center justify-between gap-2",
            children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "button",
                {
                  type: "button",
                  onClick: handleClose,
                  "aria-label": "Close live camera",
                  className: "min-h-[48px] min-w-[48px] rounded-full clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center touch-manipulation select-none cursor-pointer",
                  children: /* @__PURE__ */ jsxRuntimeExports.jsx(X, { size: 20, className: "pointer-events-none" })
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex flex-col items-center gap-1.5 min-w-0 px-2 pointer-events-none", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-xs font-semibold tracking-wide text-[#FFFDF9] drop-shadow-sm text-center truncate", children: isFlippingCamera ? "Switching camera..." : status === "connected" ? "Live Camera · Listening" : status === "reconnecting" ? "Reconnecting..." : status === "connecting" ? "Connecting camera..." : "Camera paused" }),
                /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { children: isDarkFramePaused && status === "connected" && !isFlippingCamera && /* @__PURE__ */ jsxRuntimeExports.jsxs(
                  motion.span,
                  {
                    initial: { opacity: 0, y: -4 },
                    animate: { opacity: 1, y: 0 },
                    exit: { opacity: 0, y: -4 },
                    transition: { duration: 0.18, ease: EASE_OUT_EXPO },
                    className: "inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full bg-black/60 backdrop-blur-md border border-amber-300/30 text-[11px] font-medium text-amber-100/95 shadow-sm whitespace-nowrap",
                    children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(EyeOff, { size: 11, className: "text-amber-300 shrink-0" }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Camera covered · Video paused" })
                    ]
                  },
                  "dark-frame-badge"
                ) })
              ] }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "button",
                  {
                    type: "button",
                    onClick: () => void handleToggleTorch(),
                    disabled: facingMode !== "environment" || !torchSupported || torchBusy || isFlippingCamera,
                    "aria-label": torchEnabled ? "Turn flashlight off" : "Turn flashlight on",
                    "aria-pressed": torchEnabled,
                    className: `min-h-[48px] min-w-[48px] rounded-full flex items-center justify-center transition-colors touch-manipulation select-none ${torchEnabled ? "clay-btn-primary text-white shadow-[0_0_20px_rgba(240,122,91,0.55)] cursor-pointer" : facingMode === "environment" && torchSupported && !isFlippingCamera ? "clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6] cursor-pointer" : "clay-btn-soft opacity-45 cursor-not-allowed text-[#6B6259] dark:text-[#9A8E80]"}`,
                    children: torchEnabled ? /* @__PURE__ */ jsxRuntimeExports.jsx(Flashlight, { size: 19, className: "pointer-events-none" }) : /* @__PURE__ */ jsxRuntimeExports.jsx(FlashlightOff, { size: 19, className: "pointer-events-none" })
                  }
                ),
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "button",
                  {
                    type: "button",
                    onClick: () => void handleFlipCamera(),
                    disabled: isFlippingCamera,
                    "aria-label": facingMode === "environment" ? "Switch to front camera" : "Switch to rear camera",
                    "aria-busy": isFlippingCamera,
                    className: `min-h-[48px] min-w-[48px] rounded-full clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center touch-manipulation select-none ${isFlippingCamera ? "opacity-70 cursor-wait" : "cursor-pointer"}`,
                    children: /* @__PURE__ */ jsxRuntimeExports.jsx(
                      motion.span,
                      {
                        animate: { rotate: flipSpinDeg },
                        transition: SPRING_SNAPPY,
                        className: "inline-flex items-center justify-center pointer-events-none",
                        children: /* @__PURE__ */ jsxRuntimeExports.jsx(SwitchCamera, { size: 20, className: "pointer-events-none" })
                      }
                    )
                  }
                )
              ] })
            ]
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { children: cameraNotice && status !== "error" && /* @__PURE__ */ jsxRuntimeExports.jsx(
          motion.div,
          {
            initial: { opacity: 0, y: -6, scale: 0.96 },
            animate: { opacity: 1, y: 0, scale: 1 },
            exit: { opacity: 0, y: -6, scale: 0.96 },
            transition: { duration: 0.18, ease: EASE_OUT_EXPO },
            className: "relative z-30 mx-auto mt-1 px-3.5 py-1.5 rounded-full bg-black/65 text-[#FFFDF9] text-xs font-medium tracking-wide border border-white/15 pointer-events-none",
            children: cameraNotice
          }
        ) }),
        /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { children: status === "error" && /* @__PURE__ */ jsxRuntimeExports.jsx(
          motion.div,
          {
            initial: { opacity: 0, y: 14, scale: 0.96 },
            animate: { opacity: 1, y: 0, scale: 1 },
            exit: { opacity: 0, y: 8, scale: 0.96 },
            transition: { duration: 0.26, ease: EASE_OUT_EXPO },
            className: "relative z-30 [transform:translate3d(0,0,0)] px-6 my-auto",
            children: /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "max-w-xs mx-auto rounded-3xl clay-card p-6 text-center space-y-4", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-base font-display font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Camera unavailable" }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm text-[#6B6259] dark:text-[#A89C8E] leading-relaxed", children: errorMsg }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex gap-2.5 pt-1", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "button",
                  {
                    type: "button",
                    onClick: handleClose,
                    className: "flex-1 min-h-[48px] rounded-2xl clay-btn-soft text-sm font-medium text-[#1F1B18] dark:text-[#F4EEE6] touch-manipulation select-none cursor-pointer",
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
                    className: "flex-1 min-h-[48px] rounded-2xl clay-btn-primary text-sm font-semibold flex items-center justify-center gap-1.5 touch-manipulation select-none cursor-pointer",
                    children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(RotateCcw, { size: 15, className: "pointer-events-none" }),
                      "Retry"
                    ]
                  }
                )
              ] })
            ] })
          }
        ) }),
        /* @__PURE__ */ jsxRuntimeExports.jsxs(
          "footer",
          {
            style: {
              paddingTop: "16px",
              paddingBottom: "calc(max(env(safe-area-inset-bottom, 0px), 16px) + 16px)"
            },
            className: "relative z-30 [transform:translate3d(0,0,0)] px-5 space-y-5",
            children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { children: caption && status === "connected" && /* @__PURE__ */ jsxRuntimeExports.jsx(
                motion.div,
                {
                  initial: { opacity: 0, y: 10, scale: 0.98 },
                  animate: { opacity: 1, y: 0, scale: 1 },
                  exit: { opacity: 0, y: 6, scale: 0.98 },
                  transition: { duration: 0.22, ease: EASE_OUT_EXPO },
                  className: "max-w-md mx-auto rounded-3xl bg-[#FCFBF8]/95 dark:bg-[#231E1A]/95 text-[#1F1B18] dark:text-[#F4EEE6] shadow-xl px-4 py-3 border border-white/80 dark:border-[#3D342C]/80 pointer-events-none",
                  children: /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm font-medium leading-relaxed", children: caption })
                }
              ) }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "max-w-xs mx-auto flex items-center justify-around", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsxs(
                  "button",
                  {
                    type: "button",
                    onClick: handleToggleMute,
                    "aria-label": isMuted ? "Unmute microphone" : "Mute microphone",
                    className: "min-w-[72px] min-h-[76px] p-1 flex flex-col items-center justify-center gap-1.5 touch-manipulation select-none cursor-pointer",
                    children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(
                        "span",
                        {
                          className: `w-14 h-14 rounded-full flex items-center justify-center pointer-events-none ${isMuted ? "clay-btn-primary" : "clay-btn-soft text-[#1F1B18] dark:text-[#F4EEE6]"}`,
                          children: isMuted ? /* @__PURE__ */ jsxRuntimeExports.jsx(MicOff, { size: 20, className: "pointer-events-none" }) : /* @__PURE__ */ jsxRuntimeExports.jsx(Mic, { size: 20, className: "pointer-events-none" })
                        }
                      ),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] font-medium text-white/90 pointer-events-none", children: isMuted ? "Unmute" : "Mute" })
                    ]
                  }
                ),
                /* @__PURE__ */ jsxRuntimeExports.jsxs(
                  "button",
                  {
                    type: "button",
                    onClick: handleClose,
                    "aria-label": "End live camera session",
                    className: "min-w-[80px] min-h-[82px] p-1 flex flex-col items-center justify-center gap-1.5 touch-manipulation select-none cursor-pointer",
                    children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "w-16 h-16 rounded-full clay-btn-danger flex items-center justify-center pointer-events-none", children: /* @__PURE__ */ jsxRuntimeExports.jsx(PhoneOff, { size: 24, className: "pointer-events-none" }) }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] text-white font-semibold pointer-events-none", children: "End" })
                    ]
                  }
                ),
                onCaptureToChat && /* @__PURE__ */ jsxRuntimeExports.jsxs(
                  "button",
                  {
                    type: "button",
                    onClick: handleCaptureSnapshot,
                    "aria-label": "Capture photo to chat",
                    className: "min-w-[72px] min-h-[76px] p-1 flex flex-col items-center justify-center gap-1.5 touch-manipulation select-none cursor-pointer",
                    children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "w-14 h-14 rounded-full clay-btn-primary flex items-center justify-center pointer-events-none", children: /* @__PURE__ */ jsxRuntimeExports.jsx(Aperture, { size: 20, className: "pointer-events-none" }) }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] font-medium text-white/90 pointer-events-none", children: "Ask Photo" })
                    ]
                  }
                )
              ] })
            ]
          }
        )
      ]
    }
  );
};
export {
  LiveVisionMode,
  isOccludedDarkFrameRgba
};
