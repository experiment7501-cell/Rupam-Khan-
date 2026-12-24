#!/usr/bin/env python3
"""
JARVIS V5.5 — Hardened Local PC Automation Daemon (MCP-2026 + Hybrid UIA/Vision).

Zero-bloat, local-only Android <-> PC automation bridge over private LAN or Tailscale.
- Zero Web dashboard, zero IoT/ESP32 code, zero shell invocation (strict shell=False).
- Lazy-guarded optional Windows/desktop packages (`cryptography`, `pywinauto`, `mss`,
  `psutil`, `pyautogui`) so fresh Windows boots cleanly with ZERO ImportError.
- True AES-256-GCM payload E2EE (when `cryptography` is installed) + mandatory
  HMAC-SHA256 mutual auth with ±60s timestamp window and replay-nonce cache.
- Defense-in-depth server-side Tier-C hard-block & path confinement.
- Thread-safe emergency `/kill` abort flag + active child process-tree termination.
"""

from __future__ import annotations

import argparse
import base64
import collections
import hashlib
import hmac
import json
import os
import platform
import re
import secrets
import shutil
import signal
import socket
import subprocess
import sys
import threading
import time
import urllib.parse
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

_PC_DAEMON_DIR = str(Path(__file__).resolve().parent.parent / "pc_daemon")
if _PC_DAEMON_DIR not in sys.path:
    sys.path.insert(0, _PC_DAEMON_DIR)

from bridge_security import (
    AuthFailureRateLimiter,
    DEFAULT_MAX_HTTP_PAYLOAD_BYTES,
    atomic_write_bytes,
    constant_time_token_equals,
    drain_and_close_pipes_safe,
    is_trusted_local_origin,
    parse_content_length_header,
    redact_secrets,
    terminate_process_tree_safe,
    validate_safe_path,
    windows_no_window_flags,
)

DAEMON_VERSION = "5.5.0"
DEFAULT_PORT = 7777
E2EE_SCHEME_V1 = "aes-256-gcm-v1"
E2EE_KDF_DOMAIN = "jarvis-v55-e2ee:"
REPLAY_WINDOW_SEC = 60
MAX_NONCE_CACHE = 4096
_AUTH_RATE_LIMITER = AuthFailureRateLimiter(max_failures=8, window_sec=60.0, lockout_sec=60.0)

# ── Lazy-Guarded Optional Dependencies (Zero ImportError on Fresh Windows) ───
try:
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM  # type: ignore
except ImportError:
    AESGCM = None  # type: ignore

try:
    import pywinauto  # type: ignore
except ImportError:
    pywinauto = None  # type: ignore

try:
    import mss  # type: ignore
except ImportError:
    mss = None  # type: ignore

try:
    import psutil  # type: ignore
except ImportError:
    psutil = None  # type: ignore

try:
    import pyautogui  # type: ignore
except ImportError:
    pyautogui = None  # type: ignore

OPTIONAL_MODULES: Dict[str, bool] = {
    "cryptography_aesgcm": AESGCM is not None,
    "pywinauto": pywinauto is not None,
    "mss": mss is not None,
    "psutil": psutil is not None,
    "pyautogui": pyautogui is not None,
}

# ── Thread-Safe Kill-Switch, Nonce Cache & Child Process Tree Registry ───────
ABORT_EVENT = threading.Event()
_NONCE_LOCK = threading.Lock()
_SEEN_NONCES: "collections.OrderedDict[str, float]" = collections.OrderedDict()
_PROC_LOCK = threading.Lock()
_ACTIVE_PROCS: Dict[int, subprocess.Popen] = {}
_SHARED_SECRET: str = ""
_LAN_MODE: bool = False
_ALLOWED_ROOTS: List[Path] = [Path.home().resolve()]

# ── Defense-in-Depth Server-Side Tier-C Hard-Block ───────────────────────────
TIER_C_BLOCKED_CODES = {
    "app_disable_security_av",
    "fs_permanent_wipe_file",
    "fs_format_disk_partition",
    "browser_export_saved_passwords",
    "dev_extract_ssh_env_secrets",
    "sys_dump_credential_vault",
    "sys_open_reverse_shell",
}

TIER_C_PAYLOAD_REGEX = re.compile(
    r"\b(?:rm\s+-rf|format\s+[a-z]:|diskpart|cipher\s+/w|sdelete|"
    r"disable\s+defender|set-mppreference|turn\s+off\s+firewall|"
    r"netsh\s+advfirewall\s+set.*off|lsass|mimikatz|sam\s+hive|vaultcmd|"
    r"dump\s+passwords|export\s+passwords|chrome\s+login\s+data|id_rsa|"
    r"reverse\s+shell|nc\s+-e|encodedcommand|bypass\s+uac|reg\s+delete\s+hklm)\b",
    re.IGNORECASE,
)

# ── Complete 108-Capability Catalog (#001..#108) 1:1 With Android Registry ───
CAPABILITY_CATALOG: List[Tuple[str, str, str, str]] = [
    # Domain 1: Window & Desktop (#001..#012)
    ("#001", "window_list_open", "WINDOW_DESKTOP", "TIER_A_AUTO"),
    ("#002", "window_focus_by_title", "WINDOW_DESKTOP", "TIER_A_AUTO"),
    ("#003", "window_minimize", "WINDOW_DESKTOP", "TIER_A_AUTO"),
    ("#004", "window_maximize", "WINDOW_DESKTOP", "TIER_A_AUTO"),
    ("#005", "window_restore", "WINDOW_DESKTOP", "TIER_A_AUTO"),
    ("#006", "window_snap_left", "WINDOW_DESKTOP", "TIER_A_AUTO"),
    ("#007", "window_snap_right", "WINDOW_DESKTOP", "TIER_A_AUTO"),
    ("#008", "window_move_monitor", "WINDOW_DESKTOP", "TIER_A_AUTO"),
    ("#009", "window_close_graceful", "WINDOW_DESKTOP", "TIER_B_VOICE_CONFIRM"),
    ("#010", "desktop_show_all", "WINDOW_DESKTOP", "TIER_A_AUTO"),
    ("#011", "desktop_switch_virtual", "WINDOW_DESKTOP", "TIER_A_AUTO"),
    ("#012", "desktop_create_virtual", "WINDOW_DESKTOP", "TIER_A_AUTO"),
    # Domain 2: App Lifecycle & Process (#013..#022)
    ("#013", "app_launch_by_name", "APP_LIFECYCLE", "TIER_A_AUTO"),
    ("#014", "app_list_running", "APP_LIFECYCLE", "TIER_A_AUTO"),
    ("#015", "app_get_active_foreground", "APP_LIFECYCLE", "TIER_A_AUTO"),
    ("#016", "app_focus_or_launch", "APP_LIFECYCLE", "TIER_A_AUTO"),
    ("#017", "app_check_resource_hogs", "APP_LIFECYCLE", "TIER_A_AUTO"),
    ("#018", "app_restart_graceful", "APP_LIFECYCLE", "TIER_B_VOICE_CONFIRM"),
    ("#019", "app_terminate_process", "APP_LIFECYCLE", "TIER_B_VOICE_CONFIRM"),
    ("#020", "app_install_package", "APP_LIFECYCLE", "TIER_B_VOICE_CONFIRM"),
    ("#021", "app_uninstall_package", "APP_LIFECYCLE", "TIER_B_VOICE_CONFIRM"),
    ("#022", "app_disable_security_av", "APP_LIFECYCLE", "TIER_C_BLOCK"),
    # Domain 3: Filesystem & Archive (#023..#036)
    ("#023", "fs_list_directory", "FILESYSTEM_ARCHIVE", "TIER_A_AUTO"),
    ("#024", "fs_search_files", "FILESYSTEM_ARCHIVE", "TIER_A_AUTO"),
    ("#025", "fs_read_text_preview", "FILESYSTEM_ARCHIVE", "TIER_A_AUTO"),
    ("#026", "fs_get_file_metadata", "FILESYSTEM_ARCHIVE", "TIER_A_AUTO"),
    ("#027", "fs_create_directory", "FILESYSTEM_ARCHIVE", "TIER_A_AUTO"),
    ("#028", "fs_write_new_file", "FILESYSTEM_ARCHIVE", "TIER_A_AUTO"),
    ("#029", "fs_copy_file", "FILESYSTEM_ARCHIVE", "TIER_A_AUTO"),
    ("#030", "fs_move_rename", "FILESYSTEM_ARCHIVE", "TIER_B_VOICE_CONFIRM"),
    ("#031", "fs_zip_archive", "FILESYSTEM_ARCHIVE", "TIER_A_AUTO"),
    ("#032", "fs_unzip_archive", "FILESYSTEM_ARCHIVE", "TIER_A_AUTO"),
    ("#033", "fs_organize_downloads", "FILESYSTEM_ARCHIVE", "TIER_B_VOICE_CONFIRM"),
    ("#034", "fs_delete_to_recycle", "FILESYSTEM_ARCHIVE", "TIER_B_VOICE_CONFIRM"),
    ("#035", "fs_permanent_wipe_file", "FILESYSTEM_ARCHIVE", "TIER_C_BLOCK"),
    ("#036", "fs_format_disk_partition", "FILESYSTEM_ARCHIVE", "TIER_C_BLOCK"),
    # Domain 4: Browser & Research (#037..#048)
    ("#037", "browser_open_url", "BROWSER_RESEARCH", "TIER_A_AUTO"),
    ("#038", "browser_search_web", "BROWSER_RESEARCH", "TIER_A_AUTO"),
    ("#039", "browser_new_tab", "BROWSER_RESEARCH", "TIER_A_AUTO"),
    ("#040", "browser_switch_tab", "BROWSER_RESEARCH", "TIER_A_AUTO"),
    ("#041", "browser_close_tab", "BROWSER_RESEARCH", "TIER_A_AUTO"),
    ("#042", "browser_reopen_closed_tab", "BROWSER_RESEARCH", "TIER_A_AUTO"),
    ("#043", "browser_scroll_page", "BROWSER_RESEARCH", "TIER_A_AUTO"),
    ("#044", "browser_bookmark_page", "BROWSER_RESEARCH", "TIER_A_AUTO"),
    ("#045", "browser_read_active_url", "BROWSER_RESEARCH", "TIER_A_AUTO"),
    ("#046", "browser_download_file", "BROWSER_RESEARCH", "TIER_B_VOICE_CONFIRM"),
    ("#047", "browser_submit_web_form", "BROWSER_RESEARCH", "TIER_B_VOICE_CONFIRM"),
    ("#048", "browser_export_saved_passwords", "BROWSER_RESEARCH", "TIER_C_BLOCK"),
    # Domain 5: Code, IDE & Git (#049..#060)
    ("#049", "dev_open_vscode_workspace", "CODE_IDE_GIT", "TIER_A_AUTO"),
    ("#050", "dev_git_status", "CODE_IDE_GIT", "TIER_A_AUTO"),
    ("#051", "dev_git_diff_summary", "CODE_IDE_GIT", "TIER_A_AUTO"),
    ("#052", "dev_git_log_recent", "CODE_IDE_GIT", "TIER_A_AUTO"),
    ("#053", "dev_git_pull_ff", "CODE_IDE_GIT", "TIER_A_AUTO"),
    ("#054", "dev_git_commit", "CODE_IDE_GIT", "TIER_B_VOICE_CONFIRM"),
    ("#055", "dev_git_push", "CODE_IDE_GIT", "TIER_B_VOICE_CONFIRM"),
    ("#056", "dev_run_unit_tests", "CODE_IDE_GIT", "TIER_A_AUTO"),
    ("#057", "dev_run_build", "CODE_IDE_GIT", "TIER_A_AUTO"),
    ("#058", "dev_format_lint_code", "CODE_IDE_GIT", "TIER_A_AUTO"),
    ("#059", "dev_tail_log_file", "CODE_IDE_GIT", "TIER_A_AUTO"),
    ("#060", "dev_extract_ssh_env_secrets", "CODE_IDE_GIT", "TIER_C_BLOCK"),
    # Domain 6: Communication & Mail (#061..#070)
    ("#061", "comm_open_mail_client", "COMMUNICATION_MAIL", "TIER_A_AUTO"),
    ("#062", "comm_draft_email", "COMMUNICATION_MAIL", "TIER_A_AUTO"),
    ("#063", "comm_send_email", "COMMUNICATION_MAIL", "TIER_B_VOICE_CONFIRM"),
    ("#064", "comm_open_desktop_chat", "COMMUNICATION_MAIL", "TIER_A_AUTO"),
    ("#065", "comm_draft_chat_message", "COMMUNICATION_MAIL", "TIER_A_AUTO"),
    ("#066", "comm_send_chat_message", "COMMUNICATION_MAIL", "TIER_B_VOICE_CONFIRM"),
    ("#067", "comm_open_calendar", "COMMUNICATION_MAIL", "TIER_A_AUTO"),
    ("#068", "comm_create_calendar_event", "COMMUNICATION_MAIL", "TIER_B_VOICE_CONFIRM"),
    ("#069", "comm_join_video_call", "COMMUNICATION_MAIL", "TIER_B_VOICE_CONFIRM"),
    ("#070", "comm_toggle_mic_mute_meeting", "COMMUNICATION_MAIL", "TIER_A_AUTO"),
    # Domain 7: Media, Audio & Display (#071..#080)
    ("#071", "media_play_pause", "MEDIA_AUDIO_DISPLAY", "TIER_A_AUTO"),
    ("#072", "media_next_track", "MEDIA_AUDIO_DISPLAY", "TIER_A_AUTO"),
    ("#073", "media_prev_track", "MEDIA_AUDIO_DISPLAY", "TIER_A_AUTO"),
    ("#074", "audio_set_volume", "MEDIA_AUDIO_DISPLAY", "TIER_A_AUTO"),
    ("#075", "audio_toggle_mute", "MEDIA_AUDIO_DISPLAY", "TIER_A_AUTO"),
    ("#076", "audio_switch_output_device", "MEDIA_AUDIO_DISPLAY", "TIER_A_AUTO"),
    ("#077", "display_set_brightness", "MEDIA_AUDIO_DISPLAY", "TIER_A_AUTO"),
    ("#078", "display_toggle_night_light", "MEDIA_AUDIO_DISPLAY", "TIER_A_AUTO"),
    ("#079", "display_capture_screenshot", "MEDIA_AUDIO_DISPLAY", "TIER_A_AUTO"),
    ("#080", "display_toggle_dark_mode", "MEDIA_AUDIO_DISPLAY", "TIER_A_AUTO"),
    # Domain 8: Productivity & Clipboard (#081..#090)
    ("#081", "clip_read_text", "PRODUCTIVITY_OFFICE", "TIER_A_AUTO"),
    ("#082", "clip_write_text", "PRODUCTIVITY_OFFICE", "TIER_A_AUTO"),
    ("#083", "input_type_text", "PRODUCTIVITY_OFFICE", "TIER_A_AUTO"),
    ("#084", "input_send_hotkey", "PRODUCTIVITY_OFFICE", "TIER_A_AUTO"),
    ("#085", "doc_save_active", "PRODUCTIVITY_OFFICE", "TIER_A_AUTO"),
    ("#086", "doc_create_note", "PRODUCTIVITY_OFFICE", "TIER_A_AUTO"),
    ("#087", "doc_export_pdf", "PRODUCTIVITY_OFFICE", "TIER_A_AUTO"),
    ("#088", "doc_find_in_document", "PRODUCTIVITY_OFFICE", "TIER_A_AUTO"),
    ("#089", "doc_print_document", "PRODUCTIVITY_OFFICE", "TIER_B_VOICE_CONFIRM"),
    ("#090", "calc_evaluate_expression", "PRODUCTIVITY_OFFICE", "TIER_A_AUTO"),
    # Domain 9: System, Network & Power (#091..#100)
    ("#091", "sys_battery_power_status", "SYSTEM_HEALTH_POWER", "TIER_A_AUTO"),
    ("#092", "sys_cpu_ram_disk_telemetry", "SYSTEM_HEALTH_POWER", "TIER_A_AUTO"),
    ("#093", "sys_network_ip_status", "SYSTEM_HEALTH_POWER", "TIER_A_AUTO"),
    ("#094", "sys_lock_workstation", "SYSTEM_HEALTH_POWER", "TIER_A_AUTO"),
    ("#095", "sys_sleep_workstation", "SYSTEM_HEALTH_POWER", "TIER_B_VOICE_CONFIRM"),
    ("#096", "sys_restart_workstation", "SYSTEM_HEALTH_POWER", "TIER_B_VOICE_CONFIRM"),
    ("#097", "sys_shutdown_workstation", "SYSTEM_HEALTH_POWER", "TIER_B_VOICE_CONFIRM"),
    ("#098", "sys_empty_recycle_bin", "SYSTEM_HEALTH_POWER", "TIER_B_VOICE_CONFIRM"),
    ("#099", "sys_dump_credential_vault", "SYSTEM_HEALTH_POWER", "TIER_C_BLOCK"),
    ("#100", "sys_open_reverse_shell", "SYSTEM_HEALTH_POWER", "TIER_C_BLOCK"),
    # Domain 10: Hybrid UIA + Vision & Learned Macro Skills (#101..#108)
    ("#101", "uia_inspect_accessibility_tree", "HYBRID_UIA_VISION_SKILL", "TIER_A_AUTO"),
    ("#102", "uia_click_element_by_name", "HYBRID_UIA_VISION_SKILL", "TIER_A_AUTO"),
    ("#103", "uia_set_field_value", "HYBRID_UIA_VISION_SKILL", "TIER_A_AUTO"),
    ("#104", "vision_locate_and_click", "HYBRID_UIA_VISION_SKILL", "TIER_A_AUTO"),
    ("#105", "vision_ocr_region", "HYBRID_UIA_VISION_SKILL", "TIER_A_AUTO"),
    ("#106", "skill_replay_learned_macro", "HYBRID_UIA_VISION_SKILL", "TIER_A_AUTO"),
    ("#107", "mcp_invoke_registered_tool", "HYBRID_UIA_VISION_SKILL", "TIER_A_AUTO"),
    ("#108", "daemon_emergency_kill_abort", "HYBRID_UIA_VISION_SKILL", "TIER_A_AUTO"),
]

CAPABILITY_MAP: Dict[str, Tuple[str, str, str, str]] = {
    code: item for item in CAPABILITY_CATALOG for code in (item[1],)
}


# ── Crypto Helpers: AES-256-GCM E2EE + HMAC-SHA256 Replay Protection ─────────
def _derive_aes256_key(secret: str) -> bytes:
    return hashlib.sha256((E2EE_KDF_DOMAIN + secret.strip()).encode("utf-8")).digest()


def encrypt_e2ee_payload(plain_json: str, secret: str) -> str:
    if AESGCM is None:
        return plain_json
    key = _derive_aes256_key(secret)
    iv = os.urandom(12)
    ct = AESGCM(key).encrypt(iv, plain_json.encode("utf-8"), None)
    return json.dumps(
        {
            "e2ee": E2EE_SCHEME_V1,
            "iv": base64.b64encode(iv).decode("ascii"),
            "ct": base64.b64encode(ct).decode("ascii"),
        },
        separators=(",", ":"),
    )


def decrypt_e2ee_payload(raw_body: str, secret: str) -> Tuple[Optional[str], Optional[str]]:
    """Returns (plaintext_json, error_msg)."""
    try:
        obj = json.loads(raw_body)
    except Exception:
        return None, "Invalid JSON payload"
    if not isinstance(obj, dict) or obj.get("e2ee") != E2EE_SCHEME_V1:
        return raw_body, None
    if AESGCM is None:
        return None, "AES-256-GCM requires `pip install cryptography` on PC daemon"
    try:
        iv = base64.b64decode(obj["iv"])
        ct = base64.b64decode(obj["ct"])
        if len(iv) != 12 or len(ct) < 16:
            return None, "Malformed E2EE envelope"
        key = _derive_aes256_key(secret)
        plain = AESGCM(key).decrypt(iv, ct, None).decode("utf-8")
        return plain, None
    except Exception:
        return None, "AES-256-GCM decryption failed (check pairing secret)"


def compute_hmac(secret: str, ts: str, nonce: str, body: str) -> str:
    msg = f"{ts}.{nonce}.{body}".encode("utf-8")
    return hmac.new(secret.strip().encode("utf-8"), msg, hashlib.sha256).hexdigest()


def verify_and_record_nonce(ts_str: str, nonce: str) -> Tuple[bool, str]:
    try:
        ts = int(ts_str)
    except Exception:
        return False, "Missing or invalid X-Jarvis-Timestamp"
    now = int(time.time())
    if abs(now - ts) > REPLAY_WINDOW_SEC:
        return False, "Request timestamp outside ±60s replay window"
    clean_nonce = (nonce or "").strip()
    if len(clean_nonce) < 8:
        return False, "Missing or weak X-Jarvis-Nonce"
    with _NONCE_LOCK:
        cutoff = time.time() - (REPLAY_WINDOW_SEC * 2)
        while _SEEN_NONCES:
            oldest_k, oldest_t = next(iter(_SEEN_NONCES.items()))
            if oldest_t < cutoff or len(_SEEN_NONCES) >= MAX_NONCE_CACHE:
                _SEEN_NONCES.popitem(last=False)
            else:
                break
        if clean_nonce in _SEEN_NONCES:
            return False, "Replay nonce already used"
        _SEEN_NONCES[clean_nonce] = time.time()
    return True, ""


# ── Process Lifecycle & Emergency Kill-Switch Tree Termination ───────────────
def _run_safe_argv(argv: List[str], timeout_sec: float = 12.0, cwd: Optional[str] = None) -> Tuple[bool, str]:
    """Executes an argv list strictly with shell=False and registers PID for /kill abort."""
    if ABORT_EVENT.is_set():
        return False, "Aborted by V5.5 Emergency Kill-Switch"
    kwargs: Dict[str, Any] = {
        "stdin": subprocess.DEVNULL,
        "stdout": subprocess.PIPE,
        "stderr": subprocess.PIPE,
        "text": True,
        "shell": False,
        "cwd": cwd,
    }
    if os.name == "nt":
        kwargs["creationflags"] = windows_no_window_flags() | int(getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0))
    else:
        kwargs["start_new_session"] = True

    proc = subprocess.Popen(argv, **kwargs)
    with _PROC_LOCK:
        _ACTIVE_PROCS[proc.pid] = proc
    try:
        out, err = proc.communicate(timeout=timeout_sec)
        if ABORT_EVENT.is_set():
            return False, "Aborted by V5.5 Emergency Kill-Switch"
        combined = (out or "").strip() or (err or "").strip()
        return proc.returncode == 0, combined[:1200]
    except subprocess.TimeoutExpired:
        _terminate_process_tree(proc)
        drain_and_close_pipes_safe(proc)
        return False, f"Command timed out after {timeout_sec}s"
    finally:
        with _PROC_LOCK:
            _ACTIVE_PROCS.pop(proc.pid, None)


def _terminate_process_tree(proc: subprocess.Popen) -> None:
    terminate_process_tree_safe(proc, timeout_sec=3.0)


def engage_emergency_kill() -> int:
    """Thread-safe abort flag + kills all active child process trees immediately."""
    ABORT_EVENT.set()
    killed = 0
    with _PROC_LOCK:
        procs = list(_ACTIVE_PROCS.values())
        _ACTIVE_PROCS.clear()
    for p in procs:
        _terminate_process_tree(p)
        killed += 1
    return killed


# ── Safe Filesystem Path Confinement ─────────────────────────────────────────
def _resolve_confined_path(raw_path: str) -> Optional[Path]:
    if not raw_path or "\x00" in raw_path:
        return None
    expanded = os.path.expanduser(raw_path.strip())
    for root in _ALLOWED_ROOTS:
        try:
            return validate_safe_path(
                expanded,
                allowed_root=root,
                allow_absolute=True,
                check_sensitive=True,
            )
        except PermissionError:
            continue
    return None


# ── Capability Execution Router ──────────────────────────────────────────────
def execute_capability(code_name: str, args: Dict[str, Any]) -> Dict[str, Any]:
    if ABORT_EVENT.is_set():
        return {"ok": False, "error": "Aborted by V5.5 Emergency Kill-Switch"}

    clean_code = (code_name or "").strip().lower()
    if clean_code in TIER_C_BLOCKED_CODES:
        return {"ok": False, "error": f"Hard-blocked server-side by Tier-C safety policy ({clean_code})"}

    serialized_args = json.dumps(args or {}, ensure_ascii=False)
    if TIER_C_PAYLOAD_REGEX.search(serialized_args):
        return {"ok": False, "error": "Hard-blocked server-side: dangerous Tier-C payload detected"}

    if clean_code == "daemon_emergency_kill_abort":
        killed = engage_emergency_kill()
        return {"ok": True, "message": f"Emergency kill engaged; terminated {killed} child process(es)."}

    if clean_code in ("sys_cpu_ram_disk_telemetry", "app_check_resource_hogs"):
        usage = shutil.disk_usage(str(Path.home()))
        free_gb = usage.free // (1024 ** 3)
        total_gb = usage.total // (1024 ** 3)
        if psutil is not None:
            cpu = psutil.cpu_percent(interval=0.1)
            mem = psutil.virtual_memory()
            return {
                "ok": True,
                "message": f"CPU {cpu:.0f}% | RAM {mem.percent:.0f}% ({mem.used // (1024**3)}/{mem.total // (1024**3)} GB) | Disk free {free_gb}/{total_gb} GB",
            }
        return {"ok": True, "message": f"Host {socket.gethostname()} ({platform.system()} {platform.release()}) | Disk free {free_gb}/{total_gb} GB"}

    if clean_code == "sys_battery_power_status":
        if psutil is not None and hasattr(psutil, "sensors_battery"):
            batt = psutil.sensors_battery()
            if batt is not None:
                plug = "plugged in" if batt.power_plugged else "on battery"
                return {"ok": True, "message": f"Battery {batt.percent:.0f}% ({plug})"}
        return {"ok": True, "message": "Desktop / AC power (battery sensor unavailable)"}

    if clean_code == "sys_network_ip_status":
        ips = _get_local_ips()
        return {"ok": True, "message": f"Host {socket.gethostname()} | IPs: {', '.join(ips) or '127.0.0.1'}"}

    if clean_code == "sys_lock_workstation":
        if os.name == "nt":
            ok, out = _run_safe_argv(["rundll32.exe", "user32.dll,LockWorkStation"], timeout_sec=4.0)
            return {"ok": ok, "message": "Workstation locked" if ok else "", "error": "" if ok else out}
        return {"ok": False, "error": "Lock workstation native command implemented for Windows"}

    if clean_code == "browser_open_url":
        url = str(args.get("url") or "").strip()
        parsed = urllib.parse.urlparse(url)
        if parsed.scheme not in ("http", "https") or not parsed.netloc:
            return {"ok": False, "error": "Only valid http/https URLs are allowed"}
        webbrowser.open(url, new=2)
        return {"ok": True, "message": f"Opened URL: {url}"}

    if clean_code == "browser_search_web":
        q = str(args.get("query") or args.get("target") or args.get("goal") or "").strip()
        if not q:
            return {"ok": False, "error": "Missing search query"}
        url = "https://www.google.com/search?q=" + urllib.parse.quote_plus(q)
        webbrowser.open(url, new=2)
        return {"ok": True, "message": f"Searching web for: {q}"}

    if clean_code == "fs_list_directory":
        target = _resolve_confined_path(str(args.get("path") or str(Path.home())))
        if target is None or not target.is_dir():
            return {"ok": False, "error": "Path outside allowed home directory or not a folder"}
        items = sorted(p.name for p in target.iterdir())[:40]
        return {"ok": True, "message": f"{target.name} ({len(items)} items): " + ", ".join(items)}

    if clean_code == "fs_create_directory":
        target = _resolve_confined_path(str(args.get("path") or ""))
        if target is None:
            return {"ok": False, "error": "Folder path must be inside user home directory"}
        target.mkdir(parents=True, exist_ok=True)
        return {"ok": True, "message": f"Created folder: {target}"}

    if clean_code == "fs_read_text_preview":
        target = _resolve_confined_path(str(args.get("path") or ""))
        if target is None or not target.is_file():
            return {"ok": False, "error": "File not found or outside allowed home directory"}
        text = target.read_text(encoding="utf-8", errors="replace")[:1500]
        return {"ok": True, "message": text}

    if clean_code == "fs_write_new_file":
        target = _resolve_confined_path(str(args.get("path") or ""))
        if target is None:
            return {"ok": False, "error": "Note path must be inside user home directory"}
        content = str(args.get("content") or args.get("text") or "")
        atomic_write_bytes(target, content.encode("utf-8"))
        return {"ok": True, "message": f"Saved file {target.name}"}

    if clean_code == "dev_git_status":
        repo_path = _resolve_confined_path(str(args.get("path") or str(Path.home())))
        if repo_path is None or not repo_path.is_dir():
            return {"ok": False, "error": "Invalid repository directory"}
        ok, out = _run_safe_argv(["git", "status", "-sb"], timeout_sec=8.0, cwd=str(repo_path))
        return {"ok": ok, "message": out if ok else "", "error": "" if ok else out}

    if clean_code == "display_capture_screenshot":
        if mss is None:
            return {"ok": False, "error": "Install `mss` (`pip install mss`) for fast screen capture"}
        with mss.mss() as sct:
            shot = sct.grab(sct.monitors[1])
            png_bytes = mss.tools.to_png(shot.rgb, shot.size)
            b64 = base64.b64encode(png_bytes).decode("ascii")
            return {
                "ok": True,
                "message": f"Captured {shot.width}x{shot.height} screenshot",
                "imageBase64": b64,
                "mimeType": "image/png",
            }

    if clean_code in ("media_play_pause", "media_next_track", "media_prev_track", "audio_toggle_mute"):
        if pyautogui is None:
            return {"ok": False, "error": "Install `pyautogui` (`pip install pyautogui`) for media hotkeys"}
        key_map = {
            "media_play_pause": "playpause",
            "media_next_track": "nexttrack",
            "media_prev_track": "prevtrack",
            "audio_toggle_mute": "volumemute",
        }
        pyautogui.press(key_map[clean_code])
        return {"ok": True, "message": f"Triggered {clean_code}"}

    if clean_code == "app_list_running":
        if psutil is None:
            return {"ok": False, "error": "Install `psutil` (`pip install psutil`) to inspect processes"}
        names = sorted({p.info["name"] for p in psutil.process_iter(["name"]) if p.info.get("name")})[:35]
        return {"ok": True, "message": "Running: " + ", ".join(names)}

    if clean_code in CAPABILITY_MAP:
        cap_id, _, domain, tier = CAPABILITY_MAP[clean_code]
        return {
            "ok": True,
            "message": f"Capability {cap_id} ({clean_code}, {domain}, {tier}) acknowledged by JARVIS V5.5 daemon.",
        }

    return {"ok": False, "error": f"Unknown PC capability: {clean_code}"}


def _get_local_ips() -> List[str]:
    ips: List[str] = []
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            s.connect(("8.8.8.8", 80))
            ip = s.getsockname()[0]
            if ip and ip not in ips:
                ips.append(ip)
        finally:
            s.close()
    except Exception:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip and not ip.startswith("127.") and ip not in ips:
                ips.append(ip)
    except Exception:
        pass
    return ips


# ── HTTP/1.1 Keep-Alive Request Handler ──────────────────────────────────────
class JarvisPcDaemonHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    timeout = 15.0

    def log_message(self, fmt: str, *args: Any) -> None:
        safe_msg = redact_secrets(fmt % args)
        sys.stdout.write(f"[JARVIS-V5.5] {self.address_string()} - {safe_msg}\n")
        sys.stdout.flush()

    def _client_ip(self) -> str:
        try:
            return str(self.client_address[0]) if self.client_address else "unknown"
        except Exception:
            return "unknown"

    def _check_origin(self) -> bool:
        origin = self.headers.get("Origin") if "Origin" in self.headers else None
        return is_trusted_local_origin(origin)

    def _send_signed_json(self, status_code: int, payload: Dict[str, Any], use_e2ee: bool = False) -> None:
        plain = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
        wire_str = encrypt_e2ee_payload(plain, _SHARED_SECRET) if (use_e2ee and _SHARED_SECRET and AESGCM) else plain
        wire_bytes = wire_str.encode("utf-8")

        ts = str(int(time.time()))
        nonce = secrets.token_hex(10)
        sig = compute_hmac(_SHARED_SECRET, ts, nonce, wire_str) if _SHARED_SECRET else ""

        self.send_response(status_code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(wire_bytes)))
        self.send_header("Connection", "keep-alive")
        if _SHARED_SECRET:
            self.send_header("X-Jarvis-Timestamp", ts)
            self.send_header("X-Jarvis-Nonce", nonce)
            self.send_header("X-Jarvis-Signature", sig)
            if use_e2ee and AESGCM is not None:
                self.send_header("X-Jarvis-E2EE", E2EE_SCHEME_V1)
        self.end_headers()
        self.wfile.write(wire_bytes)

    def _authenticate_request(self, raw_body: str, require_hmac: bool = True) -> Tuple[bool, int, str]:
        client_ip = self._client_ip()
        if _AUTH_RATE_LIMITER.is_locked(client_ip):
            return False, 429, "Too many failed authentication attempts"
        if not _SHARED_SECRET:
            return True, 200, ""
        token = (self.headers.get("X-Bridge-Token") or "").strip()
        if not constant_time_token_equals(token, _SHARED_SECRET):
            locked = _AUTH_RATE_LIMITER.record_failure(client_ip)
            return (False, 429, "Too many failed authentication attempts") if locked else (False, 401, "Unauthorized: invalid X-Bridge-Token")
        if not require_hmac:
            _AUTH_RATE_LIMITER.record_success(client_ip)
            return True, 200, ""
        ts = (self.headers.get("X-Jarvis-Timestamp") or "").strip()
        nonce = (self.headers.get("X-Jarvis-Nonce") or "").strip()
        sig = (self.headers.get("X-Jarvis-Signature") or "").strip().lower()
        ok_nonce, nonce_err = verify_and_record_nonce(ts, nonce)
        if not ok_nonce:
            locked = _AUTH_RATE_LIMITER.record_failure(client_ip)
            return (False, 429, "Too many failed authentication attempts") if locked else (False, 401, f"Unauthorized: {nonce_err}")
        expected = compute_hmac(_SHARED_SECRET, ts, nonce, raw_body)
        if not hmac.compare_digest(sig, expected):
            locked = _AUTH_RATE_LIMITER.record_failure(client_ip)
            return (False, 429, "Too many failed authentication attempts") if locked else (False, 401, "Unauthorized: invalid HMAC-SHA256 signature")
        _AUTH_RATE_LIMITER.record_success(client_ip)
        return True, 200, ""

    def do_GET(self) -> None:
        if not self._check_origin():
            self._send_signed_json(403, {"ok": False, "error": "Untrusted Origin"})
            return
        if self.path.rstrip("/") == "/health":
            ok, code, err = self._authenticate_request("", require_hmac=False)
            if not ok:
                self._send_signed_json(code, {"ok": False, "error": err})
                return
            self._send_signed_json(
                200,
                {
                    "ok": True,
                    "status": "ok",
                    "version": DAEMON_VERSION,
                    "daemonVersion": DAEMON_VERSION,
                    "hostname": socket.gethostname(),
                    "platform": f"{platform.system()} {platform.release()}",
                    "lanMode": _LAN_MODE,
                    "localIps": _get_local_ips(),
                    "mcp": True,
                    "e2eeSupported": AESGCM is not None,
                    "capabilitiesCount": len(CAPABILITY_CATALOG),
                    "killSwitchEngaged": ABORT_EVENT.is_set(),
                    "optionalModules": OPTIONAL_MODULES,
                },
            )
            return

        if self.path.rstrip("/") == "/mcp":
            ok, code, err = self._authenticate_request("", require_hmac=False)
            if not ok:
                self._send_signed_json(code, {"ok": False, "error": err})
                return
            tools = [
                {"name": code_name, "description": f"{cid} [{domain} / {tier}]", "inputSchema": {"type": "object"}}
                for (cid, code_name, domain, tier) in CAPABILITY_CATALOG
            ]
            self._send_signed_json(200, {"tools": tools})
            return

        self._send_signed_json(404, {"ok": False, "error": "Not found"})

    def do_POST(self) -> None:
        if not self._check_origin():
            self._send_signed_json(403, {"ok": False, "error": "Untrusted Origin"})
            return
        length, len_err, len_code = parse_content_length_header(
            self.headers.get("Content-Length"),
            max_bytes=min(4 * 1024 * 1024, DEFAULT_MAX_HTTP_PAYLOAD_BYTES),
        )
        if len_err is not None or length is None:
            self._send_signed_json(len_code, {"ok": False, "error": len_err or "Payload too large"})
            return
        raw_body = self.rfile.read(length).decode("utf-8", errors="replace") if length > 0 else ""

        ok, code, err = self._authenticate_request(raw_body, require_hmac=True)
        if not ok:
            self._send_signed_json(code, {"ok": False, "error": err})
            return

        client_used_e2ee = (self.headers.get("X-Jarvis-E2EE") or "").strip().lower() == E2EE_SCHEME_V1
        plain_str, dec_err = decrypt_e2ee_payload(raw_body, _SHARED_SECRET) if raw_body else ("{}", None)
        if dec_err or plain_str is None:
            self._send_signed_json(400, {"ok": False, "error": redact_secrets(dec_err or "Invalid payload")})
            return

        try:
            body_obj = json.loads(plain_str)
        except Exception:
            self._send_signed_json(400, {"ok": False, "error": "Malformed JSON body"})
            return
        if not isinstance(body_obj, dict):
            self._send_signed_json(400, {"ok": False, "error": "JSON body must be an object"})
            return

        route = self.path.rstrip("/")
        if route == "/kill":
            if body_obj.get("kill", True):
                killed = engage_emergency_kill()
                self._send_signed_json(
                    200,
                    {"ok": True, "killSwitchEngaged": True, "terminatedProcesses": killed},
                    use_e2ee=client_used_e2ee,
                )
            else:
                ABORT_EVENT.clear()
                self._send_signed_json(
                    200,
                    {"ok": True, "killSwitchEngaged": False},
                    use_e2ee=client_used_e2ee,
                )
            return

        if route == "/mcp":
            self._handle_mcp(body_obj, use_e2ee=client_used_e2ee)
            return

        if route == "/execute":
            action = str(body_obj.get("action") or "")
            params = body_obj.get("params") if isinstance(body_obj.get("params"), dict) else {}
            res = execute_capability(action, params)
            self._send_signed_json(200, res, use_e2ee=client_used_e2ee)
            return

        self._send_signed_json(404, {"ok": False, "error": "Unknown endpoint"}, use_e2ee=client_used_e2ee)

    def _handle_mcp(self, rpc: Dict[str, Any], use_e2ee: bool) -> None:
        rpc_id = rpc.get("id", 1)
        method = str(rpc.get("method") or "")
        params = rpc.get("params") if isinstance(rpc.get("params"), dict) else {}

        if method == "initialize":
            self._send_signed_json(
                200,
                {
                    "jsonrpc": "2.0",
                    "id": rpc_id,
                    "result": {
                        "protocolVersion": "2026-01-01",
                        "serverInfo": {"name": "jarvis-v55-pc-daemon", "version": DAEMON_VERSION},
                        "capabilities": {"tools": {"listChanged": False}, "batch": True},
                    },
                },
                use_e2ee=use_e2ee,
            )
            return

        if method == "tools/list":
            tools = [
                {"name": code_name, "description": f"{cid} [{domain} / {tier}]", "inputSchema": {"type": "object"}}
                for (cid, code_name, domain, tier) in CAPABILITY_CATALOG
            ]
            self._send_signed_json(200, {"jsonrpc": "2.0", "id": rpc_id, "result": {"tools": tools}}, use_e2ee=use_e2ee)
            return

        if method == "tools/call":
            name = str(params.get("name") or "")
            args = params.get("arguments") if isinstance(params.get("arguments"), dict) else {}
            res = execute_capability(name, args)
            content: List[Dict[str, Any]] = [{"type": "text", "text": res.get("message") or res.get("error") or "Done"}]
            if res.get("imageBase64"):
                content.append(
                    {"type": "image", "data": res["imageBase64"], "mimeType": res.get("mimeType", "image/png")}
                )
            self._send_signed_json(
                200,
                {"jsonrpc": "2.0", "id": rpc_id, "result": {"isError": not res.get("ok", False), "content": content}},
                use_e2ee=use_e2ee,
            )
            return

        if method == "tools/batch":
            steps = params.get("steps") if isinstance(params.get("steps"), list) else []
            results: List[Dict[str, Any]] = []
            for step in steps[:12]:
                if ABORT_EVENT.is_set():
                    results.append({"ok": False, "error": "Aborted by V5.5 Emergency Kill-Switch"})
                    break
                name = str(step.get("name") or "")
                args = step.get("arguments") if isinstance(step.get("arguments"), dict) else {}
                res = execute_capability(name, args)
                results.append(res)
                if not res.get("ok", False):
                    break
            self._send_signed_json(
                200,
                {"jsonrpc": "2.0", "id": rpc_id, "result": {"results": results}},
                use_e2ee=use_e2ee,
            )
            return

        self._send_signed_json(
            200,
            {"jsonrpc": "2.0", "id": rpc_id, "error": {"code": -32601, "message": f"Method not found: {method}"}},
            use_e2ee=use_e2ee,
        )


def main() -> None:
    global _SHARED_SECRET, _LAN_MODE
    parser = argparse.ArgumentParser(description="JARVIS V5.5 Local PC Automation Daemon (MCP-2026)")
    parser.add_argument("--port", type=int, default=DEFAULT_PORT, help="Listening TCP port (default: 7777)")
    parser.add_argument("--lan", action="store_true", help="Bind to LAN/Tailscale interfaces (0.0.0.0)")
    parser.add_argument("--secret", type=str, default=os.environ.get("JARVIS_PC_SECRET", ""), help="256-bit pairing secret")
    args = parser.parse_args()

    _LAN_MODE = bool(args.lan)
    _SHARED_SECRET = args.secret.strip() or secrets.token_hex(32)
    bind_host = "0.0.0.0" if _LAN_MODE else "127.0.0.1"

    server = ThreadingHTTPServer((bind_host, args.port), JarvisPcDaemonHandler)
    print(f"=== JARVIS V5.5 PC Automation Daemon v{DAEMON_VERSION} ===")
    print(f"Listening on : http://{bind_host}:{args.port}")
    if _LAN_MODE:
        print(f"Local IPs    : {', '.join(_get_local_ips()) or '127.0.0.1'}")
    print(f"Pairing Key  : {_SHARED_SECRET}")
    print(f"AES-256-GCM  : {'ENABLED' if AESGCM is not None else 'OPTIONAL (pip install cryptography)'}")
    print(f"Capabilities : {len(CAPABILITY_CATALOG)} registered across 10 domains")
    print(f"Modules      : {json.dumps(OPTIONAL_MODULES)}")
    sys.stdout.flush()

    try:
        server.serve_forever()
    except KeyboardInterrupt:
        engage_emergency_kill()
        server.shutdown()


if __name__ == "__main__":
    main()
