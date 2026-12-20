"""
JARVIS V7.5 ("Sky-Mode") Wave 6 — Zero-Manual-API-Key E2EE DPAPI Vault (`secure_key_vault.py`).

Guarantees:
- ZERO manual Gemini API key entry on Windows PC.
- Accepts `api_key_sync` ONLY from verified E2EE sessions (`e2ee_verified == True`).
- Validates non-empty key (`len >= 20`, no whitespace/newlines) AND exact
  `sha256(api_key)[:12] == key_fingerprint_sha256` BEFORE replacing any valid blob.
- Windows user-scoped DPAPI persistence (`crypt32.dll` `CryptProtectData`/`CryptUnprotectData`
  loaded lazily via `ctypes`, guaranteed `try/finally: kernel32.LocalFree(...)`, atomic
  `temp -> fsync -> os.replace`, ZERO plaintext files on disk).
- Clean RAM-only fallback on headless non-Windows CI.
- Corrupt DPAPI blob auto-heals by zero-wiping the corrupt file, reporting empty fingerprint
  in `daemon_hello`, and awaiting automatic Android E2EE re-sync.
- `revoke()` zero-wipes the disk blob before unlinking AND notifies ALL 5 PC Gemini callers
  so in-memory cached keys are cleared immediately.
- NEVER logs raw key material — only `len` + 12-hex SHA-256 fingerprint.
"""

from __future__ import annotations

import hashlib
import logging
import os
from pathlib import Path
import threading
import time
from typing import Any, Callable, Dict, List, Optional, Tuple


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.key_vault")

_APP_ENTROPY = b"JARVIS_SKY_V75_DPAPI_KEY_VAULT_V1"
_MIN_KEY_LEN = 20


def compute_key_fingerprint(api_key: str) -> str:
    """Returns first 12 lowercase hex chars of SHA-256(api_key), or '' if empty."""
    clean = (api_key or "").strip()
    if not clean:
        return ""
    return hashlib.sha256(clean.encode("utf-8")).hexdigest()[:12]


def _zero_wipe_and_unlink(path: Path) -> None:
    """Overwrites an existing file with 0x00 bytes (fsynced) before unlinking."""
    try:
        if path.exists() and path.is_file():
            size = max(1, int(path.stat().st_size))
            with open(path, "r+b") as fh:
                fh.seek(0)
                remaining = size
                chunk = b"\x00" * min(remaining, 4096)
                while remaining > 0:
                    to_write = min(remaining, len(chunk))
                    fh.write(chunk[:to_write])
                    remaining -= to_write
                fh.flush()
                os.fsync(fh.fileno())
            path.unlink()
    except OSError:
        try:
            if path.exists():
                path.unlink()
        except OSError:
            pass


class DpapiCipherBackend:
    """
    Lazy Windows DPAPI (`crypt32.dll`) cipher with guaranteed `LocalFree` cleanup.
    Falls back cleanly on non-Windows platforms via explicit `is_dpapi_available()`.
    """

    def is_dpapi_available(self) -> bool:
        return os.name == "nt"

    def protect(self, plaintext: bytes) -> bytes:
        if os.name != "nt":
            raise OSError("Windows DPAPI unavailable on non-Windows platform.")
        import ctypes
        from ctypes import wintypes

        class DATA_BLOB(ctypes.Structure):
            _fields_ = [("cbData", wintypes.DWORD), ("pbData", ctypes.POINTER(ctypes.c_char))]

        crypt32 = ctypes.WinDLL("crypt32", use_last_error=True)
        kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel32.LocalFree.argtypes = [ctypes.c_void_p]
        kernel32.LocalFree.restype = ctypes.c_void_p

        in_buf = ctypes.create_string_buffer(plaintext, len(plaintext))
        ent_buf = ctypes.create_string_buffer(_APP_ENTROPY, len(_APP_ENTROPY))
        in_blob = DATA_BLOB(len(plaintext), ctypes.cast(in_buf, ctypes.POINTER(ctypes.c_char)))
        ent_blob = DATA_BLOB(len(_APP_ENTROPY), ctypes.cast(ent_buf, ctypes.POINTER(ctypes.c_char)))
        out_blob = DATA_BLOB()

        ok = crypt32.CryptProtectData(
            ctypes.byref(in_blob),
            "JARVIS_SKY_KEY",
            ctypes.byref(ent_blob),
            None,
            None,
            0x01,  # CRYPTPROTECT_UI_FORBIDDEN
            ctypes.byref(out_blob),
        )
        if not ok:
            raise OSError(f"CryptProtectData failed with error {ctypes.get_last_error()}")
        try:
            return ctypes.string_at(out_blob.pbData, out_blob.cbData)
        finally:
            if out_blob.pbData:
                kernel32.LocalFree(ctypes.cast(out_blob.pbData, ctypes.c_void_p))

    def unprotect(self, ciphertext: bytes) -> bytes:
        if os.name != "nt":
            raise OSError("Windows DPAPI unavailable on non-Windows platform.")
        import ctypes
        from ctypes import wintypes

        class DATA_BLOB(ctypes.Structure):
            _fields_ = [("cbData", wintypes.DWORD), ("pbData", ctypes.POINTER(ctypes.c_char))]

        crypt32 = ctypes.WinDLL("crypt32", use_last_error=True)
        kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel32.LocalFree.argtypes = [ctypes.c_void_p]
        kernel32.LocalFree.restype = ctypes.c_void_p

        in_buf = ctypes.create_string_buffer(ciphertext, len(ciphertext))
        ent_buf = ctypes.create_string_buffer(_APP_ENTROPY, len(_APP_ENTROPY))
        in_blob = DATA_BLOB(len(ciphertext), ctypes.cast(in_buf, ctypes.POINTER(ctypes.c_char)))
        ent_blob = DATA_BLOB(len(_APP_ENTROPY), ctypes.cast(ent_buf, ctypes.POINTER(ctypes.c_char)))
        out_blob = DATA_BLOB()

        ok = crypt32.CryptUnprotectData(
            ctypes.byref(in_blob),
            None,
            ctypes.byref(ent_blob),
            None,
            None,
            0x01,  # CRYPTPROTECT_UI_FORBIDDEN
            ctypes.byref(out_blob),
        )
        if not ok:
            raise OSError(f"CryptUnprotectData failed with error {ctypes.get_last_error()}")
        try:
            return ctypes.string_at(out_blob.pbData, out_blob.cbData)
        finally:
            if out_blob.pbData:
                kernel32.LocalFree(ctypes.cast(out_blob.pbData, ctypes.c_void_p))


class SecureKeyVault:
    """
    Thread-safe zero-manual-entry Gemini API key vault backed by Windows DPAPI
    (or RAM-only on non-Windows headless CI).
    """

    def __init__(
        self,
        vault_path: Optional[Path] = None,
        cipher_backend: Optional[Any] = None,
        allow_env_fallback: bool = True,
        clock_ms_fn: Callable[[], int] = lambda: int(time.time() * 1000),
    ) -> None:
        self._lock = threading.RLock()
        self.vault_path = Path(vault_path) if vault_path is not None else (
            Path.home() / ".jarvis_sky" / "gemini_key.dpapi"
        )
        self._cipher = cipher_backend if cipher_backend is not None else DpapiCipherBackend()
        self._allow_env_fallback = bool(allow_env_fallback)
        self._clock_ms_fn = clock_ms_fn

        self._cached_key: str = ""
        self._cached_fp: str = ""
        self._source: str = "none"  # "dpapi" | "ram" | "env" | "none"
        self._syncs_received: int = 0
        self._revocations: int = 0
        self._corrupt_heals: int = 0
        self._revoke_listeners: List[Callable[[], Any]] = []
        self._hydrate_listeners: List[Callable[[str], Any]] = []

        self._load_on_boot()

    def register_revoke_listener(self, cb: Callable[[], Any]) -> None:
        with self._lock:
            if cb not in self._revoke_listeners:
                self._revoke_listeners.append(cb)

    def register_hydrate_listener(self, cb: Callable[[str], Any]) -> None:
        with self._lock:
            if cb not in self._hydrate_listeners:
                self._hydrate_listeners.append(cb)

    def _load_on_boot(self) -> None:
        with self._lock:
            if self.vault_path.exists():
                if self._cipher.is_dpapi_available():
                    try:
                        blob = self.vault_path.read_bytes()
                        if not blob:
                            raise ValueError("empty_dpapi_blob")
                        raw = self._cipher.unprotect(blob).decode("utf-8").strip()
                        if not self._is_valid_key_format(raw):
                            raise ValueError("corrupt_key_payload")
                        self._cached_key = raw
                        self._cached_fp = compute_key_fingerprint(raw)
                        self._source = "dpapi"
                        LOGGER.info("Loaded DPAPI key (len=%d, fp=%s)", len(raw), self._cached_fp)
                        return
                    except Exception as exc:
                        LOGGER.warning("Corrupt DPAPI blob detected (%s); zero-wiping for auto-heal.", exc)
                        _zero_wipe_and_unlink(self.vault_path)
                        self._corrupt_heals += 1
                        self._cached_key = ""
                        self._cached_fp = ""
                        self._source = "none"
            if self._allow_env_fallback:
                env_key = (os.environ.get("GEMINI_API_KEY") or "").strip()
                if self._is_valid_key_format(env_key):
                    self._cached_key = env_key
                    self._cached_fp = compute_key_fingerprint(env_key)
                    self._source = "env"
                    LOGGER.info("Using env fallback key (len=%d, fp=%s)", len(env_key), self._cached_fp)

    @staticmethod
    def _is_valid_key_format(api_key: str) -> bool:
        if not api_key or len(api_key) < _MIN_KEY_LEN:
            return False
        if any(ch.isspace() for ch in api_key):
            return False
        return True

    def get_api_key(self) -> str:
        with self._lock:
            return self._cached_key

    def get_fingerprint(self) -> str:
        with self._lock:
            return self._cached_fp

    def is_configured(self) -> bool:
        with self._lock:
            return bool(self._cached_key)

    def get_source(self) -> str:
        with self._lock:
            return self._source

    def apply_synced_key(
        self,
        api_key: str,
        key_fingerprint_sha256: str,
        e2ee_verified: bool,
        pc_voice_ready: bool = False,
    ) -> Tuple[bool, Dict[str, Any]]:
        """
        Validates and stores an E2EE-synced API key from Android.
        Returns `(ok, api_key_sync_ack_envelope)`.
        """
        ts_ms = int(self._clock_ms_fn())
        if not e2ee_verified:
            return False, self._build_ack("error", "UNVERIFIED_PEER", pc_voice_ready, ts_ms)

        clean_key = (api_key or "").strip()
        if not self._is_valid_key_format(clean_key):
            return False, self._build_ack("error", "INVALID_KEY_FORMAT", pc_voice_ready, ts_ms)

        computed_fp = compute_key_fingerprint(clean_key)
        expected_fp = (key_fingerprint_sha256 or "").strip().lower()
        if not expected_fp or computed_fp != expected_fp:
            return False, self._build_ack("error", "FINGERPRINT_MISMATCH", pc_voice_ready, ts_ms)

        with self._lock:
            persisted_dpapi = False
            if self._cipher.is_dpapi_available():
                try:
                    blob = self._cipher.protect(clean_key.encode("utf-8"))
                    self.vault_path.parent.mkdir(parents=True, exist_ok=True)
                    tmp_path = self.vault_path.with_suffix(".dpapi.tmp")
                    with open(tmp_path, "wb") as fh:
                        fh.write(blob)
                        fh.flush()
                        os.fsync(fh.fileno())
                    os.replace(tmp_path, self.vault_path)
                    persisted_dpapi = True
                except Exception as exc:
                    LOGGER.error("DPAPI save failed (%s); refusing plaintext disk write.", exc)
                    return False, self._build_ack("error", "DPAPI_SAVE_FAILED", pc_voice_ready, ts_ms)

            self._cached_key = clean_key
            self._cached_fp = computed_fp
            self._source = "dpapi" if persisted_dpapi else "ram"
            self._syncs_received += 1
            hydrate_cbs = list(self._hydrate_listeners)

        LOGGER.info(
            "Synced API key saved (source=%s, len=%d, fp=%s)",
            "dpapi" if persisted_dpapi else "ram",
            len(clean_key),
            computed_fp,
        )
        for cb in hydrate_cbs:
            try:
                cb(clean_key)
            except Exception:
                pass
        return True, self._build_ack("ok", "", pc_voice_ready, ts_ms)

    def revoke(self, reason: str = "api_key_revoke") -> Dict[str, Any]:
        """Zero-wipes disk DPAPI blob and clears in-memory cached key across ALL callers."""
        ts_ms = int(self._clock_ms_fn())
        with self._lock:
            _zero_wipe_and_unlink(self.vault_path)
            tmp_path = self.vault_path.with_suffix(".dpapi.tmp")
            if tmp_path.exists():
                _zero_wipe_and_unlink(tmp_path)
            self._cached_key = ""
            self._cached_fp = ""
            self._source = "none"
            self._revocations += 1
            revoke_cbs = list(self._revoke_listeners)

        LOGGER.info("API key revoked and zero-wiped (reason=%s)", reason)
        for cb in revoke_cbs:
            try:
                cb()
            except Exception:
                pass
        return self._build_ack("ok", f"REVOKED:{reason}", False, ts_ms)

    def _build_ack(self, status: str, reason: str, pc_voice_ready: bool, ts_ms: int) -> Dict[str, Any]:
        with self._lock:
            return {
                "type": "api_key_sync_ack",
                "status": status,
                "api_key_fingerprint_sha256": self._cached_fp,
                "api_key_configured": bool(self._cached_key),
                "pc_voice_ready": bool(pc_voice_ready and bool(self._cached_key)),
                "reason": reason,
                "timestamp_ms": ts_ms,
            }

    def stats(self) -> Dict[str, Any]:
        with self._lock:
            return {
                "api_key_configured": bool(self._cached_key),
                "api_key_fingerprint_sha256": self._cached_fp,
                "api_key_source": self._source,
                "api_key_syncs_received": int(self._syncs_received),
                "api_key_revocations": int(self._revocations),
                "api_key_corrupt_heals": int(self._corrupt_heals),
            }
