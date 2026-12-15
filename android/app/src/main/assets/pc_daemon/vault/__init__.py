"""
JARVIS V6.5 Pillar 3 — Military-Grade Streaming AES-256-GCM PC Vault Package.
"""

from .bip39_recovery import (
    BIP39_WORD_COUNT,
    derive_recovery_key_from_mnemonic,
    generate_24_word_mnemonic,
    validate_24_word_mnemonic,
)
from .crypto_vault import (
    CHUNK_SIZE_BYTES,
    VAULT_MAGIC,
    VAULT_VERSION,
    JarvisCryptoVault,
    VaultLockState,
    compute_padded_bucket_size,
    secure_zero_bytearray,
)
from .workspace_guard import (
    DEFAULT_DISCONNECT_GRACE_SECONDS,
    DEFAULT_IDLE_TIMEOUT_MINUTES,
    VaultWorkspaceGuard,
)

__all__ = [
    "BIP39_WORD_COUNT",
    "CHUNK_SIZE_BYTES",
    "DEFAULT_DISCONNECT_GRACE_SECONDS",
    "DEFAULT_IDLE_TIMEOUT_MINUTES",
    "VAULT_MAGIC",
    "VAULT_VERSION",
    "JarvisCryptoVault",
    "VaultLockState",
    "VaultWorkspaceGuard",
    "compute_padded_bucket_size",
    "derive_recovery_key_from_mnemonic",
    "generate_24_word_mnemonic",
    "secure_zero_bytearray",
    "validate_24_word_mnemonic",
]
