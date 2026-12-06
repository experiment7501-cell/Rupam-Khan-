import { r as reactExports, j as jsxRuntimeExports, m as motion, A as AnimatePresence, R as React } from "./vendor-motion-DP5w9-55.js";
import { T as getPiperEngineSnapshot, U as subscribePiperEngine, V as checkPiperModelCached, W as downloadPiperVoiceModel, S as SPRING_SNAPPY, h as haptics, O as EASE_OUT_EXPO, X as removeCachedPiperVoiceModel, Y as reactDomExports, Z as EASE_FLUID, _ as MEMORY_CATEGORY_LABELS, D as getCustomApiKey, $ as setCustomApiKey, a0 as clearCustomApiKey, i as isNativeApp, M as getAutoScreenVisionEnabled, a1 as getNativePermissionsStatus, K as subscribeNativeScreenShareState, a2 as openNativeAccessibilitySettings, a3 as openNativeOverlaySettings, a4 as openNativeWriteSettingsPermission, a5 as requestNativeUnrestrictedBattery, a6 as openNativeOemAutoStartSettings, c as startNativeScreenShare, b as stopNativeScreenShare, a7 as setAutoScreenVisionEnabled, a8 as isAndroidDevice, a9 as getBridgeUrl, aa as getBridgeToken, ab as testLocalBridgeHealth, ac as DEFAULT_LOCAL_BRIDGE_URL, ad as __vitePreload, ae as setBridgeUrl, af as setBridgeToken, ag as normalizeBridgeUrl, ah as getHapticsIntensity, ai as PWAInstallButton, aj as ASSISTANT_LANGUAGE_META, ak as ALLOWED_ASSISTANT_LANGUAGES, al as getHapticsIntensityLabel, am as DataBackupRestoreCard, an as setHapticsIntensity } from "./index-Cb0dRoap.js";
import { N as RefreshCw, V as Volume2, a7 as Cpu, a8 as Cloud, C as Check, D as Download, T as Trash2, $ as ChevronDown, X, q as Pencil, Y as Brain, a9 as Plus, aa as Compass, ab as KeyRound, a3 as EyeOff, ac as Eye, S as ShieldCheck, a0 as Monitor, a1 as MonitorOff, ad as Hand, ae as Layers, af as SlidersHorizontal, ag as BatteryCharging, ah as Terminal, ai as ChevronUp, aj as Wifi, ak as Laptop, a as Copy, L as LoaderCircle, r as CircleCheck, c as CircleAlert, al as FileCode2, U as Users, i as ChevronRight, B as Languages, am as Sparkles } from "./vendor-icons-DLIY_j40.js";
import "./vendor-genai-CH9seXaF.js";
import "./vendor-markdown-Ck1ooA-F.js";
const ENGINE_OPTIONS = [
  {
    id: "piper",
    title: "Offline Neural",
    subtitle: "Runs on device · No API usage",
    icon: Cpu
  },
  {
    id: "browser",
    title: "System Voice",
    subtitle: "Built-in speech · Instant",
    icon: Volume2
  },
  {
    id: "gemini",
    title: "Cloud Studio",
    subtitle: "High-clarity cloud voice",
    icon: Cloud
  }
];
function formatMegabytes(bytes) {
  const mb = Math.max(0, bytes) / (1024 * 1024);
  return `${mb.toFixed(1)} MB`;
}
const VoiceEngineCard = ({
  selectedEngine,
  onChangeEngine,
  onPreviewVoice
}) => {
  const [piperState, setPiperState] = reactExports.useState(
    () => getPiperEngineSnapshot()
  );
  reactExports.useEffect(() => {
    const unsub = subscribePiperEngine(setPiperState);
    void checkPiperModelCached().then((isCached2) => {
      if (!isCached2 && selectedEngine === "piper") {
        void downloadPiperVoiceModel();
      }
    });
    return unsub;
  }, [selectedEngine]);
  const isDownloading = piperState.status === "downloading";
  const isCached = piperState.status === "cached";
  const isBusyTesting = selectedEngine === "piper" && (isDownloading || piperState.isSynthesizing);
  const showOfflineModelPanel = selectedEngine === "piper" || isDownloading;
  return /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card p-4 space-y-3", children: [
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-3", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx("h3", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Voice Engine" }),
        /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 truncate", children: "Choose how JARVIS speaks" })
      ] }),
      onPreviewVoice && /* @__PURE__ */ jsxRuntimeExports.jsx(
        motion.button,
        {
          type: "button",
          disabled: isBusyTesting,
          whileTap: { scale: 0.94 },
          transition: SPRING_SNAPPY,
          onClick: () => {
            haptics.light();
            onPreviewVoice(selectedEngine);
          },
          className: "min-h-[38px] px-3 rounded-xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] flex items-center gap-1.5 whitespace-nowrap shrink-0 disabled:opacity-65",
          children: isBusyTesting ? /* @__PURE__ */ jsxRuntimeExports.jsxs(jsxRuntimeExports.Fragment, { children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(RefreshCw, { size: 13, className: "text-[#2C6769] dark:text-[#63BEB9] animate-spin" }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: isDownloading ? `${piperState.progressPercent}%` : "Playing..." })
          ] }) : /* @__PURE__ */ jsxRuntimeExports.jsxs(jsxRuntimeExports.Fragment, { children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(Volume2, { size: 13, className: "text-[#2C6769] dark:text-[#63BEB9]" }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Preview" })
          ] })
        }
      )
    ] }),
    /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "space-y-2", role: "radiogroup", "aria-label": "Voice Engine", children: ENGINE_OPTIONS.map((opt) => {
      const Icon = opt.icon;
      const isSelected = selectedEngine === opt.id;
      return /* @__PURE__ */ jsxRuntimeExports.jsxs(
        motion.button,
        {
          type: "button",
          role: "radio",
          "aria-checked": isSelected,
          whileTap: { scale: 0.985 },
          transition: SPRING_SNAPPY,
          onClick: () => {
            haptics.light();
            onChangeEngine(opt.id);
            if (opt.id === "piper" && !isCached && !isDownloading) {
              void downloadPiperVoiceModel();
            }
          },
          className: `w-full min-h-[56px] px-3.5 py-2.5 rounded-2xl flex items-center justify-between gap-3 text-left transition-colors ${isSelected ? "clay-inset border border-[#2C6769]/25 dark:border-[#63BEB9]/35" : "clay-btn-soft"}`,
          children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-3 min-w-0", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "div",
                {
                  className: `w-9 h-9 rounded-xl flex items-center justify-center shrink-0 ${isSelected ? "clay-btn-teal text-white" : "clay-inset text-[#5A5148] dark:text-[#C9BEB0]"}`,
                  children: /* @__PURE__ */ jsxRuntimeExports.jsx(Icon, { size: 16 })
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs sm:text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: opt.title }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate mt-0.5", children: opt.subtitle })
              ] })
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsx(
              "div",
              {
                className: `w-5 h-5 rounded-full flex items-center justify-center shrink-0 transition-colors ${isSelected ? "bg-[#2C6769] dark:bg-[#4BA3A0] text-white" : "border border-[#1F1B18]/20 dark:border-[#F4EEE6]/25 bg-transparent"}`,
                children: isSelected && /* @__PURE__ */ jsxRuntimeExports.jsx(Check, { size: 12, strokeWidth: 2.6 })
              }
            )
          ]
        },
        opt.id
      );
    }) }),
    showOfflineModelPanel && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl clay-inset p-3 space-y-2.5", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2 text-xs", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "font-medium text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "Offline Voice Pack" }),
        /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] font-mono tabular-nums whitespace-nowrap shrink-0", children: isCached ? formatMegabytes(piperState.totalBytes) : isDownloading ? `${piperState.progressPercent}%` : "~60 MB" })
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { initial: false, children: isDownloading && /* @__PURE__ */ jsxRuntimeExports.jsxs(
        motion.div,
        {
          initial: { opacity: 0, height: 0 },
          animate: { opacity: 1, height: "auto" },
          exit: { opacity: 0, height: 0 },
          transition: { duration: 0.16, ease: EASE_OUT_EXPO },
          className: "overflow-hidden",
          children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-full h-2 rounded-full bg-[#1F1B18]/10 dark:bg-[#F4EEE6]/12 overflow-hidden", children: /* @__PURE__ */ jsxRuntimeExports.jsx(
              motion.div,
              {
                initial: { scaleX: 0.03 },
                animate: { scaleX: Math.max(0.03, piperState.progressPercent / 100) },
                transition: { duration: 0.16, ease: "easeOut" },
                className: "w-full h-full rounded-full clay-btn-teal origin-left will-change-transform"
              }
            ) }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] mt-1.5", children: [
              "Downloading voice model (",
              formatMegabytes(piperState.loadedBytes),
              " /",
              " ",
              formatMegabytes(piperState.totalBytes),
              ")."
            ] })
          ]
        },
        "piper-progress"
      ) }),
      piperState.errorMessage && !isDownloading && /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#C94B30] dark:text-[#F07A5B] leading-relaxed", children: piperState.errorMessage }),
      !isCached ? /* @__PURE__ */ jsxRuntimeExports.jsx(
        motion.button,
        {
          type: "button",
          disabled: isDownloading,
          whileTap: { scale: 0.97 },
          transition: SPRING_SNAPPY,
          onClick: () => {
            haptics.medium();
            void downloadPiperVoiceModel();
          },
          className: "w-full min-h-[40px] px-3.5 rounded-xl clay-btn-teal text-white text-xs font-semibold flex items-center justify-center gap-2 disabled:opacity-60",
          children: isDownloading ? /* @__PURE__ */ jsxRuntimeExports.jsxs(jsxRuntimeExports.Fragment, { children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(RefreshCw, { size: 13, className: "animate-spin" }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { children: [
              "Downloading (",
              piperState.progressPercent,
              "%)..."
            ] })
          ] }) : /* @__PURE__ */ jsxRuntimeExports.jsxs(jsxRuntimeExports.Fragment, { children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(Download, { size: 13 }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Download Offline Voice" })
          ] })
        }
      ) : /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] text-[#2C6769] dark:text-[#63BEB9] font-medium", children: "Ready for offline use" }),
        /* @__PURE__ */ jsxRuntimeExports.jsxs(
          motion.button,
          {
            type: "button",
            whileTap: { scale: 0.95 },
            transition: SPRING_SNAPPY,
            onClick: () => {
              haptics.light();
              void removeCachedPiperVoiceModel();
            },
            "aria-label": "Clear offline voice cache",
            className: "min-h-[34px] px-2.5 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#6B6259] hover:text-[#C94B30] dark:text-[#A89C8E] dark:hover:text-[#F07A5B] flex items-center gap-1.5 whitespace-nowrap shrink-0",
            children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(Trash2, { size: 12 }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Clear" })
            ]
          }
        )
      ] })
    ] })
  ] });
};
function ClaySelect({
  value,
  options,
  onChange,
  ariaLabel,
  compact = false,
  className = ""
}) {
  const [open, setOpen] = reactExports.useState(false);
  const [coords, setCoords] = reactExports.useState(null);
  const triggerRef = reactExports.useRef(null);
  const listboxId = reactExports.useId();
  const selectedOption = options.find((opt) => opt.value === value) ?? options[0];
  const computePosition = reactExports.useCallback(() => {
    const el = triggerRef.current;
    if (!el || typeof window === "undefined") return;
    const rect = el.getBoundingClientRect();
    const estimatedHeight = Math.min(280, options.length * 44 + 16);
    const spaceBelow = window.innerHeight - rect.bottom - 16;
    const spaceAbove = rect.top - 16;
    const openUpward = spaceBelow < estimatedHeight && spaceAbove > spaceBelow;
    const menuWidth = Math.min(window.innerWidth - 24, Math.max(rect.width, 196));
    const maxLeft = window.innerWidth - menuWidth - 12;
    const clampedLeft = Math.max(12, Math.min(rect.left, maxLeft));
    const top = openUpward ? Math.max(12, rect.top - estimatedHeight - 6) : Math.min(window.innerHeight - estimatedHeight - 12, rect.bottom + 6);
    setCoords({
      top,
      left: clampedLeft,
      width: menuWidth,
      openUpward
    });
  }, [options.length]);
  reactExports.useLayoutEffect(() => {
    if (!open) return;
    computePosition();
  }, [open, computePosition]);
  reactExports.useEffect(() => {
    if (!open) return;
    const onResizeOrScroll = () => computePosition();
    const onKeyDown = (e) => {
      var _a;
      if (e.key === "Escape") {
        e.preventDefault();
        setOpen(false);
        (_a = triggerRef.current) == null ? void 0 : _a.focus();
      }
    };
    window.addEventListener("resize", onResizeOrScroll);
    window.addEventListener("scroll", onResizeOrScroll, true);
    window.addEventListener("keydown", onKeyDown);
    return () => {
      window.removeEventListener("resize", onResizeOrScroll);
      window.removeEventListener("scroll", onResizeOrScroll, true);
      window.removeEventListener("keydown", onKeyDown);
    };
  }, [open, computePosition]);
  const handleToggle = () => {
    haptics.light();
    setOpen((prev) => !prev);
  };
  const handleSelect = (nextValue) => {
    var _a;
    haptics.light();
    onChange(nextValue);
    setOpen(false);
    (_a = triggerRef.current) == null ? void 0 : _a.focus();
  };
  const menuPortal = typeof document !== "undefined" ? reactDomExports.createPortal(
    /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { children: open && coords && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "fixed inset-0 z-[220]", "aria-hidden": false, children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(
        motion.div,
        {
          initial: { opacity: 0 },
          animate: { opacity: 1 },
          exit: { opacity: 0 },
          transition: { duration: 0.14 },
          onClick: () => setOpen(false),
          className: "fixed inset-0 bg-[#1F1B18]/18 dark:bg-black/40"
        }
      ),
      /* @__PURE__ */ jsxRuntimeExports.jsx(
        motion.div,
        {
          id: listboxId,
          role: "listbox",
          "aria-label": ariaLabel,
          initial: {
            opacity: 0,
            scale: 0.96,
            y: coords.openUpward ? 6 : -6
          },
          animate: { opacity: 1, scale: 1, y: 0 },
          exit: {
            opacity: 0,
            scale: 0.96,
            y: coords.openUpward ? 4 : -4
          },
          transition: { duration: 0.16, ease: EASE_OUT_EXPO },
          style: {
            position: "fixed",
            top: coords.top,
            left: coords.left,
            width: coords.width
          },
          className: "rounded-2xl bg-[#FBF8F3] dark:bg-[#231E1A] border border-[#1F1B18]/10 dark:border-[#F4EEE6]/14 p-1.5 shadow-[0_14px_34px_rgba(31,27,24,0.16),0_2px_8px_rgba(31,27,24,0.08)] dark:shadow-[0_16px_38px_rgba(0,0,0,0.55),0_2px_10px_rgba(0,0,0,0.35)] transform-gpu will-change-transform",
          children: /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "space-y-0.5 max-h-[260px] overflow-y-auto custom-scrollbar", children: options.map((opt) => {
            const isSelected = opt.value === value;
            return /* @__PURE__ */ jsxRuntimeExports.jsxs(
              "button",
              {
                type: "button",
                role: "option",
                "aria-selected": isSelected,
                onClick: () => handleSelect(opt.value),
                className: `w-full min-h-[40px] px-3 py-2 rounded-xl text-left flex items-center justify-between gap-2 transition-colors ${isSelected ? "bg-[#DC5537]/12 dark:bg-[#F07A5B]/16 text-[#B63E23] dark:text-[#F5A087] font-semibold" : "text-[#1F1B18] dark:text-[#F4EEE6] hover:bg-[#1F1B18]/[0.045] dark:hover:bg-[#F4EEE6]/[0.06] font-medium"}`,
                children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2 min-w-0", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-xs truncate", children: opt.label }),
                    opt.badge && /* @__PURE__ */ jsxRuntimeExports.jsx(
                      "span",
                      {
                        className: `text-[10px] px-1.5 py-0.5 rounded-md shrink-0 ${isSelected ? "bg-[#DC5537]/15 dark:bg-[#F07A5B]/20 text-[#B63E23] dark:text-[#F5A087]" : "bg-[#EDE7DC] dark:bg-[#2F2722] text-[#6B6259] dark:text-[#A89C8E]"}`,
                        children: opt.badge
                      }
                    )
                  ] }),
                  isSelected && /* @__PURE__ */ jsxRuntimeExports.jsx(
                    Check,
                    {
                      size: 14,
                      className: "shrink-0 text-[#C94B30] dark:text-[#F07A5B]"
                    }
                  )
                ]
              },
              String(opt.value)
            );
          }) })
        }
      )
    ] }) }),
    document.body
  ) : null;
  return /* @__PURE__ */ jsxRuntimeExports.jsxs(jsxRuntimeExports.Fragment, { children: [
    /* @__PURE__ */ jsxRuntimeExports.jsxs(
      "button",
      {
        ref: triggerRef,
        type: "button",
        role: "combobox",
        "aria-label": ariaLabel,
        "aria-expanded": open,
        "aria-haspopup": "listbox",
        "aria-controls": open ? listboxId : void 0,
        onClick: handleToggle,
        className: `w-full ${compact ? "min-h-[38px]" : "min-h-[40px]"} rounded-xl bg-[#FCFBF8] dark:bg-[#1B1714] border transition-colors px-2.5 flex items-center justify-between gap-1.5 text-left outline-none ${open ? "border-[#C94B30]/55 dark:border-[#F07A5B]/60" : "border-[#1F1B18]/10 dark:border-[#F4EEE6]/14 hover:border-[#1F1B18]/20 dark:hover:border-[#F4EEE6]/24"} ${className}`,
        children: [
          /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "text-xs font-medium text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: [
            selectedOption == null ? void 0 : selectedOption.label,
            (selectedOption == null ? void 0 : selectedOption.badge) ? ` · ${selectedOption.badge}` : ""
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsx(
            motion.span,
            {
              animate: { rotate: open ? 180 : 0 },
              transition: SPRING_SNAPPY,
              className: "text-[#7A7066] dark:text-[#9A8E80] shrink-0 flex items-center",
              children: /* @__PURE__ */ jsxRuntimeExports.jsx(ChevronDown, { size: 14 })
            }
          )
        ]
      }
    ),
    menuPortal
  ] });
}
function parseMultilineSteps(raw) {
  return raw.split(/\r?\n/).map((line) => line.replace(/^\s*(?:\d+[.)\-:]|[-*•])\s*/, "").trim()).filter(Boolean);
}
const NavigationGuidesPanel = ({
  guides,
  isAdding,
  onSetIsAdding,
  onAddGuide,
  onUpdateGuide,
  onDeleteGuide,
  onClearAll
}) => {
  const [selectedApp, setSelectedApp] = reactExports.useState("all");
  const [newAppName, setNewAppName] = reactExports.useState("");
  const [newTaskTitle, setNewTaskTitle] = reactExports.useState("");
  const [newStepsText, setNewStepsText] = reactExports.useState("");
  const [newNotes, setNewNotes] = reactExports.useState("");
  const [editingId, setEditingId] = reactExports.useState(null);
  const [editAppName, setEditAppName] = reactExports.useState("");
  const [editTaskTitle, setEditTaskTitle] = reactExports.useState("");
  const [editStepsText, setEditStepsText] = reactExports.useState("");
  const [editNotes, setEditNotes] = reactExports.useState("");
  const [confirmClear, setConfirmClear] = reactExports.useState(false);
  reactExports.useEffect(() => {
    if (isAdding) {
      setEditingId(null);
      setConfirmClear(false);
    }
  }, [isAdding]);
  const uniqueApps = reactExports.useMemo(() => {
    const names = Array.from(new Set(guides.map((g) => g.appName).filter(Boolean)));
    return names.sort((a, b) => a.localeCompare(b));
  }, [guides]);
  const activeFilter = selectedApp === "all" || uniqueApps.includes(selectedApp) ? selectedApp : "all";
  const visibleGuides = reactExports.useMemo(
    () => activeFilter === "all" ? guides : guides.filter((g) => g.appName === activeFilter),
    [guides, activeFilter]
  );
  const handleAddSubmit = (e) => {
    e.preventDefault();
    const appName = newAppName.trim();
    const taskTitle = newTaskTitle.trim();
    const steps = parseMultilineSteps(newStepsText);
    if (!appName || !taskTitle || steps.length === 0) return;
    haptics.success();
    onAddGuide({
      appName,
      taskTitle,
      steps,
      notes: newNotes.trim() || void 0
    });
    setNewAppName("");
    setNewTaskTitle("");
    setNewStepsText("");
    setNewNotes("");
    onSetIsAdding(false);
  };
  const startEditing = (guide) => {
    haptics.light();
    onSetIsAdding(false);
    setEditingId(guide.id);
    setEditAppName(guide.appName);
    setEditTaskTitle(guide.taskTitle);
    setEditStepsText(guide.steps.join("\n"));
    setEditNotes(guide.notes || "");
  };
  const cancelEditing = () => {
    haptics.light();
    setEditingId(null);
  };
  const handleEditSubmit = (e, id) => {
    e.preventDefault();
    const appName = editAppName.trim();
    const taskTitle = editTaskTitle.trim();
    const steps = parseMultilineSteps(editStepsText);
    if (!appName || !taskTitle || steps.length === 0) return;
    haptics.success();
    onUpdateGuide(id, {
      appName,
      taskTitle,
      steps,
      notes: editNotes.trim() || void 0
    });
    setEditingId(null);
  };
  return /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-3", children: [
    /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { initial: false, children: isAdding && /* @__PURE__ */ jsxRuntimeExports.jsx(
      motion.form,
      {
        initial: { opacity: 0, height: 0, y: -6 },
        animate: { opacity: 1, height: "auto", y: 0 },
        exit: { opacity: 0, height: 0, y: -6 },
        transition: { duration: 0.26, ease: EASE_OUT_EXPO },
        onSubmit: handleAddSubmit,
        className: "overflow-hidden",
        children: /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl clay-inset p-3 space-y-2.5", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "grid grid-cols-1 sm:grid-cols-2 gap-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(
              "input",
              {
                type: "text",
                value: newAppName,
                onChange: (e) => setNewAppName(e.target.value),
                placeholder: "App name (e.g. WhatsApp, Instagram)",
                className: "w-full min-h-[38px] px-3 rounded-xl bg-[#FCFBF8] dark:bg-[#1B1714] border border-[#1F1B18]/10 dark:border-[#F4EEE6]/14 text-xs text-[#1F1B18] dark:text-[#F4EEE6] placeholder-[#8A8075] dark:placeholder-[#8E8275] outline-none"
              }
            ),
            /* @__PURE__ */ jsxRuntimeExports.jsx(
              "input",
              {
                type: "text",
                value: newTaskTitle,
                onChange: (e) => setNewTaskTitle(e.target.value),
                placeholder: "Task (e.g. Open Saved Reels)",
                className: "w-full min-h-[38px] px-3 rounded-xl bg-[#FCFBF8] dark:bg-[#1B1714] border border-[#1F1B18]/10 dark:border-[#F4EEE6]/14 text-xs text-[#1F1B18] dark:text-[#F4EEE6] placeholder-[#8A8075] dark:placeholder-[#8E8275] outline-none"
              }
            )
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsx(
            "textarea",
            {
              rows: 3,
              value: newStepsText,
              onChange: (e) => setNewStepsText(e.target.value),
              onKeyDown: (e) => {
                if (e.key === "Escape") {
                  e.preventDefault();
                  onSetIsAdding(false);
                } else if (e.key === "Enter" && (e.metaKey || e.ctrlKey)) {
                  e.preventDefault();
                  handleAddSubmit(e);
                }
              },
              placeholder: "Navigation steps (one per line)\nExample:\nOpen Updates tab at bottom\nTap first friend status card (skip My status)",
              className: "w-full px-3 py-2 rounded-xl bg-[#FCFBF8] dark:bg-[#1B1714] border border-[#1F1B18]/10 dark:border-[#F4EEE6]/14 text-xs text-[#1F1B18] dark:text-[#F4EEE6] placeholder-[#8A8075] dark:placeholder-[#8E8275] outline-none resize-none leading-relaxed"
            }
          ),
          /* @__PURE__ */ jsxRuntimeExports.jsx(
            "input",
            {
              type: "text",
              value: newNotes,
              onChange: (e) => setNewNotes(e.target.value),
              placeholder: "Optional note (e.g. avoid tapping Channels)",
              className: "w-full min-h-[36px] px-3 rounded-xl bg-[#FCFBF8] dark:bg-[#1B1714] border border-[#1F1B18]/10 dark:border-[#F4EEE6]/14 text-xs text-[#1F1B18] dark:text-[#F4EEE6] placeholder-[#8A8075] dark:placeholder-[#8E8275] outline-none"
            }
          ),
          /* @__PURE__ */ jsxRuntimeExports.jsxs(
            "button",
            {
              type: "submit",
              disabled: !newAppName.trim() || !newTaskTitle.trim() || parseMultilineSteps(newStepsText).length === 0,
              className: "w-full min-h-[40px] rounded-xl clay-btn-primary text-xs font-semibold flex items-center justify-center gap-1.5 disabled:opacity-50",
              children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx(Check, { size: 14 }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Save Navigation Guide" })
              ]
            }
          )
        ] })
      },
      "add-navigation-guide-form"
    ) }),
    uniqueApps.length > 1 && /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "flex items-center gap-1.5 overflow-x-auto pb-0.5 no-scrollbar", children: ["all", ...uniqueApps].map((app) => {
      const active = activeFilter === app;
      return /* @__PURE__ */ jsxRuntimeExports.jsxs(
        "button",
        {
          type: "button",
          onClick: () => {
            haptics.light();
            setSelectedApp(app);
          },
          className: `relative min-h-[34px] px-2.5 rounded-xl text-xs font-medium whitespace-nowrap shrink-0 transition-colors ${active ? "text-white" : "bg-[#EDE7DC]/70 dark:bg-[#2A231E] text-[#5E544B] hover:text-[#1F1B18] dark:text-[#C9BEB0] dark:hover:text-[#F4EEE6]"}`,
          children: [
            active && /* @__PURE__ */ jsxRuntimeExports.jsx(
              motion.span,
              {
                layoutId: "nav-guide-app-pill",
                transition: SPRING_SNAPPY,
                className: "absolute inset-0 rounded-xl clay-btn-teal",
                "aria-hidden": "true"
              }
            ),
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "relative z-10", children: app === "all" ? `All (${guides.length})` : app })
          ]
        },
        app
      );
    }) }),
    visibleGuides.length === 0 ? /* @__PURE__ */ jsxRuntimeExports.jsxs(
      motion.div,
      {
        initial: { opacity: 0, y: 4 },
        animate: { opacity: 1, y: 0 },
        transition: { duration: 0.22, ease: EASE_FLUID },
        className: "rounded-2xl clay-inset px-3.5 py-4 text-center space-y-1",
        children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-medium text-[#4A4139] dark:text-[#EAE2D7]", children: "No learned navigation guides yet" }),
          /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#73685E] dark:text-[#A89C8E] leading-relaxed", children: "Guide JARVIS once inside any app — or say “ye yaad rakhna” — and the exact steps stay saved across restarts." })
        ]
      }
    ) : /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "max-h-64 overflow-y-auto space-y-2 pr-0.5 custom-scrollbar", children: /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { initial: false, children: visibleGuides.map((guide) => {
      const isEditing = editingId === guide.id;
      return /* @__PURE__ */ jsxRuntimeExports.jsx(
        motion.div,
        {
          initial: { opacity: 0, y: 6 },
          animate: { opacity: 1, y: 0 },
          exit: { opacity: 0, y: -4 },
          transition: { duration: 0.18, ease: EASE_OUT_EXPO },
          className: "rounded-2xl clay-surface-soft px-3.5 py-2.5 transform-gpu space-y-2",
          children: isEditing ? /* @__PURE__ */ jsxRuntimeExports.jsxs("form", { onSubmit: (e) => handleEditSubmit(e, guide.id), className: "space-y-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "grid grid-cols-1 sm:grid-cols-2 gap-2", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "input",
                {
                  type: "text",
                  value: editAppName,
                  onChange: (e) => setEditAppName(e.target.value),
                  placeholder: "App name",
                  className: "w-full min-h-[36px] px-3 rounded-xl bg-[#FCFBF8] dark:bg-[#1B1714] border border-[#1F1B18]/12 dark:border-[#F4EEE6]/14 text-xs text-[#1F1B18] dark:text-[#F4EEE6] outline-none"
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                "input",
                {
                  type: "text",
                  value: editTaskTitle,
                  onChange: (e) => setEditTaskTitle(e.target.value),
                  placeholder: "Task title",
                  className: "w-full min-h-[36px] px-3 rounded-xl bg-[#FCFBF8] dark:bg-[#1B1714] border border-[#1F1B18]/12 dark:border-[#F4EEE6]/14 text-xs text-[#1F1B18] dark:text-[#F4EEE6] outline-none"
                }
              )
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsx(
              "textarea",
              {
                rows: 3,
                value: editStepsText,
                onChange: (e) => setEditStepsText(e.target.value),
                onKeyDown: (e) => {
                  if (e.key === "Escape") {
                    e.preventDefault();
                    cancelEditing();
                  } else if (e.key === "Enter" && (e.metaKey || e.ctrlKey)) {
                    e.preventDefault();
                    handleEditSubmit(e, guide.id);
                  }
                },
                placeholder: "Navigation steps (one per line)",
                autoFocus: true,
                className: "w-full px-3 py-2 rounded-xl bg-[#FCFBF8] dark:bg-[#1B1714] border border-[#1F1B18]/12 dark:border-[#F4EEE6]/14 text-xs text-[#1F1B18] dark:text-[#F4EEE6] outline-none resize-none leading-relaxed"
              }
            ),
            /* @__PURE__ */ jsxRuntimeExports.jsx(
              "input",
              {
                type: "text",
                value: editNotes,
                onChange: (e) => setEditNotes(e.target.value),
                placeholder: "Optional note",
                className: "w-full min-h-[34px] px-3 rounded-xl bg-[#FCFBF8] dark:bg-[#1B1714] border border-[#1F1B18]/12 dark:border-[#F4EEE6]/14 text-xs text-[#1F1B18] dark:text-[#F4EEE6] outline-none"
              }
            ),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-end gap-1.5", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "button",
                {
                  type: "button",
                  onClick: cancelEditing,
                  className: "min-h-[34px] px-3 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#5A5148] dark:text-[#C9BEB0] flex items-center gap-1",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx(X, { size: 12 }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Cancel" })
                  ]
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "button",
                {
                  type: "submit",
                  disabled: !editAppName.trim() || !editTaskTitle.trim() || parseMultilineSteps(editStepsText).length === 0,
                  className: "min-h-[34px] px-3.5 rounded-xl clay-btn-primary text-[11px] font-semibold flex items-center gap-1 disabled:opacity-45",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx(Check, { size: 12 }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Save" })
                  ]
                }
              )
            ] })
          ] }) : /* @__PURE__ */ jsxRuntimeExports.jsxs(jsxRuntimeExports.Fragment, { children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-start justify-between gap-2", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "min-w-0 flex-1 space-y-1", children: /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-1.5 flex-wrap", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "inline-flex items-center px-2 py-0.5 rounded-lg text-[10px] font-semibold uppercase tracking-wide bg-[#2C6769]/12 dark:bg-[#63BEB9]/18 text-[#2C6769] dark:text-[#63BEB9]", children: guide.appName }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] leading-snug break-words", children: guide.taskTitle })
              ] }) }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-0.5 shrink-0", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "button",
                  {
                    type: "button",
                    onClick: () => startEditing(guide),
                    "aria-label": `Edit ${guide.taskTitle}`,
                    className: "min-h-[36px] min-w-[36px] rounded-xl text-[#7A7066] hover:text-[#1F1B18] hover:bg-[#1F1B18]/[0.06] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6] dark:hover:bg-[#F4EEE6]/[0.08] flex items-center justify-center transition-colors",
                    children: /* @__PURE__ */ jsxRuntimeExports.jsx(Pencil, { size: 13 })
                  }
                ),
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "button",
                  {
                    type: "button",
                    onClick: () => {
                      haptics.light();
                      onDeleteGuide(guide.id);
                    },
                    "aria-label": `Delete ${guide.taskTitle}`,
                    className: "min-h-[36px] min-w-[36px] rounded-xl text-[#8A8075] hover:text-[#B93232] hover:bg-[#C93B3B]/10 dark:text-[#9A8E80] dark:hover:text-[#F27D76] dark:hover:bg-[#F27D76]/14 flex items-center justify-center transition-colors",
                    children: /* @__PURE__ */ jsxRuntimeExports.jsx(Trash2, { size: 14 })
                  }
                )
              ] })
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("ol", { className: "space-y-1 pt-0.5", children: guide.steps.map((step, idx) => /* @__PURE__ */ jsxRuntimeExports.jsxs(
              "li",
              {
                className: "flex items-start gap-2 text-xs text-[#4D453D] dark:text-[#D7CCC0] leading-relaxed",
                children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "mt-0.5 w-4 h-4 rounded-full bg-[#1F1B18]/8 dark:bg-[#F4EEE6]/10 text-[10px] font-semibold text-[#5E544B] dark:text-[#C9BEB0] flex items-center justify-center shrink-0 tabular-nums", children: idx + 1 }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "min-w-0 break-words", children: step })
                ]
              },
              `${guide.id}-step-${idx}`
            )) }),
            guide.notes && /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-[11px] text-[#7A7066] dark:text-[#9A8E80] italic pt-0.5", children: [
              "Note: ",
              guide.notes
            ] })
          ] })
        },
        guide.id
      );
    }) }) }),
    guides.length > 0 && /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "pt-1 flex items-center justify-end gap-2", children: confirmClear ? /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-1.5", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(
        "button",
        {
          type: "button",
          onClick: () => {
            haptics.light();
            setConfirmClear(false);
          },
          className: "min-h-[34px] px-2.5 rounded-xl clay-btn-soft text-[11px] font-medium text-[#5A5148] dark:text-[#C9BEB0]",
          children: "Cancel"
        }
      ),
      /* @__PURE__ */ jsxRuntimeExports.jsx(
        "button",
        {
          type: "button",
          onClick: () => {
            haptics.medium();
            setEditingId(null);
            onClearAll();
            setConfirmClear(false);
          },
          className: "min-h-[34px] px-2.5 rounded-xl clay-btn-danger text-[11px] font-semibold",
          children: "Confirm Clear"
        }
      )
    ] }) : /* @__PURE__ */ jsxRuntimeExports.jsx(
      "button",
      {
        type: "button",
        onClick: () => {
          haptics.light();
          setConfirmClear(true);
        },
        className: "min-h-[34px] px-2.5 rounded-xl text-[11px] font-medium text-[#8E2A1C] hover:bg-[#C93B3B]/10 dark:text-[#F27D76] dark:hover:bg-[#F27D76]/14 transition-colors",
        children: "Clear All Guides"
      }
    ) })
  ] });
};
const CATEGORIES = [
  { id: "all", label: "All" },
  { id: "user_profile", label: "Profile" },
  { id: "preferences", label: "Preferences" },
  { id: "habits_routines", label: "Habits" },
  { id: "facts", label: "Facts" },
  { id: "corrections", label: "Corrections" }
];
const MEMORY_PLACEHOLDERS = {
  user_profile: "Save a profile detail — preferred name, role, or location",
  preferences: "Set a response style — language, tone, or formatting preference",
  habits_routines: "Note a recurring routine, schedule, or daily workflow",
  facts: "Record a key fact, project detail, or important reference",
  corrections: "Add a permanent correction JARVIS should always follow"
};
const CATEGORY_SELECT_OPTIONS = [
  { value: "user_profile", label: "User Profile" },
  { value: "preferences", label: "Preferences" },
  { value: "habits_routines", label: "Habits & Routines" },
  { value: "facts", label: "Facts" },
  { value: "corrections", label: "Corrections" }
];
const PRIORITY_SELECT_OPTIONS = [
  { value: 5, label: "Priority 5", badge: "Core" },
  { value: 4, label: "Priority 4", badge: "High" },
  { value: 3, label: "Priority 3", badge: "Normal" },
  { value: 2, label: "Priority 2", badge: "Low" },
  { value: 1, label: "Priority 1", badge: "Note" }
];
const MemoryBankCard = ({
  memories,
  onAddMemory,
  onUpdateMemory,
  onDeleteMemory,
  onClearAll,
  navigationGuides,
  onAddNavigationGuide,
  onUpdateNavigationGuide,
  onDeleteNavigationGuide,
  onClearNavigationGuides
}) => {
  const [activeTab, setActiveTab] = reactExports.useState("memories");
  const [filter, setFilter] = reactExports.useState("all");
  const [isAdding, setIsAdding] = reactExports.useState(false);
  const [newCategory, setNewCategory] = reactExports.useState("user_profile");
  const [newContent, setNewContent] = reactExports.useState("");
  const [newImportance, setNewImportance] = reactExports.useState(5);
  const [editingId, setEditingId] = reactExports.useState(null);
  const [editCategory, setEditCategory] = reactExports.useState("facts");
  const [editContent, setEditContent] = reactExports.useState("");
  const [editImportance, setEditImportance] = reactExports.useState(4);
  const [confirmClear, setConfirmClear] = reactExports.useState(false);
  const visibleMemories = filter === "all" ? memories : memories.filter((m) => m.category === filter);
  const handleSwitchTab = (nextTab) => {
    if (nextTab === activeTab) return;
    haptics.light();
    setActiveTab(nextTab);
    setIsAdding(false);
    setEditingId(null);
    setConfirmClear(false);
  };
  const handleAddSubmit = (e) => {
    e.preventDefault();
    const clean = newContent.trim();
    if (!clean) return;
    haptics.success();
    onAddMemory(newCategory, clean, newImportance);
    setNewContent("");
    setIsAdding(false);
  };
  const startEditing = (item) => {
    haptics.light();
    setIsAdding(false);
    setEditingId(item.id);
    setEditCategory(item.category);
    setEditContent(item.content);
    setEditImportance(item.importance);
  };
  const cancelEditing = () => {
    haptics.light();
    setEditingId(null);
    setEditContent("");
  };
  const handleEditSubmit = (e, id) => {
    e.preventDefault();
    const clean = editContent.trim();
    if (!clean) return;
    haptics.success();
    onUpdateMemory(id, {
      category: editCategory,
      content: clean,
      importance: editImportance
    });
    setEditingId(null);
    setEditContent("");
  };
  return /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card p-4 space-y-3.5", children: [
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-start justify-between gap-3", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5 min-w-0", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#C94B30] dark:text-[#F07A5B] shrink-0", children: /* @__PURE__ */ jsxRuntimeExports.jsx(Brain, { size: 16 }) }),
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Memory Bank" }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 tabular-nums", children: [
            memories.length,
            " ",
            memories.length === 1 ? "memory" : "memories",
            " · ",
            navigationGuides.length,
            " ",
            navigationGuides.length === 1 ? "guide" : "guides"
          ] })
        ] })
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsxs(
        motion.button,
        {
          type: "button",
          whileTap: { scale: 0.94 },
          transition: SPRING_SNAPPY,
          onClick: () => {
            haptics.light();
            setEditingId(null);
            setIsAdding((v) => !v);
          },
          className: "min-h-[38px] px-3 rounded-xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] flex items-center gap-1.5 shrink-0 whitespace-nowrap",
          children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(
              motion.span,
              {
                animate: { rotate: isAdding ? 45 : 0 },
                transition: SPRING_SNAPPY,
                className: "flex items-center justify-center",
                children: /* @__PURE__ */ jsxRuntimeExports.jsx(Plus, { size: 14 })
              }
            ),
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: isAdding ? "Close" : "Add" })
          ]
        }
      )
    ] }),
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "grid grid-cols-2 gap-1 p-1 rounded-2xl clay-inset", role: "tablist", "aria-label": "Memory Bank sections", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsxs(
        "button",
        {
          type: "button",
          role: "tab",
          "aria-selected": activeTab === "memories",
          onClick: () => handleSwitchTab("memories"),
          className: `relative min-h-[36px] px-2.5 rounded-xl text-xs font-semibold flex items-center justify-center gap-1.5 transition-colors ${activeTab === "memories" ? "text-[#1F1B18] dark:text-[#F4EEE6]" : "text-[#6B6259] hover:text-[#1F1B18] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6]"}`,
          children: [
            activeTab === "memories" && /* @__PURE__ */ jsxRuntimeExports.jsx(
              motion.span,
              {
                layoutId: "memory-bank-tab-pill",
                transition: SPRING_SNAPPY,
                className: "absolute inset-0 rounded-xl bg-[#FCFBF8] dark:bg-[#2E2722] shadow-sm",
                "aria-hidden": "true"
              }
            ),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "relative z-10 flex items-center gap-1.5", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(Brain, { size: 13, className: "text-[#C94B30] dark:text-[#F07A5B]" }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Memories" }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "text-[10px] font-mono tabular-nums opacity-75", children: [
                "(",
                memories.length,
                ")"
              ] })
            ] })
          ]
        }
      ),
      /* @__PURE__ */ jsxRuntimeExports.jsxs(
        "button",
        {
          type: "button",
          role: "tab",
          "aria-selected": activeTab === "navigation",
          onClick: () => handleSwitchTab("navigation"),
          className: `relative min-h-[36px] px-2.5 rounded-xl text-xs font-semibold flex items-center justify-center gap-1.5 transition-colors ${activeTab === "navigation" ? "text-[#1F1B18] dark:text-[#F4EEE6]" : "text-[#6B6259] hover:text-[#1F1B18] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6]"}`,
          children: [
            activeTab === "navigation" && /* @__PURE__ */ jsxRuntimeExports.jsx(
              motion.span,
              {
                layoutId: "memory-bank-tab-pill",
                transition: SPRING_SNAPPY,
                className: "absolute inset-0 rounded-xl bg-[#FCFBF8] dark:bg-[#2E2722] shadow-sm",
                "aria-hidden": "true"
              }
            ),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "relative z-10 flex items-center gap-1.5", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(Compass, { size: 13, className: "text-[#2C6769] dark:text-[#63BEB9]" }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Navigation" }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "text-[10px] font-mono tabular-nums opacity-75", children: [
                "(",
                navigationGuides.length,
                ")"
              ] })
            ] })
          ]
        }
      )
    ] }),
    activeTab === "navigation" ? /* @__PURE__ */ jsxRuntimeExports.jsx(
      NavigationGuidesPanel,
      {
        guides: navigationGuides,
        isAdding,
        onSetIsAdding: setIsAdding,
        onAddGuide: onAddNavigationGuide,
        onUpdateGuide: onUpdateNavigationGuide,
        onDeleteGuide: onDeleteNavigationGuide,
        onClearAll: onClearNavigationGuides
      }
    ) : /* @__PURE__ */ jsxRuntimeExports.jsxs(jsxRuntimeExports.Fragment, { children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { initial: false, children: isAdding && /* @__PURE__ */ jsxRuntimeExports.jsx(
        motion.form,
        {
          initial: { opacity: 0, height: 0, y: -6 },
          animate: { opacity: 1, height: "auto", y: 0 },
          exit: { opacity: 0, height: 0, y: -6 },
          transition: { duration: 0.26, ease: EASE_OUT_EXPO },
          onSubmit: handleAddSubmit,
          className: "overflow-hidden",
          children: /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl clay-inset p-3 space-y-2.5", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "grid grid-cols-2 gap-2", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                ClaySelect,
                {
                  value: newCategory,
                  options: CATEGORY_SELECT_OPTIONS,
                  onChange: setNewCategory,
                  ariaLabel: "Memory category"
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsx(
                ClaySelect,
                {
                  value: newImportance,
                  options: PRIORITY_SELECT_OPTIONS,
                  onChange: setNewImportance,
                  ariaLabel: "Memory importance"
                }
              )
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsx(
              "textarea",
              {
                value: newContent,
                onChange: (e) => setNewContent(e.target.value),
                onKeyDown: (e) => {
                  if (e.key === "Escape") {
                    e.preventDefault();
                    setIsAdding(false);
                  } else if (e.key === "Enter" && (e.metaKey || e.ctrlKey)) {
                    e.preventDefault();
                    handleAddSubmit(e);
                  }
                },
                rows: 2,
                placeholder: MEMORY_PLACEHOLDERS[newCategory],
                maxLength: 220,
                className: "w-full rounded-xl bg-[#FCFBF8] dark:bg-[#1B1714] border border-[#1F1B18]/10 dark:border-[#F4EEE6]/14 px-3 py-2 text-xs text-[#1F1B18] dark:text-[#F4EEE6] placeholder-[#8A8075] dark:placeholder-[#8E8275] outline-none resize-none leading-relaxed"
              }
            ),
            /* @__PURE__ */ jsxRuntimeExports.jsxs(
              "button",
              {
                type: "submit",
                disabled: !newContent.trim(),
                className: "w-full min-h-[40px] rounded-xl clay-btn-primary text-xs font-semibold flex items-center justify-center gap-1.5 disabled:opacity-50",
                children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx(Check, { size: 14 }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Save to Memory Bank" })
                ]
              }
            )
          ] })
        },
        "add-memory-form"
      ) }),
      /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "flex items-center gap-1.5 overflow-x-auto pb-0.5 no-scrollbar", children: CATEGORIES.map((cat) => {
        const active = filter === cat.id;
        return /* @__PURE__ */ jsxRuntimeExports.jsxs(
          "button",
          {
            type: "button",
            onClick: () => {
              haptics.light();
              setFilter(cat.id);
            },
            className: `relative min-h-[34px] px-2.5 rounded-xl text-xs font-medium whitespace-nowrap shrink-0 transition-colors ${active ? "text-white" : "bg-[#EDE7DC]/70 dark:bg-[#2A231E] text-[#5E544B] hover:text-[#1F1B18] dark:text-[#C9BEB0] dark:hover:text-[#F4EEE6]"}`,
            children: [
              active && /* @__PURE__ */ jsxRuntimeExports.jsx(
                motion.span,
                {
                  layoutId: "memory-category-pill",
                  transition: SPRING_SNAPPY,
                  className: "absolute inset-0 rounded-xl clay-btn-teal",
                  "aria-hidden": "true"
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "relative z-10", children: cat.label })
            ]
          },
          cat.id
        );
      }) }),
      visibleMemories.length === 0 ? /* @__PURE__ */ jsxRuntimeExports.jsxs(
        motion.div,
        {
          initial: { opacity: 0, y: 4 },
          animate: { opacity: 1, y: 0 },
          transition: { duration: 0.22, ease: EASE_FLUID },
          className: "rounded-2xl clay-inset px-3.5 py-4 text-center space-y-1",
          children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-medium text-[#4A4139] dark:text-[#EAE2D7]", children: memories.length === 0 ? "No memories yet" : "Nothing in this category" }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#73685E] dark:text-[#A89C8E]", children: memories.length === 0 ? "Details learned from chat or added manually appear here." : "Tap Add to save one here." })
          ]
        }
      ) : /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "max-h-60 overflow-y-auto space-y-2 pr-0.5 custom-scrollbar", children: /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { initial: false, children: visibleMemories.map((item) => {
        const isEditingThis = editingId === item.id;
        return /* @__PURE__ */ jsxRuntimeExports.jsx(
          motion.div,
          {
            initial: { opacity: 0, y: 6 },
            animate: { opacity: 1, y: 0 },
            exit: { opacity: 0, y: -4 },
            transition: { duration: 0.18, ease: EASE_OUT_EXPO },
            className: "rounded-2xl clay-surface-soft px-3.5 py-2.5 transform-gpu",
            children: isEditingThis ? /* @__PURE__ */ jsxRuntimeExports.jsxs(
              "form",
              {
                onSubmit: (e) => handleEditSubmit(e, item.id),
                className: "space-y-2.5",
                children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "grid grid-cols-2 gap-2", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx(
                      ClaySelect,
                      {
                        value: editCategory,
                        options: CATEGORY_SELECT_OPTIONS,
                        onChange: setEditCategory,
                        ariaLabel: "Edit memory category",
                        compact: true
                      }
                    ),
                    /* @__PURE__ */ jsxRuntimeExports.jsx(
                      ClaySelect,
                      {
                        value: editImportance,
                        options: PRIORITY_SELECT_OPTIONS,
                        onChange: setEditImportance,
                        ariaLabel: "Edit memory priority",
                        compact: true
                      }
                    )
                  ] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx(
                    "textarea",
                    {
                      value: editContent,
                      onChange: (e) => setEditContent(e.target.value),
                      onKeyDown: (e) => {
                        if (e.key === "Escape") {
                          e.preventDefault();
                          cancelEditing();
                        } else if (e.key === "Enter" && (e.metaKey || e.ctrlKey)) {
                          e.preventDefault();
                          handleEditSubmit(e, item.id);
                        }
                      },
                      rows: 2,
                      placeholder: MEMORY_PLACEHOLDERS[editCategory],
                      maxLength: 220,
                      "aria-label": "Edit memory text",
                      autoFocus: true,
                      className: "w-full rounded-xl bg-[#FCFBF8] dark:bg-[#1B1714] border border-[#1F1B18]/12 dark:border-[#F4EEE6]/14 px-3 py-2 text-xs text-[#1F1B18] dark:text-[#F4EEE6] placeholder-[#8A8075] dark:placeholder-[#8E8275] outline-none resize-none leading-relaxed"
                    }
                  ),
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-end gap-1.5", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsxs(
                      "button",
                      {
                        type: "button",
                        onClick: cancelEditing,
                        className: "min-h-[34px] px-3 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#5A5148] dark:text-[#C9BEB0] flex items-center gap-1",
                        children: [
                          /* @__PURE__ */ jsxRuntimeExports.jsx(X, { size: 12 }),
                          /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Cancel" })
                        ]
                      }
                    ),
                    /* @__PURE__ */ jsxRuntimeExports.jsxs(
                      "button",
                      {
                        type: "submit",
                        disabled: !editContent.trim(),
                        className: "min-h-[34px] px-3.5 rounded-xl clay-btn-primary text-[11px] font-semibold flex items-center gap-1 disabled:opacity-45",
                        children: [
                          /* @__PURE__ */ jsxRuntimeExports.jsx(Check, { size: 12 }),
                          /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Save" })
                        ]
                      }
                    )
                  ] })
                ]
              }
            ) : /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-start justify-between gap-2", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0 flex-1", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] font-medium", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: MEMORY_CATEGORY_LABELS[item.category] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("span", { "aria-hidden": "true", children: " · " }),
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "font-mono tabular-nums", children: [
                    "P",
                    item.importance,
                    "/5"
                  ] })
                ] }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#1F1B18] dark:text-[#F4EEE6] leading-relaxed mt-0.5 break-words", children: item.content })
              ] }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-0.5 shrink-0", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "button",
                  {
                    type: "button",
                    onClick: () => startEditing(item),
                    "aria-label": "Edit memory",
                    className: "min-h-[36px] min-w-[36px] rounded-xl text-[#7A7066] hover:text-[#1F1B18] hover:bg-[#1F1B18]/[0.06] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6] dark:hover:bg-[#F4EEE6]/[0.08] flex items-center justify-center transition-colors",
                    children: /* @__PURE__ */ jsxRuntimeExports.jsx(Pencil, { size: 13 })
                  }
                ),
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "button",
                  {
                    type: "button",
                    onClick: () => {
                      haptics.light();
                      onDeleteMemory(item.id);
                    },
                    "aria-label": "Delete memory",
                    className: "min-h-[36px] min-w-[36px] rounded-xl text-[#8A8075] hover:text-[#B93232] hover:bg-[#C93B3B]/10 dark:text-[#9A8E80] dark:hover:text-[#F27D76] dark:hover:bg-[#F27D76]/14 flex items-center justify-center transition-colors",
                    children: /* @__PURE__ */ jsxRuntimeExports.jsx(Trash2, { size: 14 })
                  }
                )
              ] })
            ] })
          },
          item.id
        );
      }) }) }),
      memories.length > 0 && /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "pt-1 flex items-center justify-end gap-2", children: confirmClear ? /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-1.5", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "button",
          {
            type: "button",
            onClick: () => setConfirmClear(false),
            className: "min-h-[34px] px-2.5 rounded-xl clay-btn-soft text-[11px] font-medium text-[#5A5148] dark:text-[#C9BEB0]",
            children: "Cancel"
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "button",
          {
            type: "button",
            onClick: () => {
              haptics.medium();
              setEditingId(null);
              onClearAll();
              setConfirmClear(false);
            },
            className: "min-h-[34px] px-2.5 rounded-xl clay-btn-danger text-[11px] font-semibold",
            children: "Confirm Clear"
          }
        )
      ] }) : /* @__PURE__ */ jsxRuntimeExports.jsx(
        "button",
        {
          type: "button",
          onClick: () => {
            haptics.light();
            setConfirmClear(true);
          },
          className: "min-h-[34px] px-2.5 rounded-xl text-[11px] font-medium text-[#8E2A1C] hover:bg-[#C93B3B]/10 dark:text-[#F27D76] dark:hover:bg-[#F27D76]/14 transition-colors",
          children: "Clear All"
        }
      ) })
    ] })
  ] });
};
const GeminiApiKeyCard = () => {
  const [apiKeyInput, setApiKeyInput] = reactExports.useState(() => getCustomApiKey());
  const [savedApiKey, setSavedApiKey] = reactExports.useState(() => getCustomApiKey());
  const [showApiKey, setShowApiKey] = reactExports.useState(false);
  const [apiKeyError, setApiKeyError] = reactExports.useState(null);
  const [apiKeyNotice, setApiKeyNotice] = reactExports.useState(null);
  const handleSaveApiKey = () => {
    haptics.light();
    setApiKeyError(null);
    setApiKeyNotice(null);
    const result = setCustomApiKey(apiKeyInput);
    if (!result.ok) {
      haptics.error();
      setApiKeyError(result.error || "Invalid API key.");
      return;
    }
    setApiKeyInput(result.value);
    setSavedApiKey(result.value);
    setApiKeyNotice(result.value ? "API key saved." : "API key cleared.");
    haptics.success();
    window.setTimeout(() => setApiKeyNotice(null), 2400);
  };
  const handleClearApiKey = () => {
    haptics.light();
    clearCustomApiKey();
    setApiKeyInput("");
    setSavedApiKey("");
    setShowApiKey(false);
    setApiKeyError(null);
    setApiKeyNotice("Using built-in default.");
    window.setTimeout(() => setApiKeyNotice(null), 2400);
  };
  const hasSavedKey = savedApiKey.length > 0;
  const hasUnsavedKeyChanges = apiKeyInput.trim() !== savedApiKey;
  return /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card p-4 space-y-3", children: [
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5 min-w-0", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#DC5537] dark:text-[#F07A5B] shrink-0", children: /* @__PURE__ */ jsxRuntimeExports.jsx(KeyRound, { size: 16 }) }),
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "Gemini API Key" }),
          /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] truncate", children: "Stored locally on this device" })
        ] })
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsx(
        "span",
        {
          className: `text-[11px] font-medium whitespace-nowrap shrink-0 ${hasSavedKey ? "text-[#2C6E63] dark:text-[#63BEB9]" : "text-[#7A7066] dark:text-[#9A8E80]"}`,
          children: hasSavedKey ? "Direct Key" : "Default"
        }
      )
    ] }),
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-2", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "relative flex items-center", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "input",
          {
            type: showApiKey ? "text" : "password",
            value: apiKeyInput,
            onChange: (e) => {
              setApiKeyInput(e.target.value);
              setApiKeyError(null);
              setApiKeyNotice(null);
            },
            placeholder: "Paste your Gemini API key",
            autoComplete: "off",
            spellCheck: false,
            "aria-label": "Gemini API key",
            className: "w-full min-h-[44px] pl-3.5 pr-11 rounded-2xl clay-inset text-xs text-[#1F1B18] dark:text-[#F4EEE6] placeholder:text-[#8E8479] dark:placeholder:text-[#8E8275] focus:outline-none font-mono"
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "button",
          {
            type: "button",
            onClick: () => {
              haptics.light();
              setShowApiKey((v) => !v);
            },
            "aria-label": showApiKey ? "Hide Gemini API key" : "Show Gemini API key",
            className: "absolute right-1.5 min-h-[36px] min-w-[36px] rounded-xl flex items-center justify-center text-[#6B6259] hover:text-[#1F1B18] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6] transition-colors",
            children: showApiKey ? /* @__PURE__ */ jsxRuntimeExports.jsx(EyeOff, { size: 16 }) : /* @__PURE__ */ jsxRuntimeExports.jsx(Eye, { size: 16 })
          }
        )
      ] }),
      apiKeyError && /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#B93829] dark:text-[#F27D76] font-medium px-0.5", children: apiKeyError }),
      apiKeyNotice && !apiKeyError && /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#2C6E63] dark:text-[#63BEB9] font-medium px-0.5", children: apiKeyNotice }),
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "button",
          {
            type: "button",
            onClick: handleSaveApiKey,
            disabled: !apiKeyInput.trim() || !hasUnsavedKeyChanges && hasSavedKey,
            className: "flex-1 min-h-[42px] px-4 rounded-2xl clay-btn-primary text-xs font-semibold disabled:opacity-50",
            children: "Save Key"
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsxs(
          "button",
          {
            type: "button",
            onClick: handleClearApiKey,
            disabled: !hasSavedKey && !apiKeyInput,
            className: "min-h-[42px] px-3.5 rounded-2xl clay-btn-soft text-xs font-semibold text-[#5E544B] dark:text-[#C9BEB0] flex items-center justify-center gap-1.5 disabled:opacity-45",
            children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(Trash2, { size: 13 }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Clear" })
            ]
          }
        )
      ] })
    ] })
  ] });
};
const DEFAULT_PERMS = {
  accessibility: false,
  callPhone: false,
  contacts: false,
  microphone: false,
  camera: false,
  notifications: false,
  overlay: false,
  dndPolicy: false,
  writeSettings: false,
  batteryUnrestricted: false,
  screenShareActive: false,
  screenShareMode: "none",
  canAccessibilityScreenshot: false,
  manufacturer: "Android",
  oemSkin: "Android"
};
const MobileAutomationBridgeCard = () => {
  const isNativeApk = isNativeApp();
  const [perms, setPerms] = reactExports.useState(DEFAULT_PERMS);
  const [autoVision, setAutoVision] = reactExports.useState(() => getAutoScreenVisionEnabled());
  const [busyAction, setBusyAction] = reactExports.useState(null);
  const lastActionAtRef = React.useRef(0);
  const canRunAction = () => {
    const now = Date.now();
    if (now - lastActionAtRef.current < 320) return false;
    lastActionAtRef.current = now;
    return true;
  };
  const refreshStatus = reactExports.useCallback(() => {
    if (!isNativeApk) return;
    void getNativePermissionsStatus().then((res) => {
      if (!res) return;
      setPerms((prev) => {
        const merged = { ...prev, ...res };
        if (prev.accessibility === merged.accessibility && prev.callPhone === merged.callPhone && prev.contacts === merged.contacts && prev.microphone === merged.microphone && prev.camera === merged.camera && prev.notifications === merged.notifications && prev.overlay === merged.overlay && prev.dndPolicy === merged.dndPolicy && prev.writeSettings === merged.writeSettings && prev.batteryUnrestricted === merged.batteryUnrestricted && prev.screenShareActive === merged.screenShareActive && prev.screenShareMode === merged.screenShareMode && prev.canAccessibilityScreenshot === merged.canAccessibilityScreenshot && prev.manufacturer === merged.manufacturer && prev.oemSkin === merged.oemSkin) {
          return prev;
        }
        return merged;
      });
    });
  }, [isNativeApk]);
  reactExports.useEffect(() => {
    if (!isNativeApk) return;
    refreshStatus();
    const pollTimer = window.setInterval(refreshStatus, 2500);
    const unsubState = subscribeNativeScreenShareState((ev) => {
      setPerms((prev) => {
        const nextActive = Boolean(ev.active);
        const nextMode = ev.mode || "none";
        if (prev.screenShareActive === nextActive && prev.screenShareMode === nextMode) {
          return prev;
        }
        return {
          ...prev,
          screenShareActive: nextActive,
          screenShareMode: nextMode
        };
      });
    });
    window.addEventListener("focus", refreshStatus);
    document.addEventListener("visibilitychange", refreshStatus);
    return () => {
      window.clearInterval(pollTimer);
      unsubState();
      window.removeEventListener("focus", refreshStatus);
      document.removeEventListener("visibilitychange", refreshStatus);
    };
  }, [isNativeApk, refreshStatus]);
  if (!isNativeApk) {
    return null;
  }
  const allChecks = [
    Boolean(perms.accessibility),
    Boolean(perms.overlay),
    Boolean(perms.writeSettings),
    Boolean(perms.batteryUnrestricted)
  ];
  const grantedTotalCount = allChecks.filter(Boolean).length;
  const handleToggleScreenShare = async () => {
    if (busyAction !== null || !canRunAction()) return;
    haptics.medium();
    setBusyAction("screen_share");
    try {
      if (perms.screenShareActive) {
        await stopNativeScreenShare();
      } else {
        await startNativeScreenShare("auto", 1400);
      }
      refreshStatus();
    } finally {
      setBusyAction(null);
    }
  };
  const handleFullMediaProjection = async () => {
    if (busyAction !== null || !canRunAction()) return;
    haptics.medium();
    setBusyAction("media_projection");
    try {
      await startNativeScreenShare("media_projection", 1200);
      refreshStatus();
    } finally {
      setBusyAction(null);
    }
  };
  const handleToggleAutoVision = () => {
    haptics.light();
    const next = !autoVision;
    setAutoVision(next);
    setAutoScreenVisionEnabled(next);
  };
  const StatusBadge = ({ active }) => /* @__PURE__ */ jsxRuntimeExports.jsx(
    "span",
    {
      className: `text-[11px] font-semibold whitespace-nowrap shrink-0 px-2.5 py-1 rounded-lg ${active ? "bg-[#EAF5F2] dark:bg-[#192F2B] text-[#1E5950] dark:text-[#63BEB9]" : "text-[#8A8075] dark:text-[#8E8275]"}`,
      children: active ? "Active" : "Off"
    }
  );
  return /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card p-4 space-y-3.5", children: [
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2.5 min-w-0", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5 min-w-0", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0", children: /* @__PURE__ */ jsxRuntimeExports.jsx(ShieldCheck, { size: 16 }) }),
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "Permission & OEM Health Manager" }),
          /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] truncate", children: perms.oemSkin && perms.oemSkin !== "Android" ? `${perms.oemSkin} · Screen vision, voice & system control` : "Screen vision, app launching & background resilience" })
        ] })
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "text-[11px] font-mono tabular-nums font-semibold px-2.5 py-1 rounded-xl clay-inset text-[#2C6769] dark:text-[#63BEB9] shrink-0", children: [
        grantedTotalCount,
        "/",
        allChecks.length
      ] })
    ] }),
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl clay-inset divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.08] overflow-hidden", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "px-3.5 py-2.5 flex items-center justify-between gap-3", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5 min-w-0", children: [
          perms.screenShareActive ? /* @__PURE__ */ jsxRuntimeExports.jsx(Monitor, { size: 15, className: "text-[#2C6E63] dark:text-[#63BEB9] shrink-0" }) : /* @__PURE__ */ jsxRuntimeExports.jsx(MonitorOff, { size: 15, className: "text-[#6B6259] dark:text-[#A89C8E] shrink-0" }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "Live Screen Share" }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate", children: perms.screenShareActive ? perms.screenShareMode === "media_projection" ? "Streaming full screen (MediaProjection)" : "Streaming screen vision (Accessibility)" : "Lets JARVIS see your screen before every tap" })
          ] })
        ] }),
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-1.5 shrink-0", children: [
          !perms.screenShareActive && !perms.accessibility && /* @__PURE__ */ jsxRuntimeExports.jsx(
            "button",
            {
              type: "button",
              disabled: busyAction !== null,
              onClick: () => void handleFullMediaProjection(),
              className: "min-h-[36px] px-2.5 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#1F1B18] dark:text-[#F4EEE6] whitespace-nowrap",
              children: "Full"
            }
          ),
          /* @__PURE__ */ jsxRuntimeExports.jsx(
            "button",
            {
              type: "button",
              disabled: busyAction !== null,
              onClick: () => void handleToggleScreenShare(),
              className: `min-h-[36px] px-3 rounded-xl text-[11px] font-semibold whitespace-nowrap ${perms.screenShareActive ? "clay-btn-danger" : "clay-btn-teal"}`,
              children: perms.screenShareActive ? "Stop" : "Start"
            }
          )
        ] })
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsxs(
        "button",
        {
          type: "button",
          role: "switch",
          "aria-checked": autoVision,
          onClick: handleToggleAutoVision,
          className: "w-full px-3.5 py-2.5 flex items-center justify-between gap-3 text-left hover:bg-[#1F1B18]/[0.02] dark:hover:bg-[#F4EEE6]/[0.03] transition-colors",
          children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5 min-w-0", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(Eye, { size: 15, className: "text-[#2C6769] dark:text-[#63BEB9] shrink-0" }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "Auto Screen Vision in Live Call" }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate", children: "Automatically stream screen during voice calls" })
              ] })
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsx(
              "span",
              {
                className: `w-11 h-6 rounded-full p-0.5 transition-colors duration-150 shrink-0 flex items-center ${autoVision ? "clay-btn-teal" : "bg-[#DED6C9] dark:bg-[#2F2822]"}`,
                children: /* @__PURE__ */ jsxRuntimeExports.jsx(
                  motion.span,
                  {
                    initial: false,
                    animate: { x: autoVision ? 20 : 0 },
                    transition: SPRING_SNAPPY,
                    className: "w-5 h-5 rounded-full bg-[#FFFDF9] dark:bg-[#F4EEE6] shadow-sm transform-gpu"
                  }
                )
              }
            )
          ]
        }
      )
    ] }),
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl clay-inset divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.08] overflow-hidden", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "px-3.5 py-2.5 flex items-center justify-between gap-3", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5 min-w-0", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx(Hand, { size: 15, className: "text-[#2C6769] dark:text-[#63BEB9] shrink-0" }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "Screen Control & Vision" }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate", children: perms.accessibility ? "Accessibility active · Reads UI & auto-sends" : "Required for auto-send, auto-play & exact taps" })
          ] })
        ] }),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "button",
          {
            type: "button",
            onClick: () => {
              haptics.light();
              void openNativeAccessibilitySettings();
            },
            className: `min-h-[36px] px-3 rounded-xl text-[11px] font-semibold whitespace-nowrap shrink-0 transition-colors ${perms.accessibility ? "clay-btn-teal text-white" : "clay-btn-primary text-white"}`,
            children: perms.accessibility ? "Active" : "Enable"
          }
        )
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "px-3.5 py-2.5 flex items-center justify-between gap-3", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5 min-w-0", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx(Layers, { size: 15, className: "text-[#2C6769] dark:text-[#63BEB9] shrink-0" }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "Display Over Other Apps" }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate", children: perms.overlay ? "Background app launching unlocked" : "Lets JARVIS launch apps from background" })
          ] })
        ] }),
        perms.overlay ? /* @__PURE__ */ jsxRuntimeExports.jsx(StatusBadge, { active: true }) : /* @__PURE__ */ jsxRuntimeExports.jsx(
          "button",
          {
            type: "button",
            onClick: () => {
              haptics.light();
              void openNativeOverlaySettings();
            },
            className: "min-h-[36px] px-3 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#1F1B18] dark:text-[#F4EEE6] whitespace-nowrap shrink-0",
            children: "Allow"
          }
        )
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "px-3.5 py-2.5 flex items-center justify-between gap-3", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5 min-w-0", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx(SlidersHorizontal, { size: 15, className: "text-[#2C6769] dark:text-[#63BEB9] shrink-0" }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "Modify System Settings" }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate", children: perms.writeSettings ? "Direct screen brightness & system settings active" : "Allow JARVIS to set exact screen brightness" })
          ] })
        ] }),
        perms.writeSettings ? /* @__PURE__ */ jsxRuntimeExports.jsx(StatusBadge, { active: true }) : /* @__PURE__ */ jsxRuntimeExports.jsx(
          "button",
          {
            type: "button",
            onClick: () => {
              haptics.light();
              void openNativeWriteSettingsPermission();
            },
            className: "min-h-[36px] px-3 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#1F1B18] dark:text-[#F4EEE6] whitespace-nowrap shrink-0",
            children: "Allow"
          }
        )
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "px-3.5 py-2.5 flex items-center justify-between gap-3", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5 min-w-0", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx(BatteryCharging, { size: 15, className: "text-[#2C6769] dark:text-[#63BEB9] shrink-0" }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "Unrestricted Battery" }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate", children: perms.batteryUnrestricted ? "Unrestricted background execution active" : "Keep voice & screen vision alive in background" })
          ] })
        ] }),
        perms.batteryUnrestricted ? /* @__PURE__ */ jsxRuntimeExports.jsx(StatusBadge, { active: true }) : /* @__PURE__ */ jsxRuntimeExports.jsx(
          "button",
          {
            type: "button",
            onClick: () => {
              haptics.light();
              void requestNativeUnrestrictedBattery().then(() => refreshStatus());
            },
            className: "min-h-[36px] px-3 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#1F1B18] dark:text-[#F4EEE6] whitespace-nowrap shrink-0",
            children: "Allow"
          }
        )
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "px-3.5 py-2.5 flex items-center justify-between gap-3", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5 min-w-0", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx(Cpu, { size: 15, className: "text-[#2C6769] dark:text-[#63BEB9] shrink-0" }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "OEM Background Autostart" }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-[11px] text-[#6B6259] dark:text-[#A89C8E] truncate", children: [
              "Prevent ",
              perms.oemSkin && perms.oemSkin !== "Android" ? perms.oemSkin : "OEM",
              " task killer from stopping JARVIS"
            ] })
          ] })
        ] }),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "button",
          {
            type: "button",
            onClick: () => {
              haptics.light();
              void openNativeOemAutoStartSettings();
            },
            className: "min-h-[36px] px-3 rounded-xl clay-btn-soft text-[11px] font-semibold text-[#1F1B18] dark:text-[#F4EEE6] whitespace-nowrap shrink-0",
            children: "Configure"
          }
        )
      ] })
    ] })
  ] });
};
const DEFAULT_PUBLIC_JARVIS_ORIGIN = "https://ais-pre-z3zzxe47pyl5yji66pavqz-638226836144.asia-southeast1.run.app";
function resolveInstallerOrigin() {
  var _a;
  if (typeof window !== "undefined" && ((_a = window.location) == null ? void 0 : _a.origin)) {
    const origin = window.location.origin.replace(/\/+$/, "");
    if (/^https?:\/\//i.test(origin) && !/^https?:\/\/localhost(?::\d+)?$/i.test(origin) && !/^capacitor:\/\//i.test(origin)) {
      return origin;
    }
  }
  return DEFAULT_PUBLIC_JARVIS_ORIGIN;
}
function buildOneLinePowerShellCommand(options) {
  const origin = ((options == null ? void 0 : options.origin) || resolveInstallerOrigin()).replace(/\/+$/, "");
  const installerUrl = `${origin}/install-jarvis-pc.ps1`;
  const localFlag = (options == null ? void 0 : options.localOnly) ? " -LocalOnly" : "";
  return `[Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12; & ([scriptblock]::Create((irm '${installerUrl}'))) -SourceBaseUrl '${origin}'${localFlag}`;
}
function encodeUtf8ToBase64(text) {
  const bytes = new TextEncoder().encode(text);
  let binary = "";
  const chunkSize = 32768;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    const slice = bytes.subarray(i, i + chunkSize);
    binary += String.fromCharCode(...slice);
  }
  return btoa(binary);
}
function buildPowerShellInstallerContent(options) {
  const defaultOrigin = ((options == null ? void 0 : options.sourceBaseUrl) || DEFAULT_PUBLIC_JARVIS_ORIGIN).replace(/\/+$/, "");
  const embeddedB64 = (options == null ? void 0 : options.embeddedBridgePython) ? encodeUtf8ToBase64(options.embeddedBridgePython) : "";
  const defaultLocalFlag = (options == null ? void 0 : options.localOnlyDefault) ? "$true" : "$false";
  return `#Requires -Version 5.1
<#
.SYNOPSIS
  JARVIS PC Automation Bridge — One-Command Windows Setup (v4.2)
.DESCRIPTION
  Automatically installs Python 3.12 (if needed), creates an isolated virtual environment
  with all PC automation libraries, configures silent Windows login auto-start, and starts
  the JARVIS PC Bridge with one universal address + security token for both PC Website & Android APK.
#>
param(
    [string]$SourceBaseUrl = '${defaultOrigin}',
    [int]$Port = 8765,
    [switch]$LocalOnly,
    [switch]$ResetToken,
    [switch]$NoAutoStart
)

$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

if (${defaultLocalFlag} -and -not $PSBoundParameters.ContainsKey('LocalOnly')) {
    $LocalOnly = [System.Management.Automation.SwitchParameter]::new($true)
}

$InstallDir = Join-Path $env:LOCALAPPDATA 'JarvisPCBridge'
$VenvDir = Join-Path $InstallDir 'venv'
$BridgeScriptPath = Join-Path $InstallDir 'jarvis_os_bridge.py'
$ConfigPath = Join-Path $InstallDir 'config.json'
$PidPath = Join-Path $InstallDir 'bridge.pid'
$VbsLauncherPath = Join-Path $InstallDir 'start-jarvis-bridge.vbs'
$EmbeddedBridgeBase64 = '${embeddedB64}'
$PythonDownloadVersion = '3.12.10'
$RequiredPackages = @(
    'pyautogui',
    'psutil',
    'pyperclip',
    'pygetwindow',
    'pillow',
    'mss',
    'pycaw',
    'comtypes',
    'screen-brightness-control'
)

function Write-Step([string]$Step, [string]$Message) {
    Write-Host ""
    Write-Host "[$Step] $Message" -ForegroundColor Cyan
}

function Write-Ok([string]$Message) {
    Write-Host "  [OK] $Message" -ForegroundColor Green
}

function Write-Warn([string]$Message) {
    Write-Host "  [!] $Message" -ForegroundColor Yellow
}

function Write-Utf8NoBom([string]$Path, [string]$Content) {
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($Path, $Content, $utf8NoBom)
}

function Test-RealCompatiblePython([string]$ExePath) {
    if ([string]::IsNullOrWhiteSpace($ExePath)) { return $false }
    if (-not (Test-Path -LiteralPath $ExePath -PathType Leaf)) { return $false }
    if ($ExePath -match '\\\\WindowsApps\\\\') { return $false }
    try {
        $ver = & $ExePath -c "import sys; print(f'{sys.version_info.major}.{sys.version_info.minor}')" 2>$null
        if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($ver)) { return $false }
        $parts = $ver.Trim().Split('.')
        if ($parts.Length -lt 2) { return $false }
        $maj = [int]$parts[0]
        $min = [int]$parts[1]
        # Pin Python 3.10 - 3.12 for guaranteed pre-built Windows binary wheels (pycaw/comtypes/pillow/mss)
        return ($maj -eq 3 -and $min -ge 10 -and $min -le 12)
    } catch {
        return $false
    }
}

function Find-CompatiblePython {
    # 1. Check Windows py launcher for exact 3.12 first, then 3.11 / 3.10
    if (Get-Command py -ErrorAction SilentlyContinue) {
        foreach ($verFlag in @('-3.12', '-3.11', '-3.10')) {
            try {
                $found = & py $verFlag -c "import sys; print(sys.executable)" 2>$null
                if ($LASTEXITCODE -eq 0 -and (Test-RealCompatiblePython ($found | Select-Object -First 1))) {
                    return ($found | Select-Object -First 1).Trim()
                }
            } catch {}
        }
    }

    # 2. Check standard per-user and system install directories
    $candidatePaths = @(
        (Join-Path $env:LOCALAPPDATA 'Programs\\Python\\Python312\\python.exe'),
        'C:\\Program Files\\Python312\\python.exe',
        (Join-Path $env:LOCALAPPDATA 'Programs\\Python\\Python311\\python.exe'),
        'C:\\Program Files\\Python311\\python.exe',
        (Join-Path $env:LOCALAPPDATA 'Programs\\Python\\Python310\\python.exe'),
        'C:\\Program Files\\Python310\\python.exe'
    )
    foreach ($p in $candidatePaths) {
        if (Test-RealCompatiblePython $p) {
            return $p
        }
    }

    # 3. Check PATH (strictly skipping WindowsApps Store alias stub)
    foreach ($cmdName in @('python', 'python3')) {
        try {
            $cmds = Get-Command $cmdName -All -ErrorAction SilentlyContinue
            foreach ($c in $cmds) {
                if ($c.Source -and (Test-RealCompatiblePython $c.Source)) {
                    return $c.Source
                }
            }
        } catch {}
    }

    return $null
}

function Install-ExactPython312 {
    Write-Warn "Python 3.12 not found. Installing Python $PythonDownloadVersion silently (per-user, no Admin needed)..."

    # Try winget first if present
    if (Get-Command winget -ErrorAction SilentlyContinue) {
        try {
            Write-Host "  Installing via winget (Python.Python.3.12)..." -ForegroundColor DarkGray
            $wgArgs = @(
                'install', '--id', 'Python.Python.3.12', '--exact',
                '--silent', '--scope', 'user',
                '--accept-package-agreements', '--accept-source-agreements'
            )
            $proc = Start-Process -FilePath 'winget' -ArgumentList $wgArgs -Wait -PassThru -NoNewWindow
            if ($proc.ExitCode -eq 0) {
                $detected = Find-CompatiblePython
                if ($detected) { return $detected }
            }
        } catch {
            Write-Warn "winget step skipped; falling back to official python.org installer."
        }
    }

    # Direct official python.org silent per-user installer fallback
    $arch = if ($env:PROCESSOR_ARCHITECTURE -eq 'ARM64') { 'arm64' } else { 'amd64' }
    $installerName = "python-$PythonDownloadVersion-$arch.exe"
    $installerUrl = "https://www.python.org/ftp/python/$PythonDownloadVersion/$installerName"
    $tempInstaller = Join-Path $env:TEMP $installerName

    Write-Host "  Downloading official Python $PythonDownloadVersion ($arch) from python.org..." -ForegroundColor DarkGray
    Invoke-WebRequest -Uri $installerUrl -OutFile $tempInstaller -UseBasicParsing

    Write-Host "  Running silent per-user Python installation (this takes ~30-60 seconds)..." -ForegroundColor DarkGray
    $installArgs = '/quiet InstallAllUsers=0 PrependPath=1 Include_pip=1 Include_launcher=1 Include_test=0 Shortcuts=0'
    $p = Start-Process -FilePath $tempInstaller -ArgumentList $installArgs -Wait -PassThru
    Remove-Item -LiteralPath $tempInstaller -Force -ErrorAction SilentlyContinue

    if ($p.ExitCode -ne 0) {
        throw "Python $PythonDownloadVersion silent installation exited with code $($p.ExitCode)."
    }

    $detectedAfter = Find-CompatiblePython
    if (-not $detectedAfter) {
        throw "Python $PythonDownloadVersion installed, but python.exe could not be located. Please reopen PowerShell and re-run."
    }
    return $detectedAfter
}

function New-RandomBridgeToken([int]$Length = 24) {
    $chars = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'
    $bytes = New-Object byte[] $Length
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    $rng.GetBytes($bytes)
    $sb = New-Object System.Text.StringBuilder
    for ($i = 0; $i -lt $Length; $i++) {
        [void]$sb.Append($chars[$bytes[$i] % $chars.Length])
    }
    return $sb.ToString()
}

function Stop-ExistingBridge {
    if (Test-Path -LiteralPath $PidPath) {
        try {
            $oldPid = [int](Get-Content -LiteralPath $PidPath -Raw).Trim()
            if ($oldPid -gt 0) {
                $proc = Get-Process -Id $oldPid -ErrorAction SilentlyContinue
                if ($proc -and $proc.ProcessName -match '^python') {
                    Stop-Process -Id $oldPid -Force -ErrorAction SilentlyContinue
                    Start-Sleep -Milliseconds 300
                }
            }
        } catch {}
    }
    # Also stop any stray jarvis_os_bridge.py process owned by current user
    try {
        $matches = Get-CimInstance Win32_Process -Filter "Name LIKE 'python%'" -ErrorAction SilentlyContinue |
            Where-Object { $_.CommandLine -and $_.CommandLine -like '*jarvis_os_bridge.py*' }
        foreach ($m in $matches) {
            Stop-Process -Id $m.ProcessId -Force -ErrorAction SilentlyContinue
        }
        if ($matches) { Start-Sleep -Milliseconds 300 }
    } catch {}
}

function Get-PrimaryLanIp {
    try {
        $udp = New-Object System.Net.Sockets.UdpClient
        $udp.Connect('8.8.8.8', 80)
        $ip = $udp.Client.LocalEndPoint.Address.IPAddressToString
        $udp.Close()
        if ($ip -and $ip -notlike '127.*' -and $ip -notlike '169.254.*') {
            return $ip
        }
    } catch {}
    return $null
}

Write-Host ""
Write-Host "============================================================" -ForegroundColor Cyan
Write-Host "  JARVIS PC AUTOMATION BRIDGE — ONE-COMMAND SETUP (v4.2)" -ForegroundColor Cyan
Write-Host "============================================================" -ForegroundColor Cyan

New-Item -ItemType Directory -Path $InstallDir -Force | Out-Null

# STEP 1: Python 3.12 Verification / Auto-Install
Write-Step "1/5" "Checking exact Python runtime (3.10 - 3.12)..."
$VenvPython = Join-Path $VenvDir 'Scripts\\python.exe'
$VenvPythonw = Join-Path $VenvDir 'Scripts\\pythonw.exe'
$BasePython = Find-CompatiblePython
if (-not $BasePython) {
    $BasePython = Install-ExactPython312
}
$pyVersionStr = (& $BasePython --version 2>&1) -join ' '
Write-Ok "Using $pyVersionStr ($BasePython)"

# STEP 2: Isolated Virtual Environment + Automation Packages
Write-Step "2/5" "Preparing isolated virtual environment & PC automation packages..."
if (-not (Test-RealCompatiblePython $VenvPython)) {
    if (Test-Path -LiteralPath $VenvDir) {
        Remove-Item -LiteralPath $VenvDir -Recurse -Force -ErrorAction SilentlyContinue
    }
    & $BasePython -m venv $VenvDir
    if (-not (Test-Path -LiteralPath $VenvPython)) {
        throw "Failed to create virtual environment at $VenvDir."
    }
}
Write-Ok "Virtual environment ready at $VenvDir"

Write-Host "  Installing all PC automation packages (pyautogui, mss, pillow, pycaw, psutil, brightness)..." -ForegroundColor DarkGray
& $VenvPython -m pip install --upgrade pip --disable-pip-version-check --quiet 2>$null | Out-Null
& $VenvPython -m pip install --upgrade --disable-pip-version-check --quiet @RequiredPackages
if ($LASTEXITCODE -ne 0) {
    Write-Warn "Batch install had a warning; installing packages individually for resilience..."
    foreach ($pkg in $RequiredPackages) {
        & $VenvPython -m pip install --upgrade --disable-pip-version-check --quiet $pkg
        if ($LASTEXITCODE -ne 0) {
            Write-Warn "Optional package '$pkg' could not be installed (core Windows fallback will still work)."
        }
    }
}
Write-Ok "PC automation libraries installed."

# STEP 3: Write jarvis_os_bridge.py + persistent config.json + helper scripts
Write-Step "3/5" "Installing JARVIS OS Bridge v4.2 & persistent configuration..."
if (-not [string]::IsNullOrWhiteSpace($EmbeddedBridgeBase64)) {
    $scriptBytes = [System.Convert]::FromBase64String($EmbeddedBridgeBase64)
    [System.IO.File]::WriteAllBytes($BridgeScriptPath, $scriptBytes)
    Write-Ok "Extracted embedded jarvis_os_bridge.py (v4.2)."
} else {
    $bridgeDownloadUrl = ($SourceBaseUrl.TrimEnd('/')) + '/jarvis_os_bridge.py'
    Write-Host "  Downloading jarvis_os_bridge.py from $bridgeDownloadUrl..." -ForegroundColor DarkGray
    $downloadedScript = Invoke-RestMethod -Uri $bridgeDownloadUrl -UseBasicParsing
    if ([string]::IsNullOrWhiteSpace($downloadedScript) -or ($downloadedScript -notmatch 'BRIDGE_VERSION')) {
        throw "Downloaded bridge script from $bridgeDownloadUrl appears invalid. Please try downloading the standalone .ps1 installer from JARVIS Settings."
    }
    Write-Utf8NoBom $BridgeScriptPath $downloadedScript
    Write-Ok "Downloaded latest jarvis_os_bridge.py."
}

# Preserve existing token across updates unless -ResetToken is explicitly passed
$ExistingToken = ''
if ((Test-Path -LiteralPath $ConfigPath) -and (-not $ResetToken)) {
    try {
        $prevCfg = Get-Content -LiteralPath $ConfigPath -Raw | ConvertFrom-Json
        if ($prevCfg -and $prevCfg.token) {
            $ExistingToken = [string]$prevCfg.token
        }
    } catch {}
}

$UseUniversalLan = -not $LocalOnly.IsPresent
$BindHost = if ($UseUniversalLan) { '0.0.0.0' } else { '127.0.0.1' }
$FinalToken = ''
if ($UseUniversalLan) {
    $FinalToken = if ([string]::IsNullOrWhiteSpace($ExistingToken)) { New-RandomBridgeToken 24 } else { $ExistingToken }
}

$ConfigObj = [ordered]@{
    host             = $BindHost
    port             = $Port
    token            = $FinalToken
    universalLanMode = $UseUniversalLan
    bridgeVersion    = '4.2'
    installedAt      = (Get-Date).ToString('o')
}
Write-Utf8NoBom $ConfigPath ($ConfigObj | ConvertTo-Json -Depth 4)
Write-Ok "Saved config.json ($(if ($UseUniversalLan) { 'Universal PC + Android Wi-Fi Mode' } else { 'Localhost Only Mode' }))."

# Silent VBS launcher (zero visible black terminal window)
$PythonRunner = if (Test-Path -LiteralPath $VenvPythonw) { $VenvPythonw } else { $VenvPython }
$vbsContent = @"
Set WshShell = CreateObject("WScript.Shell")
WshShell.CurrentDirectory = "$InstallDir"
WshShell.Run """$PythonRunner"" ""$BridgeScriptPath""", 0, False
"@
Write-Utf8NoBom $VbsLauncherPath $vbsContent

# Helper batch & uninstall scripts
$startBat = "@echo off\`r\`nwscript.exe \`"$VbsLauncherPath\`"\`r\`necho JARVIS PC Bridge started silently in the background.\`r\`n"
Write-Utf8NoBom (Join-Path $InstallDir 'Start-JarvisBridge.bat') $startBat

$stopBat = @"
@echo off
powershell -NoProfile -ExecutionPolicy Bypass -Command "if (Test-Path '$PidPath') { \`$p = Get-Content '$PidPath' -Raw; Stop-Process -Id ([int]\`$p.Trim()) -Force -ErrorAction SilentlyContinue }; Get-CimInstance Win32_Process -Filter \`"Name LIKE 'python%'\`" | Where-Object { \`$_.CommandLine -like '*jarvis_os_bridge.py*' } | ForEach-Object { Stop-Process -Id \`$_.ProcessId -Force -ErrorAction SilentlyContinue }"
echo JARVIS PC Bridge stopped.
"@
Write-Utf8NoBom (Join-Path $InstallDir 'Stop-JarvisBridge.bat') $stopBat

$showInfoBat = @"
@echo off
powershell -NoProfile -ExecutionPolicy Bypass -Command "\`$c = Get-Content '$ConfigPath' -Raw | ConvertFrom-Json; \`$hdr = @{}; if (\`$c.token) { \`$hdr['X-Bridge-Token'] = \`$c.token }; \`$h = Invoke-RestMethod -Uri ('http://127.0.0.1:' + \`$c.port + '/health') -Headers \`$hdr -ErrorAction SilentlyContinue; \`$addr = if (\`$h -and \`$h.universalUrl) { \`$h.universalUrl } else { 'http://127.0.0.1:' + \`$c.port }; Write-Host ''; Write-Host 'JARVIS PC Bridge Info' -ForegroundColor Cyan; Write-Host ('  Address : ' + \`$addr) -ForegroundColor Green; if (\`$c.token) { Write-Host ('  Token   : ' + \`$c.token) -ForegroundColor Yellow }; Write-Host ''; Pause"
"@
Write-Utf8NoBom (Join-Path $InstallDir 'Show-JarvisAddress.bat') $showInfoBat

$uninstallPs1 = @"
Write-Host 'Stopping JARVIS PC Bridge...' -ForegroundColor Yellow
if (Test-Path '$PidPath') {
    try { Stop-Process -Id ([int](Get-Content '$PidPath' -Raw).Trim()) -Force -ErrorAction SilentlyContinue } catch {}
}
Get-CimInstance Win32_Process -Filter "Name LIKE 'python%'" -ErrorAction SilentlyContinue |
    Where-Object { \`$_.CommandLine -like '*jarvis_os_bridge.py*' } |
    ForEach-Object { Stop-Process -Id \`$_.ProcessId -Force -ErrorAction SilentlyContinue }
Remove-ItemProperty -Path 'HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Run' -Name 'JarvisPCBridge' -ErrorAction SilentlyContinue
try { Remove-NetFirewallRule -DisplayName 'JARVIS PC Bridge (TCP $Port)' -ErrorAction SilentlyContinue } catch {}
Write-Host 'Removed startup entry. Deleting $InstallDir...' -ForegroundColor Yellow
Start-Sleep -Milliseconds 400
Remove-Item -LiteralPath '$InstallDir' -Recurse -Force -ErrorAction SilentlyContinue
Write-Host 'JARVIS PC Bridge uninstalled cleanly.' -ForegroundColor Green
"@
Write-Utf8NoBom (Join-Path $InstallDir 'Uninstall-JarvisBridge.ps1') $uninstallPs1

# STEP 4: Silent Windows Login Auto-Start + Private Network Firewall Check
Write-Step "4/5" "Configuring silent Windows login auto-start..."
if (-not $NoAutoStart.IsPresent) {
    $runKeyPath = 'HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Run'
    $startupCmd = "wscript.exe \`"$VbsLauncherPath\`""
    Set-ItemProperty -Path $runKeyPath -Name 'JarvisPCBridge' -Value $startupCmd
    Write-Ok "Silent Windows login auto-start registered (HKCU Run -> pythonw.exe)."
} else {
    Write-Warn "Skipped Windows login auto-start (-NoAutoStart)."
}

$FirewallConfigured = $false
if ($UseUniversalLan) {
    $isAdmin = ([Security.Principal.WindowsPrincipal] [Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
    $ruleName = "JARVIS PC Bridge (TCP $Port)"
    $existingRule = Get-NetFirewallRule -DisplayName $ruleName -ErrorAction SilentlyContinue
    if ($existingRule) {
        $FirewallConfigured = $true
        Write-Ok "Windows Firewall Private-network rule already active for TCP $Port."
    } elseif ($isAdmin) {
        try {
            New-NetFirewallRule -DisplayName $ruleName -Direction Inbound -Protocol TCP -LocalPort $Port -Profile Private -Action Allow -ErrorAction Stop | Out-Null
            $FirewallConfigured = $true
            Write-Ok "Added Windows Firewall rule for Private Wi-Fi (TCP $Port)."
        } catch {
            Write-Warn "Could not add Firewall rule automatically. Allow Python when Windows Firewall prompts."
        }
    } else {
        Write-Warn "Non-admin shell: if Windows Firewall pops up, allow 'Private networks' so your Android APK on Wi-Fi can connect."
    }
}

# STEP 5: Restart Bridge Silently & Verify Live /health
Write-Step "5/5" "Starting JARVIS PC Bridge silently & verifying connection..."
Stop-ExistingBridge
Start-Process -FilePath 'wscript.exe' -ArgumentList "\`"$VbsLauncherPath\`"" -WorkingDirectory $InstallDir

$healthResp = $null
$healthHeaders = @{}
if (-not [string]::IsNullOrWhiteSpace($FinalToken)) {
    $healthHeaders['X-Bridge-Token'] = $FinalToken
}

for ($attempt = 1; $attempt -le 24; $attempt++) {
    Start-Sleep -Milliseconds 500
    try {
        $healthResp = Invoke-RestMethod -Uri "http://127.0.0.1:\${Port}/health" -Headers $healthHeaders -TimeoutSec 2 -UseBasicParsing
        if ($healthResp -and $healthResp.status -eq 'ok') {
            break
        }
    } catch {}
}

if (-not $healthResp -or $healthResp.status -ne 'ok') {
    $logFile = Join-Path $InstallDir 'bridge.log'
    Write-Host ""
    Write-Host "  [ERROR] Bridge did not respond on http://127.0.0.1:\${Port}/health within 12 seconds." -ForegroundColor Red
    if (Test-Path -LiteralPath $logFile) {
        Write-Host "  Recent log output ($logFile):" -ForegroundColor Yellow
        Get-Content -LiteralPath $logFile -Tail 20 | ForEach-Object { Write-Host "    $_" -ForegroundColor DarkGray }
    }
    throw "Bridge failed to start. Check $logFile."
}

$PrimaryLanIp = if ($healthResp.localIps -and $healthResp.localIps.Count -gt 0) {
    $healthResp.localIps[0]
} else {
    Get-PrimaryLanIp
}

$UniversalAddress = if ($UseUniversalLan -and $PrimaryLanIp) {
    "http://\${PrimaryLanIp}:\${Port}"
} else {
    "http://127.0.0.1:\${Port}"
}

$capNames = @()
if ($healthResp.capabilities) {
    if ($healthResp.capabilities.screenVision) { $capNames += 'Screen Vision' }
    if ($healthResp.capabilities.windowControl) { $capNames += 'Windows' }
    if ($healthResp.capabilities.mouseKeyboard) { $capNames += 'Mouse & Keyboard' }
    if ($healthResp.capabilities.audioControl) { $capNames += 'Audio' }
    if ($healthResp.capabilities.brightnessControl) { $capNames += 'Brightness' }
    if ($healthResp.capabilities.systemStats) { $capNames += 'System Stats' }
    if ($healthResp.capabilities.mcp) { $capNames += 'MCP' }
}

Write-Host ""
Write-Host "============================================================" -ForegroundColor Green
Write-Host "  JARVIS PC AUTOMATION BRIDGE IS READY (v$($healthResp.version))" -ForegroundColor Green
Write-Host "============================================================" -ForegroundColor Green
Write-Host ""
if ($UseUniversalLan) {
    Write-Host "  ONE ADDRESS (Paste in BOTH PC Website & Android APK):" -ForegroundColor White
    Write-Host "    $UniversalAddress" -ForegroundColor Cyan
    Write-Host ""
    Write-Host "  BRIDGE TOKEN (Paste in BOTH PC Website & Android APK):" -ForegroundColor White
    Write-Host "    $FinalToken" -ForegroundColor Yellow
} else {
    Write-Host "  PC LOCALHOST ADDRESS:" -ForegroundColor White
    Write-Host "    http://127.0.0.1:\${Port}" -ForegroundColor Cyan
}
Write-Host ""
Write-Host "  Auto-Start on Windows Login : $(if (-not $NoAutoStart.IsPresent) { 'ENABLED (Silent Background)' } else { 'Manual' })" -ForegroundColor Gray
Write-Host "  Active Capabilities         : $($capNames -join ', ')" -ForegroundColor Gray
Write-Host "  Install Folder              : $InstallDir" -ForegroundColor DarkGray
Write-Host "============================================================" -ForegroundColor Green
Write-Host ""
Write-Host "Next step: Paste the Address$(if ($UseUniversalLan) { ' and Bridge Token' } else { '' }) into JARVIS Settings -> Desktop PC Automation and tap 'Test Bridge'." -ForegroundColor White
Write-Host ""
`;
}
const LocalBridgeCard = () => {
  var _a, _b, _c, _d, _e;
  const isAndroid = isAndroidDevice();
  const [urlInput, setUrlInput] = reactExports.useState(() => getBridgeUrl());
  const [tokenInput, setTokenInput] = reactExports.useState(() => getBridgeToken());
  const [showToken, setShowToken] = reactExports.useState(false);
  const [localOnlySetup, setLocalOnlySetup] = reactExports.useState(false);
  const [showSetupBox, setShowSetupBox] = reactExports.useState(() => !isAndroid);
  const [showAdvanced, setShowAdvanced] = reactExports.useState(false);
  const [saveMessage, setSaveMessage] = reactExports.useState(null);
  const [saveError, setSaveError] = reactExports.useState(null);
  const [testing, setTesting] = reactExports.useState(false);
  const [copiedCmd, setCopiedCmd] = reactExports.useState(false);
  const [copiedUniversalUrl, setCopiedUniversalUrl] = reactExports.useState(false);
  const [downloadingPs1, setDownloadingPs1] = reactExports.useState(false);
  const [health, setHealth] = reactExports.useState(null);
  const oneLineCommand = reactExports.useMemo(
    () => buildOneLinePowerShellCommand({ localOnly: localOnlySetup }),
    [localOnlySetup]
  );
  reactExports.useEffect(() => {
    if (isAndroid) return;
    let active = true;
    void testLocalBridgeHealth(getBridgeUrl(), getBridgeToken()).then((res) => {
      if (active && res.online) {
        setHealth(res);
      }
    });
    return () => {
      active = false;
    };
  }, [isAndroid]);
  const handleSave = () => {
    const res = setBridgeUrl(urlInput);
    if (!res.ok) {
      haptics.error();
      setSaveError(res.error || "Enter a valid PC Bridge address.");
      setSaveMessage(null);
      return;
    }
    setBridgeToken(tokenInput);
    setUrlInput(res.value);
    setSaveError(null);
    setSaveMessage("PC Bridge settings saved.");
    haptics.success();
    window.setTimeout(() => setSaveMessage(null), 2200);
  };
  const handleTest = async () => {
    haptics.light();
    setTesting(true);
    setSaveError(null);
    setSaveMessage(null);
    const normalized = normalizeBridgeUrl(urlInput);
    if (!normalized.ok) {
      setTesting(false);
      haptics.error();
      setSaveError(normalized.error || "Enter a valid PC Bridge address.");
      return;
    }
    setUrlInput(normalized.value);
    const result = await testLocalBridgeHealth(normalized.value, tokenInput, { forceFresh: true });
    setHealth(result);
    setTesting(false);
    if (result.online) {
      setBridgeUrl(result.normalizedUrl || normalized.value);
      setBridgeToken(tokenInput);
      setSaveMessage("Connected & saved.");
      haptics.success();
      window.setTimeout(() => setSaveMessage(null), 2400);
    } else {
      haptics.error();
    }
  };
  const copyText = (text, onDone) => {
    var _a2;
    if ((_a2 = navigator.clipboard) == null ? void 0 : _a2.writeText) {
      void navigator.clipboard.writeText(text).then(() => {
        haptics.light();
        onDone();
      });
      return;
    }
    try {
      const ta = document.createElement("textarea");
      ta.value = text;
      ta.style.position = "fixed";
      ta.style.opacity = "0";
      document.body.appendChild(ta);
      ta.select();
      document.execCommand("copy");
      document.body.removeChild(ta);
      haptics.light();
      onDone();
    } catch {
    }
  };
  const handleCopyOneLineCommand = () => {
    copyText(oneLineCommand, () => {
      setCopiedCmd(true);
      window.setTimeout(() => setCopiedCmd(false), 2e3);
    });
  };
  const handleDownloadStandaloneInstaller = async () => {
    if (downloadingPs1) return;
    setDownloadingPs1(true);
    haptics.medium();
    try {
      const { JARVIS_OS_BRIDGE_PYTHON_SCRIPT } = await __vitePreload(async () => {
        const { JARVIS_OS_BRIDGE_PYTHON_SCRIPT: JARVIS_OS_BRIDGE_PYTHON_SCRIPT2 } = await import("./pcBridgeScript-DUUTQbbw.js");
        return { JARVIS_OS_BRIDGE_PYTHON_SCRIPT: JARVIS_OS_BRIDGE_PYTHON_SCRIPT2 };
      }, true ? [] : void 0);
      const ps1Content = buildPowerShellInstallerContent({
        sourceBaseUrl: resolveInstallerOrigin(),
        localOnlyDefault: localOnlySetup,
        embeddedBridgePython: JARVIS_OS_BRIDGE_PYTHON_SCRIPT
      });
      const blob = new Blob([ps1Content], { type: "text/plain;charset=utf-8" });
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = "setup-jarvis-pc.ps1";
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      URL.revokeObjectURL(url);
    } finally {
      setDownloadingPs1(false);
    }
  };
  const handleDownloadRawPythonScript = async () => {
    haptics.light();
    const { JARVIS_OS_BRIDGE_PYTHON_SCRIPT } = await __vitePreload(async () => {
      const { JARVIS_OS_BRIDGE_PYTHON_SCRIPT: JARVIS_OS_BRIDGE_PYTHON_SCRIPT2 } = await import("./pcBridgeScript-DUUTQbbw.js");
      return { JARVIS_OS_BRIDGE_PYTHON_SCRIPT: JARVIS_OS_BRIDGE_PYTHON_SCRIPT2 };
    }, true ? [] : void 0);
    const blob = new Blob([JARVIS_OS_BRIDGE_PYTHON_SCRIPT], { type: "text/x-python;charset=utf-8" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = "jarvis_os_bridge.py";
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    URL.revokeObjectURL(url);
  };
  const capabilityTags = (health == null ? void 0 : health.online) ? [
    ((_a = health.capabilities) == null ? void 0 : _a.screenVision) !== false ? "Screen Vision" : null,
    ((_b = health.capabilities) == null ? void 0 : _b.windowControl) !== false ? "Windows" : null,
    ((_c = health.capabilities) == null ? void 0 : _c.mouseKeyboard) !== false ? "Input" : null,
    ((_d = health.capabilities) == null ? void 0 : _d.audioControl) !== false ? "Audio" : null,
    ((_e = health.capabilities) == null ? void 0 : _e.brightnessControl) ? "Brightness" : null,
    health.mcpEnabled ? "MCP" : null
  ].filter((v) => Boolean(v)) : [];
  const routeBadgeLabel = (health == null ? void 0 : health.routeMode) === "same_pc_loopback" ? "Same-PC Direct" : (health == null ? void 0 : health.routeMode) === "native_android_lan" ? "Wi-Fi Native" : "Direct";
  return /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card p-4 space-y-3.5", children: [
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-3", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5 min-w-0", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0", children: /* @__PURE__ */ jsxRuntimeExports.jsx(Terminal, { size: 16 }) }),
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "Desktop PC Automation" }),
          /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] truncate", children: (health == null ? void 0 : health.online) ? `Connected · v${health.version || "4.2"}${health.hostname ? ` (${health.hostname})` : ""}` : "One address works on both PC Website & Android APK" })
        ] })
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsxs(
        "button",
        {
          type: "button",
          onClick: () => {
            haptics.light();
            setShowSetupBox((v) => !v);
          },
          className: "min-h-[36px] px-3 rounded-xl clay-btn-soft text-xs font-semibold text-[#2C6769] dark:text-[#63BEB9] flex items-center gap-1.5 shrink-0",
          children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: showSetupBox ? "Hide Setup" : "1-Click Setup" }),
            showSetupBox ? /* @__PURE__ */ jsxRuntimeExports.jsx(ChevronUp, { size: 13 }) : /* @__PURE__ */ jsxRuntimeExports.jsx(ChevronDown, { size: 13 })
          ]
        }
      )
    ] }),
    showSetupBox && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl clay-inset p-3 space-y-2.5", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2 flex-wrap", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Windows PowerShell 1-Command Setup" }),
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-1 p-0.5 rounded-xl bg-[#E8E0D4]/80 dark:bg-[#231D19]", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsxs(
            "button",
            {
              type: "button",
              onClick: () => {
                haptics.light();
                setLocalOnlySetup(false);
              },
              className: `min-h-[26px] px-2 rounded-lg text-[10px] font-semibold flex items-center gap-1 transition-colors ${!localOnlySetup ? "bg-[#FCFBF8] dark:bg-[#322A24] text-[#2C6769] dark:text-[#63BEB9] shadow-xs" : "text-[#6B6259] dark:text-[#A89C8E]"}`,
              children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx(Wifi, { size: 10 }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "PC + Android" })
              ]
            }
          ),
          /* @__PURE__ */ jsxRuntimeExports.jsxs(
            "button",
            {
              type: "button",
              onClick: () => {
                haptics.light();
                setLocalOnlySetup(true);
              },
              className: `min-h-[26px] px-2 rounded-lg text-[10px] font-semibold flex items-center gap-1 transition-colors ${localOnlySetup ? "bg-[#FCFBF8] dark:bg-[#322A24] text-[#2C6769] dark:text-[#63BEB9] shadow-xs" : "text-[#6B6259] dark:text-[#A89C8E]"}`,
              children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx(Laptop, { size: 10 }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Localhost Only" })
              ]
            }
          )
        ] })
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-[11px] text-[#5E544B] dark:text-[#C4B8AA] leading-relaxed", children: [
        "Paste once in Windows PowerShell — auto-installs ",
        /* @__PURE__ */ jsxRuntimeExports.jsx("strong", { children: "Python 3.12" }),
        ", all PC automation libraries, and silent Windows login auto-start."
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "rounded-xl bg-[#FCFBF8] dark:bg-[#191512] border border-[#1F1B18]/10 dark:border-[#F4EEE6]/12 px-3 py-2 font-mono text-[10.5px] leading-relaxed text-[#2C2520] dark:text-[#EAE2D7] break-all select-all", children: oneLineCommand }),
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "grid grid-cols-2 gap-2", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsxs(
          "button",
          {
            type: "button",
            onClick: handleCopyOneLineCommand,
            className: "min-h-[38px] px-3 rounded-xl clay-btn-teal text-xs font-semibold flex items-center justify-center gap-1.5",
            children: [
              copiedCmd ? /* @__PURE__ */ jsxRuntimeExports.jsx(Check, { size: 13 }) : /* @__PURE__ */ jsxRuntimeExports.jsx(Copy, { size: 13 }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: copiedCmd ? "Copied!" : "Copy Command" })
            ]
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsxs(
          "button",
          {
            type: "button",
            onClick: () => void handleDownloadStandaloneInstaller(),
            disabled: downloadingPs1,
            className: "min-h-[38px] px-3 rounded-xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-center gap-1.5 disabled:opacity-55",
            children: [
              downloadingPs1 ? /* @__PURE__ */ jsxRuntimeExports.jsx(LoaderCircle, { size: 13, className: "animate-spin" }) : /* @__PURE__ */ jsxRuntimeExports.jsx(Download, { size: 13 }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Download .ps1" })
            ]
          }
        )
      ] })
    ] }),
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-2", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(
        "input",
        {
          type: "text",
          inputMode: "url",
          value: urlInput,
          onChange: (e) => {
            setUrlInput(e.target.value);
            setSaveError(null);
          },
          placeholder: isAndroid ? "http://192.168.1.x:8765 (Universal PC Address)" : `${DEFAULT_LOCAL_BRIDGE_URL} or http://192.168.1.x:8765`,
          "aria-label": "PC Bridge Universal Address",
          className: "w-full min-h-[44px] rounded-2xl clay-inset px-3.5 text-xs font-mono text-[#1F1B18] dark:text-[#F4EEE6] placeholder-[#8A8075] dark:placeholder-[#8E8275] outline-none"
        }
      ),
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "relative flex items-center", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "input",
          {
            type: showToken ? "text" : "password",
            value: tokenInput,
            onChange: (e) => setTokenInput(e.target.value),
            placeholder: "Bridge Token (from PowerShell output, blank if Localhost Only)",
            "aria-label": "Desktop Bridge token",
            className: "w-full min-h-[44px] rounded-2xl clay-inset pl-3.5 pr-11 text-xs font-mono text-[#1F1B18] dark:text-[#F4EEE6] placeholder-[#8A8075] dark:placeholder-[#8E8275] outline-none"
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "button",
          {
            type: "button",
            onClick: () => setShowToken((v) => !v),
            "aria-label": showToken ? "Hide bridge token" : "Show bridge token",
            className: "absolute right-1.5 min-h-[36px] min-w-[36px] rounded-xl flex items-center justify-center text-[#6B6259] hover:text-[#1F1B18] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6]",
            children: showToken ? /* @__PURE__ */ jsxRuntimeExports.jsx(EyeOff, { size: 15 }) : /* @__PURE__ */ jsxRuntimeExports.jsx(Eye, { size: 15 })
          }
        )
      ] })
    ] }),
    saveError && /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] font-medium text-[#B93232] dark:text-[#F27D76] px-0.5", children: saveError }),
    saveMessage && /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-[11px] font-medium text-[#2C6E63] dark:text-[#63BEB9] flex items-center gap-1 px-0.5", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(Check, { size: 12 }),
      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: saveMessage })
    ] }),
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "grid grid-cols-2 gap-2.5", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(
        "button",
        {
          type: "button",
          onClick: handleSave,
          className: "min-h-[42px] rounded-2xl clay-btn-soft text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]",
          children: "Save"
        }
      ),
      /* @__PURE__ */ jsxRuntimeExports.jsxs(
        "button",
        {
          type: "button",
          onClick: () => void handleTest(),
          disabled: testing,
          className: "min-h-[42px] rounded-2xl clay-btn-teal text-xs font-semibold flex items-center justify-center gap-1.5 disabled:opacity-60",
          children: [
            testing ? /* @__PURE__ */ jsxRuntimeExports.jsx(LoaderCircle, { size: 14, className: "animate-spin" }) : null,
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: testing ? "Checking..." : "Test Bridge" })
          ]
        }
      )
    ] }),
    health && /* @__PURE__ */ jsxRuntimeExports.jsxs(
      "div",
      {
        className: `rounded-2xl px-3.5 py-2.5 text-xs space-y-2 ${health.online ? "bg-[#EAF5F2] dark:bg-[#192F2B] border border-[#A6D3C9] dark:border-[#2F5E56] text-[#1E5950] dark:text-[#84D8CE]" : "bg-[#FDF1EE] dark:bg-[#2F1B18] border border-[#E5B0A4] dark:border-[#6B332C] text-[#8E2A1C] dark:text-[#F5B4A8]"}`,
        children: [
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-start gap-2", children: [
            health.online ? /* @__PURE__ */ jsxRuntimeExports.jsx(CircleCheck, { size: 15, className: "shrink-0 mt-0.5 text-[#2C6E63] dark:text-[#63BEB9]" }) : /* @__PURE__ */ jsxRuntimeExports.jsx(CircleAlert, { size: 15, className: "shrink-0 mt-0.5 text-[#C94B30] dark:text-[#F07A5B]" }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0 flex-1", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-1.5 flex-wrap", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "font-semibold tabular-nums", children: health.online ? `Connected · ${health.platform || "Desktop OS"} (${health.latencyMs}ms)` : "Bridge offline" }),
                health.online && /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "px-1.5 py-0.5 rounded-md text-[10px] font-semibold bg-white/75 dark:bg-[#12221F] text-[#1E5950] dark:text-[#84D8CE]", children: routeBadgeLabel })
              ] }),
              !health.online && health.error && /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] mt-0.5 leading-relaxed opacity-90", children: health.error })
            ] })
          ] }),
          capabilityTags.length > 0 && /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "flex flex-wrap gap-1.5 pl-5", children: capabilityTags.map((tag) => /* @__PURE__ */ jsxRuntimeExports.jsx(
            "span",
            {
              className: "px-2 py-0.5 rounded-lg text-[10px] font-semibold bg-white/70 dark:bg-[#12221F] text-[#1E5950] dark:text-[#84D8CE]",
              children: tag
            },
            tag
          )) }),
          health.online && health.lanMode && health.universalUrl && !isAndroid && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "pl-5 pt-1 border-t border-[#2C6E63]/15 dark:border-[#84D8CE]/15 flex items-center justify-between gap-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[10px] font-semibold uppercase tracking-wide opacity-80", children: "Same Address for PC & Android APK" }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "font-mono text-[11px] truncate", children: health.universalUrl })
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs(
              "button",
              {
                type: "button",
                onClick: () => copyText(health.universalUrl || "", () => {
                  setCopiedUniversalUrl(true);
                  window.setTimeout(() => setCopiedUniversalUrl(false), 1800);
                }),
                className: "min-h-[30px] px-2.5 rounded-lg bg-white/80 dark:bg-[#12221F] text-[10px] font-semibold flex items-center gap-1 shrink-0",
                children: [
                  copiedUniversalUrl ? /* @__PURE__ */ jsxRuntimeExports.jsx(Check, { size: 11 }) : /* @__PURE__ */ jsxRuntimeExports.jsx(Copy, { size: 11 }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: copiedUniversalUrl ? "Copied" : "Copy" })
                ]
              }
            )
          ] })
        ]
      }
    ),
    /* @__PURE__ */ jsxRuntimeExports.jsxs(
      "button",
      {
        type: "button",
        onClick: () => {
          haptics.light();
          setShowAdvanced((v) => !v);
        },
        className: "w-full min-h-[40px] px-3.5 rounded-2xl bg-[#EDE7DC]/55 dark:bg-[#2A231E]/90 text-xs font-medium text-[#5E544B] hover:text-[#1F1B18] dark:text-[#C9BEB0] dark:hover:text-[#F4EEE6] flex items-center justify-between transition-colors",
        children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Manual Python Script & Manage PC Bridge" }),
          showAdvanced ? /* @__PURE__ */ jsxRuntimeExports.jsx(ChevronUp, { size: 14 }) : /* @__PURE__ */ jsxRuntimeExports.jsx(ChevronDown, { size: 14 })
        ]
      }
    ),
    showAdvanced && /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl clay-inset px-3.5 py-3 text-[11px] text-[#4E453D] dark:text-[#D4C9BC] space-y-2.5 leading-relaxed", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsxs("ul", { className: "space-y-1 list-disc list-inside", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsxs("li", { children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx("strong", { children: "Same Address Everywhere:" }),
          " Paste the single",
          " ",
          /* @__PURE__ */ jsxRuntimeExports.jsx("code", { className: "font-mono", children: "http://192.168.x.x:8765" }),
          " address and Bridge Token in both PC Website and Android APK."
        ] }),
        /* @__PURE__ */ jsxRuntimeExports.jsxs("li", { children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx("strong", { children: "Shorthand Supported:" }),
          " Typing ",
          /* @__PURE__ */ jsxRuntimeExports.jsx("code", { className: "font-mono", children: "localhost" }),
          " or a bare LAN IP automatically adds ",
          /* @__PURE__ */ jsxRuntimeExports.jsx("code", { className: "font-mono", children: ":8765" }),
          "."
        ] }),
        /* @__PURE__ */ jsxRuntimeExports.jsxs("li", { children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx("strong", { children: "Manage or Uninstall:" }),
          " Open ",
          /* @__PURE__ */ jsxRuntimeExports.jsx("code", { className: "font-mono", children: "%LOCALAPPDATA%\\JarvisPCBridge" }),
          " for ",
          /* @__PURE__ */ jsxRuntimeExports.jsx("code", { className: "font-mono", children: "Show-JarvisAddress.bat" }),
          ", ",
          /* @__PURE__ */ jsxRuntimeExports.jsx("code", { className: "font-mono", children: "Stop-JarvisBridge.bat" }),
          ", or ",
          /* @__PURE__ */ jsxRuntimeExports.jsx("code", { className: "font-mono", children: "Uninstall-JarvisBridge.ps1" }),
          "."
        ] })
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "pt-1 border-t border-[#1F1B18]/[0.07] dark:border-[#F4EEE6]/[0.08] flex items-center justify-between gap-2", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[10px] font-semibold uppercase tracking-wider text-[#6B6259] dark:text-[#A89C8E]", children: "macOS / Linux / Manual" }),
        /* @__PURE__ */ jsxRuntimeExports.jsxs(
          "button",
          {
            type: "button",
            onClick: () => void handleDownloadRawPythonScript(),
            className: "min-h-[30px] px-2.5 rounded-lg clay-btn-soft text-[10.5px] font-semibold flex items-center gap-1.5 text-[#2C6769] dark:text-[#63BEB9]",
            children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx(FileCode2, { size: 12 }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Download jarvis_os_bridge.py" })
            ]
          }
        )
      ] })
    ] })
  ] });
};
const SectionLabel = ({ children }) => /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "px-1.5 text-[11px] font-semibold uppercase tracking-wider text-[#7A7066] dark:text-[#9A8E80]", children });
const SettingToggleRow = React.memo(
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
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: title }),
          /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5", children: description })
        ] }),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "span",
          {
            className: `w-12 h-7 rounded-full p-1 transition-colors duration-150 shrink-0 flex items-center justify-start ${checked ? "clay-btn-teal" : "clay-inset"}`,
            children: /* @__PURE__ */ jsxRuntimeExports.jsx(
              motion.span,
              {
                initial: false,
                animate: { x: checked ? 20 : 0 },
                transition: SPRING_SNAPPY,
                className: "w-5 h-5 rounded-full bg-[#FFFDF9] dark:bg-[#F4EEE6] shadow-sm transform-gpu"
              }
            )
          }
        )
      ]
    }
  )
);
SettingToggleRow.displayName = "SettingToggleRow";
const SettingsSheetContent = ({
  settings,
  wakeWordSupported,
  wakeWordPermissionDenied,
  wakeLockActive,
  memories,
  navigationGuides,
  onUpdateSetting,
  onPreviewVoice,
  onAddMemory,
  onUpdateMemory,
  onDeleteMemory,
  onClearMemories,
  onAddNavigationGuide,
  onUpdateNavigationGuide,
  onDeleteNavigationGuide,
  onClearNavigationGuides,
  onOpenContacts
}) => {
  const isDesktopPc = !isAndroidDevice();
  const [showHapticsSlider, setShowHapticsSlider] = reactExports.useState(false);
  const [hapticsIntensity, setHapticsIntensityState] = reactExports.useState(() => getHapticsIntensity());
  const latestHapticsIntensityRef = reactExports.useRef(hapticsIntensity);
  const lastPreviewedIntensityRef = reactExports.useRef(null);
  const lastHapticPreviewRef = reactExports.useRef(0);
  const trailingHapticTimerRef = reactExports.useRef(null);
  const [showRemoteBridge, setShowRemoteBridge] = reactExports.useState(() => {
    const customBridge = getBridgeUrl().trim();
    return Boolean(customBridge) && customBridge !== DEFAULT_LOCAL_BRIDGE_URL;
  });
  reactExports.useEffect(() => {
    return () => {
      if (trailingHapticTimerRef.current !== null) {
        window.clearTimeout(trailingHapticTimerRef.current);
        trailingHapticTimerRef.current = null;
      }
    };
  }, []);
  const fireHapticPreview = (value) => {
    lastHapticPreviewRef.current = Date.now();
    lastPreviewedIntensityRef.current = value;
    haptics.preview(value);
  };
  const handleHapticsIntensityChange = (nextVal, forcePreview = false) => {
    const saved = setHapticsIntensity(nextVal);
    latestHapticsIntensityRef.current = saved;
    setHapticsIntensityState(saved);
    if (!settings.haptics) {
      onUpdateSetting("haptics", true);
    }
    if (trailingHapticTimerRef.current !== null) {
      window.clearTimeout(trailingHapticTimerRef.current);
      trailingHapticTimerRef.current = null;
    }
    const now = Date.now();
    if (forcePreview || now - lastHapticPreviewRef.current >= 95) {
      fireHapticPreview(saved);
    } else {
      trailingHapticTimerRef.current = window.setTimeout(() => {
        trailingHapticTimerRef.current = null;
        fireHapticPreview(latestHapticsIntensityRef.current);
      }, 95);
    }
  };
  const handleHapticsReleasePreview = () => {
    const hadPending = trailingHapticTimerRef.current !== null;
    if (hadPending && trailingHapticTimerRef.current !== null) {
      window.clearTimeout(trailingHapticTimerRef.current);
      trailingHapticTimerRef.current = null;
    }
    const current = latestHapticsIntensityRef.current;
    const elapsed = Date.now() - lastHapticPreviewRef.current;
    if (hadPending || lastPreviewedIntensityRef.current !== current || elapsed >= 120) {
      fireHapticPreview(current);
    }
  };
  return /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-5 pb-2", children: [
    /* @__PURE__ */ jsxRuntimeExports.jsx(PWAInstallButton, { variant: "card" }),
    !isDesktopPc && onOpenContacts && /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "Directory" }),
      /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "rounded-3xl clay-card overflow-hidden", children: /* @__PURE__ */ jsxRuntimeExports.jsxs(
        "button",
        {
          type: "button",
          onClick: () => {
            haptics.light();
            onOpenContacts();
          },
          className: "w-full min-h-[58px] px-4 py-3 flex items-center justify-between gap-3 text-left hover:bg-[#1F1B18]/[0.025] dark:hover:bg-[#F4EEE6]/[0.045] transition-colors",
          children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-3 min-w-0", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0", children: /* @__PURE__ */ jsxRuntimeExports.jsx(Users, { size: 17 }) }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "Contacts" }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] truncate", children: "Sync, resync, or unsync phone contacts for calls & WhatsApp" })
              ] })
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsx(ChevronRight, { size: 16, className: "text-[#8A8075] dark:text-[#8E8275] shrink-0" })
          ]
        }
      ) })
    ] }),
    /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "Preferences" }),
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-3xl clay-card divide-y divide-[#1F1B18]/[0.06] dark:divide-[#F4EEE6]/[0.08] overflow-hidden", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "px-4 py-3.5 space-y-2.5", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "flex items-center justify-between gap-2", children: /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2 min-w-0", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(Languages, { size: 15, className: "text-[#2C6769] dark:text-[#63BEB9] shrink-0" }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Assistant Language" }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5", children: [
                "Locked strictly to ",
                ASSISTANT_LANGUAGE_META[settings.language].subtitle
              ] })
            ] })
          ] }) }),
          /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "grid grid-cols-3 gap-2", children: ALLOWED_ASSISTANT_LANGUAGES.map((langId) => {
            const meta = ASSISTANT_LANGUAGE_META[langId];
            const isSelected = settings.language === langId;
            return /* @__PURE__ */ jsxRuntimeExports.jsx(
              "button",
              {
                type: "button",
                "aria-pressed": isSelected,
                onClick: () => {
                  haptics.light();
                  onUpdateSetting("language", langId);
                },
                className: `min-h-[42px] px-2.5 py-2 rounded-2xl text-xs font-semibold transition-colors ${isSelected ? "clay-btn-teal text-white" : "clay-btn-soft text-[#4E463F] dark:text-[#D4C9BC]"}`,
                children: meta.label
              },
              langId
            );
          }) })
        ] }),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          SettingToggleRow,
          {
            title: "All-Time Background Voice",
            description: wakeWordPermissionDenied ? "Microphone permission blocked" : "Always listen across YouTube, Instagram, WhatsApp, JioHotstar & VLC without a wake word",
            checked: settings.wakeWord,
            onChange: (val) => onUpdateSetting("wakeWord", val)
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          SettingToggleRow,
          {
            title: "Keep Screen Awake",
            description: wakeLockActive ? "Active while listening" : "Prevent screen sleep during voice sessions",
            checked: settings.keepAwake,
            onChange: (val) => onUpdateSetting("keepAwake", val)
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          SettingToggleRow,
          {
            title: "Web Search",
            description: "Include live Google Search results",
            checked: settings.webSearch,
            onChange: (val) => onUpdateSetting("webSearch", val)
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          SettingToggleRow,
          {
            title: "Device Automation",
            description: "Allow apps, screen, and hardware actions",
            checked: settings.hardwareTools,
            onChange: (val) => onUpdateSetting("hardwareTools", val)
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          SettingToggleRow,
          {
            title: "Memory",
            description: "Remember facts and preferences",
            checked: settings.memory,
            onChange: (val) => onUpdateSetting("memory", val)
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          SettingToggleRow,
          {
            title: "Spoken Replies",
            description: "Read responses aloud automatically",
            checked: settings.spokenReplies,
            onChange: (val) => onUpdateSetting("spokenReplies", val)
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { children: [
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "w-full min-h-[56px] px-4 py-3 flex items-center justify-between gap-3 hover:bg-[#1F1B18]/[0.025] dark:hover:bg-[#F4EEE6]/[0.045] transition-colors", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx(
              "button",
              {
                type: "button",
                onClick: () => {
                  haptics.light();
                  setShowHapticsSlider((prev) => !prev);
                },
                "aria-expanded": showHapticsSlider,
                "aria-controls": "haptics-intensity-panel",
                className: "min-w-0 flex-1 flex items-center justify-between gap-2 text-left",
                children: /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-1.5", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Haptics" }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx(
                      motion.span,
                      {
                        animate: { rotate: showHapticsSlider ? 180 : 0 },
                        transition: SPRING_SNAPPY,
                        className: "text-[#8A8075] dark:text-[#8E8275] inline-flex",
                        children: /* @__PURE__ */ jsxRuntimeExports.jsx(ChevronDown, { size: 14 })
                      }
                    )
                  ] }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] mt-0.5 truncate", children: settings.haptics ? `Vibration intensity · ${hapticsIntensity}% (${getHapticsIntensityLabel(hapticsIntensity)})` : "Tap to adjust vibration intensity" })
                ] })
              }
            ),
            /* @__PURE__ */ jsxRuntimeExports.jsx(
              "button",
              {
                type: "button",
                role: "switch",
                "data-no-global-haptic": "true",
                "aria-label": "Toggle haptic feedback",
                "aria-checked": settings.haptics,
                onClick: (e) => {
                  e.stopPropagation();
                  const next = !settings.haptics;
                  onUpdateSetting("haptics", next);
                  if (next) {
                    haptics.preview(hapticsIntensity);
                  }
                },
                className: `w-12 h-7 rounded-full p-1 transition-colors duration-150 shrink-0 flex items-center justify-start ${settings.haptics ? "clay-btn-teal" : "clay-inset"}`,
                children: /* @__PURE__ */ jsxRuntimeExports.jsx(
                  motion.span,
                  {
                    initial: false,
                    animate: { x: settings.haptics ? 20 : 0 },
                    transition: SPRING_SNAPPY,
                    className: "w-5 h-5 rounded-full bg-[#FFFDF9] dark:bg-[#F4EEE6] shadow-sm transform-gpu"
                  }
                )
              }
            )
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsx(AnimatePresence, { initial: false, children: showHapticsSlider && /* @__PURE__ */ jsxRuntimeExports.jsx(
            motion.div,
            {
              id: "haptics-intensity-panel",
              initial: { height: 0, opacity: 0 },
              animate: { height: "auto", opacity: 1 },
              exit: { height: 0, opacity: 0 },
              transition: { duration: 0.22, ease: EASE_OUT_EXPO },
              className: "overflow-hidden",
              children: /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "px-4 pb-3.5 pt-1 space-y-2.5", children: /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-2xl clay-inset px-3.5 py-3 space-y-2.5", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] font-semibold text-[#5E544B] dark:text-[#C9BEB0]", children: "Vibration Intensity" }),
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "text-[11px] font-mono tabular-nums font-semibold px-2 py-0.5 rounded-lg bg-[#2C6769]/12 dark:bg-[#63BEB9]/16 text-[#2C6769] dark:text-[#63BEB9]", children: [
                    hapticsIntensity,
                    "% · ",
                    getHapticsIntensityLabel(hapticsIntensity)
                  ] })
                ] }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "py-1.5 flex items-center", children: /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "input",
                  {
                    type: "range",
                    min: 10,
                    max: 100,
                    step: 5,
                    value: hapticsIntensity,
                    "aria-label": "Haptic vibration intensity",
                    style: {
                      "--slider-pct": `${(hapticsIntensity - 10) / 90 * 100}%`
                    },
                    onChange: (e) => handleHapticsIntensityChange(Number(e.target.value)),
                    onPointerUp: handleHapticsReleasePreview,
                    onTouchEnd: handleHapticsReleasePreview,
                    className: "clay-slider"
                  }
                ) }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "grid grid-cols-3 gap-1.5", children: [
                  { label: "Gentle", value: 15 },
                  { label: "Balanced", value: 55 },
                  { label: "Strong", value: 100 }
                ].map((preset) => {
                  const isSelected = Math.abs(hapticsIntensity - preset.value) <= 5;
                  return /* @__PURE__ */ jsxRuntimeExports.jsx(
                    "button",
                    {
                      type: "button",
                      onClick: () => handleHapticsIntensityChange(preset.value, true),
                      className: `min-h-[32px] rounded-xl text-[11px] font-semibold transition-colors ${isSelected ? "clay-btn-teal" : "clay-btn-soft text-[#5E544B] dark:text-[#C9BEB0]"}`,
                      children: preset.label
                    },
                    preset.label
                  );
                }) })
              ] }) })
            }
          ) })
        ] })
      ] })
    ] }),
    /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "Voice" }),
      /* @__PURE__ */ jsxRuntimeExports.jsx(
        VoiceEngineCard,
        {
          selectedEngine: settings.voiceEngine,
          onChangeEngine: (engine) => onUpdateSetting("voiceEngine", engine),
          onPreviewVoice
        }
      )
    ] }),
    /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "Memory" }),
      /* @__PURE__ */ jsxRuntimeExports.jsx(
        MemoryBankCard,
        {
          memories,
          onAddMemory,
          onUpdateMemory,
          onDeleteMemory,
          onClearAll: onClearMemories,
          navigationGuides,
          onAddNavigationGuide,
          onUpdateNavigationGuide,
          onDeleteNavigationGuide,
          onClearNavigationGuides
        }
      )
    ] }),
    /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "System & API" }),
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "space-y-3", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx(MobileAutomationBridgeCard, {}),
        isDesktopPc && /* @__PURE__ */ jsxRuntimeExports.jsx(LocalBridgeCard, {}),
        /* @__PURE__ */ jsxRuntimeExports.jsx(GeminiApiKeyCard, {}),
        /* @__PURE__ */ jsxRuntimeExports.jsx(DataBackupRestoreCard, {})
      ] })
    ] }),
    !isDesktopPc && /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "Desktop Companion" }),
      /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "rounded-3xl clay-card overflow-hidden", children: /* @__PURE__ */ jsxRuntimeExports.jsxs(
        "button",
        {
          type: "button",
          onClick: () => {
            haptics.light();
            setShowRemoteBridge((v) => !v);
          },
          "aria-expanded": showRemoteBridge,
          className: "w-full min-h-[56px] px-4 py-3 flex items-center justify-between gap-3 text-left hover:bg-[#1F1B18]/[0.025] dark:hover:bg-[#F4EEE6]/[0.045] transition-colors",
          children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-3 min-w-0", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0", children: /* @__PURE__ */ jsxRuntimeExports.jsx(Monitor, { size: 16 }) }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "Remote PC Bridge" }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] truncate", children: "Control a Windows, macOS, or Linux PC on your network" })
              ] })
            ] }),
            showRemoteBridge ? /* @__PURE__ */ jsxRuntimeExports.jsx(ChevronUp, { size: 16, className: "text-[#8A8075] dark:text-[#8E8275] shrink-0" }) : /* @__PURE__ */ jsxRuntimeExports.jsx(ChevronDown, { size: 16, className: "text-[#8A8075] dark:text-[#8E8275] shrink-0" })
          ]
        }
      ) }),
      showRemoteBridge && /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "pt-1", children: /* @__PURE__ */ jsxRuntimeExports.jsx(LocalBridgeCard, {}) })
    ] }),
    /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "space-y-2 pb-1", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(SectionLabel, { children: "About" }),
      /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "rounded-3xl clay-card p-4", children: /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-start gap-3", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "w-9 h-9 rounded-2xl clay-inset flex items-center justify-center text-[#2C6769] dark:text-[#63BEB9] shrink-0 mt-0.5", children: /* @__PURE__ */ jsxRuntimeExports.jsx(Sparkles, { size: 16 }) }),
        /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0 flex-1", children: [
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-sm font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "JARVIS AI Assistant" }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "px-2.5 py-0.5 rounded-full clay-inset text-[10px] font-semibold tracking-wide text-[#2C6769] dark:text-[#63BEB9] shrink-0", children: "Official" })
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-xs text-[#6B6259] dark:text-[#A89C8E] mt-1 leading-relaxed", children: [
            "Created by",
            " ",
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Rupam Khan" }),
            ". Continuously updated and upgraded by",
            " ",
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Rupam Khan" }),
            " ",
            "with new intelligence, voice fluency, and automation capabilities."
          ] })
        ] })
      ] }) })
    ] })
  ] });
};
export {
  SettingsSheetContent as default
};
