#!/usr/bin/env python3
"""
JARVIS Local OS Companion Bridge & PC Home MCP Server (jarvis_os_bridge.py v4.2)
--------------------------------------------------------------------------------
Production-grade native Windows / macOS / Linux desktop automation for JARVIS:
  - App Launch & Smart Termination (75+ OS aliases, Start Menu/Desktop .lnk, UWP)
  - Window Management (list, focus, minimize, maximize, restore, close, snap, Win32 EnumWindows)
  - Precision Mouse & GUI Automation (move, click, double/right/middle click, drag, scroll, normalized 0-1000 coords)
  - Keyboard & Hotkeys (clipboard-preserving Unicode/Hinglish typing + zero-dependency Win32 VK hotkeys)
  - Audio, Media & Brightness (exact 0-100% CoreAudio/Win32 volume, brightness up/down/set, media transport)
  - Live PC Screen Vision & Inspection (mss/PIL fast screenshot + resolution + active window + visible windows + cursor)
  - Safe File System & Clipboard (Desktop/Downloads/Documents shortcuts, list, search, exists, read, write, move, recycle)
  - Universal Single-Address Mode (works identically in Website JARVIS on same PC & Android APK over Wi-Fi)
  - Chrome/Edge Private Network Access (PNA) + CORS + HTTP/1.1 Keep-Alive + TCP_NODELAY for ultra-low latency
  - MCP JSON-RPC 2.0 Server (/mcp endpoint compatible with pchomemcp & MCP clients)

Quick Start:
  1. Recommended one-command Windows setup from JARVIS Settings -> Desktop PC Automation
  2. Manual packages (optional on Windows; all core controls work even without them):
     pip install pyautogui psutil pyperclip pygetwindow pillow mss pycaw comtypes screen-brightness-control
  3. Run:
     python jarvis_os_bridge.py
"""

import base64
import ctypes
import ctypes.wintypes
import io
import ipaddress
import json
import os
import platform
import re
import secrets
import shlex
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from xml.sax.saxutils import escape as _xml_escape

_PC_DAEMON_DIR = str(Path(__file__).resolve().parent.parent / "pc_daemon")
if _PC_DAEMON_DIR not in sys.path:
    sys.path.insert(0, _PC_DAEMON_DIR)

from bridge_security import (
    AuthFailureRateLimiter,
    DEFAULT_MAX_HTTP_PAYLOAD_BYTES,
    atomic_write_bytes,
    atomic_write_json,
    constant_time_token_equals,
    detached_gui_popen_kwargs,
    is_trusted_local_origin,
    parse_content_length_header,
    redact_secrets,
    run_subprocess_safe,
    validate_safe_path,
    windows_no_window_flags,
)

OS_NAME = platform.system().lower()
IS_WINDOWS = OS_NAME.startswith("win")
IS_MAC = OS_NAME == "darwin"
BRIDGE_VERSION = "4.4"
_AUTH_RATE_LIMITER = AuthFailureRateLimiter(max_failures=8, window_sec=60.0, lockout_sec=60.0)
_SAFE_CUSTOM_SCRIPT_EXECUTABLES = frozenset({
    "git", "python", "python3", "pytest", "node", "npm", "npx", "pip", "pip3",
    "whoami", "hostname", "ipconfig", "ifconfig", "ls", "cat", "date", "uname",
    "systeminfo", "tasklist", "ps", "df", "du", "pwd", "echo", "find", "grep",
    "rg", "head", "tail", "wc", "sort", "uniq",
})


def _get_bridge_data_dir() -> Path:
    script_dir = Path(__file__).resolve().parent
    if (script_dir / "config.json").exists():
        return script_dir
    if IS_WINDOWS:
        base = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        return Path(base) / "JarvisPCBridge"
    return Path.home() / ".config" / "jarvis-pc-bridge"


def _setup_windowless_streams() -> None:
    """Prevents AttributeError crashes when launched silently via pythonw.exe (stdout/stderr are None)."""
    if sys.stdout is not None and sys.stderr is not None:
        return
    try:
        log_dir = _get_bridge_data_dir()
        log_dir.mkdir(parents=True, exist_ok=True)
        log_file = log_dir / "bridge.log"
        # Keep log file compact across reboots (truncate if > 256KB)
        mode = "w" if (log_file.exists() and log_file.stat().st_size > 262144) else "a"
        stream = open(log_file, mode, encoding="utf-8", errors="replace", buffering=1)
        if sys.stdout is None:
            sys.stdout = stream
        if sys.stderr is None:
            sys.stderr = stream
    except Exception:
        devnull = open(os.devnull, "w", encoding="utf-8")
        if sys.stdout is None:
            sys.stdout = devnull
        if sys.stderr is None:
            sys.stderr = devnull


_setup_windowless_streams()


def _load_persisted_config() -> dict:
    candidates = [
        Path(__file__).resolve().parent / "config.json",
        _get_bridge_data_dir() / "config.json",
    ]
    for cfg_path in candidates:
        try:
            if cfg_path.exists() and cfg_path.is_file():
                data = json.loads(cfg_path.read_text(encoding="utf-8-sig"))
                if isinstance(data, dict):
                    return data
        except Exception:
            pass
    return {}


_SAVED_CFG = _load_persisted_config()
HOST = (os.environ.get("JARVIS_BRIDGE_HOST") or str(_SAVED_CFG.get("host") or "127.0.0.1")).strip()
try:
    PORT = int(os.environ.get("JARVIS_BRIDGE_PORT") or _SAVED_CFG.get("port") or 8765)
except Exception:
    PORT = 8765
BRIDGE_TOKEN = (os.environ.get("JARVIS_BRIDGE_TOKEN") or str(_SAVED_CFG.get("token") or "")).strip()
STATIC_OS_LABEL = f"{platform.system()} {platform.release()}"
STATIC_HOSTNAME = socket.gethostname()
STATIC_ARCH = platform.machine()

try:
    import pyautogui
    pyautogui.FAILSAFE = False
    pyautogui.PAUSE = 0.015
    pyautogui.MINIMUM_DURATION = 0.0
    pyautogui.MINIMUM_SLEEP = 0.01
except ImportError:
    pyautogui = None

try:
    import psutil
    # Prime CPU measurement once at startup so get_system_stats is instant (0ms blocking)
    try:
        psutil.cpu_percent(interval=None)
    except Exception:
        pass
except ImportError:
    psutil = None

try:
    import pyperclip
except ImportError:
    pyperclip = None

try:
    import pygetwindow as gw
except ImportError:
    gw = None

try:
    import screen_brightness_control as sbc
except ImportError:
    sbc = None

try:
    from PIL import Image, ImageGrab
except ImportError:
    Image = None
    ImageGrab = None

try:
    import mss as mss_lib
except ImportError:
    mss_lib = None

_SHORTCUT_INDEX_CACHE: list[tuple[str, str]] | None = None
_SHORTCUT_INDEX_TS: float = 0.0
_SHORTCUT_CACHE_TTL_SEC: float = 60.0


# ============================================================================
# Safe PowerShell & Native Win32 Helpers (Zero-Dependency Fallbacks)
# ============================================================================

def run_powershell(script: str, timeout: int = 12) -> subprocess.CompletedProcess:
    """Runs PowerShell using -EncodedCommand (UTF-16LE base64) with CREATE_NO_WINDOW and tree-kill timeout safety."""
    encoded = base64.b64encode(script.encode("utf-16le")).decode("ascii")
    argv = ["powershell", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded]
    rc, out, err = run_subprocess_safe(argv, timeout_sec=float(timeout))
    return subprocess.CompletedProcess(args=argv, returncode=rc, stdout=out, stderr=err)


def get_screen_size() -> tuple[int, int]:
    if pyautogui is not None:
        try:
            sz = pyautogui.size()
            return int(sz.width), int(sz.height)
        except Exception:
            pass
    if IS_WINDOWS:
        try:
            user32 = ctypes.windll.user32
            try:
                user32.SetProcessDPIAware()
            except Exception:
                pass
            return int(user32.GetSystemMetrics(0)), int(user32.GetSystemMetrics(1))
        except Exception:
            pass
    return 1920, 1080


def get_cursor_position() -> tuple[int, int]:
    if pyautogui is not None:
        try:
            pos = pyautogui.position()
            return int(pos.x), int(pos.y)
        except Exception:
            pass
    if IS_WINDOWS:
        pt = ctypes.wintypes.POINT()
        if ctypes.windll.user32.GetCursorPos(ctypes.byref(pt)):
            return int(pt.x), int(pt.y)
    return 0, 0


def win32_press_vk(vk_code: int):
    if not IS_WINDOWS:
        return
    user32 = ctypes.windll.user32
    user32.keybd_event(vk_code, 0, 0, 0)
    time.sleep(0.008)
    user32.keybd_event(vk_code, 0, 2, 0)


WIN32_VK_MAP = {
    "ctrl": 0x11, "control": 0x11, "lctrl": 0xA2, "rctrl": 0xA3,
    "alt": 0x12, "menu": 0x12, "option": 0x12,
    "shift": 0x10, "lshift": 0xA0, "rshift": 0xA1,
    "win": 0x5B, "windows": 0x5B, "meta": 0x5B, "super": 0x5B, "cmd": 0x5B, "command": 0x5B,
    "tab": 0x09, "enter": 0x0D, "return": 0x0D,
    "esc": 0x1B, "escape": 0x1B, "space": 0x20, "spacebar": 0x20,
    "backspace": 0x08, "delete": 0x2E, "del": 0x2E, "insert": 0x2D,
    "home": 0x24, "end": 0x23, "pageup": 0x21, "pgup": 0x21, "pagedown": 0x22, "pgdn": 0x22,
    "left": 0x25, "up": 0x26, "right": 0x27, "down": 0x28,
    "printscreen": 0x2C, "prtsc": 0x2C, "capslock": 0x14,
    "volumeup": 0xAF, "volumedown": 0xAE, "volumemute": 0xAD,
    "playpause": 0xB3, "nexttrack": 0xB0, "prevtrack": 0xB1,
    **{f"f{i}": 0x6F + i for i in range(1, 13)},
    **{chr(c): c - 32 for c in range(ord("a"), ord("z") + 1)},
    **{str(d): 0x30 + d for d in range(10)},
}


def win32_hotkey(keys: list[str]) -> bool:
    if not IS_WINDOWS or not keys:
        return False
    codes = []
    for k in keys:
        vk = WIN32_VK_MAP.get(k.strip().lower())
        if vk is None:
            return False
        codes.append(vk)
    user32 = ctypes.windll.user32
    for vk in codes:
        user32.keybd_event(vk, 0, 0, 0)
        time.sleep(0.008)
    time.sleep(0.016)
    for vk in reversed(codes):
        user32.keybd_event(vk, 0, 2, 0)
        time.sleep(0.008)
    return True


def win32_force_foreground(hwnd: int) -> bool:
    """Reliably restores and focuses a target Win32 window even from a background HTTP server thread."""
    if not IS_WINDOWS or not hwnd:
        return False
    user32 = ctypes.windll.user32
    kernel32 = ctypes.windll.kernel32
    fg_tid = 0
    target_tid = 0
    cur_tid = kernel32.GetCurrentThreadId()
    attached_fg = False
    attached_target = False
    try:
        try:
            user32.AllowSetForegroundWindow(-1)  # ASFW_ANY
        except Exception:
            pass
        if user32.IsIconic(hwnd):
            user32.ShowWindow(hwnd, 9)  # SW_RESTORE
        else:
            user32.ShowWindow(hwnd, 5)  # SW_SHOW
        fg_hwnd = user32.GetForegroundWindow()
        if int(fg_hwnd) == int(hwnd):
            user32.BringWindowToTop(hwnd)
            return True
        if fg_hwnd:
            fg_tid = user32.GetWindowThreadProcessId(fg_hwnd, None)
        target_tid = user32.GetWindowThreadProcessId(hwnd, None)
        if fg_tid and fg_tid != cur_tid:
            attached_fg = bool(user32.AttachThreadInput(cur_tid, fg_tid, True))
        if target_tid and target_tid != cur_tid and target_tid != fg_tid:
            attached_target = bool(user32.AttachThreadInput(cur_tid, target_tid, True))
        user32.BringWindowToTop(hwnd)
        user32.SetForegroundWindow(hwnd)
        try:
            user32.SetActiveWindow(hwnd)
        except Exception:
            pass
        return int(user32.GetForegroundWindow()) == int(hwnd)
    except Exception:
        return False
    finally:
        if attached_target and target_tid:
            try:
                user32.AttachThreadInput(cur_tid, target_tid, False)
            except Exception:
                pass
        if attached_fg and fg_tid:
            try:
                user32.AttachThreadInput(cur_tid, fg_tid, False)
            except Exception:
                pass


def _click_screen_point(x: int, y: int) -> None:
    sw, sh = get_screen_size()
    cx = max(2, min(sw - 3, int(x)))
    cy = max(2, min(sh - 3, int(y)))
    if pyautogui is not None:
        pyautogui.moveTo(cx, cy, duration=0.05)
        pyautogui.click(cx, cy)
        return
    if IS_WINDOWS:
        user32 = ctypes.windll.user32
        user32.SetCursorPos(cx, cy)
        time.sleep(0.03)
        user32.mouse_event(0x0002, 0, 0, 0, 0)
        user32.mouse_event(0x0004, 0, 0, 0, 0)
        return
    raise RuntimeError("Install pyautogui (pip install pyautogui) for mouse click automation on this OS.")


def win32_set_volume_percent(level: int) -> str:
    level = max(0, min(100, int(level)))
    try:
        from ctypes import cast, POINTER
        from comtypes import CLSCTX_ALL
        from pycaw.pycaw import AudioUtilities, IAudioEndpointVolume
        devices = AudioUtilities.GetSpeakers()
        interface = devices.Activate(IAudioEndpointVolume._iid_, CLSCTX_ALL, None)
        volume = cast(interface, POINTER(IAudioEndpointVolume))
        volume.SetMute(0, None)
        volume.SetMasterVolumeLevelScalar(level / 100.0, None)
        return f"Set Windows master volume to {level}%."
    except Exception:
        pass

    if IS_WINDOWS:
        for _ in range(50):
            win32_press_vk(0xAE)
        steps = round(level / 2)
        for _ in range(steps):
            win32_press_vk(0xAF)
        return f"Set Windows volume to ~{level}%."
    elif IS_MAC:
        subprocess.Popen(["osascript", "-e", f"set volume output volume {level}"])
        return f"Set macOS volume to {level}%."
    else:
        subprocess.Popen(["pactl", "set-sink-volume", "@DEFAULT_SINK@", f"{level}%"])
        return f"Set Linux volume to {level}%."


def win32_set_mute(muted: bool | None) -> str:
    """muted=None toggles; muted=True mutes; muted=False unmutes."""
    try:
        from ctypes import cast, POINTER
        from comtypes import CLSCTX_ALL
        from pycaw.pycaw import AudioUtilities, IAudioEndpointVolume
        devices = AudioUtilities.GetSpeakers()
        interface = devices.Activate(IAudioEndpointVolume._iid_, CLSCTX_ALL, None)
        volume = cast(interface, POINTER(IAudioEndpointVolume))
        if muted is None:
            current = bool(volume.GetMute())
            volume.SetMute(0 if current else 1, None)
            return "Unmuted PC audio." if current else "Muted PC audio."
        volume.SetMute(1 if muted else 0, None)
        return "Muted PC audio." if muted else "Unmuted PC audio."
    except Exception:
        pass

    if IS_WINDOWS:
        if muted is False:
            win32_press_vk(0xAF)  # VK_VOLUME_UP reliably unmutes
            win32_press_vk(0xAE)
            return "Unmuted Windows audio."
        win32_press_vk(0xAD)
        return "Toggled Windows audio mute."
    elif IS_MAC:
        if muted is None:
            subprocess.Popen(["osascript", "-e", "set volume output muted not (output muted of (get volume settings))"])
        else:
            val = "true" if muted else "false"
            subprocess.Popen(["osascript", "-e", f"set volume output muted {val}"])
        return "Updated macOS audio mute state."
    else:
        arg = "toggle" if muted is None else ("1" if muted else "0")
        subprocess.Popen(["pactl", "set-sink-mute", "@DEFAULT_SINK@", arg])
        return "Updated Linux audio mute state."


def get_current_brightness() -> int | None:
    if sbc is not None:
        try:
            vals = sbc.get_brightness()
            if isinstance(vals, list) and vals:
                return int(vals[0])
            if isinstance(vals, (int, float)):
                return int(vals)
        except Exception:
            pass
    if IS_WINDOWS:
        try:
            res = run_powershell(
                "(Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightness | Select-Object -First 1).CurrentBrightness",
                timeout=5,
            )
            txt = (res.stdout or "").strip()
            if txt.isdigit():
                return int(txt)
        except Exception:
            pass
    return None


def win32_set_brightness(level: int) -> str:
    level = max(5, min(100, int(level)))
    if sbc is not None:
        try:
            sbc.set_brightness(level)
            return f"Set screen brightness to {level}%."
        except Exception:
            pass
    if IS_WINDOWS:
        run_powershell(
            f"(Get-WmiObject -Namespace root/WMI -Class WmiMonitorBrightnessMethods).WmiSetBrightness(1,{level})",
            timeout=6,
        )
        return f"Set Windows display brightness to {level}%."
    elif IS_MAC:
        subprocess.Popen(["osascript", "-e", f'tell application "System Events" to key code {144 if level >= 50 else 145}'])
        return f"Adjusted macOS brightness toward {level}%."
    return f"Adjusted brightness to {level}%."


def capture_screenshot_base64(save_to_disk: bool = False) -> tuple[str, str, int, int]:
    shot_path = str(Path.home() / "Desktop" / f"jarvis_screen_{int(time.time())}.jpg") if save_to_disk else ""
    sw, sh = get_screen_size()

    img = None
    # Fastest capture path (~15ms on Windows/macOS/Linux): mss direct framebuffer grab
    if mss_lib is not None and Image is not None:
        try:
            with mss_lib.mss() as sct:
                mon = sct.monitors[1] if len(sct.monitors) > 1 else sct.monitors[0]
                sct_img = sct.grab(mon)
                img = Image.frombytes("RGB", sct_img.size, sct_img.bgra, "raw", "BGRX")
        except Exception:
            img = None
    if img is None and ImageGrab is not None:
        try:
            img = ImageGrab.grab()
        except Exception:
            img = None
    if img is None and pyautogui is not None:
        try:
            img = pyautogui.screenshot()
        except Exception:
            img = None

    if img is not None:
        sw, sh = img.size
        rgb = img if img.mode == "RGB" else img.convert("RGB")
        if save_to_disk and shot_path:
            try:
                Path(shot_path).parent.mkdir(parents=True, exist_ok=True)
                rgb.save(shot_path, format="JPEG", quality=86)
            except Exception:
                shot_path = ""
        # Resize in-place (or directly without duplicating full 4K framebuffer) using fast BILINEAR
        max_w, max_h = 1280, 720
        if sw > max_w or sh > max_h:
            scale = min(max_w / float(sw), max_h / float(sh))
            new_size = (max(1, int(round(sw * scale))), max(1, int(round(sh * scale))))
            resample = getattr(getattr(Image, "Resampling", Image), "BILINEAR", 2) if Image is not None else 2
            thumb = rgb.resize(new_size, resample=resample)
        else:
            thumb = rgb
        buf = io.BytesIO()
        thumb.save(buf, format="JPEG", quality=74, optimize=False)
        b64 = base64.b64encode(buf.getvalue()).decode("ascii")
        return shot_path, b64, sw, sh

    if IS_WINDOWS:
        tmp_path = shot_path or os.path.join(tempfile.gettempdir(), f"jarvis_shot_{int(time.time() * 1000)}.jpg")
        safe_ps_path = tmp_path.replace("'", "''")
        ps_script = f"""
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
$bounds = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
$bmp = New-Object System.Drawing.Bitmap $bounds.Width, $bounds.Height
$graphics = [System.Drawing.Graphics]::FromImage($bmp)
$graphics.CopyFromScreen($bounds.Location, [System.Drawing.Point]::Empty, $bounds.Size)
$targetW = [Math]::Min(1280, $bounds.Width)
$targetH = [int]($bounds.Height * ($targetW / [double]$bounds.Width))
$scaled = New-Object System.Drawing.Bitmap $targetW, $targetH
$g2 = [System.Drawing.Graphics]::FromImage($scaled)
$g2.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
$g2.DrawImage($bmp, 0, 0, $targetW, $targetH)
$scaled.Save('{safe_ps_path}', [System.Drawing.Imaging.ImageFormat]::Jpeg)
$g2.Dispose(); $scaled.Dispose(); $graphics.Dispose(); $bmp.Dispose()
"""
        run_powershell(ps_script, timeout=10)
        if os.path.exists(tmp_path):
            with open(tmp_path, "rb") as f:
                b64 = base64.b64encode(f.read()).decode("ascii")
            if not save_to_disk:
                try:
                    os.remove(tmp_path)
                except Exception:
                    pass
            return (shot_path if save_to_disk else ""), b64, sw, sh

    if IS_MAC:
        tmp_path = shot_path or os.path.join(tempfile.gettempdir(), f"jarvis_shot_{int(time.time() * 1000)}.jpg")
        subprocess.run(["screencapture", "-x", "-t", "jpg", tmp_path], capture_output=True, timeout=8)
        if os.path.exists(tmp_path):
            with open(tmp_path, "rb") as f:
                b64 = base64.b64encode(f.read()).decode("ascii")
            if not save_to_disk:
                try:
                    os.remove(tmp_path)
                except Exception:
                    pass
            return (shot_path if save_to_disk else ""), b64, sw, sh

    raise RuntimeError("Install pillow or pyautogui (pip install pillow pyautogui) for PC screenshots.")


# ============================================================================
# Windows / macOS / Linux Application Launch & Smart Termination
# ============================================================================

WINDOWS_APP_ALIASES = {
    "chrome": "chrome",
    "google chrome": "chrome",
    "browser": "msedge",
    "edge": "msedge",
    "microsoft edge": "msedge",
    "firefox": "firefox",
    "mozilla firefox": "firefox",
    "brave": "brave",
    "opera": "opera",
    "notepad": "notepad.exe",
    "notepad++": "notepad++",
    "calculator": "calc.exe",
    "calc": "calc.exe",
    "paint": "mspaint.exe",
    "mspaint": "mspaint.exe",
    "cmd": "cmd.exe",
    "command prompt": "cmd.exe",
    "terminal": "wt.exe",
    "windows terminal": "wt.exe",
    "powershell": "powershell.exe",
    "explorer": "explorer.exe",
    "file explorer": "explorer.exe",
    "files": "explorer.exe",
    "this pc": "explorer.exe",
    "task manager": "taskmgr.exe",
    "taskmgr": "taskmgr.exe",
    "control panel": "control.exe",
    "settings": "ms-settings:",
    "windows settings": "ms-settings:",
    "wifi settings": "ms-settings:network-wifi",
    "network settings": "ms-settings:network-status",
    "bluetooth settings": "ms-settings:bluetooth",
    "display settings": "ms-settings:display",
    "sound settings": "ms-settings:sound",
    "battery settings": "ms-settings:powersleep",
    "snipping tool": "ms-screenclip:",
    "clock": "ms-clock:",
    "calendar": "outlookcal:",
    "mail": "outlookmail:",
    "camera": "microsoft.windows.camera:",
    "store": "ms-windows-store:",
    "microsoft store": "ms-windows-store:",
    "photos": "ms-photos:",
    "vscode": "code",
    "vs code": "code",
    "visual studio code": "code",
    "cursor": "cursor",
    "android studio": "studio64",
    "spotify": "spotify:",
    "whatsapp": "whatsapp:",
    "discord": "discord:",
    "telegram": "tg:",
    "slack": "slack:",
    "steam": "steam:",
    "epic games": "com.epicgames.launcher://",
    "netflix": "netflix:",
    "youtube": "https://www.youtube.com",
    "instagram": "https://www.instagram.com",
    "gmail": "https://mail.google.com",
    "chatgpt": "https://chatgpt.com",
    "word": "winword",
    "microsoft word": "winword",
    "excel": "excel",
    "microsoft excel": "excel",
    "powerpoint": "powerpnt",
    "microsoft powerpoint": "powerpnt",
    "outlook": "outlook",
    "onenote": "onenote",
    "teams": "msteams:",
    "microsoft teams": "msteams:",
    "zoom": "zoommtg:",
    "vlc": "vlc",
    "obs": "obs64",
    "obs studio": "obs64",
    "photoshop": "photoshop",
    "premiere": "Adobe Premiere Pro",
    "figma": "figma:",
    "notion": "notion:",
    "postman": "postman",
}

WINDOWS_PROCESS_MAP = {
    "chrome": "chrome.exe",
    "google chrome": "chrome.exe",
    "edge": "msedge.exe",
    "microsoft edge": "msedge.exe",
    "firefox": "firefox.exe",
    "brave": "brave.exe",
    "notepad": "notepad.exe",
    "calculator": "CalculatorApp.exe",
    "calc": "CalculatorApp.exe",
    "paint": "mspaint.exe",
    "cmd": "cmd.exe",
    "terminal": "WindowsTerminal.exe",
    "powershell": "powershell.exe",
    "task manager": "Taskmgr.exe",
    "vscode": "Code.exe",
    "vs code": "Code.exe",
    "visual studio code": "Code.exe",
    "cursor": "Cursor.exe",
    "spotify": "Spotify.exe",
    "whatsapp": "WhatsApp.exe",
    "discord": "Discord.exe",
    "telegram": "Telegram.exe",
    "slack": "slack.exe",
    "teams": "ms-teams.exe",
    "zoom": "Zoom.exe",
    "vlc": "vlc.exe",
    "obs": "obs64.exe",
    "obs studio": "obs64.exe",
    "steam": "steam.exe",
    "word": "WINWORD.EXE",
    "microsoft word": "WINWORD.EXE",
    "excel": "EXCEL.EXE",
    "microsoft excel": "EXCEL.EXE",
    "powerpoint": "POWERPNT.EXE",
    "outlook": "OUTLOOK.EXE",
}


def _get_windows_shortcut_index(force_refresh: bool = False) -> list[tuple[str, str]]:
    global _SHORTCUT_INDEX_CACHE, _SHORTCUT_INDEX_TS
    now = time.monotonic()
    if not force_refresh and _SHORTCUT_INDEX_CACHE is not None and (now - _SHORTCUT_INDEX_TS) < _SHORTCUT_CACHE_TTL_SEC:
        return _SHORTCUT_INDEX_CACHE

    search_roots = [
        os.path.expandvars(r"%ProgramData%\Microsoft\Windows\Start Menu\Programs"),
        os.path.expandvars(r"%AppData%\Microsoft\Windows\Start Menu\Programs"),
        str(Path.home() / "Desktop"),
    ]
    index: list[tuple[str, str]] = []
    for root in search_roots:
        if not os.path.exists(root):
            continue
        for dirpath, _, filenames in os.walk(root):
            for fname in filenames:
                if fname.lower().endswith(".lnk"):
                    index.append((fname[:-4].lower(), os.path.join(dirpath, fname)))
    _SHORTCUT_INDEX_CACHE = index
    _SHORTCUT_INDEX_TS = now
    return index


def find_windows_shortcut(app_query: str) -> str | None:
    if not IS_WINDOWS:
        return None
    query = app_query.lower().strip()
    for attempt in range(2):
        entries = _get_windows_shortcut_index(force_refresh=(attempt == 1))
        partial_match = None
        for stem, full_path in entries:
            if stem == query:
                return full_path
            if partial_match is None and query in stem:
                partial_match = full_path
        if partial_match:
            return partial_match
    return None


def launch_pc_app(app_name: str) -> str:
    clean = app_name.strip()
    key = clean.lower()
    if not clean:
        raise ValueError("Missing appName")

    if IS_WINDOWS:
        target = WINDOWS_APP_ALIASES.get(key)
        if target:
            if target.startswith("http://") or target.startswith("https://"):
                webbrowser.open(target)
                return f"Opened {clean} in default PC browser."
            try:
                os.startfile(target)  # type: ignore[attr-defined]
                return f"Launched {clean} on Windows."
            except Exception:
                try:
                    subprocess.Popen(["cmd", "/c", "start", "", target], **detached_gui_popen_kwargs())
                    return f"Launched {clean} on Windows."
                except Exception:
                    pass

        shortcut = find_windows_shortcut(key)
        if shortcut:
            os.startfile(shortcut)  # type: ignore[attr-defined]
            return f"Launched {Path(shortcut).stem} from Windows shortcuts."

        # Safe UWP / Store App lookup via Base64-encoded PowerShell
        safe_q = clean.replace("'", "''")
        ps_uwp = (
            f"$q = '{safe_q}'; "
            "$app = Get-StartApps | Where-Object { $_.Name -like ('*' + $q + '*') } | Select-Object -First 1; "
            "if ($app) { Start-Process ('shell:AppsFolder\\' + $app.AppID); Write-Output $app.Name }"
        )
        res = run_powershell(ps_uwp, timeout=8)
        launched_uwp = (res.stdout or "").strip()
        if launched_uwp:
            return f"Launched Windows app: {launched_uwp}."

        # Final executable lookup via PATH (reject arbitrary cmd.exe string launch & flag injection)
        if clean.startswith(("-", "/")):
            raise ValueError("Invalid app name.")
        binary = shutil.which(clean) or shutil.which(key)
        if binary:
            subprocess.Popen([binary], **detached_gui_popen_kwargs())
            return f"Launched {clean}."
        raise FileNotFoundError(f"Application '{clean}' not found on Windows PATH or Start Menu shortcuts.")

    elif IS_MAC:
        if clean.startswith("-"):
            raise ValueError("Invalid app name.")
        subprocess.Popen(["open", "-a", clean], **detached_gui_popen_kwargs())
        return f"Launched {clean} on macOS."
    else:
        if clean.startswith("-"):
            raise ValueError("Invalid app name.")
        binary = shutil.which(key) or shutil.which(clean)
        if not binary:
            raise FileNotFoundError(f"Application '{clean}' not found on PATH.")
        subprocess.Popen([binary], **detached_gui_popen_kwargs())
        return f"Launched {clean} on Linux."


def close_pc_app(app_name: str, force: bool = False) -> str:
    clean = app_name.strip()
    key = clean.lower()
    if not clean:
        raise ValueError("Missing appName")
    if clean.startswith(("-", "/")):
        raise ValueError("Invalid appName for termination.")

    # 1. Try graceful window close first when not forced
    if not force:
        closed_count = 0
        if gw is not None:
            try:
                wins = [w for w in gw.getAllWindows() if key in (w.title or "").lower()]
                for w in wins:
                    w.close()
                    closed_count += 1
            except Exception:
                pass
        if closed_count > 0:
            return f"Closed {closed_count} window(s) matching '{clean}'."

    # 2. Terminate via OS process name resolution
    if IS_WINDOWS:
        exe = WINDOWS_PROCESS_MAP.get(key)
        if not exe:
            exe = clean if key.endswith(".exe") else f"{clean}.exe"
        if not re.match(r"^[A-Za-z0-9._\- ]+\.exe$", exe, re.IGNORECASE):
            raise ValueError("Invalid executable name for termination.")
        cmd = ["taskkill", "/IM", exe]
        if force:
            cmd.append("/F")
        rc, _, _ = run_subprocess_safe(cmd, timeout_sec=6.0)
        if rc != 0 and not force:
            rc, _, _ = run_subprocess_safe(["taskkill", "/IM", exe, "/F"], timeout_sec=6.0)
        if rc == 0:
            return f"Closed {clean} ({exe})."
        # Fallback: match running process names via psutil if installed
        if psutil is not None:
            killed = 0
            for proc in psutil.process_iter(["name"]):
                pname = (proc.info.get("name") or "").lower()
                if key in pname:
                    try:
                        proc.kill() if force else proc.terminate()
                        killed += 1
                    except Exception:
                        pass
            if killed > 0:
                return f"Closed {killed} process(es) matching '{clean}'."
        return f"No running process matched '{clean}' ({exe})."
    else:
        flag = "-9" if force else "-15"
        run_subprocess_safe(["pkill", flag, "-f", "--", key], timeout_sec=6.0)
        return f"Closed process matching '{clean}'."


# ============================================================================
# Window Listing & Control (pygetwindow + Zero-Dependency Win32 EnumWindows)
# ============================================================================

def list_visible_windows() -> list[dict]:
    results: list[dict] = []
    if IS_WINDOWS:
        user32 = ctypes.windll.user32
        fg_hwnd = user32.GetForegroundWindow()
        EnumWindowsProc = ctypes.WINFUNCTYPE(ctypes.c_bool, ctypes.wintypes.HWND, ctypes.wintypes.LPARAM)

        def callback(hwnd, _lparam):
            if not user32.IsWindowVisible(hwnd):
                return True
            length = user32.GetWindowTextLengthW(hwnd)
            if length <= 0:
                return True
            buf = ctypes.create_unicode_buffer(length + 1)
            user32.GetWindowTextW(hwnd, buf, length + 1)
            title = buf.value.strip()
            if not title or title in ("Program Manager", "Default IME", "MSCTFIME UI"):
                return True
            rect = ctypes.wintypes.RECT()
            user32.GetWindowRect(hwnd, ctypes.byref(rect))
            w = rect.right - rect.left
            h = rect.bottom - rect.top
            if w <= 20 or h <= 20:
                return True
            results.append({
                "hwnd": int(hwnd),
                "title": title[:120],
                "x": int(rect.left),
                "y": int(rect.top),
                "width": int(w),
                "height": int(h),
                "active": int(hwnd) == int(fg_hwnd),
            })
            return True

        user32.EnumWindows(EnumWindowsProc(callback), 0)
        return results[:25]

    if gw is not None:
        try:
            active_win = gw.getActiveWindow()
            active_title = active_win.title if active_win else ""
            for w in gw.getAllWindows():
                t = (w.title or "").strip()
                if not t or w.width <= 20 or w.height <= 20:
                    continue
                results.append({
                    "title": t[:120],
                    "x": int(w.left),
                    "y": int(w.top),
                    "width": int(w.width),
                    "height": int(w.height),
                    "active": t == active_title,
                })
        except Exception:
            pass
    return results[:25]


def control_pc_window(operation: str, title: str = "") -> tuple[str, dict]:
    cmd = operation.strip().lower().replace("-", "_").replace(" ", "_")
    query = title.strip().lower()

    if cmd in ("list", "list_windows", "get_windows"):
        wins = list_visible_windows()
        clean_list = [{k: v for k, v in w.items() if k != "hwnd"} for w in wins]
        return f"Found {len(clean_list)} open desktop window(s).", {"windows": clean_list, "count": len(clean_list)}

    if IS_WINDOWS:
        user32 = ctypes.windll.user32
        target_hwnd = user32.GetForegroundWindow()
        matched_title = ""

        if query:
            wins = list_visible_windows()
            match = next((w for w in wins if query in w["title"].lower()), None)
            if match and "hwnd" in match:
                target_hwnd = match["hwnd"]
                matched_title = match["title"]

        if cmd in ("focus", "activate", "bring_to_front"):
            win32_force_foreground(target_hwnd)
            return f"Focused window '{matched_title or 'active window'}'.", {"title": matched_title}
        elif cmd == "minimize":
            user32.ShowWindow(target_hwnd, 6)  # SW_MINIMIZE
            return f"Minimized '{matched_title or 'active window'}'.", {"title": matched_title}
        elif cmd == "maximize":
            user32.ShowWindow(target_hwnd, 3)  # SW_MAXIMIZE
            return f"Maximized '{matched_title or 'active window'}'.", {"title": matched_title}
        elif cmd == "restore":
            user32.ShowWindow(target_hwnd, 9)  # SW_RESTORE
            return f"Restored '{matched_title or 'active window'}'.", {"title": matched_title}
        elif cmd in ("show_desktop", "minimize_all"):
            win32_hotkey(["win", "d"])
            return "Toggled Windows desktop (Win+D).", {}
        elif cmd == "snap_left":
            if matched_title:
                win32_force_foreground(target_hwnd)
                time.sleep(0.08)
            win32_hotkey(["win", "left"])
            return "Snapped window to left half.", {"title": matched_title}
        elif cmd == "snap_right":
            if matched_title:
                win32_force_foreground(target_hwnd)
                time.sleep(0.08)
            win32_hotkey(["win", "right"])
            return "Snapped window to right half.", {"title": matched_title}
        elif cmd in ("switch_window", "alt_tab"):
            win32_hotkey(["alt", "tab"])
            return "Switched active window (Alt+Tab).", {}
        elif cmd in ("always_on_top", "pin", "topmost"):
            # HWND_TOPMOST = -1, SWP_NOMOVE | SWP_NOSIZE = 0x0003
            user32.SetWindowPos(target_hwnd, -1, 0, 0, 0, 0, 0x0003)
            return f"Pinned '{matched_title or 'active window'}' always on top.", {"title": matched_title, "alwaysOnTop": True}
        elif cmd in ("unpin", "not_topmost", "normal_z"):
            # HWND_NOTOPMOST = -2, SWP_NOMOVE | SWP_NOSIZE = 0x0003
            user32.SetWindowPos(target_hwnd, -2, 0, 0, 0, 0, 0x0003)
            return f"Unpinned '{matched_title or 'active window'}' from always on top.", {"title": matched_title, "alwaysOnTop": False}
        elif cmd in ("close", "close_active"):
            user32.PostMessageW(target_hwnd, 0x0010, 0, 0)  # WM_CLOSE
            return f"Closed '{matched_title or 'active window'}'.", {"title": matched_title}

    if gw is not None and query:
        matches = [w for w in gw.getAllWindows() if query in (w.title or "").lower()]
        if matches:
            win = matches[0]
            if cmd == "minimize":
                win.minimize()
            elif cmd == "maximize":
                win.maximize()
            elif cmd == "restore":
                win.restore()
            elif cmd in ("close", "close_active"):
                win.close()
            else:
                try:
                    win.activate()
                except Exception:
                    win.restore()
            return f"Window '{win.title}' -> {cmd}.", {"title": win.title}

    if pyautogui is not None:
        if cmd in ("show_desktop", "minimize_all"):
            pyautogui.hotkey("win", "d")
            return "Toggled desktop.", {}
        elif cmd in ("switch_window", "alt_tab"):
            pyautogui.hotkey("alt", "tab")
            return "Switched active window.", {}
        elif cmd in ("close", "close_active"):
            pyautogui.hotkey("command" if IS_MAC else "alt", "w" if IS_MAC else "f4")
            return "Closed active window.", {}

    raise ValueError(f"Unsupported window_control operation: {cmd}")


# ============================================================================
# Precision Mouse Control (Supports Pixel & Normalized 0-1000 Coordinates)
# ============================================================================

def control_pc_mouse(params: dict) -> tuple[str, dict]:
    op = str(params.get("operation") or params.get("action") or "click").strip().lower().replace("-", "_")
    raw_x = params.get("x")
    raw_y = params.get("y")
    normalized = bool(params.get("normalized", False))
    amount = int(params.get("amount", 0) or 0)

    sw, sh = get_screen_size()

    if op in ("position", "get_position", "pos"):
        cx, cy = get_cursor_position()
        return f"Cursor at ({cx}, {cy}) on {sw}x{sh} display.", {
            "x": cx, "y": cy, "screenWidth": sw, "screenHeight": sh
        }

    x = None
    y = None
    if raw_x is not None and raw_y is not None:
        fx = float(raw_x)
        fy = float(raw_y)
        if normalized:
            x = max(0, min(sw - 1, int(round((fx / 1000.0) * sw))))
            y = max(0, min(sh - 1, int(round((fy / 1000.0) * sh))))
        else:
            x = max(0, min(sw - 1, int(round(fx))))
            y = max(0, min(sh - 1, int(round(fy))))

    if pyautogui is not None:
        if x is not None and y is not None and op != "drag":
            pyautogui.moveTo(x, y, duration=0.06)
        if op == "move":
            return f"Moved mouse to ({x}, {y}).", {"x": x, "y": y}
        elif op == "click":
            pyautogui.click()
            cx, cy = get_cursor_position()
            return f"Clicked left mouse button at ({cx}, {cy}).", {"x": cx, "y": cy}
        elif op == "double_click":
            pyautogui.doubleClick()
            cx, cy = get_cursor_position()
            return f"Double-clicked at ({cx}, {cy}).", {"x": cx, "y": cy}
        elif op == "right_click":
            pyautogui.rightClick()
            cx, cy = get_cursor_position()
            return f"Right-clicked at ({cx}, {cy}).", {"x": cx, "y": cy}
        elif op == "middle_click":
            pyautogui.middleClick()
            cx, cy = get_cursor_position()
            return f"Middle-clicked at ({cx}, {cy}).", {"x": cx, "y": cy}
        elif op == "drag":
            to_x = params.get("toX", params.get("to_x"))
            to_y = params.get("toY", params.get("to_y"))
            if to_x is None or to_y is None:
                raise ValueError("drag requires toX and toY coordinates.")
            if x is not None and y is not None:
                pyautogui.moveTo(x, y, duration=0.05)
            tx = int(round((float(to_x) / 1000.0) * sw)) if normalized else int(round(float(to_x)))
            ty = int(round((float(to_y) / 1000.0) * sh)) if normalized else int(round(float(to_y)))
            pyautogui.dragTo(tx, ty, duration=0.18, button="left")
            return f"Dragged mouse to ({tx}, {ty}).", {"toX": tx, "toY": ty}
        elif op == "scroll":
            delta = amount if amount != 0 else -400
            pyautogui.scroll(delta)
            direction = "up" if delta > 0 else "down"
            return f"Scrolled {direction} ({delta}).", {"amount": delta}
        elif op == "scroll_up":
            delta = abs(amount) if amount != 0 else 450
            pyautogui.scroll(delta)
            return f"Scrolled up ({delta}).", {"amount": delta}
        elif op == "scroll_down":
            delta = -abs(amount) if amount != 0 else -450
            pyautogui.scroll(delta)
            return f"Scrolled down ({delta}).", {"amount": delta}

    if IS_WINDOWS:
        user32 = ctypes.windll.user32
        if x is not None and y is not None:
            user32.SetCursorPos(x, y)
            time.sleep(0.03)
        cx, cy = get_cursor_position()
        if op == "move":
            return f"Moved cursor to ({cx}, {cy}).", {"x": cx, "y": cy}
        elif op == "click":
            user32.mouse_event(0x0002, 0, 0, 0, 0)
            user32.mouse_event(0x0004, 0, 0, 0, 0)
            return f"Clicked mouse at ({cx}, {cy}).", {"x": cx, "y": cy}
        elif op == "double_click":
            for _ in range(2):
                user32.mouse_event(0x0002, 0, 0, 0, 0)
                user32.mouse_event(0x0004, 0, 0, 0, 0)
                time.sleep(0.04)
            return f"Double-clicked at ({cx}, {cy}).", {"x": cx, "y": cy}
        elif op == "right_click":
            user32.mouse_event(0x0008, 0, 0, 0, 0)
            user32.mouse_event(0x0010, 0, 0, 0, 0)
            return f"Right-clicked at ({cx}, {cy}).", {"x": cx, "y": cy}
        elif op == "middle_click":
            user32.mouse_event(0x0020, 0, 0, 0, 0)
            user32.mouse_event(0x0040, 0, 0, 0, 0)
            return f"Middle-clicked at ({cx}, {cy}).", {"x": cx, "y": cy}
        elif op in ("scroll", "scroll_down", "scroll_up"):
            if op == "scroll_up":
                wheel = abs(amount) if amount != 0 else 360
            elif op == "scroll_down":
                wheel = -(abs(amount) if amount != 0 else 360)
            else:
                wheel = amount if amount != 0 else -360
            user32.mouse_event(0x0800, 0, 0, int(wheel), 0)
            return f"Scrolled mouse ({wheel}).", {"amount": wheel}

    raise RuntimeError("Install pyautogui (pip install pyautogui) for mouse control on this OS.")


# ============================================================================
# Clipboard & File Operations
# ============================================================================

def get_or_set_clipboard(operation: str, text: str = "") -> tuple[str, dict]:
    op = operation.strip().lower()
    if op in ("set", "write", "copy"):
        if pyperclip is not None:
            pyperclip.copy(text)
            return "Copied text to PC clipboard.", {"length": len(text)}
        if IS_WINDOWS:
            p = subprocess.Popen(["clip"], stdin=subprocess.PIPE, close_fds=True)
            p.communicate(input=text.encode("utf-16le"))
            return "Copied text to Windows clipboard.", {"length": len(text)}
        if IS_MAC:
            p = subprocess.Popen(["pbcopy"], stdin=subprocess.PIPE)
            p.communicate(input=text.encode("utf-8"))
            return "Copied text to macOS clipboard.", {"length": len(text)}
        raise RuntimeError("Install pyperclip (pip install pyperclip) for clipboard write.")
    else:
        if pyperclip is not None:
            val = pyperclip.paste()
            return f"Read PC clipboard ({len(val)} chars).", {"clipboard": val}
        if IS_WINDOWS:
            res = run_powershell("Get-Clipboard -Raw", timeout=5)
            val = (res.stdout or "").rstrip("\r\n")
            return f"Read Windows clipboard ({len(val)} chars).", {"clipboard": val}
        if IS_MAC:
            res = subprocess.run(["pbpaste"], capture_output=True, text=True, timeout=5)
            val = res.stdout or ""
            return f"Read macOS clipboard ({len(val)} chars).", {"clipboard": val}
        raise RuntimeError("Install pyperclip (pip install pyperclip) for clipboard read.")


def paste_unicode_text(text: str, press_enter: bool = False) -> None:
    """Pastes Unicode/Hinglish/multiline text via clipboard while preserving the prior clipboard."""
    prev_clip = None
    try:
        _, prev_data = get_or_set_clipboard("get")
        prev_clip = prev_data.get("clipboard")
    except Exception:
        prev_clip = None

    get_or_set_clipboard("set", text)
    time.sleep(0.06)
    if pyautogui is not None:
        pyautogui.hotkey("command" if IS_MAC else "ctrl", "v")
        if press_enter:
            time.sleep(0.08)
            pyautogui.press("enter")
    elif IS_WINDOWS:
        win32_hotkey(["ctrl", "v"])
        if press_enter:
            time.sleep(0.08)
            win32_press_vk(0x0D)
    else:
        raise RuntimeError("Install pyautogui (pip install pyautogui) to type text on this OS.")

    if prev_clip is not None:
        time.sleep(0.14)
        try:
            get_or_set_clipboard("set", prev_clip)
        except Exception:
            pass


_TELEGRAM_BROWSER_TOKENS = ("chrome", "microsoft edge", "edge", "firefox", "brave", "opera", "safari")
_TELEGRAM_NON_CLIENT_TOKENS = ("visual studio code", "cursor", "jarvis", ".py", ".ts", ".java", "powershell", "command prompt")
_TELEGRAM_UI_IGNORE_LABELS = {
    "telegram", "telegram desktop", "telegram web", "search", "chats", "contacts",
    "all chats", "unread", "personal", "archived chats", "saved messages", "replies",
    "global search", "messages", "chats and contacts", "recent", "clear", "close",
    "menu", "open navigation", "open navigation menu", "main menu", "new message",
    "type a message", "write a message...", "new group", "new secret chat",
    "new channel", "invite friends", "people nearby", "add contact", "mute", "unmute",
    "subscribe", "join", "broadcast", "channel", "group",
}


def _build_telegram_phonetic_key(raw: str) -> str:
    s = "".join(ch for ch in (raw or "").strip().lower() if ch.isalnum() or ch.isspace()).strip()
    if not s:
        return ""
    for src, dst in (
        ("abhat", "ovat"),
        ("bhat", "vat"),
        ("bh", "v"),
        ("ph", "f"),
        ("sh", "s"),
        ("chh", "ch"),
        ("th", "t"),
        ("dh", "d"),
        ("kh", "k"),
        ("gh", "g"),
        ("jh", "j"),
        ("oo", "u"),
        ("ee", "i"),
        ("aa", "a"),
        ("ou", "o"),
        ("au", "o"),
        ("w", "v"),
        ("y", "i"),
        ("z", "j"),
        ("o", "a"),
        ("b", "v"),
    ):
        s = s.replace(src, dst)
    out: list[str] = []
    for ch in s:
        if not out or out[-1] != ch:
            out.append(ch)
    return "".join(out)


def _compute_edit_distance(a: str, b: str) -> int:
    if a == b:
        return 0
    la, lb = len(a), len(b)
    if la == 0:
        return lb
    if lb == 0:
        return la
    prev = list(range(lb + 1))
    for i, ca in enumerate(a, start=1):
        curr = [i] + [0] * lb
        for j, cb in enumerate(b, start=1):
            cost = 0 if ca == cb else 1
            curr[j] = min(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
        prev = curr
    return prev[lb]


def _build_telegram_candidate_names(raw_name: str, extra: list | None = None) -> list[str]:
    seen: set[str] = set()
    ordered: list[str] = []

    def _add(val: str) -> None:
        clean = " ".join((val or "").lstrip("@").strip().split())
        if len(clean) < 2:
            return
        k = clean.lower()
        if k not in seen:
            seen.add(k)
            ordered.append(clean)

    _add(raw_name)
    if isinstance(extra, list):
        for item in extra:
            if isinstance(item, str):
                _add(item)

    base = " ".join((raw_name or "").lstrip("@").strip().split())
    lower = base.lower()
    if len(lower) >= 2:
        rules = (
            ("prabhat", "provat"),
            ("prabhat", "pravat"),
            ("provat", "prabhat"),
            ("pravat", "prabhat"),
            ("abhat", "ovat"),
            ("bhat", "vat"),
            ("pra", "pro"),
            ("pro", "pra"),
            ("bh", "v"),
            ("bh", "b"),
            ("v", "bh"),
            ("b", "bh"),
            ("sh", "s"),
            ("s", "sh"),
            ("ph", "f"),
            ("f", "ph"),
            ("oo", "u"),
            ("ee", "i"),
            ("aa", "a"),
        )
        seed_pool = [lower]
        for src, dst in rules:
            if src in lower:
                v = lower.replace(src, dst)
                _add(v.title())
                if len(seed_pool) < 8 and v not in seed_pool:
                    seed_pool.append(v)
        for seed in list(seed_pool):
            for src, dst in rules[:10]:
                if src in seed:
                    _add(seed.replace(src, dst).title())
                    if len(ordered) >= 12:
                        break
            if len(ordered) >= 12:
                break

    return ordered[:12]


def _extract_primary_telegram_title(raw_text: str) -> str:
    if not raw_text:
        return ""
    first_line = raw_text.splitlines()[0].strip()
    if "," in first_line:
        comma_head = first_line.split(",", 1)[0].strip()
        if comma_head:
            first_line = comma_head
    for sep in (" • ", " | ", " — ", " - "):
        idx = first_line.find(sep)
        if idx > 1:
            first_line = first_line[:idx].strip()
    tokens = first_line.split()
    if len(tokens) >= 2 and tokens[-1].upper() in ("AM", "PM", "YESTERDAY"):
        tokens = tokens[:-2] if tokens[-1].upper() in ("AM", "PM") and len(tokens) >= 3 else tokens[:-1]
        first_line = " ".join(tokens)
    lower = first_line.lower()
    for suffix in (" last seen recently", " last seen within", " online", " typing...", " typing"):
        idx = lower.find(suffix)
        if idx > 1:
            first_line = first_line[:idx].strip()
            break
    return first_line.strip()


def _is_telegram_non_person_label(norm_title: str) -> bool:
    if not norm_title or norm_title in _TELEGRAM_UI_IGNORE_LABELS:
        return True
    for prefix in ("no results", "nothing found", "no contacts", "add contact", "search for "):
        if norm_title.startswith(prefix):
            return True
    return False


def _telegram_tokens_match(a: str, b: str) -> bool:
    if not a or not b:
        return False
    if a == b:
        return True
    if len(b) >= 3 and a.startswith(b):
        return True
    if len(a) >= 3 and b.startswith(a):
        return True
    pa = _build_telegram_phonetic_key(a)
    pb = _build_telegram_phonetic_key(b)
    if pa and pa == pb:
        return True
    if len(pa) >= 4 and len(pb) >= 4 and _compute_edit_distance(pa, pb) <= 1:
        return True
    return min(len(a), len(b)) >= 4 and _compute_edit_distance(a, b) <= 1


def _score_telegram_name_match(title: str, primary: str, candidates: list[str]) -> int:
    clean_title = _extract_primary_telegram_title(title)
    if not clean_title:
        return 0
    norm_title = " ".join("".join(ch if (ch.isalnum() or ch.isspace()) else " " for ch in clean_title.lower()).split())
    if _is_telegram_non_person_label(norm_title):
        return 0

    title_tokens = [t for t in norm_title.split() if t]
    title_first = title_tokens[0] if title_tokens else norm_title
    title_phon = _build_telegram_phonetic_key(norm_title)
    title_first_phon = _build_telegram_phonetic_key(title_first)

    pool = candidates if candidates else ([primary] if primary else [])
    best = 0
    for idx, cand in enumerate(pool):
        norm_c = " ".join("".join(ch if (ch.isalnum() or ch.isspace()) else " " for ch in (cand or "").lstrip("@").lower()).split())
        if not norm_c:
            continue
        penalty = min(4, idx)
        cand_tokens = [t for t in norm_c.split() if t]
        cand_first = cand_tokens[0] if cand_tokens else norm_c
        cand_phon = _build_telegram_phonetic_key(norm_c)
        cand_first_phon = _build_telegram_phonetic_key(cand_first)

        score = 0
        if norm_title == norm_c:
            score = 100 - penalty
        elif title_phon and title_phon == cand_phon:
            score = 95 - penalty
        elif len(cand_tokens) == 1:
            if title_first == cand_first:
                score = 94 - penalty
            elif title_first_phon and title_first_phon == cand_first_phon:
                score = 91 - penalty
            elif norm_title.startswith(norm_c + " ") or norm_title.startswith(norm_c):
                score = 90 - penalty
            elif f" {norm_c} " in f" {norm_title} " or norm_title.endswith(" " + norm_c):
                score = 86 - penalty
            else:
                for tok in title_tokens:
                    if _telegram_tokens_match(tok, cand_first):
                        score = max(score, 87 - penalty)
                        break
                if score == 0 and len(title_first) >= 3 and len(cand_first) >= 3:
                    ed = _compute_edit_distance(title_first, cand_first)
                    if ed == 1:
                        score = max(score, 87 - penalty)
                    elif ed == 2 and max(len(title_first), len(cand_first)) >= 5:
                        score = max(score, 80 - penalty)
                if score == 0 and len(title_first_phon) >= 3 and len(cand_first_phon) >= 3:
                    ped = _compute_edit_distance(title_first_phon, cand_first_phon)
                    if ped == 1:
                        score = max(score, 86 - penalty)
        else:
            # Multi-word name coverage: prevent "Rahul Singh" matching when user specified "Rahul Kumar"
            matched_tokens = sum(1 for ct in cand_tokens if any(_telegram_tokens_match(tt, ct) for tt in title_tokens))
            if matched_tokens == len(cand_tokens):
                score = 96 - penalty
            elif matched_tokens > 0:
                score = 76
            elif len(norm_title) >= 4 and len(norm_c) >= 4 and _compute_edit_distance(norm_title, norm_c) <= 1:
                score = 88 - penalty

        if score > best:
            best = score
    return best


def _extract_telegram_window_chat_title(win_title: str) -> str:
    raw = (win_title or "").strip()
    if not raw:
        return ""
    if raw.startswith("(") and ")" in raw[:8]:
        raw = raw.split(")", 1)[1].strip()
    for suffix in (
        " - Google Chrome", " - Microsoft Edge", " - Brave", " - Mozilla Firefox",
        " - Opera", " – Telegram", " - Telegram", " - Telegram Web", " – Telegram Web",
    ):
        if raw.lower().endswith(suffix.lower()):
            raw = raw[: -len(suffix)].strip()
    if raw.endswith(")") and " (" in raw:
        base_part, tail = raw.rsplit(" (", 1)
        if tail[:-1].isdigit():
            raw = base_part.strip()
    if raw.lower() in ("telegram", "telegram desktop", "telegram web"):
        return ""
    return raw


def _dump_telegram_window_uia(win: dict) -> list[dict]:
    if not IS_WINDOWS or "hwnd" not in win:
        return []
    hwnd = int(win["hwnd"])
    wx = int(win.get("x", 0))
    wy = int(win.get("y", 0))
    ww = max(300, int(win.get("width", 1000)))
    wh = max(300, int(win.get("height", 700)))
    max_x = wx + ww
    min_y = wy + 30
    max_y = wy + wh - 10

    ps_script = f"""
Add-Type -AssemblyName UIAutomationClient
Add-Type -AssemblyName UIAutomationTypes
$root = [System.Windows.Automation.AutomationElement]::FromHandle([IntPtr]{hwnd})
if (-not $root) {{ Write-Output '[]'; exit }}
$all = $root.FindAll([System.Windows.Automation.TreeScope]::Descendants, [System.Windows.Automation.Condition]::TrueCondition)
$out = @()
$limit = [Math]::Min($all.Count, 280)
for ($i = 0; $i -lt $limit; $i++) {{
    try {{
        $el = $all.Item($i)
        $c = $el.Current
        if ($c.IsOffscreen) {{ continue }}
        $name = [string]$c.Name
        if ([string]::IsNullOrWhiteSpace($name)) {{ continue }}
        $r = $c.BoundingRectangle
        if ($r.Width -lt 16 -or $r.Height -lt 12 -or $r.Height -gt 140) {{ continue }}
        $cx = [int]($r.X + ($r.Width / 2))
        $cy = [int]($r.Y + ($r.Height / 2))
        if ($cx -lt {wx} -or $cx -gt {max_x} -or $cy -lt {min_y} -or $cy -gt {max_y}) {{ continue }}
        $out += @{{
            name = $name
            cx = $cx
            cy = $cy
            x = [int]$r.X
            y = [int]$r.Y
            w = [int]$r.Width
            h = [int]$r.Height
            type = [string]$c.ControlType.ProgrammaticName
        }}
    }} catch {{}}
}}
ConvertTo-Json -InputObject $out -Compress
"""
    try:
        res = run_powershell(ps_script, timeout=2)
        raw_out = (res.stdout or "").strip()
        if not raw_out:
            return []
        parsed = json.loads(raw_out)
        if isinstance(parsed, dict):
            return [parsed]
        return parsed if isinstance(parsed, list) else []
    except Exception:
        return []


def _scan_telegram_left_pane_uia(
    win: dict,
    primary: str,
    candidates: list[str],
    search_mode: bool = False,
    explicit_handle: bool = False,
    scroll_pass: int = 0,
    items: list[dict] | None = None,
) -> dict:
    """
    Analyzes the left pane of Telegram Desktop / Web from Windows UIA items.
    Strictly enforces Global Search & Messages section cutoffs in Search mode
    and returns candidate list (ordered best-first) + viewport signature + UI triggers.
    """
    if items is None:
        items = _dump_telegram_window_uia(win)

    wx = int(win.get("x", 0))
    wy = int(win.get("y", 0))
    ww = max(300, int(win.get("width", 1000)))
    wh = max(300, int(win.get("height", 700)))
    left_pane_max_x = wx + int(ww * 0.48)
    min_y = wy + 62
    max_y = wy + wh - 20

    global_header_y = 999999
    messages_header_y = 999999
    no_results = False
    contacts_trigger: dict | None = None
    menu_trigger: dict | None = None
    back_trigger: dict | None = None
    in_contacts_view = False

    left_items: list[dict] = []
    for item in items:
        cx = int(item.get("cx") or 0)
        cy = int(item.get("cy") or 0)
        if cx < wx or cx > left_pane_max_x or cy < min_y or cy > max_y:
            continue
        left_items.append(item)
        nm = str(item.get("name") or "").strip().lower()
        iy = int(item.get("y") or 0)
        if "no results" in nm or "nothing found" in nm or "no contacts" in nm:
            no_results = True
        if nm == "global search" or nm.startswith("global search"):
            global_header_y = min(global_header_y, iy)
        elif nm == "messages" or nm.startswith("messages ("):
            messages_header_y = min(messages_header_y, iy)
        if nm == "contacts" and int(item.get("w") or 0) >= 32:
            if cy <= wy + 160 and int(item.get("x") or 0) <= wx + int(ww * 0.35):
                in_contacts_view = True
            elif contacts_trigger is None:
                contacts_trigger = item
        if nm in ("open navigation menu", "main menu", "open menu", "menu", "navigation") and cy <= wy + 165:
            menu_trigger = item
        if nm in ("back", "go back", "close", "close search") and cy <= wy + 165 and cx <= wx + int(ww * 0.42):
            back_trigger = item
        if nm in ("add contact", "invite friends", "new contact"):
            in_contacts_view = True

    scored_rows: list[dict] = []
    visible_titles: list[str] = []
    needle_lower = primary.lstrip("@").strip().lower()

    for item in left_items:
        raw_name = str(item.get("name") or "").strip()
        cy = int(item.get("cy") or 0)
        cx = int(item.get("cx") or 0)
        w_val = int(item.get("w") or 0)
        if w_val < 36:
            continue
        title = _extract_primary_telegram_title(raw_name)
        norm_title = " ".join("".join(ch if (ch.isalnum() or ch.isspace()) else " " for ch in title.lower()).split())
        if not norm_title or _is_telegram_non_person_label(norm_title):
            continue
        if norm_title not in visible_titles and len(visible_titles) < 24:
            visible_titles.append(norm_title)

        if search_mode and cy > messages_header_y + 4:
            continue

        below_global = search_mode and cy >= global_header_y
        exact_handle_in_global = False
        if below_global and explicit_handle and needle_lower:
            raw_lower = raw_name.lower()
            exact_handle_in_global = (f"@{needle_lower}" in raw_lower) or (norm_title == needle_lower)

        if below_global and not exact_handle_in_global:
            continue

        raw_score = _score_telegram_name_match(raw_name, primary, candidates)
        if exact_handle_in_global:
            raw_score = max(raw_score, 99)
        if raw_score < 86:
            continue

        # Deduplicate overlapping UIA elements on the same visual row
        dup_found = False
        for existing in scored_rows:
            if abs(existing["centerY"] - cy) < 26 or (
                existing["normTitle"] == norm_title and abs(existing["centerY"] - cy) < 60
            ):
                if raw_score > existing["score"]:
                    existing["score"] = raw_score
                    existing["effectiveScore"] = raw_score + (12 if (search_mode and not below_global) else 0)
                dup_found = True
                break
        if dup_found:
            continue

        eff_score = raw_score + (12 if (search_mode and not below_global) else 0)
        scored_rows.append({
            "title": title,
            "normTitle": norm_title,
            "centerX": cx,
            "centerY": cy,
            "score": raw_score,
            "effectiveScore": eff_score,
            "scrollPass": scroll_pass,
        })

    sig_parts = visible_titles[:4] + ([visible_titles[-1]] if len(visible_titles) > 4 else [])
    return {
        "rows": scored_rows,
        "noResults": no_results,
        "globalHeaderY": global_header_y,
        "messagesHeaderY": messages_header_y,
        "contactsTrigger": contacts_trigger,
        "menuTrigger": menu_trigger,
        "backTrigger": back_trigger,
        "inContactsView": in_contacts_view,
        "signature": "|".join(sig_parts),
    }


def _find_telegram_ui_contact_row(
    win: dict,
    primary: str,
    candidates: list[str],
    search_mode: bool = False,
) -> tuple[dict | None, bool]:
    scan = _scan_telegram_left_pane_uia(win, primary, candidates, search_mode=search_mode)
    rows = scan.get("rows") or []
    if not rows:
        return None, bool(scan.get("noResults"))
    rows_sorted = sorted(rows, key=lambda r: (-r["effectiveScore"], -r["score"], r["centerY"]))
    return rows_sorted[0], bool(scan.get("noResults"))


def _dedupe_and_rank_pc_rows(all_rows: list[dict], prefer_recency: bool) -> list[dict]:
    by_norm: dict[str, dict] = {}
    for row in all_rows:
        nk = row["normTitle"]
        prev = by_norm.get(nk)
        if prev is None or row["score"] > prev["score"]:
            by_norm[nk] = row
    unique = list(by_norm.values())
    if prefer_recency:
        unique.sort(key=lambda r: (0 if r["score"] >= 98 else 1, r["scrollPass"], r["centerY"], -r["score"]))
    else:
        unique.sort(key=lambda r: (-r["effectiveScore"], -r["score"], r["centerY"]))
    return unique


def _has_pc_ambiguous_tie(ranked: list[dict]) -> bool:
    if len(ranked) < 2:
        return False
    a, b = ranked[0], ranked[1]
    if a["normTitle"] == b["normTitle"]:
        return False
    if a["score"] >= 98 and b["score"] < 92:
        return False
    return abs(int(a["effectiveScore"]) - int(b["effectiveScore"])) <= 6


def _scroll_telegram_left_pane(win: dict, wheel_delta: int = -480) -> None:
    wx = int(win.get("x", 0))
    wy = int(win.get("y", 0))
    ww = max(300, int(win.get("width", 1000)))
    wh = max(300, int(win.get("height", 700)))
    lx = wx + int(ww * 0.22)
    ly = wy + int(wh * 0.48)
    if pyautogui is not None:
        pyautogui.moveTo(lx, ly, duration=0.04)
        pyautogui.scroll(int(wheel_delta))
    elif IS_WINDOWS:
        user32 = ctypes.windll.user32
        user32.SetCursorPos(lx, ly)
        time.sleep(0.03)
        user32.mouse_event(0x0800, 0, 0, int(wheel_delta), 0)
    time.sleep(0.24)


def _verify_pc_telegram_right_header(
    win: dict,
    primary: str,
    expected_title: str,
    candidates: list[str],
) -> tuple[bool, str, bool]:
    """
    Gate 4 Header Lock & Read-Only Channel Check on PC Telegram Desktop / Web.
    Returns (header_verified, resolved_header_title, is_readonly_channel).
    """
    check_pool = list(candidates)
    if expected_title and expected_title not in check_pool:
        check_pool.append(expected_title)
    check_primary = primary or expected_title

    # Check window title bar first
    win_chat_title = _extract_telegram_window_chat_title(win.get("title") or "")
    if win_chat_title and _score_telegram_name_match(win_chat_title, check_primary, check_pool) >= 86:
        title_ok = True
        resolved = win_chat_title
    else:
        title_ok = False
        resolved = ""

    if not IS_WINDOWS or "hwnd" not in win:
        return title_ok, (resolved or expected_title or check_primary), False

    items = _dump_telegram_window_uia(win)
    wx = int(win.get("x", 0))
    wy = int(win.get("y", 0))
    ww = max(300, int(win.get("width", 1000)))
    wh = max(300, int(win.get("height", 700)))
    right_min_x = wx + int(ww * 0.40)
    header_max_y = wy + min(145, int(wh * 0.22))
    bottom_min_y = wy + wh - 115

    best_hdr_score = 0
    best_hdr_title = resolved
    readonly_channel = False
    saw_composer = False

    for item in items:
        cx = int(item.get("cx") or 0)
        cy = int(item.get("cy") or 0)
        if cx < right_min_x:
            continue
        nm = str(item.get("name") or "").strip()
        nm_lower = nm.lower()
        tp = str(item.get("type") or "").lower()

        if cy <= header_max_y:
            sc = _score_telegram_name_match(nm, check_primary, check_pool)
            if sc > best_hdr_score:
                best_hdr_score = sc
                best_hdr_title = _extract_primary_telegram_title(nm) or best_hdr_title

        if cy >= bottom_min_y:
            if nm_lower in ("mute", "unmute", "subscribe", "join", "join channel"):
                readonly_channel = True
            if nm_lower.startswith("write a message") or nm_lower == "message" or "edit" in tp:
                saw_composer = True

    if saw_composer:
        readonly_channel = False

    verified = title_ok or best_hdr_score >= 86
    return verified, (best_hdr_title or expected_title or check_primary), readonly_channel


def _score_telegram_window(win: dict) -> int:
    title = (win.get("title") or "").strip().lower()
    if "telegram" not in title:
        return 0
    if any(tok in title for tok in _TELEGRAM_NON_CLIENT_TOKENS):
        return 0
    if title == "telegram" or title == "telegram desktop" or title.startswith("telegram ("):
        return 4
    is_browser = any(b in title for b in _TELEGRAM_BROWSER_TOKENS)
    if not is_browser and (title.endswith("– telegram") or title.endswith("- telegram") or "telegram desktop" in title):
        return 3
    if is_browser and ("telegram" in title):
        return 2
    return 1 if not is_browser else 0


def _find_telegram_window() -> dict | None:
    best: dict | None = None
    best_score = 0
    for w in list_visible_windows():
        score = _score_telegram_window(w)
        if score <= 0:
            continue
        effective = score * 10 + (1 if w.get("active") else 0)
        if effective > best_score:
            best_score = effective
            best = w
    return best


def _launch_or_restore_pc_telegram() -> None:
    if IS_WINDOWS:
        candidates = [
            os.path.expandvars(r"%AppData%\Telegram Desktop\Telegram.exe"),
            os.path.expandvars(r"%LocalAppData%\Telegram Desktop\Telegram.exe"),
            os.path.expandvars(r"%ProgramFiles%\Telegram Desktop\Telegram.exe"),
        ]
        for exe_path in candidates:
            if exe_path and os.path.isfile(exe_path):
                try:
                    subprocess.Popen([exe_path])
                    return
                except Exception:
                    pass
    launch_pc_app("telegram")


def _focus_telegram_window(win: dict) -> dict:
    if IS_WINDOWS and "hwnd" in win:
        win32_force_foreground(int(win["hwnd"]))
        time.sleep(0.18)
        refreshed = _find_telegram_window()
        if refreshed:
            return refreshed
        return win
    if gw is not None:
        try:
            title_lower = (win.get("title") or "").lower()
            matches = [w for w in gw.getAllWindows() if (w.title or "").strip().lower() == title_lower]
            if matches:
                try:
                    matches[0].restore()
                except Exception:
                    pass
                try:
                    matches[0].activate()
                except Exception:
                    pass
                time.sleep(0.18)
                refreshed = _find_telegram_window()
                if refreshed:
                    return refreshed
        except Exception:
            pass
    return win


def _clear_focused_search_input() -> None:
    if pyautogui is not None:
        pyautogui.hotkey("command" if IS_MAC else "ctrl", "a")
        time.sleep(0.04)
        pyautogui.press("backspace")
    elif IS_WINDOWS:
        win32_hotkey(["ctrl", "a"])
        time.sleep(0.04)
        win32_press_vk(0x08)
    time.sleep(0.05)


def _press_escape_in_telegram() -> None:
    if pyautogui is not None:
        pyautogui.press("escape")
    elif IS_WINDOWS:
        win32_press_vk(0x1B)
    time.sleep(0.22)


def _open_pc_telegram_contacts(win: dict, is_web_client: bool, initial_scan: dict) -> bool:
    if initial_scan.get("inContactsView"):
        return True
    trigger = initial_scan.get("contactsTrigger")
    if trigger:
        _click_screen_point(trigger["centerX" if "centerX" in trigger else "cx"], trigger["centerY" if "centerY" in trigger else "cy"])
        time.sleep(0.45)
        check = _scan_telegram_left_pane_uia(win, "", [], search_mode=False)
        if check.get("inContactsView"):
            return True

    menu_btn = initial_scan.get("menuTrigger")
    if menu_btn:
        _click_screen_point(menu_btn["cx"], menu_btn["cy"])
    else:
        mx = int(win["x"] + 28)
        my = int(win["y"] + (116 if is_web_client else 58))
        _click_screen_point(mx, my)
    time.sleep(0.42)

    menu_scan = _scan_telegram_left_pane_uia(win, "", [], search_mode=False)
    contacts_btn = menu_scan.get("contactsTrigger")
    if contacts_btn:
        _click_screen_point(contacts_btn["cx"], contacts_btn["cy"])
        time.sleep(0.45)
        return True

    # Fallback: scan full UIA items for "Contacts" in drawer overlay
    for item in _dump_telegram_window_uia(win):
        if str(item.get("name") or "").strip().lower() == "contacts":
            _click_screen_point(int(item["cx"]), int(item["cy"]))
            time.sleep(0.45)
            return True

    _press_escape_in_telegram()
    return False


def send_pc_telegram_message(params: dict) -> tuple[str, dict]:
    message = str(params.get("message") or params.get("text") or params.get("reply") or "").strip()
    if not message:
        raise ValueError("Missing message text for send_telegram.")

    recipient = str(
        params.get("recipient")
        or params.get("contact")
        or params.get("contactName")
        or params.get("contact_name")
        or params.get("username")
        or ""
    ).strip()

    win = _find_telegram_window()
    if win is None:
        _launch_or_restore_pc_telegram()
        deadline = time.monotonic() + 5.0
        while time.monotonic() < deadline:
            time.sleep(0.25)
            win = _find_telegram_window()
            if win is not None:
                break

    if win is None:
        raise RuntimeError(
            "Telegram Desktop window could not be found on PC. Open Telegram Desktop or Telegram Web on your PC first."
        )

    win = _focus_telegram_window(win)
    title_lower = (win.get("title") or "").lower()
    is_web_client = any(b in title_lower for b in _TELEGRAM_BROWSER_TOKENS)

    clean_recipient = recipient.lstrip("@").strip()
    explicit_handle = recipient.startswith("@") or (" " not in recipient and "_" in recipient and len(clean_recipient) >= 4)
    candidate_names = _build_telegram_candidate_names(clean_recipient, params.get("candidateNames"))

    def _safe_stop_payload(status_code: str, msg_text: str, stage: str, cands: list[str] | None = None) -> tuple[str, dict]:
        return msg_text, {
            "recipient": recipient,
            "matchedContact": "",
            "matchStage": stage,
            "status": status_code,
            "candidates": cands or [],
            "candidateNames": candidate_names[:6],
            "windowTitle": win.get("title", ""),
            "sent": False,
            "isWebClient": is_web_client,
        }

    def _complete_send_with_gate4(expected_title: str, stage: str) -> tuple[str, dict]:
        time.sleep(0.32)
        refreshed = _find_telegram_window() or win
        hdr_ok, hdr_title, is_readonly = _verify_pc_telegram_right_header(
            refreshed, clean_recipient, expected_title, candidate_names
        )
        if is_readonly:
            return _safe_stop_payload(
                "channel_readonly",
                "That Telegram chat is a read-only broadcast channel and cannot receive messages.",
                stage,
            )
        if clean_recipient and not hdr_ok:
            return _safe_stop_payload(
                "header_mismatch",
                f'Safety stop: Opened PC Telegram chat header did not match "{clean_recipient}". No message was sent.',
                stage,
            )

        composer_x = int(refreshed["x"] + refreshed["width"] * 0.60)
        composer_y = int(refreshed["y"] + refreshed["height"] - max(28, min(46, int(refreshed["height"] * 0.045))))
        _click_screen_point(composer_x, composer_y)
        time.sleep(0.14)
        paste_unicode_text(message, press_enter=True)
        final_label = hdr_title or expected_title or clean_recipient or refreshed.get("title", "Telegram")
        return f"Sent Telegram message to {final_label} on PC ({stage}).", {
            "recipient": recipient,
            "matchedContact": final_label,
            "matchStage": stage,
            "status": "sent",
            "candidateNames": candidate_names[:6],
            "windowTitle": refreshed.get("title", ""),
            "sent": True,
            "isWebClient": is_web_client,
        }

    # Mode without explicit recipient: reply in currently open chat
    if not clean_recipient:
        return _complete_send_with_gate4("", "current_open_chat")

    # ---------------------------------------------------------------------
    # GATE 0: Check if the currently active chat already matches
    # ---------------------------------------------------------------------
    hdr_ok, hdr_title, is_readonly = _verify_pc_telegram_right_header(win, clean_recipient, "", candidate_names)
    if hdr_ok and not is_readonly:
        return _complete_send_with_gate4(hdr_title or clean_recipient, "active_chat_header")

    # Clean out any leftover search text or Contacts overlay before Gate 1
    initial_scan = _scan_telegram_left_pane_uia(win, clean_recipient, candidate_names, search_mode=False)
    if initial_scan.get("inContactsView") or initial_scan.get("backTrigger"):
        _press_escape_in_telegram()
        initial_scan = _scan_telegram_left_pane_uia(win, clean_recipient, candidate_names, search_mode=False)

    # ---------------------------------------------------------------------
    # GATE 1: Scan & Scroll up to 4 Screens of Main Chats (Recency Priority)
    # ---------------------------------------------------------------------
    main_pool: list[dict] = []
    prev_sig = ""
    for scroll_pass in range(4):
        scan = initial_scan if scroll_pass == 0 else _scan_telegram_left_pane_uia(
            win, clean_recipient, candidate_names, search_mode=False, explicit_handle=explicit_handle, scroll_pass=scroll_pass
        )
        rows = scan.get("rows") or []
        main_pool.extend(rows)
        if rows:
            ranked_page = _dedupe_and_rank_pc_rows(rows, prefer_recency=True)
            top = ranked_page[0]
            if top["score"] >= 88:
                _click_screen_point(top["centerX"], top["centerY"])
                return _complete_send_with_gate4(
                    top["title"],
                    "main_chats_recent" if scroll_pass == 0 else "main_chats_scrolled",
                )
        sig = scan.get("signature") or ""
        if sig and sig == prev_sig:
            break
        prev_sig = sig
        if scroll_pass < 3:
            _scroll_telegram_left_pane(win, -520)

    if main_pool:
        _scroll_telegram_left_pane(win, 2400)
        chosen_main = _dedupe_and_rank_pc_rows(main_pool, prefer_recency=True)[0]
        for seek in range(4):
            seek_scan = _scan_telegram_left_pane_uia(
                win, clean_recipient, candidate_names, search_mode=False, explicit_handle=explicit_handle, scroll_pass=seek
            )
            hit = next((r for r in (seek_scan.get("rows") or []) if r["normTitle"] == chosen_main["normTitle"]), None)
            if hit:
                _click_screen_point(hit["centerX"], hit["centerY"])
                return _complete_send_with_gate4(hit["title"], "main_chats_recent")
            if seek < 3:
                _scroll_telegram_left_pane(win, -520)
    _scroll_telegram_left_pane(win, 2400)

    # ---------------------------------------------------------------------
    # GATE 2: Navigate to Telegram Contacts & Scroll up to 5 Screens
    # ---------------------------------------------------------------------
    contacts_opened = _open_pc_telegram_contacts(win, is_web_client, initial_scan)
    if contacts_opened:
        contacts_pool: list[dict] = []
        prev_sig = ""
        for scroll_pass in range(5):
            c_scan = _scan_telegram_left_pane_uia(
                win, clean_recipient, candidate_names, search_mode=False, explicit_handle=explicit_handle, scroll_pass=scroll_pass
            )
            contacts_pool.extend(c_scan.get("rows") or [])
            sig = c_scan.get("signature") or ""
            if sig and sig == prev_sig:
                break
            prev_sig = sig
            if scroll_pass < 4:
                _scroll_telegram_left_pane(win, -520)

        ranked_contacts = _dedupe_and_rank_pc_rows(contacts_pool, prefer_recency=False)
        if ranked_contacts:
            if _has_pc_ambiguous_tie(ranked_contacts):
                cand_list = [r["title"] for r in ranked_contacts[:4]]
                _press_escape_in_telegram()
                return _safe_stop_payload(
                    "ambiguous",
                    f'Multiple matching Telegram contacts found ({", ".join(cand_list)}). Please specify the exact full name before sending.',
                    "telegram_contacts",
                    cand_list,
                )

            chosen_contact = ranked_contacts[0]
            _scroll_telegram_left_pane(win, 2800)
            for seek in range(5):
                s_scan = _scan_telegram_left_pane_uia(
                    win, clean_recipient, candidate_names, search_mode=False, explicit_handle=explicit_handle, scroll_pass=seek
                )
                hit = next((r for r in (s_scan.get("rows") or []) if r["normTitle"] == chosen_contact["normTitle"]), None)
                if hit:
                    _click_screen_point(hit["centerX"], hit["centerY"])
                    return _complete_send_with_gate4(hit["title"], "telegram_contacts")
                if seek < 4:
                    _scroll_telegram_left_pane(win, -520)

        _press_escape_in_telegram()

    # ---------------------------------------------------------------------
    # GATE 3: Safe Personal Search Fallback (Strictly ABOVE Global Search & Messages)
    # ZERO blind Enter key fallback!
    # ---------------------------------------------------------------------
    if is_web_client:
        search_x = int(win["x"] + win["width"] * 0.14)
        search_y = int(win["y"] + min(155, max(105, int(win["height"] * 0.14))))
        _click_screen_point(search_x, search_y)
        time.sleep(0.16)
        _clear_focused_search_input()
    else:
        if pyautogui is not None:
            pyautogui.hotkey("command" if IS_MAC else "ctrl", "k")
        elif IS_WINDOWS:
            win32_hotkey(["ctrl", "k"])
        time.sleep(0.22)
        _clear_focused_search_input()

    search_queries: list[str] = [clean_recipient]
    for cand in candidate_names[1:]:
        if cand.lower() != clean_recipient.lower() and cand not in search_queries:
            search_queries.append(cand)
            if len(search_queries) >= 2:
                break

    for q_idx, q_str in enumerate(search_queries):
        if q_idx > 0:
            _clear_focused_search_input()
        paste_unicode_text(q_str, press_enter=False)
        time.sleep(0.65)

        s_scan = _scan_telegram_left_pane_uia(
            win, clean_recipient, candidate_names, search_mode=True, explicit_handle=explicit_handle, scroll_pass=q_idx
        )
        s_rows = s_scan.get("rows") or []
        if s_rows:
            ranked_search = _dedupe_and_rank_pc_rows(s_rows, prefer_recency=False)
            if _has_pc_ambiguous_tie(ranked_search):
                cand_list = [r["title"] for r in ranked_search[:4]]
                _press_escape_in_telegram()
                return _safe_stop_payload(
                    "ambiguous",
                    f'Multiple matching personal Telegram search results found ({", ".join(cand_list)}). Please specify the exact full name before sending.',
                    "telegram_personal_search",
                    cand_list,
                )

            winner = ranked_search[0]
            _click_screen_point(winner["centerX"], winner["centerY"])
            return _complete_send_with_gate4(
                winner["title"],
                "telegram_personal_search" if q_idx == 0 else "telegram_personal_search_phonetic",
            )

    _press_escape_in_telegram()
    return _safe_stop_payload(
        "not_found",
        f'Could not find a verified Telegram chat or contact for "{clean_recipient}" in Main Chats, Telegram Contacts, or Personal Search on PC. No message was sent.',
        "not_found",
    )


def resolve_user_path(raw_path: str) -> Path:
    clean = raw_path.strip() or "Desktop"
    home = Path.home().resolve(strict=False)
    lower = clean.lower().strip("/\\")
    special = {
        "desktop": home / "Desktop",
        "downloads": home / "Downloads",
        "download": home / "Downloads",
        "documents": home / "Documents",
        "docs": home / "Documents",
        "pictures": home / "Pictures",
        "music": home / "Music",
        "videos": home / "Videos",
        "home": home,
        "~": home,
    }
    if lower in special:
        return special[lower]
    for prefix, base_dir in special.items():
        if lower.startswith(prefix + "/") or lower.startswith(prefix + "\\"):
            remainder = clean[len(prefix) + 1 :]
            return validate_safe_path(
                remainder,
                allowed_root=base_dir,
                allow_absolute=False,
                check_sensitive=True,
            )
    expanded = os.path.expanduser(os.path.expandvars(clean))
    return validate_safe_path(
        expanded,
        allowed_root=None,
        allow_absolute=True,
        check_sensitive=True,
    ) if (os.path.isabs(expanded) or re.match(r"^[A-Za-z]:[\\/]", expanded)) else validate_safe_path(
        expanded,
        allowed_root=home,
        allow_absolute=False,
        check_sensitive=True,
    )


def perform_file_operation(params: dict) -> tuple[str, dict]:
    op = str(params.get("operation", "open_path")).strip().lower().replace("-", "_")
    raw_path = str(params.get("path", "Desktop")).strip()
    query = str(params.get("query", "")).strip()
    content = str(params.get("content", ""))
    destination = str(params.get("destination") or params.get("newPath") or params.get("new_path") or "").strip()

    target = resolve_user_path(raw_path)

    if op in ("exists", "check", "stat"):
        ex = target.exists()
        kind = "folder" if target.is_dir() else ("file" if target.is_file() else "missing")
        size = target.stat().st_size if ex and target.is_file() else 0
        return (
            f"{target.name} exists ({kind})." if ex else f"Path does not exist: {target}",
            {"exists": ex, "type": kind, "sizeBytes": size, "path": str(target)},
        )

    elif op in ("open_path", "open"):
        if not target.exists():
            raise FileNotFoundError(f"Path does not exist: {target}")
        if IS_WINDOWS:
            os.startfile(str(target))  # type: ignore[attr-defined]
        elif IS_MAC:
            subprocess.Popen(["open", str(target)])
        else:
            subprocess.Popen(["xdg-open", str(target)])
        return f"Opened {target} on PC.", {"path": str(target)}

    elif op in ("list_dir", "list"):
        if not target.exists() or not target.is_dir():
            raise FileNotFoundError(f"Directory not found: {target}")
        entries = []
        for item in sorted(target.iterdir(), key=lambda x: (not x.is_dir(), x.name.lower()))[:80]:
            try:
                size_bytes = item.stat().st_size if item.is_file() else 0
            except Exception:
                size_bytes = 0
            entries.append({
                "name": item.name,
                "type": "folder" if item.is_dir() else "file",
                "sizeBytes": size_bytes,
            })
        return f"Listed {len(entries)} items in {target.name}.", {"path": str(target), "items": entries}

    elif op in ("search_files", "search"):
        if not target.exists() or not target.is_dir():
            target = Path.home()
        if not query:
            raise ValueError("Missing query for search_files.")
        matches = []
        q_lower = query.lower()
        skip_dirs = {"node_modules", ".git", "AppData", "__pycache__", "$Recycle.Bin", "Windows"}
        for root, dirs, files in os.walk(str(target)):
            dirs[:] = [d for d in dirs if d not in skip_dirs]
            for name in files + dirs:
                if q_lower in name.lower():
                    matches.append(os.path.join(root, name))
                    if len(matches) >= 30:
                        break
            if len(matches) >= 30:
                break
        return f"Found {len(matches)} match(es) for '{query}' in {target.name}.", {"matches": matches}

    elif op in ("create_folder", "mkdir"):
        target.mkdir(parents=True, exist_ok=True)
        return f"Created folder {target}.", {"path": str(target)}

    elif op in ("read_text", "read"):
        if not target.exists() or not target.is_file():
            raise FileNotFoundError(f"File not found: {target}")
        text_data = target.read_text(encoding="utf-8", errors="replace")[:6000]
        return f"Read {target.name} ({len(text_data)} chars).", {"path": str(target), "content": text_data}

    elif op in ("write_text", "write"):
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8")
        return f"Saved file {target} ({len(content)} chars).", {"path": str(target)}

    elif op in ("rename", "move"):
        if not target.exists():
            raise FileNotFoundError(f"Source path not found: {target}")
        if not destination:
            raise ValueError("Missing destination path for rename/move.")
        dest_path = resolve_user_path(destination)
        dest_path.parent.mkdir(parents=True, exist_ok=True)
        shutil.move(str(target), str(dest_path))
        return f"Moved {target.name} to {dest_path}.", {"from": str(target), "to": str(dest_path)}

    elif op in ("delete", "trash", "recycle"):
        if not target.exists():
            raise FileNotFoundError(f"Path not found: {target}")
        if IS_WINDOWS:
            safe_p = str(target).replace("'", "''")
            method = "DeleteDirectory" if target.is_dir() else "DeleteFile"
            ps_recycle = (
                "Add-Type -AssemblyName Microsoft.VisualBasic; "
                f"[Microsoft.VisualBasic.FileIO.FileSystem]::{method}('{safe_p}', 'OnlyErrorDialogs', 'SendToRecycleBin')"
            )
            run_powershell(ps_recycle, timeout=10)
            return f"Moved {target.name} to Recycle Bin.", {"path": str(target), "recycled": True}
        if target.is_dir():
            shutil.rmtree(target)
        else:
            target.unlink()
        return f"Deleted {target}.", {"path": str(target)}

    raise ValueError(f"Unsupported file operation: {op}")


# ============================================================================
# Action Dispatcher
# ============================================================================

def dispatch_bridge_action(action: str, params: dict) -> tuple[str, dict, str | None]:
    """Executes a PC automation action and returns (message, data_dict, optional_base64_jpeg)."""
    action = str(action or "").strip().lower()

    if action == "open_pc_app":
        app_name = str(params.get("appName") or params.get("app_name") or params.get("app") or "").strip()
        msg = launch_pc_app(app_name)
        return msg, {"appName": app_name}, None

    elif action == "close_pc_app":
        app_name = str(params.get("appName") or params.get("app_name") or params.get("app") or "").strip()
        force = bool(params.get("force", False))
        msg = close_pc_app(app_name, force=force)
        return msg, {"appName": app_name, "force": force}, None

    elif action == "open_url":
        url = str(params.get("url") or "").strip()
        if not url:
            raise ValueError("Missing url")
        if not url.startswith(("http://", "https://")):
            url = f"https://{url}"
        webbrowser.open(url)
        return f"Opened {url} in default PC browser.", {"url": url}, None

    elif action == "window_control":
        op = str(params.get("operation") or params.get("command") or "list")
        title = str(params.get("title") or "")
        msg, data = control_pc_window(op, title)
        return msg, {"operation": op, **data}, None

    elif action == "mouse_control":
        msg, data = control_pc_mouse(params)
        return msg, data, None

    elif action == "pc_inspect_screen":
        _, b64, sw, sh = capture_screenshot_base64(save_to_disk=False)
        cx, cy = get_cursor_position()
        wins = list_visible_windows()
        active_win = next((w["title"] for w in wins if w.get("active")), "")
        compact_wins = [
            {
                "title": w["title"],
                "x": w["x"],
                "y": w["y"],
                "width": w["width"],
                "height": w["height"],
                "active": w.get("active", False),
            }
            for w in wins[:15]
        ]
        summary = (
            f"Captured live PC screen ({sw}x{sh}). Active window: {active_win or 'Desktop'} "
            f"({len(compact_wins)} open windows)."
        )
        return summary, {
            "screenWidth": sw,
            "screenHeight": sh,
            "cursor": {"x": cx, "y": cy},
            "activeWindow": active_win,
            "openWindows": compact_wins,
        }, b64

    elif action == "take_pc_screenshot":
        save_to_disk = bool(params.get("save", False))
        shot_path, b64, sw, sh = capture_screenshot_base64(save_to_disk=save_to_disk)
        msg = f"Captured live PC screen ({sw}x{sh})" + (f" and saved to {shot_path}" if shot_path else ".")
        return msg, {"path": shot_path, "screenWidth": sw, "screenHeight": sh}, b64

    elif action == "system_control":
        cmd = str(params.get("command") or params.get("action") or "").strip().lower().replace("-", "_")
        val = params.get("value")

        if cmd in ("set_volume", "volume_set") and val is not None:
            msg = win32_set_volume_percent(int(val))
            return msg, {"command": cmd, "value": int(val)}, None
        elif cmd == "volume_up":
            if IS_WINDOWS:
                for _ in range(5):
                    win32_press_vk(0xAF)
            elif IS_MAC:
                subprocess.Popen(["osascript", "-e", "set volume output volume ((output volume of (get volume settings)) + 10)"])
            elif pyautogui:
                pyautogui.press("volumeup", presses=5)
            else:
                subprocess.Popen(["pactl", "set-sink-volume", "@DEFAULT_SINK@", "+10%"])
            return "Increased PC system volume.", {}, None
        elif cmd == "volume_down":
            if IS_WINDOWS:
                for _ in range(5):
                    win32_press_vk(0xAE)
            elif IS_MAC:
                subprocess.Popen(["osascript", "-e", "set volume output volume ((output volume of (get volume settings)) - 10)"])
            elif pyautogui:
                pyautogui.press("volumedown", presses=5)
            else:
                subprocess.Popen(["pactl", "set-sink-volume", "@DEFAULT_SINK@", "-10%"])
            return "Decreased PC system volume.", {}, None
        elif cmd in ("mute", "volume_mute"):
            return win32_set_mute(None), {}, None
        elif cmd == "unmute":
            return win32_set_mute(False), {}, None
        elif cmd in ("media_play_pause", "play_pause", "media_play", "media_pause"):
            if IS_WINDOWS:
                win32_press_vk(0xB3)
            elif pyautogui:
                pyautogui.press("playpause")
            return "Toggled PC media Play/Pause.", {}, None
        elif cmd in ("media_next", "next_track"):
            if IS_WINDOWS:
                win32_press_vk(0xB0)
            elif pyautogui:
                pyautogui.press("nexttrack")
            return "Skipped to next media track.", {}, None
        elif cmd in ("media_previous", "media_prev", "prev_track", "previous_track"):
            if IS_WINDOWS:
                win32_press_vk(0xB1)
            elif pyautogui:
                pyautogui.press("prevtrack")
            return "Returned to previous media track.", {}, None
        elif cmd in ("set_brightness", "brightness_set") and val is not None:
            msg = win32_set_brightness(int(val))
            return msg, {"brightness": int(val)}, None
        elif cmd == "brightness_up":
            cur = get_current_brightness()
            nxt = min(100, (cur if cur is not None else 55) + 15)
            msg = win32_set_brightness(nxt)
            return msg, {"brightness": nxt}, None
        elif cmd == "brightness_down":
            cur = get_current_brightness()
            nxt = max(10, (cur if cur is not None else 55) - 15)
            msg = win32_set_brightness(nxt)
            return msg, {"brightness": nxt}, None
        elif cmd == "screenshot":
            shot_path, b64, sw, sh = capture_screenshot_base64(save_to_disk=True)
            return f"Saved PC screenshot ({sw}x{sh}) to {shot_path}.", {"path": shot_path, "screenWidth": sw, "screenHeight": sh}, b64
        elif cmd == "show_desktop":
            msg, data = control_pc_window("show_desktop")
            return msg, data, None
        elif cmd == "lock":
            if IS_WINDOWS:
                ctypes.windll.user32.LockWorkStation()
            elif IS_MAC:
                subprocess.Popen(["pmset", "displaysleepnow"])
            else:
                subprocess.Popen(["loginctl", "lock-session"])
            return "Locked workstation.", {}, None
        elif cmd == "sleep":
            if IS_WINDOWS:
                subprocess.Popen(["rundll32.exe", "powrprof.dll,SetSuspendState", "0,1,0"])
            elif IS_MAC:
                subprocess.Popen(["pmset", "sleepnow"])
            else:
                subprocess.Popen(["systemctl", "suspend"])
            return "Put PC to sleep.", {}, None
        elif cmd == "hibernate":
            if IS_WINDOWS:
                subprocess.Popen(["shutdown", "/h"])
            elif IS_MAC:
                subprocess.Popen(["pmset", "sleepnow"])
            else:
                subprocess.Popen(["systemctl", "hibernate"])
            return "Put PC into hibernation.", {}, None
        elif cmd in ("list_processes", "top_processes", "processes"):
            procs_out = []
            if psutil is not None:
                for p in psutil.process_iter(["pid", "name", "cpu_percent", "memory_info"]):
                    try:
                        mem_mb = round((p.info["memory_info"].rss if p.info.get("memory_info") else 0) / (1024 * 1024), 1)
                        procs_out.append({
                            "pid": p.info["pid"],
                            "name": p.info["name"] or "unknown",
                            "cpuPercent": p.info.get("cpu_percent") or 0.0,
                            "memoryMb": mem_mb,
                        })
                    except Exception:
                        pass
                procs_out.sort(key=lambda x: (x["memoryMb"], x["cpuPercent"]), reverse=True)
                top_procs = procs_out[:20]
                names_preview = ", ".join(f"{x['name']} ({x['memoryMb']}MB)" for x in top_procs[:6])
                return f"Top running PC processes: {names_preview}.", {"processes": top_procs}, None
            elif IS_WINDOWS:
                _, out_txt, _ = run_subprocess_safe(["tasklist", "/FO", "CSV", "/NH"], timeout_sec=6.0)
                lines = [ln.strip() for ln in (out_txt or "").splitlines() if ln.strip()][:20]
                return f"Listed {len(lines)} running Windows processes.", {"raw": lines}, None
            else:
                _, out_txt, _ = run_subprocess_safe(["ps", "-eo", "pid,comm,%mem,%cpu", "--sort=-%mem"], timeout_sec=6.0)
                lines = [ln.strip() for ln in (out_txt or "").splitlines() if ln.strip()][:20]
                return f"Listed {len(lines)} running processes.", {"raw": lines}, None
        elif cmd == "kill_process":
            target_proc = str(params.get("target") or params.get("appName") or params.get("name") or val or "").strip()
            if not target_proc:
                raise ValueError("Provide a process name or PID to terminate.")
            if target_proc.isdigit():
                pid_num = int(target_proc)
                if pid_num <= 0 or pid_num == os.getpid():
                    raise ValueError("Refused to terminate invalid or self PID.")
                if psutil is not None:
                    psutil.Process(pid_num).kill()
                    return f"Terminated process PID {pid_num}.", {"pid": pid_num}, None
                elif IS_WINDOWS:
                    run_subprocess_safe(["taskkill", "/PID", str(pid_num), "/F"], timeout_sec=5.0)
                    return f"Terminated Windows PID {pid_num}.", {"pid": pid_num}, None
                else:
                    run_subprocess_safe(["kill", "-9", str(pid_num)], timeout_sec=5.0)
                    return f"Terminated PID {pid_num}.", {"pid": pid_num}, None
            msg = close_pc_app(target_proc, force=True)
            return msg, {"target": target_proc}, None
        elif cmd in ("network_info", "ip_address", "network_status"):
            local_ips = []
            try:
                s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
                s.connect(("8.8.8.8", 80))
                local_ips.append(s.getsockname()[0])
                s.close()
            except Exception:
                pass
            if not local_ips:
                try:
                    local_ips = [ip for ip in socket.gethostbyname_ex(STATIC_HOSTNAME)[2] if not ip.startswith("127.")]
                except Exception:
                    pass
            net_payload = {
                "hostname": STATIC_HOSTNAME,
                "localIps": local_ips,
                "bridgeUrl": f"http://{local_ips[0]}:{PORT}" if local_ips else f"http://127.0.0.1:{PORT}",
            }
            return (
                f"PC Host: {STATIC_HOSTNAME} | LAN IP: {', '.join(local_ips) or '127.0.0.1'} (Port {PORT}).",
                net_payload,
                None,
            )
        elif cmd == "empty_recycle_bin":
            if IS_WINDOWS:
                ctypes.windll.shell32.SHEmptyRecycleBinW(None, None, 1 | 2 | 4)
            return "Emptied Recycle Bin.", {}, None
        elif cmd == "task_manager":
            if IS_WINDOWS:
                subprocess.Popen(["taskmgr.exe"])
            return "Opened Task Manager.", {}, None
        elif cmd in ("wifi_settings", "bluetooth_settings", "display_settings", "sound_settings", "battery_settings"):
            return launch_pc_app(cmd.replace("_", " ")), {}, None
        elif cmd == "shutdown":
            if IS_WINDOWS:
                subprocess.Popen(["shutdown", "/s", "/t", "5"])
            else:
                subprocess.Popen(["shutdown", "-h", "now"])
            return "System shutdown initiated (5s).", {}, None
        elif cmd == "restart":
            if IS_WINDOWS:
                subprocess.Popen(["shutdown", "/r", "/t", "5"])
            else:
                subprocess.Popen(["shutdown", "-r", "now"])
            return "System restart initiated (5s).", {}, None
        else:
            raise ValueError(f"Unsupported system_control command: {cmd}")

    elif action == "type_text":
        text = str(params.get("text", ""))
        press_enter = bool(params.get("pressEnter", params.get("press_enter", False)))
        if not text:
            raise ValueError("Missing text to type.")

        if pyautogui is not None and all(32 <= ord(c) < 127 for c in text) and len(text) <= 80:
            pyautogui.write(text, interval=0.012)
            if press_enter:
                pyautogui.press("enter")
            return f"Typed {len(text)} character(s) on PC.", {}, None

        paste_unicode_text(text, press_enter=press_enter)
        return f"Typed {len(text)} character(s) into active PC window.", {}, None

    elif action == "send_telegram":
        msg, data = send_pc_telegram_message(params)
        return msg, data, None

    elif action == "press_hotkey":
        raw_keys = params.get("keys") or []
        if isinstance(raw_keys, str):
            raw_keys = [k.strip() for k in raw_keys.replace("+", " ").split() if k.strip()]
        keys = [str(k).strip().lower() for k in raw_keys if str(k).strip()]
        if not keys:
            raise ValueError("Missing keys for press_hotkey.")
        if pyautogui is not None:
            normalized_keys = ["win" if k in ("windows", "meta", "super") else k for k in keys]
            pyautogui.hotkey(*normalized_keys)
            return f"Pressed shortcut: {' + '.join(keys)}.", {"keys": keys}, None
        if IS_WINDOWS and win32_hotkey(keys):
            return f"Pressed Windows shortcut: {' + '.join(keys)}.", {"keys": keys}, None
        raise RuntimeError("Install pyautogui (pip install pyautogui) for press_hotkey.")

    elif action == "pc_clipboard":
        op = str(params.get("operation", "get"))
        txt = str(params.get("text", ""))
        msg, data = get_or_set_clipboard(op, txt)
        return msg, data, None

    elif action == "file_operation":
        msg, data = perform_file_operation(params)
        return msg, data, None

    elif action == "run_custom_script":
        command = str(params.get("command", "")).strip()
        if not command:
            raise ValueError("Missing command")
        if any(tok in command for tok in ("\x00", "\n", "\r", ";", "&&", "||", "|", "`", "$(")):
            raise PermissionError("Shell control operators are blocked; pass a single safe command.")
        argv = shlex.split(command, posix=not IS_WINDOWS)
        if not argv:
            raise ValueError("Missing command executable")
        returncode, stdout, stderr = run_subprocess_safe(
            argv,
            timeout_sec=18.0,
            allowed_executables=_SAFE_CUSTOM_SCRIPT_EXECUTABLES,
        )
        output = redact_secrets((stdout or stderr or "").strip())[:2000]
        return (
            f"Command exited with code {returncode}.",
            {"output": output, "code": returncode},
            None,
        )

    elif action == "get_system_stats":
        sw, sh = get_screen_size()
        info: dict = {
            "os": STATIC_OS_LABEL,
            "hostname": STATIC_HOSTNAME,
            "architecture": STATIC_ARCH,
            "screenResolution": f"{sw}x{sh}",
        }
        if psutil is not None:
            info["cpuPercent"] = round(float(psutil.cpu_percent(interval=None)), 1)
            mem = psutil.virtual_memory()
            info["ramPercent"] = round(float(mem.percent), 1)
            info["ramUsedGb"] = round(mem.used / (1024 ** 3), 2)
            info["ramTotalGb"] = round(mem.total / (1024 ** 3), 2)
            disk = psutil.disk_usage(str(Path.home().anchor or "/"))
            info["diskPercent"] = disk.percent
            info["diskFreeGb"] = round(disk.free / (1024 ** 3), 1)
            try:
                uptime_sec = max(0, int(time.time() - psutil.boot_time()))
                info["uptimeHours"] = round(uptime_sec / 3600.0, 1)
            except Exception:
                pass
            bat = getattr(psutil, "sensors_battery", lambda: None)()
            if bat:
                info["batteryPercent"] = round(bat.percent)
                info["powerPlugged"] = bool(bat.power_plugged)

        # Fast GPU Utilization probe (nvidia-smi when present)
        try:
            nvsmi = shutil.which("nvidia-smi")
            if nvsmi:
                gpu_rc, gpu_out, _ = run_subprocess_safe(
                    [nvsmi, "--query-gpu=utilization.gpu", "--format=csv,noheader,nounits"],
                    timeout_sec=1.2,
                )
                first_line = (gpu_out or "").strip().splitlines()[0].strip() if (gpu_rc == 0 and (gpu_out or "").strip()) else ""
                if first_line.replace(".", "", 1).isdigit():
                    info["gpuPercent"] = round(float(first_line), 1)
        except Exception:
            pass

        wins = list_visible_windows()
        active_win = next((w["title"] for w in wins if w.get("active")), "")
        if active_win:
            info["activeWindow"] = active_win

        summary = (
            f"OS: {info.get('os')} | CPU: {info.get('cpuPercent', 'N/A')}% | "
            + (f"GPU: {info['gpuPercent']}% | " if "gpuPercent" in info else "")
            + f"RAM: {info.get('ramPercent', 'N/A')}%"
            + (f" | Disk: {info['diskPercent']}%" if "diskPercent" in info else "")
            + (f" | Battery: {info['batteryPercent']}%" if "batteryPercent" in info else "")
        )
        return summary, info, None

    elif action == "inspect_project_tree":
        subpath = str(params.get("subpath") or "")
        result = inspect_project_tree(subpath)
        return (
            f"Listed {result.get('count', 0)} item(s) under {result.get('subpath', '.')}.",
            result,
            None,
        )

    elif action == "search_project_code":
        query = str(params.get("query") or "")
        max_results = params.get("max_results", params.get("maxResults", 25))
        result = search_project_code(query, max_results)
        return (
            f"Found {result.get('count', 0)} match(es) for '{query[:60]}'.",
            result,
            None,
        )

    elif action == "read_code_slice":
        file_path = str(params.get("file_path") or params.get("filePath") or "")
        start_line = params.get("start_line", params.get("startLine", 1))
        end_line = params.get("end_line", params.get("endLine", 120))
        result = read_code_slice(file_path, start_line, end_line)
        return (
            f"Read lines {result.get('startLine')}-{result.get('endLine')} of {result.get('filePath')}.",
            result,
            None,
        )

    elif action == "sync_reminders":
        result = handle_sync_reminders(params)
        return (
            f"Synced {result.get('count', 0)} active reminder(s) with PC Bridge.",
            result,
            None,
        )

    elif action == "cancel_reminder":
        rem_id = str(params.get("id") or "").strip()
        result = handle_cancel_reminder(rem_id)
        return (
            f"Cancelled reminder {rem_id} on PC Bridge.",
            result,
            None,
        )

    elif action == "claim_reminder_instance":
        inst_id = str(params.get("instanceId") or params.get("instance_id") or "").strip()
        result = handle_claim_reminder_instance(inst_id, params)
        return (
            f"Claimed reminder instance {inst_id}.",
            result,
            None,
        )

    else:
        raise ValueError(f"Unknown bridge action: {action}")


# ============================================================================
# Durable Background Reminder Store & Native Desktop Toast Scheduler
# ============================================================================

_REMINDER_LOCK = threading.Lock()
_REMINDER_STATE_CACHE: dict | None = None
_REMINDER_UI_FOCUSED = False
_REMINDER_UI_HEARTBEAT_TS = 0.0
_REMINDER_DAEMON_STARTED = False
_REMINDER_CATCHUP_WINDOW_SEC = 120.0
_REMINDER_UI_FOCUS_GRACE_SEC = 15.0


def _get_reminders_file() -> Path:
    data_dir = _get_bridge_data_dir()
    data_dir.mkdir(parents=True, exist_ok=True)
    return data_dir / "reminders.json"


def _load_bridge_reminders_unlocked(force_disk: bool = False) -> dict:
    global _REMINDER_STATE_CACHE
    if _REMINDER_STATE_CACHE is not None and not force_disk:
        return _REMINDER_STATE_CACHE
    fpath = _get_reminders_file()
    if fpath.exists() and fpath.is_file():
        try:
            raw = json.loads(fpath.read_text(encoding="utf-8"))
            if isinstance(raw, dict):
                _REMINDER_STATE_CACHE = {
                    "reminders": raw.get("reminders") if isinstance(raw.get("reminders"), list) else [],
                    "claimedInstanceIds": raw.get("claimedInstanceIds") if isinstance(raw.get("claimedInstanceIds"), list) else [],
                }
                return _REMINDER_STATE_CACHE
        except Exception:
            pass
    _REMINDER_STATE_CACHE = {"reminders": [], "claimedInstanceIds": []}
    return _REMINDER_STATE_CACHE


def _save_bridge_reminders_unlocked(state: dict) -> None:
    global _REMINDER_STATE_CACHE
    try:
        fpath = _get_reminders_file()
        claimed = state.get("claimedInstanceIds") or []
        if len(claimed) > 400:
            claimed = claimed[-400:]
        reminders_clean = (state.get("reminders") or [])[:250]
        _REMINDER_STATE_CACHE = {
            "reminders": reminders_clean,
            "claimedInstanceIds": claimed,
        }
        payload = {
            "reminders": reminders_clean,
            "claimedInstanceIds": claimed,
            "updatedAt": time.time(),
        }
        atomic_write_json(fpath, payload, indent=None, separators=(",", ":"))
    except Exception:
        pass


def handle_sync_reminders(params: dict) -> dict:
    global _REMINDER_UI_FOCUSED, _REMINDER_UI_HEARTBEAT_TS
    incoming = params.get("reminders")
    claimed_in = params.get("claimedInstanceIds")
    ui_focused = bool(params.get("uiFocused", False))

    with _REMINDER_LOCK:
        _REMINDER_UI_FOCUSED = ui_focused
        _REMINDER_UI_HEARTBEAT_TS = time.time()
        state = _load_bridge_reminders_unlocked()
        claimed_set = set(str(x) for x in state.get("claimedInstanceIds", []) if x)
        if isinstance(claimed_in, list):
            for cid in claimed_in:
                if cid:
                    claimed_set.add(str(cid))

        cleaned_reminders = []
        if isinstance(incoming, list):
            for item in incoming[:250]:
                if not isinstance(item, dict):
                    continue
                rid = str(item.get("id") or "").strip()
                title = str(item.get("title") or "").strip()[:180]
                try:
                    epoch_ms = int(item.get("triggerEpochMs") or 0)
                except Exception:
                    epoch_ms = 0
                if not rid or not title or epoch_ms <= 0:
                    continue
                inst_id = str(item.get("instanceId") or f"{rid}_{epoch_ms}")
                cleaned_reminders.append({
                    "id": rid,
                    "title": title,
                    "notes": str(item.get("notes") or "")[:300],
                    "kind": str(item.get("kind") or "reminder"),
                    "priority": str(item.get("priority") or "normal"),
                    "triggerEpochMs": epoch_ms,
                    "instanceId": inst_id,
                })
        else:
            cleaned_reminders = state.get("reminders", [])

        state["reminders"] = cleaned_reminders
        state["claimedInstanceIds"] = list(claimed_set)[-400:]
        _save_bridge_reminders_unlocked(state)
        return {"count": len(cleaned_reminders), "uiFocused": ui_focused}


def handle_cancel_reminder(reminder_id: str) -> dict:
    with _REMINDER_LOCK:
        state = _load_bridge_reminders_unlocked()
        before = len(state.get("reminders", []))
        state["reminders"] = [r for r in state.get("reminders", []) if str(r.get("id")) != reminder_id]
        _save_bridge_reminders_unlocked(state)
        return {"id": reminder_id, "removed": before - len(state["reminders"])}


def handle_claim_reminder_instance(instance_id: str, params: dict) -> dict:
    global _REMINDER_UI_FOCUSED, _REMINDER_UI_HEARTBEAT_TS
    with _REMINDER_LOCK:
        if "uiFocused" in params:
            _REMINDER_UI_FOCUSED = bool(params.get("uiFocused"))
            _REMINDER_UI_HEARTBEAT_TS = time.time()
        state = _load_bridge_reminders_unlocked()
        claimed = set(str(x) for x in state.get("claimedInstanceIds", []) if x)
        if instance_id:
            claimed.add(instance_id)
        state["claimedInstanceIds"] = list(claimed)[-400:]
        _save_bridge_reminders_unlocked(state)
        return {"instanceId": instance_id, "claimed": True}


def _fire_desktop_reminder_notification(reminder: dict) -> None:
    kind = str(reminder.get("kind") or "reminder").lower()
    priority = str(reminder.get("priority") or "normal").lower()
    is_urgent = kind == "alarm" or priority == "urgent"
    heading = "JARVIS Alarm" if kind == "alarm" else ("JARVIS Timer" if kind == "timer" else "JARVIS Reminder")
    title = str(reminder.get("title") or "Scheduled Reminder").strip()
    notes = str(reminder.get("notes") or "").strip()
    body = f"{title} — {notes}" if notes else title

    try:
        if IS_WINDOWS:
            safe_heading = _xml_escape(heading)
            safe_body = _xml_escape(body)
            audio_event = "ms-winsoundevent:Notification.Looping.Alarm" if is_urgent else "ms-winsoundevent:Notification.Reminder"
            ps_toast = f"""
try {{
  [Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = WindowsRuntime] | Out-Null
  [Windows.Data.Xml.Dom.XmlDocument, Windows.Data.Xml.Dom.XmlDocument, ContentType = WindowsRuntime] | Out-Null
  $template = @"
<toast duration="long">
  <visual>
    <binding template="ToastGeneric">
      <text>{safe_heading}</text>
      <text>{safe_body}</text>
    </binding>
  </visual>
  <audio src="{audio_event}" />
</toast>
"@
  $xml = New-Object Windows.Data.Xml.Dom.XmlDocument
  $xml.LoadXml($template)
  $toast = [Windows.UI.Notifications.ToastNotification]::new($xml)
  $notifier = [Windows.UI.Notifications.ToastNotificationManager]::CreateToastNotifier('Microsoft.Windows.Explorer')
  $notifier.Show($toast)
}} catch {{
  Add-Type -AssemblyName System.Windows.Forms
  $n = New-Object System.Windows.Forms.NotifyIcon
  $n.Icon = [System.Drawing.SystemIcons]::Information
  $n.BalloonTipTitle = '{heading.replace("'", "''")}'
  $n.BalloonTipText = '{body.replace("'", "''")}'
  $n.Visible = $true
  $n.ShowBalloonTip(8000)
  Start-Sleep -Milliseconds 1500
  $n.Dispose()
}}
"""
            try:
                run_powershell(ps_toast, timeout=10)
            except Exception:
                try:
                    import winsound
                    winsound.MessageBeep(winsound.MB_ICONEXCLAMATION)
                except Exception:
                    pass
        elif IS_MAC:
            esc_title = body.replace("\\", "\\\\").replace('"', '\\"').replace("\n", " ")
            esc_head = heading.replace("\\", "\\\\").replace('"', '\\"').replace("\n", " ")
            sound_name = "Ping" if is_urgent else "Glass"
            subprocess.Popen([
                "osascript",
                "-e",
                f'display notification "{esc_title}" with title "{esc_head}" sound name "{sound_name}"',
            ])
        else:
            if shutil.which("notify-send"):
                urgency = "critical" if is_urgent else "normal"
                subprocess.Popen(["notify-send", "-u", urgency, heading, body])
    except Exception:
        pass


def _reminder_daemon_loop() -> None:
    while True:
        time.sleep(2.0)
        now_sec = time.time()
        now_ms = int(now_sec * 1000)
        to_fire: list[dict] = []

        with _REMINDER_LOCK:
            ui_actively_focused = _REMINDER_UI_FOCUSED and ((now_sec - _REMINDER_UI_HEARTBEAT_TS) < _REMINDER_UI_FOCUS_GRACE_SEC)
            state = _load_bridge_reminders_unlocked()
            reminders = state.get("reminders", [])
            if not reminders:
                continue
            claimed_set = set(str(x) for x in state.get("claimedInstanceIds", []) if x)
            changed = False
            remaining = []

            for rem in reminders:
                inst_id = str(rem.get("instanceId") or "")
                epoch_ms = int(rem.get("triggerEpochMs") or 0)
                if not inst_id or epoch_ms <= 0:
                    changed = True
                    continue
                if inst_id in claimed_set:
                    changed = True
                    continue

                overdue_sec = (now_ms - epoch_ms) / 1000.0
                if overdue_sec < 0:
                    remaining.append(rem)
                    continue

                if overdue_sec >= _REMINDER_CATCHUP_WINDOW_SEC:
                    # Missed by > 2 minutes while PC was sleeping/off: claim silently without toast spam
                    claimed_set.add(inst_id)
                    changed = True
                    continue

                if ui_actively_focused:
                    # Desktop UI is actively focused: defer to UI foreground alert so no duplicate toast fires
                    remaining.append(rem)
                    continue

                # Claim lock and fire native OS toast notification
                claimed_set.add(inst_id)
                changed = True
                to_fire.append(rem)

            if changed:
                state["reminders"] = remaining
                state["claimedInstanceIds"] = list(claimed_set)[-400:]
                _save_bridge_reminders_unlocked(state)

        for rem in to_fire:
            threading.Thread(
                target=_fire_desktop_reminder_notification,
                args=(rem,),
                name="jarvis-reminder-toast",
                daemon=True,
            ).start()


def _start_reminder_daemon() -> None:
    global _REMINDER_DAEMON_STARTED
    if _REMINDER_DAEMON_STARTED:
        return
    _REMINDER_DAEMON_STARTED = True
    t = threading.Thread(target=_reminder_daemon_loop, name="jarvis-reminder-daemon", daemon=True)
    t.start()


# ============================================================================
# Strictly Read-Only JARVIS Self-Codebase Inspector (Zero Write / Secret Safe)
# ============================================================================

_INSPECT_MAX_SEARCH_RESULTS = 25
_INSPECT_MAX_SLICE_LINES = 150
_INSPECT_MAX_TREE_ENTRIES = 200
_INSPECT_MAX_FILE_BYTES = 512 * 1024
_INSPECT_MAX_SEARCH_FILES = 800

_INSPECT_BLOCKED_DIRS = {
    "node_modules", ".git", "dist", "build", ".next", ".vercel", ".aistudio",
    ".gradle", ".idea", ".vscode", "__pycache__", ".venv", "venv", "coverage",
    "captures", "intermediates", "outputs", "generated",
}

_INSPECT_BLOCKED_FILES = {
    ".env", ".envrc", "google-services.json", "local.properties",
    "debug.keystore", "release.keystore", "package-lock.json", "bun.lock",
    "bun.lockb", "yarn.lock", "pnpm-lock.yaml", "config.json",
    "bridge.log", "bridge.pid",
}

_INSPECT_BLOCKED_EXTS = {
    ".env", ".pem", ".key", ".p12", ".pfx", ".jks", ".keystore", ".crt", ".cer",
    ".der", ".sqlite", ".sqlite3", ".db", ".wasm", ".onnx", ".data", ".png",
    ".jpg", ".jpeg", ".gif", ".webp", ".ico", ".bmp", ".svgz", ".mp3", ".mp4",
    ".wav", ".ogg", ".m4a", ".webm", ".zip", ".tar", ".gz", ".7z", ".rar",
    ".apk", ".aab", ".jar", ".dex", ".so", ".dll", ".exe", ".bin", ".pdf",
    ".ttf", ".otf", ".woff", ".woff2", ".lock",
}

_INSPECT_BLOCKED_SUBSTRINGS = (
    "secret", "credential", "keystore", "id_rsa", "id_ed25519",
    "service-account", "firebase-adminsdk",
)

def _redact_inspect_secrets(text: str) -> str:
    return redact_secrets(text)


def _resolve_jarvis_project_root() -> str | None:
    """Finds and canonicalizes the validated JARVIS repository root directory."""
    candidates: list[Path] = []
    env_root = (os.environ.get("JARVIS_PROJECT_ROOT") or str(_SAVED_CFG.get("projectRoot") or "")).strip()
    if env_root:
        candidates.append(Path(env_root))
    script_dir = Path(__file__).resolve().parent
    candidates.append(script_dir.parent)
    candidates.append(script_dir)
    candidates.append(Path.cwd())

    for cand in candidates:
        try:
            real = os.path.realpath(str(cand))
            p = Path(real)
            if (p / "package.json").is_file() and (p / "src").is_dir():
                return real
        except Exception:
            continue
    return None


def _check_blocked_rel_path(rel_path: str) -> str | None:
    normalized = rel_path.replace("\\", "/").strip("/")
    if not normalized or normalized == ".":
        return None
    segments = [s for s in normalized.split("/") if s]
    for idx, seg in enumerate(segments):
        lower = seg.lower()
        if seg in ("..", "."):
            return "Path traversal segment is not permitted."
        if lower in _INSPECT_BLOCKED_DIRS:
            return f"Access to restricted directory '{seg}' is blocked."
        if lower == ".env" or lower.startswith(".env.") or lower.endswith(".env"):
            return "Access to .env secret files is strictly blocked."
        if lower in _INSPECT_BLOCKED_FILES:
            return f"Access to restricted file '{seg}' is blocked."
        for bad in _INSPECT_BLOCKED_SUBSTRINGS:
            if bad in lower:
                return f"Access to sensitive credential file '{seg}' is blocked."
        if idx == len(segments) - 1:
            _, ext = os.path.splitext(lower)
            if ext and ext in _INSPECT_BLOCKED_EXTS:
                return f"Binary or sensitive extension '{ext}' is blocked."
    return None


def _safe_resolve_project_path(raw_subpath: str = "") -> tuple[str, str, str]:
    root = _resolve_jarvis_project_root()
    if not root:
        raise PermissionError(
            "JARVIS project root not found on this PC. Set JARVIS_PROJECT_ROOT or run the bridge from companion/ inside the JARVIS project."
        )

    sub = (raw_subpath or "").strip()
    if "\x00" in sub:
        raise PermissionError("Null byte in path is not permitted.")
    if os.path.isabs(sub) or sub.startswith("/") or sub.startswith("\\") or re.match(r"^[a-zA-Z]:[\\/]", sub):
        raise PermissionError("Absolute paths are not permitted; use a relative project path.")

    normalized = sub.replace("\\", "/").lstrip("/")
    blocked_reason = _check_blocked_rel_path(normalized)
    if blocked_reason:
        raise PermissionError(blocked_reason)

    root_with_sep = root if root.endswith(os.sep) else (root + os.sep)
    candidate = os.path.abspath(os.path.join(root, normalized or "."))
    if candidate != root and not candidate.startswith(root_with_sep):
        raise PermissionError("Path traversal outside JARVIS project root is blocked.")

    if not os.path.exists(candidate):
        raise FileNotFoundError(f"Path does not exist: {normalized or '.'}")

    real_target = os.path.realpath(candidate)
    if real_target != root and not real_target.startswith(root_with_sep):
        raise PermissionError("Symlink escape outside JARVIS project root is blocked.")

    rel_path = os.path.relpath(real_target, root).replace("\\", "/")
    post_blocked = _check_blocked_rel_path(rel_path)
    if post_blocked:
        raise PermissionError(post_blocked)

    return root, real_target, ("." if rel_path == "." else rel_path)


def _is_binary_bytes(raw_bytes: bytes) -> bool:
    return b"\x00" in raw_bytes[:4096]


def inspect_project_tree(subpath: str = "") -> dict:
    root, target_abs, target_rel = _safe_resolve_project_path(subpath)
    if os.path.isfile(target_abs):
        size = os.path.getsize(target_abs)
        return {
            "ok": True,
            "subpath": target_rel,
            "entries": [{"path": target_rel, "type": "file", "sizeBytes": size}],
            "count": 1,
            "truncated": False,
        }

    entries: list[dict] = []
    truncated = False

    def _walk(dir_abs: str, depth: int) -> None:
        nonlocal truncated
        if depth > 2 or len(entries) >= _INSPECT_MAX_TREE_ENTRIES:
            if len(entries) >= _INSPECT_MAX_TREE_ENTRIES:
                truncated = True
            return
        try:
            with os.scandir(dir_abs) as it:
                items = list(it)
        except Exception:
            return
        items.sort(key=lambda e: (not e.is_dir(follow_symlinks=False), e.name.lower()))
        for item in items:
            if len(entries) >= _INSPECT_MAX_TREE_ENTRIES:
                truncated = True
                break
            if item.is_symlink():
                continue
            child_rel = os.path.relpath(item.path, root).replace("\\", "/")
            if _check_blocked_rel_path(child_rel) is not None:
                continue
            if item.is_dir(follow_symlinks=False):
                entries.append({"path": child_rel, "type": "dir"})
                if depth < 2:
                    _walk(item.path, depth + 1)
            elif item.is_file(follow_symlinks=False):
                try:
                    size = item.stat(follow_symlinks=False).st_size
                except Exception:
                    size = 0
                entries.append({"path": child_rel, "type": "file", "sizeBytes": size})

    _walk(target_abs, 0)
    return {
        "ok": True,
        "subpath": target_rel,
        "entries": entries,
        "count": len(entries),
        "truncated": truncated,
    }


def search_project_code(query: str, max_results: int = _INSPECT_MAX_SEARCH_RESULTS) -> dict:
    clean_query = (query or "").strip()
    if not clean_query:
        raise ValueError("Search query cannot be empty.")
    if len(clean_query) > 120:
        raise ValueError("Search query exceeds 120 characters.")
    try:
        cap = max(1, min(_INSPECT_MAX_SEARCH_RESULTS, int(max_results)))
    except Exception:
        cap = _INSPECT_MAX_SEARCH_RESULTS

    root, _, _ = _safe_resolve_project_path("")

    compiled_re = None
    has_unsafe_quantifier = bool(re.search(r"(\([^)]*[+*][^)]*\)[+*])|(\{[^}]*\}[+*])", clean_query))
    if not has_unsafe_quantifier:
        try:
            compiled_re = re.compile(clean_query, re.IGNORECASE)
        except Exception:
            compiled_re = None
    lower_query = clean_query.lower()

    matches: list[dict] = []
    scanned_files = 0
    truncated = False

    for dirpath, dirnames, filenames in os.walk(root, topdown=True, followlinks=False):
        if len(matches) >= cap or scanned_files >= _INSPECT_MAX_SEARCH_FILES:
            truncated = True
            break

        # Prune blocked directories in-place
        kept_dirs: list[str] = []
        for d in sorted(dirnames):
            d_abs = os.path.join(dirpath, d)
            if os.path.islink(d_abs):
                continue
            d_rel = os.path.relpath(d_abs, root).replace("\\", "/")
            if _check_blocked_rel_path(d_rel) is None:
                kept_dirs.append(d)
        dirnames[:] = kept_dirs

        for fname in sorted(filenames):
            if len(matches) >= cap or scanned_files >= _INSPECT_MAX_SEARCH_FILES:
                truncated = True
                break
            f_abs = os.path.join(dirpath, fname)
            if os.path.islink(f_abs):
                continue
            f_rel = os.path.relpath(f_abs, root).replace("\\", "/")
            if _check_blocked_rel_path(f_rel) is not None:
                continue
            try:
                size = os.path.getsize(f_abs)
                if size == 0 or size > _INSPECT_MAX_FILE_BYTES:
                    continue
                with open(f_abs, "rb") as fh:
                    raw = fh.read()
            except Exception:
                continue
            if _is_binary_bytes(raw):
                continue
            try:
                text = raw.decode("utf-8")
            except UnicodeDecodeError:
                continue

            scanned_files += 1
            for line_idx, line_text in enumerate(text.splitlines(), start=1):
                hit = bool(compiled_re.search(line_text)) if compiled_re else (lower_query in line_text.lower())
                if hit:
                    matches.append({
                        "file": f_rel,
                        "line": line_idx,
                        "preview": _redact_inspect_secrets(line_text.strip())[:220],
                    })
                    if len(matches) >= cap:
                        truncated = True
                        break

    return {
        "ok": True,
        "query": clean_query,
        "matchMode": "regex_insensitive" if compiled_re else "literal_insensitive",
        "matches": matches,
        "count": len(matches),
        "scannedFiles": scanned_files,
        "truncated": truncated,
    }


def read_code_slice(file_path: str, start_line: int = 1, end_line: int = 120) -> dict:
    clean_file = (file_path or "").strip()
    if not clean_file:
        raise ValueError("file_path is required.")
    _, target_abs, target_rel = _safe_resolve_project_path(clean_file)
    if not os.path.isfile(target_abs):
        raise FileNotFoundError(f"Target is not a regular file: {target_rel}")
    size = os.path.getsize(target_abs)
    if size > _INSPECT_MAX_FILE_BYTES:
        raise ValueError(f"File exceeds {_INSPECT_MAX_FILE_BYTES} byte read cap ({size} bytes).")
    with open(target_abs, "rb") as fh:
        raw = fh.read()
    if _is_binary_bytes(raw):
        raise PermissionError("Binary file inspection is blocked.")
    text = raw.decode("utf-8", errors="replace")
    all_lines = text.splitlines()
    total_lines = len(all_lines)

    try:
        s_line = max(1, min(max(1, total_lines), int(start_line)))
    except Exception:
        s_line = 1
    try:
        raw_end = int(end_line)
    except Exception:
        raw_end = s_line + _INSPECT_MAX_SLICE_LINES - 1
    e_line = max(s_line, min(total_lines, min(raw_end, s_line + _INSPECT_MAX_SLICE_LINES - 1))) if total_lines > 0 else 0

    numbered = [
        f"{line_no}: {_redact_inspect_secrets(all_lines[line_no - 1])}"
        for line_no in range(s_line, e_line + 1)
    ] if total_lines > 0 else []

    return {
        "ok": True,
        "filePath": target_rel,
        "startLine": s_line,
        "endLine": e_line,
        "totalLines": total_lines,
        "lineCapEnforced": _INSPECT_MAX_SLICE_LINES,
        "truncated": e_line < total_lines,
        "content": "\n".join(numbered),
    }


# ============================================================================
# MCP (Model Context Protocol / pchomemcp) JSON-RPC 2.0 Definitions
# ============================================================================

MCP_TOOLS = [
    {
        "name": "open_pc_app",
        "description": "Launch an installed desktop application on Windows/macOS/Linux.",
        "inputSchema": {
            "type": "object",
            "properties": {"appName": {"type": "string"}},
            "required": ["appName"],
        },
    },
    {
        "name": "close_pc_app",
        "description": "Close or terminate a running desktop application by name.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "appName": {"type": "string"},
                "force": {"type": "boolean"},
            },
            "required": ["appName"],
        },
    },
    {
        "name": "window_control",
        "description": "Control desktop windows: list, focus, minimize, maximize, restore, close, show_desktop, snap_left, snap_right, switch_window.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "operation": {"type": "string"},
                "title": {"type": "string"},
            },
            "required": ["operation"],
        },
    },
    {
        "name": "mouse_control",
        "description": "Control PC mouse cursor: position, move, click, double_click, right_click, middle_click, drag, scroll, scroll_up, scroll_down.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "operation": {"type": "string"},
                "x": {"type": "integer"},
                "y": {"type": "integer"},
                "toX": {"type": "integer"},
                "toY": {"type": "integer"},
                "amount": {"type": "integer"},
                "normalized": {"type": "boolean"},
            },
            "required": ["operation"],
        },
    },
    {
        "name": "system_control",
        "description": "Execute PC system control: set_volume, volume_up, volume_down, mute, unmute, media_play_pause, media_next, media_previous, set_brightness, brightness_up, brightness_down, screenshot, show_desktop, task_manager, lock, sleep, empty_recycle_bin, shutdown, restart.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "command": {"type": "string"},
                "value": {"type": "integer"},
            },
            "required": ["command"],
        },
    },
    {
        "name": "type_text",
        "description": "Type or paste Unicode text into the focused PC window while preserving clipboard.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "text": {"type": "string"},
                "pressEnter": {"type": "boolean"},
            },
            "required": ["text"],
        },
    },
    {
        "name": "press_hotkey",
        "description": "Press a keyboard shortcut combination (e.g. ['ctrl', 'c']).",
        "inputSchema": {
            "type": "object",
            "properties": {
                "keys": {"type": "array", "items": {"type": "string"}},
            },
            "required": ["keys"],
        },
    },
    {
        "name": "pc_clipboard",
        "description": "Read or write the PC system clipboard (get or set).",
        "inputSchema": {
            "type": "object",
            "properties": {
                "operation": {"type": "string"},
                "text": {"type": "string"},
            },
            "required": ["operation"],
        },
    },
    {
        "name": "file_operation",
        "description": "Perform PC file operations: open_path, list, search, exists, mkdir, read, write, move, delete.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "operation": {"type": "string"},
                "path": {"type": "string"},
                "query": {"type": "string"},
                "content": {"type": "string"},
                "destination": {"type": "string"},
            },
            "required": ["operation", "path"],
        },
    },
    {
        "name": "pc_inspect_screen",
        "description": "Capture live PC screenshot + resolution + active window + visible windows list + mouse cursor position.",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "take_pc_screenshot",
        "description": "Capture a live screenshot of the PC desktop.",
        "inputSchema": {"type": "object", "properties": {"save": {"type": "boolean"}}},
    },
    {
        "name": "get_system_stats",
        "description": "Read PC CPU, RAM, disk, uptime, battery, resolution, and active window telemetry.",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "send_telegram",
        "description": "Focus Telegram Desktop or Telegram Web on PC, check the active chat and visible Telegram contacts/chats list first, fall back to Telegram Search with phonetic contact matching if not visible, and paste & send the Telegram message or reply immediately.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "message": {"type": "string"},
                "recipient": {"type": "string"},
                "candidateNames": {"type": "array", "items": {"type": "string"}},
                "mode": {"type": "string"},
            },
            "required": ["message"],
        },
    },
    {
        "name": "inspect_project_tree",
        "description": "STRICTLY READ-ONLY: List directories and source files inside the validated JARVIS project root (respecting secret/artifact denylist).",
        "inputSchema": {
            "type": "object",
            "properties": {"subpath": {"type": "string"}},
        },
    },
    {
        "name": "search_project_code",
        "description": "STRICTLY READ-ONLY: Search JARVIS source files for a text/regex pattern (hard-capped at 25 matches, secrets/binaries blocked).",
        "inputSchema": {
            "type": "object",
            "properties": {
                "query": {"type": "string"},
                "max_results": {"type": "integer"},
            },
            "required": ["query"],
        },
    },
    {
        "name": "read_code_slice",
        "description": "STRICTLY READ-ONLY: Read a bounded line slice (max 150 lines) from a validated JARVIS project source file.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "file_path": {"type": "string"},
                "start_line": {"type": "integer"},
                "end_line": {"type": "integer"},
            },
            "required": ["file_path"],
        },
    },
]


def get_local_lan_ips() -> list[str]:
    """Returns active non-loopback, non-link-local IPv4 addresses for this PC (primary Wi-Fi/LAN IP first)."""
    ordered: list[str] = []

    def _add_if_valid(ip_str: str) -> None:
        clean = (ip_str or "").strip()
        if not clean or clean in ordered:
            return
        try:
            addr = ipaddress.IPv4Address(clean)
            if addr.is_loopback or addr.is_link_local or addr.is_unspecified or addr.is_multicast:
                return
            ordered.append(clean)
        except Exception:
            pass

    # 1. Primary outbound route IP (most reliable active Wi-Fi/Ethernet adapter)
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.settimeout(0.4)
        s.connect(("8.8.8.8", 80))
        _add_if_valid(s.getsockname()[0])
        s.close()
    except Exception:
        pass

    # 2. psutil interface enumeration (if installed)
    if psutil is not None:
        try:
            for if_name, addrs in psutil.net_if_addrs().items():
                lower_if = if_name.lower()
                if any(v in lower_if for v in ("vethernet", "vmware", "virtualbox", "wsl", "docker", "loopback")):
                    continue
                for a in addrs:
                    if getattr(a, "family", None) == socket.AF_INET:
                        _add_if_valid(a.address)
        except Exception:
            pass

    # 3. Hostname resolution fallback
    try:
        for ip in socket.gethostbyname_ex(STATIC_HOSTNAME)[2]:
            _add_if_valid(ip)
    except Exception:
        pass

    return ordered[:6]


def get_bridge_capabilities() -> dict:
    return {
        "screenVision": bool(mss_lib or ImageGrab or pyautogui or IS_WINDOWS or IS_MAC),
        "windowControl": bool(gw or IS_WINDOWS),
        "mouseKeyboard": bool(pyautogui or IS_WINDOWS),
        "audioControl": True,
        "brightnessControl": bool(sbc or IS_WINDOWS or IS_MAC),
        "clipboard": bool(pyperclip or IS_WINDOWS or IS_MAC),
        "systemStats": bool(psutil is not None),
        "telegramMessaging": True,
        "selfCodeInspection": bool(_resolve_jarvis_project_root()),
        "remindersSync": True,
        "mcp": True,
    }


class FastJarvisHTTPServer(ThreadingHTTPServer):
    allow_reuse_address = True
    daemon_threads = True

    def get_request(self):
        conn, addr = super().get_request()
        try:
            conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            conn.settimeout(15.0)
        except Exception:
            pass
        return conn, addr


class JarvisBridgeHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, format: str, *args):
        # Keep console output clean, secret-redacted, and safe under windowless pythonw.exe
        if sys.stdout is not None:
            try:
                safe_path = redact_secrets(self.path)
                sys.stdout.write(f"[JARVIS Bridge] {self.command} {safe_path} -> {args[1] if len(args) > 1 else ''}\n")
            except Exception:
                pass

    def _client_ip(self) -> str:
        try:
            return str(self.client_address[0]) if self.client_address else "unknown"
        except Exception:
            return "unknown"

    def _check_origin(self) -> bool:
        """CSWSH (CWE-1385): Allow absent Origin (native Android OkHttp), strictly validate present Origin."""
        origin = self.headers.get("Origin") if "Origin" in self.headers else None
        return is_trusted_local_origin(origin)

    def _send_cors(self):
        origin = self.headers.get("Origin") if "Origin" in self.headers else None
        if origin is not None and is_trusted_local_origin(origin):
            self.send_header("Access-Control-Allow-Origin", origin)
            self.send_header("Vary", "Origin")
            self.send_header("Access-Control-Allow-Private-Network", "true")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type, X-Bridge-Token")
        self.send_header("Access-Control-Max-Age", "600")

    def _send_json(self, code: int, payload: dict):
        body = json.dumps(payload, separators=(",", ":")).encode("utf-8")
        self.send_response(code)
        self._send_cors()
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Connection", "keep-alive")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _check_auth(self) -> tuple[bool, int, str]:
        client_ip = self._client_ip()
        if _AUTH_RATE_LIMITER.is_locked(client_ip):
            return False, 429, "Too many failed authentication attempts"
        if not BRIDGE_TOKEN:
            # Fail closed on non-loopback binds if no token was configured
            if HOST in ("0.0.0.0", "::", ""):
                return False, 401, "Bridge token required for non-loopback access"
            return True, 200, ""
        header = (self.headers.get("X-Bridge-Token") or "").strip()
        if constant_time_token_equals(header, BRIDGE_TOKEN):
            _AUTH_RATE_LIMITER.record_success(client_ip)
            return True, 200, ""
        locked = _AUTH_RATE_LIMITER.record_failure(client_ip)
        if locked:
            return False, 429, "Too many failed authentication attempts"
        return False, 401, "Invalid X-Bridge-Token"

    def do_OPTIONS(self):
        if not self._check_origin():
            self._send_json(403, {"status": "error", "message": "Untrusted Origin"})
            return
        self.send_response(204)
        self._send_cors()
        self.send_header("Connection", "keep-alive")
        self.send_header("Content-Length", "0")
        self.end_headers()

    def do_GET(self):
        if not self._check_origin():
            self._send_json(403, {"status": "error", "message": "Untrusted Origin"})
            return
        if self.path.startswith("/health"):
            ok, code, err = self._check_auth()
            if not ok:
                self._send_json(code, {"status": "error", "message": err})
                return
            lan_ips = get_local_lan_ips()
            lan_enabled = HOST in ("0.0.0.0", "::", "")
            universal_url = (
                f"http://{lan_ips[0]}:{PORT}" if (lan_enabled and lan_ips) else f"http://127.0.0.1:{PORT}"
            )
            self._send_json(200, {
                "status": "ok",
                "version": BRIDGE_VERSION,
                "mcp": True,
                "platform": STATIC_OS_LABEL,
                "hostname": STATIC_HOSTNAME,
                "port": PORT,
                "lanMode": lan_enabled,
                "localIps": lan_ips,
                "universalUrl": universal_url,
                "capabilities": get_bridge_capabilities(),
            })
        elif self.path.startswith("/mcp"):
            ok, code, err = self._check_auth()
            if not ok:
                self._send_json(code, {"status": "error", "message": err})
                return
            self._send_json(200, {
                "name": "jarvis-pchomemcp-bridge",
                "version": f"{BRIDGE_VERSION}.0",
                "tools": MCP_TOOLS,
            })
        else:
            self._send_json(404, {"status": "error", "message": "Not found"})

    def do_POST(self):
        if not self._check_origin():
            self._send_json(403, {"status": "error", "message": "Untrusted Origin"})
            return
        ok, code, err = self._check_auth()
        if not ok:
            self._send_json(code, {"status": "error", "message": err})
            return

        length, len_err, len_code = parse_content_length_header(
            self.headers.get("Content-Length"),
            max_bytes=DEFAULT_MAX_HTTP_PAYLOAD_BYTES,
        )
        if len_err is not None or length is None:
            self._send_json(len_code, {"status": "error", "message": len_err or "Invalid Content-Length"})
            return
        raw = self.rfile.read(length).decode("utf-8", errors="replace") if length > 0 else "{}"
        try:
            body = json.loads(raw)
        except Exception:
            self._send_json(400, {"status": "error", "message": "Invalid JSON body"})
            return
        if not isinstance(body, dict):
            self._send_json(400, {"status": "error", "message": "JSON body must be an object"})
            return

        # 1. MCP JSON-RPC 2.0 Endpoint (/mcp)
        if self.path.startswith("/mcp"):
            rpc_id = body.get("id")
            method = body.get("method", "")
            params = body.get("params") if isinstance(body.get("params"), dict) else {}

            if method == "initialize":
                self._send_json(200, {
                    "jsonrpc": "2.0",
                    "id": rpc_id,
                    "result": {
                        "protocolVersion": "2024-11-05",
                        "capabilities": {"tools": {}},
                        "serverInfo": {"name": "jarvis-pchomemcp-bridge", "version": f"{BRIDGE_VERSION}.0"},
                    },
                })
                return
            elif method == "tools/list":
                self._send_json(200, {
                    "jsonrpc": "2.0",
                    "id": rpc_id,
                    "result": {"tools": MCP_TOOLS},
                })
                return
            elif method == "tools/call":
                tool_name = params.get("name", "")
                tool_args = params.get("arguments") if isinstance(params.get("arguments"), dict) else {}
                try:
                    msg, data, b64_img = dispatch_bridge_action(tool_name, tool_args)
                    content_items = [{"type": "text", "text": f"{msg}\n{json.dumps(data)}"}]
                    if b64_img:
                        content_items.append({"type": "image", "data": b64_img, "mimeType": "image/jpeg"})
                    self._send_json(200, {
                        "jsonrpc": "2.0",
                        "id": rpc_id,
                        "result": {"content": content_items, "isError": False},
                    })
                except Exception as exc:
                    self._send_json(200, {
                        "jsonrpc": "2.0",
                        "id": rpc_id,
                        "result": {
                            "content": [{"type": "text", "text": f"Error: {redact_secrets(exc)}"}],
                            "isError": True,
                        },
                    })
                return
            else:
                self._send_json(200, {"jsonrpc": "2.0", "id": rpc_id, "result": {}})
                return

        # 2. Standard JARVIS REST Execution Endpoint (/execute)
        if not self.path.startswith("/execute"):
            self._send_json(404, {"status": "error", "message": "Not found"})
            return

        action = body.get("action", "")
        params = body.get("params") if isinstance(body.get("params"), dict) else {}

        try:
            msg, data, b64_img = dispatch_bridge_action(action, params)
            resp: dict = {"status": "ok", "message": msg, "data": data}
            if b64_img:
                resp["inlineImageBase64"] = b64_img
            self._send_json(200, resp)
        except Exception as exc:
            self._send_json(500, {"status": "error", "message": redact_secrets(exc)})


def _write_pid_file() -> None:
    try:
        pid_dir = _get_bridge_data_dir()
        pid_dir.mkdir(parents=True, exist_ok=True)
        atomic_write_bytes(pid_dir / "bridge.pid", str(os.getpid()).encode("utf-8"))
    except Exception:
        pass


if __name__ == "__main__":
    if HOST in ("0.0.0.0", "::", "") and not BRIDGE_TOKEN:
        BRIDGE_TOKEN = secrets.token_urlsafe(32)
        print("Generated ephemeral X-Bridge-Token for LAN bind (set JARVIS_BRIDGE_TOKEN to persist).")
    _write_pid_file()
    _start_reminder_daemon()
    lan_ips = get_local_lan_ips()
    print(f"JARVIS Local OS Bridge & PC Home MCP v{BRIDGE_VERSION} listening on http://{HOST}:{PORT}")
    if HOST in ("0.0.0.0", "::", "") and lan_ips:
        print(f"Universal Address (PC Website + Android APK): http://{lan_ips[0]}:{PORT}")
    print(f"Platform: {STATIC_OS_LABEL} | MCP Endpoint: http://127.0.0.1:{PORT}/mcp")
    FastJarvisHTTPServer((HOST, PORT), JarvisBridgeHandler).serve_forever()
