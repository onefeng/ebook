from datetime import UTC, datetime, timedelta
from io import BytesIO

import pytest
from pydantic import ValidationError
from pypdf import PdfWriter
from sqlalchemy import update

from ebook.core.config import Settings
from ebook.db.session import sessions
from ebook.models import Job
from ebook.worker import converters
from ebook.worker.jobs import claim, finish, once


def test_production():
    with pytest.raises(ValidationError):
        Settings.model_validate(
            {
                "env": "production",
                "session_secret": "change-me",
                "reader_api_token": "change-me",
            }
        )


async def test_hosts_and_storage(client, monkeypatch):
    from ebook import storage

    def unavailable():
        raise OSError()

    monkeypatch.setattr(storage, "probe", unavailable)
    assert (await client.get("/api/v1/health/ready")).status_code == 503
    assert (await client.get("/api/v1/health/live")).status_code == 200
    assert (await client.get("/admin/", headers={"Host": "invalid"})).status_code == 400


async def test_pdf(auth):
    data = BytesIO()
    writer = PdfWriter()
    writer.add_blank_page(400, 600)
    writer.add_blank_page(400, 600)
    writer.write(data)
    r = await auth.post(
        "/api/v1/admin/books",
        data={"title": "PDF"},
        files={"book_file": ("paper.pdf", data.getvalue())},
    )
    assert await once()
    url = "/api/v1/books/" + r.json()["id"]
    result = await auth.get(url + "/download")
    assert (
        result.content == data.getvalue()
        and result.headers["content-type"] == "application/pdf"
    )
    assert (await auth.get(url + "/cover")).status_code == 404


async def test_stale_lease(auth, monkeypatch):
    async def timeout(*args):
        raise TimeoutError()

    monkeypatch.setattr(converters, "execute", timeout)
    await auth.post(
        "/api/v1/admin/books",
        data={"title": "test"},
        files={"book_file": ("book.mobi", b"x" * 60 + b"BOOKMOBI")},
    )
    pair = await claim()
    assert pair
    job, _ = pair
    async with sessions.begin() as db:
        await db.execute(
            update(Job).values(locked_at=datetime.now(UTC) - timedelta(days=1))
        )
    assert await once()
    await finish(job, error="outdated")
    info = (await auth.get("/api/v1/admin/jobs")).json()[0]
    assert info["attempts"] == 2 and info["last_error"] == "处理超时"


async def test_bad_image(auth):
    result = await auth.post(
        "/api/v1/admin/books",
        data={"title": "test"},
        files={"book_file": ("book.txt", b"hello"), "cover_file": ("bad.png", b"oops")},
    )
    assert result.status_code == 422
    assert (await auth.get("/api/v1/admin/jobs")).json() == []


async def test_rate_limits(client):
    import re

    page = await client.get("/admin/")
    csrf = re.findall('name="csrf" value="([^"]+)"', page.text)[0]
    for i in range(6):
        result = await client.post(
            "/admin/login",
            data={"username": "admin", "password": "wrong", "csrf": csrf},
        )
        assert result.status_code == (401 if i < 5 else 429)


async def test_upload_limit(auth):
    for i in range(21):
        response = await auth.post(
            "/api/v1/admin/books",
            files={"book_file": ("bad.exe", b"bad")},
            data={"title": "test"},
        )
        assert response.status_code == (422 if i < 20 else 429)
