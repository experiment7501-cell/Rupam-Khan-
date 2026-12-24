"""
JARVIS Wave 4A — Shared Pure-Python Bridge Security, Path/Archive, Subprocess,
Windows Asyncio Survival & Atomic Persistence Helpers (`bridge_security.py`).

Single source of truth imported by:
- `pc_daemon/jarvis_pc_daemon.py`
- `pc_daemon/handlers/base.py`
- `pc_daemon/handlers/filesystem_archive.py`
- `pc_daemon/pc_diagnostics.py`
- `companion/jarvis_os_bridge.py`
- `companion/jarvis_pc_daemon.py`

Zero third-party dependencies (100% Python stdlib). Deterministic on both Linux CI and Windows.
"""

from __future__ import annotations

import asyncio
import hmac
import json
import logging
import os
from pathlib import Path
import re
import signal
import stat
import subprocess
import tarfile
import tempfile
import threading
import time
from typing import Any, Callable, Dict, List, Optional, Sequence, Tuple
import urllib.parse
import zipfile

# ==============================================================================
# 1. Transport Limits, CSWSH Origin Validation & Constant-Time Auth
# ==============================================================================

DEFAULT_MAX_WS_PAYLOAD_BYTES: int = 4 * 1024 * 1024      # 4 MiB (matches Android screenshots & handoff chunks)
DEFAULT_MAX_HTTP_PAYLOAD_BYTES: int = 8 * 1024 * 1024    # 8 MiB (matches base64 image payloads on HTTP bridge)
DEFAULT_OPEN_HANDSHAKE_TIMEOUT_SEC: float = 8.0          # Bounded unauthenticated handshake timeout
DEFAULT_MAX_CONCURRENT_WS_CLIENTS: int = 8

# Strict localhost/127.0.0.1 origin pattern (with optional port). Port range 1..65535 checked in Python.
TRUSTED_LOCAL_ORIGIN_REGEX: re.Pattern[str] = re.compile(
    r"^https?://(?:localhost|127\.0\.0\.1)(?::[1-9][0-9]{0,4})?$"
)

# `None` MUST be used (never `""`) to allow native Android clients (ZeroTouchPcTunnel / OkHttp)
# that omit the `Origin` header.
TRUSTED_WS_ORIGINS_ALLOWLIST: List[Any] = [None, TRUSTED_LOCAL_ORIGIN_REGEX]


def is_trusted_local_origin(origin: Optional[str]) -> bool:
    """
    CSWSH (CWE-1385) Origin validator.
    - `None` (absent header from native Android OkHttp/ZeroTouchPcTunnel): ALLOWED.
    - Present header: MUST be exact `http(s)://localhost[:port]` or `http(s)://127.0.0.1[:port]`
      with valid numeric port 1..65535. Rejects `""`, `null`, wildcards, userinfo, paths,
      substring tricks (`http://localhost.evil.com`), and all external domains.
    """
    if origin is None:
        return True
    if not isinstance(origin, str):
        return False
    # Reject leading/trailing whitespace, control characters, empty strings, or "null"
    if not origin or origin != origin.strip() or any(ord(ch) < 32 or ord(ch) == 127 for ch in origin):
        return False
    if origin.lower() == "null" or "*" in origin:
        return False
    if not TRUSTED_LOCAL_ORIGIN_REGEX.fullmatch(origin):
        return False
    parsed = urllib.parse.urlsplit(origin)
    if parsed.scheme not in ("http", "https"):
        return False
    if parsed.username is not None or parsed.password is not None:
        return False
    if parsed.path not in ("",) or parsed.query or parsed.fragment:
        return False
    if parsed.hostname not in ("localhost", "127.0.0.1"):
        return False
    try:
        port = parsed.port
    except ValueError:
        return False
    if port is not None and not (1 <= port <= 65535):
        return False
    return True


def constant_time_token_equals(provided: str, expected: str) -> bool:
    """Constant-time token/secret comparison using `hmac.compare_digest` (fails closed on empty)."""
    if not provided or not expected:
        return False
    return hmac.compare_digest(provided.encode("utf-8"), expected.encode("utf-8"))


def validate_payload_size(size_bytes: int, max_bytes: int) -> bool:
    """Returns True iff `0 <= size_bytes <= max_bytes`."""
    return isinstance(size_bytes, int) and not isinstance(size_bytes, bool) and 0 <= size_bytes <= max_bytes


def parse_content_length_header(
    raw_header: Optional[str],
    max_bytes: int = DEFAULT_MAX_HTTP_PAYLOAD_BYTES,
) -> Tuple[Optional[int], Optional[str], int]:
    """
    Safely parses HTTP `Content-Length`.
    Returns `(length, error_message, http_status_code)`.
    """
    if raw_header is None or str(raw_header).strip() == "":
        return 0, None, 200
    text = str(raw_header).strip()
    if not text.isdigit():
        return None, "Invalid Content-Length header", 400
    length = int(text)
    if length < 0:
        return None, "Negative Content-Length header", 400
    if length > max_bytes:
        return None, f"Payload exceeds {max_bytes} byte limit", 413
    return length, None, 200


class AuthFailureRateLimiter:
    """
    Thread-safe bounded per-client authentication-failure rate limiter.
    Prevents brute-force token guessing and repeated unauthenticated handshake floods
    while capping memory usage to `max_clients`.
    """

    def __init__(
        self,
        max_failures: int = 8,
        window_sec: float = 60.0,
        lockout_sec: float = 60.0,
        max_clients: int = 1024,
        clock_fn: Optional[Callable[[], float]] = None,
    ) -> None:
        self._max_failures = max(1, int(max_failures))
        self._window_sec = max(1.0, float(window_sec))
        self._lockout_sec = max(1.0, float(lockout_sec))
        self._max_clients = max(16, int(max_clients))
        self._clock = clock_fn or time.monotonic
        self._lock = threading.Lock()
        self._failures: Dict[str, List[float]] = {}
        self._locked_until: Dict[str, float] = {}

    def _prune_locked(self, now: float) -> None:
        expired_locks = [k for k, until in self._locked_until.items() if now >= until]
        for k in expired_locks:
            self._locked_until.pop(k, None)
        cutoff = now - self._window_sec
        stale_keys: List[str] = []
        for k, timestamps in self._failures.items():
            fresh = [t for t in timestamps if t >= cutoff]
            if fresh:
                self._failures[k] = fresh
            else:
                stale_keys.append(k)
        for k in stale_keys:
            self._failures.pop(k, None)
        while len(self._failures) > self._max_clients:
            oldest = next(iter(self._failures))
            self._failures.pop(oldest, None)
        while len(self._locked_until) > self._max_clients:
            oldest = next(iter(self._locked_until))
            self._locked_until.pop(oldest, None)

    def is_locked(self, client_key: str) -> bool:
        key = (client_key or "unknown").strip()[:128]
        now = float(self._clock())
        with self._lock:
            until = self._locked_until.get(key)
            if until is None:
                return False
            if now >= until:
                self._locked_until.pop(key, None)
                return False
            return True

    def retry_after_sec(self, client_key: str) -> float:
        key = (client_key or "unknown").strip()[:128]
        now = float(self._clock())
        with self._lock:
            until = self._locked_until.get(key, 0.0)
            return max(0.0, until - now)

    def record_failure(self, client_key: str) -> bool:
        """Records an auth failure and returns True if the client is now locked out."""
        key = (client_key or "unknown").strip()[:128]
        now = float(self._clock())
        with self._lock:
            self._prune_locked(now)
            if now < self._locked_until.get(key, 0.0):
                return True
            cutoff = now - self._window_sec
            attempts = [t for t in self._failures.get(key, []) if t >= cutoff]
            attempts.append(now)
            self._failures[key] = attempts
            if len(attempts) >= self._max_failures:
                self._locked_until[key] = now + self._lockout_sec
                self._failures.pop(key, None)
                return True
            return False

    def record_success(self, client_key: str) -> None:
        key = (client_key or "unknown").strip()[:128]
        with self._lock:
            self._failures.pop(key, None)
            self._locked_until.pop(key, None)


# ==============================================================================
# 2. Reusable Secret Log & Error Redactor
# ==============================================================================

_SECRET_REDACTION_RULES: Tuple[Tuple[re.Pattern[str], str], ...] = (
    (
        re.compile(r"-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----"),
        "[REDACTED_PRIVATE_KEY]",
    ),
    (re.compile(r"AIza[0-9A-Za-z_\-]{12,}"), "AIza***REDACTED***"),
    (re.compile(r"\bsk-[A-Za-z0-9_\-]{16,}"), "[REDACTED_SECRET_KEY]"),
    (re.compile(r"\bgh[pousr]_[A-Za-z0-9]{20,}"), "[REDACTED_GH_TOKEN]"),
    (re.compile(r"\bya29\.[A-Za-z0-9._\-]{16,}"), "[REDACTED_OAUTH_TOKEN]"),
    (re.compile(r"(?i)(\bbearer\s+)[A-Za-z0-9\-._~+/]+=*"), r"\1***REDACTED***"),
    (re.compile(r"(?i)(x-goog-api-key\s*[:=]\s*[\"']?)[^\s\"',;&}]+"), r"\1***REDACTED***"),
    (re.compile(r"(?i)(x-bridge-token\s*[:=]\s*[\"']?)[^\s\"',;&}]+"), r"\1***REDACTED***"),
    (re.compile(r"(?i)([?&](?:key|token|api_?key|access_?token|auth_?token)=)[^&#\s\"']+"), r"\1***REDACTED***"),
    (
        re.compile(
            r"""(?i)((?:api[_-]?key|auth[_-]?token|pairing[_-]?(?:token|key)|session[_-]?secret|client[_-]?mac|server[_-]?mac|token|secret|password)\s*[:=]\s*["']?)[^\s"',;}&]+"""
        ),
        r"\1***REDACTED***",
    ),
)


def redact_secrets(raw: Any) -> str:
    """Scrubs API keys, Bearer tokens, headers, query secrets, pairing tokens, and private keys."""
    text = str(raw or "")
    for pattern, replacement in _SECRET_REDACTION_RULES:
        text = pattern.sub(replacement, text)
    return text


class SecretRedactingLogFilter(logging.Filter):
    """Logging filter that guarantees secrets are redacted before any handler emits a record."""

    def filter(self, record: logging.LogRecord) -> bool:
        try:
            rendered = record.getMessage()
            scrubbed = redact_secrets(rendered)
            if scrubbed != rendered:
                record.msg = scrubbed
                record.args = ()
        except Exception:
            # Never break logging pipeline if a custom log message fails formatting
            record.msg = redact_secrets(record.msg)
            record.args = ()
        return True


def attach_secret_redaction_filter(target: logging.Logger | logging.Handler) -> None:
    """Idempotently attaches a `SecretRedactingLogFilter` to a logger or handler."""
    if not any(isinstance(f, SecretRedactingLogFilter) for f in target.filters):
        target.addFilter(SecretRedactingLogFilter())


# ==============================================================================
# 3. Subprocess, Command Execution & Anti-Zombie-Tree Hardening
# ==============================================================================

def windows_no_window_flags() -> int:
    """Returns `CREATE_NO_WINDOW` on Windows and `0` on POSIX (never raises AttributeError)."""
    if os.name != "nt":
        return 0
    return int(getattr(subprocess, "CREATE_NO_WINDOW", 0))


def background_subprocess_kwargs() -> Dict[str, Any]:
    """Cross-platform kwargs for silent background helper subprocesses with clean group isolation."""
    if os.name == "nt":
        flags = windows_no_window_flags() | int(getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0))
        return {"creationflags": flags, "shell": False}
    return {"start_new_session": True, "shell": False}


def detached_gui_popen_kwargs() -> Dict[str, Any]:
    """
    Cross-platform kwargs for intentional detached user-facing GUI app launches.
    Avoids `CREATE_NO_WINDOW` so visible GUI windows render properly while preventing leaked pipes/zombies.
    """
    return {
        "stdin": subprocess.DEVNULL,
        "stdout": subprocess.DEVNULL,
        "stderr": subprocess.DEVNULL,
        "close_fds": True,
        "shell": False,
    }


def validate_safe_argv(
    argv: Sequence[str],
    *,
    allowed_executables: Optional[frozenset[str]] = None,
) -> List[str]:
    """Validates an argv sequence (strictly forbids raw command strings, empty argv, and null bytes)."""
    if isinstance(argv, (str, bytes)):
        raise ValueError("Command must be an argv list/tuple, never a raw shell string.")
    if not argv:
        raise ValueError("Command argv cannot be empty.")
    cleaned: List[str] = []
    for part in argv:
        if not isinstance(part, (str, os.PathLike)):
            raise ValueError(f"Unsupported argv element type: {type(part).__name__}")
        text = os.fspath(part)
        if not isinstance(text, str):
            raise ValueError("Binary argv elements are not allowed.")
        if "\x00" in text:
            raise ValueError("Null byte in argv is forbidden.")
        cleaned.append(text)
    exe = cleaned[0].strip()
    if not exe:
        raise ValueError("Executable name in argv[0] cannot be empty.")
    if allowed_executables is not None:
        base = os.path.basename(exe.replace("\\", "/")).lower()
        base_no_ext = base[:-4] if base.endswith(".exe") else base
        allowed_lower = {x.lower() for x in allowed_executables}
        if base not in allowed_lower and base_no_ext not in allowed_lower:
            raise PermissionError(f"Executable '{base}' is not in the allowed command list.")
    return cleaned


def terminate_process_tree_safe(proc: Any, *, timeout_sec: float = 3.0) -> None:
    """
    Cross-platform child-tree terminator:
    - Windows: `taskkill /F /T /PID <pid>` (with DEVNULL + CREATE_NO_WINDOW + bounded timeout) + `proc.kill()`.
    - POSIX: `os.killpg(os.getpgid(pid), SIGKILL)` + `proc.kill()`.
    """
    try:
        if proc.poll() is not None:
            return
    except Exception:
        return

    pid = int(getattr(proc, "pid", 0) or 0)
    if pid > 0 and pid != os.getpid():
        if os.name == "nt":
            try:
                subprocess.run(
                    ["taskkill", "/F", "/T", "/PID", str(pid)],
                    stdin=subprocess.DEVNULL,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                    creationflags=windows_no_window_flags(),
                    shell=False,
                    timeout=max(0.5, float(timeout_sec)),
                )
            except (OSError, subprocess.SubprocessError):
                pass
        else:
            try:
                os.killpg(os.getpgid(pid), signal.SIGKILL)
            except (OSError, ProcessLookupError, PermissionError, AttributeError):
                pass
    try:
        proc.kill()
    except OSError:
        pass


def drain_and_close_pipes_safe(
    proc: Any,
    *,
    comm_timeout_sec: float = 2.0,
    wait_timeout_sec: float = 1.0,
) -> Tuple[str, str]:
    """
    Non-hanging post-kill pipe teardown guard.
    Prevents Windows `communicate()` deadlocks when a grandchild holds inherited stdout/stderr open.
    """
    try:
        out, err = proc.communicate(timeout=max(0.1, float(comm_timeout_sec)))
        return str(out or ""), str(err or "")
    except (subprocess.TimeoutExpired, OSError, ValueError):
        for stream_name in ("stdin", "stdout", "stderr"):
            stream = getattr(proc, stream_name, None)
            if stream is not None:
                try:
                    stream.close()
                except OSError:
                    pass
        try:
            proc.wait(timeout=max(0.1, float(wait_timeout_sec)))
        except (subprocess.TimeoutExpired, OSError):
            pass
        return "", ""


def run_subprocess_safe(
    argv: Sequence[str],
    *,
    cwd: Optional[str | Path] = None,
    timeout_sec: float = 15.0,
    input_data: Optional[str] = None,
    allowed_executables: Optional[frozenset[str]] = None,
    register_pid_cb: Optional[Callable[[int], None]] = None,
    unregister_pid_cb: Optional[Callable[[int], None]] = None,
    popen_factory: Optional[Callable[..., Any]] = None,
    kill_tree_cb: Optional[Callable[[Any], None]] = None,
    post_kill_comm_timeout_sec: float = 2.0,
    post_kill_wait_timeout_sec: float = 1.0,
) -> Tuple[int, str, str]:
    """
    Executes a bounded background helper subprocess strictly with `shell=False`,
    child-tree termination on timeout, and non-hanging pipe teardown.
    Returns `(returncode, stdout, stderr)`.
    """
    clean_argv = validate_safe_argv(argv, allowed_executables=allowed_executables)
    effective_timeout = max(0.05, float(timeout_sec))
    factory = popen_factory or subprocess.Popen
    killer = kill_tree_cb or terminate_process_tree_safe

    kwargs: Dict[str, Any] = {
        "stdin": subprocess.PIPE if input_data is not None else subprocess.DEVNULL,
        "stdout": subprocess.PIPE,
        "stderr": subprocess.PIPE,
        "text": True,
        **background_subprocess_kwargs(),
    }
    if cwd is not None:
        kwargs["cwd"] = str(Path(cwd).resolve(strict=False))

    proc = factory(clean_argv, **kwargs)
    pid = int(getattr(proc, "pid", 0) or 0)
    if register_pid_cb is not None and pid > 0:
        register_pid_cb(pid)
    try:
        stdout, stderr = proc.communicate(input=input_data, timeout=effective_timeout)
        return int(proc.returncode or 0), str(stdout or ""), str(stderr or "")
    except subprocess.TimeoutExpired:
        killer(proc)
        out, err = drain_and_close_pipes_safe(
            proc,
            comm_timeout_sec=post_kill_comm_timeout_sec,
            wait_timeout_sec=post_kill_wait_timeout_sec,
        )
        msg = f"Command timed out after {effective_timeout}s"
        merged_err = (err.rstrip() + "\n" + msg).strip() if err else msg
        return -1, out, merged_err
    finally:
        if unregister_pid_cb is not None and pid > 0:
            unregister_pid_cb(pid)


# ==============================================================================
# 4. OS-Independent Windows + POSIX Path & Archive Safety
#    (CVE-2026-3087 + CVE-2025-4517 + ADS + UNC + Device Prefix + Reserved Names)
# ==============================================================================

WINDOWS_RESERVED_NAMES: frozenset[str] = frozenset(
    {
        "CON", "PRN", "AUX", "NUL",
        *(f"COM{i}" for i in range(1, 10)),
        *(f"LPT{i}" for i in range(1, 10)),
    }
)

_WINDOWS_DRIVE_PREFIX_RE = re.compile(r"^[A-Za-z]:")
_WINDOWS_DRIVE_ABS_RE = re.compile(r"^[A-Za-z]:[\\/]")

_SENSITIVE_PATH_FRAGMENTS: Tuple[str, ...] = (
    "\\windows\\system32",
    "\\windows\\syswow64",
    "\\system32\\config\\",
    "/etc/shadow",
    "/etc/passwd",
    "\\.ssh\\",
    "/.ssh/",
    "id_rsa",
    "id_ed25519",
    "login data",
    "ntds.dit",
    "credentials",
    "sam hive",
    "pagefile.sys",
    "hiberfil.sys",
)

_SENSITIVE_SEGMENT_NAMES: frozenset[str] = frozenset(
    {
        ".env",
        "sam",
        "cookies",
        "ntds.dit",
        "id_rsa",
        "id_ed25519",
        "login data",
        "credentials",
    }
)


def is_sensitive_os_path(path_str: str) -> bool:
    """Checks OS-independently whether a path targets sensitive system or credential files."""
    if not path_str:
        return False
    normalized_bs = path_str.replace("/", "\\").lower()
    for frag in _SENSITIVE_PATH_FRAGMENTS:
        if frag.replace("/", "\\") in normalized_bs:
            return True
    for raw_seg in normalized_bs.split("\\"):
        seg = raw_seg.strip()
        if not seg:
            continue
        if seg in _SENSITIVE_SEGMENT_NAMES or seg.startswith(".env."):
            return True
    return False


def check_lexical_path_safety(
    raw_path: str,
    *,
    allow_absolute: bool = False,
    check_sensitive: bool = True,
) -> Optional[str]:
    """
    Pure-Python, OS-independent lexical path validator.
    MUST run BEFORE `Path.resolve()` because on Linux CI `Path("C:\\Windows\\System32").is_absolute()` is False.
    Returns `None` if safe, or a rejection reason string if unsafe.
    """
    if not isinstance(raw_path, str):
        return "Path must be a string."
    if "\x00" in raw_path:
        return "Null byte in path is forbidden."
    candidate = raw_path.strip()
    if not candidate:
        return None

    # 1. Reject Win32 extended/device prefixes (\\?\, \\.\, //?/, //./) and UNC/network paths (\\server\share, //server/share)
    if candidate.startswith(("\\\\?\\", "\\\\.\\", "//?/", "//./")):
        return "Win32 device or extended-length path prefix is forbidden."
    if candidate.startswith("\\\\") or candidate.startswith("//"):
        return "UNC or network path is forbidden."

    # 2. Windows drive-prefix inspection (drive-relative vs absolute)
    remainder = candidate
    if _WINDOWS_DRIVE_PREFIX_RE.match(candidate):
        if not _WINDOWS_DRIVE_ABS_RE.match(candidate):
            return "Windows drive-relative path (e.g., C:foo) is forbidden."
        if not allow_absolute:
            return "Absolute Windows drive path is forbidden."
        remainder = candidate[2:]  # Strip ONLY leading X: before ADS colon scan

    # 3. Leading root slash check for relative-only contexts (e.g. archive members)
    if not allow_absolute and candidate.startswith(("/", "\\")):
        return "Absolute path is forbidden."

    # 4. Reject NTFS Alternate Data Streams (`:` anywhere after optional leading X:)
    if ":" in remainder:
        return "NTFS Alternate Data Stream (:) is forbidden."

    # 5. Split on BOTH `/` and `\` and inspect every segment lexically
    segments = [s for s in re.split(r"[\\/]+", remainder) if s != ""]
    for seg in segments:
        if seg == "..":
            return "Path traversal segment ('..') is forbidden."
        # Strip trailing dots and spaces BEFORE checking reserved device names
        stripped = seg.rstrip(". ")
        if not stripped:
            continue
        base_name = stripped.split(".", 1)[0].rstrip(". ").upper()
        if base_name in WINDOWS_RESERVED_NAMES:
            return f"Windows reserved device name '{base_name}' is forbidden."

    # 6. Sensitive OS/system/credential path check
    if check_sensitive and is_sensitive_os_path(candidate):
        return "Access to sensitive OS or credential path is forbidden."

    return None


def validate_safe_path(
    raw_path: str,
    allowed_root: Optional[Path] = None,
    *,
    allow_absolute: bool = False,
    must_exist: bool = False,
    check_sensitive: bool = True,
) -> Path:
    """
    Validates a path using OS-independent lexical checks BEFORE `Path.resolve(strict=False)`,
    blocks sensitive OS/credential paths, and enforces `is_relative_to(allowed_root)` when provided.
    Raises `PermissionError` on any violation and `FileNotFoundError` when `must_exist=True` and missing.
    """
    reason = check_lexical_path_safety(
        raw_path,
        allow_absolute=allow_absolute,
        check_sensitive=check_sensitive,
    )
    if reason is not None:
        raise PermissionError(reason)

    clean = (raw_path or "").strip()
    if not clean:
        if allowed_root is not None:
            return allowed_root.resolve(strict=False)
        raise PermissionError("Empty path is forbidden.")

    # Normalize backslashes so `Path` handles Windows-style relative traversal identically on Linux
    normalized_for_path = clean.replace("\\", "/")
    candidate = Path(normalized_for_path)
    if allowed_root is not None and not candidate.is_absolute():
        candidate = allowed_root.resolve(strict=False) / candidate

    resolved = candidate.resolve(strict=False)

    if check_sensitive and is_sensitive_os_path(str(resolved)):
        raise PermissionError(f"Access to sensitive path is blocked: {resolved.name}")

    if allowed_root is not None:
        root_resolved = allowed_root.resolve(strict=False)
        if not resolved.is_relative_to(root_resolved):
            raise PermissionError(
                f"Path escapes allowed root ({root_resolved}): {resolved}"
            )

    if must_exist and not resolved.exists():
        raise FileNotFoundError(f"Path not found: {resolved}")

    return resolved


def validate_archive_member_path(member_name: str, extract_root: Path) -> Path:
    """
    Validates an archive member path against CVE-2026-3087 (Windows drive paths, leading slashes,
    `..` escapes, UNC/device prefixes, ADS, reserved names) and enforces extraction-root containment.
    """
    if not member_name or not isinstance(member_name, str):
        raise PermissionError("Archive member path is empty or invalid.")
    reason = check_lexical_path_safety(member_name, allow_absolute=False, check_sensitive=False)
    if reason is not None:
        raise PermissionError(f"Unsafe archive member '{member_name}': {reason}")
    root_resolved = extract_root.resolve(strict=False)
    normalized = member_name.replace("\\", "/")
    target = (root_resolved / normalized).resolve(strict=False)
    if not target.is_relative_to(root_resolved):
        raise PermissionError(f"Archive member escapes extraction root: {member_name}")
    return target


def validate_zip_member(info: zipfile.ZipInfo, extract_root: Path) -> Path:
    """
    Validates a `zipfile.ZipInfo` entry against zip-slip (CVE-2026-3087) and embedded POSIX symlinks.
    """
    unix_mode = (info.external_attr >> 16) & 0xFFFF
    if unix_mode and stat.S_ISLNK(unix_mode):
        raise PermissionError(f"ZIP symlink member is forbidden: {info.filename}")
    return validate_archive_member_path(info.filename, extract_root)


def validate_tar_member(member: tarfile.TarInfo, extract_root: Path) -> Path:
    """
    Validates a `tarfile.TarInfo` entry against CVE-2026-3087 and CVE-2025-4517
    (explicitly rejects symlinks, hardlinks, and device/FIFO nodes).
    """
    if member.issym():
        raise PermissionError(f"TAR symlink member is forbidden (CVE-2025-4517): {member.name}")
    if member.islnk():
        raise PermissionError(f"TAR hardlink member is forbidden (CVE-2025-4517): {member.name}")
    if member.isdev() or member.ischr() or member.isblk() or member.isfifo():
        raise PermissionError(f"TAR device/FIFO member is forbidden (CVE-2025-4517): {member.name}")
    return validate_archive_member_path(member.name, extract_root)


# ==============================================================================
# 5. Windows Asyncio Survival, Safe Signal Shutdown & Atomic Persistence
# ==============================================================================

def install_win10054_exception_handler(
    loop: asyncio.AbstractEventLoop,
) -> Callable[[asyncio.AbstractEventLoop, Dict[str, Any]], None]:
    """
    Installs a targeted asyncio exception handler that silences ONLY expected Windows peer-reset
    `ConnectionResetError` (`winerror == 10054`) during `_ProactorBasePipeTransport._call_connection_lost`
    cleanup. Every other exception is forwarded untouched to the previous/default handler.
    """
    previous_handler = loop.get_exception_handler()

    def _handler(target_loop: asyncio.AbstractEventLoop, context: Dict[str, Any]) -> None:
        exc = context.get("exception")
        message = str(context.get("message") or "")
        winerror = getattr(exc, "winerror", None)
        errno_val = getattr(exc, "errno", None)
        if (
            isinstance(exc, ConnectionResetError)
            and (winerror == 10054 or errno_val == 10054)
            and "_ProactorBasePipeTransport._call_connection_lost" in message
        ):
            return
        if previous_handler is not None:
            previous_handler(target_loop, context)
        else:
            target_loop.default_exception_handler(context)

    loop.set_exception_handler(_handler)
    return _handler


def install_safe_shutdown_signals(
    loop: asyncio.AbstractEventLoop,
    shutdown_event: asyncio.Event,
    *,
    signals_to_bind: Optional[Sequence[int]] = None,
    is_main_thread: Optional[bool] = None,
) -> List[int]:
    """
    Crash-free shutdown signal registration across Windows (`ProactorEventLoop`), POSIX,
    main threads, and worker threads.
    - Uses `loop.call_soon_threadsafe(shutdown_event.set)` (never mutates `asyncio.Event` directly in a handler).
    - Catches unsupported-signal `RuntimeError` from `loop.add_signal_handler` on Windows.
    - Only falls back to `signal.signal(...)` when running on the main thread (never crashes with `ValueError`).
    """
    if signals_to_bind is None:
        sigs: List[int] = [signal.SIGINT, signal.SIGTERM]
        sigbreak = getattr(signal, "SIGBREAK", None)
        if isinstance(sigbreak, int):
            sigs.append(sigbreak)
    else:
        sigs = list(signals_to_bind)

    on_main = (
        (threading.current_thread() is threading.main_thread())
        if is_main_thread is None
        else bool(is_main_thread)
    )

    def _schedule_shutdown() -> None:
        if not loop.is_closed():
            loop.call_soon_threadsafe(shutdown_event.set)

    def _signal_fallback(_signum: int, _frame: Any) -> None:
        _schedule_shutdown()

    registered: List[int] = []
    for sig in sigs:
        try:
            loop.add_signal_handler(sig, _schedule_shutdown)
            registered.append(sig)
            continue
        except (RuntimeError, ValueError, OSError):
            # RuntimeError catches Windows ProactorEventLoop's unsupported-signal error as well
            pass

        if not on_main:
            continue
        try:
            signal.signal(sig, _signal_fallback)
            registered.append(sig)
        except (ValueError, OSError, RuntimeError):
            pass
    return registered


def atomic_write_bytes(
    target_path: Path | str,
    data: bytes,
    *,
    mode: Optional[int] = None,
    max_retries: int = 5,
    retry_delay_sec: float = 0.02,
    sleep_fn: Optional[Callable[[float], None]] = None,
    replace_fn: Optional[Callable[[str, str], None]] = None,
) -> Path:
    """
    Crash-proof, Windows-Defender/Indexer-safe atomic binary file writer:
    1. Creates unique `.tmp` file in the SAME directory.
    2. Writes bytes, calls `flush()` + `os.fsync(fd)`, and explicitly closes handle before rename.
    3. Executes `os.replace(tmp_path, target_path)` with bounded retry loop on `PermissionError`
       (`WinError 5` / `WinError 32`).
    4. Unlinks leftover `.tmp` file on any failure so orphans never accumulate and prior valid file survives.
    """
    effective_sleep = time.sleep if sleep_fn is None else sleep_fn
    effective_replace = os.replace if replace_fn is None else replace_fn
    target = Path(target_path)
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp_path: Optional[str] = None
    try:
        fd, tmp_path = tempfile.mkstemp(
            prefix=f".{target.stem}_",
            suffix=".tmp",
            dir=str(target.parent),
        )
        with os.fdopen(fd, "wb") as fh:
            fh.write(data)
            fh.flush()
            os.fsync(fh.fileno())
        if mode is not None and os.name != "nt":
            try:
                os.chmod(tmp_path, mode)
            except OSError:
                pass
        attempts = max(1, int(max_retries))
        for attempt in range(attempts):
            try:
                effective_replace(tmp_path, str(target))
                tmp_path = None
                return target
            except PermissionError:
                if attempt + 1 >= attempts:
                    raise
                effective_sleep(retry_delay_sec * (attempt + 1))
        raise PermissionError(f"Atomic replace failed after {attempts} attempts: {target}")
    finally:
        if tmp_path is not None:
            try:
                os.unlink(tmp_path)
            except OSError:
                pass


def atomic_write_json(
    target_path: Path | str,
    payload: Any,
    *,
    indent: Optional[int] = 2,
    separators: Optional[Tuple[str, str]] = None,
    ensure_ascii: bool = False,
    mode: Optional[int] = None,
    max_retries: int = 5,
    retry_delay_sec: float = 0.02,
    sleep_fn: Optional[Callable[[float], None]] = None,
    replace_fn: Optional[Callable[[str, str], None]] = None,
) -> Path:
    """Crash-proof atomic JSON writer backed by `atomic_write_bytes`."""
    serialized = json.dumps(
        payload,
        indent=indent,
        separators=separators,
        ensure_ascii=ensure_ascii,
    ).encode("utf-8")
    return atomic_write_bytes(
        target_path,
        serialized,
        mode=mode,
        max_retries=max_retries,
        retry_delay_sec=retry_delay_sec,
        sleep_fn=sleep_fn,
        replace_fn=replace_fn,
    )
