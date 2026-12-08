"""Storing uploaded files: checksum, type sniffing, thumbnails, photo dates. Postgres keeps only
metadata and paths; the bytes live under HOMEBRAIN_FILES_DIR."""
import datetime as dt
import hashlib
import io
import logging
import mimetypes
import os
import shutil
import subprocess
import tempfile
import uuid

from .config import settings

log = logging.getLogger("homebrain.files")

MAGIC = [
    (b"\xff\xd8\xff", "image/jpeg"),
    (b"\x89PNG\r\n\x1a\n", "image/png"),
    (b"GIF87a", "image/gif"),
    (b"GIF89a", "image/gif"),
    (b"%PDF-", "application/pdf"),
]

EXT = {"image/jpeg": ".jpg", "image/png": ".png", "image/gif": ".gif", "image/webp": ".webp",
       "image/heic": ".heic", "application/pdf": ".pdf"}


def sniff(data, filename=""):
    head = data[:32]
    for sig, mime in MAGIC:
        if head.startswith(sig):
            return mime
    if head[:4] == b"RIFF" and head[8:12] == b"WEBP":
        return "image/webp"
    if head[4:12] in (b"ftypheic", b"ftypheix", b"ftypmif1", b"ftyphevc"):
        return "image/heic"
    guess, _ = mimetypes.guess_type(filename or "")
    return guess or "application/octet-stream"


def safe_name(name):
    base = os.path.basename(str(name or "")).strip().replace("\x00", "")
    return base[:200] or "file"


def checksum(data):
    return hashlib.sha256(data).hexdigest()


def write_file(data, mime):
    now = dt.datetime.now()
    rel = os.path.join(now.strftime("%Y"), now.strftime("%m"), uuid.uuid4().hex + EXT.get(mime, ".bin"))
    full = os.path.join(settings.files_dir, rel)
    os.makedirs(os.path.dirname(full), exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=os.path.dirname(full))
    with os.fdopen(fd, "wb") as f:
        f.write(data)
    os.replace(tmp, full)
    return rel


def full_path(rel):
    """Absolute path for a stored relative path, refusing anything that escapes files_dir."""
    if not rel:
        return ""
    root = os.path.realpath(settings.files_dir)
    p = os.path.realpath(os.path.join(root, rel))
    if p != root and not p.startswith(root + os.sep):
        return ""
    return p


def photo_taken_at(data):
    """EXIF DateTimeOriginal, if the photo has one."""
    try:
        from PIL import Image
        img = Image.open(io.BytesIO(data))
        exif = img.getexif()
        raw = exif.get_ifd(0x8769).get(36867) or exif.get(306)
        if raw:
            return dt.datetime.strptime(str(raw).strip()[:19], "%Y:%m:%d %H:%M:%S")
    except Exception:
        pass
    return None


def make_thumbnail(rel, mime):
    """512 px JPEG next to the file (thumbs/...). Images via Pillow, PDFs via pdftoppm's first
    page. Returns the thumbnail's relative path, or None."""
    src = full_path(rel)
    if not src:
        return None
    thumb_rel = os.path.join("thumbs", os.path.splitext(rel)[0] + ".jpg")
    dst = full_path(thumb_rel)
    if not dst:
        return None
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    try:
        from PIL import Image, ImageOps
        if mime.startswith("image/"):
            with Image.open(src) as img:
                img = ImageOps.exif_transpose(img)
                img.thumbnail((512, 512))
                img.convert("RGB").save(dst, "JPEG", quality=80)
            return thumb_rel
        if mime == "application/pdf" and shutil.which("pdftoppm"):
            with tempfile.TemporaryDirectory() as td:
                out = os.path.join(td, "p")
                subprocess.run(["pdftoppm", "-f", "1", "-l", "1", "-jpeg", "-scale-to", "512", src, out],
                               check=True, timeout=60, capture_output=True)
                pages = sorted(os.listdir(td))
                if pages:
                    shutil.move(os.path.join(td, pages[0]), dst)
                    return thumb_rel
    except Exception:
        log.warning("thumbnail failed for %s", rel, exc_info=True)
    return None


def pdf_text(rel):
    src = full_path(rel)
    if not src or not shutil.which("pdftotext"):
        return ""
    try:
        r = subprocess.run(["pdftotext", "-layout", "-l", "30", src, "-"], capture_output=True, timeout=120)
        return r.stdout.decode("utf-8", errors="replace").strip()
    except Exception:
        log.warning("pdftotext failed for %s", rel, exc_info=True)
        return ""
