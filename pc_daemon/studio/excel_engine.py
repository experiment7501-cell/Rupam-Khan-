"""
JARVIS V6.5 Pillar 4 — Executive Auto-Excel Engine (`excel_engine.py`).

Produces real boardroom-grade `.xlsx` workbooks using `openpyxl`:
- 100% live Excel formulas (`=SUM`, `=AVERAGE`, `=IF`, `=SUMIF`, % growth/margin) —
  ZERO hardcoded totals!
- Auto-fit column widths, frozen top header row (`A2`), zebra row striping, currency
  (`₹#,##0.00` or custom) & percentage formatting (`0.0%`).
- Conditional formatting color scales (`ColorScaleRule`).
- Embedded native editable Excel charts (`BarChart` / `LineChart` / `PieChart`).
- Print-ready landscape fit-to-1-page-wide setup.
"""

from __future__ import annotations

import re
import uuid
from pathlib import Path
from typing import Any, Dict, List, Optional

from openpyxl import Workbook  # type: ignore
from openpyxl.chart import BarChart, LineChart, PieChart, Reference  # type: ignore
from openpyxl.formatting.rule import ColorScaleRule  # type: ignore
from openpyxl.styles import Alignment, Border, Font, PatternFill, Side  # type: ignore
from openpyxl.utils import get_column_letter  # type: ignore


def _slugify(text: str) -> str:
    slug = re.sub(r"[^a-zA-Z0-9]+", "_", (text or "workbook").strip().lower()).strip("_")
    return slug[:48] or "workbook"


def generate_executive_workbook(
    output_dir: Path,
    title: str,
    headers: List[str],
    rows: List[List[Any]],
    sheet_name: str = "Executive Summary",
    currency_symbol: str = "₹",
    currency_columns: Optional[List[int]] = None,
    percent_columns: Optional[List[int]] = None,
    chart_type: str = "bar",
    category_summary_column: Optional[int] = None,
    workbook_id: Optional[str] = None,
) -> Dict[str, Any]:
    """
    Generates an executive `.xlsx` workbook with live summary formulas (`=SUM`, `=AVERAGE`,
    `=IF`, `=SUMIF`), conditional formatting, frozen headers, zebra striping, auto-fit widths,
    and an embedded native chart.
    """
    out_dir = Path(output_dir).resolve()
    out_dir.mkdir(parents=True, exist_ok=True)
    wb_id = (workbook_id or f"{_slugify(title)}_{uuid.uuid4().hex[:6]}").strip()
    xlsx_path = out_dir / f"{wb_id}.xlsx"

    wb = Workbook()
    ws = wb.active
    ws.title = (sheet_name or "Summary")[:31]

    # Terracotta Clay inspired executive palette
    header_fill = PatternFill(start_color="C45A34", end_color="C45A34", fill_type="solid")
    zebra_fill = PatternFill(start_color="FAF5EE", end_color="FAF5EE", fill_type="solid")
    total_fill = PatternFill(start_color="E8F3F1", end_color="E8F3F1", fill_type="solid")
    thin_side = Side(border_style="thin", color="D8C8B8")
    cell_border = Border(left=thin_side, right=thin_side, top=thin_side, bottom=thin_side)

    header_font = Font(name="Calibri", size=11, bold=True, color="FFFFFF")
    body_font = Font(name="Calibri", size=11, color="221C19")
    total_font = Font(name="Calibri", size=11, bold=True, color="126B66")

    safe_headers = [str(h) for h in headers] if headers else ["Item", "Planned", "Actual"]
    num_cols = len(safe_headers)

    # Detect numeric columns for automatic formulas & charts
    numeric_cols: List[int] = []
    for c_idx in range(num_cols):
        has_num = any(
            c_idx < len(r) and isinstance(r[c_idx], (int, float)) and not isinstance(r[c_idx], bool)
            for r in rows
        )
        if has_num:
            numeric_cols.append(c_idx + 1)  # 1-based Excel column

    # Append live Variance & Status formula columns if there are at least 2 numeric columns
    add_growth_status = len(numeric_cols) >= 2
    final_headers = list(safe_headers)
    if add_growth_status:
        final_headers.extend(["Delta %", "Status"])

    # Row 1: Header row
    for col_idx, text in enumerate(final_headers, start=1):
        cell = ws.cell(row=1, column=col_idx, value=text)
        cell.fill = header_fill
        cell.font = header_font
        cell.alignment = Alignment(horizontal="center", vertical="center")
        cell.border = cell_border
    ws.row_dimensions[1].height = 26

    # Freeze top header row
    ws.freeze_panes = "A2"

    currency_col_set = set(currency_columns or [])
    percent_col_set = set(percent_columns or [])
    currency_fmt = f'"{currency_symbol}"#,##0.00'

    data_start_row = 2
    for r_offset, raw_row in enumerate(rows):
        excel_row = data_start_row + r_offset
        is_zebra = (r_offset % 2 == 1)
        for c_offset in range(num_cols):
            val = raw_row[c_offset] if c_offset < len(raw_row) else ""
            col_1 = c_offset + 1
            cell = ws.cell(row=excel_row, column=col_1, value=val)
            cell.font = body_font
            cell.border = cell_border
            if is_zebra:
                cell.fill = zebra_fill
            if col_1 in currency_col_set:
                cell.number_format = currency_fmt
                cell.alignment = Alignment(horizontal="right", vertical="center")
            elif col_1 in percent_col_set:
                cell.number_format = "0.0%"
                cell.alignment = Alignment(horizontal="right", vertical="center")
            elif isinstance(val, (int, float)) and not isinstance(val, bool):
                cell.alignment = Alignment(horizontal="right", vertical="center")

        if add_growth_status:
            c_prev = get_column_letter(numeric_cols[0])
            c_curr = get_column_letter(numeric_cols[1])
            delta_col = num_cols + 1
            status_col = num_cols + 2

            d_cell = ws.cell(
                row=excel_row,
                column=delta_col,
                value=f"=IF({c_prev}{excel_row}=0,0,({c_curr}{excel_row}-{c_prev}{excel_row})/{c_prev}{excel_row})",
            )
            d_cell.number_format = "0.0%"
            d_cell.font = body_font
            d_cell.border = cell_border
            if is_zebra:
                d_cell.fill = zebra_fill

            d_let = get_column_letter(delta_col)
            s_cell = ws.cell(
                row=excel_row,
                column=status_col,
                value=f'=IF({d_let}{excel_row}>=0,"Above Target","Watch")',
            )
            s_cell.font = body_font
            s_cell.border = cell_border
            s_cell.alignment = Alignment(horizontal="center", vertical="center")
            if is_zebra:
                s_cell.fill = zebra_fill

    data_end_row = data_start_row + max(0, len(rows) - 1)
    formulas_written: List[str] = []

    if rows:
        # Live TOTAL row (`=SUM`)
        total_row = data_end_row + 1
        avg_row = data_end_row + 2
        ws.cell(row=total_row, column=1, value="TOTAL").font = total_font
        ws.cell(row=total_row, column=1).fill = total_fill
        ws.cell(row=total_row, column=1).border = cell_border

        ws.cell(row=avg_row, column=1, value="AVERAGE").font = total_font
        ws.cell(row=avg_row, column=1).fill = total_fill
        ws.cell(row=avg_row, column=1).border = cell_border

        for col_1 in range(2, len(final_headers) + 1):
            col_let = get_column_letter(col_1)
            t_cell = ws.cell(row=total_row, column=col_1)
            a_cell = ws.cell(row=avg_row, column=col_1)
            t_cell.font = total_font
            t_cell.fill = total_fill
            t_cell.border = cell_border
            a_cell.font = total_font
            a_cell.fill = total_fill
            a_cell.border = cell_border

            if col_1 in numeric_cols:
                sum_f = f"=SUM({col_let}{data_start_row}:{col_let}{data_end_row})"
                avg_f = f"=AVERAGE({col_let}{data_start_row}:{col_let}{data_end_row})"
                t_cell.value = sum_f
                a_cell.value = avg_f
                formulas_written.extend([sum_f, avg_f])
                if col_1 in currency_col_set:
                    t_cell.number_format = currency_fmt
                    a_cell.number_format = currency_fmt
                elif col_1 in percent_col_set:
                    t_cell.number_format = "0.0%"
                    a_cell.number_format = "0.0%"
            elif add_growth_status and col_1 == num_cols + 1:
                c_prev = get_column_letter(numeric_cols[0])
                c_curr = get_column_letter(numeric_cols[1])
                tot_delta_f = f"=IF({c_prev}{total_row}=0,0,({c_curr}{total_row}-{c_prev}{total_row})/{c_prev}{total_row})"
                t_cell.value = tot_delta_f
                t_cell.number_format = "0.0%"
                formulas_written.append(tot_delta_f)

        # Conditional formatting ColorScale on the primary numeric column
        if numeric_cols:
            primary_let = get_column_letter(numeric_cols[-1])
            ws.conditional_formatting.add(
                f"{primary_let}{data_start_row}:{primary_let}{data_end_row}",
                ColorScaleRule(
                    start_type="min",
                    start_color="FDE8E1",
                    mid_type="percentile",
                    mid_value=50,
                    mid_color="FFF6E5",
                    end_type="max",
                    end_color="D5EFEA",
                ),
            )

        # Optional SUMIF category rollup table below AVERAGE row
        cat_col = category_summary_column
        if cat_col is not None and 1 <= cat_col <= num_cols and numeric_cols:
            distinct_cats: List[str] = []
            for r in rows:
                if (cat_col - 1) < len(r):
                    cv = str(r[cat_col - 1]).strip()
                    if cv and cv not in distinct_cats:
                        distinct_cats.append(cv)
            if distinct_cats:
                rollup_start = avg_row + 2
                ws.cell(row=rollup_start, column=1, value="Category Rollup").font = header_font
                ws.cell(row=rollup_start, column=1).fill = header_fill
                ws.cell(row=rollup_start, column=2, value="Category Total").font = header_font
                ws.cell(row=rollup_start, column=2).fill = header_fill
                cat_let = get_column_letter(cat_col)
                val_let = get_column_letter(numeric_cols[-1])
                for idx, cat_name in enumerate(distinct_cats, start=1):
                    rr = rollup_start + idx
                    ws.cell(row=rr, column=1, value=cat_name).font = body_font
                    sumif_f = f'=SUMIF({cat_let}{data_start_row}:{cat_let}{data_end_row},A{rr},{val_let}{data_start_row}:{val_let}{data_end_row})'
                    c_tot = ws.cell(row=rr, column=2, value=sumif_f)
                    c_tot.font = total_font
                    if numeric_cols[-1] in currency_col_set:
                        c_tot.number_format = currency_fmt
                    formulas_written.append(sumif_f)

        # Embedded native Excel chart (Bar / Line / Pie)
        if numeric_cols:
            ct = (chart_type or "bar").strip().lower()
            if ct == "line":
                chart: Any = LineChart()
            elif ct == "pie":
                chart = PieChart()
            else:
                chart = BarChart()
            chart.title = title
            chart.style = 10
            cats = Reference(ws, min_col=1, min_row=data_start_row, max_row=data_end_row)
            if ct == "pie":
                data_ref = Reference(ws, min_col=numeric_cols[-1], min_row=1, max_row=data_end_row)
            else:
                data_ref = Reference(
                    ws,
                    min_col=numeric_cols[0],
                    max_col=numeric_cols[-1],
                    min_row=1,
                    max_row=data_end_row,
                )
            chart.add_data(data_ref, titles_from_data=True)
            chart.set_categories(cats)
            chart.width = 16
            chart.height = 9
            anchor_col = get_column_letter(len(final_headers) + 2)
            ws.add_chart(chart, f"{anchor_col}2")

    # Auto-fit column widths
    for col_idx in range(1, len(final_headers) + 1):
        col_let = get_column_letter(col_idx)
        max_len = len(str(final_headers[col_idx - 1]))
        for r_idx in range(data_start_row, data_end_row + 1):
            val = ws.cell(row=r_idx, column=col_idx).value
            if val is not None and not str(val).startswith("="):
                max_len = max(max_len, len(str(val)))
        ws.column_dimensions[col_let].width = min(40, max(12, max_len + 4))

    # Print-ready landscape fit-to-1-page-wide
    ws.page_setup.orientation = ws.ORIENTATION_LANDSCAPE
    ws.page_setup.fitToWidth = 1
    ws.page_setup.fitToHeight = 0
    ws.sheet_properties.pageSetUpPr.fitToPage = True

    wb.save(str(xlsx_path))
    wb.close()

    return {
        "ok": True,
        "workbook_id": wb_id,
        "xlsx_path": str(xlsx_path),
        "sheet_name": ws.title,
        "row_count": len(rows),
        "column_count": len(final_headers),
        "live_formulas_count": len(formulas_written),
        "chart_type": (chart_type or "bar").strip().lower(),
    }
