import { r as reactExports, j as jsxRuntimeExports, A as AnimatePresence, m as motion, R as React } from "./vendor-motion-DP5w9-55.js";
import { i as isNativeApp, ax as loadAutoPilotState, ay as loadContactLanguageMemories, az as resolvePreCallRegionAndLanguage, aA as buildPersonalizedCallGreeting, au as MobileBottomSheet, Q as EASE_OUT_EXPO, h as haptics, aB as ClaySegmentedControl, a0 as ClaySelect, S as SPRING_SNAPPY, $ as ClayEmptyState, aC as openOemPermissionScreen, aD as openNativeAutoPilotSettingsScreen, aE as evaluateVoiceOverrideCommand, aF as controlCallRecordingPlayback, aG as startOutboundAutonomousAiCall, aH as saveAutoPilotConfig } from "./index-I0jFf4Ir.js";
import { getLocalContacts } from "./googleContacts-C__tkX21.js";
import { H as Users, aD as SlidersVertical, V as Volume2, aE as User, S as ShieldCheck, aF as Play, P as PhoneOutgoing, M as MapPin, L as Languages, f as CircleAlert, aG as Pause, u as RotateCcw, aH as SkipForward, b as PhoneCall, T as Trash2, aI as ListChecks, l as Mic, J as ExternalLink, O as Smartphone, a6 as ArrowLeft } from "./vendor-icons-C6tmm5zv.js";
import "./vendor-genai-CH9seXaF.js";
import "./vendor-markdown-Ck1ooA-F.js";
import "./vendor-firebase-tmRaF8-O.js";
const HONORIFIC_OPTIONS = ["Sir", "Ma'am", "Bhai", "Boss", "None"];
const SUPPORTED_CHAT_APPS = [
  { pkg: "com.whatsapp", label: "WhatsApp" },
  { pkg: "com.whatsapp.w4b", label: "WhatsApp Business" },
  { pkg: "org.telegram.messenger", label: "Telegram" },
  { pkg: "com.instagram.android", label: "Instagram" },
  { pkg: "com.facebook.katana", label: "Facebook" },
  { pkg: "com.google.android.apps.messaging", label: "Google Messages" },
  { pkg: "com.samsung.android.messaging", label: "Samsung Messages" }
];
const LANGUAGE_OVERRIDE_OPTIONS = [
  { value: "", label: "Automatic", badge: "From number", description: "Detect language from caller region or history" },
  { value: "hi-IN", label: "Hindi", badge: "IN" },
  { value: "bn-IN", label: "Bengali", badge: "IN" },
  { value: "en-IN", label: "English", badge: "IN" },
  { value: "mr-IN", label: "Marathi", badge: "IN" },
  { value: "ta-IN", label: "Tamil", badge: "IN" },
  { value: "gu-IN", label: "Gujarati", badge: "IN" },
  { value: "te-IN", label: "Telugu", badge: "IN" },
  { value: "kn-IN", label: "Kannada", badge: "IN" },
  { value: "ml-IN", label: "Malayalam", badge: "IN" },
  { value: "pa-IN", label: "Punjabi", badge: "IN" },
  { value: "or-IN", label: "Odia", badge: "IN" }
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
const SectionLabel = ({ children }) => /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "px-1.5 text-[11px] font-semibold uppercase tracking-wider text-[#7A7066] dark:text-[#9A8E80]", children });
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
  const [targetContactInput, setTargetContactInput] = reactExports.useState("");
  const [phoneInput, setPhoneInput] = reactExports.useState("");
  const [goalInput, setGoalInput] = reactExports.useState("");
  const [languageOverrideInput, setLanguageOverrideInput] = reactExports.useState("");
  const [selectedContactId, setSelectedContactId] = reactExports.useState("");
  const [callValidationError, setCallValidationError] = reactExports.useState(null);
  const [isLaunchingCall, setIsLaunchingCall] = reactExports.useState(false);
  const [geoPreview, setGeoPreview] = reactExports.useState(null);
  const [contactMemories, setContactMemories] = reactExports.useState([]);
  const [syncedContacts, setSyncedContacts] = reactExports.useState([]);
  const nativeAndroid = isNativeApp();
  const refreshState = reactExports.useCallback(async () => {
    const loaded = await loadAutoPilotState();
    setState(loaded);
    if (!identityInitializedRef.current) {
      setNameInput(loaded.userName || "");
      setHonorificInput(loaded.userHonorific || "None");
      setAssistantInput(loaded.assistantName || "JARVIS");
      identityInitializedRef.current = true;
    }
    setContactMemories(loadContactLanguageMemories());
  }, []);
  reactExports.useEffect(() => {
    if (!isOpen) return;
    setSyncedContacts(
      getLocalContacts().filter((c) => {
        var _a2, _b2, _c2;
        return Boolean((_c2 = (_b2 = (_a2 = c.phones) == null ? void 0 : _a2[0]) == null ? void 0 : _b2.value) == null ? void 0 : _c2.trim());
      })
    );
    void refreshState();
    const timer = window.setInterval(() => {
      void refreshState();
    }, 4e3);
    return () => window.clearInterval(timer);
  }, [isOpen, refreshState]);
  const phoneDigitCount = reactExports.useMemo(() => phoneInput.replace(/\D/g, "").length, [phoneInput]);
  reactExports.useEffect(() => {
    if (!isOpen) return;
    if (phoneDigitCount < 4 && !languageOverrideInput) {
      setGeoPreview(null);
      return;
    }
    let active = true;
    const debounceId = window.setTimeout(() => {
      void resolvePreCallRegionAndLanguage(phoneInput, languageOverrideInput || null).then(
        (res) => {
          if (active) setGeoPreview(res);
        }
      );
    }, 160);
    return () => {
      active = false;
      window.clearTimeout(debounceId);
    };
  }, [isOpen, phoneInput, phoneDigitCount, languageOverrideInput, contactMemories.length]);
  const contactPickerOptions = reactExports.useMemo(() => {
    if (syncedContacts.length === 0) return [];
    return [
      { value: "", label: "Select a saved contact" },
      ...syncedContacts.slice(0, 60).map((c) => {
        var _a2, _b2, _c2;
        const primaryPhone = ((_c2 = (_b2 = (_a2 = c.phones) == null ? void 0 : _a2[0]) == null ? void 0 : _b2.value) == null ? void 0 : _c2.trim()) || "";
        return {
          value: c.resourceName,
          label: c.displayName || primaryPhone,
          description: primaryPhone,
          icon: /* @__PURE__ */ jsxRuntimeExports.jsx(Users, { size: 13 })
        };
      })
    ];
  }, [syncedContacts]);
  const handleSelectSavedContact = (contactId) => {
    var _a2, _b2, _c2;
    setSelectedContactId(contactId);
    setCallValidationError(null);
    if (!contactId) return;
    const found = syncedContacts.find((c) => c.resourceName === contactId);
    if (found) {
      const primaryPhone = ((_c2 = (_b2 = (_a2 = found.phones) == null ? void 0 : _a2[0]) == null ? void 0 : _b2.value) == null ? void 0 : _c2.trim()) || "";
      setTargetContactInput(found.displayName || "");
      setPhoneInput(primaryPhone);
    }
  };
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
    await controlCallRecordingPlayback(action, recordingId);
    await refreshState();
  };
  const handleStartOutboundAiCall = async (e) => {
    e.preventDefault();
    const cleanPhone = phoneInput.trim();
    const cleanName = targetContactInput.trim();
    const cleanGoal = goalInput.trim();
    if (!cleanPhone || cleanPhone.replace(/\D/g, "").length < 4) {
      haptics.error();
      setCallValidationError("Enter a valid phone number before placing an autonomous call.");
      return;
    }
    setCallValidationError(null);
    setIsLaunchingCall(true);
    haptics.medium();
    try {
      await startOutboundAutonomousAiCall({
        targetContact: cleanName || cleanPhone,
        phoneNumber: cleanPhone,
        conversationGoal: cleanGoal,
        explicitLanguageOverride: languageOverrideInput || void 0
      });
      onClose();
    } finally {
      setIsLaunchingCall(false);
    }
  };
  const unbriefedCount = ((_a = state == null ? void 0 : state.briefing) == null ? void 0 : _a.unbriefedCount) || 0;
  const recentCalls = ((_b = state == null ? void 0 : state.briefing) == null ? void 0 : _b.recentCalls) || [];
  const isOverrideOn = Boolean(state == null ? void 0 : state.voiceOverrideActive);
  const pickupDelaySeconds = (state == null ? void 0 : state.pickupDelaySeconds) ?? 12;
  const delaySliderPct = `${(pickupDelaySeconds - 5) / 20 * 100}%`;
  const enabledAppCount = ((_c = state == null ? void 0 : state.whitelistedPackages) == null ? void 0 : _c.length) ?? 0;
  const tabOptions = reactExports.useMemo(
    () => [
      { value: "controls", label: "Controls", icon: /* @__PURE__ */ jsxRuntimeExports.jsx(SlidersVertical, { size: 12 }) },
      {
        value: "calls",
        label: "Calls",
        icon: /* @__PURE__ */ jsxRuntimeExports.jsx(Volume2, { size: 12 }),
        badge: unbriefedCount > 0 ? String(unbriefedCount) : void 0
      },
      { value: "identity", label: "Identity", icon: /* @__PURE__ */ jsxRuntimeExports.jsx(User, { size: 12 }) },
      { value: "permissions", label: "Device", icon: /* @__PURE__ */ jsxRuntimeExports.jsx(ShieldCheck, { size: 12 }) }
    ],
    [unbriefedCount]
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
            size: "md"
          }
        ),
        activeTab === "controls" && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-5", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "Outbound Call" }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs(
              "form",
              {
                onSubmit: (e) => void handleStartOutboundAiCall(e),
                className: "rounded-3xl clay-card p-4 space-y-3.5",
                children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-3", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0", children: /* @__PURE__ */ jsxRuntimeExports.jsx(PhoneOutgoing, { size: 16 }) }),
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx("h3", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Place Autonomous Call" }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5", children: "Adapts language automatically to the recipient's region" })
                    ] })
                  ] }),
                  contactPickerOptions.length > 0 && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-1.5", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("label", { className: "text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]", children: "Saved Contacts" }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx(
                      ClaySelect,
                      {
                        value: selectedContactId,
                        options: contactPickerOptions,
                        onChange: handleSelectSavedContact,
                        ariaLabel: "Select a saved contact",
                        variant: "inset"
                      }
                    )
                  ] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "grid grid-cols-1 sm:grid-cols-2 gap-3", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-1.5", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(
                        "label",
                        {
                          htmlFor: "auto-call-contact",
                          className: "text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]",
                          children: "Contact Name"
                        }
                      ),
                      /* @__PURE__ */ jsxRuntimeExports.jsx(
                        "input",
                        {
                          id: "auto-call-contact",
                          type: "text",
                          value: targetContactInput,
                          onChange: (e) => {
                            setTargetContactInput(e.target.value);
                            setSelectedContactId("");
                          },
                          placeholder: "Enter contact name",
                          className: "w-full min-h-[44px] px-3.5 py-2 rounded-2xl text-sm clay-input"
                        }
                      )
                    ] }),
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-1.5", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(
                        "label",
                        {
                          htmlFor: "auto-call-phone",
                          className: "text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]",
                          children: "Phone Number"
                        }
                      ),
                      /* @__PURE__ */ jsxRuntimeExports.jsx(
                        "input",
                        {
                          id: "auto-call-phone",
                          type: "tel",
                          inputMode: "tel",
                          value: phoneInput,
                          onChange: (e) => {
                            setPhoneInput(e.target.value);
                            setSelectedContactId("");
                            if (callValidationError) setCallValidationError(null);
                          },
                          placeholder: "Enter phone number",
                          className: "w-full min-h-[44px] px-3.5 py-2 rounded-2xl text-sm font-mono clay-input"
                        }
                      )
                    ] })
                  ] }),
                  geoPreview && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl clay-inset px-3.5 py-2.5 flex flex-wrap items-center justify-between gap-2 text-xs", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "inline-flex items-center gap-1.5 text-[#1F1B18] dark:text-[#F4EEE6]", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(MapPin, { size: 14, className: "text-[#2C6769] dark:text-[#63BEB9] shrink-0" }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "font-medium", children: geoPreview.telecomCircle })
                    ] }),
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "inline-flex items-center gap-1.5 text-[#2C6769] dark:text-[#63BEB9]", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(Languages, { size: 14, className: "shrink-0" }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "font-semibold", children: geoPreview.languageLabel })
                    ] })
                  ] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-1.5", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx(
                      "label",
                      {
                        htmlFor: "auto-call-goal",
                        className: "text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]",
                        children: "Call Objective"
                      }
                    ),
                    /* @__PURE__ */ jsxRuntimeExports.jsx(
                      "input",
                      {
                        id: "auto-call-goal",
                        type: "text",
                        value: goalInput,
                        onChange: (e) => setGoalInput(e.target.value),
                        placeholder: "Describe what JARVIS should convey or ask",
                        className: "w-full min-h-[44px] px-3.5 py-2 rounded-2xl text-sm clay-input"
                      }
                    )
                  ] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-1.5", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("label", { className: "text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]", children: "Call Language" }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx(
                      ClaySelect,
                      {
                        value: languageOverrideInput,
                        options: LANGUAGE_OVERRIDE_OPTIONS,
                        onChange: setLanguageOverrideInput,
                        ariaLabel: "Select call language",
                        variant: "inset"
                      }
                    )
                  ] }),
                  callValidationError && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl px-3.5 py-2.5 bg-[#DC5537]/10 dark:bg-[#F07A5B]/14 border border-[#DC5537]/25 flex items-center gap-2 text-xs text-[#B63E23] dark:text-[#F5A087]", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx(CircleAlert, { size: 14, className: "shrink-0" }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: callValidationError })
                  ] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsxs(
                    "button",
                    {
                      type: "submit",
                      disabled: isLaunchingCall,
                      className: "w-full min-h-[48px] px-4 rounded-2xl clay-btn-primary text-sm font-semibold inline-flex items-center justify-center gap-2 disabled:opacity-60",
                      children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsx(PhoneOutgoing, { size: 16 }),
                        /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: isLaunchingCall ? "Starting Call..." : "Start Autonomous Call" })
                      ]
                    }
                  )
                ]
              }
            )
          ] }),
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
                    title: "Autonomous Inbound Calls",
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
                        className: `min-h-[34px] rounded-xl text-xs font-mono tabular-nums font-semibold transition-colors ${isSelected ? "clay-btn-teal" : "clay-btn-soft text-[#5E544B] dark:text-[#C9BEB0]"}`,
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
                    className: "min-h-[42px] px-2.5 rounded-2xl clay-btn-teal text-xs font-semibold inline-flex items-center justify-center gap-1.5",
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
                    className: "min-h-[42px] px-2.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-1.5",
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
                    className: "min-h-[42px] px-2.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-1.5",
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
                    className: "min-h-[42px] px-2.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] inline-flex items-center justify-center gap-1.5",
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
            recentCalls.length === 0 ? /* @__PURE__ */ jsxRuntimeExports.jsx(
              ClayEmptyState,
              {
                icon: /* @__PURE__ */ jsxRuntimeExports.jsx(PhoneCall, { size: 20 }),
                title: "No autonomous calls recorded yet",
                description: "Completed inbound and outbound autonomous calls will appear here with recordings and action items.",
                accent: "teal"
              }
            ) : /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "space-y-3", children: recentCalls.map((rec) => /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card p-4 space-y-2.5", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-start justify-between gap-3", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0 space-y-0.5", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2 flex-wrap", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: rec.callerName || rec.phoneNumber }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] font-semibold text-[#2C6769] dark:text-[#63BEB9]", children: rec.direction === "OUTBOUND" ? "Outbound" : "Inbound" }),
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "text-[11px] font-mono tabular-nums text-[#7A7066] dark:text-[#9A8E80]", children: [
                      "· ",
                      rec.durationSeconds,
                      "s"
                    ] }),
                    !rec.isBriefed && /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] font-semibold text-[#C94B30] dark:text-[#F5A087]", children: "· New" })
                  ] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E]", children: [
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
                      onClick: () => void handlePlaybackCommand("play", rec.id),
                      "aria-label": "Play call recording",
                      className: "w-10 h-10 rounded-xl clay-btn-teal flex items-center justify-center",
                      children: /* @__PURE__ */ jsxRuntimeExports.jsx(Play, { size: 15 })
                    }
                  ),
                  /* @__PURE__ */ jsxRuntimeExports.jsx(
                    "button",
                    {
                      type: "button",
                      onClick: () => void handlePlaybackCommand("delete", rec.id),
                      "aria-label": "Delete call recording",
                      className: "w-10 h-10 rounded-xl clay-btn-soft flex items-center justify-center text-[#6B6259] hover:text-[#CA3838] dark:text-[#A89C8E] dark:hover:text-[#F58585]",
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
              ] })
            ] }, rec.id)) })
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
                        void openOemPermissionScreen(chk.key);
                      },
                      className: `min-h-[38px] px-3.5 rounded-xl text-xs font-semibold whitespace-nowrap shrink-0 ${chk.granted ? "clay-btn-soft text-[#2C6769] dark:text-[#63BEB9]" : "clay-btn-primary"}`,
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
