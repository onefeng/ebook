import os
import re

import httpx
import pytest
from sqlalchemy import text
from sqlalchemy.engine import make_url

os.environ.setdefault("EBOOK_DATABASE_URL", "postgresql+psycopg://localhost/unused")
os.environ.setdefault("EBOOK_SESSION_SECRET", "test-session")
os.environ.setdefault("EBOOK_READER_API_TOKEN", "test-reader")


@pytest.fixture
async def client(tmp_path, monkeypatch):
    from ebook.core.config import settings
    from ebook.core.security import create, hits
    from ebook.db.session import engine
    from ebook.main import app

    db = make_url(settings.database_url.get_secret_value()).database
    if settings.env != "test" or not db or not db.endswith("_test"):
        pytest.skip("Set EBOOK_ENV=test and use an isolated migrated *_test database")
    monkeypatch.setattr(settings, "data_dir", tmp_path)
    hits.clear()
    async with engine.begin() as conn:
        await conn.execute(text("truncate admins,books,worker_heartbeat cascade"))
    await create("admin", "test-pass")
    async with httpx.AsyncClient(
        transport=httpx.ASGITransport(app=app), base_url="http://localhost"
    ) as c:
        yield c
    await engine.dispose()


def token(response):
    return re.findall('name="csrf" value="([^"]+)"', response.text)[0]


@pytest.fixture
async def auth(client):
    from ebook.core.config import settings

    c = client
    session = token(await c.get("/admin/"))
    assert (
        await c.post(
            "/admin/login",
            data={"username": "admin", "password": "test-pass", "csrf": session},
        )
    ).status_code == 303
    c.headers["X-CSRF-Token"] = token(await c.get("/admin/"))
    c.headers["Authorization"] = (
        "Bearer " + settings.reader_api_token.get_secret_value()
    )
    return c
