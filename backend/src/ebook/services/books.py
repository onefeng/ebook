import asyncio
from datetime import UTC, datetime
from pathlib import Path
from uuid import uuid4

from fastapi import HTTPException
from sqlalchemy import func
from sqlalchemy.dialects.postgresql import insert

from ebook import storage
from ebook.models import Book, Job, Progress
from ebook.repositories import books
from ebook.schemas import Edit, Position


def title_of(title):
    if not title or not title.strip():
        raise HTTPException(422, "书名不能为空")
    return title.strip()


async def upload(db, title, author, file, cover):
    title = title_of(title)
    book_id = uuid4()
    name = file.filename or ""
    ext = Path(name).suffix[1:].lower()
    if ext not in storage.MIMES:
        raise HTTPException(422, "不支持的格式")
    folder = f"books/{book_id}"
    book = Book(
        id=book_id,
        title=title,
        author=author,
        source_format=ext,
        original_filename=name,
        original_path=f"{folder}/original.{ext}",
    )
    try:
        await asyncio.to_thread(storage.save, file, book.original_path, ext)
        if cover and cover.filename:
            book.cover_path = f"{folder}/cover.webp"
            assert book.cover_path
            await asyncio.to_thread(storage.save, cover, book.cover_path, "cover")
        db.add(book)
        await db.flush()
        db.add(Job(book_id=book_id, job_type="convert"))
        await db.commit()
    except Exception:
        await db.rollback()
        await asyncio.to_thread(storage.remove, book_id)
        raise
    return book


async def edit(db, book_id, data: Edit):
    book = await books.get(db, book_id, True)
    for field, value in data.model_dump(exclude_unset=True).items():
        setattr(book, field, title_of(value) if field == "title" else value)
    await db.commit()
    return book


async def retry(db, book_id):
    book = await books.get(db, book_id, True)
    if book.status != "failed":
        raise HTTPException(409, "仅可重试失败的图书")
    book.status = "pending"
    book.error_message = None
    db.add(Job(book_id=book.id, job_type="convert"))
    await db.commit()


async def delete(db, book_id):
    book = await books.get(db, book_id, True)
    book.deleted_at = datetime.now(UTC)
    db.add(Job(book_id=book.id, job_type="cleanup"))
    await db.commit()


async def progress(db, book_id, data: Position):
    await books.get(db, book_id)
    values = data.model_dump()
    stmt = (
        insert(Progress)
        .values(book_id=book_id, **values)
        .on_conflict_do_update(
            index_elements=[Progress.book_id],
            set_={**values, "updated_at": func.clock_timestamp()},
        )
        .returning(Progress)
    )
    saved = await db.scalar(stmt)
    await db.commit()
    return saved
