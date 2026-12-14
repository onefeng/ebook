from pathlib import Path
from uuid import UUID

from fastapi import APIRouter, Depends, Form, HTTPException, Request, UploadFile
from fastapi.responses import RedirectResponse
from fastapi.templating import Jinja2Templates

from ebook.core.security import DB, check_csrf, csrf_token, limit, login
from ebook.repositories.books import overview
from ebook.schemas import Edit
from ebook.services import books

web = APIRouter(prefix="/admin", include_in_schema=False)
templates = Jinja2Templates(directory=Path(__file__).parent / "templates")


async def authorized(request: Request, csrf: str = Form()):
    if not request.session.get("admin"):
        raise HTTPException(401, "请先登录")
    check_csrf(request, csrf)


forms = APIRouter(dependencies=[Depends(authorized)])


def home():
    return RedirectResponse("/admin/", 303)


@web.get("/")
async def index(request: Request, db: DB, status: str = ""):
    context = {"csrf": csrf_token(request)}
    page = "login.html"
    if request.session.get("admin"):
        context.update(await overview(db, status))
        page = "status.html" if request.headers.get("HX-Request") else "index.html"
    return templates.TemplateResponse(request, page, context)


@web.post("/login")
async def sign_in(
    db: DB,
    request: Request,
    username: str = Form(),
    password: str = Form(),
    csrf: str = Form(),
):
    check_csrf(request, csrf)
    await login(db, request, username, password)
    return home()


@forms.post("/logout")
async def sign_out(request: Request):
    request.session.clear()
    return home()


@forms.post("/upload")
async def upload(
    request: Request,
    db: DB,
    book_file: UploadFile,
    cover_file: UploadFile | str | None = None,
    title: str = Form(),
    author: str = Form(""),
):
    limit(request, "upload", 20)
    await books.upload(
        db,
        title,
        author,
        book_file,
        None if isinstance(cover_file, str) else cover_file,
    )
    return home()


@forms.post("/{book_id}/edit")
async def edit(
    db: DB,
    book_id: UUID,
    title: str = Form(),
    author: str = Form(""),
    description: str = Form(""),
):
    await books.edit(
        db, book_id, Edit(title=title, author=author, description=description)
    )
    return home()


@forms.post("/{book_id}/retry")
async def retry(db: DB, book_id: UUID):
    await books.retry(db, book_id)
    return home()


@forms.post("/{book_id}/delete")
async def delete(db: DB, book_id: UUID):
    await books.delete(db, book_id)
    return home()


web.include_router(forms)
