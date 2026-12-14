import hashlib
import shutil
import tempfile
from pathlib import Path
from uuid import UUID

from fastapi import HTTPException, UploadFile
from PIL import Image

from ebook.core.config import settings

MIMES = {
    "epub": "application/epub+zip",
    "pdf": "application/pdf",
    "txt": "text/plain",
    "docx": "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "mobi": "application/x-mobipocket-ebook",
    "azw3": "application/vnd.amazon.mobi8-ebook",
}


def path(relative: str):
    root = settings.data_dir.resolve()
    target = (root / relative).resolve()
    if not target.is_relative_to(root / "books") or target == root / "books":
        raise ValueError("非法文件路径")
    return target


def probe():
    settings.data_dir.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryFile(dir=settings.data_dir) as f:
        f.write(b"ok")
        f.seek(0)
        if f.read() != b"ok":
            raise OSError()


def remove(book_id: UUID):
    folder = path(f"books/{book_id}")
    if folder.exists():
        shutil.rmtree(folder)


def validate(head: bytes, ext: str, mime: str):
    types = {MIMES.get(ext), "application/octet-stream", ""}
    if ext in ("azw3", "mobi"):
        types.update(
            [
                "application/x-mobipocket-ebook",
                "application/vnd.amazon.mobi8-ebook",
                "application/x-mobi8-ebook",
                "application/vnd.amazon.ebook",
            ]
        )
    if ext in ("epub", "docx"):
        types.add("application/zip")
    valid = {
        "epub": head.startswith(b"PK\x03\x04"),
        "docx": head.startswith(b"PK\x03\x04"),
        "pdf": head.startswith(b"%PDF-"),
        "txt": bool(head.strip())
        and b"\0" not in head
        and not head.startswith((b"PK\x03\x04", b"%PDF-")),
        "mobi": head[60:68] == b"BOOKMOBI",
        "azw3": head[60:68] == b"BOOKMOBI",
    }
    if mime.split(";")[0].lower() not in types or not valid.get(ext):
        raise HTTPException(422, "文件格式不符")


def webp(source: Path, target: Path):
    with Image.open(source, formats=["PNG", "JPEG", "WEBP"]) as img:
        if img.width * img.height > 25000000:
            raise ValueError("图片尺寸过大")
        img.thumbnail((800, 1200))
        img.convert("RGB").save(target, "WEBP")


def save(upload: UploadFile, relative: str, ext: str):
    target = path(relative)
    tmp = settings.data_dir / "tmp"
    tmp.mkdir(parents=True, exist_ok=True)
    target.parent.mkdir(parents=True, exist_ok=True)
    digest = hashlib.sha256()
    with tempfile.NamedTemporaryFile(dir=tmp, delete=False) as out:
        file = Path(out.name)
        try:
            while chunk := upload.file.read(1024 * 1024):
                if out.tell() + len(chunk) > settings.max_upload_mb * 1024**2:
                    raise HTTPException(413, "文件太大")
                if not out.tell() and ext != "cover":
                    validate(chunk[:8192], ext, upload.content_type or "")
                out.write(chunk)
                digest.update(chunk)
            if not out.tell():
                raise HTTPException(422, "文件为空")
            out.close()
            if ext == "cover":
                try:
                    webp(file, target)
                except ValueError, OSError, Image.DecompressionBombError:
                    raise HTTPException(422, "封面图片无效") from None
            else:
                file.replace(target)
            return digest.hexdigest()
        finally:
            file.unlink(missing_ok=True)
