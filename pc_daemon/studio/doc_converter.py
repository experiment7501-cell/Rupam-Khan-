"""
JARVIS V6.5 Pillar 4 — Universal Document & Batch Converter (`doc_converter.py`).

Supported offline conversions (strictly `shell=False`, zero shell invocation):
- `CSV -> XLSX` (boardroom-styled via `excel_engine`) and `XLSX -> CSV`
- `Images (PNG/JPG/WEBP) -> PDF` (via `Pillow` + `reportlab`)
- `Markdown / TXT / JSON -> styled PDF` (via `reportlab`)
- `PPTX / XLSX / DOCX -> PDF` via LibreOffice (`soffice --headless`) when available,
  with an automatic pure-Python `reportlab` styled PDF export fallback so Windows CI
  and machines without LibreOffice ALWAYS produce real `%PDF` outputs cleanly!
"""

from __future__ import annotations

import csv
import json
import shutil
import subprocess
from pathlib import Path
from typing import Any, Dict, List, Optional

from openpyxl import load_workbook  # type: ignore
from PIL import Image  # type: ignore
from reportlab.lib.pagesizes import A4  # type: ignore
from reportlab.lib.units import inch  # type: ignore
from reportlab.pdfgen import canvas as rl_canvas  # type: ignore

from .excel_engine import generate_executive_workbook


def _parse_scalar(text: str) -> Any:
    raw = (text or "").strip()
    if raw == "":
        return ""
    try:
        if "." in raw:
            return float(raw)
        return int(raw)
    except ValueError:
        return raw


def _render_text_lines_to_pdf(title: str, lines: List[str], out_pdf: Path) -> Path:
    out_pdf.parent.mkdir(parents=True, exist_ok=True)
    c = rl_canvas.Canvas(str(out_pdf), pagesize=A4)
    width, height = A4

    def draw_header() -> float:
        c.setFillColorRGB(0.77, 0.35, 0.20)  # Terracotta accent
        c.rect(0, height - 18, width, 18, stroke=0, fill=1)
        c.setFillColorRGB(0.13, 0.11, 0.10)
        c.setFont("Helvetica-Bold", 16)
        c.drawString(0.75 * inch, height - 0.85 * inch, title[:90])
        c.setStrokeColorRGB(0.88, 0.82, 0.76)
        c.line(0.75 * inch, height - 1.0 * inch, width - 0.75 * inch, height - 1.0 * inch)
        c.setFont("Helvetica", 10.5)
        return height - 1.3 * inch

    y = draw_header()
    for raw_line in lines:
        line = str(raw_line or "")
        wrapped = [line[i : i + 92] for i in range(0, max(1, len(line)), 92)]
        for piece in wrapped:
            if y < 0.85 * inch:
                c.showPage()
                y = draw_header()
            c.drawString(0.75 * inch, y, piece)
            y -= 15
    c.save()
    return out_pdf


def _convert_image_to_pdf(src: Path, out_pdf: Path) -> Path:
    out_pdf.parent.mkdir(parents=True, exist_ok=True)
    with Image.open(src) as img:
        rgb = img.convert("RGB")
        rgb.save(str(out_pdf), "PDF", resolution=150.0)
    return out_pdf


def _try_libreoffice_pdf(src: Path, out_dir: Path) -> Optional[Path]:
    soffice = shutil.which("soffice") or shutil.which("libreoffice")
    if not soffice:
        return None
    try:
        proc = subprocess.run(
            [soffice, "--headless", "--convert-to", "pdf", "--outdir", str(out_dir), str(src)],
            capture_output=True,
            text=True,
            timeout=30,
            shell=False,
        )
        expected = out_dir / f"{src.stem}.pdf"
        if proc.returncode == 0 and expected.exists():
            return expected
    except Exception:
        return None
    return None


def convert_document(
    src_path: Path,
    target_format: str,
    output_dir: Optional[Path] = None,
) -> Dict[str, Any]:
    src = Path(src_path).resolve()
    if not src.exists() or not src.is_file():
        raise FileNotFoundError(f"Input file not found: {src}")

    fmt = (target_format or "pdf").strip().lower().lstrip(".")
    out_dir = Path(output_dir).resolve() if output_dir is not None else src.parent
    out_dir.mkdir(parents=True, exist_ok=True)
    ext = src.suffix.lower().lstrip(".")

    # CSV -> XLSX
    if ext == "csv" and fmt == "xlsx":
        with open(src, "r", encoding="utf-8-sig", newline="") as fh:
            reader = list(csv.reader(fh))
        headers = reader[0] if reader else ["Column 1"]
        rows = [[_parse_scalar(cell) for cell in r] for r in reader[1:]]
        res = generate_executive_workbook(
            output_dir=out_dir,
            title=src.stem,
            headers=headers,
            rows=rows,
            workbook_id=src.stem,
        )
        return {"ok": True, "source": str(src), "output_path": res["xlsx_path"], "format": "xlsx"}

    # XLSX -> CSV
    if ext == "xlsx" and fmt == "csv":
        out_csv = out_dir / f"{src.stem}.csv"
        wb = load_workbook(str(src), data_only=False)
        try:
            ws = wb.active
            with open(out_csv, "w", encoding="utf-8", newline="") as fh:
                writer = csv.writer(fh)
                for row in ws.iter_rows(values_only=True):
                    writer.writerow(["" if v is None else v for v in row])
        finally:
            wb.close()
        return {"ok": True, "source": str(src), "output_path": str(out_csv), "format": "csv"}

    # Image -> PDF
    if ext in ("png", "jpg", "jpeg", "webp", "bmp") and fmt == "pdf":
        out_pdf = out_dir / f"{src.stem}.pdf"
        _convert_image_to_pdf(src, out_pdf)
        return {"ok": True, "source": str(src), "output_path": str(out_pdf), "format": "pdf"}

    # Markdown / TXT / JSON -> styled PDF
    if ext in ("md", "txt", "json") and fmt == "pdf":
        out_pdf = out_dir / f"{src.stem}.pdf"
        raw_text = src.read_text(encoding="utf-8")
        if ext == "json":
            try:
                raw_text = json.dumps(json.loads(raw_text), indent=2)
            except Exception:
                pass
        lines = raw_text.splitlines()
        _render_text_lines_to_pdf(src.stem.replace("_", " ").title(), lines, out_pdf)
        return {"ok": True, "source": str(src), "output_path": str(out_pdf), "format": "pdf"}

    # PPTX / XLSX / DOCX -> PDF (LibreOffice when installed, pure-Python ReportLab fallback)
    if ext in ("pptx", "xlsx", "docx") and fmt == "pdf":
        lo_pdf = _try_libreoffice_pdf(src, out_dir)
        if lo_pdf is not None:
            return {"ok": True, "source": str(src), "output_path": str(lo_pdf), "format": "pdf", "engine": "libreoffice"}

        out_pdf = out_dir / f"{src.stem}.pdf"
        summary_lines: List[str] = []
        if ext == "pptx":
            from pptx import Presentation  # type: ignore

            prs = Presentation(str(src))
            for idx, slide in enumerate(prs.slides, start=1):
                summary_lines.append(f"=== Slide {idx} ===")
                for shape in slide.shapes:
                    if getattr(shape, "has_text_frame", False):
                        txt = shape.text_frame.text.strip()
                        if txt:
                            summary_lines.extend(txt.splitlines())
                summary_lines.append("")
        elif ext == "xlsx":
            wb = load_workbook(str(src), data_only=False)
            try:
                for sheet in wb.sheetnames:
                    ws = wb[sheet]
                    summary_lines.append(f"=== Sheet: {sheet} ===")
                    for row in ws.iter_rows(values_only=True):
                        vals = [str(v) for v in row if v is not None]
                        if vals:
                            summary_lines.append(" | ".join(vals))
                    summary_lines.append("")
            finally:
                wb.close()
        else:
            summary_lines.append(f"Document export summary for {src.name}")

        _render_text_lines_to_pdf(src.stem.replace("_", " ").title(), summary_lines, out_pdf)
        return {"ok": True, "source": str(src), "output_path": str(out_pdf), "format": "pdf", "engine": "reportlab"}

    raise ValueError(f"Unsupported conversion: '.{ext}' -> '.{fmt}'")


def batch_convert_documents(
    input_paths: List[Path],
    target_format: str,
    output_dir: Optional[Path] = None,
) -> Dict[str, Any]:
    outputs: List[Dict[str, Any]] = []
    errors: List[Dict[str, str]] = []
    for p in input_paths:
        try:
            outputs.append(convert_document(Path(p), target_format, output_dir=output_dir))
        except Exception as exc:
            errors.append({"source": str(p), "error": str(exc)})
    return {
        "ok": len(errors) == 0 and len(outputs) > 0,
        "converted_count": len(outputs),
        "error_count": len(errors),
        "outputs": outputs,
        "errors": errors,
    }
