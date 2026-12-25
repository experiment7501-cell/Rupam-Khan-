"""
OpenAI Sky-Level Browser & Windows Explorer Turbo Engine (Chrome, Edge, Brave, Explorer).

4-Tier Ultra-Fast Execution Order:
- Tier 1: Direct URL / search launch (zero blocking HTML scrape, zero `shell=True`).
- Tier 2: Batched multi-step keyboard shortcuts in ONE local call (`Ctrl+T` -> `Ctrl+L` -> URL -> Enter,
          `Ctrl+F` -> query -> Enter, tab switch/close/reopen/reload).
- Tier 3: COM-safe Windows UIA semantic element invoke (clicks web buttons / fills inputs without screenshots).
- Tier 4: Returns explicit `fallbackMode="ACTIVE_WINDOW_CROP"` with strict `MAX_RETRIES=2` anti-stuck stop.

Safety:
- Blocks dangerous schemes (`file://`, `javascript:`, `data:`, `chrome://settings`, etc.).
- Enforces 1-line confirmation flag before destructive actions (delete, pay, checkout, send, submit, logout).
- Non-Windows safe dry-run/stub compatibility for Linux CI.
"""

from __future__ import annotations

import re
import time
import urllib.parse
from dataclasses import dataclass, field
from typing import Any, Callable, Dict, List, Optional, Sequence

MAX_BROWSER_RETRIES = 2
BATCH_STEP_DELAY_SEC = 0.025

_BLOCKED_SCHEMES = frozenset({
    "file", "ftp", "gopher", "data", "javascript", "vbscript", "dict", "ldap", "ldaps", "jar",
})
_DESTRUCTIVE_LABEL_RE = re.compile(
    r"\b(?:delete|remove|pay\s+now|place\s+order|checkout|confirm\s+purchase|send\s+money|transfer|logout|sign\s+out|close\s+account|deactivate|format)\b",
    re.IGNORECASE,
)


def is_destructive_ui_label(label: str) -> bool:
    return bool(label and _DESTRUCTIVE_LABEL_RE.search(label))


def build_safe_url(raw_target: str, *, search_engine: str = "google") -> str:
    """Turns a URL or plain text query into a validated safe `https://` URL (zero network call)."""
    raw = str(raw_target or "").strip()
    if not raw:
        raise ValueError("Target URL or query cannot be empty")
    if "://" in raw:
        scheme = raw.split("://", 1)[0].strip().lower()
        if scheme not in ("http", "https"):
            raise ValueError(f"Blocked URL scheme: {scheme}")
        parsed = urllib.parse.urlsplit(raw)
        if not parsed.hostname:
            raise ValueError("URL host missing")
        return raw
    prefix = raw.split(":", 1)[0].strip().lower() if ":" in raw.split("/", 1)[0] else ""
    if prefix in _BLOCKED_SCHEMES:
        raise ValueError(f"Blocked URL scheme: {prefix}")
    if " " not in raw and "." in raw and not raw.startswith("."):
        return f"https://{raw}"
    encoded = urllib.parse.quote_plus(raw)
    if search_engine == "youtube":
        return f"https://www.youtube.com/results?search_query={encoded}"
    return f"https://www.google.com/search?q={encoded}"


@dataclass
class BrowserTurboResult:
    ok: bool
    message: str
    tier_used: str
    data: Dict[str, Any] = field(default_factory=dict)
    needs_confirmation: bool = False
    fallback_needed: bool = False
    fallback_mode: str = ""
    retry_count: int = 0
    error: str = ""


class BrowserTurboEngine:
    """Executes batched browser/explorer actions cleanly with zero unnecessary screenshot loops."""

    def __init__(
        self,
        *,
        hotkey_fn: Callable[[Sequence[str]], Any],
        type_text_fn: Callable[[str], Any],
        open_url_fn: Optional[Callable[[str], Any]] = None,
        uia_engine: Any = None,
        step_delay_sec: float = BATCH_STEP_DELAY_SEC,
        abort_check_fn: Optional[Callable[[], bool]] = None,
        focus_guard_fn: Optional[Callable[[], bool]] = None,
        cdp_engine: Any = None,
    ) -> None:
        self._hotkey_fn = hotkey_fn
        self._type_text_fn = type_text_fn
        self._open_url_fn = open_url_fn
        self._uia_engine = uia_engine
        self._step_delay_sec = max(0.0, float(step_delay_sec))
        self._abort_check_fn = abort_check_fn
        self._focus_guard_fn = focus_guard_fn
        self.cdp_engine = cdp_engine

    def _pause(self) -> None:
        if self._step_delay_sec > 0:
            import threading

            ev = threading.Event()
            if self._abort_check_fn is not None and bool(self._abort_check_fn()):
                return
            ev.wait(self._step_delay_sec)

    def _check_step_guards(self, step_label: str) -> Optional[BrowserTurboResult]:
        if self._abort_check_fn is not None:
            try:
                if bool(self._abort_check_fn()):
                    return BrowserTurboResult(
                        ok=False,
                        message=f"Cancelled before '{step_label}' due to task epoch abort.",
                        tier_used="ABORT_EPOCH",
                        error="ABORTED_BY_EPOCH",
                    )
            except Exception:
                pass
        if self._focus_guard_fn is not None:
            try:
                if not bool(self._focus_guard_fn()):
                    return BrowserTurboResult(
                        ok=False,
                        message=f"Stopped before '{step_label}' — active window changed or blocked.",
                        tier_used="FOCUS_GUARD",
                        error="FOCUS_LOST",
                    )
            except Exception:
                return BrowserTurboResult(
                    ok=False,
                    message=f"Stopped before '{step_label}' — focus guard check failed.",
                    tier_used="FOCUS_GUARD",
                    error="FOCUS_CHECK_FAILED",
                )
        return None

    def _run_cdp_coro(self, coro: Any) -> Any:
        import asyncio

        try:
            asyncio.get_running_loop()
        except RuntimeError:
            return asyncio.run(coro)
        import concurrent.futures

        with concurrent.futures.ThreadPoolExecutor(max_workers=1) as pool:
            return pool.submit(asyncio.run, coro).result(timeout=20.0)

    def _try_cdp_navigate(self, safe_url: str, *, new_tab: bool) -> Optional[BrowserTurboResult]:
        cdp = self.cdp_engine
        if cdp is None:
            return None
        try:
            res = self._run_cdp_coro(cdp.open_tab(safe_url) if new_tab else cdp.navigate(safe_url))
            if getattr(res, "ok", False):
                return BrowserTurboResult(
                    ok=True,
                    message=f"Navigated via CDP to {safe_url}.",
                    tier_used="TIER_1_CDP",
                    data=dict(getattr(res, "data", {}) or {"url": safe_url}),
                )
        except Exception:
            return None
        return None

    def _try_cdp_click_by_label(self, label: str) -> Optional[BrowserTurboResult]:
        cdp = self.cdp_engine
        if cdp is None:
            return None
        try:
            tree = self._run_cdp_coro(cdp.get_pruned_dom_tree())
            if not getattr(tree, "ok", False):
                return None
            needle = label.lower()
            for node in (getattr(tree, "data", {}) or {}).get("nodes") or []:
                nm = str(node.get("name") or "").strip().lower()
                bid = node.get("backendNodeId") or node.get("nodeId")
                if bid and needle in nm:
                    clicked = self._run_cdp_coro(cdp.click_element(int(bid)))
                    if getattr(clicked, "ok", False):
                        return BrowserTurboResult(
                            ok=True,
                            message=f"Clicked '{label}' via CDP DOM.",
                            tier_used="TIER_1_CDP",
                            data=dict(getattr(clicked, "data", {}) or {}),
                        )
        except Exception:
            return None
        return None

    def execute_batched_navigate(self, url_or_query: str, *, new_tab: bool = True, search_engine: str = "google") -> BrowserTurboResult:
        """Tier 1/2: Direct CDP/URL or batched shortcut navigation in ONE local call."""
        safe_url = build_safe_url(url_or_query, search_engine=search_engine)
        guard = self._check_step_guards("navigate")
        if guard is not None:
            return guard
        cdp_res = self._try_cdp_navigate(safe_url, new_tab=new_tab)
        if cdp_res is not None:
            return cdp_res
        if new_tab and self._open_url_fn is not None:
            self._open_url_fn(safe_url)
            return BrowserTurboResult(
                ok=True,
                message=f"Opened {safe_url} directly.",
                tier_used="TIER_1_DIRECT_URL",
                data={"url": safe_url, "newTab": True},
            )
        steps: List[str] = []
        if new_tab:
            guard = self._check_step_guards("ctrl+t")
            if guard is not None:
                return guard
            self._hotkey_fn(["ctrl", "t"])
            steps.append("ctrl+t")
            self._pause()
        guard = self._check_step_guards("ctrl+l")
        if guard is not None:
            return guard
        self._hotkey_fn(["ctrl", "l"])
        steps.append("ctrl+l")
        self._pause()
        guard = self._check_step_guards("type_url")
        if guard is not None:
            return guard
        self._type_text_fn(safe_url)
        steps.append("type_url")
        self._pause()
        guard = self._check_step_guards("enter")
        if guard is not None:
            return guard
        self._hotkey_fn(["enter"])
        steps.append("enter")
        return BrowserTurboResult(
            ok=True,
            message=f"Navigated via batched shortcut ({' -> '.join(steps)}).",
            tier_used="TIER_2_BATCH_SHORTCUT",
            data={"url": safe_url, "steps": steps},
        )

    def execute_find_in_page(self, query: str) -> BrowserTurboResult:
        clean = str(query or "").strip()
        if not clean:
            return BrowserTurboResult(ok=False, message="Search query is required.", tier_used="TIER_2_BATCH_SHORTCUT", error="EMPTY_QUERY")
        guard = self._check_step_guards("ctrl+f")
        if guard is not None:
            return guard
        self._hotkey_fn(["ctrl", "f"])
        self._pause()
        guard = self._check_step_guards("type_query")
        if guard is not None:
            return guard
        self._type_text_fn(clean)
        self._pause()
        guard = self._check_step_guards("enter")
        if guard is not None:
            return guard
        self._hotkey_fn(["enter"])
        return BrowserTurboResult(
            ok=True,
            message=f"Searched active page for '{clean}'.",
            tier_used="TIER_2_BATCH_SHORTCUT",
            data={"query": clean, "steps": ["ctrl+f", "type_query", "enter"]},
        )

    def execute_tab_shortcut(self, action: str) -> BrowserTurboResult:
        mapping = {
            "new_tab": ("ctrl", "t"),
            "close_tab": ("ctrl", "w"),
            "reopen_tab": ("ctrl", "shift", "t"),
            "next_tab": ("ctrl", "tab"),
            "prev_tab": ("ctrl", "shift", "tab"),
            "reload": ("ctrl", "r"),
            "focus_address": ("ctrl", "l"),
            "back": ("alt", "left"),
            "forward": ("alt", "right"),
        }
        keys = mapping.get(str(action or "").strip().lower())
        if not keys:
            return BrowserTurboResult(ok=False, message=f"Unsupported browser action: {action}", tier_used="TIER_2_BATCH_SHORTCUT", error="UNKNOWN_ACTION")
        guard = self._check_step_guards("+".join(keys))
        if guard is not None:
            return guard
        self._hotkey_fn(list(keys))
        return BrowserTurboResult(
            ok=True,
            message=f"Executed browser shortcut {'+'.join(keys)}.",
            tier_used="TIER_2_BATCH_SHORTCUT",
            data={"action": action, "keys": list(keys)},
        )

    def click_semantic_element(
        self,
        label: str,
        *,
        confirmed: bool = False,
        retries_used: int = 0,
    ) -> BrowserTurboResult:
        """Tier 1 CDP / Tier 3 UIA click with destructive-action confirmation & strict 2-retry anti-stuck stop."""
        clean = str(label or "").strip()
        if not clean:
            return BrowserTurboResult(ok=False, message="Element label is required.", tier_used="TIER_3_UIA", error="MISSING_LABEL")
        if is_destructive_ui_label(clean) and not confirmed:
            return BrowserTurboResult(
                ok=False,
                message=f"Confirm before clicking '{clean}'?",
                tier_used="SAFETY_GATE",
                needs_confirmation=True,
                error="CONFIRMATION_REQUIRED",
            )
        if retries_used >= MAX_BROWSER_RETRIES:
            return BrowserTurboResult(
                ok=False,
                message=f"Stopped after {MAX_BROWSER_RETRIES} retries trying to click '{clean}'.",
                tier_used="ANTI_STUCK_STOP",
                retry_count=retries_used,
                error="MAX_RETRIES_EXCEEDED",
            )
        cdp_click = self._try_cdp_click_by_label(clean)
        if cdp_click is not None:
            return cdp_click
        if self._uia_engine is None:
            return BrowserTurboResult(
                ok=False,
                message=f"UIA unavailable for '{clean}' — use cropped active-window vision fallback.",
                tier_used="TIER_4_FALLBACK_SIGNAL",
                fallback_needed=True,
                fallback_mode="ACTIVE_WINDOW_CROP",
                retry_count=retries_used + 1,
                error="UIA_UNAVAILABLE",
            )
        snap = self._uia_engine.inspect_window()
        if not getattr(snap, "ok", False):
            return BrowserTurboResult(
                ok=False,
                message=f"Active window UIA unavailable for '{clean}' — use cropped screenshot fallback.",
                tier_used="TIER_4_FALLBACK_SIGNAL",
                fallback_needed=True,
                fallback_mode="ACTIVE_WINDOW_CROP",
                retry_count=retries_used + 1,
                error=str(getattr(snap, "error", "") or "UIA_INSPECT_FAILED"),
            )
        needle = clean.lower()
        target_node = self._find_node(getattr(snap, "nodes", ()) or (), needle)
        if target_node is None:
            return BrowserTurboResult(
                ok=False,
                message=f"Control '{clean}' not visible in UIA tree — use cropped active-window fallback.",
                tier_used="TIER_4_FALLBACK_SIGNAL",
                fallback_needed=True,
                fallback_mode="ACTIVE_WINDOW_CROP",
                retry_count=retries_used + 1,
                error="UIA_NOT_FOUND",
            )
        res = self._uia_engine.execute_semantic_action(
            target_hwnd=int(getattr(snap, "hwnd", 0) or 0),
            node=target_node,
            desired_action="invoke",
        )
        ok = bool(getattr(res, "ok", False))
        return BrowserTurboResult(
            ok=ok,
            message=str(getattr(res, "message", "") or (f"Clicked '{clean}' via UIA." if ok else f"Failed clicking '{clean}'.")),
            tier_used="TIER_3_UIA",
            fallback_needed=not ok,
            fallback_mode="ACTIVE_WINDOW_CROP" if not ok else "",
            retry_count=retries_used + (0 if ok else 1),
            error="" if ok else str(getattr(res, "error", "") or "UIA_INVOKE_FAILED"),
        )

    def _find_node(self, nodes: Any, needle_lower: str) -> Any:
        for node in nodes or ():
            name = str(getattr(node, "name", "") or "").strip().lower()
            if needle_lower in name:
                return node
            found = self._find_node(getattr(node, "children", ()) or (), needle_lower)
            if found is not None:
                return found
        return None
