import logging
import re
import time
from pathlib import Path
from uuid import uuid4

import uvicorn
from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from fastapi.staticfiles import StaticFiles
from starlette.exceptions import HTTPException
from starlette.middleware.sessions import SessionMiddleware
from starlette.middleware.trustedhost import TrustedHostMiddleware

from ebook.admin.routes import web
from ebook.api.routes import api
from ebook.core.config import settings
from ebook.core.logging import configure

configure()
log = logging.getLogger("ebook")
app = FastAPI(title="Ebook")
app.include_router(api)
app.include_router(web)
app.mount("/static", StaticFiles(directory=Path(__file__).parent / "admin/static"))
app.add_middleware(
    SessionMiddleware,
    secret_key=settings.session_secret.get_secret_value(),
    session_cookie="ebook",
    https_only=settings.production,
    same_site="lax",
)
app.add_middleware(
    TrustedHostMiddleware,
    allowed_hosts=[h.strip() for h in settings.allowed_hosts.split(",")],
)


def error(request, status, detail, headers=None):
    codes = {
        401: "UNAUTHORIZED",
        403: "FORBIDDEN",
        404: "NOT_FOUND",
        409: "CONFLICT",
        422: "INVALID_INPUT",
        413: "TOO_LARGE",
        429: "RATE_LIMITED",
        503: "UNAVAILABLE",
    }
    return JSONResponse(
        {
            "code": codes.get(status, f"HTTP_{status}"),
            "detail": detail,
            "request_id": request.state.rid,
        },
        status_code=status,
        headers=headers,
    )


@app.exception_handler(HTTPException)
async def http(request, exc):
    return error(request, exc.status_code, exc.detail, exc.headers)


@app.exception_handler(RequestValidationError)
async def validation(request, exc):
    return error(request, 422, "请检查请求参数或必填字段")


@app.middleware("http")
async def trace(request: Request, call_next):
    start = time.monotonic()
    value = request.headers.get("X-Request-ID", "")
    request.state.rid = (
        value if re.fullmatch(r"[a-zA-Z0-9._-]{1,80}", value) else str(uuid4())
    )
    try:
        response = await call_next(request)
    except Exception as exc:  # noqa: BLE001
        log.error("request_id=%s exception=%s", request.state.rid, type(exc).__name__)
        response = error(request, 500, "内部服务错误")
    response.headers["X-Request-ID"] = request.state.rid
    fields = {
        "method": request.method,
        "path": request.url.path,
        "status": response.status_code,
        "ms": round(1000 * (time.monotonic() - start), 1),
        "request_id": request.state.rid,
    }
    log.info("request %s", fields, extra={"fields": fields})
    return response


def run():
    uvicorn.run(app, host=settings.host, port=settings.port, access_log=False)
