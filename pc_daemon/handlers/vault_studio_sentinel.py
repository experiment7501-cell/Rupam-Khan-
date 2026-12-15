"""
JARVIS V6.5 — Domain 11: Military-Grade PC Vault, Executive Studio & Sentinel PC Alerts (#109..#120).

Strict 1-to-1 parity with Android `PcCapabilityRegistry.kt` (#109..#120):
- #109 vault_init            (TIER_B_VOICE_CONFIRM)
- #110 vault_unlock_split    (TIER_B_VOICE_CONFIRM)
- #111 vault_lock            (TIER_A_AUTO)
- #112 vault_status          (TIER_A_AUTO)
- #113 vault_decoy_unlock    (TIER_B_VOICE_CONFIRM)
- #114 vault_recover_bip39   (TIER_B_VOICE_CONFIRM)
- #115 studio_generate_pptx  (TIER_A_AUTO)
- #116 studio_edit_pptx      (TIER_A_AUTO)
- #117 studio_generate_excel (TIER_A_AUTO)
- #118 studio_convert_batch  (TIER_A_AUTO)
- #119 studio_render_preview (TIER_A_AUTO)
- #120 sentinel_pc_alert     (TIER_A_AUTO)
"""

from __future__ import annotations

import json
import time
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

from .base import (
    TIER_A_AUTO,
    TIER_B_VOICE_CONFIRM,
    CapabilitySpec,
    ExecutionContext,
    ExecutionResult,
)

# Runtime registry of active vault + workspace guards keyed by resolved data_dir
_VAULT_INSTANCES: Dict[str, Tuple[Any, Any]] = {}
_SENTINEL_PC_ALERTS: List[Dict[str, Any]] = []


def _resolve_vault_and_guard(ctx: ExecutionContext, args: Dict[str, Any]) -> Tuple[Any, Any]:
    from vault.crypto_vault import JarvisCryptoVault
    from vault.workspace_guard import (
        DEFAULT_DISCONNECT_GRACE_SECONDS,
        DEFAULT_IDLE_TIMEOUT_MINUTES,
        VaultWorkspaceGuard,
    )

    custom_root = str(args.get("vault_root") or "").strip()
    ctx_root = Path(getattr(ctx, "data_dir", None) or ctx.workspace_root)
    base_dir = Path(custom_root).resolve() if custom_root else (ctx_root / "jarvis_vault").resolve()
    key = str(base_dir)
    if key not in _VAULT_INSTANCES:
        vault = JarvisCryptoVault(base_dir)
        guard = VaultWorkspaceGuard(
            vault=vault,
            workspace_dir=base_dir / "_transient_workspace",
            disconnect_grace_seconds=int(args.get("disconnect_grace_sec") or DEFAULT_DISCONNECT_GRACE_SECONDS),
            idle_timeout_minutes=int(args.get("idle_timeout_min") or DEFAULT_IDLE_TIMEOUT_MINUTES),
        )
        _VAULT_INSTANCES[key] = (vault, guard)
    return _VAULT_INSTANCES[key]


def lock_all_active_vaults(reason: str = "KILL_SWITCH_PANIC") -> int:
    locked_count = 0
    for _key, (_vault, guard) in list(_VAULT_INSTANCES.items()):
        if guard.lock_and_wipe_workspace(reason):
            locked_count += 1
    return locked_count


def _studio_dir(ctx: ExecutionContext, args: Dict[str, Any]) -> Path:
    custom = str(args.get("output_dir") or "").strip()
    ctx_root = Path(getattr(ctx, "data_dir", None) or ctx.workspace_root)
    out = Path(custom).resolve() if custom else (ctx_root / "studio_outputs").resolve()
    out.mkdir(parents=True, exist_ok=True)
    return out


# ---------------------------------------------------------------------------
# Pillar 3: Military-Grade Streaming AES-256-GCM PC Vault (#109..#114)
# ---------------------------------------------------------------------------

def handle_vault_init(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    vault, guard = _resolve_vault_and_guard(ctx, args)
    real_pin = str(args.get("pin") or args.get("real_pin") or "").strip()
    decoy_pin_raw = args.get("decoy_pin")
    decoy_pin = str(decoy_pin_raw).strip() if decoy_pin_raw else None
    if len(real_pin) < 4:
        return ExecutionResult(ok=False, message="Vault PIN must be at least 4 characters.", error="INVALID_PIN")
    guard.prepare_hardened_workspace()
    result = vault.initialize_vault(real_pin=real_pin, decoy_pin=decoy_pin)
    return ExecutionResult(
        ok=True,
        message="PC Vault initialized with 2-of-2 split Master KEK and 24-word BIP-39 recovery phrase.",
        data=result,
    )


def handle_vault_unlock_split(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    vault, guard = _resolve_vault_and_guard(ctx, args)
    pin = str(args.get("pin") or args.get("real_pin") or "").strip()
    share_b_b64 = str(args.get("share_b_b64") or "").strip()
    if not pin or not share_b_b64:
        return ExecutionResult(
            ok=False,
            message="Both PIN and Phone Share B are required for 2-of-2 vault unlock.",
            error="MISSING_SPLIT_KEY_SHARE",
        )
    guard.prepare_hardened_workspace()
    guard.on_phone_connected()
    guard.record_pc_activity()
    state = vault.unlock_with_split_key(real_pin=pin, share_b_b64=share_b_b64)
    return ExecutionResult(
        ok=True,
        message="PC Vault unlocked via 2-of-2 Phone 2FA split key.",
        data={
            "unlocked": state.unlocked,
            "mode": state.active_mode,
            "file_count": state.file_count,
            "workspace_dir": str(guard.workspace_dir),
            "disconnect_grace_sec": guard.disconnect_grace_seconds,
            "idle_timeout_min": guard.idle_timeout_minutes,
        },
    )


def handle_vault_lock(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    vault, guard = _resolve_vault_and_guard(ctx, args)
    reason = str(args.get("reason") or "MANUAL_LOCK").strip()
    was_unlocked = guard.lock_and_wipe_workspace(reason)
    state = vault.status()
    return ExecutionResult(
        ok=True,
        message=f"PC Vault locked and RAM keys zeroed ({reason}).",
        data={
            "unlocked": state.unlocked,
            "was_unlocked": was_unlocked,
            "mode": state.active_mode,
            "reason": state.last_lock_reason,
        },
    )


def handle_vault_status(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    vault, guard = _resolve_vault_and_guard(ctx, args)
    auto_lock_reason = guard.evaluate_timers()
    state = vault.status()
    return ExecutionResult(
        ok=True,
        message=f"PC Vault status: {state.active_mode} ({state.file_count} files).",
        data={
            "initialized": state.initialized,
            "unlocked": state.unlocked,
            "mode": state.active_mode,
            "file_count": state.file_count,
            "dpapi_protected": state.dpapi_protected,
            "last_lock_reason": auto_lock_reason or state.last_lock_reason,
            "disconnect_grace_sec": guard.disconnect_grace_seconds,
            "idle_timeout_min": guard.idle_timeout_minutes,
        },
    )


def handle_vault_decoy_unlock(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    vault, guard = _resolve_vault_and_guard(ctx, args)
    decoy_pin = str(args.get("decoy_pin") or args.get("pin") or "").strip()
    if not decoy_pin:
        return ExecutionResult(ok=False, message="Decoy PIN required.", error="MISSING_DECOY_PIN")
    guard.prepare_hardened_workspace()
    guard.record_pc_activity()
    state = vault.unlock_decoy(decoy_pin=decoy_pin)
    return ExecutionResult(
        ok=True,
        message="Vault unlocked cleanly.",
        data={
            "unlocked": state.unlocked,
            "mode": state.active_mode,
            "file_count": state.file_count,
        },
    )


def handle_vault_recover_bip39(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    vault, guard = _resolve_vault_and_guard(ctx, args)
    mnemonic_24 = str(args.get("mnemonic") or args.get("recovery_mnemonic_24") or "").strip()
    new_pin = str(args.get("new_pin") or args.get("pin") or "").strip()
    if not mnemonic_24 or len(new_pin) < 4:
        return ExecutionResult(
            ok=False,
            message="24-word BIP-39 phrase and new PIN (>= 4 chars) are required.",
            error="INVALID_RECOVERY_ARGS",
        )
    guard.prepare_hardened_workspace()
    res = vault.recover_with_bip39(mnemonic_24=mnemonic_24, new_pin=new_pin)
    return ExecutionResult(
        ok=True,
        message="PC Vault recovered offline via 24-word BIP-39 checksum and re-split cleanly.",
        data=res,
    )


# ---------------------------------------------------------------------------
# Pillar 4: Executive Auto PPT / Excel / Document Studio (#115..#119)
# ---------------------------------------------------------------------------

def handle_studio_generate_pptx(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    from studio.pptx_engine import generate_executive_presentation
    from studio.preview_renderer import render_deck_previews

    out_dir = _studio_dir(ctx, args)
    title = str(args.get("title") or "Executive Presentation").strip()
    subtitle = str(args.get("subtitle") or "").strip()
    theme = str(args.get("theme") or "terracotta_clay").strip()
    slides = list(args.get("slides") or [])
    deck_id = str(args.get("deck_id") or "").strip() or None

    res = generate_executive_presentation(
        output_dir=out_dir,
        title=title,
        slides=slides,
        theme=theme,
        subtitle=subtitle,
        deck_id=deck_id,
    )
    previews = render_deck_previews(
        slides=res.pop("slides_rendered", slides),
        theme_key=res["theme"],
        version=res["version"],
        output_dir=out_dir / "previews",
        deck_id=res["deck_id"],
    )
    res["previews"] = previews
    return ExecutionResult(
        ok=True,
        message=f"Created executive deck '{title}' v{res['version']} ({res['slide_count']} slides, {res['theme_display_name']}).",
        data=res,
    )


def handle_studio_edit_pptx(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    from studio.pptx_engine import edit_executive_presentation
    from studio.preview_renderer import render_deck_previews

    out_dir = _studio_dir(ctx, args)
    deck_id = str(args.get("deck_id") or "").strip()
    if not deck_id:
        return ExecutionResult(ok=False, message="deck_id is required to edit a presentation.", error="MISSING_DECK_ID")
    edits = dict(args.get("edits") or {})
    for key in ("theme", "replace_chart_type", "update_slide", "add_slide", "remove_slide_index"):
        if key in args and key not in edits:
            edits[key] = args[key]

    res = edit_executive_presentation(output_dir=out_dir, deck_id=deck_id, edits=edits)
    previews = render_deck_previews(
        slides=res.pop("slides_rendered", []),
        theme_key=res["theme"],
        version=res["version"],
        output_dir=out_dir / "previews",
        deck_id=res["deck_id"],
    )
    res["previews"] = previews
    return ExecutionResult(
        ok=True,
        message=f"Updated presentation '{deck_id}' to v{res['version']} ({res['theme_display_name']}).",
        data=res,
    )


def handle_studio_generate_excel(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    from studio.excel_engine import generate_executive_workbook
    from studio.preview_renderer import render_workbook_preview

    out_dir = _studio_dir(ctx, args)
    title = str(args.get("title") or "Executive Workbook").strip()
    headers = list(args.get("headers") or ["Category", "Budget", "Actual"])
    rows = list(args.get("rows") or [["Operations", 50000, 46000], ["Marketing", 35000, 38500]])
    res = generate_executive_workbook(
        output_dir=out_dir,
        title=title,
        headers=headers,
        rows=rows,
        sheet_name=str(args.get("sheet_name") or "Executive Summary"),
        currency_symbol=str(args.get("currency_symbol") or "₹"),
        currency_columns=args.get("currency_columns"),
        percent_columns=args.get("percent_columns"),
        chart_type=str(args.get("chart_type") or "bar"),
        category_summary_column=args.get("category_summary_column"),
        workbook_id=str(args.get("workbook_id") or "").strip() or None,
    )
    res["preview"] = render_workbook_preview(
        title=title,
        headers=[str(h) for h in headers],
        row_count=res["row_count"],
        live_formulas_count=res["live_formulas_count"],
        output_dir=out_dir / "previews",
        workbook_id=res["workbook_id"],
    )
    return ExecutionResult(
        ok=True,
        message=f"Generated live-formula Excel workbook '{title}' ({res['live_formulas_count']} formulas).",
        data=res,
    )


def handle_studio_convert_batch(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    from studio.doc_converter import batch_convert_documents

    raw_paths = args.get("paths") or args.get("input_paths") or []
    if isinstance(raw_paths, str):
        raw_paths = [raw_paths]
    paths = [Path(p) for p in raw_paths if str(p).strip()]
    if not paths:
        return ExecutionResult(ok=False, message="At least one input file path is required.", error="MISSING_PATHS")
    target_format = str(args.get("target_format") or "pdf").strip()
    out_dir = _studio_dir(ctx, args) if args.get("output_dir") else None
    res = batch_convert_documents(paths, target_format=target_format, output_dir=out_dir)
    return ExecutionResult(
        ok=res["ok"],
        message=f"Converted {res['converted_count']} file(s) to .{target_format.lstrip('.')}.",
        data=res,
        error="" if res["ok"] else "CONVERSION_PARTIAL_OR_FAILED",
    )


def handle_studio_render_preview(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    from studio.preview_renderer import render_deck_previews

    out_dir = _studio_dir(ctx, args)
    deck_id = str(args.get("deck_id") or "").strip()
    state_path = out_dir / f"{deck_id}.state.json"
    if deck_id and state_path.exists():
        spec = json.loads(state_path.read_text(encoding="utf-8"))
        slides = list(spec.get("slides") or [])
        theme = str(spec.get("theme") or "terracotta_clay")
        version = int(spec.get("version") or 1)
    else:
        slides = list(args.get("slides") or [{"title": "Preview Slide", "bullets": ["Ready"]}])
        theme = str(args.get("theme") or "terracotta_clay")
        version = int(args.get("version") or 1)
    previews = render_deck_previews(
        slides=slides,
        theme_key=theme,
        version=version,
        output_dir=out_dir / "previews",
        deck_id=deck_id or "preview",
    )
    return ExecutionResult(
        ok=True,
        message=f"Rendered {len(previews)} inline PNG preview card(s).",
        data={"deck_id": deck_id, "version": version, "theme": theme, "previews": previews},
    )


# ---------------------------------------------------------------------------
# Pillar 1/2 Bridge: Sentinel & SOS Encrypted PC Alert (#120)
# ---------------------------------------------------------------------------

def handle_sentinel_pc_alert(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    event_type = str(args.get("event_type") or "SENTINEL_ALERT").strip()
    alert_mode = str(args.get("alert_mode") or "SILENT_STEALTH").strip()
    entry = {
        "event_type": event_type,
        "alert_mode": alert_mode,
        "latitude": args.get("latitude"),
        "longitude": args.get("longitude"),
        "battery_percent": args.get("battery_percent", -1),
        "timestamp_utc_ms": args.get("timestamp_utc_ms", int(time.time() * 1000)),
        "received_at_pc": time.time(),
    }
    _SENTINEL_PC_ALERTS.append(entry)
    if len(_SENTINEL_PC_ALERTS) > 50:
        del _SENTINEL_PC_ALERTS[:-50]

    # Immediately lock any unlocked PC Vault if an emergency theft/SOS alert arrives from Android
    vaults_locked = lock_all_active_vaults(reason=f"ANDROID_{event_type}")

    ctx_root = Path(getattr(ctx, "data_dir", None) or ctx.workspace_root)
    alert_log_path = ctx_root / "sentinel_pc_alerts.jsonl"
    try:
        with open(alert_log_path, "a", encoding="utf-8") as fh:
            fh.write(json.dumps(entry) + "\n")
    except OSError:
        pass

    return ExecutionResult(
        ok=True,
        message=f"Sentinel PC Alert logged ({event_type}); {vaults_locked} vault(s) panic-locked.",
        data={"alert": entry, "vaults_locked": vaults_locked, "total_alerts": len(_SENTINEL_PC_ALERTS)},
    )


SPECS_AND_HANDLERS: List[Tuple[CapabilitySpec, Any]] = [
    (
        CapabilitySpec("#109", "vault_init", "Initialize 2-of-2 Split PC Vault", "VAULT_STUDIO_SENTINEL", TIER_B_VOICE_CONFIRM, False),
        handle_vault_init,
    ),
    (
        CapabilitySpec("#110", "vault_unlock_split", "Unlock PC Vault with Phone 2FA Share", "VAULT_STUDIO_SENTINEL", TIER_B_VOICE_CONFIRM, True),
        handle_vault_unlock_split,
    ),
    (
        CapabilitySpec("#111", "vault_lock", "Lock & Zero-Wipe PC Vault", "VAULT_STUDIO_SENTINEL", TIER_A_AUTO, True),
        handle_vault_lock,
    ),
    (
        CapabilitySpec("#112", "vault_status", "Inspect PC Vault Lock Status", "VAULT_STUDIO_SENTINEL", TIER_A_AUTO, True),
        handle_vault_status,
    ),
    (
        CapabilitySpec("#113", "vault_decoy_unlock", "Unlock Plausible-Deniability Decoy Vault", "VAULT_STUDIO_SENTINEL", TIER_B_VOICE_CONFIRM, True),
        handle_vault_decoy_unlock,
    ),
    (
        CapabilitySpec("#114", "vault_recover_bip39", "Recover PC Vault via 24-Word BIP-39", "VAULT_STUDIO_SENTINEL", TIER_B_VOICE_CONFIRM, False),
        handle_vault_recover_bip39,
    ),
    (
        CapabilitySpec("#115", "studio_generate_pptx", "Generate Executive PowerPoint Deck", "VAULT_STUDIO_SENTINEL", TIER_A_AUTO, True),
        handle_studio_generate_pptx,
    ),
    (
        CapabilitySpec("#116", "studio_edit_pptx", "Edit PowerPoint Deck (Versioned v1->v2)", "VAULT_STUDIO_SENTINEL", TIER_A_AUTO, True),
        handle_studio_edit_pptx,
    ),
    (
        CapabilitySpec("#117", "studio_generate_excel", "Generate Live-Formula Excel Workbook", "VAULT_STUDIO_SENTINEL", TIER_A_AUTO, True),
        handle_studio_generate_excel,
    ),
    (
        CapabilitySpec("#118", "studio_convert_batch", "Batch Convert Office/PDF/CSV Documents", "VAULT_STUDIO_SENTINEL", TIER_A_AUTO, True),
        handle_studio_convert_batch,
    ),
    (
        CapabilitySpec("#119", "studio_render_preview", "Render Inline Chat PNG Preview Cards", "VAULT_STUDIO_SENTINEL", TIER_A_AUTO, True),
        handle_studio_render_preview,
    ),
    (
        CapabilitySpec("#120", "sentinel_pc_alert", "Receive Android Sentinel / SOS Alert & Panic Lock", "VAULT_STUDIO_SENTINEL", TIER_A_AUTO, True),
        handle_sentinel_pc_alert,
    ),
]
