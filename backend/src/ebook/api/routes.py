import asyncio
from email.utils import parsedate_to_datetime
from uuid import UUID

from fastapi import APIRouter, Depends, Form, HTTPException, Query, Request, UploadFile
from fastapi.responses import FileResponse, Response
from sqlalchemy import text
from sqlalchemy.exc import SQLAlchemyError

from ebook import storage
from ebook.core.security import DB, admin, limit, reader
from ebook.models import Progress
from ebook.repositories import books
from ebook.schemas import Details, Edit, Position, Saved
from ebook.services import books as service

api = APIRouter(prefix="/api/v1")
read = APIRouter(prefix="/books", dependencies=[Depends(reader)])
manage = APIRouter(prefix="/admin", dependencies=[Depends(admin)])


@api.get("/health/live")
async def live():
    return {"ok": True}


@api.get("/health/ready")
async def ready(db: DB):
    try:
        await db.execute(text("select 1"))
        await asyncio.to_thread(storage.probe)
    except OSError, SQLAlchemyError:
        raise HTTPException(503, "数据库或存储不可用") from None
    return {"ok": True}


@read.get("")
async def catalog(
    db: DB,
    limit: int = Query(20, ge=1, le=100),
    offset: int = Query(0, ge=0),
    query: str = "",
) -> list[Details]:
    return [
        Details.build(b, p) for b, p in await books.catalog(db, limit, offset, query)
    ]


@read.get("/{book_id}")
async def detail(db: DB, book_id: UUID) -> Details:
    return Details.build(await books.get(db, book_id), await db.get(Progress, book_id))


@read.get("/{book_id}/progress")
async def progress(db: DB, book_id: UUID) -> Saved | None:
    await books.get(db, book_id)
    row = await db.get(Progress, book_id)
    return Saved.model_validate(row) if row else None


@read.put("/{book_id}/progress")
async def save(db: DB, book_id: UUID, data: Position) -> Saved:
    return await service.progress(db, book_id, data)


async def resource(request, relative, mime, digest=None):
    if not relative:
        raise HTTPException(404, "资源不存在")
    path = storage.path(relative)
    try:
        stat = await asyncio.to_thread(path.stat)
    except FileNotFoundError:
        raise HTTPException(404, "资源不存在") from None
    response = FileResponse(path, stat_result=stat, media_type=mime)
    if digest:
        response.headers["etag"] = f'"{digest}"'
    etag = response.headers["etag"]
    tags = request.headers.get("if-none-match")
    match = tags and any(
        t.strip().removeprefix("W/") in ("*", etag) for t in tags.split(",")
    )
    if not tags and (date := request.headers.get("if-modified-since")):
        try:
            match = parsedate_to_datetime(date).timestamp() >= int(stat.st_mtime)
        except ValueError, TypeError, OverflowError:
            pass
    if match:
        return Response(
            status_code=304,
            headers={"etag": etag, "last-modified": response.headers["last-modified"]},
        )
    return response


@read.get("/{book_id}/download", response_class=FileResponse)
async def download(db: DB, book_id: UUID, request: Request):
    b = await books.get(db, book_id)
    return await resource(request, b.reading_path, b.mime_type, b.sha256)


@read.get("/{book_id}/cover", response_class=FileResponse)
async def cover(db: DB, book_id: UUID, request: Request):
    return await resource(
        request, (await books.get(db, book_id)).cover_path, "image/webp"
    )


def summary(book):
    return {"id": book.id, "status": book.status, "title": book.title}


@manage.post("/books", status_code=202)
async def upload(
    db: DB,
    request: Request,
    book_file: UploadFile,
    title: str = Form(),
    author: str | None = Form(None),
    cover_file: UploadFile | None = None,
):
    limit(request, "upload", 20)
    return summary(await service.upload(db, title, author, book_file, cover_file))


@manage.patch("/books/{book_id}")
async def edit(db: DB, book_id: UUID, data: Edit):
    return summary(await service.edit(db, book_id, data))


@manage.delete("/books/{book_id}", status_code=204)
async def delete(db: DB, book_id: UUID):
    await service.delete(db, book_id)


@manage.post("/books/{book_id}/retry", status_code=202)
async def retry(db: DB, book_id: UUID):
    await service.retry(db, book_id)


@manage.get("/jobs")
async def jobs(db: DB):
    return await books.jobs(db)


api.include_router(read)
api.include_router(manage)
