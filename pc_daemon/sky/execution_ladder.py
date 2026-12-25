"""
Wave 5B-1 — 4-Tier Universal Execution Ladder, Stuck-Loop Auto-Escalation & Centralized
Risk/Disambiguation Safety Gate (`execution_ladder.py`).

Execution Ladder (general-purpose, zero hardcoded app/site scripts):
- Tier 0: Direct Native OS/CLI/API/Filesystem/Download Inspector (<50ms, CREATE_NO_WINDOW).
- Tier 1: Declarative Windows UIA + Chrome 136+/144+ CDP DOM/AXTree.
- Tier 2: Fast Local Offline WinRT OCR with word/line bounding boxes.
- Tier 3: Vision Set-of-Mark (SoM) Fallback (multi-monitor virtual coordinates).

Stuck-Loop Auto-Escalation:
- Captures lightweight pre-vs-post state fingerprints.
- Zero expected state change or repeated error signatures automatically escalate tier
  (`Tier 0 -> Tier 1 -> Tier 2 -> Tier 3 -> NEEDS_USER_ACTION`).
- Immediate stop (never spins!) on `WINDOW_HUNG`, `UIPI_ELEVATED_TARGET`,
  `DESKTOP_LOCKED_OR_UAC`, CAPTCHA/OTP/login prompts, or irreversible safety pauses.
"""

from __future__ import annotations

from dataclasses import dataclass, field
import hashlib
import re
from typing import Any, Callable, Dict, List, Optional, Sequence, Tuple

TIER_0_NATIVE = "TIER_0_NATIVE"
TIER_1_UIA_CDP = "TIER_1_UIA_CDP"
TIER_2_WINRT_OCR = "TIER_2_WINRT_OCR"
TIER_3_VISION_SOM = "TIER_3_VISION_SOM"

LADDER_ORDER: Tuple[str, ...] = (
    TIER_0_NATIVE,
    TIER_1_UIA_CDP,
    TIER_2_WINRT_OCR,
    TIER_3_VISION_SOM,
)

TERMINAL_BLOCK_ERRORS = frozenset(
    {
        "WINDOW_HUNG",
        "UIPI_ELEVATED_TARGET",
        "ELEVATED_WINDOW_BLOCKED",
        "DESKTOP_LOCKED_OR_UAC",
        "SENDINPUT_BLOCKED_BY_UIPI",
        "CAPTCHA_DETECTED",
        "OTP_OR_2FA_REQUIRED",
        "LOGIN_REQUIRED",
    }
)

_DESTRUCTIVE_CMD_RE = re.compile(
    r"\b(?:rm\s+-rf|format\s+[a-z]:|diskpart|bcdedit|reg\s+delete|del\s+/f|remove-item\b.*-recurse|shred|wipefs|permanent(?:ly)?\s+delete|empty\s+recycle\s+bin)\b",
    re.IGNORECASE,
)
_PAYMENT_RE = re.compile(
    r"\b(?:pay\s+now|place\s+order|confirm\s+purchase|complete\s+payment|checkout|authorize\s+payment|wire\s+transfer|upi\s+pay|cvv|card\s+number)\b",
    re.IGNORECASE,
)
_AUTH_GATE_RE = re.compile(
    r"\b(?:captcha|recaptcha|hcaptcha|verify\s+you\s+are\s+human|enter\s+otp|one-time\s+password|2fa\s+code|two-factor|authenticator\s+code|sign\s+in\s+required|enter\s+password)\b",
    re.IGNORECASE,
)
_EXTERNAL_SEND_RE = re.compile(
    r"\b(?:send\s+email|send\s+message|publish\s+post|submit\s+application|post\s+publicly|send\s+now)\b",
    re.IGNORECASE,
)


@dataclass(frozen=True)
class SafetyGateDecision:
    allowed: bool
    status: str = "ALLOWED"  # ALLOWED | PAUSED_FOR_APPROVAL | NEEDS_USER_ACTION
    reason_code: str = ""
    question: str = ""
    candidates: Tuple[str, ...] = ()

    def to_dict(self) -> Dict[str, Any]:
        return {
            "allowed": self.allowed,
            "status": self.status,
            "reason_code": self.reason_code,
            "question": self.question,
            "candidates": list(self.candidates),
        }


def evaluate_pc_safety_gate(
    *,
    action: str,
    target_text: str = "",
    command_text: str = "",
    page_text: str = "",
    matching_targets: Sequence[str] = (),
    user_approved: bool = False,
) -> SafetyGateDecision:
    """
    Centralized PC Risk / Disambiguation / Irreversible Action Safety Gate.
    Pauses with a concise 1-line human question before irreversible, financial,
    auth/CAPTCHA/OTP, external-send, or ambiguous (2+ matching targets) actions.
    """
    combined = " ".join(filter(None, [action, target_text, command_text]))
    screen_hay = " ".join(filter(None, [target_text, page_text]))

    # 1. Auth / CAPTCHA / OTP / Login always pause for user takeover
    if _AUTH_GATE_RE.search(screen_hay) or _AUTH_GATE_RE.search(combined):
        return SafetyGateDecision(
            allowed=False,
            status="NEEDS_USER_ACTION",
            reason_code="OTP_OR_CAPTCHA_OR_LOGIN",
            question="Screen par login/OTP/CAPTCHA dikh raha hai — please ise manually complete kar dijiye.",
        )

    # 2. Ambiguous targets (2+ matching windows, files, or browser buttons)
    clean_matches = [str(m).strip() for m in matching_targets if str(m).strip()]
    if len(clean_matches) >= 2 and not user_approved:
        sample = ", ".join(clean_matches[:4])
        return SafetyGateDecision(
            allowed=False,
            status="PAUSED_FOR_APPROVAL",
            reason_code="AMBIGUOUS_TARGET",
            question=f"Multiple matching options mile ({sample}) — kaunsa select karoon?",
            candidates=tuple(clean_matches[:6]),
        )

    if user_approved:
        return SafetyGateDecision(allowed=True)

    # 3. Payment / checkout / purchase
    if _PAYMENT_RE.search(combined):
        return SafetyGateDecision(
            allowed=False,
            status="PAUSED_FOR_APPROVAL",
            reason_code="PAYMENT_CONFIRMATION_REQUIRED",
            question=f"Yeh payment/purchase action hai ('{(target_text or action)[:60]}') — kya confirm karoon?",
        )

    # 4. Permanent delete / disk / registry destructive commands
    if _DESTRUCTIVE_CMD_RE.search(combined):
        return SafetyGateDecision(
            allowed=False,
            status="PAUSED_FOR_APPROVAL",
            reason_code="DESTRUCTIVE_ACTION_REQUIRED",
            question=f"Yeh irreversible delete/system action hai ('{(command_text or target_text or action)[:60]}') — pakka run karoon?",
        )

    # 5. External email / message / public post
    if _EXTERNAL_SEND_RE.search(combined):
        return SafetyGateDecision(
            allowed=False,
            status="PAUSED_FOR_APPROVAL",
            reason_code="EXTERNAL_SEND_CONFIRMATION_REQUIRED",
            question=f"External message/email send hone wala hai ('{(target_text or action)[:60]}') — bhej doon?",
        )

    return SafetyGateDecision(allowed=True)


def compute_state_fingerprint(
    *,
    hwnd: int = 0,
    window_title: str = "",
    url: str = "",
    tree_summary: str = "",
    value_state: str = "",
) -> str:
    raw = f"{int(hwnd)}|{window_title.strip()}|{url.strip()}|{tree_summary[:1000]}|{value_state[:300]}"
    return hashlib.sha256(raw.encode("utf-8", errors="replace")).hexdigest()[:16]


@dataclass(frozen=True)
class LadderAttemptRecord:
    tier: str
    ok: bool
    state_changed: bool
    error_code: str = ""
    message: str = ""


@dataclass(frozen=True)
class LadderExecutionResult:
    ok: bool
    status: str  # COMPLETED | NEEDS_USER_ACTION | PAUSED_FOR_APPROVAL | PAUSED_DESKTOP_LOCKED | FAILED
    tier_used: str
    error_code: str = ""
    message: str = ""
    data: Dict[str, Any] = field(default_factory=dict)
    attempts: Tuple[LadderAttemptRecord, ...] = ()

    def to_dict(self) -> Dict[str, Any]:
        return {
            "ok": self.ok,
            "status": self.status,
            "tier_used": self.tier_used,
            "error_code": self.error_code,
            "message": self.message,
            "data": dict(self.data),
            "attempts": [a.__dict__ for a in self.attempts],
        }


class FourTierExecutionLadder:
    """
    Executes any general-purpose PC/browser goal along `Tier 0 -> Tier 1 -> Tier 2 -> Tier 3`
    with pre/post state fingerprint verification and stuck-loop auto-escalation.
    """

    def __init__(
        self,
        *,
        state_probe: Optional[Callable[[], str]] = None,
    ) -> None:
        self._state_probe = state_probe

    def _fingerprint(self) -> str:
        if self._state_probe is None:
            return ""
        try:
            return str(self._state_probe() or "")
        except Exception:
            return ""

    def execute(
        self,
        *,
        tier_runners: Dict[str, Callable[[], Dict[str, Any]]],
        start_tier: str = TIER_0_NATIVE,
        require_state_change: bool = True,
        max_attempts_per_tier: int = 1,
    ) -> LadderExecutionResult:
        start_idx = LADDER_ORDER.index(start_tier) if start_tier in LADDER_ORDER else 0
        attempts: List[LadderAttemptRecord] = []
        last_error = "NO_TIER_SUCCEEDED"
        last_message = "All available execution tiers failed."
        seen_errors: Dict[str, int] = {}

        for tier in LADDER_ORDER[start_idx:]:
            runner = tier_runners.get(tier)
            if runner is None:
                continue
            for _ in range(max(1, int(max_attempts_per_tier))):
                pre_fp = self._fingerprint()
                try:
                    out = runner() or {}
                except Exception as exc:
                    out = {"ok": False, "error_code": f"TIER_EXC:{type(exc).__name__}", "message": str(exc)}

                err_code = str(out.get("error_code") or out.get("error") or "")
                msg = str(out.get("message") or "")
                ok = bool(out.get("ok"))

                # Immediate fail-closed halt on desktop lock, hung window, UIPI, CAPTCHA/OTP/login
                if err_code == "DESKTOP_LOCKED_OR_UAC":
                    attempts.append(LadderAttemptRecord(tier=tier, ok=False, state_changed=False, error_code=err_code, message=msg))
                    return LadderExecutionResult(
                        ok=False,
                        status="PAUSED_DESKTOP_LOCKED",
                        tier_used=tier,
                        error_code=err_code,
                        message=msg or "Desktop locked or UAC secure screen active.",
                        attempts=tuple(attempts),
                    )
                if err_code in TERMINAL_BLOCK_ERRORS:
                    attempts.append(LadderAttemptRecord(tier=tier, ok=False, state_changed=False, error_code=err_code, message=msg))
                    return LadderExecutionResult(
                        ok=False,
                        status="NEEDS_USER_ACTION",
                        tier_used=tier,
                        error_code=err_code,
                        message=msg or f"Stopped for user action ({err_code}).",
                        attempts=tuple(attempts),
                    )

                post_fp = self._fingerprint()
                if "state_changed" in out:
                    state_changed = bool(out["state_changed"])
                elif pre_fp and post_fp:
                    state_changed = pre_fp != post_fp
                else:
                    state_changed = True

                if ok and (state_changed or not require_state_change):
                    attempts.append(LadderAttemptRecord(tier=tier, ok=True, state_changed=state_changed, message=msg))
                    return LadderExecutionResult(
                        ok=True,
                        status="COMPLETED",
                        tier_used=tier,
                        message=msg,
                        data=dict(out.get("data") or {}),
                        attempts=tuple(attempts),
                    )

                # Zero state change or repeated error -> record & escalate tier!
                eff_err = err_code or ("NO_STATE_CHANGE" if ok and not state_changed else "STEP_FAILED")
                attempts.append(LadderAttemptRecord(tier=tier, ok=False, state_changed=state_changed, error_code=eff_err, message=msg))
                last_error = eff_err
                last_message = msg or eff_err
                seen_errors[eff_err] = seen_errors.get(eff_err, 0) + 1
                if seen_errors[eff_err] >= 2:
                    break  # Stuck-loop detected -> escalate to next tier immediately!

        return LadderExecutionResult(
            ok=False,
            status="NEEDS_USER_ACTION",
            tier_used=attempts[-1].tier if attempts else start_tier,
            error_code=last_error,
            message=last_message,
            attempts=tuple(attempts),
        )
