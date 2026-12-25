"""
JARVIS V7.5 ("Sky-Mode") Wave 4.5 — Skydive-Class Windows Shortcut Turbo,
Payload-Aware Dynamic Shortcut Risk Classifier, Procedural Skill Cache,
Pre-Filled Clear Guard, Zero-Lie Post-Action Verifier, and Race-Free
Human-Input Auto-Yield Monitor.

Key invariants:
- ZERO eager OS/third-party imports at module top-level (all Win32 ctypes/UIA
  imports are strictly lazy inside runtime methods).
- Reuses existing single `KillSwitchController` (WH_MOUSE_LL) and
  `GlobalHotkeyHub` (WH_KEYBOARD_LL) — ZERO duplicate OS hooks!
- Anti-self-yield lock: ignores events with `LLMHF_INJECTED (0x1)` /
  `LLKHF_INJECTED (0x10)`, while `is_synthetic_agent_input` is True, or within
  the `150ms` post-synthetic grace window.
- Payload-aware dynamic risk classification: NEVER blankets shortcuts as Tier A.
"""

from __future__ import annotations

from collections import OrderedDict
from dataclasses import dataclass, field
import hashlib
import logging
import math
import re
import threading
import time
from typing import Any, Callable, Dict, List, Optional, Protocol, Sequence, Tuple, runtime_checkable

from .pc_privacy_firewall import PcPrivacyFirewall


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.shortcut_turbo")

# Win32 low-level injected-event flags (matching pc_daemon/kill_switch.py)
LLKHF_INJECTED = 0x00000010
LLMHF_INJECTED = 0x00000001

KEYEVENTF_EXTENDEDKEY = 0x0001
KEYEVENTF_KEYUP = 0x0002
KEYEVENTF_SCANCODE = 0x0008

DEFAULT_SYNTHETIC_GRACE_MS = 150.0
DEFAULT_HUMAN_MOVE_THRESHOLD_PX = 35.0
DEFAULT_SKILL_CACHE_MAX = 30
MAX_SPECULATIVE_BATCH_SIZE = 4

TIER_A = "TIER_A"
TIER_B = "TIER_B"
TIER_C = "TIER_C"

WARM_YIELD_HUD_MESSAGE = (
    "Aap control le lijiye — jab ready hon resume kar dijiyega."
)


# Virtual-Key codes & hardware scan codes (extended flag marked explicitly)
_VK_MAP: Dict[str, Tuple[int, int, bool]] = {
    "ctrl": (0x11, 0x1D, False),
    "shift": (0x10, 0x2A, False),
    "alt": (0x12, 0x38, False),
    "win": (0x5B, 0x5B, True),
    "enter": (0x0D, 0x1C, False),
    "tab": (0x09, 0x0F, False),
    "esc": (0x1B, 0x01, False),
    "space": (0x20, 0x39, False),
    "backspace": (0x08, 0x0E, False),
    "delete": (0x2E, 0x53, True),
    "home": (0x24, 0x47, True),
    "end": (0x23, 0x4F, True),
    "left": (0x25, 0x4B, True),
    "up": (0x26, 0x48, True),
    "right": (0x27, 0x4D, True),
    "down": (0x28, 0x50, True),
    "prtscn": (0x2C, 0x37, True),
    "backtick": (0xC0, 0x29, False),
    "plus": (0xBB, 0x0D, False),
    "minus": (0xBD, 0x0C, False),
    "period": (0xBE, 0x34, False),
    "slash": (0xBF, 0x35, False),
    "f2": (0x71, 0x3C, False),
    "f4": (0x73, 0x3E, False),
    "f11": (0x7A, 0x57, False),
    "media_play_pause": (0xB3, 0x22, True),
    "media_next": (0xB0, 0x19, True),
    "media_prev": (0xB1, 0x10, True),
    "vol_up": (0xAF, 0x30, True),
    "vol_down": (0xAE, 0x2E, True),
    "vol_mute": (0xAD, 0x20, True),
}
for _ch in "abcdefghijklmnopqrstuvwxyz":
    _VK_MAP[_ch] = (ord(_ch.upper()), 0, False)
for _d in "0123456789":
    _VK_MAP[_d] = (ord(_d), 0, False)


@dataclass(frozen=True)
class ShortcutSpec:
    shortcut_id: str
    domain: str
    keys: Tuple[str, ...]
    base_tier: str  # TIER_A | TIER_B | TIER_C
    reversible: bool = False
    description: str = ""
    aliases: Tuple[str, ...] = ()
    apps: Tuple[str, ...] = ()  # empty => universal
    privacy_sensitive: bool = False


# Comprehensive 8-domain Windows 10/11 shortcut catalog
SHORTCUT_CATALOG: Dict[str, ShortcutSpec] = {
    # 1. Windows Shell & System
    "shell_explorer": ShortcutSpec("shell_explorer", "shell_system", ("win", "e"), TIER_A, False, "Open File Explorer", ("open explorer", "file explorer", "my computer")),
    "shell_desktop": ShortcutSpec("shell_desktop", "shell_system", ("win", "d"), TIER_A, False, "Show Desktop", ("show desktop", "minimize everything", "desktop dikhao")),
    "shell_search": ShortcutSpec("shell_search", "shell_system", ("win", "s"), TIER_A, False, "Open Windows Search", ("windows search", "search menu")),
    "shell_settings": ShortcutSpec("shell_settings", "shell_system", ("win", "i"), TIER_A, False, "Open Windows Settings", ("open settings", "windows settings", "settings kholo")),
    "shell_run": ShortcutSpec("shell_run", "shell_system", ("win", "r"), TIER_A, False, "Open Run Dialog", ("run dialog", "open run")),
    "shell_quick_settings": ShortcutSpec("shell_quick_settings", "shell_system", ("win", "a"), TIER_A, False, "Open Quick Settings", ("quick settings", "action center")),
    "shell_notifications": ShortcutSpec("shell_notifications", "shell_system", ("win", "n"), TIER_A, False, "Open Notifications", ("notifications", "notification center")),
    "shell_cast_audio": ShortcutSpec("shell_cast_audio", "shell_system", ("win", "k"), TIER_A, False, "Open Cast & Audio", ("cast menu", "bluetooth audio")),
    "shell_volume_mixer": ShortcutSpec("shell_volume_mixer", "shell_system", ("win", "ctrl", "v"), TIER_A, False, "Open Volume Mixer", ("volume mixer", "audio mixer")),
    "shell_project": ShortcutSpec("shell_project", "shell_system", ("win", "p"), TIER_A, False, "Display Project Menu", ("project display", "second screen mode")),
    "shell_clipboard_history": ShortcutSpec("shell_clipboard_history", "shell_system", ("win", "v"), TIER_A, False, "Clipboard History", ("clipboard history",)),
    "shell_emoji": ShortcutSpec("shell_emoji", "shell_system", ("win", "period"), TIER_A, False, "Emoji Picker", ("emoji picker",)),
    "shell_snip": ShortcutSpec("shell_snip", "shell_system", ("win", "shift", "s"), TIER_A, False, "Snipping Tool", ("screenshot snip", "snipping tool", "snip screen")),
    "shell_full_screenshot": ShortcutSpec("shell_full_screenshot", "shell_system", ("win", "prtscn"), TIER_A, False, "Full Screenshot", ("full screenshot", "take screenshot")),
    "shell_screen_record": ShortcutSpec("shell_screen_record", "shell_system", ("win", "alt", "r"), TIER_A, False, "Toggle Screen Recording", ("screen record", "record screen")),
    "shell_task_manager": ShortcutSpec("shell_task_manager", "shell_system", ("ctrl", "shift", "esc"), TIER_A, False, "Open Task Manager", ("task manager", "open task manager")),
    "shell_power_menu": ShortcutSpec("shell_power_menu", "shell_system", ("win", "x"), TIER_A, False, "Power User Menu", ("power user menu", "win x")),
    "shell_mic_mute": ShortcutSpec("shell_mic_mute", "shell_system", ("win", "alt", "k"), TIER_A, False, "Toggle Mic Mute", ("mute mic", "toggle mic")),
    "shell_lock_pc": ShortcutSpec("shell_lock_pc", "shell_system", ("win", "l"), TIER_C, False, "Lock PC", ("lock pc", "lock screen", "lock computer")),
    # 2. Window Management, Snap Layouts & Multi-Monitor
    "win_snap_left": ShortcutSpec("win_snap_left", "window_management", ("win", "left"), TIER_A, False, "Snap Window Left", ("snap left", "left half")),
    "win_snap_right": ShortcutSpec("win_snap_right", "window_management", ("win", "right"), TIER_A, False, "Snap Window Right", ("snap right", "right half")),
    "win_snap_top": ShortcutSpec("win_snap_top", "window_management", ("win", "alt", "up"), TIER_A, False, "Snap Window Top", ("snap top",)),
    "win_snap_bottom": ShortcutSpec("win_snap_bottom", "window_management", ("win", "alt", "down"), TIER_A, False, "Snap Window Bottom", ("snap bottom",)),
    "win_snap_picker": ShortcutSpec("win_snap_picker", "window_management", ("win", "z"), TIER_A, False, "Snap Layout Picker", ("snap layouts", "layout picker")),
    "win_maximize": ShortcutSpec("win_maximize", "window_management", ("win", "up"), TIER_A, False, "Maximize Window", ("maximize", "maximize window")),
    "win_minimize": ShortcutSpec("win_minimize", "window_management", ("win", "down"), TIER_A, False, "Minimize/Restore Window", ("minimize", "minimize window")),
    "win_minimize_others": ShortcutSpec("win_minimize_others", "window_management", ("win", "home"), TIER_A, False, "Minimize Other Windows", ("minimize others",)),
    "win_minimize_all": ShortcutSpec("win_minimize_all", "window_management", ("win", "m"), TIER_A, False, "Minimize All Windows", ("minimize all",)),
    "win_restore_all": ShortcutSpec("win_restore_all", "window_management", ("win", "shift", "m"), TIER_A, False, "Restore All Windows", ("restore all windows",)),
    "win_move_monitor_left": ShortcutSpec("win_move_monitor_left", "window_management", ("win", "shift", "left"), TIER_A, False, "Move Window Left Monitor", ("move left monitor",)),
    "win_move_monitor_right": ShortcutSpec("win_move_monitor_right", "window_management", ("win", "shift", "right"), TIER_A, False, "Move Window Right Monitor", ("move right monitor",)),
    "win_switch_app": ShortcutSpec("win_switch_app", "window_management", ("alt", "tab"), TIER_A, False, "Switch App", ("switch app", "alt tab", "next window")),
    "win_task_view": ShortcutSpec("win_task_view", "window_management", ("win", "tab"), TIER_A, False, "Task View", ("task view", "all windows")),
    "win_close": ShortcutSpec("win_close", "window_management", ("alt", "f4"), TIER_B, False, "Close Active Window", ("close window", "alt f4")),
    # 3. Virtual Desktops
    "vdesk_new": ShortcutSpec("vdesk_new", "virtual_desktops", ("win", "ctrl", "d"), TIER_A, False, "New Virtual Desktop", ("new desktop", "create virtual desktop")),
    "vdesk_next": ShortcutSpec("vdesk_next", "virtual_desktops", ("win", "ctrl", "right"), TIER_A, False, "Next Virtual Desktop", ("next desktop",)),
    "vdesk_prev": ShortcutSpec("vdesk_prev", "virtual_desktops", ("win", "ctrl", "left"), TIER_A, False, "Previous Virtual Desktop", ("previous desktop", "prev desktop")),
    "vdesk_close": ShortcutSpec("vdesk_close", "virtual_desktops", ("win", "ctrl", "f4"), TIER_B, False, "Close Virtual Desktop", ("close desktop",)),
    # 4. Chromium Browsers (Chrome, Brave, Edge)
    "browser_new_tab": ShortcutSpec("browser_new_tab", "chromium_browser", ("ctrl", "t"), TIER_A, False, "New Browser Tab", ("new tab", "tab kholo"), ("chrome", "brave", "edge")),
    "browser_close_tab": ShortcutSpec("browser_close_tab", "chromium_browser", ("ctrl", "w"), TIER_A, False, "Close Tab", ("close tab", "tab band karo"), ("chrome", "brave", "edge")),
    "browser_reopen_tab": ShortcutSpec("browser_reopen_tab", "chromium_browser", ("ctrl", "shift", "t"), TIER_A, False, "Reopen Closed Tab", ("reopen tab", "restore tab"), ("chrome", "brave", "edge")),
    "browser_next_tab": ShortcutSpec("browser_next_tab", "chromium_browser", ("ctrl", "tab"), TIER_A, False, "Next Tab", ("next tab", "agla tab"), ("chrome", "brave", "edge")),
    "browser_prev_tab": ShortcutSpec("browser_prev_tab", "chromium_browser", ("ctrl", "shift", "tab"), TIER_A, False, "Previous Tab", ("prev tab", "previous tab", "pichla tab"), ("chrome", "brave", "edge")),
    "browser_address_bar": ShortcutSpec("browser_address_bar", "chromium_browser", ("ctrl", "l"), TIER_A, False, "Focus Address Bar", ("address bar", "url bar"), ("chrome", "brave", "edge")),
    "browser_reload": ShortcutSpec("browser_reload", "chromium_browser", ("ctrl", "r"), TIER_A, False, "Reload Page", ("reload", "refresh page"), ("chrome", "brave", "edge")),
    "browser_hard_reload": ShortcutSpec("browser_hard_reload", "chromium_browser", ("ctrl", "shift", "r"), TIER_A, False, "Hard Reload", ("hard reload", "hard refresh"), ("chrome", "brave", "edge")),
    "browser_back": ShortcutSpec("browser_back", "chromium_browser", ("alt", "left"), TIER_A, False, "Browser Back", ("go back", "page back"), ("chrome", "brave", "edge")),
    "browser_forward": ShortcutSpec("browser_forward", "chromium_browser", ("alt", "right"), TIER_A, False, "Browser Forward", ("go forward", "page forward"), ("chrome", "brave", "edge")),
    "browser_find": ShortcutSpec("browser_find", "chromium_browser", ("ctrl", "f"), TIER_A, False, "Find in Page", ("find in page",), ("chrome", "brave", "edge")),
    "browser_history": ShortcutSpec("browser_history", "chromium_browser", ("ctrl", "h"), TIER_A, False, "Browser History", ("history", "open history"), ("chrome", "brave", "edge")),
    "browser_downloads": ShortcutSpec("browser_downloads", "chromium_browser", ("ctrl", "j"), TIER_A, False, "Browser Downloads", ("downloads", "open downloads"), ("chrome", "brave", "edge")),
    "browser_bookmark": ShortcutSpec("browser_bookmark", "chromium_browser", ("ctrl", "d"), TIER_A, False, "Bookmark Page", ("bookmark",), ("chrome", "brave", "edge")),
    "browser_zoom_in": ShortcutSpec("browser_zoom_in", "chromium_browser", ("ctrl", "plus"), TIER_A, False, "Zoom In", ("zoom in",), ("chrome", "brave", "edge")),
    "browser_zoom_out": ShortcutSpec("browser_zoom_out", "chromium_browser", ("ctrl", "minus"), TIER_A, False, "Zoom Out", ("zoom out",), ("chrome", "brave", "edge")),
    "browser_zoom_reset": ShortcutSpec("browser_zoom_reset", "chromium_browser", ("ctrl", "0"), TIER_A, False, "Reset Zoom", ("reset zoom",), ("chrome", "brave", "edge")),
    "browser_fullscreen": ShortcutSpec("browser_fullscreen", "chromium_browser", ("f11",), TIER_A, False, "Toggle Fullscreen", ("fullscreen", "full screen"), ("chrome", "brave", "edge")),
    "browser_new_window": ShortcutSpec("browser_new_window", "chromium_browser", ("ctrl", "n"), TIER_A, False, "New Browser Window", ("new window",), ("chrome", "brave", "edge")),
    "browser_incognito": ShortcutSpec("browser_incognito", "chromium_browser", ("ctrl", "shift", "n"), TIER_A, False, "New Incognito Window", ("incognito", "private window"), ("chrome", "brave", "edge"), privacy_sensitive=True),
    # 5. File Explorer
    "explorer_new_folder": ShortcutSpec("explorer_new_folder", "file_explorer", ("ctrl", "shift", "n"), TIER_B, True, "New Folder", ("new folder",), ("explorer",)),
    "explorer_new_tab": ShortcutSpec("explorer_new_tab", "file_explorer", ("ctrl", "t"), TIER_A, False, "New Explorer Tab", ("new explorer tab",), ("explorer",)),
    "explorer_rename": ShortcutSpec("explorer_rename", "file_explorer", ("f2",), TIER_B, True, "Rename Selected Item", ("rename", "rename file"), ("explorer",)),
    "explorer_address_bar": ShortcutSpec("explorer_address_bar", "file_explorer", ("alt", "d"), TIER_A, False, "Explorer Address Bar", ("explorer path",), ("explorer",)),
    "explorer_search": ShortcutSpec("explorer_search", "file_explorer", ("ctrl", "f"), TIER_A, False, "Search Explorer", ("search folder",), ("explorer",)),
    "explorer_up": ShortcutSpec("explorer_up", "file_explorer", ("alt", "up"), TIER_A, False, "Go Up One Folder", ("parent folder", "folder up"), ("explorer",)),
    "explorer_properties": ShortcutSpec("explorer_properties", "file_explorer", ("alt", "enter"), TIER_A, False, "Item Properties", ("properties",), ("explorer",)),
    "explorer_delete": ShortcutSpec("explorer_delete", "file_explorer", ("delete",), TIER_C, False, "Delete Item", ("delete item", "delete file")),
    "explorer_perm_delete": ShortcutSpec("explorer_perm_delete", "file_explorer", ("shift", "delete"), TIER_C, False, "Permanent Delete", ("permanent delete", "shift delete")),
    # 6. Universal Editing & Text Manipulation
    "edit_select_all": ShortcutSpec("edit_select_all", "universal_editing", ("ctrl", "a"), TIER_A, False, "Select All", ("select all",)),
    "edit_copy": ShortcutSpec("edit_copy", "universal_editing", ("ctrl", "c"), TIER_A, False, "Copy", ("copy",)),
    "edit_cut": ShortcutSpec("edit_cut", "universal_editing", ("ctrl", "x"), TIER_B, True, "Cut", ("cut",)),
    "edit_paste": ShortcutSpec("edit_paste", "universal_editing", ("ctrl", "v"), TIER_B, True, "Paste", ("paste",)),
    "edit_paste_plain": ShortcutSpec("edit_paste_plain", "universal_editing", ("ctrl", "shift", "v"), TIER_B, True, "Paste Plain Text", ("plain paste", "paste without formatting")),
    "edit_undo": ShortcutSpec("edit_undo", "universal_editing", ("ctrl", "z"), TIER_A, False, "Undo", ("undo",)),
    "edit_redo": ShortcutSpec("edit_redo", "universal_editing", ("ctrl", "y"), TIER_A, False, "Redo", ("redo",)),
    "edit_save": ShortcutSpec("edit_save", "universal_editing", ("ctrl", "s"), TIER_B, True, "Save", ("save", "save file")),
    "edit_save_as": ShortcutSpec("edit_save_as", "universal_editing", ("ctrl", "shift", "s"), TIER_B, True, "Save As", ("save as",)),
    "edit_find": ShortcutSpec("edit_find", "universal_editing", ("ctrl", "f"), TIER_A, False, "Find", ("find",)),
    "edit_replace": ShortcutSpec("edit_replace", "universal_editing", ("ctrl", "h"), TIER_B, True, "Find & Replace", ("find and replace", "replace text")),
    "edit_print": ShortcutSpec("edit_print", "universal_editing", ("ctrl", "p"), TIER_C, False, "Print", ("print",)),
    "edit_word_left": ShortcutSpec("edit_word_left", "universal_editing", ("ctrl", "left"), TIER_A, False, "Previous Word"),
    "edit_word_right": ShortcutSpec("edit_word_right", "universal_editing", ("ctrl", "right"), TIER_A, False, "Next Word"),
    "edit_line_start": ShortcutSpec("edit_line_start", "universal_editing", ("home",), TIER_A, False, "Line Start"),
    "edit_line_end": ShortcutSpec("edit_line_end", "universal_editing", ("end",), TIER_A, False, "Line End"),
    "edit_clear_field": ShortcutSpec("edit_clear_field", "universal_editing", ("ctrl", "a", "backspace"), TIER_B, True, "Clear Field", ("clear field", "clear input")),
    "msg_ctrl_enter": ShortcutSpec("msg_ctrl_enter", "universal_editing", ("ctrl", "enter"), TIER_C, False, "Send / Submit", ("send message", "ctrl enter")),
    # 7. VS Code / Terminal
    "code_quick_open": ShortcutSpec("code_quick_open", "vscode_terminal", ("ctrl", "p"), TIER_A, False, "Quick Open File", ("quick open",), ("code", "vscode")),
    "code_command_palette": ShortcutSpec("code_command_palette", "vscode_terminal", ("ctrl", "shift", "p"), TIER_A, False, "Command Palette", ("command palette",), ("code", "vscode")),
    "code_toggle_terminal": ShortcutSpec("code_toggle_terminal", "vscode_terminal", ("ctrl", "backtick"), TIER_A, False, "Toggle Terminal", ("toggle terminal", "open terminal"), ("code", "vscode")),
    "code_toggle_sidebar": ShortcutSpec("code_toggle_sidebar", "vscode_terminal", ("ctrl", "b"), TIER_A, False, "Toggle Sidebar", ("toggle sidebar",), ("code", "vscode")),
    "code_global_search": ShortcutSpec("code_global_search", "vscode_terminal", ("ctrl", "shift", "f"), TIER_A, False, "Global Search", ("global search",), ("code", "vscode")),
    "code_comment": ShortcutSpec("code_comment", "vscode_terminal", ("ctrl", "slash"), TIER_B, True, "Toggle Comment", ("toggle comment",), ("code", "vscode")),
    "code_move_line_up": ShortcutSpec("code_move_line_up", "vscode_terminal", ("alt", "up"), TIER_B, True, "Move Line Up", (), ("code", "vscode")),
    "code_move_line_down": ShortcutSpec("code_move_line_down", "vscode_terminal", ("alt", "down"), TIER_B, True, "Move Line Down", (), ("code", "vscode")),
    "term_copy": ShortcutSpec("term_copy", "vscode_terminal", ("ctrl", "shift", "c"), TIER_A, False, "Terminal Copy", (), ("terminal", "wt", "powershell", "cmd")),
    "term_paste": ShortcutSpec("term_paste", "vscode_terminal", ("ctrl", "shift", "v"), TIER_C, False, "Terminal Paste", (), ("terminal", "wt", "powershell", "cmd")),
    # 8. Hardware Media Keys
    "media_play_pause": ShortcutSpec("media_play_pause", "mouse_media", ("media_play_pause",), TIER_A, False, "Play / Pause Media", ("play pause media", "toggle playback")),
    "media_next": ShortcutSpec("media_next", "mouse_media", ("media_next",), TIER_A, False, "Next Track", ("next track",)),
    "media_prev": ShortcutSpec("media_prev", "mouse_media", ("media_prev",), TIER_A, False, "Previous Track", ("prev track", "previous track")),
    "media_vol_up": ShortcutSpec("media_vol_up", "mouse_media", ("vol_up",), TIER_A, False, "Volume Up", ("volume up", "awaaz badhao")),
    "media_vol_down": ShortcutSpec("media_vol_down", "mouse_media", ("vol_down",), TIER_A, False, "Volume Down", ("volume down", "awaaz kam karo")),
    "media_vol_mute": ShortcutSpec("media_vol_mute", "mouse_media", ("vol_mute",), TIER_A, False, "Mute Audio", ("mute audio", "mute volume")),
}

# Dynamic taskbar Win+1..9 and browser tab Ctrl+1..9
for _n in range(1, 10):
    SHORTCUT_CATALOG[f"shell_taskbar_{_n}"] = ShortcutSpec(
        f"shell_taskbar_{_n}", "shell_system", ("win", str(_n)), TIER_A, False, f"Switch Taskbar App {_n}"
    )
    SHORTCUT_CATALOG[f"browser_tab_{_n}"] = ShortcutSpec(
        f"browser_tab_{_n}", "chromium_browser", ("ctrl", str(_n)), TIER_A, False, f"Switch to Tab {_n}", apps=("chrome", "brave", "edge")
    )

_SENSITIVE_MESSAGING_APPS_RE = re.compile(
    r"\b(?:mail|outlook|gmail|thunderbird|whatsapp|telegram|discord|slack|teams)\b",
    re.IGNORECASE,
)
_TERMINAL_APPS_RE = re.compile(
    r"\b(?:powershell|pwsh|cmd\.exe|command\s+prompt|windows\s+terminal|wt\.exe|bash|wsl|terminal)\b",
    re.IGNORECASE,
)
_UNSAVED_TITLE_RE = re.compile(r"(?:\*|unsaved|untitled|editing)", re.IGNORECASE)


def normalize_combo(raw: str | Sequence[str]) -> Tuple[str, ...]:
    if isinstance(raw, (list, tuple)):
        parts = [str(x).strip().lower() for x in raw if str(x).strip()]
    else:
        text = str(raw or "").strip().lower()
        text = text.replace("control", "ctrl").replace("windows", "win").replace("super", "win")
        text = text.replace("`", "backtick").replace(".", "period").replace("/", "slash")
        text = text.replace("del", "delete").replace("return", "enter")
        text = text.replace("escape", "esc").replace(" ", "")
        parts = [p for p in re.split(r"[+,]", text) if p]
    return tuple(parts)


def resolve_shortcut_spec(
    shortcut_or_intent: str,
    *,
    process_name: str = "",
    window_title: str = "",
) -> Optional[ShortcutSpec]:
    raw = str(shortcut_or_intent or "").strip()
    if not raw:
        return None
    low = raw.lower()
    if low in SHORTCUT_CATALOG:
        return SHORTCUT_CATALOG[low]

    app_ctx = f"{process_name} {window_title}".lower()
    norm_keys = normalize_combo(raw)

    # Exact key-combo match preferring app-specific specs
    combo_matches = [s for s in SHORTCUT_CATALOG.values() if s.keys == norm_keys]
    if combo_matches:
        for spec in combo_matches:
            if spec.apps and any(a in app_ctx for a in spec.apps):
                return spec
        # Prefer universal spec if no app match
        for spec in combo_matches:
            if not spec.apps:
                return spec
        return combo_matches[0]

    # Natural alias match
    for spec in SHORTCUT_CATALOG.values():
        if spec.apps and not any(a in app_ctx for a in spec.apps):
            continue
        if any(alias in low for alias in spec.aliases):
            return spec
    for spec in SHORTCUT_CATALOG.values():
        if any(alias in low for alias in spec.aliases):
            return spec
    return None


def classify_shortcut_risk(
    shortcut_or_action: str,
    arguments: Optional[Dict[str, Any]] = None,
    *,
    window_title: str = "",
    process_name: str = "",
    plan_tainted_by_injection: bool = False,
) -> Tuple[str, bool, List[str], Optional[ShortcutSpec]]:
    """
    Payload-aware dynamic risk classification for `sky_execute_shortcut` and
    `sky_mouse_keyboard_act` (NEVER blankets shortcuts as Tier A!).
    Returns `(tier, reversible, reasons, resolved_spec)`.
    """
    args = dict(arguments or {})
    raw_shortcut = str(
        args.get("shortcut")
        or args.get("keys")
        or args.get("combo")
        or args.get("intent")
        or args.get("action")
        or shortcut_or_action
        or ""
    ).strip()
    app_ctx = f"{process_name} {window_title}".strip()
    spec = resolve_shortcut_spec(raw_shortcut, process_name=process_name, window_title=window_title)
    norm_keys = spec.keys if spec is not None else normalize_combo(raw_shortcut)
    reasons: List[str] = []

    if spec is None:
        # Check harmless mouse/scroll/media ops before failing closed to TIER_C
        op = str(args.get("op") or args.get("action") or "").strip().lower()
        if op in ("mouse_move", "mouse_scroll", "scroll", "scroll_vertical", "scroll_horizontal", "move"):
            return (TIER_A, False, [f"harmless_mouse_op:{op}"], None)
        if op in ("left_click", "click", "double_click", "right_click", "middle_click", "mouse_drag", "drag"):
            if plan_tainted_by_injection:
                return (TIER_C, False, ["tainted_pointer_action"], None)
            if _SENSITIVE_MESSAGING_APPS_RE.search(app_ctx) or _TERMINAL_APPS_RE.search(app_ctx):
                return (TIER_C, False, ["sensitive_app_pointer_action"], None)
            return (TIER_A, False, [f"pointer_op:{op}"], None)
        if op in ("type_text", "type"):
            if plan_tainted_by_injection or _TERMINAL_APPS_RE.search(app_ctx) or _SENSITIVE_MESSAGING_APPS_RE.search(app_ctx):
                return (TIER_C, False, ["sensitive_or_tainted_type_text"], None)
            return (TIER_B, True, ["reversible_type_text"], None)
        return (TIER_C, False, [f"unknown_shortcut_fail_closed:{raw_shortcut or '<empty>'}"], None)

    tier = spec.base_tier
    reversible = spec.reversible
    reasons.append(f"shortcut_base:{spec.shortcut_id}:{tier}")

    # Strict payload-aware escalations
    if norm_keys in (("shift", "delete"), ("delete",), ("win", "l")):
        tier = TIER_C
        reversible = False
        reasons.append("destructive_or_lock_shortcut")
    if norm_keys == ("ctrl", "enter") and _SENSITIVE_MESSAGING_APPS_RE.search(app_ctx):
        tier = TIER_C
        reversible = False
        reasons.append("messaging_send_shortcut")
    if norm_keys == ("alt", "f4") and (
        bool(args.get("unsaved", False)) or bool(_UNSAVED_TITLE_RE.search(window_title))
    ):
        tier = TIER_C
        reversible = False
        reasons.append("close_unsaved_document")
    if _TERMINAL_APPS_RE.search(app_ctx) and norm_keys in (("ctrl", "v"), ("ctrl", "shift", "v"), ("enter",), ("ctrl", "c")):
        if norm_keys != ("ctrl", "c"):
            tier = TIER_C
            reversible = False
            reasons.append("terminal_mutating_shortcut")
    if plan_tainted_by_injection:
        tier = TIER_C
        reversible = False
        reasons.append("plan_tainted_shortcut_escalation")

    return (tier, reversible, reasons, spec)


@runtime_checkable
class KeyboardMouseInputBackend(Protocol):
    """Injectable input backend enabling deterministic zero-OS CI testing."""

    def send_shortcut_keys(self, keys: Sequence[str]) -> Dict[str, Any]:
        ...

    def send_mouse_action(self, op: str, **kwargs: Any) -> Dict[str, Any]:
        ...

    def send_text(self, text: str, *, clear_first: bool = True) -> Dict[str, Any]:
        ...


class DefaultWin32InputBackend:
    """
    Real Windows 10/11 `SendInput` backend using hardware scan codes &
    `KEYEVENTF_EXTENDEDKEY` flags for Win/Arrow/Media keys.
    All `ctypes` imports stay strictly lazy inside methods.
    """

    def _is_windows(self) -> bool:
        import sys
        return sys.platform == "win32"

    def send_shortcut_keys(self, keys: Sequence[str]) -> Dict[str, Any]:
        norm = [str(k).strip().lower() for k in keys if str(k).strip()]
        if not norm:
            return {"ok": False, "error": "EMPTY_KEYS"}
        flags_used: List[Dict[str, Any]] = []
        for k in norm:
            vk, sc, ext = _VK_MAP.get(k, (0, 0, False))
            flags_used.append({
                "key": k,
                "vk": vk,
                "scanCode": sc,
                "extended": ext,
                "flags": (KEYEVENTF_SCANCODE if sc else 0) | (KEYEVENTF_EXTENDEDKEY if ext else 0),
            })
        if not self._is_windows():
            return {"ok": True, "dryRun": True, "keys": norm, "keyEvents": flags_used}
        try:
            import ctypes
            user32 = ctypes.windll.user32
            for ev in flags_used:
                sc = ev["scanCode"] or int(user32.MapVirtualKeyW(ev["vk"], 0))
                dw = ev["flags"]
                user32.keybd_event(ev["vk"], sc, dw, 0)
            for ev in reversed(flags_used):
                sc = ev["scanCode"] or int(user32.MapVirtualKeyW(ev["vk"], 0))
                dw = ev["flags"] | KEYEVENTF_KEYUP
                user32.keybd_event(ev["vk"], sc, dw, 0)
            return {"ok": True, "keys": norm, "keyEvents": flags_used}
        except Exception as exc:
            return {"ok": False, "error": str(exc)}

    def send_mouse_action(self, op: str, **kwargs: Any) -> Dict[str, Any]:
        op_l = str(op or "").strip().lower()
        if not self._is_windows():
            return {"ok": True, "dryRun": True, "op": op_l, "args": dict(kwargs)}
        try:
            from .desktop_guards import (
                MOUSEEVENTF_HWHEEL,
                MOUSEEVENTF_LEFTDOWN,
                MOUSEEVENTF_LEFTUP,
                MOUSEEVENTF_MIDDLEDOWN,
                MOUSEEVENTF_MIDDLEUP,
                MOUSEEVENTF_RIGHTDOWN,
                MOUSEEVENTF_RIGHTUP,
                MOUSEEVENTF_WHEEL,
                send_input_mouse_virtual,
            )

            x = int(kwargs["x"]) if "x" in kwargs else None
            y = int(kwargs["y"]) if "y" in kwargs else None
            if op_l in ("mouse_move", "move"):
                return send_input_mouse_virtual(x or 0, y or 0, button_flags=())
            if op_l in ("left_click", "click"):
                return send_input_mouse_virtual(x, y, button_flags=(MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP))
            if op_l == "double_click":
                return send_input_mouse_virtual(
                    x, y, button_flags=(MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP, MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP)
                )
            if op_l == "right_click":
                return send_input_mouse_virtual(x, y, button_flags=(MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP))
            if op_l == "middle_click":
                return send_input_mouse_virtual(x, y, button_flags=(MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP))
            if op_l in ("mouse_scroll", "scroll", "scroll_vertical"):
                return send_input_mouse_virtual(None, None, button_flags=(MOUSEEVENTF_WHEEL,), mouse_data=int(kwargs.get("dy", -120)))
            if op_l == "scroll_horizontal":
                return send_input_mouse_virtual(None, None, button_flags=(MOUSEEVENTF_HWHEEL,), mouse_data=int(kwargs.get("dx", 120)))
            if op_l in ("mouse_drag", "drag"):
                r1 = send_input_mouse_virtual(int(kwargs.get("x1", 0)), int(kwargs.get("y1", 0)), button_flags=(MOUSEEVENTF_LEFTDOWN,))
                if not r1.get("ok"):
                    return r1
                return send_input_mouse_virtual(int(kwargs.get("x2", 0)), int(kwargs.get("y2", 0)), button_flags=(MOUSEEVENTF_LEFTUP,))
            return {"ok": False, "error": f"UNSUPPORTED_MOUSE_OP:{op_l}"}
        except Exception as exc:
            return {"ok": False, "error": str(exc)}

    def send_text(self, text: str, *, clear_first: bool = True) -> Dict[str, Any]:
        if clear_first:
            self.send_shortcut_keys(("ctrl", "a", "backspace"))
        if not self._is_windows():
            return {"ok": True, "dryRun": True, "length": len(text), "clearedFirst": clear_first}
        try:
            import ctypes
            user32 = ctypes.windll.user32
            for ch in str(text):
                code = ord(ch)
                user32.keybd_event(0, code, 0x0004, 0)
                user32.keybd_event(0, code, 0x0004 | KEYEVENTF_KEYUP, 0)
            return {"ok": True, "length": len(text), "clearedFirst": clear_first}
        except Exception as exc:
            return {"ok": False, "error": str(exc)}


@dataclass
class ProceduralSkillEntry:
    skill_key: str
    app_hint: str
    steps: List[Dict[str, Any]]
    hit_count: int = 0
    updated_at_ms: int = 0


class PcProceduralSkillCache:
    """
    Privacy-scrubbed bounded LRU cache (max 30) of verified abstract shortcut/UIA
    workflows. Auto-invalidated on verification miss; zero secrets stored.
    """

    def __init__(
        self,
        *,
        max_entries: int = DEFAULT_SKILL_CACHE_MAX,
        firewall: Optional[PcPrivacyFirewall] = None,
    ) -> None:
        self.max_entries = max(1, int(max_entries))
        self.firewall = firewall or PcPrivacyFirewall()
        self._lock = threading.RLock()
        self._entries: "OrderedDict[str, ProceduralSkillEntry]" = OrderedDict()
        self._hits: int = 0

    def _make_key(self, goal: str, app_hint: str = "") -> str:
        norm = re.sub(r"\s+", " ", f"{app_hint.strip().lower()}::{goal.strip().lower()}").strip()
        return hashlib.sha256(norm.encode("utf-8")).hexdigest()[:16]

    def put_verified(self, goal: str, steps: Sequence[Dict[str, Any]], app_hint: str = "") -> None:
        if not goal.strip() or not steps:
            return
        safe_steps: List[Dict[str, Any]] = []
        for s in steps:
            if not isinstance(s, dict):
                continue
            action = str(s.get("action") or "").strip()
            if not action:
                continue
            # Keep only abstract action + safe non-secret keys
            raw_args = s.get("arguments") if isinstance(s.get("arguments"), dict) else {}
            safe_args: Dict[str, Any] = {}
            for k in ("shortcut", "op", "intent", "direction", "browser"):
                if k in raw_args:
                    safe_args[k] = self.firewall.scrub_text(str(raw_args[k])).sanitized_text
            safe_steps.append({"action": action, "arguments": safe_args})
        if not safe_steps:
            return
        key = self._make_key(goal, app_hint)
        with self._lock:
            self._entries[key] = ProceduralSkillEntry(
                skill_key=key,
                app_hint=app_hint.strip().lower(),
                steps=safe_steps,
                hit_count=0,
                updated_at_ms=int(time.time() * 1000),
            )
            self._entries.move_to_end(key)
            while len(self._entries) > self.max_entries:
                self._entries.popitem(last=False)

    def lookup(self, goal: str, app_hint: str = "") -> Optional[List[Dict[str, Any]]]:
        key = self._make_key(goal, app_hint)
        with self._lock:
            entry = self._entries.get(key)
            if entry is None:
                return None
            entry.hit_count += 1
            self._hits += 1
            self._entries.move_to_end(key)
            return [dict(step, arguments=dict(step.get("arguments") or {})) for step in entry.steps]

    def invalidate(self, goal: str, app_hint: str = "") -> bool:
        key = self._make_key(goal, app_hint)
        with self._lock:
            return self._entries.pop(key, None) is not None

    def size(self) -> int:
        with self._lock:
            return len(self._entries)

    def hits(self) -> int:
        with self._lock:
            return self._hits


class HumanInputYieldMonitor:
    """
    Race-free Skydive-class Human-Input Auto-Yield Monitor.
    Reuses existing single `KillSwitchController` (WH_MOUSE_LL) and
    `GlobalHotkeyHub` (WH_KEYBOARD_LL) with ZERO duplicate OS hooks!
    """

    def __init__(
        self,
        *,
        move_threshold_px: float = DEFAULT_HUMAN_MOVE_THRESHOLD_PX,
        synthetic_grace_ms: float = DEFAULT_SYNTHETIC_GRACE_MS,
        clock_ms: Optional[Callable[[], float]] = None,
        on_yield_hud: Optional[Callable[[str, bool], None]] = None,
    ) -> None:
        self.move_threshold_px = float(move_threshold_px)
        self.synthetic_grace_ms = float(synthetic_grace_ms)
        self._clock_ms = clock_ms or (lambda: time.monotonic() * 1000.0)
        self._on_yield_hud = on_yield_hud
        self._lock = threading.RLock()
        self.is_synthetic_agent_input: bool = False
        self.synthetic_input_grace_until_ms: float = 0.0
        self._agent_active: bool = False
        self._yielded: bool = False
        self._yield_reason: str = ""
        self._yield_message: str = ""
        self._anchor_mouse_xy: Optional[Tuple[float, float]] = None
        self._yields_count: int = 0
        self._resumes_count: int = 0
        self._yield_event = threading.Event()
        self._resume_callbacks: List[Callable[[], None]] = []

    def begin_agent_run(self) -> None:
        with self._lock:
            self._agent_active = True
            self._yielded = False
            self._yield_reason = ""
            self._anchor_mouse_xy = None
            self._yield_event.clear()

    def end_agent_run(self) -> None:
        with self._lock:
            self._agent_active = False
            self._anchor_mouse_xy = None

    def mark_synthetic_begin(self) -> None:
        with self._lock:
            self.is_synthetic_agent_input = True

    def mark_synthetic_end(self) -> None:
        with self._lock:
            self.is_synthetic_agent_input = False
            self.synthetic_input_grace_until_ms = self._clock_ms() + self.synthetic_grace_ms

    def is_in_synthetic_window(self) -> bool:
        with self._lock:
            if self.is_synthetic_agent_input:
                return True
            return self._clock_ms() < self.synthetic_input_grace_until_ms

    @property
    def is_yielded(self) -> bool:
        with self._lock:
            return self._yielded

    @property
    def yield_reason(self) -> str:
        with self._lock:
            return self._yield_reason

    @property
    def yield_message(self) -> str:
        with self._lock:
            return self._yield_message

    def stats(self) -> Dict[str, int]:
        with self._lock:
            return {
                "pc_human_input_yields": self._yields_count,
                "pc_human_input_resumes": self._resumes_count,
            }

    def add_resume_callback(self, cb: Callable[[], None]) -> None:
        with self._lock:
            if cb not in self._resume_callbacks:
                self._resume_callbacks.append(cb)

    def _trigger_yield_locked(self, reason: str) -> bool:
        if not self._agent_active or self._yielded:
            return False
        self._yielded = True
        self._yield_reason = reason
        self._yield_message = WARM_YIELD_HUD_MESSAGE
        self._yields_count += 1
        self._yield_event.set()
        cb = self._on_yield_hud
        if cb is not None:
            try:
                cb(WARM_YIELD_HUD_MESSAGE, True)
            except Exception:
                pass
        return True

    def on_mouse_event(self, x: float, y: float, *, flags: int = 0, injected: bool = False) -> bool:
        if injected or bool(flags & LLMHF_INJECTED):
            return False
        with self._lock:
            if self.is_synthetic_agent_input or self._clock_ms() < self.synthetic_input_grace_until_ms:
                return False
            if not self._agent_active or self._yielded:
                return False
            if self._anchor_mouse_xy is None:
                self._anchor_mouse_xy = (float(x), float(y))
                return False
            ax, ay = self._anchor_mouse_xy
            dist = math.hypot(float(x) - ax, float(y) - ay)
            if dist > self.move_threshold_px:
                return self._trigger_yield_locked(f"physical_mouse_move:{int(dist)}px")
            return False

    def on_keyboard_event(self, key: str, *, flags: int = 0, injected: bool = False) -> bool:
        if injected or bool(flags & LLKHF_INJECTED):
            return False
        norm_k = str(key or "").strip().lower()
        # Allow Esc double-tap abort to belong to GlobalHotkeyHub abort bus too
        if not norm_k:
            return False
        with self._lock:
            if self.is_synthetic_agent_input or self._clock_ms() < self.synthetic_input_grace_until_ms:
                return False
            if not self._agent_active or self._yielded:
                return False
            return self._trigger_yield_locked(f"physical_key_press:{norm_k}")

    def resume(self) -> Dict[str, Any]:
        with self._lock:
            was_yielded = self._yielded
            self._yielded = False
            self._yield_reason = ""
            self._yield_message = ""
            self._anchor_mouse_xy = None
            self._yield_event.clear()
            if was_yielded:
                self._resumes_count += 1
            cbs = list(self._resume_callbacks)
            hud_cb = self._on_yield_hud
        if was_yielded and hud_cb is not None:
            try:
                hud_cb("", False)
            except Exception:
                pass
        for cb in cbs:
            try:
                cb()
            except Exception:
                pass
        return {
            "ok": True,
            "resumed": was_yielded,
            "message": "Theek hai, main wahin se resume kar raha hoon." if was_yielded else "Abhi koi chain yielded nahi thi.",
        }

    def cancel_yield(self) -> None:
        with self._lock:
            self._yielded = False
            self._yield_reason = ""
            self._yield_message = ""
            self._agent_active = False
            self._yield_event.clear()
            hud_cb = self._on_yield_hud
        if hud_cb is not None:
            try:
                hud_cb("", False)
            except Exception:
                pass


class WindowsShortcutTurbo:
    """
    Unified Wave 4.5 Windows Shortcut & Mouse/Keyboard Turbo Engine.
    Combines:
    - 8-domain app-aware shortcut resolution & ScanCode/Extended SendInput
    - UIPI elevated-window guard (`ELEVATED_WINDOW_BLOCKED`)
    - Payload-aware dynamic Tier A/B/C risk checks
    - Pre-filled input clear (`clear_first=True`)
    - Zero-lie post-action state verification (`Shortcut -> UIA -> Vision SoM`)
    - Bounded procedural skill cache (max 30)
    - Race-free Human-Input Auto-Yield integration
    """

    def __init__(
        self,
        *,
        input_backend: Optional[KeyboardMouseInputBackend] = None,
        integrity_backend: Any = None,
        state_probe: Optional[Callable[[], Dict[str, Any]]] = None,
        uia_fallback: Optional[Callable[[str, Dict[str, Any]], Dict[str, Any]]] = None,
        vision_fallback: Optional[Callable[[str, Dict[str, Any]], Dict[str, Any]]] = None,
        firewall: Optional[PcPrivacyFirewall] = None,
        yield_monitor: Optional[HumanInputYieldMonitor] = None,
        skill_cache: Optional[PcProceduralSkillCache] = None,
    ) -> None:
        self.input_backend = input_backend or DefaultWin32InputBackend()
        self.integrity_backend = integrity_backend
        self._state_probe = state_probe
        self._uia_fallback = uia_fallback
        self._vision_fallback = vision_fallback
        self.firewall = firewall or PcPrivacyFirewall()
        self.yield_monitor = yield_monitor or HumanInputYieldMonitor()
        self.skill_cache = skill_cache or PcProceduralSkillCache(firewall=self.firewall)
        self._lock = threading.RLock()
        self._ready: bool = False
        self._pc_shortcuts_executed: int = 0
        self._pc_shortcut_risk_blocks: int = 0
        self._pc_speculative_batches_run: int = 0
        self._pc_speculative_steps_saved: int = 0
        self._pc_mouse_keyboard_actions: int = 0
        self._pc_post_action_verifications: int = 0
        self._pc_prefilled_clears: int = 0
        self._wave45_router_dispatches: int = 0

    def mark_ready(self, ready: bool = True) -> None:
        with self._lock:
            self._ready = bool(ready)

    def record_router_dispatch(self) -> None:
        with self._lock:
            self._wave45_router_dispatches += 1

    def record_speculative_batch(self, steps_in_batch: int) -> None:
        if steps_in_batch <= 1:
            return
        with self._lock:
            self._pc_speculative_batches_run += 1
            self._pc_speculative_steps_saved += int(steps_in_batch - 1)

    def _probe_state(self) -> Dict[str, Any]:
        if self._state_probe is not None:
            try:
                res = self._state_probe()
                if isinstance(res, dict):
                    return res
            except Exception:
                pass
        return {}

    def _check_elevated(self, hwnd: int = 0) -> bool:
        if self.integrity_backend is not None:
            try:
                fn = getattr(self.integrity_backend, "get_window_integrity", None) or getattr(
                    self.integrity_backend, "inspect_window", None
                )
                if fn is not None:
                    st = fn(int(hwnd or 0))
                    if bool(getattr(st, "is_elevated", False)):
                        return True
            except Exception:
                return True
        if hwnd:
            try:
                import sys

                if sys.platform == "win32":
                    from .desktop_guards import DesktopSecurityStateProbe, inspect_target_uipi

                    if DesktopSecurityStateProbe().probe().is_blocked:
                        return True
                    if not inspect_target_uipi(int(hwnd)).allowed:
                        return True
            except Exception:
                return True
        return False

    def _compute_fingerprint(self, state: Dict[str, Any]) -> str:
        parts = (
            str(state.get("hwnd") or ""),
            str(state.get("window_title") or state.get("title") or ""),
            str(state.get("focused_control") or ""),
            str(state.get("roi_hash") or ""),
            str(state.get("seq") or ""),
        )
        return "|".join(parts)

    def execute_shortcut(
        self,
        shortcut_or_intent: str,
        *,
        window_title: str = "",
        process_name: str = "",
        hwnd: int = 0,
        plan_tainted_by_injection: bool = False,
        max_allowed_tier: str = TIER_C,
        verify: bool = True,
        arguments: Optional[Dict[str, Any]] = None,
    ) -> Dict[str, Any]:
        if self._check_elevated(hwnd):
            return {"ok": False, "error": "ELEVATED_WINDOW_BLOCKED", "message": "Elevated admin window pe input block hai."}
        if self.yield_monitor.is_yielded:
            return {"ok": False, "error": "HUMAN_INPUT_YIELDED", "message": WARM_YIELD_HUD_MESSAGE}

        tier, reversible, reasons, spec = classify_shortcut_risk(
            shortcut_or_intent,
            arguments=arguments,
            window_title=window_title,
            process_name=process_name,
            plan_tainted_by_injection=plan_tainted_by_injection,
        )
        tier_rank = {TIER_A: 1, TIER_B: 2, TIER_C: 3}
        if tier == TIER_C and tier_rank.get(max_allowed_tier, 3) < 3:
            with self._lock:
                self._pc_shortcut_risk_blocks += 1
            return {"ok": False, "error": "TIER_C_BLOCKED", "tier": tier, "reasons": reasons}
        if spec is None:
            with self._lock:
                self._pc_shortcut_risk_blocks += 1
            return {"ok": False, "error": "UNKNOWN_SHORTCUT_BLOCKED", "tier": tier, "reasons": reasons}
        if spec.privacy_sensitive:
            with self._lock:
                self._pc_shortcut_risk_blocks += 1
            return {"ok": False, "error": "PRIVACY_FIREWALL_BLOCKED", "tier": TIER_C, "reasons": reasons + ["incognito_shortcut"]}

        before = self._probe_state() if verify else {}
        before_fp = self._compute_fingerprint(before) if verify else ""

        self.yield_monitor.mark_synthetic_begin()
        try:
            send_res = self.input_backend.send_shortcut_keys(spec.keys)
        finally:
            self.yield_monitor.mark_synthetic_end()

        if not send_res.get("ok"):
            return {"ok": False, "error": str(send_res.get("error") or "SEND_INPUT_FAILED"), "shortcut": spec.shortcut_id}

        with self._lock:
            self._pc_shortcuts_executed += 1

        verified = True
        escalation = "shortcut"
        if verify and self._state_probe is not None:
            after = self._probe_state()
            after_fp = self._compute_fingerprint(after)
            with self._lock:
                self._pc_post_action_verifications += 1
            if after_fp == before_fp:
                verified = False
                # Zero-lie escalation: Shortcut -> UIA -> Vision SoM (max 2 retries)
                if self._uia_fallback is not None:
                    uia_res = self._uia_fallback(spec.shortcut_id, dict(arguments or {}))
                    if isinstance(uia_res, dict) and uia_res.get("ok"):
                        verified = True
                        escalation = "uia_fallback"
                if not verified and self._vision_fallback is not None:
                    vis_res = self._vision_fallback(spec.shortcut_id, dict(arguments or {}))
                    if isinstance(vis_res, dict) and vis_res.get("ok"):
                        verified = True
                        escalation = "vision_som_fallback"
                if not verified:
                    return {
                        "ok": False,
                        "verified": False,
                        "error": "NO_STATE_CHANGE_VERIFIED",
                        "shortcut": spec.shortcut_id,
                        "tier": tier,
                        "keys": list(spec.keys),
                        "escalation": "exhausted",
                    }

        return {
            "ok": True,
            "verified": verified,
            "shortcut": spec.shortcut_id,
            "domain": spec.domain,
            "keys": list(spec.keys),
            "tier": tier,
            "reversible": reversible,
            "reasons": reasons,
            "escalation": escalation,
            "keyEvents": send_res.get("keyEvents", []),
        }

    def execute_mouse_keyboard(
        self,
        op: str,
        arguments: Optional[Dict[str, Any]] = None,
        *,
        window_title: str = "",
        process_name: str = "",
        hwnd: int = 0,
        plan_tainted_by_injection: bool = False,
        max_allowed_tier: str = TIER_C,
    ) -> Dict[str, Any]:
        if self._check_elevated(hwnd):
            return {"ok": False, "error": "ELEVATED_WINDOW_BLOCKED"}
        if self.yield_monitor.is_yielded:
            return {"ok": False, "error": "HUMAN_INPUT_YIELDED", "message": WARM_YIELD_HUD_MESSAGE}

        args = dict(arguments or {})
        op_l = str(op or args.get("op") or "").strip().lower()
        tier, reversible, reasons, _ = classify_shortcut_risk(
            op_l,
            arguments={**args, "op": op_l},
            window_title=window_title,
            process_name=process_name,
            plan_tainted_by_injection=plan_tainted_by_injection,
        )
        tier_rank = {TIER_A: 1, TIER_B: 2, TIER_C: 3}
        if tier_rank.get(tier, 3) > tier_rank.get(max_allowed_tier, 3):
            with self._lock:
                self._pc_shortcut_risk_blocks += 1
            return {"ok": False, "error": "RISK_TIER_BLOCKED", "tier": tier, "reasons": reasons}

        self.yield_monitor.mark_synthetic_begin()
        try:
            if op_l in ("type_text", "type"):
                clear_first = bool(args.get("clearFirst", args.get("clear_first", True)))
                if clear_first:
                    with self._lock:
                        self._pc_prefilled_clears += 1
                res = self.input_backend.send_text(str(args.get("text") or ""), clear_first=clear_first)
            else:
                res = self.input_backend.send_mouse_action(op_l, **{k: v for k, v in args.items() if k != "op"})
        finally:
            self.yield_monitor.mark_synthetic_end()

        if res.get("ok"):
            with self._lock:
                self._pc_mouse_keyboard_actions += 1
        return {**res, "tier": tier, "reversible": reversible, "reasons": reasons}

    def get_wave45_stats(
        self,
        *,
        transcript_tokens_stripped: int = 0,
        memory_hygiene_drops: int = 0,
    ) -> Dict[str, Any]:
        ym = self.yield_monitor.stats()
        with self._lock:
            return {
                "sky_wave45_ready": bool(self._ready),
                "pc_shortcuts_executed": int(self._pc_shortcuts_executed),
                "pc_shortcut_risk_blocks": int(self._pc_shortcut_risk_blocks),
                "pc_speculative_batches_run": int(self._pc_speculative_batches_run),
                "pc_speculative_steps_saved": int(self._pc_speculative_steps_saved),
                "pc_skill_cache_hits": int(self.skill_cache.hits()),
                "pc_mouse_keyboard_actions": int(self._pc_mouse_keyboard_actions),
                "pc_post_action_verifications": int(self._pc_post_action_verifications),
                "pc_human_input_yields": int(ym["pc_human_input_yields"]),
                "pc_human_input_resumes": int(ym["pc_human_input_resumes"]),
                "pc_prefilled_clears": int(self._pc_prefilled_clears),
                "pc_transcript_tokens_stripped": int(transcript_tokens_stripped),
                "pc_memory_hygiene_drops": int(memory_hygiene_drops),
                "wave45_router_dispatches": int(self._wave45_router_dispatches),
            }


__all__ = [
    "DefaultWin32InputBackend",
    "HumanInputYieldMonitor",
    "KEYEVENTF_EXTENDEDKEY",
    "KEYEVENTF_KEYUP",
    "KEYEVENTF_SCANCODE",
    "KeyboardMouseInputBackend",
    "LLKHF_INJECTED",
    "LLMHF_INJECTED",
    "MAX_SPECULATIVE_BATCH_SIZE",
    "PcProceduralSkillCache",
    "ProceduralSkillEntry",
    "SHORTCUT_CATALOG",
    "ShortcutSpec",
    "WARM_YIELD_HUD_MESSAGE",
    "WindowsShortcutTurbo",
    "classify_shortcut_risk",
    "normalize_combo",
    "resolve_shortcut_spec",
]
