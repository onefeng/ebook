import asyncio
import logging
import tempfile
from datetime import UTC, datetime, timedelta
from pathlib import Path
from time import monotonic

from sqlalchemy import and_, or_, select

from ebook import storage
from ebook.core.config import settings
from ebook.db.session import sessions
from ebook.models import Book, Job
from ebook.worker import converters

log = logging.getLogger("ebook")


async def claim():
    now = datetime.now(UTC)
    stale = now - timedelta(seconds=settings.conversion_timeout_seconds + 120)
    async with sessions.begin() as db:
        job = await db.scalar(
            select(Job)
            .where(
                or_(
                    and_(Job.status == "queued", Job.available_at <= now),
                    and_(Job.status == "running", Job.locked_at < stale),
                )
            )
            .order_by(Job.available_at)
            .limit(1)
            .with_for_update(skip_locked=True)
        )
        if job is None:
            return
        book = await db.get(Book, job.book_id, with_for_update=True)
        if not book or (book.deleted_at and job.job_type != "cleanup"):
            await db.delete(job)
            return
        job.status = "running"
        job.locked_at = now
        job.attempts += 1
        if job.job_type == "convert":
            book.status = "processing"
        return job, book


async def finish(job, output=None, values=None, error=None):
    now = datetime.now(UTC)
    async with sessions.begin() as db:
        current = await db.get(Job, job.id, with_for_update=True)
        if (
            not current
            or current.locked_at != job.locked_at
            or current.status != "running"
        ):
            return
        book = await db.get(Book, current.book_id, with_for_update=True)
        if not book:
            return
        if book.deleted_at and current.job_type != "cleanup":
            await db.delete(current)
            return
        if error:
            current.last_error = error
            if current.attempts <= 3:
                current.status = "queued"
                current.available_at = now + timedelta(
                    seconds=5 * 2 ** (current.attempts - 1)
                )
                if current.job_type == "convert":
                    book.status = "pending"
                return
            current.status = "failed"
            current.finished_at = now
            if current.job_type == "convert":
                book.status = "failed"
                book.error_message = error
            return
        if current.job_type == "cleanup":
            await db.delete(book)
            return
        if output:
            assert values
            target = storage.path(values.get("reading_path") or values["cover_path"])
            if output != target:
                await asyncio.to_thread(output.replace, target)
        for key, value in (values or {}).items():
            setattr(book, key, value)
        if current.job_type == "convert":
            book.status = "ready"
            if not book.cover_path and book.source_format != "txt":
                db.add(Job(book_id=book.id, job_type="extract_cover"))
        current.status = "succeeded"
        current.finished_at = now
        current.last_error = None


async def once():
    pair = await claim()
    if not pair:
        return False
    job, book = pair
    start = monotonic()
    wait_ms = round((datetime.now(UTC) - job.available_at).total_seconds() * 1000)
    log.info(
        "processing %s format=%s job_id=%s book_id=%s attempt=%s queue_ms=%s",
        job.job_type,
        book.source_format,
        job.id,
        book.id,
        job.attempts,
        max(0, wait_ms),
    )
    try:
        if job.job_type == "cleanup":
            await asyncio.to_thread(storage.remove, book.id)
            await finish(job)
        else:
            tmp = settings.data_dir / "tmp"
            tmp.mkdir(parents=True, exist_ok=True)
            with tempfile.TemporaryDirectory(dir=tmp) as folder:
                handler = (
                    converters.convert
                    if job.job_type == "convert"
                    else converters.cover
                )
                await finish(job, *await handler(book, Path(folder)))
    except Exception as exc:  # noqa: BLE001
        reason = "文件损坏或格式不支持"
        if isinstance(exc, converters.ConversionError):
            reason = str(exc)
        elif isinstance(exc, TimeoutError):
            reason = "处理超时"
        elif isinstance(exc, OSError):
            reason = "无法访问文件或转换工具"
        log.warning(
            "job_id=%s book_id=%s failure=%s reason=%s",
            job.id,
            book.id,
            type(exc).__name__,
            reason,
        )
        await finish(job, error=reason)
    finally:
        log.info("job_id=%s elapsed_ms=%d", job.id, round((monotonic() - start) * 1000))
    return True
