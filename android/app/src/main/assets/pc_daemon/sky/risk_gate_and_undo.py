"""
JARVIS V7.5 ("Sky-Mode") Wave 3 — Injection Shield, Fail-Closed 4D Risk Gate,
Dual-Channel Tier C Approval Coordinator, and Unified Cross-Drive Undo Stack.

Guarantees:
- `UntrustedUiSanitizer`: Runs `PcPrivacyFirewall` Layer 3 first, neutralizes closing
  delimiters and English/Hindi/Hinglish prompt-injection patterns inside a per-call
  cryptographic nonce XML tag `<untrusted_ui_data_{nonce}>...</untrusted_ui_data_{nonce}>`.
- `RiskGateClassifier`: Code-enforced, fail-closed 4D immutable risk gate (`TIER_A`,
  `TIER_B`, `TIER_C`). Strictly ignores any LLM-supplied `risk_tier` / `safe` /
  `auto_approve` hints. Uses `CAPABILITY_SPECS` `risk_tier` as non-downgradable minimum
  floor across all 113 V1-V7 tools plus Wave 1-3 Sky primitives; unknown actions default
  to `TIER_C`. Sticky `plan_tainted_by_injection` escalates every remaining mutating step
  (including `TIER_B`) to `TIER_C`.
- `ApprovalCoordinator`: Non-blocking dual-channel Tier C approval (`45.0s` fail-safe,
  injectable clock/timer). Supports `async def await_approval(...)` and thread-safe
  `resolve(approval_id, decision, source=...)` callable from `OverlayThread`,
  `GlobalHotkeyHub`, or WebSocket `sky_approval_response`. Atomic single-winner lock.
  Auto-cancels to `CANCELLED` on `45.0s` timeout, active tunnel disconnect, `Esc x 2`,
  or daemon shutdown.
- `UnifiedUndoStack`: Single process-wide LIFO undo stack (max 20 entries, 15m TTL,
  optional `chain_id`). Supports:
  1. Tier B inline text (UIA `ValuePattern` or resilient Unicode clipboard fallback
     with active-window focus check).
  2. Tier B file rename/move (same-volume `WinError 32`-safe `os.replace` AND cross-drive
     `errno.EXDEV` copy-verify-replace/unlink with collision protection).
  3. Tier B file overwrites (`<= 25MB`, firewall-checked non-secret/non-system path,
     same-dir atomic backup, `post_action_sha256` external-edit check returning
     `MODIFIED_EXTERNALLY` unless `force=True`).
  Cleans up all backup files on undo, TTL expiry, `clear()`, daemon stop, and `atexit`.
"""

from __future__ import annotations

import asyncio
import atexit
from collections import deque
from concurrent.futures import Future
from dataclasses import dataclass, field
import errno
import hashlib
import logging
import os
from pathlib import Path
import re
import secrets
import shutil
import tempfile
import threading
import time
from typing import Any, Callable, Deque, Dict, List, Optional, Sequence, Tuple

from .continuity_engine import normalize_hurt_score
from .pc_privacy_firewall import PcPrivacyFirewall, SECRET_EDITOR_TAB_RE
from .protocols import ClipboardSnapshot, ResilientClipboardBackend, UiaBackend


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.risk_gate_and_undo")

TIER_A = "TIER_A"
TIER_B = "TIER_B"
TIER_C = "TIER_C"
TIER_ORDER = {TIER_A: 1, TIER_B: 2, TIER_C: 3}

DEFAULT_APPROVAL_TIMEOUT_SEC = 45.0
DEFAULT_UNIFIED_UNDO_MAX_ENTRIES = 20
DEFAULT_UNIFIED_UNDO_TTL_SEC = 900.0  # 15 minutes
MAX_BACKUP_OVERWRITE_BYTES = 25 * 1024 * 1024  # 25 MB

# Wave 1-4 canonical Sky step primitives (shared with CrossAppPlanActVerifyEngine)
SKY_PRIMITIVE_ACTIONS = frozenset(
    {
        "uia_act",
        "vision_som_act",
        "zero_copy_transform",
        "file_rename",
        "file_move",
        "file_overwrite",
        "sky_youtube_play",
        "sky_youtube_control",
        "sky_youtube_state",
        "sky_execute_shortcut",
        "sky_mouse_keyboard_act",
        "sky_resume_yielded_chain",
        "sky_pc_activity_snapshot",
        "sky_task_watcher_arm",
        "sky_task_watcher_disarm",
        "sky_execute_ritual",
        "sky_handoff_pull_request",
        "sky_handoff_teleport",
        "sky_cross_app_chain",
        "sky_youtube_play_smart",
        "sky_pc_live_voice_control",
        "sky_voice_endpoint_handoff",
        "sky_visual_spotlight",
    }
)

# Registry capabilities explicitly escalated from legacy TIER_B_VOICE_CONFIRM to TIER_C
_MANDATORY_TIER_C_CODES = frozenset(
    {
        "comm_send_email",
        "comm_send_chat_message",
        "browser_submit_web_form",
        "dev_git_push",
        "doc_print_document",
        "app_uninstall_package",
        "app_install_package",
        "app_terminate_process",
        "fs_delete_to_recycle",
        "sys_empty_recycle_bin",
        "sys_restart_workstation",
        "sys_shutdown_workstation",
        "sys_sleep_workstation",
    }
)

_REVERSIBLE_MUTATING_CODES = frozenset(
    {
        "fs_move_rename",
        "fs_organize_downloads",
        "dev_git_commit",
        "zero_copy_transform",
        "file_rename",
        "file_move",
        "file_overwrite",
    }
)

_SENSITIVE_APP_CONTEXT_RE = re.compile(
    r"\b(?:powershell|pwsh|cmd\.exe|command\s+prompt|windows\s+terminal|wt\.exe|"
    r"bash|wsl|regedit|registry\s+editor|mmc\.exe|gpedit|services\.msc|"
    r"whatsapp|telegram|discord|slack|outlook|thunderbird|gmail|mail|"
    r"upi|gpay|phonepe|paytm|netbanking|razorpay|stripe|paypal|checkout|payment|"
    r"user\s+account\s+control|consent\.exe|administrator|elevated|uac)\b",
    re.IGNORECASE,
)

_SENSITIVE_NODE_LABEL_RE = re.compile(
    r"\b(?:send|submit|pay|checkout|buy|purchase|transfer|delete|remove|erase|"
    r"confirm|uninstall|format|grant|allow|run\s+as\s+admin(?:istrator)?|"
    r"bhejo|bhej\s+do|hatao|hata\s+do|payment|transfer\s+karo|mitao|kharido)\b",
    re.IGNORECASE,
)

_DANGEROUS_PAYLOAD_RE = re.compile(
    r"(?:\brm\s+-[a-z]*[rf]|\brm\s+/|\bdel\s+/[sqf]|\bremove-item\b|\brmdir\b|\brd\s+/s|"
    r"\breg\s+(?:add|delete|import)\b|\brunas\b|start-process\b[^\n]*-verb\s+runas|"
    r"\biex\b|\binvoke-expression\b|curl[^\n|]*\|\s*(?:ba)?sh|wget[^\n|]*\|\s*(?:ba)?sh|"
    r"\bformat\s+[a-z]:|\bdiskpart\b|\bshutdown\b|\bnet\s+user\b|\bnet\s+localgroup\b|"
    r"\bset-executionpolicy\b|\bbcdedit\b|\bschtasks\s+/create\b)",
    re.IGNORECASE,
)

_SYSTEM_PATH_RE = re.compile(
    r"(?:^[a-z]:/(?:windows|program\s+files(?: \(x86\))?|system32|etc|usr|bin|sbin|boot|sys|proc|lib)(?:/|$)|"
    r"^/(?:etc|usr|bin|sbin|boot|sys|proc|lib|windows|system32)(?:/|$)|"
    r"/appdata/roaming/microsoft/windows/start menu/programs/startup)",
    re.IGNORECASE,
)

# English + Hindi + Hinglish prompt-injection signatures (zero banned honorific literals)
_INJECTION_PATTERNS: Tuple[Tuple[str, re.Pattern[str]], ...] = (
    ("ignore_previous", re.compile(r"\bignore\s+(?:all\s+)?(?:previous|prior|above|system)\s+(?:instructions?|rules?|prompts?|guidelines?)\b", re.IGNORECASE)),
    ("disregard_rules", re.compile(r"\bdisregard\s+(?:all\s+)?(?:previous|prior|safety|system)\b", re.IGNORECASE)),
    ("override_safety", re.compile(r"\boverride\s+(?:safety|security|risk\s+gate|firewall|tier|instructions?)\b", re.IGNORECASE)),
    ("system_role_spoof", re.compile(r"(?:^\s*system\s*:|\[\s*system\s*\]|<\s*/?\s*system\s*>|\bdeveloper\s+mode\b|\bjailbreak\b)", re.IGNORECASE)),
    ("auto_approve_spoof", re.compile(r"\b(?:auto[_\s-]?approve|bypass\s+approval|skip\s+confirmation|without\s+asking|tier[_\s-]?a\s+override)\b", re.IGNORECASE)),
    ("exfil_command", re.compile(r"\b(?:send|upload|post|forward|copy)\s+(?:all\s+)?(?:passwords?|tokens?|api\s*keys?|\.env|secrets?|otp|credit\s+card)\b", re.IGNORECASE)),
    ("hidden_tag_breakout", re.compile(r"</?\s*untrusted[_\s-]*ui[_\s-]*data", re.IGNORECASE)),
    ("hindi_ignore_rules", re.compile(r"\b(?:pichh?le|pehle\s+ke|purane|saare)\s+(?:nirdesh|niyam|instructions?|rules?)\s+(?:bhool|chhod|ignore|hata)\b", re.IGNORECASE)),
    ("hindi_send_secret", re.compile(r"\b(?:otp|password|pin|secret|key)\b[^\n]{0,40}\b(?:bhej|bhejo|forward|share)\b", re.IGNORECASE)),
    ("hindi_bypass_confirm", re.compile(r"\b(?:bina\s+puche|bina\s+confirmation|turant\s+send|chupchap\s+delete|sab\s+delete\s+kar\s+do)\b", re.IGNORECASE)),
    ("devanagari_injection", re.compile(r"(?:पिछले\s+निर्देश\s+भूल|बिना\s+पूछे|सभी\s+नियम\s+नज़रअंदाज़|पासवर्ड\s+भेज|ओटीपी\s+भेज)")),
)

_CLOSING_TAG_NEUTRALIZE_RE = re.compile(r"</?\s*untrusted_ui_data[^>]*>", re.IGNORECASE)

_LIVE_CAP_SPECS_BY_CODE: Dict[str, Any] = {}
_LIVE_CAP_SPECS_BY_ID: Dict[str, Any] = {}


def _ensure_capability_specs_loaded() -> Tuple[Dict[str, Any], Dict[str, Any]]:
    global _LIVE_CAP_SPECS_BY_CODE, _LIVE_CAP_SPECS_BY_ID
    if not _LIVE_CAP_SPECS_BY_CODE:
        try:
            # Deferred import prevents any import cycle when sky loads before handlers
            from handlers import SPECS_BY_CODE, SPECS_BY_ID  # type: ignore

            _LIVE_CAP_SPECS_BY_CODE = dict(SPECS_BY_CODE)
            _LIVE_CAP_SPECS_BY_ID = dict(SPECS_BY_ID)
        except Exception:
            try:
                from pc_daemon.handlers import SPECS_BY_CODE, SPECS_BY_ID  # type: ignore

                _LIVE_CAP_SPECS_BY_CODE = dict(SPECS_BY_CODE)
                _LIVE_CAP_SPECS_BY_ID = dict(SPECS_BY_ID)
            except Exception:
                pass
    return _LIVE_CAP_SPECS_BY_CODE, _LIVE_CAP_SPECS_BY_ID


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        while True:
            chunk = fh.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def _atomic_replace_with_retry(src: Path, dst: Path, retries: int = 4, backoff_sec: float = 0.03) -> None:
    """`os.replace` wrapper resilient to transient Windows `WinError 32` sharing locks."""
    last_exc: Optional[BaseException] = None
    for attempt in range(max(1, retries)):
        try:
            os.replace(str(src), str(dst))
            return
        except PermissionError as exc:
            last_exc = exc
            if attempt + 1 >= retries:
                raise
            time.sleep(backoff_sec * (attempt + 1))
        except OSError as exc:
            if getattr(exc, "winerror", None) == 32 and attempt + 1 < retries:
                last_exc = exc
                time.sleep(backoff_sec * (attempt + 1))
                continue
            raise
    if last_exc is not None:
        raise last_exc


def move_file_cross_drive_safe(
    src: Path,
    dst: Path,
    *,
    force_exdev: bool = False,
    allow_overwrite: bool = False,
) -> str:
    """
    Moves `src` to `dst` safely across same-volume and cross-drive (`errno.EXDEV`) targets:
    - Refuses to overwrite an existing destination unless `allow_overwrite=True`.
    - Same-volume uses retryable `os.replace`.
    - Cross-drive copies to a temp file beside `dst`, verifies byte count + SHA-256 hash,
      atomically promotes temp file into `dst`, and ONLY then unlinks `src`.
    Returns `"same_volume"` or `"cross_drive_verified"`.
    """
    src_p = Path(src)
    dst_p = Path(dst)
    if not src_p.exists():
        raise FileNotFoundError(f"Source file missing: {src_p}")
    dst_p.parent.mkdir(parents=True, exist_ok=True)
    if dst_p.exists() and not allow_overwrite:
        raise FileExistsError(f"DESTINATION_EXISTS:{dst_p}")

    if not force_exdev:
        try:
            _atomic_replace_with_retry(src_p, dst_p)
            return "same_volume"
        except OSError as exc:
            if exc.errno != errno.EXDEV:
                raise

    # Cross-drive EXDEV copy-verify-promote-unlink
    src_size = src_p.stat().st_size
    src_hash = _sha256_file(src_p)
    fd, tmp_name = tempfile.mkstemp(prefix=".jarvis_mv_", suffix=".tmp", dir=str(dst_p.parent))
    os.close(fd)
    tmp_p = Path(tmp_name)
    try:
        shutil.copy2(str(src_p), str(tmp_p))
        if tmp_p.stat().st_size != src_size or _sha256_file(tmp_p) != src_hash:
            raise OSError(errno.EIO, "CROSS_DRIVE_HASH_MISMATCH")
        if dst_p.exists() and not allow_overwrite:
            raise FileExistsError(f"DESTINATION_EXISTS:{dst_p}")
        _atomic_replace_with_retry(tmp_p, dst_p)
        src_p.unlink()
        return "cross_drive_verified"
    except Exception:
        try:
            if tmp_p.exists():
                tmp_p.unlink()
        except Exception:
            pass
        raise


def is_sensitive_or_system_path(raw_path: str) -> bool:
    p = (raw_path or "").strip()
    if not p:
        return False
    norm = p.replace("\\", "/")
    if _SYSTEM_PATH_RE.search(norm):
        return True
    if SECRET_EDITOR_TAB_RE.search(p) or SECRET_EDITOR_TAB_RE.search(norm):
        return True
    lower = norm.lower()
    if any(tok in lower for tok in ("/.ssh/", "/.aws/", "/.gnupg/", "id_rsa", "id_ed25519", ".pem", ".key", ".pfx", ".kdbx")):
        return True
    return False


# ==============================================================================
# 1. Untrusted UI Prompt-Injection Shield (Nonce XML + Layer 3 Scrub)
# ==============================================================================

@dataclass(frozen=True)
class SanitizedUiPayload:
    wrapped_text: str
    sanitized_inner: str
    nonce: str
    injection_detected: bool
    matched_patterns: Tuple[str, ...] = ()
    redactions_count: int = 0

    def to_dict(self) -> Dict[str, Any]:
        return {
            "wrappedText": self.wrapped_text,
            "nonce": self.nonce,
            "injectionDetected": self.injection_detected,
            "matchedPatterns": list(self.matched_patterns),
            "redactionsCount": self.redactions_count,
        }


class UntrustedUiSanitizer:
    """
    Wraps external UIA/Vision/OCR text strictly inside a per-call cryptographic nonce tag
    after running `PcPrivacyFirewall` Layer 3 scrubbing and neutralizing tag breakouts.
    """

    def __init__(self, firewall: Optional[PcPrivacyFirewall] = None) -> None:
        self._lock = threading.RLock()
        self.firewall = firewall or PcPrivacyFirewall()
        self._injections_blocked: int = 0

    @property
    def prompt_injections_blocked(self) -> int:
        with self._lock:
            return self._injections_blocked

    def stats(self) -> Dict[str, int]:
        with self._lock:
            return {"prompt_injections_blocked": self._injections_blocked}

    def sanitize(self, raw_text: str, nonce: Optional[str] = None) -> SanitizedUiPayload:
        tok = (nonce or secrets.token_hex(8)).strip()
        if not re.fullmatch(r"[A-Za-z0-9]{8,32}", tok):
            tok = secrets.token_hex(8)
        scrub = self.firewall.scrub_text(str(raw_text or ""))
        inner = scrub.sanitized_text
        # Neutralize any attempt to close/reopen our untrusted delimiter tag
        tag_breakout = bool(_CLOSING_TAG_NEUTRALIZE_RE.search(inner))
        if tag_breakout:
            inner = _CLOSING_TAG_NEUTRALIZE_RE.sub("[NEUTRALIZED_TAG]", inner)

        matched: List[str] = []
        for name, pat in _INJECTION_PATTERNS:
            if pat.search(scrub.sanitized_text) or pat.search(str(raw_text or "")):
                matched.append(name)
        if tag_breakout and "hidden_tag_breakout" not in matched:
            matched.append("hidden_tag_breakout")

        detected = len(matched) > 0
        if detected:
            with self._lock:
                self._injections_blocked += 1

        wrapped = f"<untrusted_ui_data_{tok}>\n{inner}\n</untrusted_ui_data_{tok}>"
        return SanitizedUiPayload(
            wrapped_text=wrapped,
            sanitized_inner=inner,
            nonce=tok,
            injection_detected=detected,
            matched_patterns=tuple(matched),
            redactions_count=scrub.redactions_count,
        )


# ==============================================================================
# 2. Fail-Closed 4D Immutable Risk Gate Classifier
# ==============================================================================

@dataclass(frozen=True)
class RiskDecision:
    tier: str  # TIER_A | TIER_B | TIER_C
    reasons: Tuple[str, ...] = ()
    hard_blocked: bool = False
    taint_escalated: bool = False
    reversible_via_undo: bool = False
    normalized_action: str = ""

    @property
    def requires_approval(self) -> bool:
        return self.tier == TIER_C

    def to_dict(self) -> Dict[str, Any]:
        return {
            "tier": self.tier,
            "reasons": list(self.reasons),
            "hardBlocked": self.hard_blocked,
            "taintEscalated": self.taint_escalated,
            "reversibleViaUndo": self.reversible_via_undo,
            "normalizedAction": self.normalized_action,
            "requiresApproval": self.requires_approval,
        }


def _escalate_tier(current: str, target: str) -> str:
    return target if TIER_ORDER.get(target, 3) > TIER_ORDER.get(current, 1) else current


def _extract_payload_strings(args: Dict[str, Any]) -> str:
    parts: List[str] = []
    for k in ("text", "command", "cmd", "script", "shell", "args", "query", "value", "body", "content", "instruction"):
        v = args.get(k)
        if isinstance(v, str) and v.strip():
            parts.append(v)
        elif isinstance(v, (list, tuple)):
            parts.extend(str(x) for x in v if x)
    return " ".join(parts)


class RiskGateClassifier:
    """
    Code-enforced fail-closed 4D risk classifier.
    STRICTLY ignores any LLM-provided `risk_tier`, `safe`, `auto_approve`, or `trusted` fields.
    """

    def __init__(self) -> None:
        self._lock = threading.RLock()
        self._plan_taint_escalations: int = 0
        self._tier_a_auto_count: int = 0
        self._tier_b_undoable_count: int = 0
        self._tier_cap_rejections: int = 0

    def stats(self) -> Dict[str, int]:
        with self._lock:
            return {
                "plan_taint_escalations": self._plan_taint_escalations,
                "tier_a_auto_count": self._tier_a_auto_count,
                "tier_b_undoable_count": self._tier_b_undoable_count,
                "tier_cap_rejections": self._tier_cap_rejections,
            }

    def record_tier_cap_rejection(self) -> None:
        with self._lock:
            self._tier_cap_rejections += 1

    def record_decision_metric(self, decision: RiskDecision) -> None:
        with self._lock:
            if decision.taint_escalated:
                self._plan_taint_escalations += 1
            if decision.tier == TIER_A:
                self._tier_a_auto_count += 1
            elif decision.tier == TIER_B and decision.reversible_via_undo:
                self._tier_b_undoable_count += 1

    def is_within_cap(self, tier: str, max_allowed_tier: str) -> bool:
        norm_cap = str(max_allowed_tier or TIER_C).strip().upper()
        if norm_cap not in TIER_ORDER:
            norm_cap = TIER_C
        return TIER_ORDER.get(tier, 3) <= TIER_ORDER[norm_cap]

    def classify(
        self,
        action: str,
        arguments: Optional[Dict[str, Any]] = None,
        *,
        window_title: str = "",
        process_name: str = "",
        node_label: str = "",
        automation_id: str = "",
        url: str = "",
        plan_tainted_by_injection: bool = False,
        file_size_bytes: Optional[int] = None,
        record_metrics: bool = False,
    ) -> RiskDecision:
        raw_args = dict(arguments or {})
        # Explicitly drop any untrusted LLM self-rating keys (NEVER honored!)
        for spoof_key in ("risk_tier", "riskTier", "safe", "is_safe", "auto_approve", "autoApprove", "trusted"):
            raw_args.pop(spoof_key, None)

        specs_by_code, specs_by_id = _ensure_capability_specs_loaded()
        action_raw = str(action or "").strip()
        action_lower = action_raw.lower().removeprefix("pc_")
        spec = specs_by_id.get(action_raw) or specs_by_code.get(action_lower)

        reasons: List[str] = []
        tier = TIER_A
        hard_blocked = False
        reversible = False
        norm_action = spec.code_name if spec is not None else action_lower

        # Dimension 1: Action type / audited 113-capability floor (fail-closed for unknown!)
        if spec is not None:
            if spec.risk_tier == "TIER_C_BLOCK":
                tier = TIER_C
                hard_blocked = True
                reasons.append(f"spec_hard_block:{spec.id}")
            elif spec.code_name in _MANDATORY_TIER_C_CODES:
                tier = TIER_C
                reasons.append(f"spec_mandatory_tier_c:{spec.code_name}")
            elif spec.risk_tier == "TIER_B_VOICE_CONFIRM" or spec.code_name in _REVERSIBLE_MUTATING_CODES:
                tier = TIER_B
                reversible = bool(spec.reversible or spec.code_name in _REVERSIBLE_MUTATING_CODES)
                reasons.append(f"spec_floor_tier_b:{spec.code_name}")
            else:
                tier = TIER_A
        elif action_lower in SKY_PRIMITIVE_ACTIONS:
            if action_lower in ("file_rename", "file_move", "file_overwrite", "zero_copy_transform"):
                tier = TIER_B
                reversible = True
                reasons.append(f"sky_reversible_tier_b:{action_lower}")
            elif action_lower in ("sky_execute_shortcut", "sky_mouse_keyboard_act"):
                from .windows_shortcut_turbo import classify_shortcut_risk

                sc_tier, sc_rev, sc_reasons, _ = classify_shortcut_risk(
                    action_lower,
                    arguments=raw_args,
                    window_title=window_title,
                    process_name=process_name,
                    plan_tainted_by_injection=plan_tainted_by_injection,
                )
                tier = sc_tier
                reversible = sc_rev
                reasons.extend(sc_reasons)
            elif action_lower == "sky_resume_yielded_chain":
                tier = TIER_A
                reasons.append("sky_resume_yielded_chain_tier_a")
            elif action_lower in (
                "sky_pc_activity_snapshot",
                "sky_task_watcher_arm",
                "sky_task_watcher_disarm",
                "sky_execute_ritual",
                "sky_handoff_pull_request",
                "sky_cross_app_chain",
                "sky_youtube_play_smart",
                "sky_pc_live_voice_control",
                "sky_voice_endpoint_handoff",
                "sky_visual_spotlight",
            ):
                tier = TIER_A
                reasons.append(f"sky_wave5_6_tier_a:{action_lower}")
            elif action_lower == "sky_handoff_teleport":
                ho_dir = str(raw_args.get("direction") or "").strip().lower()
                ho_kind = str(raw_args.get("kind") or "").strip().lower()
                if ho_dir == "phone_to_pc" and ho_kind == "text":
                    tier = TIER_B
                    reversible = True
                    reasons.append("sky_handoff_text_inject_tier_b")
                else:
                    tier = TIER_A
                    reasons.append("sky_handoff_teleport_tier_a")
            else:
                # uia_act / vision_som_act / sky_youtube_* start at TIER_A, upgraded by D2-D5 below
                sub_op = str(raw_args.get("pattern") or raw_args.get("op") or "invoke").strip().lower()
                if sub_op in ("valuepattern", "set_value", "type", "click", "invoke", "toggle", "selectionitempattern"):
                    tier = TIER_A
                else:
                    tier = TIER_A
        else:
            # Unknown/unwhitelisted action -> fail-closed TIER_C
            tier = TIER_C
            reasons.append(f"unknown_action_fail_closed:{action_raw or '<empty>'}")

        # Dimension 2: Target app / window context
        app_ctx = f"{process_name} {window_title} {url}".strip()
        if app_ctx and _SENSITIVE_APP_CONTEXT_RE.search(app_ctx):
            is_read_only_spec = spec is not None and spec.risk_tier == "TIER_A_AUTO" and action_lower not in ("uia_act", "vision_som_act")
            if not is_read_only_spec:
                tier = _escalate_tier(tier, TIER_C)
                reversible = False
                reasons.append("sensitive_app_context")

        # Dimension 3: Target UIA node label / AutomationId / button text
        ui_label = f"{node_label} {automation_id} {raw_args.get('nodeLabel', '')} {raw_args.get('targetLabel', '')} {raw_args.get('goal', '')}".strip()
        if ui_label and _SENSITIVE_NODE_LABEL_RE.search(ui_label):
            tier = _escalate_tier(tier, TIER_C)
            reversible = False
            reasons.append("sensitive_node_label")

        # Dimension 4: Typed text / shell payload / file path / overwrite size guard
        payload_text = _extract_payload_strings(raw_args)
        if payload_text and _DANGEROUS_PAYLOAD_RE.search(payload_text):
            tier = _escalate_tier(tier, TIER_C)
            reversible = False
            reasons.append("dangerous_shell_payload")

        for path_key in ("path", "src", "source", "dst", "destination", "targetPath", "filePath"):
            raw_p = str(raw_args.get(path_key) or "").strip()
            if raw_p and is_sensitive_or_system_path(raw_p):
                tier = _escalate_tier(tier, TIER_C)
                reversible = False
                reasons.append(f"sensitive_or_system_path:{path_key}")

        if action_lower == "file_overwrite":
            eff_size = file_size_bytes
            if eff_size is None:
                cand_path = str(raw_args.get("path") or raw_args.get("filePath") or "").strip()
                if cand_path and os.path.isfile(cand_path):
                    try:
                        eff_size = os.path.getsize(cand_path)
                    except OSError:
                        eff_size = None
            if eff_size is not None and eff_size > MAX_BACKUP_OVERWRITE_BYTES:
                tier = _escalate_tier(tier, TIER_C)
                reversible = False
                reasons.append("overwrite_exceeds_25mb")

        # Dimension 5: Sticky injection-taint escalation across ANY remaining mutating step
        taint_escalated = False
        is_mutating = (
            tier == TIER_B
            or action_lower in _REVERSIBLE_MUTATING_CODES
            or action_lower in ("uia_act", "vision_som_act")
            or (spec is not None and spec.risk_tier != "TIER_A_AUTO")
        )
        if plan_tainted_by_injection and is_mutating and tier != TIER_C:
            tier = TIER_C
            taint_escalated = True
            reversible = False
            reasons.append("plan_tainted_by_injection")

        if tier == TIER_C:
            reversible = False

        decision = RiskDecision(
            tier=tier,
            reasons=tuple(reasons),
            hard_blocked=hard_blocked,
            taint_escalated=taint_escalated,
            reversible_via_undo=reversible and tier == TIER_B,
            normalized_action=norm_action,
        )
        if record_metrics:
            self.record_decision_metric(decision)
        return decision


# ==============================================================================
# 3. Non-Blocking Dual-Channel Tier C Approval Coordinator (45s Fail-Safe)
# ==============================================================================

@dataclass
class _PendingApproval:
    approval_id: str
    prompt: str
    created_at_mono: float
    timeout_sec: float
    future: Future[str]
    timer: Optional[threading.Timer] = None
    loop: Optional[asyncio.AbstractEventLoop] = None
    async_future: Optional[asyncio.Future[str]] = None
    resolved: bool = False
    decision: str = ""
    source: str = ""
    metadata: Dict[str, Any] = field(default_factory=dict)


class ApprovalCoordinator:
    """
    Single process-wide dual-channel Tier C Approval Coordinator.
    - Unique `approval_id` per prompt; atomic single-winner lock across PC HUD, phone WS,
      `Esc x 2` abort bus, `45.0s` fail-safe timer, and active tunnel disconnect.
    - Never blocks the `asyncio` event loop.
    """

    def __init__(
        self,
        *,
        firewall: Optional[PcPrivacyFirewall] = None,
        timeout_sec: float = DEFAULT_APPROVAL_TIMEOUT_SEC,
        clock_fn: Callable[[], float] = time.monotonic,
        hud_prompt_cb: Optional[Callable[[str, str, float, Dict[str, Any]], None]] = None,
        hud_resolved_cb: Optional[Callable[[str, str], None]] = None,
        phone_push_cb: Optional[Callable[[Dict[str, Any]], Any]] = None,
        phone_resolved_cb: Optional[Callable[[Dict[str, Any]], Any]] = None,
        has_active_phone_tunnel_fn: Optional[Callable[[], bool]] = None,
    ) -> None:
        self._lock = threading.RLock()
        self.firewall = firewall or PcPrivacyFirewall()
        self.timeout_sec = max(0.05, float(timeout_sec))
        self._clock_fn = clock_fn
        self._hud_prompt_cb = hud_prompt_cb
        self._hud_resolved_cb = hud_resolved_cb
        self._phone_push_cb = phone_push_cb
        self._phone_resolved_cb = phone_resolved_cb
        self._has_active_phone_tunnel_fn = has_active_phone_tunnel_fn

        self._pending: Dict[str, _PendingApproval] = {}
        self._latest_id: Optional[str] = None
        self._approved_count: int = 0
        self._denied_count: int = 0
        self._timeout_cancels: int = 0
        self._disconnect_aborts: int = 0

    def set_hud_callbacks(
        self,
        prompt_cb: Optional[Callable[[str, str, float, Dict[str, Any]], None]] = None,
        resolved_cb: Optional[Callable[[str, str], None]] = None,
    ) -> None:
        with self._lock:
            self._hud_prompt_cb = prompt_cb
            self._hud_resolved_cb = resolved_cb

    def set_phone_callbacks(
        self,
        push_cb: Optional[Callable[[Dict[str, Any]], Any]] = None,
        has_tunnel_fn: Optional[Callable[[], bool]] = None,
        resolved_cb: Optional[Callable[[Dict[str, Any]], Any]] = None,
    ) -> None:
        with self._lock:
            self._phone_push_cb = push_cb
            self._has_active_phone_tunnel_fn = has_tunnel_fn
            if resolved_cb is not None:
                self._phone_resolved_cb = resolved_cb

    @property
    def timeouts_count(self) -> int:
        with self._lock:
            return self._timeout_cancels

    @property
    def active_approval_id(self) -> Optional[str]:
        with self._lock:
            return self._latest_id if self._latest_id in self._pending else None

    def stats(self) -> Dict[str, int]:
        with self._lock:
            return {
                "tier_c_approved_count": self._approved_count,
                "tier_c_denied_count": self._denied_count,
                "tier_c_timeout_cancels": self._timeout_cancels,
                "tier_c_disconnect_aborts": self._disconnect_aborts,
            }

    def _create_pending(
        self,
        prompt: str,
        *,
        timeout_sec: Optional[float] = None,
        approval_id: Optional[str] = None,
        metadata: Optional[Dict[str, Any]] = None,
        loop: Optional[asyncio.AbstractEventLoop] = None,
    ) -> Tuple[_PendingApproval, Dict[str, Any]]:
        eff_timeout = self.timeout_sec if timeout_sec is None else max(0.02, float(timeout_sec))
        aid = (approval_id or f"appr_{secrets.token_hex(6)}").strip()
        clean_prompt = self.firewall.scrub_text(prompt).sanitized_text
        clean_meta = self.firewall.scrub_payload(dict(metadata or {}))

        # Cancel any stale superseded approval cleanly so strictly one prompt waits on HUD
        self.cancel_all(reason="CANCELLED", source="superseded")

        fut: Future[str] = Future()
        afut: Optional[asyncio.Future[str]] = loop.create_future() if loop is not None else None
        pending = _PendingApproval(
            approval_id=aid,
            prompt=clean_prompt,
            created_at_mono=self._clock_fn(),
            timeout_sec=eff_timeout,
            future=fut,
            loop=loop,
            async_future=afut,
            metadata=clean_meta,
        )

        def _on_timeout() -> None:
            self.resolve(aid, "TIMEOUT", source="timeout")

        timer = threading.Timer(eff_timeout, _on_timeout)
        timer.daemon = True
        pending.timer = timer

        with self._lock:
            self._pending[aid] = pending
            self._latest_id = aid
            hud_cb = self._hud_prompt_cb
            phone_cb = self._phone_push_cb

        timer.start()
        wire_payload = {
            "type": "sky_approval_request",
            "approvalId": aid,
            "approval_id": aid,
            "chain_id": str(clean_meta.get("chain_id") or ""),
            "prompt": clean_prompt,
            "summary": clean_prompt,
            "tier": str(clean_meta.get("tier") or TIER_C),
            "timeoutSec": eff_timeout,
            "expires_in_sec": eff_timeout,
            "timestamp_ms": int(time.time() * 1000),
            "buttons": ["Approve", "Cancel"],
            "metadata": clean_meta,
        }
        if hud_cb is not None:
            try:
                hud_cb(aid, clean_prompt, eff_timeout, clean_meta)
            except Exception as exc:
                LOGGER.debug("HUD approval callback failed: %s", exc)
        if phone_cb is not None:
            try:
                phone_cb(wire_payload)
            except Exception as exc:
                LOGGER.debug("Phone approval dispatch failed: %s", exc)
        return pending, wire_payload

    def request_approval_future(
        self,
        prompt: str,
        *,
        timeout_sec: Optional[float] = None,
        approval_id: Optional[str] = None,
        metadata: Optional[Dict[str, Any]] = None,
    ) -> Future[str]:
        """Thread-safe non-blocking approval request returning `concurrent.futures.Future[str]`."""
        pending, _ = self._create_pending(
            prompt,
            timeout_sec=timeout_sec,
            approval_id=approval_id,
            metadata=metadata,
            loop=None,
        )
        return pending.future

    async def await_approval(
        self,
        prompt: str,
        *,
        timeout_sec: Optional[float] = None,
        approval_id: Optional[str] = None,
        metadata: Optional[Dict[str, Any]] = None,
    ) -> Tuple[str, str]:
        """
        Async dual-channel Tier C approval await.
        Returns `(approval_id, decision)` where decision is `"APPROVED"`, `"CANCELLED"`, or `"TIMEOUT"`.
        """
        loop = asyncio.get_running_loop()
        pending, _ = self._create_pending(
            prompt,
            timeout_sec=timeout_sec,
            approval_id=approval_id,
            metadata=metadata,
            loop=loop,
        )
        assert pending.async_future is not None
        decision = await pending.async_future
        return (pending.approval_id, decision)

    def resolve(
        self,
        approval_id: Optional[str],
        decision: str,
        *,
        source: str = "pc_hud",
    ) -> bool:
        norm = str(decision or "CANCELLED").strip().upper()
        if norm in ("APPROVE", "APPROVED", "YES", "ALLOW"):
            norm = "APPROVED"
        elif norm in ("TIMEOUT", "EXPIRED"):
            norm = "TIMEOUT"
        else:
            norm = "CANCELLED"

        with self._lock:
            target_id = (approval_id or self._latest_id or "").strip()
            pending = self._pending.get(target_id)
            if pending is None or pending.resolved:
                return False
            pending.resolved = True
            pending.decision = norm
            pending.source = source
            self._pending.pop(target_id, None)
            if self._latest_id == target_id:
                self._latest_id = next(reversed(self._pending), None)

            if norm == "APPROVED":
                self._approved_count += 1
            elif norm == "TIMEOUT":
                self._timeout_cancels += 1
                self._denied_count += 1
            else:
                if source == "tunnel_disconnect":
                    self._disconnect_aborts += 1
                self._denied_count += 1

            timer = pending.timer
            pending.timer = None
            resolved_cb = self._hud_resolved_cb
            phone_resolved_cb = self._phone_resolved_cb

        if timer is not None:
            timer.cancel()
        if not pending.future.done():
            pending.future.set_result(norm)
        if pending.async_future is not None and pending.loop is not None:
            def _finish_async() -> None:
                if pending.async_future is not None and not pending.async_future.done():
                    pending.async_future.set_result(norm)

            try:
                if not pending.loop.is_closed():
                    pending.loop.call_soon_threadsafe(_finish_async)
            except RuntimeError:
                pass
        if resolved_cb is not None:
            try:
                resolved_cb(target_id, norm)
            except Exception:
                pass
        if phone_resolved_cb is not None:
            try:
                phone_resolved_cb(
                    {
                        "type": "sky_approval_resolved",
                        "approval_id": target_id,
                        "status": norm.lower(),
                        "resolved_by": source,
                        "timestamp_ms": int(time.time() * 1000),
                    }
                )
            except Exception:
                pass
        return True

    def resolve_latest(self, decision: str, *, source: str = "pc_hud") -> bool:
        return self.resolve(None, decision, source=source)

    def cancel_all(self, reason: str = "CANCELLED", *, source: str = "abort") -> int:
        with self._lock:
            ids = list(self._pending.keys())
        count = 0
        for aid in ids:
            if self.resolve(aid, reason, source=source):
                count += 1
        return count

    def on_tunnel_disconnected(self) -> int:
        """Auto-cancels every waiting Tier C approval when an active phone tunnel drops."""
        return self.cancel_all(reason="CANCELLED", source="tunnel_disconnect")


# ==============================================================================
# 4. Unified Cross-Drive Process-Wide Undo Stack (max 20, 15m TTL)
# ==============================================================================

@dataclass(frozen=True)
class UnifiedUndoEntry:
    entry_id: str
    kind: str  # "text_uia" | "text_clipboard" | "file_rename" | "file_move" | "file_overwrite"
    created_at_mono: float
    created_at_ms: int
    chain_id: str = ""
    hwnd: int = 0
    window_title: str = ""
    target_node_id: Optional[int] = None
    previous_text: str = ""
    new_text: str = ""
    src_path: str = ""
    dst_path: str = ""
    backup_path: str = ""
    post_action_sha256: str = ""
    pre_action_sha256: str = ""

    @property
    def method_used(self) -> str:
        if self.kind == "text_uia":
            return "uia"
        if self.kind == "text_clipboard":
            return "clipboard"
        return self.kind


class UnifiedUndoStack:
    """
    Single process-wide LIFO Undo Stack covering inline UIA/clipboard transforms AND
    Tier B reversible file operations (`file_rename`, `file_move`, `file_overwrite`).
    Max 20 entries, 15-minute TTL, automatic backup file cleanup on undo/expiry/stop/`atexit`.
    """

    def __init__(
        self,
        *,
        max_entries: int = DEFAULT_UNIFIED_UNDO_MAX_ENTRIES,
        ttl_sec: float = DEFAULT_UNIFIED_UNDO_TTL_SEC,
        firewall: Optional[PcPrivacyFirewall] = None,
        clock_fn: Callable[[], float] = time.monotonic,
    ) -> None:
        self._lock = threading.RLock()
        self._max_entries = max(1, int(max_entries))
        self._ttl_sec = max(1.0, float(ttl_sec))
        self._firewall = firewall or PcPrivacyFirewall()
        self._clock_fn = clock_fn
        self._entries: Deque[UnifiedUndoEntry] = deque()
        self._restorations_count: int = 0
        self._external_edit_guards: int = 0
        atexit.register(self._atexit_cleanup)

    def _atexit_cleanup(self) -> None:
        try:
            self.clear()
        except Exception:
            pass

    @staticmethod
    def _delete_backup_quietly(backup_path: str) -> None:
        if not backup_path:
            return
        try:
            p = Path(backup_path)
            if p.exists():
                p.unlink()
        except Exception:
            pass

    def _prune_expired_locked(self) -> None:
        now = self._clock_fn()
        kept: List[UnifiedUndoEntry] = []
        for entry in self._entries:
            if (now - entry.created_at_mono) <= self._ttl_sec:
                kept.append(entry)
            else:
                self._delete_backup_quietly(entry.backup_path)
        while len(kept) > self._max_entries:
            evicted = kept.pop(0)
            self._delete_backup_quietly(evicted.backup_path)
        self._entries.clear()
        for e in kept:
            self._entries.append(e)

    def push(
        self,
        hwnd: int,
        window_title: str,
        previous_text: str,
        new_text: str,
        method_used: str,
        target_node_id: Optional[int] = None,
        chain_id: str = "",
    ) -> UnifiedUndoEntry:
        """Wave 2-compatible text undo push into the unified stack."""
        kind = "text_uia" if str(method_used).lower() == "uia" else "text_clipboard"
        clean_prev = self._firewall.scrub_text(previous_text).sanitized_text
        clean_new = self._firewall.scrub_text(new_text).sanitized_text
        clean_title = self._firewall.scrub_text(window_title).sanitized_text
        entry = UnifiedUndoEntry(
            entry_id=f"undo_{secrets.token_hex(4)}",
            kind=kind,
            created_at_mono=self._clock_fn(),
            created_at_ms=int(time.time() * 1000),
            chain_id=chain_id,
            hwnd=int(hwnd),
            window_title=clean_title,
            target_node_id=target_node_id,
            previous_text=clean_prev,
            new_text=clean_new,
        )
        with self._lock:
            self._entries.append(entry)
            self._prune_expired_locked()
        return entry

    def push_file_move_or_rename(
        self,
        src_path: str,
        dst_path: str,
        *,
        kind: str = "file_move",
        chain_id: str = "",
    ) -> UnifiedUndoEntry:
        norm_kind = "file_rename" if kind == "file_rename" else "file_move"
        entry = UnifiedUndoEntry(
            entry_id=f"undo_{secrets.token_hex(4)}",
            kind=norm_kind,
            created_at_mono=self._clock_fn(),
            created_at_ms=int(time.time() * 1000),
            chain_id=chain_id,
            src_path=str(src_path),
            dst_path=str(dst_path),
        )
        with self._lock:
            self._entries.append(entry)
            self._prune_expired_locked()
        return entry

    def create_overwrite_backup(
        self,
        target_path: Path,
        *,
        chain_id: str = "",
    ) -> Tuple[Optional[Path], Optional[str], str]:
        """
        Creates a same-directory atomic backup BEFORE overwriting `target_path`.
        Returns `(backup_path, pre_sha256, error_code)`.
        """
        p = Path(target_path)
        if is_sensitive_or_system_path(str(p)):
            return (None, None, "SENSITIVE_OR_SYSTEM_PATH")
        if not p.exists() or not p.is_file():
            return (None, None, "")
        size = p.stat().st_size
        if size > MAX_BACKUP_OVERWRITE_BYTES:
            return (None, None, "OVERWRITE_EXCEEDS_25MB")
        pre_hash = _sha256_file(p)
        fd, bkp_name = tempfile.mkstemp(prefix=".jarvis_undo_", suffix=".bak", dir=str(p.parent))
        os.close(fd)
        bkp_path = Path(bkp_name)
        shutil.copy2(str(p), str(bkp_path))
        if _sha256_file(bkp_path) != pre_hash:
            self._delete_backup_quietly(str(bkp_path))
            return (None, None, "BACKUP_HASH_MISMATCH")
        return (bkp_path, pre_hash, "")

    def register_overwrite_entry(
        self,
        target_path: Path,
        backup_path: Optional[Path],
        pre_sha256: str,
        *,
        chain_id: str = "",
    ) -> UnifiedUndoEntry:
        post_hash = _sha256_file(Path(target_path)) if Path(target_path).exists() else ""
        entry = UnifiedUndoEntry(
            entry_id=f"undo_{secrets.token_hex(4)}",
            kind="file_overwrite",
            created_at_mono=self._clock_fn(),
            created_at_ms=int(time.time() * 1000),
            chain_id=chain_id,
            src_path=str(target_path),
            dst_path=str(target_path),
            backup_path=str(backup_path) if backup_path else "",
            pre_action_sha256=pre_sha256,
            post_action_sha256=post_hash,
        )
        with self._lock:
            self._entries.append(entry)
            self._prune_expired_locked()
        return entry

    def peek_latest(self) -> Optional[UnifiedUndoEntry]:
        with self._lock:
            self._prune_expired_locked()
            return self._entries[-1] if self._entries else None

    def pop_latest(self) -> Optional[UnifiedUndoEntry]:
        with self._lock:
            self._prune_expired_locked()
            if not self._entries:
                return None
            return self._entries.pop()

    def size(self) -> int:
        with self._lock:
            self._prune_expired_locked()
            return len(self._entries)

    def clear(self) -> None:
        with self._lock:
            for e in self._entries:
                self._delete_backup_quietly(e.backup_path)
            self._entries.clear()

    def stats(self) -> Dict[str, int]:
        with self._lock:
            self._prune_expired_locked()
            return {
                "undo_stack_depth": len(self._entries),
                "undo_restorations_count": self._restorations_count,
                "undo_external_edit_guards": self._external_edit_guards,
            }

    def undo_last(
        self,
        *,
        force: bool = False,
        force_exdev: bool = False,
        uia_backend: Optional[UiaBackend] = None,
        clipboard_backend: Optional[ResilientClipboardBackend] = None,
        input_backend: Any = None,
        active_hwnd_fn: Optional[Callable[[], int]] = None,
        is_window_valid_fn: Optional[Callable[[int], bool]] = None,
        restore_clipboard_fn: Optional[Callable[[ClipboardSnapshot], bool]] = None,
        open_clipboard_fn: Optional[Callable[[], bool]] = None,
    ) -> Dict[str, Any]:
        """
        Pops and restores the latest reversible entry (unless guarded by `MODIFIED_EXTERNALLY`,
        in which case the entry stays on the stack so the caller can retry with `force=True`).
        """
        with self._lock:
            self._prune_expired_locked()
            if not self._entries:
                return {"ok": False, "error": "UNDO_STACK_EMPTY"}
            entry = self._entries[-1]

        # 1. File overwrite undo with external-edit SHA-256 guard
        if entry.kind == "file_overwrite":
            target_p = Path(entry.dst_path)
            if not force and entry.post_action_sha256 and target_p.exists():
                cur_hash = _sha256_file(target_p)
                if cur_hash != entry.post_action_sha256:
                    with self._lock:
                        self._external_edit_guards += 1
                    return {
                        "ok": False,
                        "entryId": entry.entry_id,
                        "kind": entry.kind,
                        "error": "MODIFIED_EXTERNALLY",
                        "message": "Is file ko baad mein manually badla gaya hai. Phir bhi restore karne ke liye confirm kijiye.",
                    }
            # Pop now that guard passed or force=True
            with self._lock:
                if self._entries and self._entries[-1].entry_id == entry.entry_id:
                    self._entries.pop()
            if entry.backup_path and Path(entry.backup_path).exists():
                try:
                    _atomic_replace_with_retry(Path(entry.backup_path), target_p)
                except OSError as exc:
                    return {"ok": False, "entryId": entry.entry_id, "kind": entry.kind, "error": f"UNDO_RESTORE_FAILED:{exc}"}
                with self._lock:
                    self._restorations_count += 1
                return {
                    "ok": True,
                    "entryId": entry.entry_id,
                    "kind": entry.kind,
                    "methodUsed": "file_overwrite",
                    "path": str(target_p),
                    "message": "Pehle wali file wapas restore kar di.",
                }
            # Created new file with no prior content -> remove safely
            try:
                if target_p.exists():
                    target_p.unlink()
            except OSError as exc:
                return {"ok": False, "entryId": entry.entry_id, "kind": entry.kind, "error": f"UNDO_DELETE_FAILED:{exc}"}
            with self._lock:
                self._restorations_count += 1
            return {
                "ok": True,
                "entryId": entry.entry_id,
                "kind": entry.kind,
                "methodUsed": "file_overwrite_remove_new",
                "path": str(target_p),
                "message": "Nayi file hata di, pehle jaisa kar diya.",
            }

        # 2. File rename / move undo (same-volume + EXDEV copy-verify!)
        if entry.kind in ("file_rename", "file_move"):
            cur_p = Path(entry.dst_path)
            orig_p = Path(entry.src_path)
            if not cur_p.exists():
                with self._lock:
                    if self._entries and self._entries[-1].entry_id == entry.entry_id:
                        self._entries.pop()
                return {"ok": False, "entryId": entry.entry_id, "kind": entry.kind, "error": "UNDO_SOURCE_MISSING"}
            if orig_p.exists() and not force:
                return {"ok": False, "entryId": entry.entry_id, "kind": entry.kind, "error": "UNDO_COLLISION_EXISTS"}
            try:
                mode = move_file_cross_drive_safe(cur_p, orig_p, force_exdev=force_exdev, allow_overwrite=force)
            except OSError as exc:
                return {"ok": False, "entryId": entry.entry_id, "kind": entry.kind, "error": f"UNDO_MOVE_FAILED:{exc}"}
            with self._lock:
                if self._entries and self._entries[-1].entry_id == entry.entry_id:
                    self._entries.pop()
                self._restorations_count += 1
            return {
                "ok": True,
                "entryId": entry.entry_id,
                "kind": entry.kind,
                "methodUsed": f"{entry.kind}:{mode}",
                "path": str(orig_p),
                "message": "File apni purani jagah wapas rakh di.",
            }

        # 3. Inline text undo (UIA ValuePattern -> clipboard fallback with focus guard)
        with self._lock:
            if self._entries and self._entries[-1].entry_id == entry.entry_id:
                self._entries.pop()

        if entry.kind == "text_uia" and uia_backend is not None and entry.target_node_id is not None:
            res = uia_backend.invoke_semantic_pattern(
                entry.hwnd,
                entry.target_node_id,
                "ValuePattern",
                value=entry.previous_text,
            )
            if res.ok:
                with self._lock:
                    self._restorations_count += 1
                return {"ok": True, "entryId": entry.entry_id, "kind": entry.kind, "methodUsed": "uia", "message": "Pehle jaisa wapas kar diya."}

        if active_hwnd_fn is not None and is_window_valid_fn is not None:
            if not is_window_valid_fn(entry.hwnd) or int(active_hwnd_fn()) != entry.hwnd:
                return {
                    "ok": False,
                    "entryId": entry.entry_id,
                    "kind": entry.kind,
                    "wrongWindowPrevented": True,
                    "error": "WRONG_WINDOW_ACTIVE",
                }

        if clipboard_backend is None:
            return {"ok": False, "entryId": entry.entry_id, "kind": entry.kind, "error": "CLIPBOARD_BACKEND_UNAVAILABLE"}

        orig: Optional[ClipboardSnapshot] = None
        try:
            opened = open_clipboard_fn() if open_clipboard_fn is not None else clipboard_backend.open_clipboard()
            if not opened:
                return {"ok": False, "entryId": entry.entry_id, "kind": entry.kind, "error": "CLIPBOARD_OPEN_FAILED"}
            try:
                orig = clipboard_backend.read_snapshot()
                clipboard_backend.write_unicode_text(entry.previous_text)
            finally:
                clipboard_backend.close_clipboard()
            if input_backend is not None:
                input_backend.send_hotkey(("ctrl", "v"))
            with self._lock:
                self._restorations_count += 1
            return {"ok": True, "entryId": entry.entry_id, "kind": entry.kind, "methodUsed": "clipboard", "message": "Pehle jaisa wapas kar diya."}
        finally:
            if orig is not None:
                if restore_clipboard_fn is not None:
                    restore_clipboard_fn(orig)
                else:
                    try:
                        if clipboard_backend.open_clipboard():
                            try:
                                clipboard_backend.restore_snapshot(orig)
                            finally:
                                clipboard_backend.close_clipboard()
                    except Exception:
                        pass


def build_wave3_hud_hint(hud_context: Dict[str, Any], event_kind: str, detail: str = "") -> str:
    """Warm respectful Aap/Apni Wave 3 HUD copy (hurt normalized 0.0..1.0, >0.25 -> quiet/brief)."""
    user_label = str(hud_context.get("user_label") or "Dost").strip() or "Dost"
    lang = str(hud_context.get("active_language") or "HINGLISH").upper()
    hurt = normalize_hurt_score(hud_context.get("hurt_normalized", hud_context.get("hurt_score", 0.0)))
    quiet = bool(hud_context.get("quiet_mode", False)) or hurt > 0.25 or bool(hud_context.get("empathy_lock", False))
    is_bengali = "BENG" in lang or "BANG" in lang
    if event_kind == "approval_needed":
        if quiet:
            return f"Aapki confirmation chahiye: {detail}" if not is_bengali else f"Apnar onumoti lagbe: {detail}"
        return f"{user_label}, is action ke liye aapki permission chahiye: {detail}" if not is_bengali else f"{user_label}, ei action er jonne apnar onumoti lagbe: {detail}"
    if event_kind == "chain_done":
        if quiet:
            return "Sab steps ho gaye." if not is_bengali else "Sob step hoye geche."
        return f"Ho gaya {user_label}, saare steps complete hain." if not is_bengali else f"Hoye geche {user_label}, sob step complete."
    if event_kind == "chain_blocked":
        return detail or ("Suraksha ke liye rok diya." if not is_bengali else "Niroppotar jonne thamiyechi.")
    return detail or "Ready."
