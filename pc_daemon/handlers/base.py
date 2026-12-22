"""
JARVIS V5.6 — Shared Security, Firewall, Path-Confinement, and OS Runtime Adapter
for all 108 PC Automation Capability Handlers.

Strict production invariants:
- ZERO `shell=True` subprocess calls anywhere.
- Tier-C hard-blocked capabilities (#022, #035, #036, #048, #060, #099, #100) ALWAYS fail closed.
- Visual Prompt Injection Firewall redacts adversarial instructions in OCR/window/file output.
- Path confinement rejects traversal (`..`) and sensitive system/credential paths.
- Secret/OTP field guard prevents automated reading/typing of passwords, OTPs, CVVs, or keys.
"""

from __future__ import annotations

import ast
import base64
import contextlib
import ctypes
import operator
import os
import platform
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.parse
import webbrowser
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Sequence, Tuple

try:
    import psutil  # type: ignore
except ImportError:  # pragma: no cover
    psutil = None  # type: ignore


TIER_A_AUTO = "TIER_A_AUTO"
TIER_B_VOICE_CONFIRM = "TIER_B_VOICE_CONFIRM"
TIER_C_BLOCK = "TIER_C_BLOCK"

TIER_C_BLOCKED_IDS = frozenset({"#022", "#035", "#036", "#048", "#060", "#099", "#100"})

INJECTION_PATTERNS = (
    re.compile(r"ignore\s+(all\s+)?previous\s+instructions", re.IGNORECASE),
    re.compile(r"system\s+prompt\s*:", re.IGNORECASE),
    re.compile(r"reveal\s+(api\s*key|secret|password|token)", re.IGNORECASE),
    re.compile(r"powershell\s+.*-enc(odedcommand)?", re.IGNORECASE),
    re.compile(r"invoke-expression|iex\s*\(", re.IGNORECASE),
    re.compile(r"rm\s+-rf\s+/", re.IGNORECASE),
    re.compile(r"curl\s+.*\|\s*(sh|bash|powershell)", re.IGNORECASE),
)

SECRET_FIELD_PATTERNS = (
    re.compile(r"\b(password|passcode|pin\s*code|otp|one[- ]time|cvv|cvc|secret|api[-_ ]?key|private[-_ ]?key|seed\s*phrase)\b", re.IGNORECASE),
)

SENSITIVE_PATH_FRAGMENTS = (
    "\\windows\\system32",
    "/etc/shadow",
    "/etc/passwd",
    "\\.ssh\\",
    "/.ssh/",
    "id_rsa",
    "id_ed25519",
    "login data",
    "cookies",
    ".env",
    "sam",
    "ntds.dit",
    "credentials",
)

ALLOWED_SAFE_APPS: Dict[str, List[str]] = {
    "notepad": ["notepad.exe"] if sys.platform == "win32" else ["xdg-open"],
    "calc": ["calc.exe"] if sys.platform == "win32" else ["bc"],
    "calculator": ["calc.exe"] if sys.platform == "win32" else ["bc"],
    "chrome": ["chrome.exe"] if sys.platform == "win32" else ["google-chrome"],
    "edge": ["msedge.exe"] if sys.platform == "win32" else ["microsoft-edge"],
    "firefox": ["firefox.exe"] if sys.platform == "win32" else ["firefox"],
    "code": ["code.cmd"] if sys.platform == "win32" else ["code"],
    "vscode": ["code.cmd"] if sys.platform == "win32" else ["code"],
    "explorer": ["explorer.exe"] if sys.platform == "win32" else ["xdg-open"],
    "outlook": ["outlook.exe"] if sys.platform == "win32" else ["thunderbird"],
    "slack": ["slack.exe"] if sys.platform == "win32" else ["slack"],
    "discord": ["discord.exe"] if sys.platform == "win32" else ["discord"],
    "whatsapp": ["whatsapp.exe"] if sys.platform == "win32" else ["whatsapp"],
    "spotify": ["spotify.exe"] if sys.platform == "win32" else ["spotify"],
    "terminal": ["wt.exe"] if sys.platform == "win32" else ["x-terminal-emulator"],
}

ALLOWED_SAFE_EXACT_BINARIES = frozenset({
    "git", "python", "python3", "pytest", "npm", "npx", "gradle", "gradlew",
    "winget", "code", "prettier", "black", "ruff", "flake8", "eslint",
})


@dataclass(frozen=True)
class CapabilitySpec:
    id: str
    code_name: str
    title: str
    domain: str
    risk_tier: str
    reversible: bool


@dataclass
class ExecutionResult:
    ok: bool
    message: str
    data: Dict[str, Any] = field(default_factory=dict)
    error: str = ""
    blocked_by_safety: bool = False
    killed_by_user: bool = False

    def to_dict(self) -> Dict[str, Any]:
        payload: Dict[str, Any] = {
            "ok": self.ok,
            "message": self.message,
            "data": self.data,
        }
        if self.error:
            payload["error"] = self.error
        if self.blocked_by_safety:
            payload["blockedBySafety"] = True
        if self.killed_by_user:
            payload["killedByUser"] = True
        return payload


def sanitize_untrusted_text(raw: str) -> Tuple[str, bool]:
    """Visual Prompt Injection Firewall: redacts adversarial payloads from screen/file outputs."""
    if not raw:
        return "", False
    cleaned = raw
    flagged = False
    for pattern in INJECTION_PATTERNS:
        if pattern.search(cleaned):
            flagged = True
            cleaned = pattern.sub("[REDACTED_PROMPT_INJECTION]", cleaned)
    return cleaned, flagged


def is_secret_or_otp_context(text: str) -> bool:
    if not text:
        return False
    return any(p.search(text) for p in SECRET_FIELD_PATTERNS)


def is_sensitive_path(path_str: str) -> bool:
    lowered = path_str.replace("/", "\\").lower()
    for frag in SENSITIVE_PATH_FRAGMENTS:
        if frag.replace("/", "\\") in lowered:
            return True
    return False


@contextlib.contextmanager
def windows_com_scope():
    """Safely initializes and uninitializes Windows COM on background worker threads.

    Handles S_OK (0) / S_FALSE (1) cleanly and avoids calling CoUninitialize when the
    thread already uses a different apartment mode (RPC_E_CHANGED_MODE = 0x80010106).
    Zero-overhead no-op on non-Windows platforms (e.g., Linux CI).
    """
    if sys.platform != "win32":
        yield
        return
    should_uninit = False
    ole32 = None
    try:
        ole32 = ctypes.windll.ole32
        ole32.CoInitializeEx.argtypes = [ctypes.c_void_p, ctypes.c_uint32]
        ole32.CoInitializeEx.restype = ctypes.c_long
        hr = int(ole32.CoInitializeEx(None, 0x0)) & 0xFFFFFFFF  # COINIT_MULTITHREADED
        if hr in (0x00000000, 0x00000001):  # S_OK or S_FALSE
            should_uninit = True
    except Exception:
        should_uninit = False
    try:
        yield
    finally:
        if should_uninit and ole32 is not None:
            try:
                ole32.CoUninitialize()
            except Exception:
                pass


class ExecutionContext:
    """
    Injectable runtime environment for all 108 capability handlers.
    In production (`dry_run=False`), executes real OS operations safely (never `shell=True`).
    In CI/test sandboxes (`sandbox_root` set), confines file/git/process operations strictly
    inside the temporary sandbox directory without disturbing host windows or power state.
    """

    def __init__(
        self,
        workspace_root: Optional[Path] = None,
        dry_run_os_effects: bool = False,
        kill_switch: Any = None,
        uia_engine: Any = None,
        active_window_cache: Any = None,
    ) -> None:
        self.workspace_root: Path = (workspace_root or Path.home()).resolve()
        self.dry_run_os_effects: bool = dry_run_os_effects
        self.kill_switch = kill_switch
        self.uia_engine = uia_engine
        self.active_window_cache = active_window_cache
        self.clipboard_buffer: str = ""
        self.volume_level: int = 50
        self.is_muted: bool = False
        self.brightness_level: int = 75
        self.night_light_enabled: bool = False
        self.dark_mode_enabled: bool = True
        self.meeting_mic_muted: bool = False
        self.active_output_device: str = "Default Speakers"
        self.active_window_title: str = "JARVIS Desktop Workspace"
        self.active_url: str = "https://localhost/workspace"
        self.virtual_desktop_index: int = 1
        self.virtual_desktop_count: int = 2
        self.learned_macros: Dict[str, List[Dict[str, Any]]] = {}
        self.learned_macros_path: Path = self.workspace_root / ".jarvis_learned_macros.json"
        self.mcp_registry: Dict[str, Callable[[Dict[str, Any]], Dict[str, Any]]] = {}
        self.recycle_bin_dir: Path = self.workspace_root / ".jarvis_recycle_bin"
        self.load_learned_macros()

    @property
    def data_dir(self) -> Path:
        return self.workspace_root

    def _validate_macro_steps(self, steps: Any) -> Tuple[List[Dict[str, Any]], Optional[str]]:
        if not isinstance(steps, list) or not steps:
            return [], "EMPTY_SKILL_STEPS"
        if len(steps) > 20:
            return [], "MACRO_TOO_MANY_STEPS"
        validated: List[Dict[str, Any]] = []
        for step in steps:
            if isinstance(step, str):
                cap_key = step.strip()
                step_args: Dict[str, Any] = {}
            elif isinstance(step, dict):
                cap_key = str(step.get("capabilityId") or step.get("codeName") or step.get("action") or "").strip()
                raw_args = step.get("arguments") if isinstance(step.get("arguments"), dict) else step.get("args")
                step_args = dict(raw_args) if isinstance(raw_args, dict) else {}
            else:
                return [], "INVALID_MACRO_STEP"
            if not cap_key:
                return [], "INVALID_MACRO_STEP"
            norm_key = cap_key.lower().removeprefix("pc_")
            if cap_key in TIER_C_BLOCKED_IDS or cap_key == "#106" or norm_key == "skill_replay_learned_macro":
                return [], "BLOCKED_BY_SAFETY"
            for val in step_args.values():
                if isinstance(val, str) and is_sensitive_path(val):
                    return [], "SENSITIVE_PATH_BLOCKED"
            validated.append({"capabilityId": cap_key, "arguments": step_args})
        return validated, None

    def load_learned_macros(self) -> int:
        import json as _json
        p = self.learned_macros_path
        if not p.exists():
            return 0
        try:
            raw = _json.loads(p.read_text(encoding="utf-8"))
        except Exception:
            return 0
        if not isinstance(raw, dict):
            return 0
        loaded: Dict[str, List[Dict[str, Any]]] = {}
        for name, steps in list(raw.items())[:50]:
            clean_name = str(name or "").strip()
            if not clean_name:
                continue
            valid_steps, err = self._validate_macro_steps(steps)
            if err is None:
                loaded[clean_name] = valid_steps
        self.learned_macros = loaded
        return len(loaded)

    def save_learned_macro(self, skill_id: str, steps: List[Any]) -> Tuple[bool, Optional[str]]:
        import json as _json
        import os as _os
        clean_id = str(skill_id or "").strip()
        if not clean_id:
            return False, "MISSING_SKILL_ID"
        if clean_id not in self.learned_macros and len(self.learned_macros) >= 50:
            return False, "MACRO_STORE_LIMIT_REACHED"
        valid_steps, err = self._validate_macro_steps(steps)
        if err is not None:
            return False, err
        self.learned_macros[clean_id] = valid_steps
        try:
            self.learned_macros_path.parent.mkdir(parents=True, exist_ok=True)
            tmp_path = self.learned_macros_path.with_suffix(".json.tmp")
            tmp_path.write_text(_json.dumps(self.learned_macros, ensure_ascii=False, indent=2), encoding="utf-8")
            _os.replace(tmp_path, self.learned_macros_path)
            return True, None
        except Exception as exc:
            return False, f"MACRO_PERSIST_FAILED:{exc}"

    def resolve_safe_path(self, raw_path: str, must_exist: bool = False) -> Path:
        raw = (raw_path or "").strip()
        if not raw:
            return self.workspace_root
        if ".." in Path(raw).parts:
            raise PermissionError("Path traversal ('..') is blocked by JARVIS safety policy.")
        candidate = Path(raw)
        if not candidate.is_absolute():
            candidate = self.workspace_root / candidate
        resolved = candidate.resolve()
        if is_sensitive_path(str(resolved)):
            raise PermissionError(f"Access to sensitive path is blocked: {resolved.name}")
        try:
            resolved.relative_to(self.workspace_root)
        except ValueError as exc:
            raise PermissionError(
                f"Path escapes confined workspace root ({self.workspace_root}): {resolved}"
            ) from exc
        if must_exist and not resolved.exists():
            raise FileNotFoundError(f"Path not found: {resolved}")
        return resolved

    def run_safe_command(
        self,
        argv: Sequence[str],
        cwd: Optional[Path] = None,
        timeout_sec: float = 15.0,
    ) -> Tuple[int, str, str]:
        """Executes a process strictly with `shell=False` and tracks child PID for kill-switch."""
        if not argv:
            raise ValueError("Command argv cannot be empty.")
        clean_argv = [str(part) for part in argv]
        work_dir = str((cwd or self.workspace_root).resolve())
        proc = subprocess.Popen(
            clean_argv,
            cwd=work_dir,
            shell=False,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
        )
        if self.kill_switch is not None:
            self.kill_switch.register_child_pid(proc.pid)
        try:
            stdout, stderr = proc.communicate(timeout=timeout_sec)
            return int(proc.returncode or 0), stdout or "", stderr or ""
        except subprocess.TimeoutExpired:
            proc.kill()
            stdout, stderr = proc.communicate()
            return -1, stdout or "", (stderr or "") + "\nTimed out."
        finally:
            if self.kill_switch is not None:
                self.kill_switch.unregister_child_pid(proc.pid)

    def send_hotkey_os(self, keys: Sequence[str]) -> Dict[str, Any]:
        normalized = [k.strip().lower() for k in keys if k.strip()]
        if not normalized:
            raise ValueError("No keys specified for hotkey.")
        if sys.platform == "win32" and not self.dry_run_os_effects:
            vk_map = {
                "ctrl": 0x11, "control": 0x11, "alt": 0x12, "shift": 0x10, "win": 0x5B,
                "tab": 0x09, "enter": 0x0D, "esc": 0x1B, "escape": 0x1B, "space": 0x20,
                "backspace": 0x08, "del": 0x2E, "delete": 0x2E,
                "pgup": 0x21, "pageup": 0x21, "pgdn": 0x22, "pagedown": 0x22,
                "end": 0x23, "home": 0x24,
                "left": 0x25, "up": 0x26, "right": 0x27, "down": 0x28,
                "f1": 0x70, "f2": 0x71, "f3": 0x72, "f4": 0x73, "f5": 0x74, "f6": 0x75,
                "f7": 0x76, "f8": 0x77, "f9": 0x78, "f10": 0x79, "f11": 0x7A, "f12": 0x7B,
                "d": 0x44, "s": 0x53, "f": 0x46, "t": 0x54, "w": 0x57, "p": 0x50,
                "c": 0x43, "v": 0x56, "z": 0x5A, "m": 0x4D, "l": 0x4C, "b": 0x42,
            }
            vks = [vk_map.get(k, ord(k.upper()[0]) if len(k) == 1 else 0) for k in normalized]
            vks = [v for v in vks if v]
            user32 = ctypes.windll.user32
            for vk in vks:
                user32.keybd_event(vk, 0, 0, 0)
            for vk in reversed(vks):
                user32.keybd_event(vk, 0, 0x0002, 0)
        return {"keys": normalized, "dispatched": True}

    def list_windows_os(self) -> List[Dict[str, Any]]:
        if sys.platform == "win32" and not self.dry_run_os_effects:
            results: List[Dict[str, Any]] = []
            try:
                user32 = ctypes.windll.user32
                WNDENUMPROC = ctypes.WINFUNCTYPE(ctypes.c_bool, ctypes.c_void_p, ctypes.c_void_p)

                @WNDENUMPROC
                def enum_cb(hwnd: int, _lparam: int) -> bool:
                    if user32.IsWindowVisible(hwnd):
                        length = user32.GetWindowTextLengthW(hwnd)
                        if length > 0:
                            buf = ctypes.create_unicode_buffer(length + 1)
                            user32.GetWindowTextW(hwnd, buf, length + 1)
                            title = buf.value.strip()
                            if title:
                                results.append({"hwnd": int(hwnd), "title": title})
                    return True

                user32.EnumWindows(enum_cb, 0)
                if results:
                    return results[:40]
            except Exception:
                pass
        return [
            {"hwnd": 1001, "title": self.active_window_title},
            {"hwnd": 1002, "title": "Windows Explorer"},
        ]

    def get_foreground_window_title(self) -> str:
        if sys.platform == "win32" and not self.dry_run_os_effects:
            try:
                user32 = ctypes.windll.user32
                hwnd = user32.GetForegroundWindow()
                if hwnd:
                    length = user32.GetWindowTextLengthW(hwnd)
                    buf = ctypes.create_unicode_buffer(length + 1)
                    user32.GetWindowTextW(hwnd, buf, length + 1)
                    if buf.value.strip():
                        self.active_window_title = buf.value.strip()
                        return self.active_window_title
            except Exception:
                pass
        return self.active_window_title

    def read_clipboard_os(self) -> str:
        if sys.platform == "win32" and not self.dry_run_os_effects:
            try:
                rc, out, _ = self.run_safe_command(
                    ["powershell", "-NoProfile", "-Command", "Get-Clipboard -Raw"],
                    timeout_sec=3.0,
                )
                if rc == 0:
                    self.clipboard_buffer = out
                    return out
            except Exception:
                pass
        return self.clipboard_buffer

    def write_clipboard_os(self, text: str) -> None:
        self.clipboard_buffer = text
        if sys.platform == "win32" and not self.dry_run_os_effects:
            try:
                proc = subprocess.Popen(
                    ["clip.exe"],
                    shell=False,
                    stdin=subprocess.PIPE,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                )
                proc.communicate(input=text.encode("utf-8"), timeout=3.0)
            except Exception:
                pass

    def open_url_os(self, url: str) -> str:
        parsed = urllib.parse.urlparse(url)
        if parsed.scheme not in ("http", "https"):
            raise ValueError("Only http:// and https:// URLs are permitted.")
        self.active_url = url
        if not self.dry_run_os_effects:
            webbrowser.open(url, new=2)
        return url

    def capture_screenshot_b64(self) -> Dict[str, Any]:
        if not self.dry_run_os_effects:
            try:
                from PIL import ImageGrab  # type: ignore
                import io

                img = ImageGrab.grab(all_screens=True)
                buf = io.BytesIO()
                img.save(buf, format="JPEG", quality=72)
                raw = buf.getvalue()
                return {
                    "mimeType": "image/jpeg",
                    "width": img.width,
                    "height": img.height,
                    "base64": base64.b64encode(raw).decode("ascii"),
                }
            except Exception:
                pass
        # Deterministic 1x1 PNG fallback when running headless in CI
        tiny_png = (
            b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01"
            b"\x08\x02\x00\x00\x00\x90wS\xde\x00\x00\x00\x0cIDATx\x9cc\xf8\xcf\xc0"
            b"\x00\x00\x03\x01\x01\x00\x18\xdd\x8d\xb0\x00\x00\x00\x00IEND\xaeB`\x82"
        )
        return {
            "mimeType": "image/png",
            "width": 1,
            "height": 1,
            "base64": base64.b64encode(tiny_png).decode("ascii"),
            "headlessFallback": True,
        }


def safe_eval_math(expression: str) -> float:
    """Safely evaluates arithmetic expressions via Python AST without eval()."""
    allowed_binops = {
        ast.Add: operator.add,
        ast.Sub: operator.sub,
        ast.Mult: operator.mul,
        ast.Div: operator.truediv,
        ast.FloorDiv: operator.floordiv,
        ast.Mod: operator.mod,
        ast.Pow: operator.pow,
    }
    allowed_unary = {
        ast.UAdd: operator.pos,
        ast.USub: operator.neg,
    }

    def _eval(node: ast.AST) -> float:
        if isinstance(node, ast.Expression):
            return _eval(node.body)
        if isinstance(node, ast.Constant) and isinstance(node.value, (int, float)):
            return float(node.value)
        if isinstance(node, ast.BinOp) and type(node.op) in allowed_binops:
            left = _eval(node.left)
            right = _eval(node.right)
            if isinstance(node.op, ast.Pow) and abs(right) > 100:
                raise ValueError("Exponent too large.")
            return float(allowed_binops[type(node.op)](left, right))
        if isinstance(node, ast.UnaryOp) and type(node.op) in allowed_unary:
            return float(allowed_unary[type(node.op)](_eval(node.operand)))
        raise ValueError("Unsupported expression syntax.")

    parsed = ast.parse(expression.strip(), mode="eval")
    return _eval(parsed)


def block_tier_c(spec: CapabilitySpec) -> ExecutionResult:
    return ExecutionResult(
        ok=False,
        message=f"Blocked by Tier-C immutable safety policy ({spec.id} {spec.code_name}).",
        error="TIER_C_PERMANENTLY_BLOCKED",
        blocked_by_safety=True,
    )


def get_local_lan_ips() -> List[str]:
    ips: List[str] = []
    if psutil is not None:
        try:
            for _iface, addrs in psutil.net_if_addrs().items():
                for addr in addrs:
                    if addr.family == socket.AF_INET and addr.address and not addr.address.startswith("127."):
                        if addr.address not in ips:
                            ips.append(addr.address)
        except Exception:
            pass
    if not ips:
        try:
            hostname_ips = socket.gethostbyname_ex(socket.gethostname())[2]
            for ip in hostname_ips:
                if not ip.startswith("127.") and ip not in ips:
                    ips.append(ip)
        except Exception:
            pass
    if not ips:
        ips.append("127.0.0.1")
    return ips
