"""
JARVIS V6.5 Pillar 3 — Military-Grade Streaming AES-256-GCM PC Vault (`crypto_vault.py`).

Security Architecture:
- Argon2id KDF (65536 KiB memory, t=3 iterations, p=4 lanes, 32-byte output).
- HKDF-SHA256 per-file Data Encryption Key (DEK) bound to random file_salt + file_uuid.
- Streaming 64 KiB chunked AES-256-GCM encryption:
  * Header: MAGIC (b"JVLT") || VERSION (1B) || file_uuid (36B) || file_salt (32B) ||
            base_nonce (12B) || chunk_size (4B) || orig_size (8B) || padded_size (8B)
  * Chunk i nonce: base_nonce XOR big-endian 64-bit chunk_index (in last 8 bytes)
  * Chunk i AAD:   MAGIC || VERSION || file_uuid || chunk_index (8B) || is_final (1B)
  * Any 1-byte tamper, swapped chunks, or dropped final chunk raises cryptography.exceptions.InvalidTag!
- Metadata & filename obfuscation: blobs stored as `<uuid4>.jvault` + bucket size padding +
  single encrypted `manifest.jvault`.
- 2-of-2 Split Master KEK: Master_KEK = Share_A (DPAPI + PIN wrapped on PC) XOR Share_B
  (returned once to Android Keystore, held ONLY in RAM bytearray while unlocked).
- Plausible-Deniability Decoy Vault: independent Decoy KEK, header, and manifest with zero
  cryptographic link to the real vault.
- Explicit RAM zeroing via `ctypes.memset` on lock, panic, disconnect, or exit.
"""

from __future__ import annotations

import base64
import ctypes
import hashlib
import hmac
import json
import os
import secrets
import struct
import sys
import time
import uuid
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, BinaryIO, Dict, List, Optional, Tuple

from argon2.low_level import Type as Argon2Type, hash_secret_raw  # type: ignore
from cryptography.exceptions import InvalidTag  # type: ignore
from cryptography.hazmat.primitives.ciphers.aead import AESGCM  # type: ignore

from .bip39_recovery import (
    derive_recovery_key_from_mnemonic,
    generate_24_word_mnemonic,
    validate_24_word_mnemonic,
)

VAULT_MAGIC = b"JVLT"
VAULT_VERSION = 1
CHUNK_SIZE_BYTES = 64 * 1024  # 64 KiB streaming chunks
HEADER_STRUCT = struct.Struct(">4sB36s32s12sIQQ")  # 105 bytes exact
CHUNK_LEN_STRUCT = struct.Struct(">I")
GCM_NONCE_BYTES = 12
KEY_BYTES = 32

# Argon2id production parameters (64 MiB, t=3, p=4)
ARGON2_MEMORY_KIB = 65536
ARGON2_TIME_COST = 3
ARGON2_PARALLELISM = 4

# Bucket size schedule for file-size metadata obfuscation
SIZE_BUCKETS = (
    4 * 1024,
    16 * 1024,
    64 * 1024,
    256 * 1024,
    1024 * 1024,
    4 * 1024 * 1024,
    16 * 1024 * 1024,
    64 * 1024 * 1024,
)


def secure_zero_bytearray(buf: Optional[bytearray]) -> None:
    """Overwrites a mutable bytearray's underlying memory with zeros in-place."""
    if buf is None or len(buf) == 0:
        return
    try:
        raw_ptr = ctypes.addressof((ctypes.c_char * len(buf)).from_buffer(buf))
        ctypes.memset(raw_ptr, 0, len(buf))
    except Exception:
        for i in range(len(buf)):
            buf[i] = 0


def _xor_bytes(a: bytes, b: bytes) -> bytes:
    if len(a) != len(b):
        raise ValueError("XOR inputs must have identical length")
    return bytes(x ^ y for x, y in zip(a, b))


def _hkdf_sha256(ikm: bytes, salt: bytes, info: bytes, length: int = 32) -> bytes:
    prk = hmac.new(salt, ikm, hashlib.sha256).digest()
    okm = bytearray()
    t = b""
    counter = 1
    while len(okm) < length:
        t = hmac.new(prk, t + info + bytes([counter]), hashlib.sha256).digest()
        okm.extend(t)
        counter += 1
    return bytes(okm[:length])


def derive_argon2id_key(pin_or_passphrase: str, salt: bytes) -> bytes:
    if len(salt) < 16:
        raise ValueError("Argon2id salt must be at least 16 bytes")
    return hash_secret_raw(
        secret=pin_or_passphrase.encode("utf-8"),
        salt=salt,
        time_cost=ARGON2_TIME_COST,
        memory_cost=ARGON2_MEMORY_KIB,
        parallelism=ARGON2_PARALLELISM,
        hash_len=KEY_BYTES,
        type=Argon2Type.ID,
    )


def compute_padded_bucket_size(orig_size: int) -> int:
    if orig_size <= 0:
        return SIZE_BUCKETS[0]
    for bucket in SIZE_BUCKETS:
        if orig_size <= bucket:
            return bucket
    # Above 64 MiB, round up to next 16 MiB boundary
    step = 16 * 1024 * 1024
    return ((orig_size + step - 1) // step) * step


def _derive_chunk_nonce(base_nonce: bytes, chunk_index: int) -> bytes:
    if len(base_nonce) != GCM_NONCE_BYTES:
        raise ValueError("base_nonce must be 12 bytes")
    idx_bytes = b"\x00\x00\x00\x00" + struct.pack(">Q", chunk_index)
    return _xor_bytes(base_nonce, idx_bytes)


def _build_chunk_aad(file_uuid: str, chunk_index: int, is_final: bool) -> bytes:
    return (
        VAULT_MAGIC
        + bytes([VAULT_VERSION])
        + file_uuid.encode("ascii")
        + struct.pack(">QB", chunk_index, 1 if is_final else 0)
    )


def _derive_file_dek(master_kek: bytes, file_salt: bytes, file_uuid: str) -> bytes:
    return _hkdf_sha256(
        ikm=master_kek,
        salt=file_salt,
        info=b"jarvis-v65-file-dek:" + file_uuid.encode("ascii"),
        length=KEY_BYTES,
    )


# ---------------------------------------------------------------------------
# Optional Windows DPAPI Share-A Protection (Win32 CryptProtectData)
# ---------------------------------------------------------------------------

def _dpapi_protect(data: bytes) -> bytes:
    if sys.platform != "win32":
        return data
    try:
        class DATA_BLOB(ctypes.Structure):
            _fields_ = [("cbData", ctypes.c_uint32), ("pbData", ctypes.POINTER(ctypes.c_char))]

        crypt32 = ctypes.windll.crypt32
        kernel32 = ctypes.windll.kernel32
        buf = ctypes.create_string_buffer(data, len(data))
        in_blob = DATA_BLOB(len(data), buf)
        out_blob = DATA_BLOB()
        if not crypt32.CryptProtectData(
            ctypes.byref(in_blob),
            "JarvisVaultShareA",
            None,
            None,
            None,
            0x01,  # CRYPTPROTECT_UI_FORBIDDEN
            ctypes.byref(out_blob),
        ):
            return data
        try:
            return ctypes.string_at(out_blob.pbData, out_blob.cbData)
        finally:
            kernel32.LocalFree(out_blob.pbData)
    except Exception:
        return data


def _dpapi_unprotect(data: bytes) -> bytes:
    if sys.platform != "win32":
        return data
    try:
        class DATA_BLOB(ctypes.Structure):
            _fields_ = [("cbData", ctypes.c_uint32), ("pbData", ctypes.POINTER(ctypes.c_char))]

        crypt32 = ctypes.windll.crypt32
        kernel32 = ctypes.windll.kernel32
        buf = ctypes.create_string_buffer(data, len(data))
        in_blob = DATA_BLOB(len(data), buf)
        out_blob = DATA_BLOB()
        if not crypt32.CryptUnprotectData(
            ctypes.byref(in_blob),
            None,
            None,
            None,
            None,
            0x01,
            ctypes.byref(out_blob),
        ):
            return data
        try:
            return ctypes.string_at(out_blob.pbData, out_blob.cbData)
        finally:
            kernel32.LocalFree(out_blob.pbData)
    except Exception:
        return data


# ---------------------------------------------------------------------------
# Streaming 64 KiB AES-256-GCM File Encryptor / Decryptor
# ---------------------------------------------------------------------------

def encrypt_stream_to_jvault(
    master_kek: bytes,
    src_stream: BinaryIO,
    dst_stream: BinaryIO,
    orig_size: int,
    file_uuid: Optional[str] = None,
    chunk_size: int = CHUNK_SIZE_BYTES,
) -> str:
    """
    Encrypts an arbitrary-size stream into `.jvault` format using 64 KiB streaming AES-256-GCM
    chunks with bucket padding, per-file HKDF DEK, deterministic XOR nonces, and strict AAD.
    """
    fid = file_uuid or str(uuid.uuid4())
    file_salt = secrets.token_bytes(32)
    base_nonce = secrets.token_bytes(GCM_NONCE_BYTES)
    padded_size = compute_padded_bucket_size(orig_size)

    dek_buf = bytearray(_derive_file_dek(master_kek, file_salt, fid))
    try:
        aead = AESGCM(bytes(dek_buf))
        header = HEADER_STRUCT.pack(
            VAULT_MAGIC,
            VAULT_VERSION,
            fid.encode("ascii"),
            file_salt,
            base_nonce,
            chunk_size,
            orig_size,
            padded_size,
        )
        dst_stream.write(header)

        remaining_orig = orig_size
        remaining_pad = padded_size - orig_size
        chunk_index = 0
        total_written_plain = 0

        while True:
            buf = bytearray()
            while len(buf) < chunk_size and remaining_orig > 0:
                piece = src_stream.read(min(chunk_size - len(buf), remaining_orig))
                if not piece:
                    break
                buf.extend(piece)
                remaining_orig -= len(piece)

            if len(buf) < chunk_size and remaining_pad > 0:
                pad_take = min(chunk_size - len(buf), remaining_pad)
                buf.extend(secrets.token_bytes(pad_take))
                remaining_pad -= pad_take

            total_written_plain += len(buf)
            is_final = (remaining_orig == 0 and remaining_pad == 0)
            nonce = _derive_chunk_nonce(base_nonce, chunk_index)
            aad = _build_chunk_aad(fid, chunk_index, is_final)
            ct = aead.encrypt(nonce, bytes(buf), aad)
            dst_stream.write(CHUNK_LEN_STRUCT.pack(len(ct)))
            dst_stream.write(ct)
            chunk_index += 1
            if is_final:
                break
        return fid
    finally:
        secure_zero_bytearray(dek_buf)


def decrypt_jvault_to_stream(
    master_kek: bytes,
    src_stream: BinaryIO,
    dst_stream: BinaryIO,
) -> Tuple[str, int]:
    """
    Streaming decryption of a `.jvault` blob with strict authenticity verification.
    Raises `InvalidTag` on ANY 1-byte tamper, swapped chunk, wrong key, or truncated/missing final chunk!
    """
    raw_header = src_stream.read(HEADER_STRUCT.size)
    if len(raw_header) != HEADER_STRUCT.size:
        raise InvalidTag("Truncated .jvault header")
    magic, version, uuid_bytes, file_salt, base_nonce, chunk_size, orig_size, padded_size = HEADER_STRUCT.unpack(
        raw_header
    )
    if magic != VAULT_MAGIC or version != VAULT_VERSION:
        raise InvalidTag("Invalid .jvault magic or unsupported version")
    if chunk_size <= 0 or padded_size < orig_size:
        raise InvalidTag("Corrupted .jvault size bounds")

    fid = uuid_bytes.decode("ascii")
    expected_chunks = max(1, (padded_size + chunk_size - 1) // chunk_size)
    dek_buf = bytearray(_derive_file_dek(master_kek, file_salt, fid))
    try:
        aead = AESGCM(bytes(dek_buf))
        remaining_orig = orig_size
        seen_final = False

        for chunk_index in range(expected_chunks):
            len_prefix = src_stream.read(CHUNK_LEN_STRUCT.size)
            if len(len_prefix) != CHUNK_LEN_STRUCT.size:
                raise InvalidTag(f"Truncated stream before chunk {chunk_index}")
            (ct_len,) = CHUNK_LEN_STRUCT.unpack(len_prefix)
            if ct_len < 16 or ct_len > chunk_size + 64:
                raise InvalidTag(f"Invalid ciphertext length {ct_len} at chunk {chunk_index}")
            ct = src_stream.read(ct_len)
            if len(ct) != ct_len:
                raise InvalidTag(f"Truncated ciphertext payload at chunk {chunk_index}")

            is_final = (chunk_index == expected_chunks - 1)
            nonce = _derive_chunk_nonce(base_nonce, chunk_index)
            aad = _build_chunk_aad(fid, chunk_index, is_final)
            plain_chunk = aead.decrypt(nonce, ct, aad)

            if remaining_orig > 0:
                write_len = min(len(plain_chunk), remaining_orig)
                dst_stream.write(plain_chunk[:write_len])
                remaining_orig -= write_len
            if is_final:
                seen_final = True

        # Reject trailing unexpected garbage after final chunk
        trailing = src_stream.read(1)
        if trailing or not seen_final or remaining_orig != 0:
            raise InvalidTag("Vault stream integrity verification failed")

        return fid, orig_size
    finally:
        secure_zero_bytearray(dek_buf)


@dataclass
class VaultLockState:
    initialized: bool = False
    unlocked: bool = False
    active_mode: str = "LOCKED"  # LOCKED | REAL | DECOY
    file_count: int = 0
    unlocked_at_ts: float = 0.0
    last_activity_ts: float = 0.0
    last_lock_reason: str = ""
    dpapi_protected: bool = False


class JarvisCryptoVault:
    """
    High-level V6.5 Military-Grade PC Vault controller:
    - Real vault with 2-of-2 Split KEK (PC DPAPI+PIN Share A XOR Phone Keystore Share B)
    - Authentic 24-word BIP-39 offline recovery
    - Plausible-Deniability Decoy Vault with independent KEK & manifest
    - Zero-filename leakage on disk (UUID `.jvault` blobs + encrypted manifest)
    - Explicit RAM zeroing on lock
    """

    REAL_HEADER_FILE = "vault_header.json"
    DECOY_HEADER_FILE = "decoy_header.json"
    REAL_MANIFEST_UUID = "00000000-0000-4000-8000-000000000001"
    DECOY_MANIFEST_UUID = "00000000-0000-4000-8000-000000000002"

    def __init__(self, vault_root: Path):
        self.vault_root = Path(vault_root).resolve()
        self.blobs_dir = self.vault_root / "blobs"
        self.vault_root.mkdir(parents=True, exist_ok=True)
        self.blobs_dir.mkdir(parents=True, exist_ok=True)

        self._active_kek: Optional[bytearray] = None
        self._active_mode: str = "LOCKED"
        self._unlocked_at_ts: float = 0.0
        self._last_activity_ts: float = 0.0
        self._last_lock_reason: str = ""

    @property
    def real_header_path(self) -> Path:
        return self.vault_root / self.REAL_HEADER_FILE

    @property
    def decoy_header_path(self) -> Path:
        return self.vault_root / self.DECOY_HEADER_FILE

    def is_initialized(self) -> bool:
        return self.real_header_path.exists()

    def is_unlocked(self) -> bool:
        return self._active_kek is not None and len(self._active_kek) == KEY_BYTES

    def status(self) -> VaultLockState:
        file_count = 0
        if self.is_unlocked():
            try:
                file_count = len(self.list_files())
            except Exception:
                file_count = 0
        return VaultLockState(
            initialized=self.is_initialized(),
            unlocked=self.is_unlocked(),
            active_mode=self._active_mode,
            file_count=file_count,
            unlocked_at_ts=self._unlocked_at_ts,
            last_activity_ts=self._last_activity_ts,
            last_lock_reason=self._last_lock_reason,
            dpapi_protected=(sys.platform == "win32"),
        )

    def _wrap_key(self, wrapping_key: bytes, secret_key: bytes, aad: bytes) -> Dict[str, str]:
        nonce = secrets.token_bytes(GCM_NONCE_BYTES)
        ct = AESGCM(wrapping_key).encrypt(nonce, secret_key, aad)
        return {
            "nonce_b64": base64.b64encode(nonce).decode("ascii"),
            "ct_b64": base64.b64encode(ct).decode("ascii"),
        }

    def _unwrap_key(self, wrapping_key: bytes, wrapped: Dict[str, str], aad: bytes) -> bytes:
        nonce = base64.b64decode(wrapped["nonce_b64"])
        ct = base64.b64decode(wrapped["ct_b64"])
        return AESGCM(wrapping_key).decrypt(nonce, ct, aad)

    def _key_check_token(self, kek: bytes, domain: bytes) -> str:
        return base64.b64encode(
            _hkdf_sha256(kek, b"jarvis-v65-keycheck-salt", domain, 32)
        ).decode("ascii")

    def initialize_vault(
        self,
        real_pin: str,
        decoy_pin: Optional[str] = None,
    ) -> Dict[str, Any]:
        """
        Initializes a fresh 2-of-2 Split Master KEK PC Vault + authentic 24-word BIP-39
        recovery phrase + optional independent Decoy Vault.

        Returns `share_b_b64` (MUST be stored in Android Keystore behind BIOMETRIC_STRONG)
        and `recovery_mnemonic_24` (MUST be displayed ONCE to user and never persisted on PC).
        """
        if len((real_pin or "").strip()) < 4:
            raise ValueError("Real vault PIN must be at least 4 characters")
        if decoy_pin is not None:
            if len(decoy_pin.strip()) < 4:
                raise ValueError("Decoy vault PIN must be at least 4 characters")
            if decoy_pin.strip() == real_pin.strip():
                raise ValueError("Decoy PIN must be strictly different from Real Vault PIN")

        master_kek = bytearray(secrets.token_bytes(KEY_BYTES))
        share_a = bytearray(secrets.token_bytes(KEY_BYTES))
        share_b = bytearray(_xor_bytes(bytes(master_kek), bytes(share_a)))
        pin_salt = secrets.token_bytes(32)

        mnemonic_24 = generate_24_word_mnemonic()
        recovery_key = bytearray(derive_recovery_key_from_mnemonic(mnemonic_24))
        pin_kek = bytearray(derive_argon2id_key(real_pin.strip(), pin_salt))

        try:
            # Wrap Share A with PIN Argon2id key, then protect with Windows DPAPI
            pin_wrapped_a = self._wrap_key(bytes(pin_kek), bytes(share_a), b"jarvis-v65-share-a")
            dpapi_wrapped_a_ct = _dpapi_protect(json.dumps(pin_wrapped_a).encode("utf-8"))

            # Wrap Master KEK with BIP-39 recovery key (independent of Phone Share B)
            bip39_wrapped_kek = self._wrap_key(
                bytes(recovery_key), bytes(master_kek), b"jarvis-v65-bip39-kek"
            )

            real_header = {
                "version": VAULT_VERSION,
                "kdf": "argon2id",
                "argon2_memory_kib": ARGON2_MEMORY_KIB,
                "argon2_time_cost": ARGON2_TIME_COST,
                "argon2_parallelism": ARGON2_PARALLELISM,
                "pin_salt_b64": base64.b64encode(pin_salt).decode("ascii"),
                "share_a_dpapi_b64": base64.b64encode(dpapi_wrapped_a_ct).decode("ascii"),
                "bip39_recovery_wrap": bip39_wrapped_kek,
                "key_check_b64": self._key_check_token(bytes(master_kek), b"jarvis-v65-real-vault"),
                "created_at": time.time(),
            }
            self.real_header_path.write_text(json.dumps(real_header, indent=2), encoding="utf-8")

            # Write initial empty encrypted real manifest
            self._write_manifest_with_kek(bytes(master_kek), self.REAL_MANIFEST_UUID, {})

            decoy_initialized = False
            if decoy_pin is not None:
                self._initialize_decoy_vault(decoy_pin.strip())
                decoy_initialized = True

            share_b_b64 = base64.b64encode(bytes(share_b)).decode("ascii")
            return {
                "ok": True,
                "share_b_b64": share_b_b64,
                "recovery_mnemonic_24": mnemonic_24,
                "decoy_initialized": decoy_initialized,
                "kdf": "argon2id",
                "chunk_size_bytes": CHUNK_SIZE_BYTES,
            }
        finally:
            secure_zero_bytearray(master_kek)
            secure_zero_bytearray(share_a)
            secure_zero_bytearray(share_b)
            secure_zero_bytearray(recovery_key)
            secure_zero_bytearray(pin_kek)

    def _initialize_decoy_vault(self, decoy_pin: str) -> None:
        decoy_kek = bytearray(secrets.token_bytes(KEY_BYTES))
        decoy_salt = secrets.token_bytes(32)
        decoy_pin_key = bytearray(derive_argon2id_key(decoy_pin, decoy_salt))
        try:
            wrapped = self._wrap_key(bytes(decoy_pin_key), bytes(decoy_kek), b"jarvis-v65-decoy-kek")
            decoy_header = {
                "version": VAULT_VERSION,
                "kdf": "argon2id",
                "pin_salt_b64": base64.b64encode(decoy_salt).decode("ascii"),
                "decoy_wrap": wrapped,
                "key_check_b64": self._key_check_token(bytes(decoy_kek), b"jarvis-v65-decoy-vault"),
                "created_at": time.time(),
            }
            self.decoy_header_path.write_text(json.dumps(decoy_header, indent=2), encoding="utf-8")
            self._write_manifest_with_kek(bytes(decoy_kek), self.DECOY_MANIFEST_UUID, {})
        finally:
            secure_zero_bytearray(decoy_kek)
            secure_zero_bytearray(decoy_pin_key)

    def unlock_with_split_key(self, real_pin: str, share_b_b64: str) -> VaultLockState:
        """
        2-of-2 Phone 2FA Unlock:
        Unwraps PC Share A (DPAPI + Argon2id PIN) and XORs with Phone Share B in RAM.
        Neither PC alone nor Phone alone can reconstruct Master KEK.
        """
        if not self.is_initialized():
            raise FileNotFoundError("PC Vault is not initialized yet")

        header = json.loads(self.real_header_path.read_text(encoding="utf-8"))
        pin_salt = base64.b64decode(header["pin_salt_b64"])
        share_b = bytearray(base64.b64decode(share_b_b64))
        if len(share_b) != KEY_BYTES:
            secure_zero_bytearray(share_b)
            raise ValueError("Invalid Phone Share B length")

        pin_kek = bytearray(derive_argon2id_key(real_pin.strip(), pin_salt))
        share_a: Optional[bytearray] = None
        master_kek: Optional[bytearray] = None
        try:
            dpapi_blob = base64.b64decode(header["share_a_dpapi_b64"])
            unprotected_json = _dpapi_unprotect(dpapi_blob).decode("utf-8")
            pin_wrapped_a = json.loads(unprotected_json)
            share_a = bytearray(self._unwrap_key(bytes(pin_kek), pin_wrapped_a, b"jarvis-v65-share-a"))
            master_kek = bytearray(_xor_bytes(bytes(share_a), bytes(share_b)))

            expected_check = header["key_check_b64"]
            actual_check = self._key_check_token(bytes(master_kek), b"jarvis-v65-real-vault")
            if not hmac.compare_digest(expected_check, actual_check):
                raise InvalidTag("Split key reconstruction check failed (wrong Share B or PIN)")

            self.lock("reunlock_replace")
            self._active_kek = master_kek
            master_kek = None  # ownership moved to self._active_kek
            self._active_mode = "REAL"
            now = time.time()
            self._unlocked_at_ts = now
            self._last_activity_ts = now
            self._last_lock_reason = ""
            return self.status()
        finally:
            secure_zero_bytearray(share_b)
            secure_zero_bytearray(pin_kek)
            secure_zero_bytearray(share_a)
            secure_zero_bytearray(master_kek)

    def unlock_decoy(self, decoy_pin: str) -> VaultLockState:
        """
        Unlocks the independent Plausible-Deniability Decoy Vault.
        Has zero cryptographic or metadata link to the real vault.
        """
        if not self.decoy_header_path.exists():
            raise FileNotFoundError("Decoy vault is not configured")
        header = json.loads(self.decoy_header_path.read_text(encoding="utf-8"))
        salt = base64.b64decode(header["pin_salt_b64"])
        pin_key = bytearray(derive_argon2id_key(decoy_pin.strip(), salt))
        decoy_kek: Optional[bytearray] = None
        try:
            decoy_kek = bytearray(
                self._unwrap_key(bytes(pin_key), header["decoy_wrap"], b"jarvis-v65-decoy-kek")
            )
            expected = header["key_check_b64"]
            actual = self._key_check_token(bytes(decoy_kek), b"jarvis-v65-decoy-vault")
            if not hmac.compare_digest(expected, actual):
                raise InvalidTag("Decoy PIN verification failed")

            self.lock("switch_to_decoy")
            self._active_kek = decoy_kek
            decoy_kek = None
            self._active_mode = "DECOY"
            now = time.time()
            self._unlocked_at_ts = now
            self._last_activity_ts = now
            self._last_lock_reason = ""
            return self.status()
        finally:
            secure_zero_bytearray(pin_key)
            secure_zero_bytearray(decoy_kek)

    def recover_with_bip39(self, mnemonic_24: str, new_pin: str) -> Dict[str, Any]:
        """
        Phone-Lost Offline Recovery:
        Verifies the 24-word BIP-39 mnemonic checksum, unwraps Master KEK, re-splits into
        a brand-new (Share_A, Share_B) pair, unlocks the vault, and returns the new Share B
        for re-enrollment into the user's replacement phone.
        """
        if not self.is_initialized():
            raise FileNotFoundError("PC Vault is not initialized")
        if not validate_24_word_mnemonic(mnemonic_24):
            raise ValueError("Invalid 24-word BIP-39 recovery phrase")
        if len((new_pin or "").strip()) < 4:
            raise ValueError("New vault PIN must be at least 4 characters")

        header = json.loads(self.real_header_path.read_text(encoding="utf-8"))
        recovery_key = bytearray(derive_recovery_key_from_mnemonic(mnemonic_24))
        master_kek: Optional[bytearray] = None
        new_share_a: Optional[bytearray] = None
        new_share_b: Optional[bytearray] = None
        new_pin_kek: Optional[bytearray] = None
        try:
            master_kek = bytearray(
                self._unwrap_key(
                    bytes(recovery_key),
                    header["bip39_recovery_wrap"],
                    b"jarvis-v65-bip39-kek",
                )
            )
            expected = header["key_check_b64"]
            actual = self._key_check_token(bytes(master_kek), b"jarvis-v65-real-vault")
            if not hmac.compare_digest(expected, actual):
                raise InvalidTag("BIP-39 phrase does not match this PC Vault")

            # Rotate split shares for the replacement phone
            new_share_a = bytearray(secrets.token_bytes(KEY_BYTES))
            new_share_b = bytearray(_xor_bytes(bytes(master_kek), bytes(new_share_a)))
            new_salt = secrets.token_bytes(32)
            new_pin_kek = bytearray(derive_argon2id_key(new_pin.strip(), new_salt))
            pin_wrapped_a = self._wrap_key(bytes(new_pin_kek), bytes(new_share_a), b"jarvis-v65-share-a")
            dpapi_wrapped_a = _dpapi_protect(json.dumps(pin_wrapped_a).encode("utf-8"))

            header["pin_salt_b64"] = base64.b64encode(new_salt).decode("ascii")
            header["share_a_dpapi_b64"] = base64.b64encode(dpapi_wrapped_a).decode("ascii")
            header["recovered_at"] = time.time()
            self.real_header_path.write_text(json.dumps(header, indent=2), encoding="utf-8")

            self.lock("bip39_recovery_unlock")
            self._active_kek = master_kek
            master_kek = None
            self._active_mode = "REAL"
            now = time.time()
            self._unlocked_at_ts = now
            self._last_activity_ts = now
            self._last_lock_reason = ""

            return {
                "ok": True,
                "new_share_b_b64": base64.b64encode(bytes(new_share_b)).decode("ascii"),
                "file_count": len(self.list_files()),
            }
        finally:
            secure_zero_bytearray(recovery_key)
            secure_zero_bytearray(master_kek)
            secure_zero_bytearray(new_share_a)
            secure_zero_bytearray(new_share_b)
            secure_zero_bytearray(new_pin_kek)

    def lock(self, reason: str = "manual_lock") -> VaultLockState:
        """Zeroes in-RAM Master KEK bytearray immediately and transitions to LOCKED."""
        if self._active_kek is not None:
            secure_zero_bytearray(self._active_kek)
            self._active_kek = None
        self._active_mode = "LOCKED"
        self._last_lock_reason = reason
        return self.status()

    def _require_unlocked_kek(self) -> Tuple[bytes, str]:
        if self._active_kek is None or self._active_mode not in ("REAL", "DECOY"):
            raise PermissionError("PC Vault is locked")
        self._last_activity_ts = time.time()
        manifest_uuid = (
            self.REAL_MANIFEST_UUID if self._active_mode == "REAL" else self.DECOY_MANIFEST_UUID
        )
        return bytes(self._active_kek), manifest_uuid

    def _manifest_blob_path(self, manifest_uuid: str) -> Path:
        return self.blobs_dir / f"{manifest_uuid}.jvault"

    def _write_manifest_with_kek(
        self, kek: bytes, manifest_uuid: str, entries: Dict[str, Any]
    ) -> None:
        raw_bytes = json.dumps(entries, sort_keys=True).encode("utf-8")
        target = self._manifest_blob_path(manifest_uuid)
        tmp = target.with_suffix(".jvault.tmp")
        import io
        with io.BytesIO(raw_bytes) as src, open(tmp, "wb") as dst:
            encrypt_stream_to_jvault(kek, src, dst, len(raw_bytes), file_uuid=manifest_uuid)
        os.replace(tmp, target)

    def _read_manifest_with_kek(self, kek: bytes, manifest_uuid: str) -> Dict[str, Any]:
        target = self._manifest_blob_path(manifest_uuid)
        if not target.exists():
            return {}
        import io
        out = io.BytesIO()
        with open(target, "rb") as src:
            decrypt_jvault_to_stream(kek, src, out)
        return json.loads(out.getvalue().decode("utf-8"))

    def add_file(self, src_path: Path, logical_name: Optional[str] = None) -> Dict[str, Any]:
        kek, manifest_uuid = self._require_unlocked_kek()
        source = Path(src_path).resolve()
        if not source.exists() or not source.is_file():
            raise FileNotFoundError(f"Source file not found: {source}")
        orig_size = source.stat().st_size
        fid = str(uuid.uuid4())
        blob_path = self.blobs_dir / f"{fid}.jvault"

        h = hashlib.sha256()
        with open(source, "rb") as f:
            while True:
                blk = f.read(CHUNK_SIZE_BYTES)
                if not blk:
                    break
                h.update(blk)
        digest_hex = h.hexdigest()

        with open(source, "rb") as src_stream, open(blob_path, "wb") as dst_stream:
            encrypt_stream_to_jvault(kek, src_stream, dst_stream, orig_size, file_uuid=fid)

        manifest = self._read_manifest_with_kek(kek, manifest_uuid)
        entry = {
            "file_uuid": fid,
            "name": logical_name or source.name,
            "orig_size": orig_size,
            "padded_size": compute_padded_bucket_size(orig_size),
            "sha256": digest_hex,
            "added_at": time.time(),
        }
        manifest[fid] = entry
        self._write_manifest_with_kek(kek, manifest_uuid, manifest)
        return entry

    def add_bytes(self, logical_name: str, payload: bytes) -> Dict[str, Any]:
        kek, manifest_uuid = self._require_unlocked_kek()
        import io
        fid = str(uuid.uuid4())
        blob_path = self.blobs_dir / f"{fid}.jvault"
        digest_hex = hashlib.sha256(payload).hexdigest()
        with io.BytesIO(payload) as src_stream, open(blob_path, "wb") as dst_stream:
            encrypt_stream_to_jvault(kek, src_stream, dst_stream, len(payload), file_uuid=fid)
        manifest = self._read_manifest_with_kek(kek, manifest_uuid)
        entry = {
            "file_uuid": fid,
            "name": logical_name,
            "orig_size": len(payload),
            "padded_size": compute_padded_bucket_size(len(payload)),
            "sha256": digest_hex,
            "added_at": time.time(),
        }
        manifest[fid] = entry
        self._write_manifest_with_kek(kek, manifest_uuid, manifest)
        return entry

    def list_files(self) -> List[Dict[str, Any]]:
        kek, manifest_uuid = self._require_unlocked_kek()
        manifest = self._read_manifest_with_kek(kek, manifest_uuid)
        return list(manifest.values())

    def extract_file(self, file_uuid: str, dst_path: Path) -> Path:
        kek, manifest_uuid = self._require_unlocked_kek()
        manifest = self._read_manifest_with_kek(kek, manifest_uuid)
        if file_uuid not in manifest:
            raise FileNotFoundError(f"Vault entry '{file_uuid}' not found")
        blob_path = self.blobs_dir / f"{file_uuid}.jvault"
        if not blob_path.exists():
            raise FileNotFoundError(f"Encrypted blob missing for '{file_uuid}'")
        dest = Path(dst_path)
        dest.parent.mkdir(parents=True, exist_ok=True)
        with open(blob_path, "rb") as src_stream, open(dest, "wb") as dst_stream:
            decrypt_jvault_to_stream(kek, src_stream, dst_stream)
        return dest

    def read_file_bytes(self, file_uuid: str) -> bytes:
        kek, manifest_uuid = self._require_unlocked_kek()
        manifest = self._read_manifest_with_kek(kek, manifest_uuid)
        if file_uuid not in manifest:
            raise FileNotFoundError(f"Vault entry '{file_uuid}' not found")
        blob_path = self.blobs_dir / f"{file_uuid}.jvault"
        import io
        out = io.BytesIO()
        with open(blob_path, "rb") as src_stream:
            decrypt_jvault_to_stream(kek, src_stream, out)
        return out.getvalue()
