"""
JARVIS V6.5 Pillar 3 — Authentic 2048-Word BIP-39 24-Word Recovery Engine (Lock #5).

Uses the standard 2048-word BIP-39 English wordlist via the `mnemonic` library:
- Generates 256-bit OS CSPRNG entropy -> 8-bit SHA-256 checksum -> 24 authentic BIP-39 words.
- Validates exact 24-word length, wordlist membership, and 8-bit SHA-256 checksum.
- Derives a deterministic 32-byte recovery wrapping key via BIP-39 PBKDF2-HMAC-SHA512 + HKDF-SHA256.
"""

from __future__ import annotations

import hashlib
import hmac
import secrets
from typing import List

from mnemonic import Mnemonic  # type: ignore

BIP39_WORD_COUNT = 24
BIP39_ENTROPY_BYTES = 32  # 256 bits -> 8-bit SHA-256 checksum -> 264 bits -> 24 x 11-bit words
_MNEMONIC = Mnemonic("english")

if len(_MNEMONIC.wordlist) != 2048:
    raise RuntimeError(f"Expected authentic 2048-word BIP-39 wordlist, got {len(_MNEMONIC.wordlist)}")


def get_bip39_wordlist_size() -> int:
    return len(_MNEMONIC.wordlist)


def normalize_mnemonic(phrase: str) -> str:
    return " ".join((phrase or "").strip().lower().split())


def generate_24_word_mnemonic(entropy: bytes | None = None) -> str:
    """
    Generates an authentic 24-word BIP-39 English mnemonic from 256-bit CSPRNG entropy
    with a genuine 8-bit SHA-256 checksum.
    """
    raw_entropy = entropy if entropy is not None else secrets.token_bytes(BIP39_ENTROPY_BYTES)
    if len(raw_entropy) != BIP39_ENTROPY_BYTES:
        raise ValueError(f"24-word BIP-39 mnemonic requires exactly {BIP39_ENTROPY_BYTES} bytes of entropy")
    phrase = _MNEMONIC.to_mnemonic(raw_entropy)
    words: List[str] = phrase.split()
    if len(words) != BIP39_WORD_COUNT or not _MNEMONIC.check(phrase):
        raise RuntimeError("Generated BIP-39 mnemonic failed self-checksum verification")
    return phrase


def validate_24_word_mnemonic(phrase: str) -> bool:
    """
    Strictly validates:
    1. Exactly 24 words
    2. Every word exists in the official 2048-word BIP-39 English wordlist
    3. Authentic 8-bit SHA-256 checksum matches the 256-bit entropy
    """
    normalized = normalize_mnemonic(phrase)
    words = normalized.split()
    if len(words) != BIP39_WORD_COUNT:
        return False
    return bool(_MNEMONIC.check(normalized))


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


def derive_recovery_key_from_mnemonic(phrase: str, passphrase: str = "") -> bytes:
    """
    Validates the 24-word BIP-39 mnemonic checksum and derives a deterministic 32-byte
    AES-256-GCM wrapping key for recovering the PC Vault Master KEK offline.
    """
    normalized = normalize_mnemonic(phrase)
    if not validate_24_word_mnemonic(normalized):
        raise ValueError("Invalid 24-word BIP-39 recovery phrase or checksum mismatch")
    seed_64 = _MNEMONIC.to_seed(normalized, passphrase=passphrase)
    return _hkdf_sha256(
        ikm=seed_64,
        salt=b"jarvis-v65-bip39-vault-salt",
        info=b"jarvis-v65-vault-recovery-kek-v1",
        length=32,
    )
