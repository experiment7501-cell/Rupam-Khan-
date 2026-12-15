"""
JARVIS V6.5 Pillar 4 — Executive Auto-Presentation Engine (`pptx_engine.py`).

Features:
- 4 curated WCAG-AA themes:
  1. `terracotta_clay` (Default — Warm Terracotta / Ivory / Deep Teal matching JARVIS)
  2. `midnight_navy`
  3. `clean_minimal`
  4. `tech_slate`
- 7 structured executive layouts:
  1. `hero_title` (Executive Title + Accent Bar + Subtitle + Metadata)
  2. `kpi_stat_cards` (3-4 rounded KPI metric cards with deltas)
  3. `two_column_comparison` (Structured side-by-side comparison columns)
  4. `milestone_timeline` (Horizontal milestone nodes + dates + descriptions)
  5. `styled_table` (Header-styled native PowerPoint table with alternating rows)
  6. `native_chart` (Native editable PowerPoint Bar / Line / Pie charts)
  7. `key_takeaways` (Numbered action cards + executive summary)
- Automatic Speaker Notes on every slide.
- Deterministic Overflow Guard: scales fonts (`18pt -> 15pt -> 13pt`) and auto-splits dense
  slides (`> 6` bullets or `> 650` chars) into continuation slides (`(cont.)`) so text never clips.
- Stateful Versioned Editing (`v1 -> v2 -> ...`) via `<deck_id>.state.json` preserving prior versions.
"""

from __future__ import annotations

import copy
import json
import re
import time
import uuid
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

from pptx import Presentation  # type: ignore
from pptx.chart.data import CategoryChartData  # type: ignore
from pptx.dml.color import RGBColor  # type: ignore
from pptx.enum.chart import XL_CHART_TYPE  # type: ignore
from pptx.enum.shapes import MSO_SHAPE  # type: ignore
from pptx.enum.text import MSO_ANCHOR, PP_ALIGN  # type: ignore
from pptx.util import Inches, Pt  # type: ignore


@dataclass(frozen=True)
class StudioThemePalette:
    key: str
    display_name: str
    bg: Tuple[int, int, int]
    card_bg: Tuple[int, int, int]
    primary: Tuple[int, int, int]
    accent: Tuple[int, int, int]
    ink: Tuple[int, int, int]
    ink_muted: Tuple[int, int, int]
    border: Tuple[int, int, int]
    font_title: str = "Calibri"
    font_body: str = "Calibri"

    def rgb(self, tup: Tuple[int, int, int]) -> RGBColor:
        return RGBColor(tup[0], tup[1], tup[2])


STUDIO_THEMES: Dict[str, StudioThemePalette] = {
    "terracotta_clay": StudioThemePalette(
        key="terracotta_clay",
        display_name="Terracotta Clay",
        bg=(250, 245, 238),       # Warm Ivory
        card_bg=(243, 234, 222),  # Soft Clay Card
        primary=(196, 90, 52),    # Warm Terracotta
        accent=(18, 107, 102),    # Deep Teal
        ink=(34, 28, 25),         # Espresso Ink (WCAG AAA)
        ink_muted=(96, 84, 76),   # Warm Slate
        border=(224, 210, 194),
    ),
    "midnight_navy": StudioThemePalette(
        key="midnight_navy",
        display_name="Midnight Navy",
        bg=(15, 23, 42),
        card_bg=(30, 41, 59),
        primary=(56, 189, 248),
        accent=(245, 158, 11),
        ink=(248, 250, 252),
        ink_muted=(186, 198, 216),
        border=(51, 65, 85),
    ),
    "clean_minimal": StudioThemePalette(
        key="clean_minimal",
        display_name="Clean Minimal",
        bg=(255, 255, 255),
        card_bg=(244, 246, 249),
        primary=(37, 99, 235),
        accent=(16, 185, 129),
        ink=(17, 24, 39),
        ink_muted=(75, 85, 99),
        border=(226, 232, 240),
    ),
    "tech_slate": StudioThemePalette(
        key="tech_slate",
        display_name="Tech Slate",
        bg=(24, 24, 27),
        card_bg=(39, 39, 42),
        primary=(168, 85, 247),
        accent=(34, 211, 238),
        ink=(244, 244, 245),
        ink_muted=(161, 161, 170),
        border=(63, 63, 70),
    ),
}

DEFAULT_THEME_KEY = "terracotta_clay"
MAX_BULLETS_PER_SLIDE = 6
MAX_CHARS_PER_SLIDE = 650


def resolve_theme(theme_name: Optional[str]) -> StudioThemePalette:
    clean = (theme_name or DEFAULT_THEME_KEY).strip().lower().replace(" ", "_").replace("-", "_")
    return STUDIO_THEMES.get(clean, STUDIO_THEMES[DEFAULT_THEME_KEY])


def _slugify(text: str) -> str:
    slug = re.sub(r"[^a-zA-Z0-9]+", "_", (text or "presentation").strip().lower()).strip("_")
    return slug[:48] or "presentation"


def _apply_overflow_guard(slides: List[Dict[str, Any]]) -> Tuple[List[Dict[str, Any]], int]:
    """
    Deterministic Overflow Guard:
    Splits any slide whose bullets exceed MAX_BULLETS_PER_SLIDE or MAX_CHARS_PER_SLIDE
    into clean continuation slides (`(cont.)`) and computes safe body font size.
    """
    normalized: List[Dict[str, Any]] = []
    splits_applied = 0

    for slide in slides:
        s = copy.deepcopy(slide)
        bullets = [str(b).strip() for b in (s.get("bullets") or []) if str(b).strip()]
        if not bullets:
            s["_body_font_pt"] = 16
            normalized.append(s)
            continue

        total_chars = sum(len(b) for b in bullets)
        if len(bullets) <= MAX_BULLETS_PER_SLIDE and total_chars <= MAX_CHARS_PER_SLIDE:
            if total_chars > 420 or len(bullets) >= 5:
                s["_body_font_pt"] = 13
            elif total_chars > 260 or len(bullets) >= 4:
                s["_body_font_pt"] = 15
            else:
                s["_body_font_pt"] = 18
            s["bullets"] = bullets
            normalized.append(s)
            continue

        # Split cleanly into chunks obeying both bullet-count and char-count ceilings
        chunks: List[List[str]] = []
        current: List[str] = []
        cur_chars = 0
        for b in bullets:
            if current and (len(current) >= MAX_BULLETS_PER_SLIDE or (cur_chars + len(b)) > MAX_CHARS_PER_SLIDE):
                chunks.append(current)
                current = [b]
                cur_chars = len(b)
            else:
                current.append(b)
                cur_chars += len(b)
        if current:
            chunks.append(current)

        base_title = str(s.get("title") or "Overview").strip()
        for idx, chunk in enumerate(chunks):
            part = copy.deepcopy(s)
            part["bullets"] = chunk
            part["title"] = base_title if idx == 0 else f"{base_title} (cont. {idx + 1})"
            chunk_chars = sum(len(x) for x in chunk)
            part["_body_font_pt"] = 13 if (chunk_chars > 380 or len(chunk) >= 5) else 15
            normalized.append(part)
        splits_applied += max(0, len(chunks) - 1)

    return normalized, splits_applied


def _set_slide_background(slide: Any, palette: StudioThemePalette) -> None:
    fill = slide.background.fill
    fill.solid()
    fill.fore_color.rgb = palette.rgb(palette.bg)


def _add_header_bar(slide: Any, title: str, subtitle: str, palette: StudioThemePalette, slide_num: int) -> None:
    # Top accent stripe
    bar = slide.shapes.add_shape(MSO_SHAPE.RECTANGLE, Inches(0), Inches(0), Inches(13.333), Inches(0.14))
    bar.fill.solid()
    bar.fill.fore_color.rgb = palette.rgb(palette.primary)
    bar.line.fill.background()

    title_box = slide.shapes.add_textbox(Inches(0.65), Inches(0.38), Inches(11.3), Inches(0.65))
    tf = title_box.text_frame
    tf.word_wrap = True
    p = tf.paragraphs[0]
    p.text = title
    p.font.name = palette.font_title
    p.font.size = Pt(28)
    p.font.bold = True
    p.font.color.rgb = palette.rgb(palette.ink)

    if subtitle:
        sub_box = slide.shapes.add_textbox(Inches(0.65), Inches(1.02), Inches(11.5), Inches(0.4))
        stf = sub_box.text_frame
        stf.word_wrap = True
        sp = stf.paragraphs[0]
        sp.text = subtitle
        sp.font.name = palette.font_body
        sp.font.size = Pt(14)
        sp.font.color.rgb = palette.rgb(palette.ink_muted)

    # Footer slide number pill
    num_box = slide.shapes.add_textbox(Inches(12.1), Inches(6.95), Inches(0.8), Inches(0.35))
    ntf = num_box.text_frame
    np = ntf.paragraphs[0]
    np.alignment = PP_ALIGN.RIGHT
    np.text = f"{slide_num:02d}"
    np.font.name = palette.font_body
    np.font.size = Pt(11)
    np.font.bold = True
    np.font.color.rgb = palette.rgb(palette.ink_muted)


def _set_speaker_notes(slide: Any, notes_text: str) -> None:
    notes = (notes_text or "").strip()
    if not notes:
        return
    notes_slide = slide.notes_slide
    notes_slide.notes_text_frame.text = notes


def _render_hero_title(slide: Any, spec: Dict[str, Any], palette: StudioThemePalette) -> None:
    # Left terracotta/primary visual accent block
    block = slide.shapes.add_shape(MSO_SHAPE.RECTANGLE, Inches(0), Inches(0), Inches(0.42), Inches(7.5))
    block.fill.solid()
    block.fill.fore_color.rgb = palette.rgb(palette.primary)
    block.line.fill.background()

    badge = slide.shapes.add_shape(MSO_SHAPE.ROUNDED_RECTANGLE, Inches(1.0), Inches(1.35), Inches(3.2), Inches(0.46))
    badge.fill.solid()
    badge.fill.fore_color.rgb = palette.rgb(palette.accent)
    badge.line.fill.background()
    btf = badge.text_frame
    bp = btf.paragraphs[0]
    bp.text = str(spec.get("kicker") or "JARVIS EXECUTIVE STUDIO").upper()
    bp.font.size = Pt(11)
    bp.font.bold = True
    bp.font.color.rgb = RGBColor(255, 255, 255)
    bp.alignment = PP_ALIGN.CENTER

    tbox = slide.shapes.add_textbox(Inches(1.0), Inches(2.05), Inches(11.2), Inches(1.9))
    ttf = tbox.text_frame
    ttf.word_wrap = True
    tp = ttf.paragraphs[0]
    tp.text = str(spec.get("title") or "Executive Deck")
    tp.font.name = palette.font_title
    tp.font.size = Pt(42)
    tp.font.bold = True
    tp.font.color.rgb = palette.rgb(palette.ink)

    sbox = slide.shapes.add_textbox(Inches(1.0), Inches(4.05), Inches(10.8), Inches(1.2))
    stf = sbox.text_frame
    stf.word_wrap = True
    sp = stf.paragraphs[0]
    sp.text = str(spec.get("subtitle") or "Prepared automatically with JARVIS Executive Studio")
    sp.font.name = palette.font_body
    sp.font.size = Pt(20)
    sp.font.color.rgb = palette.rgb(palette.ink_muted)

    meta_box = slide.shapes.add_textbox(Inches(1.0), Inches(6.2), Inches(10.8), Inches(0.5))
    mtf = meta_box.text_frame
    mp = mtf.paragraphs[0]
    mp.text = str(spec.get("footer") or f"Theme: {palette.display_name} · Confidential")
    mp.font.size = Pt(12)
    mp.font.color.rgb = palette.rgb(palette.ink_muted)


def _render_kpi_stat_cards(slide: Any, spec: Dict[str, Any], palette: StudioThemePalette, slide_num: int) -> None:
    _add_header_bar(slide, str(spec.get("title") or "Key Metrics"), str(spec.get("subtitle") or ""), palette, slide_num)
    metrics = list(spec.get("metrics") or [])[:4]
    if not metrics:
        metrics = [
            {"label": "Growth", "value": "+24%", "delta": "YoY"},
            {"label": "Efficiency", "value": "98.4%", "delta": "+3.1 pts"},
            {"label": "Active Users", "value": "142K", "delta": "+18%"},
        ]
    count = len(metrics)
    gap = 0.32
    total_w = 12.0
    card_w = (total_w - gap * (count - 1)) / count
    start_x = 0.65

    for idx, m in enumerate(metrics):
        x = start_x + idx * (card_w + gap)
        card = slide.shapes.add_shape(MSO_SHAPE.ROUNDED_RECTANGLE, Inches(x), Inches(1.75), Inches(card_w), Inches(3.25))
        card.fill.solid()
        card.fill.fore_color.rgb = palette.rgb(palette.card_bg)
        card.line.color.rgb = palette.rgb(palette.border)

        tf = card.text_frame
        tf.word_wrap = True
        tf.margin_left = Inches(0.22)
        tf.margin_right = Inches(0.22)
        tf.margin_top = Inches(0.32)

        p1 = tf.paragraphs[0]
        p1.text = str(m.get("label") or f"Metric {idx + 1}").upper()
        p1.font.size = Pt(12)
        p1.font.bold = True
        p1.font.color.rgb = palette.rgb(palette.ink_muted)

        p2 = tf.add_paragraph()
        p2.space_before = Pt(14)
        p2.text = str(m.get("value") or "--")
        p2.font.size = Pt(34)
        p2.font.bold = True
        p2.font.color.rgb = palette.rgb(palette.primary if idx % 2 == 0 else palette.accent)

        delta = str(m.get("delta") or "").strip()
        if delta:
            p3 = tf.add_paragraph()
            p3.space_before = Pt(10)
            p3.text = delta
            p3.font.size = Pt(14)
            p3.font.color.rgb = palette.rgb(palette.ink)

    bullets = list(spec.get("bullets") or [])
    if bullets:
        box = slide.shapes.add_textbox(Inches(0.65), Inches(5.3), Inches(12.0), Inches(1.5))
        btf = box.text_frame
        btf.word_wrap = True
        for i, b in enumerate(bullets[:3]):
            p = btf.paragraphs[0] if i == 0 else btf.add_paragraph()
            p.text = f"• {b}"
            p.font.size = Pt(14)
            p.font.color.rgb = palette.rgb(palette.ink)


def _render_two_column(slide: Any, spec: Dict[str, Any], palette: StudioThemePalette, slide_num: int) -> None:
    _add_header_bar(slide, str(spec.get("title") or "Comparison"), str(spec.get("subtitle") or ""), palette, slide_num)
    left_title = str(spec.get("left_title") or "Option A")
    right_title = str(spec.get("right_title") or "Option B")
    left_items = [str(x) for x in (spec.get("left_items") or spec.get("bullets") or [])]
    right_items = [str(x) for x in (spec.get("right_items") or [])]
    if not right_items and len(left_items) >= 2:
        mid = len(left_items) // 2
        right_items = left_items[mid:]
        left_items = left_items[:mid]

    font_pt = int(spec.get("_body_font_pt") or 15)
    for col_idx, (col_title, items, accent_col) in enumerate(
        [(left_title, left_items, palette.primary), (right_title, right_items, palette.accent)]
    ):
        x = 0.65 if col_idx == 0 else 6.85
        card = slide.shapes.add_shape(MSO_SHAPE.ROUNDED_RECTANGLE, Inches(x), Inches(1.6), Inches(5.85), Inches(5.15))
        card.fill.solid()
        card.fill.fore_color.rgb = palette.rgb(palette.card_bg)
        card.line.color.rgb = palette.rgb(palette.border)

        tf = card.text_frame
        tf.word_wrap = True
        tf.margin_left = Inches(0.28)
        tf.margin_right = Inches(0.28)
        tf.margin_top = Inches(0.25)

        hp = tf.paragraphs[0]
        hp.text = col_title
        hp.font.size = Pt(20)
        hp.font.bold = True
        hp.font.color.rgb = palette.rgb(accent_col)

        for item in items[:6]:
            bp = tf.add_paragraph()
            bp.space_before = Pt(8)
            bp.text = f"• {item}"
            bp.font.size = Pt(font_pt)
            bp.font.color.rgb = palette.rgb(palette.ink)


def _render_milestone_timeline(slide: Any, spec: Dict[str, Any], palette: StudioThemePalette, slide_num: int) -> None:
    _add_header_bar(slide, str(spec.get("title") or "Roadmap & Timeline"), str(spec.get("subtitle") or ""), palette, slide_num)
    milestones = list(spec.get("milestones") or [])[:5]
    if not milestones:
        milestones = [
            {"date": "Phase 1", "title": "Discovery", "detail": "Baseline audit & goals"},
            {"date": "Phase 2", "title": "Execution", "detail": "Build & validate milestones"},
            {"date": "Phase 3", "title": "Launch", "detail": "Rollout & KPI tracking"},
        ]
    # Connecting horizontal bar
    line = slide.shapes.add_shape(MSO_SHAPE.RECTANGLE, Inches(0.9), Inches(3.0), Inches(11.5), Inches(0.08))
    line.fill.solid()
    line.fill.fore_color.rgb = palette.rgb(palette.border)
    line.line.fill.background()

    count = len(milestones)
    step = 11.4 / max(1, count)
    for idx, ms in enumerate(milestones):
        cx = 0.9 + idx * step
        dot = slide.shapes.add_shape(MSO_SHAPE.OVAL, Inches(cx + step * 0.35), Inches(2.78), Inches(0.52), Inches(0.52))
        dot.fill.solid()
        dot.fill.fore_color.rgb = palette.rgb(palette.primary if idx % 2 == 0 else palette.accent)
        dot.line.fill.background()
        dtf = dot.text_frame
        dp = dtf.paragraphs[0]
        dp.alignment = PP_ALIGN.CENTER
        dp.text = str(idx + 1)
        dp.font.bold = True
        dp.font.size = Pt(13)
        dp.font.color.rgb = RGBColor(255, 255, 255)

        card = slide.shapes.add_shape(MSO_SHAPE.ROUNDED_RECTANGLE, Inches(cx), Inches(3.55), Inches(step - 0.18), Inches(2.8))
        card.fill.solid()
        card.fill.fore_color.rgb = palette.rgb(palette.card_bg)
        card.line.color.rgb = palette.rgb(palette.border)
        ctf = card.text_frame
        ctf.word_wrap = True
        ctf.margin_left = Inches(0.16)
        ctf.margin_right = Inches(0.16)
        ctf.margin_top = Inches(0.16)

        p_date = ctf.paragraphs[0]
        p_date.text = str(ms.get("date") or f"Step {idx + 1}")
        p_date.font.size = Pt(11)
        p_date.font.bold = True
        p_date.font.color.rgb = palette.rgb(palette.primary)

        p_title = ctf.add_paragraph()
        p_title.space_before = Pt(4)
        p_title.text = str(ms.get("title") or "")
        p_title.font.size = Pt(15)
        p_title.font.bold = True
        p_title.font.color.rgb = palette.rgb(palette.ink)

        p_det = ctf.add_paragraph()
        p_det.space_before = Pt(6)
        p_det.text = str(ms.get("detail") or "")
        p_det.font.size = Pt(12)
        p_det.font.color.rgb = palette.rgb(palette.ink_muted)


def _render_styled_table(slide: Any, spec: Dict[str, Any], palette: StudioThemePalette, slide_num: int) -> None:
    _add_header_bar(slide, str(spec.get("title") or "Data Summary"), str(spec.get("subtitle") or ""), palette, slide_num)
    headers = [str(h) for h in (spec.get("headers") or ["Item", "Metric", "Status"])]
    rows = [list(r) for r in (spec.get("rows") or [["Core Track", "On Target", "Green"]])]
    n_rows = min(len(rows), 8) + 1
    n_cols = max(1, len(headers))

    table_shape = slide.shapes.add_table(n_rows, n_cols, Inches(0.65), Inches(1.65), Inches(12.0), Inches(4.9))
    table = table_shape.table

    for c, h in enumerate(headers):
        cell = table.cell(0, c)
        cell.fill.solid()
        cell.fill.fore_color.rgb = palette.rgb(palette.primary)
        cell.vertical_anchor = MSO_ANCHOR.MIDDLE
        p = cell.text_frame.paragraphs[0]
        p.text = h
        p.font.bold = True
        p.font.size = Pt(13)
        p.font.color.rgb = RGBColor(255, 255, 255)

    for r_idx, row in enumerate(rows[: n_rows - 1]):
        bg = palette.card_bg if r_idx % 2 == 0 else palette.bg
        for c in range(n_cols):
            cell = table.cell(r_idx + 1, c)
            cell.fill.solid()
            cell.fill.fore_color.rgb = palette.rgb(bg)
            cell.vertical_anchor = MSO_ANCHOR.MIDDLE
            p = cell.text_frame.paragraphs[0]
            p.text = str(row[c]) if c < len(row) else ""
            p.font.size = Pt(12)
            p.font.color.rgb = palette.rgb(palette.ink)


def _render_native_chart(slide: Any, spec: Dict[str, Any], palette: StudioThemePalette, slide_num: int) -> None:
    _add_header_bar(slide, str(spec.get("title") or "Performance Chart"), str(spec.get("subtitle") or ""), palette, slide_num)
    chart_type_raw = str(spec.get("chart_type") or "bar").strip().lower()
    xl_type = {
        "bar": XL_CHART_TYPE.COLUMN_CLUSTERED,
        "column": XL_CHART_TYPE.COLUMN_CLUSTERED,
        "line": XL_CHART_TYPE.LINE_MARKERS,
        "pie": XL_CHART_TYPE.PIE,
    }.get(chart_type_raw, XL_CHART_TYPE.COLUMN_CLUSTERED)

    categories = [str(c) for c in (spec.get("categories") or ["Q1", "Q2", "Q3", "Q4"])]
    series_list = list(spec.get("series") or [{"name": "Metric", "values": [24, 38, 45, 62]}])

    chart_data = CategoryChartData()
    chart_data.categories = categories
    if xl_type == XL_CHART_TYPE.PIE:
        first = series_list[0]
        vals = [float(v) for v in (first.get("values") or [25, 25, 25, 25])[: len(categories)]]
        chart_data.add_series(str(first.get("name") or "Share"), vals)
    else:
        for ser in series_list[:4]:
            vals = [float(v) for v in (ser.get("values") or [10] * len(categories))[: len(categories)]]
            chart_data.add_series(str(ser.get("name") or "Series"), vals)

    chart_shape = slide.shapes.add_chart(
        xl_type, Inches(0.8), Inches(1.65), Inches(11.7), Inches(5.05), chart_data
    )
    chart = chart_shape.chart
    chart.has_legend = True


def _render_key_takeaways(slide: Any, spec: Dict[str, Any], palette: StudioThemePalette, slide_num: int) -> None:
    _add_header_bar(slide, str(spec.get("title") or "Key Takeaways"), str(spec.get("subtitle") or ""), palette, slide_num)
    bullets = [str(b) for b in (spec.get("bullets") or ["Actionable next step"])]
    font_pt = int(spec.get("_body_font_pt") or 16)

    card = slide.shapes.add_shape(MSO_SHAPE.ROUNDED_RECTANGLE, Inches(0.65), Inches(1.62), Inches(12.0), Inches(5.1))
    card.fill.solid()
    card.fill.fore_color.rgb = palette.rgb(palette.card_bg)
    card.line.color.rgb = palette.rgb(palette.border)

    tf = card.text_frame
    tf.word_wrap = True
    tf.margin_left = Inches(0.35)
    tf.margin_right = Inches(0.35)
    tf.margin_top = Inches(0.28)

    for idx, b in enumerate(bullets):
        p = tf.paragraphs[0] if idx == 0 else tf.add_paragraph()
        p.space_before = Pt(0 if idx == 0 else 10)
        p.text = f"{idx + 1}.  {b}"
        p.font.name = palette.font_body
        p.font.size = Pt(font_pt)
        p.font.color.rgb = palette.rgb(palette.ink)


def _render_deck_file(
    deck_spec: Dict[str, Any],
    output_path: Path,
) -> Dict[str, Any]:
    palette = resolve_theme(deck_spec.get("theme"))
    raw_slides = list(deck_spec.get("slides") or [])
    if not raw_slides:
        raw_slides = [
            {
                "layout": "hero_title",
                "title": str(deck_spec.get("title") or "Executive Presentation"),
                "subtitle": str(deck_spec.get("subtitle") or "Created with JARVIS Executive Studio"),
                "notes": "Welcome to the executive presentation.",
            },
            {
                "layout": "key_takeaways",
                "title": "Executive Summary",
                "bullets": ["Clear goals defined", "Key milestones aligned", "Next steps ready for execution"],
                "notes": "Highlight the three primary executive priorities.",
            },
        ]

    guarded_slides, splits_applied = _apply_overflow_guard(raw_slides)

    prs = Presentation()
    prs.slide_width = Inches(13.333)
    prs.slide_height = Inches(7.5)
    blank_layout = prs.slide_layouts[6]

    for idx, s in enumerate(guarded_slides, start=1):
        slide = prs.slides.add_slide(blank_layout)
        _set_slide_background(slide, palette)
        layout_key = str(s.get("layout") or ("hero_title" if idx == 1 else "key_takeaways")).strip().lower()

        if layout_key == "hero_title":
            _render_hero_title(slide, s, palette)
        elif layout_key == "kpi_stat_cards":
            _render_kpi_stat_cards(slide, s, palette, idx)
        elif layout_key == "two_column_comparison":
            _render_two_column(slide, s, palette, idx)
        elif layout_key == "milestone_timeline":
            _render_milestone_timeline(slide, s, palette, idx)
        elif layout_key == "styled_table":
            _render_styled_table(slide, s, palette, idx)
        elif layout_key == "native_chart":
            _render_native_chart(slide, s, palette, idx)
        else:
            _render_key_takeaways(slide, s, palette, idx)

        default_notes = f"Slide {idx}: {s.get('title', 'Overview')}."
        _set_speaker_notes(slide, str(s.get("notes") or default_notes))

    output_path.parent.mkdir(parents=True, exist_ok=True)
    prs.save(str(output_path))
    return {
        "slide_count": len(guarded_slides),
        "overflow_splits_applied": splits_applied,
        "theme": palette.key,
        "theme_display_name": palette.display_name,
        "guarded_slides": guarded_slides,
    }


def generate_executive_presentation(
    output_dir: Path,
    title: str,
    slides: List[Dict[str, Any]],
    theme: str = DEFAULT_THEME_KEY,
    subtitle: str = "",
    deck_id: Optional[str] = None,
) -> Dict[str, Any]:
    """
    Generates a curated executive `.pptx` deck (`v1`) and saves `<deck_id>.state.json`
    so conversational follow-up edits produce clean versioned revisions (`v2`, `v3`, ...).
    """
    out_dir = Path(output_dir).resolve()
    out_dir.mkdir(parents=True, exist_ok=True)

    resolved_id = (deck_id or f"{_slugify(title)}_{uuid.uuid4().hex[:6]}").strip()
    version = 1
    pptx_path = out_dir / f"{resolved_id}_v{version}.pptx"
    state_path = out_dir / f"{resolved_id}.state.json"

    palette = resolve_theme(theme)
    deck_spec = {
        "deck_id": resolved_id,
        "version": version,
        "title": title,
        "subtitle": subtitle,
        "theme": palette.key,
        "slides": slides,
        "versions": [str(pptx_path)],
        "updated_at": time.time(),
    }
    meta = _render_deck_file(deck_spec, pptx_path)
    state_path.write_text(json.dumps(deck_spec, indent=2), encoding="utf-8")

    return {
        "ok": True,
        "deck_id": resolved_id,
        "version": version,
        "pptx_path": str(pptx_path),
        "state_path": str(state_path),
        "slide_count": meta["slide_count"],
        "overflow_splits_applied": meta["overflow_splits_applied"],
        "theme": meta["theme"],
        "theme_display_name": meta["theme_display_name"],
        "slides_rendered": meta["guarded_slides"],
    }


def edit_executive_presentation(
    output_dir: Path,
    deck_id: str,
    edits: Dict[str, Any],
) -> Dict[str, Any]:
    """
    Stateful conversational deck editor (`v1 -> v2 -> ...`):
    Applies theme switches, slide chart-type swaps, slide title/bullet/notes updates,
    or slide additions/removals, writing a fresh versioned `.pptx` without clobbering prior versions.
    """
    out_dir = Path(output_dir).resolve()
    state_path = out_dir / f"{deck_id}.state.json"
    if not state_path.exists():
        raise FileNotFoundError(f"Deck state not found for deck_id='{deck_id}'")

    deck_spec = json.loads(state_path.read_text(encoding="utf-8"))
    slides: List[Dict[str, Any]] = list(deck_spec.get("slides") or [])

    if edits.get("theme"):
        deck_spec["theme"] = resolve_theme(str(edits["theme"])).key

    if edits.get("replace_chart_type"):
        chart_edit = edits["replace_chart_type"]
        slide_idx = int(chart_edit.get("slide_index", 1)) - 1
        new_chart_type = str(chart_edit.get("chart_type") or "bar").strip().lower()
        if 0 <= slide_idx < len(slides):
            slides[slide_idx]["layout"] = "native_chart"
            slides[slide_idx]["chart_type"] = new_chart_type
            if chart_edit.get("categories"):
                slides[slide_idx]["categories"] = chart_edit["categories"]
            if chart_edit.get("series"):
                slides[slide_idx]["series"] = chart_edit["series"]

    if edits.get("update_slide"):
        upd = edits["update_slide"]
        slide_idx = int(upd.get("slide_index", 1)) - 1
        if 0 <= slide_idx < len(slides):
            for k, v in upd.items():
                if k != "slide_index":
                    slides[slide_idx][k] = v

    if edits.get("add_slide"):
        slides.append(dict(edits["add_slide"]))

    if edits.get("remove_slide_index") is not None:
        rm_idx = int(edits["remove_slide_index"]) - 1
        if 0 <= rm_idx < len(slides) and len(slides) > 1:
            slides.pop(rm_idx)

    next_version = int(deck_spec.get("version", 1)) + 1
    next_pptx_path = out_dir / f"{deck_id}_v{next_version}.pptx"

    deck_spec["slides"] = slides
    deck_spec["version"] = next_version
    deck_spec["updated_at"] = time.time()
    versions = list(deck_spec.get("versions") or [])
    versions.append(str(next_pptx_path))
    deck_spec["versions"] = versions

    meta = _render_deck_file(deck_spec, next_pptx_path)
    state_path.write_text(json.dumps(deck_spec, indent=2), encoding="utf-8")

    return {
        "ok": True,
        "deck_id": deck_id,
        "version": next_version,
        "pptx_path": str(next_pptx_path),
        "state_path": str(state_path),
        "slide_count": meta["slide_count"],
        "overflow_splits_applied": meta["overflow_splits_applied"],
        "theme": meta["theme"],
        "theme_display_name": meta["theme_display_name"],
        "slides_rendered": meta["guarded_slides"],
    }
