"""Netflix Connect Server - application entry point.

FastAPI app that coordinates the watch-together experience between two users
(browser extension + Fire TV app) over a WebSocket-first event bus with SSE
fallback. Runs behind an always-on cloudflared sidecar; it is never exposed
directly to the internet.
"""

import sys
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import FastAPI, Request
from fastapi.middleware.cors import CORSMiddleware
from starlette.middleware.trustedhost import TrustedHostMiddleware

_server_dir = Path(__file__).parent
if str(_server_dir) not in sys.path:
    sys.path.insert(0, str(_server_dir))

from config import settings
from bus import bus
import devices
from routes import (
    commands_router,
    dashboard_router,
    events_router,
    invites_router,
    library_router,
    navigation_router,
    pairing_router,
    device_ops_router,
    sync_router,
    telemetry_router,
)

# ---------------------------------------------------------------------------
# CORS: streaming sites (content script fetches) + our own extension IDs only.
# Auth is a Bearer header, so cross-origin credentials (cookies) are never sent.
# ---------------------------------------------------------------------------

_SITES = r"(netflix\.com|youtube\.com|primevideo\.com|amazon\.com|hulu\.com|peacocktv\.com|disneyplus\.com|max\.com)"
_ext = "|".join(settings.extension_ids) or "(?!)"
ALLOWED_ORIGIN_REGEX = rf"^https://([a-z0-9-]+\.)?{_SITES}$|^chrome-extension://({_ext})$"


@asynccontextmanager
async def lifespan(app: FastAPI):
    devices.init_devices_table()
    from routes.device_ops import init_logs_table
    init_logs_table()
    yield


app = FastAPI(
    title="Netflix Connect API",
    version="2.0.0",
    lifespan=lifespan,
    docs_url=None if settings.production else "/docs",
    redoc_url=None,
    openapi_url=None if settings.production else "/openapi.json",
)


@app.middleware("http")
async def security_headers(request: Request, call_next):
    response = await call_next(request)
    h = response.headers
    h.setdefault("Strict-Transport-Security", "max-age=31536000; includeSubDomains")
    h.setdefault("X-Content-Type-Options", "nosniff")
    h.setdefault("X-Frame-Options", "DENY")
    h.setdefault("Referrer-Policy", "no-referrer")
    h.setdefault("Permissions-Policy", "camera=(), microphone=(), geolocation=()")
    h.setdefault("Cross-Origin-Opener-Policy", "same-origin")
    if request.url.path.startswith("/dashboard"):
        h.setdefault(
            "Content-Security-Policy",
            "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; "
            "font-src https://fonts.gstatic.com; img-src 'self' data: https:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'",
        )
        h.setdefault("Cache-Control", "no-store")
    return response


app.add_middleware(
    CORSMiddleware,
    allow_origin_regex=ALLOWED_ORIGIN_REGEX,
    allow_methods=["GET", "POST", "DELETE", "OPTIONS"],
    allow_headers=["Authorization", "Content-Type", "X-API-Key"],
    allow_credentials=False,
    max_age=600,
)

_public_host = settings.public_origin.split("://", 1)[-1]
app.add_middleware(
    TrustedHostMiddleware,
    allowed_hosts=[_public_host, "localhost", "127.0.0.1", "app", "netflix-connect"],
)

for router in (
    pairing_router,
    device_ops_router,
    telemetry_router,
    sync_router,
    commands_router,
    navigation_router,
    invites_router,
    library_router,
    events_router,
    dashboard_router,
):
    app.include_router(router)


@app.get("/health")
async def health_check():
    return {"status": "ok"}


if __name__ == "__main__":
    import uvicorn

    uvicorn.run(app, host=settings.host, port=settings.port, reload=False, proxy_headers=True)
