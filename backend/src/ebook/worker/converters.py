import asyncio
import hashlib
import os
import shutil
import signal
import zipfile
from pathlib import Path, PurePosixPath

from defusedxml.ElementTree import fromstring
from pypdf import PdfReader

from ebook.core.config import settings
from ebook.storage import MIMES, path, webp


class ConversionError(Exception):
    pass


def archive(file: Path, docx=False):
    with zipfile.ZipFile(file) as z:
        if (
            len(z.infolist()) > 30000
            or sum(i.file_size for i in z.infolist())
            > settings.max_upload_mb * 4 * 1024**2
        ):
            raise ConversionError("解压大小或文件数超限")
        for i in z.infolist():
            p = PurePosixPath(i.filename)
            if (
                p.is_absolute()
                or ".." in p.parts
                or "\\" in i.filename
                or (i.external_attr >> 16) & 0o170000 == 0o120000
            ):
                raise ConversionError("归档路径无效")
        if z.testzip():
            raise ConversionError("归档校验失败")

        def xml(name):
            if z.getinfo(name).file_size > 16 * 1024**2:
                raise ConversionError("XML 过大")
            return fromstring(z.read(name))

        if docx:
            xml("word/document.xml")
            return
        if (
            z.getinfo("mimetype").file_size != 20
            or z.read("mimetype") != b"application/epub+zip"
        ):
            raise ConversionError("EPUB 类型无效")
        root = xml("META-INF/container.xml").find(".//{*}rootfile")
        if root is None or xml(root.attrib["full-path"]).find(".//{*}itemref") is None:
            raise ConversionError("EPUB 缺少阅读顺序")


def prepare(src, work, ext):
    if ext == "docx":
        archive(src, True)
    if ext == "txt":
        target = work / "text.txt"
        for encoding in ("utf-8-sig", "gb18030"):
            try:
                with (
                    src.open(encoding=encoding) as f,
                    target.open("w", encoding="utf-8") as out,
                ):
                    shutil.copyfileobj(f, out)
                return target
            except UnicodeError:
                continue
        raise ConversionError("无法识别文本编码")
    return src


def inspect_file(file: Path, fmt):
    if file.stat().st_size > settings.max_upload_mb * 1024**2:
        raise ConversionError("阅读文件过大")
    if fmt == "epub":
        archive(file)
    else:
        pdf = PdfReader(file)
        if pdf.is_encrypted or not len(pdf.pages):
            raise ConversionError("PDF 加密或无页面")
    with file.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


async def execute(*args):
    try:
        process = await asyncio.create_subprocess_exec(
            *args,
            stdout=asyncio.subprocess.DEVNULL,
            stderr=asyncio.subprocess.DEVNULL,
            start_new_session=True,
        )
    except FileNotFoundError as exc:
        raise ConversionError(
            f"找不到 {args[0]}，请安装 Calibre 并检查 worker 的 PATH"
        ) from exc
    try:
        await asyncio.wait_for(process.wait(), settings.conversion_timeout_seconds)
    finally:
        if process.returncode is None:
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            await process.wait()
    if process.returncode:
        raise ConversionError("转换工具无法读取此文件")


async def convert(book, work):
    src = path(book.original_path)
    ext = book.source_format
    fmt = "pdf" if ext == "pdf" else "epub"
    file = src
    if ext not in ("pdf", "epub"):
        prepared = await asyncio.to_thread(prepare, src, work, ext)
        file = work / "reading.epub"
        options = ["--input-encoding", "utf-8"] if ext == "txt" else []
        await execute("ebook-convert", prepared, file, "--title", book.title, *options)
    digest = await asyncio.to_thread(inspect_file, file, fmt)
    return file, {
        "reading_format": fmt,
        "mime_type": MIMES[fmt],
        "sha256": digest,
        "file_size": file.stat().st_size,
        "reading_path": book.original_path
        if file == src
        else f"books/{book.id}/reading.epub",
    }


async def cover(book, work):
    raw = work / "image.jpg"
    await execute("ebook-meta", path(book.reading_path), "--get-cover", raw)
    if not raw.exists():
        return None, {}
    file = work / "cover.webp"
    await asyncio.to_thread(webp, raw, file)
    return file, {"cover_path": f"books/{book.id}/cover.webp"}
