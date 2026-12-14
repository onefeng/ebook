from fastapi import HTTPException
from sqlalchemy import func, select

from ebook.models import Book, Heartbeat, Job, Progress

visible = select(Book).where(Book.deleted_at.is_(None))
ready = visible.where(Book.status == "ready")


async def get(db, book_id, manage=False):
    stmt = visible.with_for_update() if manage else ready
    book = await db.scalar(stmt.where(Book.id == book_id))
    if not book:
        raise HTTPException(404, "图书不存在")
    return book


async def catalog(db, limit, offset, query):
    stmt = ready.add_columns(Progress).outerjoin(Progress)
    if query:
        stmt = stmt.where(
            Book.title.icontains(query, autoescape=True)
            | Book.author.icontains(query, autoescape=True)
        )
    return await db.execute(
        stmt.order_by(Book.created_at.desc(), Book.id).limit(limit).offset(offset)
    )


async def overview(db, status):
    stmt = visible.where(Book.status == status) if status else visible
    books = await db.scalars(stmt.order_by(Book.created_at.desc()))
    count = await db.scalar(
        select(func.count()).select_from(Job).where(Job.status == "queued")
    )
    return {
        "books": books.all(),
        "queued": count,
        "heartbeat": await db.get(Heartbeat, "conversion"),
        "status": status,
    }


async def jobs(db):
    return (
        await db.scalars(select(Job).order_by(Job.created_at.desc()).limit(100))
    ).all()
