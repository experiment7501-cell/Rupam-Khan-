"""
JARVIS V6.5 Pillar 3 — Hardened Transient Vault Workspace & 5-Trigger Auto-Lock Guard.

Workspace Hardening:
- Sets `FILE_ATTRIBUTE_NOT_CONTENT_INDEXED | FILE_ATTRIBUTE_TEMPORARY` (`0x2100`) on Windows
  so Windows Search, Explorer thumbnails, and Quick Access NEVER index decrypted vault files.
- Applies current-user-only NTFS ACL (`icacls` with `shell=False`) on Windows / `0o700` on POSIX.
- On lock: overwrites every transient decrypted file with zeros before unlinking and clears dir.

5-Trigger Auto-Lock Policy (Confirmed User Defaults):
1. Phone WSS disconnect > `disconnect_grace_seconds` (default 30s)
2. PC idle > `idle_timeout_minutes` (default 10 min)
3. Windows Session Lock (`Win+L` / `WTS_SESSION_LOCK`) -> immediate (`0s`)
4. Windows Sleep / Suspend (`PBT_APMSUSPEND`) -> immediate (`0s`)
5. Panic Lock (`Esc x2` kill-switch or Android 1-tap `vault_lock`) -> immediate (`0s`)
"""

from __future__ import annotations

import ctypes
import getpass
import os
import shutil
import subprocess
import sys
import time
from pathlib import Path
from typing import Optional

from .crypto_vault import JarvisCryptoVault

FILE_ATTRIBUTE_TEMPORARY = 0x00000100
FILE_ATTRIBUTE_NOT_CONTENT_INDEXED = 0x00002000

DEFAULT_DISCONNECT_GRACE_SECONDS = 30
DEFAULT_IDLE_TIMEOUT_MINUTES = 10


class VaultWorkspaceGuard:
    """Manages hardened transient workspace directory + 5-trigger auto-lock enforcement."""

    def __init__(
        self,
        vault: JarvisCryptoVault,
        workspace_dir: Path,
        disconnect_grace_seconds: int = DEFAULT_DISCONNECT_GRACE_SECONDS,
        idle_timeout_minutes: int = DEFAULT_IDLE_TIMEOUT_MINUTES,
    ):
        self.vault = vault
        self.workspace_dir = Path(workspace_dir).resolve()
        self.disconnect_grace_seconds = max(5, int(disconnect_grace_seconds))
        self.idle_timeout_minutes = max(1, int(idle_timeout_minutes))
        self._phone_disconnected_since: Optional[float] = None
        self._last_pc_activity_ts: float = time.time()
        self._attributes_applied: bool = False

    def prepare_hardened_workspace(self) -> Path:
        self.workspace_dir.mkdir(parents=True, exist_ok=True)
        if sys.platform == "win32":
            self._apply_windows_attributes(self.workspace_dir)
            self._apply_windows_user_acl(self.workspace_dir)
        else:
            try:
                os.chmod(self.workspace_dir, 0o700)
            except OSError:
                pass
        self._attributes_applied = True
        return self.workspace_dir

    def _apply_windows_attributes(self, path: Path) -> bool:
        if sys.platform != "win32":
            return False
        try:
            attrs = FILE_ATTRIBUTE_NOT_CONTENT_INDEXED | FILE_ATTRIBUTE_TEMPORARY
            return bool(ctypes.windll.kernel32.SetFileAttributesW(str(path), attrs))
        except Exception:
            return False

    def _apply_windows_user_acl(self, path: Path) -> bool:
        if sys.platform != "win32":
            return False
        try:
            user = getpass.getuser()
            if not user:
                return False
            proc = subprocess.run(
                [
                    "icacls",
                    str(path),
                    "/inheritance:r",
                    "/grant:r",
                    f"{user}:(OI)(CI)F",
                ],
                capture_output=True,
                text=True,
                timeout=8,
                shell=False,
            )
            return proc.returncode == 0
        except Exception:
            return False

    def record_pc_activity(self, now_ts: Optional[float] = None) -> None:
        self._last_pc_activity_ts = now_ts if now_ts is not None else time.time()

    def on_phone_connected(self) -> None:
        self._phone_disconnected_since = None

    def on_phone_disconnected(self, now_ts: Optional[float] = None) -> None:
        if self._phone_disconnected_since is None:
            self._phone_disconnected_since = now_ts if now_ts is not None else time.time()

    def on_windows_session_lock(self) -> bool:
        """Trigger #3: Win+L / WTS_SESSION_LOCK -> immediate lock."""
        return self.lock_and_wipe_workspace("WTS_SESSION_LOCK")

    def on_system_suspend(self) -> bool:
        """Trigger #4: Sleep / PBT_APMSUSPEND -> immediate lock."""
        return self.lock_and_wipe_workspace("PBT_APMSUSPEND")

    def on_panic_lock(self, reason: str = "PANIC_LOCK") -> bool:
        """Trigger #5: Esc x2 kill-switch or Android 1-tap panic lock -> immediate lock."""
        return self.lock_and_wipe_workspace(reason)

    def evaluate_timers(self, now_ts: Optional[float] = None) -> Optional[str]:
        """
        Evaluates Trigger #1 (30s phone disconnect grace) and Trigger #2 (10-min PC idle).
        Returns the lock reason if triggered, else None.
        """
        if not self.vault.is_unlocked():
            return None
        now = now_ts if now_ts is not None else time.time()

        if self._phone_disconnected_since is not None:
            elapsed_dc = now - self._phone_disconnected_since
            if elapsed_dc >= self.disconnect_grace_seconds:
                self.lock_and_wipe_workspace("PHONE_DISCONNECT_GRACE_EXPIRED")
                return "PHONE_DISCONNECT_GRACE_EXPIRED"

        idle_seconds = now - self._last_pc_activity_ts
        if idle_seconds >= (self.idle_timeout_minutes * 60):
            self.lock_and_wipe_workspace("PC_IDLE_TIMEOUT")
            return "PC_IDLE_TIMEOUT"

        return None

    def lock_and_wipe_workspace(self, reason: str) -> bool:
        """Atomically locks the vault (zeroing RAM KEK) and securely wipes transient files."""
        was_unlocked = self.vault.is_unlocked()
        self.vault.lock(reason)
        self.secure_wipe_workspace()
        return was_unlocked

    def secure_wipe_workspace(self) -> int:
        """Overwrites all transient workspace files with zeros before unlinking."""
        wiped = 0
        if not self.workspace_dir.exists():
            return 0
        for root, dirs, files in os.walk(self.workspace_dir, topdown=False):
            for fname in files:
                fpath = Path(root) / fname
                try:
                    size = fpath.stat().st_size
                    if size > 0:
                        with open(fpath, "r+b") as fh:
                            remaining = size
                            zero_block = b"\x00" * min(65536, size)
                            while remaining > 0:
                                chunk = min(len(zero_block), remaining)
                                fh.write(zero_block[:chunk])
                                remaining -= chunk
                            fh.flush()
                            os.fsync(fh.fileno())
                    fpath.unlink(missing_ok=True)
                    wiped += 1
                except OSError:
                    try:
                        fpath.unlink(missing_ok=True)
                    except OSError:
                        pass
            for dname in dirs:
                dpath = Path(root) / dname
                try:
                    shutil.rmtree(dpath, ignore_errors=True)
                except OSError:
                    pass
        return wiped
