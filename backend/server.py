import io
import json
import os
import shutil
import socket
import subprocess
import tempfile
import uuid
from pathlib import Path
from typing import Literal

import converters
import pymupdf
from fastapi import BackgroundTasks, FastAPI, File, Form, HTTPException, UploadFile
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, JSONResponse
from fastapi.staticfiles import StaticFiles
from PIL import Image

app = FastAPI(title="PureShrink Hybrid Compression Server", version="1.0.0")
STATIC_DIR = Path(__file__).resolve().parent / "static"
if STATIC_DIR.is_dir():
    app.mount("/static", StaticFiles(directory=str(STATIC_DIR)), name="static")

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["*"],
    allow_headers=["*"],
    expose_headers=[
        "X-Original-Size",
        "X-Compressed-Size",
        "X-Saved-Percent",
        "X-Already-Optimized",
        "X-Engine-Used",
    ],
)

DEFAULT_FFMPEG = r"C:\Users\hahkh\.gemini\antigravity\bin\ffmpeg.exe"


def find_ffmpeg() -> str | None:
    if os.path.isfile(DEFAULT_FFMPEG):
        return DEFAULT_FFMPEG
    return shutil.which("ffmpeg")


def cleanup_dir(path: str) -> None:
    shutil.rmtree(path, ignore_errors=True)


def get_local_ip() -> str:
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("8.8.8.8", 80))
            return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"


WEB_APP_VERSION = "2.0.0"


@app.get("/")
def web_app() -> FileResponse:
    index_file = STATIC_DIR / "index.html"
    if not index_file.is_file():
        raise HTTPException(status_code=404, detail="Web UI not found.")
    return FileResponse(
        str(index_file),
        media_type="text/html",
        headers={"Cache-Control": "no-cache, no-store, must-revalidate"},
    )


@app.get("/api/version")
def get_version() -> JSONResponse:
    return JSONResponse(
        {
            "version": WEB_APP_VERSION,
            "notes": "تحديث واجهة الويب والتوافق المباشر مع تطبيق iOS",
        },
        headers={"Cache-Control": "no-cache, no-store, must-revalidate"},
    )


@app.get("/api/health")
def health() -> JSONResponse:
    ffmpeg_path = find_ffmpeg()
    return JSONResponse(
        {
            "status": "ok",
            "service": "PureShrink Hybrid Server",
            "ffmpeg_available": ffmpeg_path is not None,
            "pymupdf_version": pymupdf.__version__,
            "local_ip": get_local_ip(),
        }
    )


def _run_ffmpeg(cmd: list[str]) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        cmd,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        encoding="utf-8",
        errors="replace",
    )


def _compress_video_file(
    ffmpeg_bin: str, input_path: Path, output_path: Path, mode: str
) -> str:
    if mode == "remux_lossless":
        cmd = [
            ffmpeg_bin,
            "-y",
            "-i",
            str(input_path),
            "-map",
            "0:v:0",
            "-map",
            "0:a?",
            "-c",
            "copy",
            "-map_metadata",
            "-1",
            "-movflags",
            "+faststart",
            str(output_path),
        ]
        res = _run_ffmpeg(cmd)
        if res.returncode != 0:
            raise RuntimeError(res.stderr[-800:])
        return "ffmpeg-remux-lossless"

    crf = "18" if mode == "visually_lossless" else "21"
    preset = "medium" if mode == "visually_lossless" else "slow"

    # Attempt 1: HEVC visually lossless + copy audio stream directly
    base_video = [
        ffmpeg_bin,
        "-y",
        "-i",
        str(input_path),
        "-map",
        "0:v:0",
        "-map",
        "0:a?",
        "-c:v",
        "libx265",
        "-crf",
        crf,
        "-preset",
        preset,
        "-pix_fmt",
        "yuv420p",
        "-tag:v",
        "hvc1",
        "-map_metadata",
        "-1",
        "-movflags",
        "+faststart",
    ]
    res = _run_ffmpeg(base_video + ["-c:a", "copy", str(output_path)])
    if res.returncode == 0 and output_path.exists() and output_path.stat().st_size > 0:
        return f"libx265-crf{crf}-audiocopy"

    # Attempt 2: Transcode incompatible audio track to AAC 160k
    res2 = _run_ffmpeg(base_video + ["-c:a", "aac", "-b:a", "160k", str(output_path)])
    if res2.returncode == 0 and output_path.exists() and output_path.stat().st_size > 0:
        return f"libx265-crf{crf}-aac160"

    raise RuntimeError(res2.stderr[-800:] or res.stderr[-800:])


def _optimize_pdf_images(doc: pymupdf.Document) -> None:
    processed_xrefs: set[int] = set()
    max_dim = 2000

    for page in doc:
        for img_info in page.get_images(full=True):
            xref = img_info[0]
            smask = img_info[1]
            if xref in processed_xrefs or smask > 0:
                continue
            processed_xrefs.add(xref)

            try:
                base_img = doc.extract_image(xref)
            except Exception:
                continue
            if not base_img:
                continue

            orig_bytes: bytes = base_img.get("image", b"")
            width = int(base_img.get("width", 0))
            height = int(base_img.get("height", 0))
            ext = str(base_img.get("ext", "")).lower()

            if len(orig_bytes) < 35_000 or width == 0 or height == 0:
                continue

            # Skip already-small JPEGs at reasonable resolution
            if ext in ("jpeg", "jpg") and max(width, height) <= max_dim:
                bytes_per_px = len(orig_bytes) / float(width * height)
                if bytes_per_px < 0.35:
                    continue

            try:
                pil_img = Image.open(io.BytesIO(orig_bytes))
                if pil_img.mode in ("RGBA", "LA", "P") and "transparency" in pil_img.info:
                    continue
                if pil_img.mode not in ("RGB", "L"):
                    pil_img = pil_img.convert("RGB")

                if max(pil_img.size) > max_dim:
                    pil_img.thumbnail((max_dim, max_dim), Image.Resampling.LANCZOS)

                out_buf = io.BytesIO()
                pil_img.save(
                    out_buf,
                    format="JPEG",
                    quality=88,
                    optimize=True,
                    subsampling=0,
                )
                new_bytes = out_buf.getvalue()

                if len(new_bytes) < int(len(orig_bytes) * 0.88):
                    page.replace_image(xref, stream=new_bytes)
            except Exception:
                continue


def _compress_pdf_file(input_path: Path, output_path: Path, mode: str) -> str:
    doc = pymupdf.open(str(input_path))
    try:
        try:
            doc.subset_fonts()
        except Exception:
            pass

        if mode == "visually_lossless":
            _optimize_pdf_images(doc)
            engine = "pymupdf-visually-lossless"
        else:
            engine = "pymupdf-true-lossless"

        doc.save(
            str(output_path),
            garbage=4,
            clean=True,
            deflate=True,
            deflate_images=True,
            deflate_fonts=True,
            use_objstms=True,
        )
    finally:
        doc.close()

    return engine


def _build_response(
    original_path: Path,
    compressed_path: Path,
    download_name: str,
    media_type: str,
    engine: str,
    work_dir: str,
    background_tasks: BackgroundTasks,
) -> FileResponse:
    orig_size = original_path.stat().st_size
    comp_size = compressed_path.stat().st_size if compressed_path.exists() else orig_size

    if comp_size >= orig_size:
        chosen_path = original_path
        final_size = orig_size
        already_optimized = "true"
        saved_pct = 0.0
    else:
        chosen_path = compressed_path
        final_size = comp_size
        already_optimized = "false"
        saved_pct = ((orig_size - final_size) / orig_size * 100.0) if orig_size > 0 else 0.0

    background_tasks.add_task(cleanup_dir, work_dir)
    return FileResponse(
        path=str(chosen_path),
        media_type=media_type,
        filename=download_name,
        headers={
            "X-Original-Size": str(orig_size),
            "X-Compressed-Size": str(final_size),
            "X-Saved-Percent": f"{saved_pct:.2f}",
            "X-Already-Optimized": already_optimized,
            "X-Engine-Used": engine,
        },
    )


@app.post("/api/compress/video")
async def compress_video(
    background_tasks: BackgroundTasks,
    file: UploadFile = File(...),
    mode: Literal["visually_lossless", "ultra_hevc", "remux_lossless"] = Form(
        "visually_lossless"
    ),
) -> FileResponse:
    ffmpeg_bin = find_ffmpeg()
    if not ffmpeg_bin:
        raise HTTPException(status_code=500, detail="FFmpeg not found on server.")

    work_dir = tempfile.mkdtemp(prefix=f"ps_vid_{uuid.uuid4().hex[:8]}_")
    orig_name = Path(file.filename or "video.mp4").name
    stem = Path(orig_name).stem
    ext = Path(orig_name).suffix or ".mp4"
    input_path = Path(work_dir) / f"in{ext}"
    output_path = Path(work_dir) / f"{stem}_compressed.mp4"

    try:
        with input_path.open("wb") as out_f:
            shutil.copyfileobj(file.file, out_f)
        engine = _compress_video_file(ffmpeg_bin, input_path, output_path, mode)
    except Exception as exc:
        cleanup_dir(work_dir)
        raise HTTPException(status_code=500, detail=f"Video compression failed: {exc}")

    return _build_response(
        original_path=input_path,
        compressed_path=output_path,
        download_name=f"{stem}_compressed.mp4",
        media_type="video/mp4",
        engine=engine,
        work_dir=work_dir,
        background_tasks=background_tasks,
    )


@app.post("/api/compress/pdf")
async def compress_pdf(
    background_tasks: BackgroundTasks,
    file: UploadFile = File(...),
    mode: Literal["true_lossless", "visually_lossless"] = Form("true_lossless"),
) -> FileResponse:
    work_dir = tempfile.mkdtemp(prefix=f"ps_pdf_{uuid.uuid4().hex[:8]}_")
    orig_name = Path(file.filename or "document.pdf").name
    stem = Path(orig_name).stem
    input_path = Path(work_dir) / "in.pdf"
    output_path = Path(work_dir) / f"{stem}_compressed.pdf"

    try:
        with input_path.open("wb") as out_f:
            shutil.copyfileobj(file.file, out_f)
        engine = _compress_pdf_file(input_path, output_path, mode)
    except Exception as exc:
        cleanup_dir(work_dir)
        raise HTTPException(status_code=500, detail=f"PDF compression failed: {exc}")

    return _build_response(
        original_path=input_path,
        compressed_path=output_path,
        download_name=f"{stem}_compressed.pdf",
        media_type="application/pdf",
        engine=engine,
        work_dir=work_dir,
        background_tasks=background_tasks,
    )


def _converted_response(
    output_path: Path,
    download_name: str,
    media_type: str,
    engine: str,
    orig_size: int,
    work_dir: str,
    background_tasks: BackgroundTasks,
) -> FileResponse:
    out_size = output_path.stat().st_size if output_path.exists() else 0
    background_tasks.add_task(cleanup_dir, work_dir)
    return FileResponse(
        path=str(output_path),
        media_type=media_type,
        filename=download_name,
        headers={
            "X-Original-Size": str(orig_size),
            "X-Compressed-Size": str(out_size),
            "X-Saved-Percent": "0.00",
            "X-Already-Optimized": "false",
            "X-Engine-Used": engine,
        },
    )


@app.post("/api/convert/pdf-to-word")
async def convert_pdf_to_word(
    background_tasks: BackgroundTasks,
    file: UploadFile = File(...),
) -> FileResponse:
    work_dir = tempfile.mkdtemp(prefix=f"ps_p2w_{uuid.uuid4().hex[:8]}_")
    orig_name = Path(file.filename or "document.pdf").name
    stem = Path(orig_name).stem
    input_path = Path(work_dir) / "in.pdf"
    output_path = Path(work_dir) / f"{stem}.docx"
    try:
        with input_path.open("wb") as out_f:
            shutil.copyfileobj(file.file, out_f)
        orig_size = input_path.stat().st_size
        engine = converters.pdf_to_word(input_path, output_path)
    except Exception as exc:
        cleanup_dir(work_dir)
        raise HTTPException(status_code=500, detail=f"PDF to Word failed: {exc}")
    return _converted_response(
        output_path,
        f"{stem}.docx",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        engine,
        orig_size,
        work_dir,
        background_tasks,
    )


@app.post("/api/convert/word-to-pdf")
async def convert_word_to_pdf(
    background_tasks: BackgroundTasks,
    file: UploadFile = File(...),
) -> FileResponse:
    work_dir = tempfile.mkdtemp(prefix=f"ps_w2p_{uuid.uuid4().hex[:8]}_")
    orig_name = Path(file.filename or "document.docx").name
    stem = Path(orig_name).stem
    input_path = Path(work_dir) / "in.docx"
    output_path = Path(work_dir) / f"{stem}.pdf"
    try:
        with input_path.open("wb") as out_f:
            shutil.copyfileobj(file.file, out_f)
        orig_size = input_path.stat().st_size
        engine = converters.word_to_pdf(input_path, output_path)
    except Exception as exc:
        cleanup_dir(work_dir)
        raise HTTPException(status_code=500, detail=f"Word to PDF failed: {exc}")
    return _converted_response(
        output_path,
        f"{stem}.pdf",
        "application/pdf",
        engine,
        orig_size,
        work_dir,
        background_tasks,
    )


@app.post("/api/convert/pptx-to-pdf")
async def convert_pptx_to_pdf(
    background_tasks: BackgroundTasks,
    file: UploadFile = File(...),
) -> FileResponse:
    work_dir = tempfile.mkdtemp(prefix=f"ps_ppt2p_{uuid.uuid4().hex[:8]}_")
    orig_name = Path(file.filename or "slides.pptx").name
    stem = Path(orig_name).stem
    input_path = Path(work_dir) / "in.pptx"
    output_path = Path(work_dir) / f"{stem}.pdf"
    try:
        with input_path.open("wb") as out_f:
            shutil.copyfileobj(file.file, out_f)
        orig_size = input_path.stat().st_size
        engine = converters.pptx_to_pdf(input_path, output_path)
    except Exception as exc:
        cleanup_dir(work_dir)
        raise HTTPException(status_code=500, detail=f"PowerPoint to PDF failed: {exc}")
    return _converted_response(
        output_path,
        f"{stem}.pdf",
        "application/pdf",
        engine,
        orig_size,
        work_dir,
        background_tasks,
    )


@app.post("/api/convert/pdf-to-pptx")
async def convert_pdf_to_pptx(
    background_tasks: BackgroundTasks,
    file: UploadFile = File(...),
) -> FileResponse:
    work_dir = tempfile.mkdtemp(prefix=f"ps_p2ppt_{uuid.uuid4().hex[:8]}_")
    orig_name = Path(file.filename or "document.pdf").name
    stem = Path(orig_name).stem
    input_path = Path(work_dir) / "in.pdf"
    output_path = Path(work_dir) / f"{stem}.pptx"
    try:
        with input_path.open("wb") as out_f:
            shutil.copyfileobj(file.file, out_f)
        orig_size = input_path.stat().st_size
        engine = converters.pdf_to_pptx(input_path, output_path)
    except Exception as exc:
        cleanup_dir(work_dir)
        raise HTTPException(status_code=500, detail=f"PDF to PowerPoint failed: {exc}")
    return _converted_response(
        output_path,
        f"{stem}.pptx",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        engine,
        orig_size,
        work_dir,
        background_tasks,
    )


@app.post("/api/convert/images-to-pdf")
async def convert_images_to_pdf(
    background_tasks: BackgroundTasks,
    files: list[UploadFile] = File(...),
    rotations: str = Form("[]"),
) -> FileResponse:
    if not files:
        raise HTTPException(status_code=400, detail="No images uploaded.")
    work_dir = tempfile.mkdtemp(prefix=f"ps_img2p_{uuid.uuid4().hex[:8]}_")
    output_path = Path(work_dir) / "images_combined.pdf"
    try:
        rot_list = json.loads(rotations) if rotations else []
        if not isinstance(rot_list, list):
            rot_list = []
        rot_ints = [int(x) for x in rot_list]
        saved_paths: list[Path] = []
        total_orig = 0
        for idx, uf in enumerate(files):
            ext = Path(uf.filename or f"img_{idx}.jpg").suffix or ".jpg"
            dest = Path(work_dir) / f"img_{idx:03d}{ext}"
            with dest.open("wb") as out_f:
                shutil.copyfileobj(uf.file, out_f)
            total_orig += dest.stat().st_size
            saved_paths.append(dest)
        engine = converters.images_to_pdf(saved_paths, rot_ints, output_path)
    except Exception as exc:
        cleanup_dir(work_dir)
        raise HTTPException(status_code=500, detail=f"Images to PDF failed: {exc}")
    return _converted_response(
        output_path,
        "PureShrink_Images.pdf",
        "application/pdf",
        engine,
        total_orig,
        work_dir,
        background_tasks,
    )


if __name__ == "__main__":
    import uvicorn

    ip = get_local_ip()
    print(f"PureShrink Hybrid Server & iPhone PWA running at: http://{ip}:8787")
    print(f"Open http://{ip}:8787 in iPhone Safari -> Share -> Add to Home Screen")
    print(f"Local health check: http://127.0.0.1:8787/api/health")
    uvicorn.run(app, host="0.0.0.0", port=8787)
