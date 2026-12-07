import { R as React, r as reactExports, j as jsxRuntimeExports } from "./vendor-motion-DP5w9-55.js";
import { aK as loadReminders, aM as subscribeReminders, b3 as IconPanelDrawer, h as haptics, b4 as IconDesktopBridge, b5 as IconTerminalPrompt, b6 as IconAcousticPulse, b7 as IconMicMutedMono, b8 as IconMicMono, b9 as IconHistoryClock, $ as ClayEmptyState, aP as IconReminderBell, aU as formatReminderLocalTime, aV as formatReminderCountdown, aZ as handleSnoozeReminder, aS as handleCompleteReminder } from "./index-DXM0gEnr.js";
import { a1 as RefreshCw, H as ExternalLink, V as Volume2, T as Trash2, C as Check } from "./vendor-icons-gne75OZr.js";
import "./vendor-genai-CH9seXaF.js";
import "./vendor-markdown-Ck1ooA-F.js";
const DesktopTelemetryPanel = React.memo(
  ({
    isOpen,
    isDrawerMode,
    bridgeHealth,
    bridgeUrl,
    isCheckingBridge,
    wakeWordEnabled,
    backgroundVoice,
    activeTimers,
    onClosePanel,
    onRefreshBridge,
    onOpenPcAutomationStage,
    onOpenReminders,
    onToggleWakeWord,
    onToggleBackgroundMute,
    onUnlockBackgroundAudio,
    onDismissTimer
  }) => {
    const [reminders, setReminders] = reactExports.useState(() => loadReminders());
    const [nowMs, setNowMs] = reactExports.useState(() => Date.now());
    reactExports.useEffect(() => {
      const unsub = subscribeReminders(setReminders);
      const timer = setInterval(() => setNowMs(Date.now()), 5e3);
      return () => {
        unsub();
        clearInterval(timer);
      };
    }, []);
    if (!isOpen) return null;
    const activeReminders = reminders.filter(
      (r) => r.status === "ringing" || r.status === "missed" || r.status === "scheduled" || r.status === "snoozed"
    ).slice(0, 4);
    const bridgeOnline = Boolean(bridgeHealth == null ? void 0 : bridgeHealth.online);
    const bgConnected = Boolean(wakeWordEnabled && (backgroundVoice == null ? void 0 : backgroundVoice.status) === "connected");
    const bgMuted = Boolean(bgConnected && (backgroundVoice == null ? void 0 : backgroundVoice.isMuted));
    const bgSpeaking = Boolean(bgConnected && (backgroundVoice == null ? void 0 : backgroundVoice.isSpeaking));
    const bgListening = Boolean(bgConnected && (backgroundVoice == null ? void 0 : backgroundVoice.isListening));
    const bgNeedsUnlock = Boolean(wakeWordEnabled && (backgroundVoice == null ? void 0 : backgroundVoice.needsAudioUnlock));
    const liveCaption = (backgroundVoice == null ? void 0 : backgroundVoice.aiCaption) || (backgroundVoice == null ? void 0 : backgroundVoice.userCaption) || (backgroundVoice == null ? void 0 : backgroundVoice.toolStatusBanner) || "";
    const panelBody = /* @__PURE__ */ jsxRuntimeExports.jsxs(
      "aside",
      {
        "aria-label": "System Drawer",
        className: `w-[308px] shrink-0 h-full border-l border-[#1F1B18]/[0.08] dark:border-white/[0.08] bg-[#F4EFE6]/95 dark:bg-[#151210]/95 backdrop-blur-xl flex flex-col select-none z-30 ${isDrawerMode ? "shadow-2xl" : ""}`,
        children: [
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "px-4 py-3.5 border-b border-[#1F1B18]/[0.07] dark:border-white/[0.07] flex items-center justify-between gap-2", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsx("h2", { className: "text-xs font-semibold uppercase tracking-wider text-[#1F1B18] dark:text-[#F4EEE6]", children: "System Controls" }),
              /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] text-[#6B6259] dark:text-[#9A8E80] truncate", children: "PC Bridge, acoustic monitor & timers" })
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs(
              "button",
              {
                type: "button",
                onClick: () => {
                  haptics.light();
                  onClosePanel();
                },
                title: "Hide System Drawer (Ctrl+.)",
                "aria-label": "Hide system drawer",
                className: "h-7 px-2 rounded-lg border border-[#1F1B18]/[0.08] dark:border-white/[0.08] hover:bg-[#1F1B18]/[0.05] dark:hover:bg-white/[0.06] flex items-center gap-1.5 text-[11px] font-medium text-[#5A5148] hover:text-[#1F1B18] dark:text-[#C9BEB0] dark:hover:text-[#F4EEE6] shrink-0 transition-colors",
                children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx(IconPanelDrawer, { size: 13 }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Hide" })
                ]
              }
            )
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex-1 overflow-y-auto custom-scrollbar p-3.5 space-y-3.5", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "rounded-2xl clay-card p-3.5 space-y-3 border border-[#1F1B18]/[0.06] dark:border-white/[0.07]", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-start justify-between gap-2", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2.5 min-w-0", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx(
                    IconDesktopBridge,
                    {
                      size: 17,
                      className: bridgeOnline ? "text-[#10B981] shrink-0" : "text-[#C94B30] dark:text-[#FF7E52] shrink-0"
                    }
                  ),
                  /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "Local PC Bridge" }),
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "inline-flex items-center gap-1 text-[10px] font-mono text-[#6B6259] dark:text-[#9A8E80]", children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsx(
                          "span",
                          {
                            className: `w-1.5 h-1.5 rounded-full ${bridgeOnline ? "bg-[#10B981]" : "bg-[#8A8075]"}`
                          }
                        ),
                        bridgeOnline ? "Online" : "Offline"
                      ] })
                    ] }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] font-mono text-[#6B6259] dark:text-[#9A8E80] truncate mt-0.5", children: (bridgeHealth == null ? void 0 : bridgeHealth.normalizedUrl) || bridgeUrl })
                  ] })
                ] }),
                /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "button",
                  {
                    type: "button",
                    onClick: () => {
                      haptics.light();
                      onRefreshBridge();
                    },
                    disabled: isCheckingBridge,
                    title: "Probe PC Bridge health",
                    "aria-label": "Probe PC Bridge health",
                    className: "w-7 h-7 rounded-lg border border-[#1F1B18]/[0.08] dark:border-white/[0.08] hover:bg-[#1F1B18]/[0.05] dark:hover:bg-white/[0.06] flex items-center justify-center text-[#6B6259] hover:text-[#1F1B18] dark:text-[#A89C8E] dark:hover:text-[#F4EEE6] shrink-0 transition-colors",
                    children: /* @__PURE__ */ jsxRuntimeExports.jsx(RefreshCw, { size: 12, className: isCheckingBridge ? "animate-spin" : "" })
                  }
                )
              ] }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "grid grid-cols-2 gap-2 pt-0.5", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-xl clay-inset px-2.5 py-2", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[10px] text-[#7A7066] dark:text-[#8E8275]", children: "Latency" }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-mono tabular-nums font-semibold text-[#1F1B18] dark:text-[#F4EEE6] mt-0.5", children: bridgeOnline && typeof (bridgeHealth == null ? void 0 : bridgeHealth.latencyMs) === "number" ? `${bridgeHealth.latencyMs} ms` : "—" })
                ] }),
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "rounded-xl clay-inset px-2.5 py-2", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[10px] text-[#7A7066] dark:text-[#8E8275]", children: "Host" }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-mono truncate font-semibold text-[#1F1B18] dark:text-[#F4EEE6] mt-0.5", children: bridgeOnline ? (bridgeHealth == null ? void 0 : bridgeHealth.hostname) || (bridgeHealth == null ? void 0 : bridgeHealth.platform) || "Local PC" : "Standby" })
                ] })
              ] }),
              /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "button",
                {
                  type: "button",
                  onClick: () => {
                    haptics.light();
                    onOpenPcAutomationStage();
                  },
                  className: "w-full min-h-[34px] px-3 rounded-xl border border-[#1F1B18]/[0.08] dark:border-white/[0.08] bg-[#1F1B18]/[0.03] dark:bg-white/[0.03] hover:bg-[#1F1B18]/[0.06] dark:hover:bg-white/[0.06] text-xs font-medium text-[#1F1B18] dark:text-[#F4EEE6] flex items-center justify-between gap-2 transition-colors",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "flex items-center gap-2 truncate", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(IconTerminalPrompt, { size: 14, className: "text-[#C94B30] dark:text-[#FF7E52]" }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: bridgeOnline ? "Manage PC Bridge & Token" : "1-Command PowerShell Setup" })
                    ] }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx(ExternalLink, { size: 12, className: "text-[#7A7066] dark:text-[#8E8275] shrink-0" })
                  ]
                }
              )
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "rounded-2xl clay-card p-3.5 space-y-2.5 border border-[#1F1B18]/[0.06] dark:border-white/[0.07]", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2 min-w-0", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx(
                    IconAcousticPulse,
                    {
                      size: 15,
                      className: bgSpeaking ? "text-[#C94B30] dark:text-[#FF7E52]" : bgListening ? "text-[#10B981]" : "text-[#7A7066] dark:text-[#8E8275]"
                    }
                  ),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: "All-Time Voice Monitor" })
                ] }),
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-1.5", children: [
                  wakeWordEnabled && /* @__PURE__ */ jsxRuntimeExports.jsxs(
                    "button",
                    {
                      type: "button",
                      onClick: () => {
                        haptics.light();
                        onToggleBackgroundMute();
                      },
                      title: bgMuted ? "Unmute background mic" : "Mute background mic",
                      className: `h-7 px-2 rounded-lg text-[11px] font-medium border flex items-center gap-1 transition-colors ${bgMuted ? "bg-[#C94B30]/15 border-[#C94B30]/30 text-[#C94B30] dark:text-[#FF7E52]" : "border-[#1F1B18]/[0.08] dark:border-white/[0.08] text-[#5A5148] dark:text-[#C9BEB0]"}`,
                      children: [
                        bgMuted ? /* @__PURE__ */ jsxRuntimeExports.jsx(IconMicMutedMono, { size: 12 }) : /* @__PURE__ */ jsxRuntimeExports.jsx(IconMicMono, { size: 12 }),
                        /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: bgMuted ? "Muted" : "Live" })
                      ]
                    }
                  ),
                  /* @__PURE__ */ jsxRuntimeExports.jsx(
                    "button",
                    {
                      type: "button",
                      onClick: () => {
                        haptics.light();
                        onToggleWakeWord();
                      },
                      className: `h-7 px-2.5 rounded-lg text-[11px] font-semibold border transition-colors ${wakeWordEnabled ? "bg-[#10B981]/12 border-[#10B981]/30 text-[#0F766E] dark:text-[#34D399]" : "border-[#1F1B18]/[0.08] dark:border-white/[0.08] text-[#5A5148] dark:text-[#C9BEB0]"}`,
                      children: wakeWordEnabled ? "ON" : "OFF"
                    }
                  )
                ] })
              ] }),
              bgNeedsUnlock && /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "button",
                {
                  type: "button",
                  onClick: () => {
                    haptics.medium();
                    onUnlockBackgroundAudio();
                  },
                  className: "w-full min-h-[34px] px-3 rounded-xl clay-btn-primary text-[11px] font-semibold text-white flex items-center justify-center gap-1.5",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsx(Volume2, { size: 13 }),
                    /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Unlock Live Voice Speaker" })
                  ]
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "rounded-xl clay-inset px-3 py-2 text-[11px] text-[#5E544B] dark:text-[#C9BEB0] leading-relaxed", children: liveCaption ? /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "line-clamp-3 font-medium text-[#1F1B18] dark:text-[#F4EEE6]", children: [
                "“",
                liveCaption,
                "”"
              ] }) : /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[#7A7066] dark:text-[#8E8275]", children: wakeWordEnabled ? "Continuous hands-free listening active across desktop & media." : "Enable All-Time Voice for continuous hands-free commands." }) })
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "rounded-2xl clay-card p-3.5 space-y-2 border border-[#1F1B18]/[0.06] dark:border-white/[0.07]", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx(IconHistoryClock, { size: 14, className: "text-[#C94B30] dark:text-[#FF7E52]" }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Active Timers" })
                ] }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] font-mono tabular-nums text-[#7A7066] dark:text-[#8E8275]", children: activeTimers.length })
              ] }),
              activeTimers.length === 0 ? /* @__PURE__ */ jsxRuntimeExports.jsx(
                ClayEmptyState,
                {
                  compact: true,
                  accent: "neutral",
                  icon: /* @__PURE__ */ jsxRuntimeExports.jsx(IconHistoryClock, { size: 14 }),
                  title: "No active timers",
                  description: "Ask JARVIS to start one."
                }
              ) : /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "space-y-1.5", children: activeTimers.map((t) => {
                const remainingSec = Math.max(0, Math.ceil((t.endsAt - Date.now()) / 1e3));
                const mins = Math.floor(remainingSec / 60);
                const secs = remainingSec % 60;
                return /* @__PURE__ */ jsxRuntimeExports.jsxs(
                  "div",
                  {
                    className: "rounded-xl clay-inset px-2.5 py-2 flex items-center justify-between gap-2",
                    children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0", children: [
                        /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: t.label }),
                        /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-[11px] font-mono tabular-nums text-[#2C6769] dark:text-[#63BEB9]", children: t.completed ? "Completed" : `${String(mins).padStart(2, "0")}:${String(secs).padStart(2, "0")}` })
                      ] }),
                      /* @__PURE__ */ jsxRuntimeExports.jsx(
                        "button",
                        {
                          type: "button",
                          onClick: () => onDismissTimer(t.id),
                          "aria-label": `Dismiss ${t.label}`,
                          className: "w-6 h-6 rounded-lg hover:bg-[#1F1B18]/[0.06] dark:hover:bg-white/[0.07] flex items-center justify-center text-[#7A7066] hover:text-[#1F1B18] dark:text-[#9A8E80] dark:hover:text-white transition-colors",
                          children: /* @__PURE__ */ jsxRuntimeExports.jsx(Trash2, { size: 12 })
                        }
                      )
                    ]
                  },
                  t.id
                );
              }) })
            ] }),
            /* @__PURE__ */ jsxRuntimeExports.jsxs("section", { className: "rounded-2xl clay-card p-3.5 space-y-2 border border-[#1F1B18]/[0.06] dark:border-white/[0.07]", children: [
              /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center justify-between gap-2", children: [
                /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-2", children: [
                  /* @__PURE__ */ jsxRuntimeExports.jsx(IconReminderBell, { size: 14, className: "text-[#C94B30] dark:text-[#E07855]" }),
                  /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6]", children: "Reminders" })
                ] }),
                onOpenReminders && /* @__PURE__ */ jsxRuntimeExports.jsx(
                  "button",
                  {
                    type: "button",
                    onClick: () => {
                      haptics.light();
                      onOpenReminders();
                    },
                    className: "text-[11px] font-medium text-[#C94B30] dark:text-[#FF7E52] hover:underline",
                    children: "Open"
                  }
                )
              ] }),
              activeReminders.length === 0 ? /* @__PURE__ */ jsxRuntimeExports.jsx(
                ClayEmptyState,
                {
                  compact: true,
                  accent: "coral",
                  icon: /* @__PURE__ */ jsxRuntimeExports.jsx(IconReminderBell, { size: 14 }),
                  title: "No upcoming alerts",
                  actionLabel: onOpenReminders ? "Add" : void 0,
                  onAction: onOpenReminders
                }
              ) : /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "space-y-1.5", children: activeReminders.map((r) => /* @__PURE__ */ jsxRuntimeExports.jsxs(
                "div",
                {
                  className: "rounded-xl clay-inset px-2.5 py-2 flex items-center justify-between gap-2",
                  children: [
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "min-w-0 flex-1", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx("p", { className: "text-xs font-semibold text-[#1F1B18] dark:text-[#F4EEE6] truncate", children: r.title }),
                      /* @__PURE__ */ jsxRuntimeExports.jsxs("p", { className: "text-[10px] font-mono tabular-nums text-[#6B6259] dark:text-[#9A8E80] truncate mt-0.5", children: [
                        formatReminderLocalTime(r.triggerAtUtc, r.timezone),
                        " ·",
                        " ",
                        /* @__PURE__ */ jsxRuntimeExports.jsx(
                          "span",
                          {
                            className: r.status === "missed" || r.status === "ringing" ? "text-[#C94B30] dark:text-[#FF7E52] font-semibold" : "text-[#2C6769] dark:text-[#63BEB9]",
                            children: r.status === "missed" ? "Missed" : r.status === "ringing" ? "Now" : formatReminderCountdown(r.triggerAtUtc, nowMs)
                          }
                        )
                      ] })
                    ] }),
                    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex items-center gap-1 shrink-0", children: [
                      /* @__PURE__ */ jsxRuntimeExports.jsx(
                        "button",
                        {
                          type: "button",
                          onClick: () => {
                            haptics.light();
                            void handleSnoozeReminder(r.id, 10);
                          },
                          title: "Snooze 10m",
                          className: "h-6 px-1.5 rounded-md border border-[#1F1B18]/[0.09] dark:border-white/[0.09] text-[10px] font-mono tabular-nums text-[#5A5148] dark:text-[#CFC5B8]",
                          children: "+10m"
                        }
                      ),
                      /* @__PURE__ */ jsxRuntimeExports.jsx(
                        "button",
                        {
                          type: "button",
                          onClick: () => {
                            haptics.success();
                            void handleCompleteReminder(r.id);
                          },
                          "aria-label": `Complete ${r.title}`,
                          title: "Mark Done",
                          className: "w-6 h-6 rounded-md bg-[#2C6769]/12 dark:bg-[#34A88B]/18 text-[#2C6769] dark:text-[#63BEB9] flex items-center justify-center",
                          children: /* @__PURE__ */ jsxRuntimeExports.jsx(Check, { size: 11, strokeWidth: 2.5 })
                        }
                      )
                    ] })
                  ]
                },
                r.id
              )) })
            ] })
          ] }),
          /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "px-4 py-2.5 border-t border-[#1F1B18]/[0.07] dark:border-white/[0.07] flex items-center justify-between text-[10px] text-[#7A7066] dark:text-[#8E8275] font-mono", children: [
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Prompt: Ctrl+K" }),
            /* @__PURE__ */ jsxRuntimeExports.jsx("span", { children: "Drawer: Ctrl+." })
          ] })
        ]
      }
    );
    if (isDrawerMode) {
      return /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "fixed inset-0 z-50 flex justify-end", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "div",
          {
            onClick: onClosePanel,
            className: "fixed inset-0 bg-black/50 backdrop-blur-xs transition-opacity"
          }
        ),
        /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "relative z-10 h-full", children: panelBody })
      ] });
    }
    return panelBody;
  }
);
DesktopTelemetryPanel.displayName = "DesktopTelemetryPanel";
export {
  DesktopTelemetryPanel
};
