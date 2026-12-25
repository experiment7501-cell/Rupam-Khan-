"""
Jovin PC Companion (Wave 5C-1) — Auto Windows Light/Dark Theme, UI Preferences,
Pure-Safe QR Popup Helpers, pystray System Tray Controller, and Optional Chrome CDP Launcher.

Strict AST & Thread-Safety Guarantees:
- ZERO eager top-level imports of `PIL`, `pystray`, `tkinter`, `qrcode`, `winreg`, or `win32*`.
- NEVER creates a second `tk.Tk()` root: QR popup is strictly a `tk.Toplevel(root)` dispatched
  onto the single dedicated Tkinter GUI thread via `queue.SimpleQueue`.
- Graceful headless degradation on Linux / CI when Win32 / Tk / PIL / pystray are absent.
"""

from __future__ import annotations

from dataclasses import dataclass
import json
import logging
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import threading
from typing import Any, Callable, Dict, List, Optional, Sequence, Tuple

LOGGER = logging.getLogger("jovin.pc_daemon.sky.tray_theme")

THEME_DARK = "dark"
THEME_LIGHT = "light"

SUPPORTED_MODIFIERS = frozenset({"ctrl", "alt", "shift", "win"})
ALLOWED_HOTKEY_PRESETS: Tuple[str, ...] = (
    "ctrl+space",
    "ctrl+shift+space",
    "alt+space",
)

# High-contrast frosted palettes synced to Windows AppsUseLightTheme
GLASS_PILL_PALETTES: Dict[str, Dict[str, str]] = {
    THEME_DARK: {
        "mode": THEME_DARK,
        "bg": "#1A1E1F",
        "surface": "#252B2D",
        "border": "#3A4747",
        "text": "#FAF7F2",
        "subtext": "#B9C6C5",
        "accent": "#1F7A74",
        "accent_warn": "#D98A3C",
        "accent_danger": "#D15333",
        "accent_listen": "#22C55E",
        "accent_speak": "#3B82F6",
        "qr_bg": "#FFFFFF",
        "qr_fg": "#111111",
    },
    THEME_LIGHT: {
        "mode": THEME_LIGHT,
        "bg": "#F5F3EE",
        "surface": "#E9E5DC",
        "border": "#C5C0B5",
        "text": "#182021",
        "subtext": "#4D5A5B",
        "accent": "#185A56",
        "accent_warn": "#B86B1B",
        "accent_danger": "#C04124",
        "accent_listen": "#15803D",
        "accent_speak": "#2563EB",
        "qr_bg": "#FFFFFF",
        "qr_fg": "#111111",
    },
}


# ------------------------------------------------------------------------------
# 1. Auto Windows Light / Dark Theme Reader
# ------------------------------------------------------------------------------

def _read_windows_apps_use_light_theme_registry() -> Optional[int]:
    if sys.platform != "win32":
        return None
    try:
        import winreg  # Lazy Windows-only import

        key_path = r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize"
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, key_path) as key:
            value, _ = winreg.QueryValueEx(key, "AppsUseLightTheme")
            return int(value)
    except OSError:
        return None


def detect_windows_theme(
    registry_reader: Optional[Callable[[], Optional[int]]] = None,
    default_theme: str = THEME_DARK,
) -> str:
    """
    Reads `HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize\\AppsUseLightTheme`.
    Returns `"light"` when value is `1`, `"dark"` when value is `0`, and `default_theme` when missing.
    """
    reader = registry_reader or _read_windows_apps_use_light_theme_registry
    try:
        raw = reader()
    except Exception:
        return default_theme if default_theme in (THEME_DARK, THEME_LIGHT) else THEME_DARK
    if raw is None:
        return default_theme if default_theme in (THEME_DARK, THEME_LIGHT) else THEME_DARK
    return THEME_LIGHT if int(raw) == 1 else THEME_DARK


def get_glass_pill_palette(theme: Optional[str] = None) -> Dict[str, str]:
    resolved = str(theme or "").strip().lower()
    if resolved not in (THEME_DARK, THEME_LIGHT):
        resolved = detect_windows_theme()
    return dict(GLASS_PILL_PALETTES[resolved])


# ------------------------------------------------------------------------------
# 2. Safe UI Preferences & Walkie-Talkie Hotkey Validator
# ------------------------------------------------------------------------------

def normalize_hotkey_combo_str(combo: str) -> str:
    raw = str(combo or "").strip().lower().replace(" ", "")
    if not raw:
        return ""
    aliases = {
        "control": "ctrl",
        "lctrl": "ctrl",
        "rctrl": "ctrl",
        "ctrl_l": "ctrl",
        "ctrl_r": "ctrl",
        "menu": "alt",
        "lalt": "alt",
        "ralt": "alt",
        "alt_l": "alt",
        "alt_r": "alt",
        "lshift": "shift",
        "rshift": "shift",
        "shift_l": "shift",
        "shift_r": "shift",
        "cmd": "win",
        "super": "win",
        "spacebar": "space",
    }
    parts = [aliases.get(p, p) for p in raw.split("+") if p]
    return "+".join(parts)


def validate_hotkey_combo(combo: str) -> Tuple[bool, Tuple[str, ...], str]:
    """
    Validates a Walkie-Talkie combo strictly protecting typing/games/YouTube.
    Rejects bare `space`, bare alphanumeric keys, or combos without a modifier.
    """
    norm = normalize_hotkey_combo_str(combo)
    if not norm:
        return False, (), "Hotkey combo cannot be empty."
    parts = tuple(dict.fromkeys(p for p in norm.split("+") if p))
    mods = [p for p in parts if p in SUPPORTED_MODIFIERS]
    mains = [p for p in parts if p not in SUPPORTED_MODIFIERS]
    if not mods:
        return False, (), f"Hotkey '{norm}' must include a modifier (ctrl, alt, shift, or win)."
    if len(mains) != 1:
        return False, (), f"Hotkey '{norm}' must include exactly one main trigger key (e.g. 'space')."
    main_key = mains[0]
    if len(main_key) == 1 and not main_key.isalnum():
        return False, (), f"Unsupported main key '{main_key}'."
    if main_key in ("esc", "escape"):
        return False, (), "Escape is reserved for the Jovin double-tap kill switch."
    ordered = tuple(sorted(mods)) + (main_key,)
    return True, ordered, ""


@dataclass
class UiPreferences:
    walkie_talkie_hotkey: str = "ctrl+space"
    theme_override: str = "auto"  # "auto" | "light" | "dark"
    paused: bool = False

    def to_dict(self) -> Dict[str, Any]:
        return {
            "walkie_talkie_hotkey": self.walkie_talkie_hotkey,
            "theme_override": self.theme_override,
            "paused": bool(self.paused),
        }


def load_ui_preferences(data_dir: Path) -> UiPreferences:
    path = Path(data_dir) / "ui_preferences.json"
    if not path.exists():
        return UiPreferences()
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError, TypeError):
        return UiPreferences()
    if not isinstance(raw, dict):
        return UiPreferences()
    hotkey_raw = str(raw.get("walkie_talkie_hotkey") or "ctrl+space")
    ok, parts, _ = validate_hotkey_combo(hotkey_raw)
    hotkey_clean = "+".join(parts) if ok else "ctrl+space"
    theme_ov = str(raw.get("theme_override") or "auto").strip().lower()
    if theme_ov not in ("auto", THEME_DARK, THEME_LIGHT):
        theme_ov = "auto"
    return UiPreferences(
        walkie_talkie_hotkey=hotkey_clean,
        theme_override=theme_ov,
        paused=bool(raw.get("paused", False)),
    )


def save_ui_preferences(data_dir: Path, prefs: UiPreferences) -> Path:
    target_dir = Path(data_dir)
    target_dir.mkdir(parents=True, exist_ok=True)
    ok, parts, err = validate_hotkey_combo(prefs.walkie_talkie_hotkey)
    if not ok:
        raise ValueError(err)
    prefs.walkie_talkie_hotkey = "+".join(parts)
    target = target_dir / "ui_preferences.json"
    data = json.dumps(prefs.to_dict(), indent=2, sort_keys=True).encode("utf-8")
    fd, tmp_name = tempfile.mkstemp(prefix=".jovin_prefs_", suffix=".tmp", dir=str(target_dir))
    try:
        with os.fdopen(fd, "wb") as fh:
            fh.write(data)
            fh.flush()
            try:
                os.fsync(fh.fileno())
            except OSError:
                pass
        os.replace(tmp_name, target)
    except BaseException:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise
    return target


# ------------------------------------------------------------------------------
# 3. QR Matrix Payload Generator & Single-Tk-Thread Toplevel Popup Renderer
# ------------------------------------------------------------------------------

def build_qr_matrix(payload: str, border: int = 2) -> Optional[List[List[bool]]]:
    """Generates a boolean QR matrix lazily via `qrcode` (returns None if package absent)."""
    clean = str(payload or "").strip()
    if not clean:
        return None
    try:
        import qrcode  # Lazy import

        qr = qrcode.QRCode(border=max(1, int(border)), box_size=1)
        qr.add_data(clean)
        qr.make(fit=True)
        raw = qr.get_matrix()
        return [[bool(cell) for cell in row] for row in raw]
    except Exception as exc:
        LOGGER.debug("QR matrix generation unavailable: %s", exc)
        return None


def render_qr_toplevel(
    tk_root: Any,
    payload: Dict[str, Any],
    *,
    theme: Optional[str] = None,
) -> Any:
    """
    Renders a crisp, high-contrast Jovin Pairing QR window as a `tk.Toplevel(tk_root)`.
    MUST be called strictly on the single dedicated Tkinter GUI thread owning `tk_root`.
    """
    import tkinter as tk  # Lazy import strictly inside GUI thread

    pal = get_glass_pill_palette(theme)
    uri = str(payload.get("pair_uri") or payload.get("pairingUri") or "")
    cert_pin = str(payload.get("cert_pin") or payload.get("certPin") or "")
    device_name = str(payload.get("device_name") or payload.get("deviceName") or "Windows PC")

    win = tk.Toplevel(tk_root)
    win.title("Jovin — Pair Your Phone")
    win.configure(bg=pal["bg"])
    win.resizable(False, False)
    try:
        win.attributes("-topmost", True)
    except Exception:
        pass

    header = tk.Label(
        win,
        text=f"Scan to pair Jovin ({device_name})",
        bg=pal["bg"],
        fg=pal["text"],
        font=("Segoe UI", 12, "bold"),
        pady=10,
    )
    header.pack(padx=18)

    matrix = build_qr_matrix(uri, border=2)
    if matrix:
        rows = len(matrix)
        cell_px = max(4, min(8, 280 // max(1, rows)))
        size = rows * cell_px
        canvas = tk.Canvas(
            win,
            width=size,
            height=size,
            bg=pal["qr_bg"],
            highlightthickness=2,
            highlightbackground=pal["border"],
        )
        canvas.pack(padx=20, pady=6)
        for r_idx, row in enumerate(matrix):
            y0 = r_idx * cell_px
            y1 = y0 + cell_px
            for c_idx, filled in enumerate(row):
                if filled:
                    x0 = c_idx * cell_px
                    canvas.create_rectangle(x0, y0, x0 + cell_px, y1, fill=pal["qr_fg"], outline="")
    else:
        tk.Label(
            win,
            text="QR package unavailable — copy the Pair URI below:",
            bg=pal["surface"],
            fg=pal["text"],
            padx=12,
            pady=12,
        ).pack(padx=20, pady=6)

    tk.Label(
        win,
        text="Open Jovin Android app -> Settings -> Connect PC",
        bg=pal["bg"],
        fg=pal["subtext"],
        font=("Segoe UI", 9),
    ).pack(padx=18, pady=(4, 2))

    if cert_pin:
        pin_box = tk.Entry(win, width=48, bg=pal["surface"], fg=pal["text"], relief="flat", justify="center")
        pin_box.insert(0, f"Pin: {cert_pin}")
        pin_box.configure(state="readonly")
        pin_box.pack(padx=18, pady=4)

    btn_close = tk.Button(
        win,
        text="Close",
        bg=pal["accent"],
        fg="#FFFFFF",
        relief="flat",
        padx=20,
        pady=6,
        command=win.destroy,
    )
    btn_close.pack(pady=(6, 14))
    return win


# ------------------------------------------------------------------------------
# 4. Crisp Generated PIL Icon + pystray System Tray Controller
# ------------------------------------------------------------------------------

def generate_jovin_tray_icon_image(size: int = 64, status: str = "connected") -> Any:
    """Generates a crisp Jovin tray icon using PIL (zero fragile external `.ico` path)."""
    from PIL import Image, ImageDraw  # Lazy import

    dim = max(16, int(size))
    img = Image.new("RGBA", (dim, dim), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)
    pad = max(2, dim // 16)
    bg_hex = {
        "connected": "#185A56",
        "running": "#1F7A74",
        "listening": "#22C55E",
        "paused": "#6B7280",
        "stopped": "#D15333",
    }.get(str(status or "connected").lower(), "#185A56")
    draw.ellipse((pad, pad, dim - pad, dim - pad), fill=bg_hex, outline="#FAF7F2", width=max(1, dim // 24))
    inner = dim // 3
    draw.ellipse((inner, inner, dim - inner, dim - inner), fill="#D15333")
    return img


class JovinSystemTrayController:
    """
    Thread-safe `pystray` System Tray controller running via `run_detached()`.
    Cleanly degrades to a no-op status tracker in headless/Linux/CI environments.
    """

    def __init__(
        self,
        *,
        on_toggle_listening: Optional[Callable[[], Any]] = None,
        on_show_qr: Optional[Callable[[], Any]] = None,
        on_open_chrome_cdp: Optional[Callable[[], Any]] = None,
        on_select_hotkey: Optional[Callable[[str], Any]] = None,
        on_toggle_pause: Optional[Callable[[], Any]] = None,
        on_restart_daemon: Optional[Callable[[], Any]] = None,
        on_open_logs: Optional[Callable[[], Any]] = None,
        on_quit: Optional[Callable[[], Any]] = None,
        current_hotkey_fn: Optional[Callable[[], str]] = None,
    ) -> None:
        self._lock = threading.RLock()
        self._on_toggle_listening = on_toggle_listening
        self._on_show_qr = on_show_qr
        self._on_open_chrome_cdp = on_open_chrome_cdp
        self._on_select_hotkey = on_select_hotkey
        self._on_toggle_pause = on_toggle_pause
        self._on_restart_daemon = on_restart_daemon
        self._on_open_logs = on_open_logs
        self._on_quit = on_quit
        self._current_hotkey_fn = current_hotkey_fn or (lambda: "ctrl+space")

        self._tooltip: str = "Jovin — Ready"
        self._status_key: str = "connected"
        self._paused: bool = False
        self._started: bool = False
        self._pystray_icon: Any = None

    @property
    def tooltip(self) -> str:
        with self._lock:
            return self._tooltip

    def menu_labels(self) -> List[str]:
        hk = self._current_hotkey_fn()
        pause_lbl = "Resume Jovin" if self._paused else "Pause Jovin"
        return [
            f"Start / Pause Listening ({hk})",
            "Show Pairing QR Code",
            "Open Chrome for Jovin Control (CDP)",
            "Hotkey Settings",
            pause_lbl,
            "Restart Daemon",
            "Open Logs Folder",
            "Quit Jovin",
        ]

    def set_status(self, tooltip: str, status_key: str = "connected", paused: Optional[bool] = None) -> None:
        with self._lock:
            self._tooltip = str(tooltip or "Jovin — Ready")[:127]
            self._status_key = str(status_key or "connected").lower()
            if paused is not None:
                self._paused = bool(paused)
            icon = self._pystray_icon
        if icon is not None:
            try:
                icon.title = self._tooltip
                icon.icon = generate_jovin_tray_icon_image(64, status=self._status_key)
                icon.update_menu()
            except Exception as exc:
                LOGGER.debug("Tray icon update skipped: %s", exc)

    def _safe_invoke(self, cb: Optional[Callable[..., Any]], *args: Any) -> None:
        if cb is None:
            return
        try:
            cb(*args)
        except Exception as exc:
            LOGGER.warning("Tray action failed: %s", exc)

    def start(self) -> bool:
        with self._lock:
            if self._started:
                return True
        if sys.platform != "win32":
            return False
        try:
            import pystray  # Lazy import

            def _make_hotkey_cb(preset: str) -> Callable[[Any, Any], None]:
                return lambda _icon, _item: self._safe_invoke(self._on_select_hotkey, preset)

            hotkey_submenu = pystray.Menu(
                *(
                    pystray.MenuItem(
                        preset,
                        _make_hotkey_cb(preset),
                        checked=lambda _item, p=preset: self._current_hotkey_fn() == p,
                        radio=True,
                    )
                    for preset in ALLOWED_HOTKEY_PRESETS
                )
            )
            menu = pystray.Menu(
                pystray.MenuItem(
                    lambda _item: f"Start / Pause Listening ({self._current_hotkey_fn()})",
                    lambda _icon, _item: self._safe_invoke(self._on_toggle_listening),
                    default=True,
                ),
                pystray.MenuItem("Show Pairing QR Code", lambda _icon, _item: self._safe_invoke(self._on_show_qr)),
                pystray.MenuItem("Open Chrome for Jovin Control (CDP)", lambda _icon, _item: self._safe_invoke(self._on_open_chrome_cdp)),
                pystray.MenuItem("Hotkey Settings", hotkey_submenu),
                pystray.MenuItem(
                    lambda _item: "Resume Jovin" if self._paused else "Pause Jovin",
                    lambda _icon, _item: self._safe_invoke(self._on_toggle_pause),
                ),
                pystray.MenuItem("Restart Daemon", lambda _icon, _item: self._safe_invoke(self._on_restart_daemon)),
                pystray.MenuItem("Open Logs Folder", lambda _icon, _item: self._safe_invoke(self._on_open_logs)),
                pystray.Menu.SEPARATOR,
                pystray.MenuItem("Quit Jovin", lambda _icon, _item: self._safe_invoke(self._on_quit)),
            )
            icon = pystray.Icon(
                "jovin_pc_companion",
                generate_jovin_tray_icon_image(64, status=self._status_key),
                self._tooltip,
                menu,
            )
            icon.run_detached()
            with self._lock:
                self._pystray_icon = icon
                self._started = True
            return True
        except Exception as exc:
            LOGGER.debug("pystray unavailable; continuing with native tray/headless mode: %s", exc)
            return False

    def stop(self) -> None:
        with self._lock:
            icon = self._pystray_icon
            self._pystray_icon = None
            self._started = False
        if icon is not None:
            try:
                icon.stop()
            except Exception:
                pass


# ------------------------------------------------------------------------------
# 5. Optional Non-Destructive Chrome CDP Launcher
# ------------------------------------------------------------------------------

def find_chromium_executable() -> Optional[str]:
    candidates: List[str] = []
    if sys.platform == "win32":
        for env_key in ("PROGRAMFILES", "PROGRAMFILES(X86)", "LOCALAPPDATA"):
            base = os.environ.get(env_key) or ""
            if base:
                candidates.extend(
                    [
                        os.path.join(base, "Google", "Chrome", "Application", "chrome.exe"),
                        os.path.join(base, "Microsoft", "Edge", "Application", "msedge.exe"),
                        os.path.join(base, "BraveSoftware", "Brave-Browser", "Application", "brave.exe"),
                    ]
                )
    else:
        for cmd in ("google-chrome", "chromium", "chromium-browser", "microsoft-edge", "brave-browser"):
            found = shutil.which(cmd)
            if found:
                candidates.append(found)
    for path in candidates:
        if path and os.path.isfile(path):
            return path
    return None


def launch_chrome_for_jovin_cdp(
    data_dir: Path,
    *,
    port: int = 9222,
    exe_path: Optional[str] = None,
    url: str = "about:blank",
) -> Dict[str, Any]:
    """
    Launches a separate CDP-enabled Chromium profile WITHOUT touching the user's
    normal Chrome shortcut or default profile.
    """
    browser_exe = exe_path or find_chromium_executable()
    if not browser_exe:
        return {"ok": False, "error": "CHROMIUM_NOT_FOUND", "message": "Chrome/Edge/Brave not found."}
    profile_dir = Path(data_dir) / "ChromeCdpProfile"
    profile_dir.mkdir(parents=True, exist_ok=True)
    cmd = [
        browser_exe,
        f"--remote-debugging-port={int(port)}",
        f"--user-data-dir={profile_dir}",
        "--no-first-run",
        "--no-default-browser-check",
        str(url or "about:blank"),
    ]
    kwargs: Dict[str, Any] = {
        "stdin": subprocess.DEVNULL,
        "stdout": subprocess.DEVNULL,
        "stderr": subprocess.DEVNULL,
        "shell": False,
    }
    if sys.platform == "win32":
        kwargs["creationflags"] = 0x08000000  # CREATE_NO_WINDOW
    try:
        proc = subprocess.Popen(cmd, **kwargs)
        return {"ok": True, "pid": int(proc.pid), "port": int(port), "profileDir": str(profile_dir), "exe": browser_exe}
    except OSError as exc:
        return {"ok": False, "error": "CHROME_LAUNCH_FAILED", "message": str(exc)}
