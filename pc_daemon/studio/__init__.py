"""
JARVIS V6.5 Pillar 4 — Executive Auto PPT / Excel / Document Studio Package.
"""

from .doc_converter import batch_convert_documents, convert_document
from .excel_engine import generate_executive_workbook
from .pptx_engine import (
    STUDIO_THEMES,
    edit_executive_presentation,
    generate_executive_presentation,
)
from .preview_renderer import render_deck_previews, render_workbook_preview

__all__ = [
    "STUDIO_THEMES",
    "batch_convert_documents",
    "convert_document",
    "edit_executive_presentation",
    "generate_executive_presentation",
    "generate_executive_workbook",
    "render_deck_previews",
    "render_workbook_preview",
]
