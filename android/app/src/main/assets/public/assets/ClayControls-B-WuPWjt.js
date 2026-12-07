import { r as reactExports, j as jsxRuntimeExports, m as motion } from "./vendor-motion-DP5w9-55.js";
import { S as SPRING_SNAPPY, h as haptics } from "./index-WyklwXBN.js";
import { aI as Minus, ae as Plus } from "./vendor-icons-Dns2hfMy.js";
function ClaySegmentedControl({
  value,
  options,
  onChange,
  ariaLabel,
  accent = "teal",
  size = "md",
  className = ""
}) {
  const layoutGroupId = reactExports.useId();
  return /* @__PURE__ */ jsxRuntimeExports.jsx(
    "div",
    {
      role: "radiogroup",
      "aria-label": ariaLabel,
      className: `clay-inset rounded-2xl p-1 flex items-center gap-1 ${className}`,
      children: options.map((opt) => {
        const active = opt.value === value;
        return /* @__PURE__ */ jsxRuntimeExports.jsxs(
          "button",
          {
            type: "button",
            role: "radio",
            "aria-checked": active,
            onClick: () => {
              if (!active) {
                haptics.light();
                onChange(opt.value);
              }
            },
            className: `relative flex-1 ${size === "sm" ? "min-h-[34px] px-2.5 text-[11px]" : "min-h-[40px] px-3 text-xs"} rounded-xl font-semibold transition-colors flex items-center justify-center gap-1.5 select-none ${active ? accent === "coral" ? "text-[#B63E23] dark:text-[#F5A087]" : "text-[#1F4E50] dark:text-[#86DAD5]" : "text-[#74695E] dark:text-[#9E9284] hover:text-[#1F1B18] dark:hover:text-[#F4EEE6]"}`,
            children: [
              active && /* @__PURE__ */ jsxRuntimeExports.jsx(
                motion.span,
                {
                  layoutId: `clay-seg-${layoutGroupId}`,
                  transition: SPRING_SNAPPY,
                  className: `absolute inset-0 rounded-xl ${accent === "coral" ? "clay-surface-soft ring-1 ring-[#DC5537]/28 dark:ring-[#F07A5B]/30" : "clay-surface-soft ring-1 ring-[#2C6769]/28 dark:ring-[#63BEB9]/30"}`
                }
              ),
              /* @__PURE__ */ jsxRuntimeExports.jsxs("span", { className: "relative z-10 flex items-center gap-1.5 truncate", children: [
                opt.icon && /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "shrink-0 flex items-center", children: opt.icon }),
                /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "truncate", children: opt.label }),
                opt.badge && /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[10px] font-mono tabular-nums opacity-70", children: opt.badge })
              ] })
            ]
          },
          opt.value
        );
      })
    }
  );
}
const ClayStepper = ({
  value,
  min = 1,
  max = 10080,
  step = 5,
  unitLabel = "min",
  presets,
  onChange,
  ariaLabel,
  className = ""
}) => {
  const clamp = (next) => Math.max(min, Math.min(max, Math.round(next)));
  const handleDecrement = () => {
    haptics.light();
    onChange(clamp(value - step));
  };
  const handleIncrement = () => {
    haptics.light();
    onChange(clamp(value + step));
  };
  return /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: `space-y-2 ${className}`, children: [
    /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "clay-inset rounded-2xl p-1.5 flex items-center justify-between gap-2", children: [
      /* @__PURE__ */ jsxRuntimeExports.jsx(
        "button",
        {
          type: "button",
          onClick: handleDecrement,
          disabled: value <= min,
          "aria-label": `Decrease ${ariaLabel}`,
          className: "clay-btn-soft w-10 h-10 rounded-xl flex items-center justify-center text-[#1F1B18] dark:text-[#F4EEE6] disabled:opacity-35 shrink-0",
          children: /* @__PURE__ */ jsxRuntimeExports.jsx(Minus, { size: 14 })
        }
      ),
      /* @__PURE__ */ jsxRuntimeExports.jsxs("div", { className: "flex-1 flex items-baseline justify-center gap-1.5 px-2", children: [
        /* @__PURE__ */ jsxRuntimeExports.jsx(
          "input",
          {
            type: "number",
            inputMode: "numeric",
            min,
            max,
            value,
            "aria-label": ariaLabel,
            onChange: (e) => {
              const parsed = Number(e.target.value);
              if (Number.isFinite(parsed)) {
                onChange(clamp(parsed));
              }
            },
            className: "no-spinner w-16 text-center bg-transparent text-sm font-mono font-semibold tabular-nums text-[#1F1B18] dark:text-[#F4EEE6] outline-none"
          }
        ),
        unitLabel && /* @__PURE__ */ jsxRuntimeExports.jsx("span", { className: "text-[11px] font-medium text-[#7A7066] dark:text-[#9A8E80]", children: unitLabel })
      ] }),
      /* @__PURE__ */ jsxRuntimeExports.jsx(
        "button",
        {
          type: "button",
          onClick: handleIncrement,
          disabled: value >= max,
          "aria-label": `Increase ${ariaLabel}`,
          className: "clay-btn-soft w-10 h-10 rounded-xl flex items-center justify-center text-[#1F1B18] dark:text-[#F4EEE6] disabled:opacity-35 shrink-0",
          children: /* @__PURE__ */ jsxRuntimeExports.jsx(Plus, { size: 14 })
        }
      )
    ] }),
    presets && presets.length > 0 && /* @__PURE__ */ jsxRuntimeExports.jsx("div", { className: "flex flex-wrap gap-1.5", children: presets.map((preset) => {
      const isSelected = value === preset.value;
      return /* @__PURE__ */ jsxRuntimeExports.jsx(
        "button",
        {
          type: "button",
          onClick: () => {
            haptics.light();
            onChange(preset.value);
          },
          className: `min-h-[30px] px-2.5 py-1 rounded-xl text-[11px] font-mono tabular-nums font-medium transition-all ${isSelected ? "clay-btn-teal" : "clay-surface-soft text-[#5C5349] dark:text-[#B9AD9F] hover:text-[#1F1B18] dark:hover:text-[#F4EEE6]"}`,
          children: preset.label
        },
        preset.value
      );
    }) })
  ] });
};
export {
  ClaySegmentedControl as C,
  ClayStepper as a
};
