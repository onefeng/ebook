import argparse
import asyncio
import getpass
import secrets
import time
from collections import defaultdict, deque
from datetime import UTC, datetime
from typing import Annotated

from argon2 import PasswordHasher
from argon2.exceptions import VerificationError
from fastapi import Depends, HTTPException, Request
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from sqlalchemy import select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from ebook.core.config import settings
from ebook.db.session import database, sessions
from ebook.models import Admin

DB = Annotated[AsyncSession, Depends(database)]
hasher = PasswordHasher()
hits: dict[tuple, deque] = defaultdict(deque)


def limit(request: Request, kind: str, count: int):
    key = (kind, request.client.host if request.client else "")
    window = hits[key]
    now = time.monotonic()
    while window and now - window[0] > 60:
        window.popleft()
    if len(window) >= count:
        raise HTTPException(429, "操作频繁，请稍后重试")
    window.append(now)


def csrf_token(request: Request):
    return request.session.setdefault("csrf", secrets.token_urlsafe(32))


def check_csrf(request: Request, token: str):
    if not token or not secrets.compare_digest(
        token.encode(), csrf_token(request).encode()
    ):
        raise HTTPException(403, "表单已失效")


async def admin(request: Request):
    if not request.session.get("admin"):
        raise HTTPException(401, "请先登录")
    if request.method != "GET":
        check_csrf(request, request.headers.get("X-CSRF-Token", ""))


async def reader(
    auth: Annotated[
        HTTPAuthorizationCredentials | None, Depends(HTTPBearer(auto_error=False))
    ],
):
    if not auth or not secrets.compare_digest(
        auth.credentials.encode(), settings.reader_api_token.get_secret_value().encode()
    ):
        raise HTTPException(401, "阅读令牌无效", headers={"WWW-Authenticate": "Bearer"})


async def create(username: str, password: str):
    if not username.strip() or not password.strip():
        raise ValueError("用户名和密码不能为空")
    async with sessions.begin() as db:
        db.add(
            Admin(
                username=username.strip(),
                password_hash=await asyncio.to_thread(hasher.hash, password),
            )
        )


def cli():
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=["create"])
    parser.parse_args()
    try:
        asyncio.run(create(input("用户名: "), getpass.getpass("密码: ")))
    except IntegrityError:
        raise SystemExit("已存在管理员") from None


async def login(db: AsyncSession, request: Request, username: str, password: str):
    limit(request, "login", 5)
    account = await db.scalar(select(Admin))
    if account:
        try:
            await asyncio.to_thread(hasher.verify, account.password_hash, password)
            if account.username == username:
                account.last_login_at = datetime.now(UTC)
                await db.commit()
                request.session.clear()
                request.session["admin"] = str(account.id)
                return
        except VerificationError:
            pass
    raise HTTPException(401, "用户名或密码错误")
