"""
JARVIS V7 — Domain 11: Executive Studio (#115..#119).

Strict 1-to-1 parity with Android `PcCapabilityRegistry.kt` (#115..#119):
- #115 studio_generate_pptx  (TIER_A_AUTO)
- #116 studio_edit_pptx      (TIER_A_AUTO)
- #117 studio_generate_excel (TIER_A_AUTO)
- #118 studio_convert_batch  (TIER_A_AUTO)
- #119 studio_render_preview (TIER_A_AUTO)
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any, Dict, List, Tuple

from .base import (
    TIER_A_AUTO,
    CapabilitySpec,
    ExecutionContext,
    ExecutionResult,
)


def _studio_dir(ctx: ExecutionContext, args: Dict[str, Any]) -> Path:
    custom = str(args.get("output_dir") or "").strip()
    ctx_root = Path(getattr(ctx, "data_dir", None) or ctx.workspace_root)
    out = Path(custom).resolve() if custom else (ctx_root / "studio_outputs").resolve()
    out.mkdir(parents=True, exist_ok=True)
    return out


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


SPECS_AND_HANDLERS: List[Tuple[CapabilitySpec, Any]] = [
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
]
