import asyncio
import hashlib
import io
import shutil
import zipfile

import pytest
from PIL import Image
from sqlalchemy import func, update
from sqlalchemy.exc import IntegrityError

from ebook.core.security import create
from ebook.db.session import sessions
from ebook.models import Job
from ebook.storage import path
from ebook.worker.jobs import claim, finish, once
from ebook.worker.main import heartbeat

admin = "/api/v1/admin/books"
books = "/api/v1/books"


def epub():
    data = io.BytesIO()
    with zipfile.ZipFile(data, "w") as z:
        z.writestr("mimetype", "application/epub+zip")
        z.writestr(
            "META-INF/container.xml",
            '<container><rootfiles><rootfile full-path="package.opf"/></rootfiles></container>',
        )
        z.writestr(
            "package.opf",
            '<package><manifest><item id="one" href="one.xhtml"/></manifest><spine><itemref idref="one"/></spine></package>',
        )
        z.writestr("one.xhtml", "<html><body>正文</body></html>")
    return data.getvalue()


def files():
    data = io.BytesIO()
    Image.new("RGB", (900, 1400), "red").save(data, "PNG")
    return {
        "book_file": ("demo.epub", epub()),
        "cover_file": ("cover.png", data.getvalue()),
    }


async def test_auth(client):
    with pytest.raises(IntegrityError):
        await create("other", "secret")
    assert (await client.get("/api/v1/health/ready")).status_code == 200
    assert (await client.get("/api/v1/health/live")).status_code == 200
    r = await client.get(books, headers={"X-Request-ID": "demo"})
    assert r.status_code == 401 and r.json()["request_id"] == "demo"
    assert (
        await client.get(
            "/api/v1/admin/jobs", headers={"Authorization": "Bearer test-reader"}
        )
    ).status_code == 401


async def test_flow(auth):
    c = auth
    await heartbeat()
    assert (
        await c.post(
            "/admin/upload", data={"title": "中文", "csrf": "bad"}, files=files()
        )
    ).status_code == 403
    assert (await c.post(admin, data={"title": "  "}, files=files())).status_code == 422
    f = files()
    r = await c.post(admin, data={"title": "第一本"}, files=f)
    assert r.status_code == 202, r.text
    key = r.json()["id"]
    url = books + "/" + key
    assert (await c.get(books)).json() == []
    assert (await c.get(url)).status_code == 404
    assert await once()
    assert (await c.get(books + "?query=第一&limit=1")).json()[0]["title"] == "第一本"
    assert (await c.get(books + "?offset=1")).json() == []
    details = (await c.get(url)).json()
    assert details["progress"] is None
    cover = await c.get(url + "/cover")
    assert Image.open(io.BytesIO(cover.content)).width <= 800
    link = url + "/download"
    r = await c.get(link)
    assert r.content == f["book_file"][1]
    assert hashlib.sha256(r.content).hexdigest() == details["sha256"]
    for field, name in [
        ("etag", "If-None-Match"),
        ("last-modified", "If-Modified-Since"),
    ]:
        assert (await c.get(link, headers={name: r.headers[field]})).status_code == 304
    left, right = [
        await c.get(link, headers={"Range": "bytes=" + part})
        for part in ("0-10", "11-")
    ]
    assert (
        left.status_code == right.status_code == 206
        and left.content + right.content == r.content
    )
    assert (await c.get(link, headers={"Range": "bytes=9999999-"})).status_code == 416
    progress = url + "/progress"
    assert (await c.get(progress)).json() is None
    last = None
    for value in (0, 0.75, 1, 1.1, -1):
        body = {
            "locator": {"href": "chapter", "x": {"未知": 1}},
            "total_progression": value,
        }
        saved = await c.put(progress, json=body)
        if 0 <= value <= 1:
            assert saved.status_code == 200, saved.text
            assert last is None or saved.json()["updated_at"] > last
            last = saved.json()["updated_at"]
            assert (await c.get(progress)).json()["locator"] == body["locator"]
        else:
            assert saved.status_code == 422
    assert (await c.patch(admin + "/" + key, json={"title": "新书"})).json()[
        "title"
    ] == "新书"
    assert (await c.delete(admin + "/" + key)).status_code == 204
    assert (await c.get(link)).status_code == 404
    assert await once()
    assert not path("books/" + key).exists()


async def test_recovery(auth):
    c = auth
    r = await c.post(
        admin,
        files={"book_file": ("bad.epub", b"PK\x03\x04bad")},
        data={"title": "坏书"},
    )
    key = r.json()["id"]
    claims = await asyncio.gather(claim(), claim())
    assert claims.count(None) == 1
    job, _book = next(x for x in claims if x)
    await finish(job, error="bad")
    for _ in range(3):
        async with sessions.begin() as db:
            await db.execute(update(Job).values(available_at=func.now()))
        assert await once()
    assert "文件损坏" in (await c.get("/admin/")).text
    retry = f"{admin}/{key}/retry"
    assert (await c.post(retry)).status_code == 202
    assert (await c.post(retry)).status_code == 409
    job, _book = await claim()
    await c.delete(admin + "/" + key)
    await finish(job)
    assert await once()
    assert (await c.get(books)).json() == []


async def test_web(auth):
    c = auth
    data = {"csrf": c.headers["X-CSRF-Token"], "title": "网页上传"}
    assert (await c.post("/admin/upload", data=data, files=files())).status_code == 303
    assert await once()
    key = (await c.get(books)).json()[0]["id"]
    data["title"] = "编辑后"
    assert (await c.post(f"/admin/{key}/edit", data=data)).status_code == 303
    assert "编辑后" in (await c.get("/admin/?status=ready")).text
    assert (await c.post(f"/admin/{key}/delete", data=data)).status_code == 303
    assert (await c.post("/admin/logout", data=data)).status_code == 303
    assert (await c.get("/api/v1/admin/jobs")).status_code == 401


@pytest.mark.parametrize("encoding", ["utf-8-sig", "utf-8", "gb18030"])
async def test_txt_without_calibre(auth, encoding, monkeypatch):
    monkeypatch.setenv("PATH", "")
    c = auth
    r = await c.post(
        admin,
        files={"book_file": ("hello.txt", "中文正文".encode(encoding))},
        data={"title": "一本书"},
    )
    assert await once()
    assert not await once()
    data = await c.get(books + "/" + r.json()["id"] + "/download")
    assert data.status_code == 200, (await c.get("/api/v1/admin/jobs")).text
    with zipfile.ZipFile(io.BytesIO(data.content)) as z:
        assert any(
            "中文正文".encode() in z.read(n) for n in z.namelist() if n.endswith("html")
        )


@pytest.mark.skipif(not shutil.which("ebook-convert"), reason="requires Calibre")
@pytest.mark.parametrize("ext", ["docx", "mobi", "azw3"])
async def test_extended_formats(auth, tmp_path, ext):
    import subprocess

    from ebook.worker.converters import archive

    source = tmp_path / "source.html"
    Image.new("RGB", (120, 140), "red").save(tmp_path / "picture.png")
    source.write_text(
        '<html><head><meta charset="utf-8"><title>原名</title></head><body><h1>第一章</h1><p>中文正文</p><img src="picture.png"><h1>第二章</h1><p>第二章内容</p></body></html>',
        encoding="utf-8",
    )
    original = tmp_path / ("source." + ext)
    await asyncio.to_thread(
        subprocess.run,
        [
            "ebook-convert",
            str(source),
            str(original),
            "--input-encoding",
            "utf-8",
            "--level1-toc",
            "//h:h1",
        ],
        check=True,
        timeout=60,
    )
    with original.open("rb") as f:
        response = await auth.post(
            admin, data={"title": "指定书名"}, files={"book_file": f}
        )
    assert response.status_code == 202, response.text
    assert await once()
    book = (await auth.get(books)).json()[0]
    assert book["title"] == "指定书名"
    converted = tmp_path / "reading.epub"
    converted.write_bytes((await auth.get(book["download_url"])).content)
    archive(converted)
    with zipfile.ZipFile(converted) as z:
        body = b"".join(z.read(n) for n in z.namelist() if n.endswith("html"))
        assert "中文正文".encode() in body
        assert "第二章".encode() in body
        if ext == "docx":
            assert b"<img" in body
        else:
            assert any(
                n.endswith(".ncx") and "第一章".encode() in z.read(n)
                for n in z.namelist()
            )


@pytest.mark.parametrize("ext", ["docx", "mobi", "azw3", "pdf"])
async def test_damaged_source(auth, ext, monkeypatch):
    from ebook.worker import converters

    async def broken(*args):
        raise converters.ConversionError("转换失败")

    monkeypatch.setattr(converters, "execute", broken)
    header = {"docx": b"PK\x03\x04", "pdf": b"%PDF-"}.get(ext, b"x" * 60 + b"BOOKMOBI")
    response = await auth.post(
        admin, data={"title": "损坏图书"}, files={"book_file": ("bad." + ext, header)}
    )
    assert response.status_code == 202, response.text
    assert await once()
    assert (await auth.get(books)).json() == []
    assert (await auth.get("/api/v1/admin/jobs")).json()[0]["last_error"]
