import html
import io
from pathlib import Path

import docx
import pymupdf
from PIL import Image, ImageOps
from pptx import Presentation
from pptx.util import Inches


def pdf_to_word(pdf_path: Path, docx_path: Path) -> str:
    pdf = pymupdf.open(str(pdf_path))
    doc = docx.Document()
    try:
        for i, page in enumerate(pdf):
            if i > 0:
                doc.add_page_break()
            text = page.get_text("text").strip()
            if text:
                for para_line in text.splitlines():
                    cleaned = para_line.strip()
                    if cleaned:
                        doc.add_paragraph(cleaned)
            else:
                # Scanned/image-only page -> embed crisp page image
                pix = page.get_pixmap(dpi=180)
                img_buf = io.BytesIO(pix.tobytes("png"))
                doc.add_picture(img_buf, width=Inches(6.2))
        doc.save(str(docx_path))
    finally:
        pdf.close()
    return "pymupdf-python-docx"


def word_to_pdf(docx_path: Path, pdf_path: Path) -> str:
    document = docx.Document(str(docx_path))
    html_parts = [
        """<!DOCTYPE html><html><head><meta charset="utf-8">
        <style>
          body { font-family: sans-serif; font-size: 12pt; line-height: 1.55; color: #111; }
          h1 { font-size: 18pt; margin: 10pt 0 6pt; }
          h2 { font-size: 15pt; margin: 8pt 0 4pt; }
          h3 { font-size: 13pt; margin: 6pt 0 4pt; }
          p { margin: 0 0 8pt; }
          table { border-collapse: collapse; width: 100%; margin: 8pt 0; }
          td, th { border: 1px solid #999; padding: 5pt; font-size: 10.5pt; }
        </style></head><body>"""
    ]

    for para in document.paragraphs:
        txt = para.text.strip()
        if not txt:
            continue
        style_name = (para.style.name or "").lower() if para.style else ""
        escaped = html.escape(txt)
        if "heading 1" in style_name or "title" in style_name:
            html_parts.append(f'<h1 dir="auto">{escaped}</h1>')
        elif "heading 2" in style_name:
            html_parts.append(f'<h2 dir="auto">{escaped}</h2>')
        elif "heading 3" in style_name:
            html_parts.append(f'<h3 dir="auto">{escaped}</h3>')
        else:
            html_parts.append(f'<p dir="auto">{escaped}</p>')

    for table in document.tables:
        html_parts.append("<table>")
        for row in table.rows:
            html_parts.append("<tr>")
            for cell in row.cells:
                html_parts.append(f'<td dir="auto">{html.escape(cell.text.strip())}</td>')
            html_parts.append("</tr>")
        html_parts.append("</table>")

    # Also append any embedded images in document
    for rel in document.part.rels.values():
        if "image" in rel.target_ref:
            try:
                img_bytes = rel.target_part.blob
                b64_img = pymupdf.Pixmap(img_bytes).tobytes("png")
                import base64

                b64 = base64.b64encode(b64_img).decode("ascii")
                html_parts.append(
                    f'<p><img src="data:image/png;base64,{b64}" style="max-width:100%;height:auto;" /></p>'
                )
            except Exception:
                pass

    html_parts.append("</body></html>")
    full_html = "\n".join(html_parts)

    story = pymupdf.Story(html=full_html)
    writer = pymupdf.DocumentWriter(str(pdf_path))
    mediabox = pymupdf.paper_rect("a4")
    where = mediabox + (42, 42, -42, -42)
    more = True
    while more:
        dev = writer.begin_page(mediabox)
        more, _ = story.place(where)
        story.draw(dev, None)
        writer.end_page()
    writer.close()
    return "pymupdf-story-docx2pdf"


def pptx_to_pdf(pptx_path: Path, pdf_path: Path) -> str:
    prs = Presentation(str(pptx_path))
    pdf = pymupdf.open()
    slide_w = 960.0
    slide_h = 540.0

    try:
        for slide in prs.slides:
            page = pdf.new_page(width=slide_w, height=slide_h)
            # Subtle clean slide background
            page.draw_rect(page.rect, color=None, fill=(0.98, 0.985, 0.995))

            text_blocks: list[str] = []
            images: list[bytes] = []

            for shape in slide.shapes:
                if shape.has_text_frame:
                    lines = [p.text.strip() for p in shape.text_frame.paragraphs if p.text.strip()]
                    if lines:
                        text_blocks.append("\n".join(lines))
                if shape.shape_type == 13:  # PICTURE
                    try:
                        images.append(shape.image.blob)
                    except Exception:
                        pass

            has_images = len(images) > 0
            text_rect = pymupdf.Rect(40, 36, slide_w - 40 if not has_images else slide_w * 0.54, slide_h - 36)

            if text_blocks:
                html_blocks = []
                for idx, blk in enumerate(text_blocks):
                    esc = html.escape(blk).replace("\n", "<br/>")
                    if idx == 0:
                        html_blocks.append(
                            f'<h2 dir="auto" style="font-family:sans-serif;font-size:24px;color:#0f172a;margin:0 0 14px;">{esc}</h2>'
                        )
                    else:
                        html_blocks.append(
                            f'<p dir="auto" style="font-family:sans-serif;font-size:16px;line-height:1.5;color:#1e293b;margin:0 0 10px;">{esc}</p>'
                        )
                page.insert_htmlbox(text_rect, "\n".join(html_blocks))

            if has_images:
                img_x0 = slide_w * 0.57 if text_blocks else 60
                img_rect = pymupdf.Rect(img_x0, 48, slide_w - 40, slide_h - 48)
                try:
                    page.insert_image(img_rect, stream=images[0], keep_proportion=True)
                except Exception:
                    pass

        pdf.save(str(pdf_path), deflate=True, garbage=3)
    finally:
        pdf.close()
    return "python-pptx-pymupdf"


def pdf_to_pptx(pdf_path: Path, pptx_path: Path) -> str:
    pdf = pymupdf.open(str(pdf_path))
    prs = Presentation()
    prs.slide_width = Inches(13.333)
    prs.slide_height = Inches(7.5)
    blank_layout = prs.slide_layouts[6]

    try:
        for page in pdf:
            pix = page.get_pixmap(dpi=160)
            img_bytes = pix.tobytes("png")
            slide = prs.slides.add_slide(blank_layout)

            page_w = float(pix.width)
            page_h = float(pix.height)
            slide_w_in = 13.333
            slide_h_in = 7.5
            scale = min(slide_w_in / page_w, slide_h_in / page_h)
            disp_w = page_w * scale
            disp_h = page_h * scale
            left = (slide_w_in - disp_w) / 2.0
            top = (slide_h_in - disp_h) / 2.0

            slide.shapes.add_picture(
                io.BytesIO(img_bytes),
                Inches(left),
                Inches(top),
                width=Inches(disp_w),
                height=Inches(disp_h),
            )
        prs.save(str(pptx_path))
    finally:
        pdf.close()
    return "pymupdf-python-pptx"


def images_to_pdf(image_paths: list[Path], rotations_deg: list[int], pdf_path: Path) -> str:
    pdf = pymupdf.open()
    try:
        for idx, img_path in enumerate(image_paths):
            rot = rotations_deg[idx] if idx < len(rotations_deg) else 0
            with Image.open(img_path) as im:
                # 1. Auto-fix camera EXIF orientation so photos are always upright
                im = ImageOps.exif_transpose(im)
                # 2. Apply user manual rotation (clockwise in UI -> PIL rotate counter-clockwise)
                if rot % 360 != 0:
                    im = im.rotate(-(rot % 360), expand=True)
                if im.mode not in ("RGB", "L"):
                    im = im.convert("RGB")

                w, h = im.size
                # Match A4 portrait or landscape to image orientation
                if w > h:
                    page_rect = pymupdf.Rect(0, 0, 842, 595)  # A4 Landscape
                else:
                    page_rect = pymupdf.Rect(0, 0, 595, 842)  # A4 Portrait

                margin = 20
                target_rect = pymupdf.Rect(
                    margin,
                    margin,
                    page_rect.width - margin,
                    page_rect.height - margin,
                )

                buf = io.BytesIO()
                im.save(buf, format="JPEG", quality=92, optimize=True)
                page = pdf.new_page(width=page_rect.width, height=page_rect.height)
                page.insert_image(target_rect, stream=buf.getvalue(), keep_proportion=True)

        pdf.save(str(pdf_path), deflate=True, garbage=3)
    finally:
        pdf.close()
    return "pillow-pymupdf-img2pdf"
