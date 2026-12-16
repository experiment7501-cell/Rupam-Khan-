"""
JARVIS V7 — Unified 113-Capability Handler Registry Aggregator (#001..#108 + Executive Studio #115..#119).

Guarantees 1-to-1 parity with Android `PcCapabilityRegistry.kt`:
- Exactly 113 unique capability IDs (`#001..#108`, `#115..#119`)
- Exactly 113 unique codeNames across all 11 domains
- Zero stubs, zero placeholders, fail-closed Tier-C enforcement, and kill-switch arming wrapper.
"""

from __future__ import annotations

from typing import Any, Callable, Dict, List, Optional, Tuple

from . import (
    app_lifecycle,
    browser_research,
    code_ide_git,
    communication_mail,
    filesystem_archive,
    hybrid_uia_vision,
    media_audio_display,
    productivity_office,
    system_health_power,
    vault_studio_sentinel,
    window_desktop,
)
from .base import (
    TIER_A_AUTO,
    TIER_B_VOICE_CONFIRM,
    TIER_C_BLOCK,
    TIER_C_BLOCKED_IDS,
    CapabilitySpec,
    ExecutionContext,
    ExecutionResult,
    block_tier_c,
)

HandlerFn = Callable[[ExecutionContext, Dict[str, Any]], ExecutionResult]

_ALL_MODULES = (
    window_desktop,
    app_lifecycle,
    filesystem_archive,
    browser_research,
    code_ide_git,
    communication_mail,
    media_audio_display,
    productivity_office,
    system_health_power,
    hybrid_uia_vision,
    vault_studio_sentinel,
)

CAPABILITY_SPECS: List[CapabilitySpec] = []
SPECS_BY_ID: Dict[str, CapabilitySpec] = {}
SPECS_BY_CODE: Dict[str, CapabilitySpec] = {}
HANDLERS_BY_ID: Dict[str, HandlerFn] = {}
HANDLERS_BY_CODE: Dict[str, HandlerFn] = {}

for _mod in _ALL_MODULES:
    for _spec, _fn in _mod.SPECS_AND_HANDLERS:
        if _spec.id in SPECS_BY_ID:
            raise RuntimeError(f"Duplicate capability ID: {_spec.id}")
        if _spec.code_name in SPECS_BY_CODE:
            raise RuntimeError(f"Duplicate capability code_name: {_spec.code_name}")
        CAPABILITY_SPECS.append(_spec)
        SPECS_BY_ID[_spec.id] = _spec
        SPECS_BY_CODE[_spec.code_name] = _spec
        HANDLERS_BY_ID[_spec.id] = _fn
        HANDLERS_BY_CODE[_spec.code_name] = _fn

if len(CAPABILITY_SPECS) != 113:
    raise RuntimeError(f"Expected exactly 113 capabilities, found {len(CAPABILITY_SPECS)}")


def resolve_capability(id_or_code: str) -> Optional[Tuple[CapabilitySpec, HandlerFn]]:
    key = (id_or_code or "").strip()
    if key in SPECS_BY_ID:
        return SPECS_BY_ID[key], HANDLERS_BY_ID[key]
    norm = key.lower().removeprefix("pc_")
    if norm in SPECS_BY_CODE:
        return SPECS_BY_CODE[norm], HANDLERS_BY_CODE[norm]
    return None


def dispatch_capability(
    ctx: ExecutionContext,
    capability_id_or_code: str,
    arguments: Optional[Dict[str, Any]] = None,
) -> ExecutionResult:
    """
    Executes a single capability with:
    1. Cooldown shield & abort check (except #108 emergency kill itself)
    2. Immutable Tier-C hard block check
    3. Automatic Kill-Switch active-action arming & release
    """
    resolved = resolve_capability(capability_id_or_code)
    if resolved is None:
        return ExecutionResult(
            ok=False,
            message=f"Unknown PC capability '{capability_id_or_code}'.",
            error="CAPABILITY_NOT_FOUND",
        )
    spec, handler = resolved

    if spec.risk_tier == TIER_C_BLOCK or spec.id in TIER_C_BLOCKED_IDS:
        return block_tier_c(spec)

    ks = ctx.kill_switch
    if spec.id != "#108" and ks is not None:
        if ks.is_in_cooldown() or ks.is_aborted():
            return ExecutionResult(
                ok=False,
                message="PC Kill-Switch cooldown shield active — refusing queued automation command.",
                error="KILL_SWITCH_COOLDOWN_ACTIVE",
                killed_by_user=True,
            )

    mouse_active = spec.code_name in ("vision_locate_and_click",)
    if ks is not None and spec.id != "#108":
        ks.begin_automation_action(mouse_active=mouse_active)

    try:
        result = handler(ctx, dict(arguments or {}))
        if ks is not None and spec.id != "#108" and ks.is_aborted():
            return ExecutionResult(
                ok=False,
                message="Automation aborted immediately by physical PC Kill-Switch.",
                error="ABORTED_BY_KILL_SWITCH",
                killed_by_user=True,
            )
        return result
    except PermissionError as exc:
        return ExecutionResult(
            ok=False,
            message=str(exc),
            error="PERMISSION_DENIED",
            blocked_by_safety=True,
        )
    except Exception as exc:
        return ExecutionResult(
            ok=False,
            message=f"Capability {spec.id} ({spec.code_name}) failed: {exc}",
            error="EXECUTION_ERROR",
        )
    finally:
        if ks is not None and spec.id != "#108":
            ks.end_automation_action(mouse_active=mouse_active)


__all__ = [
    "CAPABILITY_SPECS",
    "SPECS_BY_ID",
    "SPECS_BY_CODE",
    "HANDLERS_BY_ID",
    "HANDLERS_BY_CODE",
    "TIER_A_AUTO",
    "TIER_B_VOICE_CONFIRM",
    "TIER_C_BLOCK",
    "CapabilitySpec",
    "ExecutionContext",
    "ExecutionResult",
    "resolve_capability",
    "dispatch_capability",
]
