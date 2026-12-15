"""
JARVIS V6.5 Pillar 4 — Inline Chat PNG Preview Renderer (`preview_renderer.py`).

Generates crisp, compact 16:9 PNG preview cards (`640x360`) for PowerPoint slides
and Excel workbooks using `Pillow` so Android Chat renders swipeable inline previews
directly over the E2EE WSS tunnel for instant Hinglish/Banglish/English voice edits.
"""

from __future__ import annotations

import base64
import io
from pathlib import Path
from typing import Any, Dict, List, Optional

from PIL import Image, ImageDraw, ImageFont  # type: ignore

from .pptx_engine import resolve_theme


def _render_single_slide_png_bytes(
    slide_spec: Dict[str, Any],
    theme_key: str,
    slide_number: int,
    total_slides: int,
    version: int,
    width: int = 640,
    height: int = 360,
) -> bytes:
    palette = resolve_theme(theme_key)
    img = Image.new("RGB", (width, height), color=palette.bg)
    draw = ImageDraw.Draw(img)
    font_default = ImageFont.load_default()

    # Top accent bar
    draw.rectangle([0, 0, width, 10], fill=palette.primary)

    # Header title
    title = str(slide_spec.get("title") or f"Slide {slide_number}").strip()[:56]
    subtitle = str(slide_spec.get("subtitle") or "").strip()[:76]
    layout = str(slide_spec.get("layout") or "key_takeaways").replace("_", " ").title()

    draw.text((28, 24), title, fill=palette.ink, font=font_default)
    if subtitle:
        draw.text((28, 44), subtitle, fill=palette.ink_muted, font=font_default)

    # Theme & slide pill top-right
    pill_text = f"v{version} · {slide_number}/{total_slides}"
    draw.rounded_rectangle([width - 116, 20, width - 24, 42], radius=8, fill=palette.accent)
    draw.text((width - 104, 26), pill_text, fill=(255, 255, 255), font=font_default)

    # Content preview card
    draw.rounded_rectangle([28, 72, width - 28, height - 38], radius=14, fill=palette.card_bg, outline=palette.border)

    y = 92
    draw.text((44, y), f"Layout: {layout}", fill=palette.primary, font=font_default)
    y += 24

    bullets = list(slide_spec.get("bullets") or [])
    metrics = list(slide_spec.get("metrics") or [])
    if metrics:
        for m in metrics[:4]:
            line = f"• {m.get('label', 'KPI')}: {m.get('value', '--')} ({m.get('delta', '')})"
            draw.text((44, y), line[:74], fill=palette.ink, font=font_default)
            y += 22
    elif bullets:
        for b in bullets[:7]:
            draw.text((44, y), f"• {str(b)[:72]}", fill=palette.ink, font=font_default)
            y += 22
    elif slide_spec.get("chart_type"):
        # Simple schematic bar preview
        chart_type = str(slide_spec.get("chart_type")).upper()
        draw.text((44, y), f"Native Editable {chart_type} Chart", fill=palette.ink, font=font_default)
        y += 28
        bars = [70, 110, 145, 190]
        for idx, bh in enumerate(bars):
            bx = 70 + idx * 120
            col = palette.primary if idx % 2 == 0 else palette.accent
            draw.rounded_rectangle([bx, height - 60 - (bh // 2), bx + 64, height - 60], radius=6, fill=col)
    else:
        draw.text((44, y), "Structured Executive Content Ready", fill=palette.ink_muted, font=font_default)

    # Footer
    draw.text((28, height - 24), f"JARVIS Executive Studio · {palette.display_name}", fill=palette.ink_muted, font=font_default)

    buf = io.BytesIO()
    img.save(buf, format="PNG", optimize=True)
    return buf.getvalue()


def render_deck_previews(
    slides: List[Dict[str, Any]],
    theme_key: str,
    version: int = 1,
    output_dir: Optional[Path] = None,
    deck_id: str = "deck",
    max_slides: int = 8,
) -> List[Dict[str, Any]]:
    """Renders PNG preview cards for up to `max_slides` slides and returns base64 payloads."""
    previews: List[Dict[str, Any]] = []
    subset = slides[:max_slides]
    total = len(slides)
    for idx, slide in enumerate(subset, start=1):
        png_bytes = _render_single_slide_png_bytes(
            slide_spec=slide,
            theme_key=theme_key,
            slide_number=idx,
            total_slides=total,
            version=version,
        )
        saved_path = ""
        if output_dir is not None:
            out_dir = Path(output_dir).resolve()
            out_dir.mkdir(parents=True, exist_ok=True)
            fp = out_dir / f"{deck_id}_v{version}_slide_{idx:02d}.png"
            fp.write_bytes(png_bytes)
            saved_path = str(fp)
        previews.append(
            {
                "slide_index": idx,
                "title": str(slide.get("title") or f"Slide {idx}"),
                "png_base64": base64.b64encode(png_bytes).decode("ascii"),
                "png_bytes_len": len(png_bytes),
                "preview_path": saved_path,
            }
        )
    return previews


def render_workbook_preview(
    title: str,
    headers: List[str],
    row_count: int,
    live_formulas_count: int,
    output_dir: Optional[Path] = None,
    workbook_id: str = "workbook",
) -> Dict[str, Any]:
    """Renders a crisp PNG summary card for an Excel workbook."""
    slide_like = {
        "layout": "styled_table",
        "title": title,
        "subtitle": f"{row_count} data rows · {live_formulas_count} live Excel formulas",
        "bullets": [
            f"Columns: {', '.join(str(h) for h in headers[:6])}",
            "100% live =SUM / =AVERAGE / =IF formulas (zero hardcoded totals)",
            "Frozen header row, zebra striping, conditional color scale & native chart",
        ],
    }
    png_bytes = _render_single_slide_png_bytes(
        slide_spec=slide_like,
        theme_key="terracotta_clay",
        slide_number=1,
        total_slides=1,
        version=1,
    )
    saved_path = ""
    if output_dir is not None:
        out_dir = Path(output_dir).resolve()
        out_dir.mkdir(parents=True, exist_ok=True)
        fp = out_dir / f"{workbook_id}_preview.png"
        fp.write_bytes(png_bytes)
        saved_path = str(fp)
    return {
        "title": title,
        "png_base64": base64.b64encode(png_bytes).decode("ascii"),
        "png_bytes_len": len(png_bytes),
        "preview_path": saved_path,
    }
