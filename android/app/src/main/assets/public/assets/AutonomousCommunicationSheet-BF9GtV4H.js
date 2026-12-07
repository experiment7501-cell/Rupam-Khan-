import { r as reactExports, j as jsxRuntimeExports, A as AnimatePresence, m as motion, R as React } from "./vendor-motion-DP5w9-55.js";
import { i as isNativeApp, ax as loadAutoPilotState, ay as getAutonomousMessagesFeed, az as loadContactLanguageMemories, aA as subscribeNativeCallEnded, aB as subscribeAutonomousMessages, aC as buildPersonalizedCallGreeting, au as MobileBottomSheet, Q as EASE_OUT_EXPO, h as haptics, S as SPRING_SNAPPY, $ as ClayEmptyState, aD as runCallVoiceSelfTest, aE as openOemPermissionScreen, aF as openNativeAutoPilotSettingsScreen, aG as evaluateVoiceOverrideCommand, aH as controlCallRecordingPlayback, aI as saveAutoPilotConfig, aJ as sendAutonomousMessageDraft, aK as dismissAutonomousMessageDraft, aL as fetchCallRecordingAudioData } from "./index-CqpOhrAQ.js";
import { C as ClaySegmentedControl } from "./ClayControls-DYeEmyJn.js";
import { C as ClaySelect } from "./ClaySelect-BdS3RCDH.js";
import { az as SlidersVertical, q as MessageSquare, V as Volume2, aA as User, S as ShieldCheck, aB as Play, n as Send, X, aC as Pause, u as RotateCcw, aD as SkipForward, ar as PhoneCall, T as Trash2, aE as ListChecks, l as Mic, H as ExternalLink, N as Smartphone, aF as ArrowLeft } from "./vendor-icons-gne75OZr.js";
import "./vendor-genai-CH9seXaF.js";
import "./vendor-markdown-Ck1ooA-F.js";
const HONORIFIC_OPTIONS = ["Sir", "Ma'am", "Bhai", "Boss", "None"];
const SUPPORTED_CHAT_APPS = [
  { pkg: "com.whatsapp", label: "WhatsApp" },
  { pkg: "com.whatsapp.w4b", label: "WhatsApp Business" },
  { pkg: "com.instagram.android", label: "Instagram" },
  { pkg: "com.instagram.lite", label: "Instagram Lite" },
  { pkg: "com.facebook.katana", label: "Facebook" },
  { pkg: "com.facebook.orca", label: "Messenger" },
  { pkg: "com.facebook.mlite", label: "Messenger Lite" },
  { pkg: "com.facebook.lite", label: "Facebook Lite" },
  { pkg: "org.telegram.messenger", label: "Telegram" },
  { pkg: "org.thunderdog.challegram", label: "Telegram X" },
  { pkg: "org.telegram.plus", label: "Plus Messenger" },
  { pkg: "org.telegram.messenger.web", label: "Telegram Web" },
  { pkg: "com.google.android.apps.messaging", label: "Google Messages" },
  { pkg: "com.samsung.android.messaging", label: "Samsung Messages" },
  { pkg: "org.thoughtcrime.securesms", label: "Signal" },
  { pkg: "com.snapchat.android", label: "Snapchat" },
  { pkg: "com.linkedin.android", label: "LinkedIn" }
];
const GREETING_PREVIEW_LANGUAGES = [
  { value: "hi-IN", label: "Hindi" },
  { value: "bn-IN", label: "Bengali" },
  { value: "en-IN", label: "English" },
  { value: "mr-IN", label: "Marathi" },
  { value: "ta-IN", label: "Tamil" },
  { value: "gu-IN", label: "Gujarati" },
  { value: "te-IN", label: "Telugu" },
  { value: "kn-IN", label: "Kannada" }
];
const RING_DELAY_PRESETS = [
  { label: "8s", value: 8 },
  { label: "12s", value: 12 },
  { label: "18s", value: 18 }
];
const SectionLabel = ({ children }) => /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "px-1.5 text-[11px] font-semibold uppercase tracking-wider text-[#5E544B] dark:text-[#C9BEB0]", children });
const ClayToggleRow = React.memo(
  ({ title, description, checked, onChange }) => /* @__PURE__ */ jsxRuntimeExports.jsxs(
    "button",
    {
      type: "button",
      role: "switch",
      "aria-checked": checked,
      onClick: () => {
        haptics.light();
        onChange(!checked);
      },
      className: "w-full min-h-[56px] px-4 py-3 flex items-center justify-between gap-4 text-left hover:bg-[#1F1B18]/[0.025] dark:hover:bg-[#F4EEE6]/[0.045] transition-colors",
      children: [
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0 flex-1", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: title }),
          /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 leading-snug", children: description })
        ] }),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "span",
          {
            className: `w-12 h-7 rounded-full p-1 transition-colors duration-150 shrink-0 flex items-center justify-start ${checked ? "clay-btn-teal" : "clay-switch-off"}`,
            children: /* @__PURE__ */ jsxRuntimeExports.jsx(
              motion.span,
              {
                initial: false,
                animate: { x: checked ? 20 : 0 },
                transition: SPRING_SNAPPY,
                className: "w-5 h-5 rounded-full bg-[#FFFDF9] dark:bg-[#F4EEE6] shadow-[0_1px_3px_rgba(31,27,24,0.28)] transform-gpu"
              }
            )
          }
        )
      ]
    }
  )
);
ClayToggleRow.displayName = "ClayToggleRow";
const AutonomousCommunicationSheet = ({
  isOpen,
  onClose,
  onBackToSettings,
  onSpeakText
}) => {
  var _a, _b, _c, _d, _e, _f, _g;
  const [state, setState] = reactExports.useState(null);
  const [nameInput, setNameInput] = reactExports.useState("");
  const [honorificInput, setHonorificInput] = reactExports.useState("Sir");
  const [assistantInput, setAssistantInput] = reactExports.useState("JARVIS");
  const [activeTab, setActiveTab] = reactExports.useState("controls");
  const [greetingPreviewLang, setGreetingPreviewLang] = reactExports.useState("hi-IN");
  const identityInitializedRef = reactExports.useRef(false);
  const [contactMemories, setContactMemories] = reactExports.useState([]);
  const [playingRecordingId, setPlayingRecordingId] = reactExports.useState(null);
  const [expandedTranscriptIds, setExpandedTranscriptIds] = reactExports.useState({});
  const [playbackNotice, setPlaybackNotice] = reactExports.useState(null);
  const [messagesFeed, setMessagesFeed] = reactExports.useState([]);
  const [listenerConnected, setListenerConnected] = reactExports.useState(false);
  const [draftEdits, setDraftEdits] = reactExports.useState({});
  const [draftBusyKey, setDraftBusyKey] = reactExports.useState(null);
  const [draftNotice, setDraftNotice] = reactExports.useState(null);
  const [voiceTestBusy, setVoiceTestBusy] = reactExports.useState(false);
  const [voiceTestResult, setVoiceTestResult] = reactExports.useState(null);
  const inlineAudioRef = reactExports.useRef(null);
  const inlineAudioUrlRef = reactExports.useRef(null);
  const nativeAndroid = isNativeApp();
  const stopInlineRecordingPlayback = reactExports.useCallback(() => {
    if (inlineAudioRef.current) {
      try {
        inlineAudioRef.current.onended = null;
        inlineAudioRef.current.onerror = null;
        inlineAudioRef.current.pause();
        inlineAudioRef.current.src = "";
      } catch {
      }
      inlineAudioRef.current = null;
    }
    if (inlineAudioUrlRef.current) {
      try {
        URL.revokeObjectURL(inlineAudioUrlRef.current);
      } catch {
      }
      inlineAudioUrlRef.current = null;
    }
    setPlayingRecordingId(null);
  }, []);
  const refreshState = reactExports.useCallback(async () => {
    const [loaded, feedRes] = await Promise.all([
      loadAutoPilotState(),
      getAutonomousMessagesFeed()
    ]);
    setState(loaded);
    setMessagesFeed(feedRes.messages);
    setListenerConnected(feedRes.listenerConnected);
    if (!identityInitializedRef.current) {
      setNameInput(loaded.userName || "");
      setHonorificInput(loaded.userHonorific || "None");
      setAssistantInput(loaded.assistantName || "JARVIS");
      identityInitializedRef.current = true;
    }
    setContactMemories(loadContactLanguageMemories());
  }, []);
  reactExports.useEffect(() => {
    if (!isOpen) {
      stopInlineRecordingPlayback();
      return;
    }
    void refreshState();
    const unsubEnded = subscribeNativeCallEnded(() => {
      void refreshState();
    });
    const unsubMsgs = subscribeAutonomousMessages((incomingItem) => {
      setMessagesFeed((prev) => {
        const filtered = prev.filter(
          (m) => !(m.key === incomingItem.key && m.timestampMs === incomingItem.timestampMs)
        );
        return [incomingItem, ...filtered].slice(0, 40);
      });
    });
    const timer = window.setInterval(() => {
      if (typeof document !== "undefined" && document.visibilityState === "hidden") {
        return;
      }
      void refreshState();
    }, 4e3);
    const onVisibilityChange = () => {
      if (document.visibilityState === "visible") {
        void refreshState();
      }
    };
    const onWindowFocus = () => {
      void refreshState();
    };
    document.addEventListener("visibilitychange", onVisibilityChange);
    window.addEventListener("focus", onWindowFocus);
    return () => {
      unsubEnded();
      unsubMsgs();
      window.clearInterval(timer);
      document.removeEventListener("visibilitychange", onVisibilityChange);
      window.removeEventListener("focus", onWindowFocus);
    };
  }, [isOpen, refreshState, stopInlineRecordingPlayback]);
  reactExports.useEffect(() => () => stopInlineRecordingPlayback(), [stopInlineRecordingPlayback]);
  const handleIdentitySave = async (nextName, nextHon, nextAssistant) => {
    const cleanHon = nextHon === "None" ? "" : nextHon;
    const updated = await saveAutoPilotConfig({
      userName: nextName,
      userHonorific: cleanHon,
      assistantName: nextAssistant
    });
    setState(updated);
  };
  const handleToggleMessaging = async (enabled) => {
    const updated = await saveAutoPilotConfig({ autoPilotEnabled: enabled });
    setState(updated);
  };
  const handleToggleCallAssistant = async (enabled) => {
    const updated = await saveAutoPilotConfig({ callAssistantEnabled: enabled });
    setState(updated);
  };
  const handleMessagingModeChange = async (mode) => {
    const updated = await saveAutoPilotConfig({ messagingMode: mode });
    setState(updated);
  };
  const handlePickupDelayChange = async (seconds) => {
    const clamped = Math.max(5, Math.min(25, Math.round(seconds)));
    const updated = await saveAutoPilotConfig({ pickupDelaySeconds: clamped });
    setState(updated);
  };
  const handleToggleAppWhitelist = async (pkg) => {
    if (!state) return;
    const exists = state.whitelistedPackages.includes(pkg);
    const nextList = exists ? state.whitelistedPackages.filter((item) => item !== pkg) : [...state.whitelistedPackages, pkg];
    const updated = await saveAutoPilotConfig({ whitelistedPackages: nextList });
    setState(updated);
  };
  const handleVoiceOverrideToggle = async (activate) => {
    const res = await evaluateVoiceOverrideCommand({
      active: activate,
      reason: activate ? "Activated from Autonomous Communication settings" : "Deactivated from Autonomous Communication settings"
    });
    setState(res.config);
    if (res.spokenConfirmation && onSpeakText) {
      onSpeakText(res.spokenConfirmation);
    }
  };
  const handlePlaybackCommand = async (action, recordingId) => {
    haptics.light();
    if (action === "pause" || action === "delete") {
      stopInlineRecordingPlayback();
    }
    await controlCallRecordingPlayback(action, recordingId);
    await refreshState();
  };
  const handleTogglePlayRecording = async (rec) => {
    haptics.light();
    setPlaybackNotice(null);
    if (playingRecordingId === rec.id) {
      stopInlineRecordingPlayback();
      await controlCallRecordingPlayback("pause", rec.id);
      return;
    }
    stopInlineRecordingPlayback();
    if (nativeAndroid) {
      const audioRes = await fetchCallRecordingAudioData(rec.id, rec.filePath);
      if (audioRes.ok && audioRes.audioBase64) {
        try {
          const bin = atob(audioRes.audioBase64);
          const bytes = new Uint8Array(bin.length);
          for (let i = 0; i < bin.length; i += 1) {
            bytes[i] = bin.charCodeAt(i);
          }
          const blob = new Blob([bytes], { type: audioRes.mimeType || "audio/wav" });
          const url = URL.createObjectURL(blob);
          inlineAudioUrlRef.current = url;
          const audio = new Audio(url);
          inlineAudioRef.current = audio;
          setPlayingRecordingId(rec.id);
          audio.onended = () => {
            stopInlineRecordingPlayback();
          };
          audio.onerror = () => {
            stopInlineRecordingPlayback();
            void controlCallRecordingPlayback("play", rec.id);
          };
          await audio.play();
          void controlCallRecordingPlayback("mark_briefed", rec.id).then(() => refreshState());
          return;
        } catch {
          stopInlineRecordingPlayback();
        }
      }
    }
    await controlCallRecordingPlayback("play", rec.id);
    if (!nativeAndroid) {
      setPlaybackNotice("Native call audio files are stored on the Android device.");
    }
    await refreshState();
  };
  const toggleTranscriptExpanded = (recId) => {
    haptics.light();
    setExpandedTranscriptIds((prev) => ({ ...prev, [recId]: !prev[recId] }));
  };
  const handleApproveDraft = async (item) => {
    haptics.medium();
    setDraftBusyKey(item.key);
    setDraftNotice(null);
    const edited = (draftEdits[item.key] ?? item.generatedReply).trim();
    const res = await sendAutonomousMessageDraft(item.key, edited);
    setDraftBusyKey(null);
    if (!res.success) {
      setDraftNotice(res.message);
    } else {
      setDraftEdits((prev) => {
        const next = { ...prev };
        delete next[item.key];
        return next;
      });
    }
    await refreshState();
  };
  const handleDismissDraft = async (item) => {
    haptics.light();
    setDraftBusyKey(item.key);
    await dismissAutonomousMessageDraft(item.key);
    setDraftBusyKey(null);
    await refreshState();
  };
  const unbriefedCount = ((_a = state == null ? void 0 : state.briefing) == null ? void 0 : _a.unbriefedCount) || 0;
  const recentCalls = ((_b = state == null ? void 0 : state.briefing) == null ? void 0 : _b.recentCalls) || [];
  const pendingDrafts = reactExports.useMemo(
    () => messagesFeed.filter((m) => m.status === "queued_draft"),
    [messagesFeed]
  );
  const messageHistory = reactExports.useMemo(
    () => messagesFeed.filter((m) => m.status !== "queued_draft"),
    [messagesFeed]
  );
  const isOverrideOn = Boolean(state == null ? void 0 : state.voiceOverrideActive);
  const pickupDelaySeconds = (state == null ? void 0 : state.pickupDelaySeconds) ?? 12;
  const delaySliderPct = `${(pickupDelaySeconds - 5) / 20 * 100}%`;
  const enabledAppCount = ((_c = state == null ? void 0 : state.whitelistedPackages) == null ? void 0 : _c.length) ?? 0;
  const tabOptions = reactExports.useMemo(
    () => [
      { value: "controls", label: "Rules", icon: /* @__PURE__ */ jsxRuntimeExports.jsx(SlidersVertical, { size: 12 }) },
      {
        value: "messages",
        label: "Msgs",
        icon: /* @__PURE__ */ jsxRuntimeExports.jsx(MessageSquare, { size: 12 }),
        badge: pendingDrafts.length > 0 ? String(pendingDrafts.length) : void 0
      },
      {
        value: "calls",
        label: "Calls",
        icon: /* @__PURE__ */ jsxRuntimeExports.jsx(Volume2, { size: 12 }),
        badge: unbriefedCount > 0 ? String(unbriefedCount) : void 0
      },
      { value: "identity", label: "Profile", icon: /* @__PURE__ */ jsxRuntimeExports.jsx(User, { size: 12 }) },
      { value: "permissions", label: "Device", icon: /* @__PURE__ */ jsxRuntimeExports.jsx(ShieldCheck, { size: 12 }) }
    ],
    [unbriefedCount, pendingDrafts.length]
  );
  const liveGreetingPreview = buildPersonalizedCallGreeting(
    nameInput.trim() || "User",
    honorificInput === "None" ? "" : honorificInput,
    assistantInput.trim() || "JARVIS",
    greetingPreviewLang
  );
  const headerBackButton = onBackToSettings ? /* @__PURE__ */ jsxRuntimeExports.jsxs(
    "button",
    {
      type: "button",
      onClick: () => {
        haptics.light();
        onBackToSettings();
      },
      "aria-label": "Back to Settings",
      className: "min-h-[44px] px-3 rounded-2xl clay-btn-soft flex items-center gap-1.5 text-xs font-semibold text-[#5A5148] dark:text-[#C9BEB0]",
      children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx(ArrowLeft, { size: 15 }),
        /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Settings" })
      ]
    }
  ) : void 0;
  return /* @__PURE__ */ jsxRuntimeExports.jsx(
    MobileBottomSheet,
    {
      isOpen,
      onClose,
      title: "Autonomous Communication",
      subtitle: "Voice calls, messaging replies & regional language adaptation",
      headerAction: headerBackButton,
      maxHeightClass: "max-h-[88dvh]",
      children: /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-4 pb-2", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { initial: false, children: isOverrideOn && /* @__PURE__ */ jsxRuntimeExports.jsxs(
          motion.div,
          {
            initial: { opacity: 0, y: -6 },
            animate: { opacity: 1, y: 0 },
            exit: { opacity: 0, y: -6 },
            transition: { duration: 0.2, ease: EASE_OUT_EXPO },
            className: "rounded-3xl clay-card p-4 border border-[#DC5537]/30 dark:border-[#F07A5B]/35 flex items-center justify-between gap-3",
            children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0 flex-1", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#C94B30] dark:text-[#F5A087]", children: "Voice Override Active" }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 leading-snug", children: (state == null ? void 0 : state.voiceOverrideReason) || "Handling incoming calls and messages autonomously." })
              ] }),
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "button",
                {
                  type: "button",
                  onClick: () => {
                    haptics.medium();
                    void handleVoiceOverrideToggle(false);
                  },
                  className: "min-h-[38px] px-3.5 rounded-xl clay-btn-primary text-xs font-semibold whitespace-nowrap shrink-0",
                  children: "Turn Off"
                }
              )
            ]
          }
        ) }),
        unbriefedCount > 0 && ((_d = state == null ? void 0 : state.briefing) == null ? void 0 : _d.proactivePromptText) && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card p-4 border border-[#2C6769]/25 dark:border-[#63BEB9]/30 space-y-2.5", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-xs font-semibold text-[#2C6769] dark:text-[#63BEB9]", children: [
              unbriefedCount,
              " New Recorded Call",
              unbriefedCount > 1 ? "s" : ""
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs(
              "button",
              {
                type: "button",
                onClick: () => void handlePlaybackCommand("play"),
                className: "min-h-[34px] px-3 rounded-xl clay-btn-teal text-xs font-semibold inline-flex items-center gap-1.5 whitespace-nowrap shrink-0",
                children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx(Play, { size: 12 }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Play" })
                ]
              }
            )
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#5E544B] dark:text-[#D4C9BC] leading-relaxed", children: state.briefing.proactivePromptText })
        ] }),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          ClaySegmentedControl,
          {
            value: activeTab,
            options: tabOptions,
            onChange: setActiveTab,
            ariaLabel: "Autonomous Communication sections",
            accent: "teal",
            size: "sm"
          }
        ),
        activeTab === "controls" && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-5", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "Automation Rules" }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.08] overflow-hidden", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                ClayToggleRow,
                {
                  title: "Voice Override Mode",
                  description: "Immediately handle all calls and messages autonomously, overriding individual toggles",
                  checked: isOverrideOn,
                  onChange: (val) => void handleVoiceOverrideToggle(val)
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  ClayToggleRow,
                  {
                    title: "Autonomous Messaging",
                    description: "Monitor incoming chat notifications and compose context-aware replies",
                    checked: Boolean(state == null ? void 0 : state.autoPilotEnabled),
                    onChange: (val) => void handleToggleMessaging(val)
                  }
                ),
                /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "px-4 pb-3.5 pt-0.5", children: /* @__PURE__ */ jsxRuntimeExports.jsx(
                  ClaySegmentedControl,
                  {
                    value: (state == null ? void 0 : state.messagingMode) || "ask_before_replying",
                    options: [
                      { value: "ask_before_replying", label: "Ask Before Replying" },
                      { value: "full_autonomous", label: "Full Auto-Reply" }
                    ],
                    onChange: (mode) => void handleMessagingModeChange(mode),
                    ariaLabel: "Autonomous messaging reply mode",
                    accent: "teal",
                    size: "sm"
                  }
                ) })
              ] }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  ClayToggleRow,
                  {
                    title: "Autonomous Incoming Calls",
                    description: "Answer missed calls automatically and capture a spoken summary",
                    checked: Boolean(state == null ? void 0 : state.callAssistantEnabled),
                    onChange: (val) => void handleToggleCallAssistant(val)
                  }
                ),
                /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "px-4 pb-4 pt-0.5", children: /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl clay-inset px-3.5 py-3 space-y-2.5", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]", children: "Auto-Answer Ring Delay" }),
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "text-[11px] font-mono tabular-nums font-semibold px-2 py-0.5 rounded-lg bg-[#2C6769]/12 dark:bg-[#63BEB9]/16 text-[#2C6769] dark:text-[#63BEB9]", children: [
                      pickupDelaySeconds,
                      "s"
                    ] })
                  ] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "py-1 flex items-center", children: /* @__PURE__ */ jsxRuntimeExports.jsx(
                    "input",
                    {
                      type: "range",
                      min: 5,
                      max: 25,
                      step: 1,
                      value: pickupDelaySeconds,
                      "aria-label": "Auto-answer ring delay in seconds",
                      style: {
                        "--slider-pct": delaySliderPct
                      },
                      onChange: (e) => void handlePickupDelayChange(Number(e.target.value)),
                      className: "clay-slider"
                    }
                  ) }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "grid grid-cols-3 gap-1.5", children: RING_DELAY_PRESETS.map((preset) => {
                    const isSelected = pickupDelaySeconds === preset.value;
                    return /* @__PURE__ */ jsxRuntimeExports.jsx(
                      "button",
                      {
                        type: "button",
                        onClick: () => {
                          haptics.light();
                          void handlePickupDelayChange(preset.value);
                        },
                        className: `min-h-[40px] rounded-xl text-xs font-mono tabular-nums font-semibold transition-colors ${isSelected ? "clay-btn-teal" : "clay-btn-soft text-[#5E544B] dark:text-[#C9BEB0]"}`,
                        children: preset.label
                      },
                      preset.value
                    );
                  }) })
                ] }) })
              ] })
            ] })
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between px-1.5", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] font-semibold uppercase tracking-wider text-[#7A7066] dark:text-[#9A8E80]", children: "Monitored Messaging Apps" }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "text-[11px] font-mono tabular-nums font-semibold text-[#2C6769] dark:text-[#63BEB9]", children: [
                enabledAppCount,
                " active"
              ] })
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "rounded-3xl clay-card divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.08] overflow-hidden", children: SUPPORTED_CHAT_APPS.map((app) => {
              const checked = Boolean(state == null ? void 0 : state.whitelistedPackages.includes(app.pkg));
              return /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "button",
                {
                  type: "button",
                  role: "switch",
                  "aria-checked": checked,
                  onClick: () => {
                    haptics.light();
                    void handleToggleAppWhitelist(app.pkg);
                  },
                  className: "w-full min-h-[52px] px-4 py-2.5 flex items-center justify-between gap-3 text-left hover:bg-[#1F1B18]/[0.025] dark:hover:bg-[#F4EEE6]/[0.045] transition-colors",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-sm font-medium text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: app.label }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx(
                      "span",
                      {
                        className: `w-12 h-7 rounded-full p-1 transition-colors duration-150 shrink-0 flex items-center justify-start ${checked ? "clay-btn-teal" : "clay-switch-off"}`,
                        children: /* @__PURE__ */ jsxRuntimeExports.jsx(
                          motion.span,
                          {
                            initial: false,
                            animate: { x: checked ? 20 : 0 },
                            transition: SPRING_SNAPPY,
                            className: "w-5 h-5 rounded-full bg-[#FFFDF9] dark:bg-[#F4EEE6] shadow-[0_1px_3px_rgba(31,27,24,0.28)] transform-gpu"
                          }
                        )
                      }
                    )
                  ]
                },
                app.pkg
              );
            }) })
          ] })
        ] }),
        activeTab === "messages" && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-5", children: [
          draftNotice && /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#C94B30] dark:text-[#F5A087] px-1.5", children: draftNotice }),
          pendingDrafts.length > 0 && /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between px-1.5", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs(SectionLabel, { children: [
                "Pending Drafts (",
                pendingDrafts.length,
                ")"
              ] }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] text-[#5E544B] dark:text-[#C9BEB0]", children: "Roman Hinglish / Benglish / English" })
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "space-y-3", children: pendingDrafts.map((item) => {
              const replyValue = draftEdits[item.key] ?? item.generatedReply;
              const isBusy = draftBusyKey === item.key;
              return /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "div",
                {
                  className: "rounded-3xl clay-card p-4 space-y-3 border border-[#2C6769]/20 dark:border-[#63BEB9]/25",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-1", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2", children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: item.senderName }),
                        /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] font-medium text-[#2C6769] dark:text-[#63BEB9] shrink-0", children: item.appLabel })
                      ] }),
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-[11px] font-mono tabular-nums text-[#6B6259] dark:text-[#A89C8E]", children: [
                        item.language,
                        " · ",
                        item.relationship,
                        " · ",
                        item.urgency,
                        item.intent ? ` · ${item.intent}` : ""
                      ] })
                    ] }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "rounded-2xl clay-inset px-3.5 py-2.5", children: /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#3A342E] dark:text-[#DED4C8] leading-relaxed whitespace-pre-line", children: item.messageText }) }),
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-1.5", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(
                        "label",
                        {
                          htmlFor: `draft-reply-${item.key}`,
                          className: "text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]",
                          children: "JARVIS Analyzed Reply Draft"
                        }
                      ),
                      /* @__PURE__ */ jsxRuntimeExports.jsx(
                        "textarea",
                        {
                          id: `draft-reply-${item.key}`,
                          rows: 2,
                          value: replyValue,
                          onChange: (e) => setDraftEdits((prev) => ({ ...prev, [item.key]: e.target.value })),
                          className: "w-full px-3.5 py-2.5 rounded-2xl text-xs sm:text-sm clay-input resize-none leading-relaxed"
                        }
                      )
                    ] }),
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsxs(
                        "button",
                        {
                          type: "button",
                          disabled: isBusy || !replyValue.trim(),
                          onClick: () => void handleApproveDraft(item),
                          className: "flex-1 min-h-[44px] px-3.5 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-1.5 disabled:opacity-45",
                          children: [
                            /* @__PURE__ */ jsxRuntimeExports.jsx(Send, { size: 13 }),
                            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: isBusy ? "Sending..." : "Approve & Send" })
                          ]
                        }
                      ),
                      /* @__PURE__ */ jsxRuntimeExports.jsxs(
                        "button",
                        {
                          type: "button",
                          disabled: isBusy,
                          onClick: () => void handleDismissDraft(item),
                          "aria-label": "Dismiss reply draft",
                          className: "min-h-[44px] px-3.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#5E544B] dark:text-[#C9BEB0] inline-flex items-center justify-center gap-1",
                          children: [
                            /* @__PURE__ */ jsxRuntimeExports.jsx(X, { size: 13 }),
                            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Dismiss" })
                          ]
                        }
                      )
                    ] })
                  ]
                },
                `${item.key}-${item.timestampMs}`
              );
            }) })
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between px-1.5", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "Smart Messaging Activity" }),
              nativeAndroid && /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] text-[#5E544B] dark:text-[#C9BEB0]", children: listenerConnected ? "Monitor Ready" : "Grant Notification Access" })
            ] }),
            messageHistory.length === 0 && pendingDrafts.length === 0 ? /* @__PURE__ */ jsxRuntimeExports.jsx(
              ClayEmptyState,
              {
                icon: /* @__PURE__ */ jsxRuntimeExports.jsx(MessageSquare, { size: 20 }),
                title: "No autonomous message activity yet",
                description: "Incoming messages across WhatsApp, Instagram, Facebook, Messenger, Telegram, and SMS will be analyzed here in Romanized Hinglish, Benglish, or English—with groups, OTPs, and promos automatically skipped.",
                accent: "teal"
              }
            ) : messageHistory.length === 0 ? null : /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "space-y-3", children: messageHistory.map((item) => {
              const statusText = item.status === "auto_sent" ? "Auto-Replied" : item.status === "approved_sent" ? "Approved & Sent" : item.status === "skipped" ? "Skipped" : "Received";
              return /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "div",
                {
                  className: "rounded-3xl clay-card p-4 space-y-2",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-start justify-between gap-2", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: item.senderName }),
                        /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-[11px] font-mono tabular-nums text-[#6B6259] dark:text-[#A89C8E]", children: [
                          item.appLabel,
                          " · ",
                          item.language,
                          " · ",
                          item.relationship,
                          " ·",
                          " ",
                          /* @__PURE__ */ jsxRuntimeExports.jsx(
                            "span",
                            {
                              className: item.status === "auto_sent" || item.status === "approved_sent" ? "text-[#2C6769] dark:text-[#63BEB9] font-semibold" : "",
                              children: statusText
                            }
                          )
                        ] })
                      ] }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] font-mono tabular-nums text-[#7A7066] dark:text-[#9A8E80] shrink-0", children: new Date(item.timestampMs).toLocaleTimeString([], {
                        hour: "2-digit",
                        minute: "2-digit"
                      }) })
                    ] }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#5E544B] dark:text-[#D4C9BC] leading-relaxed whitespace-pre-line", children: item.messageText }),
                    item.generatedReply ? /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl clay-inset px-3.5 py-2.5 space-y-0.5", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9]", children: [
                        assistantInput || "JARVIS",
                        " Reply"
                      ] }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#1F1B18] dark:text-[#F4EEE6] leading-relaxed", children: item.generatedReply })
                    ] }) : item.skipReason ? /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#7A7066] dark:text-[#9A8E80]", children: item.skipReason }) : null
                  ]
                },
                `${item.key}-${item.timestampMs}`
              );
            }) })
          ] })
        ] }),
        activeTab === "calls" && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-5", children: [
          recentCalls.length > 0 && /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "Audio Playback" }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card p-4 space-y-3", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "flex items-center justify-between gap-2", children: /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("h3", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Call Recordings" }),
                /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5", children: [
                  recentCalls.length,
                  " saved recording",
                  recentCalls.length > 1 ? "s" : ""
                ] })
              ] }) }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "grid grid-cols-4 gap-2", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsxs(
                  "button",
                  {
                    type: "button",
                    onClick: () => void handlePlaybackCommand("play"),
                    className: "min-h-[44px] px-2.5 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-1.5",
                    children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(Play, { size: 13 }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Play" })
                    ]
                  }
                ),
                /* @__PURE__ */ jsxRuntimeExports.jsxs(
                  "button",
                  {
                    type: "button",
                    onClick: () => void handlePlaybackCommand("pause"),
                    className: "min-h-[44px] px-2.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-1.5",
                    children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(Pause, { size: 13 }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Pause" })
                    ]
                  }
                ),
                /* @__PURE__ */ jsxRuntimeExports.jsxs(
                  "button",
                  {
                    type: "button",
                    onClick: () => void handlePlaybackCommand("replay"),
                    className: "min-h-[44px] px-2.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-1.5",
                    children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(RotateCcw, { size: 13 }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Replay" })
                    ]
                  }
                ),
                /* @__PURE__ */ jsxRuntimeExports.jsxs(
                  "button",
                  {
                    type: "button",
                    onClick: () => void handlePlaybackCommand("next"),
                    className: "min-h-[44px] px-2.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-1.5",
                    children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(SkipForward, { size: 13 }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Next" })
                    ]
                  }
                )
              ] })
            ] })
          ] }),
          contactMemories.length > 0 && /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between px-1.5", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] font-semibold uppercase tracking-wider text-[#7A7066] dark:text-[#9A8E80]", children: "Learned Contact Languages" }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "text-[11px] font-mono tabular-nums font-semibold text-[#2C6769] dark:text-[#63BEB9]", children: [
                contactMemories.length,
                " saved"
              ] })
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "rounded-3xl clay-card divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.08] overflow-hidden", children: contactMemories.slice(0, 6).map((mem) => /* @__PURE__ */ jsxRuntimeExports.jsxs(
              "div",
              {
                className: "px-4 py-3 flex items-center justify-between gap-3 text-xs",
                children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: mem.contactName || mem.normalizedNumber }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate", children: mem.telecomCircle })
                  ] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "font-mono text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9] shrink-0", children: [
                    mem.preferredLanguage,
                    " · SIM ",
                    mem.lastUsedSimSlot
                  ] })
                ]
              },
              mem.normalizedNumber
            )) })
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "Call History" }),
            playbackNotice && /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] px-1.5", children: playbackNotice }),
            recentCalls.length === 0 ? /* @__PURE__ */ jsxRuntimeExports.jsx(
              ClayEmptyState,
              {
                icon: /* @__PURE__ */ jsxRuntimeExports.jsx(PhoneCall, { size: 20 }),
                title: "No autonomous calls recorded yet",
                description: "Completed incoming and outgoing autonomous calls will appear here with recordings and action items.",
                accent: "teal"
              }
            ) : /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "space-y-3", children: recentCalls.map((rec) => {
              const isPlayingThis = playingRecordingId === rec.id;
              const transcriptList = Array.isArray(rec.transcript) ? rec.transcript : [];
              const isTranscriptOpen = Boolean(expandedTranscriptIds[rec.id]);
              return /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card p-4 space-y-2.5", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-start justify-between gap-3", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0 space-y-0.5", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2 flex-wrap", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: rec.callerName || rec.phoneNumber }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9]", children: rec.direction === "OUTBOUND" ? "Outgoing" : "Incoming" }),
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "text-[11px] font-mono tabular-nums text-[#5E544B] dark:text-[#C9BEB0]", children: [
                        "· ",
                        rec.durationSeconds,
                        "s"
                      ] }),
                      !rec.isBriefed && /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] font-semibold text-[#C94B30] dark:text-[#F5A087]", children: "· New" })
                    ] }),
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-xs font-mono tabular-nums text-[#5E544B] dark:text-[#C9BEB0]", children: [
                      rec.phoneNumber,
                      " · ",
                      rec.telecomCircle || "Regional",
                      " ·",
                      " ",
                      rec.detectedLanguage,
                      " · SIM ",
                      rec.simSlot
                    ] })
                  ] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2 shrink-0", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx(
                      "button",
                      {
                        type: "button",
                        onClick: () => void handleTogglePlayRecording(rec),
                        "aria-label": isPlayingThis ? "Pause call recording" : "Play call recording",
                        className: "w-11 h-11 rounded-xl clay-btn-teal flex items-center justify-center",
                        children: isPlayingThis ? /* @__PURE__ */ jsxRuntimeExports.jsx(Pause, { size: 15 }) : /* @__PURE__ */ jsxRuntimeExports.jsx(Play, { size: 15 })
                      }
                    ),
                    /* @__PURE__ */ jsxRuntimeExports.jsx(
                      "button",
                      {
                        type: "button",
                        onClick: () => void handlePlaybackCommand("delete", rec.id),
                        "aria-label": "Delete call recording",
                        className: "w-11 h-11 rounded-xl clay-btn-soft flex items-center justify-center text-[#5E544B] hover:text-[#CA3838] dark:text-[#C9BEB0] dark:hover:text-[#F58585]",
                        children: /* @__PURE__ */ jsxRuntimeExports.jsx(Trash2, { size: 15 })
                      }
                    )
                  ] })
                ] }),
                rec.summaryText && /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#3A342E] dark:text-[#DED4C8] leading-relaxed", children: rec.summaryText }),
                Array.isArray(rec.actionItems) && rec.actionItems.length > 0 && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl clay-inset p-3 space-y-1.5", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-1.5 text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9]", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx(ListChecks, { size: 13 }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Action Items" })
                  ] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("ul", { className: "space-y-1 pl-4 list-disc text-xs text-[#5E544B] dark:text-[#D4C9BC]", children: rec.actionItems.map((item, idx) => /* @__PURE__ */ jsxRuntimeExports.jsx("li", { children: item }, idx)) })
                ] }),
                transcriptList.length > 0 && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-2", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx(
                    "button",
                    {
                      type: "button",
                      onClick: () => toggleTranscriptExpanded(rec.id),
                      className: "min-h-[34px] px-3 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9]",
                      children: isTranscriptOpen ? `Hide Transcript (${transcriptList.length})` : `View Transcript (${transcriptList.length})`
                    }
                  ),
                  isTranscriptOpen && /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "rounded-2xl clay-inset p-3 space-y-2 max-h-52 overflow-y-auto custom-scrollbar", children: transcriptList.map((turn, tIdx) => /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "text-xs leading-relaxed", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsxs(
                      "span",
                      {
                        className: `font-semibold mr-1.5 ${turn.speaker === "JARVIS" ? "text-[#2C6769] dark:text-[#63BEB9]" : "text-[#C94B30] dark:text-[#F07A5B]"}`,
                        children: [
                          turn.speaker === "JARVIS" ? assistantInput || "JARVIS" : rec.callerName || "Caller",
                          ":"
                        ]
                      }
                    ),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[#3A342E] dark:text-[#DED4C8]", children: turn.text })
                  ] }, `${turn.timestampMs}-${tIdx}`)) })
                ] })
              ] }, rec.id);
            }) })
          ] })
        ] }),
        activeTab === "identity" && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-5", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "Personalization" }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card p-4 space-y-4", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-1.5", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "label",
                  {
                    htmlFor: "auto-identity-name",
                    className: "text-xs font-semibold text-[#5E544B] dark:text-[#C9BEB0]",
                    children: "Your Name"
                  }
                ),
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "input",
                  {
                    id: "auto-identity-name",
                    type: "text",
                    value: nameInput,
                    onChange: (e) => {
                      const next = e.target.value;
                      setNameInput(next);
                      void handleIdentitySave(next, honorificInput, assistantInput);
                    },
                    placeholder: "Enter your name",
                    className: "w-full min-h-[44px] px-3.5 py-2 rounded-2xl text-sm clay-input"
                  }
                )
              ] }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-1.5", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-xs font-semibold text-[#5E544B] dark:text-[#C9BEB0] block", children: "Preferred Honorific" }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "grid grid-cols-5 gap-1.5", children: HONORIFIC_OPTIONS.map((hon) => {
                  const selected = honorificInput.toLowerCase() === hon.toLowerCase() || hon === "None" && !honorificInput;
                  return /* @__PURE__ */ jsxRuntimeExports.jsx(
                    "button",
                    {
                      type: "button",
                      "aria-pressed": selected,
                      onClick: () => {
                        haptics.light();
                        setHonorificInput(hon);
                        void handleIdentitySave(nameInput, hon, assistantInput);
                      },
                      className: `min-h-[40px] px-2 rounded-xl text-xs font-semibold transition-colors ${selected ? "clay-btn-teal text-white" : "clay-btn-soft text-[#4E463F] dark:text-[#D4C9BC]"}`,
                      children: hon
                    },
                    hon
                  );
                }) })
              ] }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-1.5", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "label",
                  {
                    htmlFor: "auto-identity-assistant",
                    className: "text-xs font-semibold text-[#5E544B] dark:text-[#C9BEB0]",
                    children: "Assistant Name"
                  }
                ),
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "input",
                  {
                    id: "auto-identity-assistant",
                    type: "text",
                    value: assistantInput,
                    onChange: (e) => {
                      const next = e.target.value;
                      setAssistantInput(next);
                      void handleIdentitySave(nameInput, honorificInput, next);
                    },
                    placeholder: "Enter assistant name",
                    className: "w-full min-h-[44px] px-3.5 py-2 rounded-2xl text-sm clay-input"
                  }
                )
              ] })
            ] })
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "Call Opening Preview" }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card p-4 space-y-3", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-3", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "min-w-0 flex-1", children: /* @__PURE__ */ jsxRuntimeExports.jsx(
                  ClaySelect,
                  {
                    value: greetingPreviewLang,
                    options: GREETING_PREVIEW_LANGUAGES,
                    onChange: setGreetingPreviewLang,
                    ariaLabel: "Preview greeting language",
                    variant: "inset",
                    compact: true
                  }
                ) }),
                onSpeakText && /* @__PURE__ */ jsxRuntimeExports.jsxs(
                  "button",
                  {
                    type: "button",
                    onClick: () => {
                      haptics.light();
                      onSpeakText(liveGreetingPreview);
                    },
                    className: "min-h-[38px] px-3.5 rounded-xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center gap-1.5 whitespace-nowrap shrink-0",
                    children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(Mic, { size: 13, className: "text-[#2C6769] dark:text-[#63BEB9]" }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Preview Voice" })
                    ]
                  }
                )
              ] }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "rounded-2xl clay-inset px-3.5 py-3", children: /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-xs sm:text-sm text-[#1F1B18] dark:text-[#F4EEE6] leading-relaxed", children: [
                "“",
                liveGreetingPreview,
                "”"
              ] }) }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] leading-relaxed", children: "Automatically adapts if the caller replies in a different language during the call." })
            ] })
          ] })
        ] }),
        activeTab === "permissions" && /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "space-y-4", children: nativeAndroid ? /* @__PURE__ */ jsxRuntimeExports.jsxs(jsxRuntimeExports.Fragment, { children: [
          /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "Device Status" }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card p-4 flex items-start gap-3", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0 mt-0.5", children: /* @__PURE__ */ jsxRuntimeExports.jsx(ShieldCheck, { size: 17 }) }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0 flex-1", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("h3", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: ((_e = state == null ? void 0 : state.oem) == null ? void 0 : _e.manufacturer) || "Android Device" }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 leading-relaxed", children: ((_f = state == null ? void 0 : state.oem) == null ? void 0 : _f.guidanceSummary) || "Configure required Android permissions so autonomous calls and replies remain active in the background." })
              ] })
            ] })
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "Call Voice & Speaker Check" }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card p-4 space-y-3", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-0.5", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("h3", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Verify Gemini Call Voice & Speakerphone" }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] leading-relaxed", children: "Plays a live Gemini voice line through your device speaker to verify API connectivity and call audio routing before your next call." })
              ] }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "button",
                {
                  type: "button",
                  disabled: voiceTestBusy,
                  onClick: () => {
                    haptics.medium();
                    setVoiceTestBusy(true);
                    void runCallVoiceSelfTest().then((res) => {
                      setVoiceTestResult(res);
                    }).finally(() => {
                      setVoiceTestBusy(false);
                    });
                  },
                  className: "w-full min-h-[44px] px-4 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-2 disabled:opacity-50",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx(Volume2, { size: 15 }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: voiceTestBusy ? "Testing Gemini Call Voice..." : "Test Call Voice & Speaker" })
                  ]
                }
              ),
              voiceTestResult && /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "div",
                {
                  className: `rounded-2xl px-3.5 py-2.5 text-xs leading-relaxed ${voiceTestResult.ok ? "clay-inset text-[#2C6769] dark:text-[#63BEB9]" : "clay-inset border border-[#DC5537]/30 text-[#C94B30] dark:text-[#F5A087]"}`,
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "font-semibold", children: voiceTestResult.message }),
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-[11px] font-mono tabular-nums text-[#6B6259] dark:text-[#A89C8E] mt-1", children: [
                      "Voice: ",
                      voiceTestResult.voiceName,
                      " · API Key:",
                      " ",
                      voiceTestResult.hasCustomApiKey ? "Custom" : "Server",
                      " · Default Phone:",
                      " ",
                      voiceTestResult.dialerRoleHeld ? "ON" : "Fallback"
                    ] })
                  ]
                }
              )
            ] })
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "Required Permissions" }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "rounded-3xl clay-card divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.08] overflow-hidden", children: (((_g = state == null ? void 0 : state.oem) == null ? void 0 : _g.checks) || []).map((chk) => /* @__PURE__ */ jsxRuntimeExports.jsxs(
              "div",
              {
                className: "px-4 py-3.5 flex items-center justify-between gap-3",
                children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0 flex-1", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: chk.title }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 leading-snug", children: chk.description })
                  ] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx(
                    "button",
                    {
                      type: "button",
                      onClick: () => {
                        haptics.light();
                        void openOemPermissionScreen(chk.key).then(() => {
                          window.setTimeout(() => void refreshState(), 900);
                        });
                      },
                      className: `min-h-[44px] px-3.5 rounded-xl text-xs font-semibold whitespace-nowrap shrink-0 ${chk.granted ? "clay-btn-soft text-[#2C6769] dark:text-[#63BEB9]" : "clay-btn-primary"}`,
                      children: chk.granted ? "Granted" : "Configure"
                    }
                  )
                ]
              },
              chk.key
            )) })
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs(
            "button",
            {
              type: "button",
              onClick: () => {
                haptics.light();
                void openNativeAutoPilotSettingsScreen();
              },
              className: "w-full min-h-[46px] px-4 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-2",
              children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx(SlidersVertical, { size: 14, className: "text-[#2C6769] dark:text-[#63BEB9]" }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Open Native Android Controls" }),
                /* @__PURE__ */ jsxRuntimeExports.jsx(ExternalLink, { size: 13, className: "text-[#7A7066] dark:text-[#9A8E80]" })
              ]
            }
          )
        ] }) : /* @__PURE__ */ jsxRuntimeExports.jsx(
          ClayEmptyState,
          {
            icon: /* @__PURE__ */ jsxRuntimeExports.jsx(Smartphone, { size: 20 }),
            title: "Managed on the Android App",
            description: "Phone call handling, audio capture, accessibility, and notification permissions are configured directly on your Android device.",
            accent: "teal"
          }
        ) })
      ] })
    }
  );
};
export {
  AutonomousCommunicationSheet,
  AutonomousCommunicationSheet as default
};
