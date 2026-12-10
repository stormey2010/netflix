"""Device logs (stored server-side) and over-the-air app updates for the Fire TV app."""

import hashlib
import json
import re
import time
from pathlib import Path
from typing import Any

from fastapi import APIRouter, Depends, HTTPException, Request, status
from fastapi.responses import FileResponse, HTMLResponse, RedirectResponse
from pydantic import BaseModel, Field

import ratelimit
from auth import Principal, has_dashboard_session, require_dashboard, require_principal
from config import settings
from database import get_db

router = APIRouter(tags=["device-ops"])

MAX_LOG_ROWS = 50_000
APK_DIR = Path(settings.db_path).parent / "apk"

# Scrub anything that looks like a credential before it is stored.
_SECRET_RE = re.compile(r"(nct_[A-Za-z0-9_\-]+|Bearer\s+\S+|\"(token|password|poll_secret)\"\s*:\s*\"[^\"]*\")", re.I)


def init_logs_table() -> None:
    with get_db() as conn:
        conn.execute("""
            CREATE TABLE IF NOT EXISTS device_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                received_at REAL NOT NULL,
                ts REAL,
                device_id TEXT,
                device_name TEXT,
                user TEXT,
                app_version TEXT,
                level TEXT NOT NULL,
                tag TEXT,
                msg TEXT NOT NULL
            )
        """)
        conn.execute("CREATE INDEX IF NOT EXISTS idx_device_logs_level ON device_logs(level, id)")


class LogEntry(BaseModel):
    ts: float | None = None
    level: str = Field("I", pattern="^(V|D|I|W|E|CRASH)$")
    tag: str = Field("", max_length=64)
    msg: str = Field(..., max_length=8000)


class LogBatch(BaseModel):
    app_version: str = Field("", max_length=32)
    entries: list[LogEntry] = Field(..., max_length=200)


@router.post("/logs")
def upload_logs(batch: LogBatch, request: Request, principal: Principal = Depends(require_principal)) -> dict[str, Any]:
    ratelimit.check("logs", request, limit=60, window_s=60)
    d = principal.device
    now = time.time()
    rows = [
        (now, e.ts, d.id if d else None, d.name if d else None, principal.user, batch.app_version,
         e.level, e.tag, _SECRET_RE.sub("[redacted]", e.msg))
        for e in batch.entries
    ]
    with get_db() as conn:
        conn.executemany(
            "INSERT INTO device_logs (received_at, ts, device_id, device_name, user, app_version, level, tag, msg) "
            "VALUES (?,?,?,?,?,?,?,?,?)", rows)
        conn.execute("DELETE FROM device_logs WHERE id <= (SELECT MAX(id) FROM device_logs) - ?", (MAX_LOG_ROWS,))
    return {"stored": len(rows)}


@router.get("/logs")
def read_logs(level: str = "", q: str = "", limit: int = 300, _: Principal = Depends(require_dashboard)) -> dict[str, Any]:
    limit = max(1, min(limit, 2000))
    sql, args = "SELECT * FROM device_logs WHERE 1=1", []
    if level == "errors":
        sql += " AND level IN ('E','CRASH')"
    elif level:
        sql += " AND level = ?"; args.append(level)
    if q:
        sql += " AND msg LIKE ?"; args.append(f"%{q[:100]}%")
    sql += " ORDER BY id DESC LIMIT ?"; args.append(limit)
    with get_db() as conn:
        return {"logs": [dict(r) for r in conn.execute(sql, args).fetchall()]}


@router.get("/dashboard/logs", response_class=HTMLResponse)
def logs_page(request: Request):
    if not has_dashboard_session(request):
        return RedirectResponse("/dashboard", status_code=status.HTTP_303_SEE_OTHER)
    return HTMLResponse((Path(__file__).parent.parent / "templates" / "logs.html").read_text(encoding="utf-8"))


# ---------------------------------------------------------------- OTA updates

def _release() -> dict[str, Any] | None:
    meta = APK_DIR / "latest.json"
    if not meta.is_file() or not (APK_DIR / "nc-tv.apk").is_file():
        return None
    return json.loads(meta.read_text())


@router.get("/app/latest")
def app_latest(_: Principal = Depends(require_principal)) -> dict[str, Any]:
    rel = _release()
    if rel is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "No release published")
    return {k: rel[k] for k in ("version_code", "version_name", "sha256", "size", "notes") if k in rel}


@router.get("/app/apk")
def app_apk(request: Request, _: Principal = Depends(require_principal)) -> FileResponse:
    ratelimit.check("apk", request, limit=10, window_s=600)
    if _release() is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "No release published")
    return FileResponse(APK_DIR / "nc-tv.apk", media_type="application/vnd.android.package-archive",
                        filename="netflix-connect.apk")


@router.get("/tv")
def app_apk_public(request: Request) -> FileResponse:
    """Short public link for reinstalling on a fresh TV (e.g. typed into Downloader).

    The APK holds no secrets: it still needs the app password or a QR approval
    to sign in. Rate-limited per IP.
    """
    ratelimit.check("apk_public", request, limit=6, window_s=600)
    if _release() is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "No release published")
    return FileResponse(APK_DIR / "nc-tv.apk", media_type="application/vnd.android.package-archive",
                        filename="netflix-connect.apk", headers={"Cache-Control": "no-store"})
