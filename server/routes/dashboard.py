"""Dashboard routes - password login and the monitoring UI."""

import hashlib
import hmac
from pathlib import Path

import ratelimit
from fastapi import APIRouter, Form, HTTPException, Request, status
from fastapi.responses import HTMLResponse, RedirectResponse
from fastapi.templating import Jinja2Templates

from auth import SESSION_COOKIE, create_dashboard_token, has_dashboard_session
from config import settings


def _password_ok(candidate: str) -> bool:
    # Compare fixed-length digests so timing doesn't leak the password length.
    a = hashlib.sha256(candidate.encode()).digest()
    b = hashlib.sha256(settings.dashboard_password.encode()).digest()
    import devices
    if devices.check_app_password(candidate):
        return True
    return bool(settings.dashboard_password) and hmac.compare_digest(a, b)

TEMPLATE_DIR = Path(__file__).parent.parent / "templates"
templates = Jinja2Templates(directory=str(TEMPLATE_DIR))

router = APIRouter(tags=["dashboard"])


@router.get("/dashboard", response_class=HTMLResponse)
async def dashboard(request: Request):
    if has_dashboard_session(request):
        return HTMLResponse((TEMPLATE_DIR / "dashboard.html").read_text(encoding="utf-8"))
    return templates.TemplateResponse(
        request=request,
        name="dashboard_login.html",
        context={"error": None},
    )


@router.post("/dashboard", response_class=HTMLResponse)
async def dashboard_login(request: Request, password: str = Form(..., max_length=256)):
    try:
        ratelimit.check("dashboard_login", request, limit=8, window_s=900)
    except HTTPException:
        return templates.TemplateResponse(
            request=request, name="dashboard_login.html",
            context={"error": "Too many attempts. Try again in 15 minutes."}, status_code=429,
        )
    if _password_ok(password):
        token, max_age = create_dashboard_token()
        response = RedirectResponse("/dashboard", status_code=status.HTTP_303_SEE_OTHER)
        response.set_cookie(
            SESSION_COOKIE, token, httponly=True, max_age=max_age, samesite="strict",
            secure=settings.production, path="/",
        )
        return response
    return templates.TemplateResponse(
        request=request,
        name="dashboard_login.html",
        context={"error": "Incorrect password"},
    )


@router.get("/dashboard/logout")
async def dashboard_logout():
    response = RedirectResponse("/dashboard", status_code=status.HTTP_303_SEE_OTHER)
    response.delete_cookie(SESSION_COOKIE)
    return response


@router.get("/dashboard/devices", response_class=HTMLResponse)
async def devices_page(request: Request):
    if not has_dashboard_session(request):
        return RedirectResponse("/dashboard", status_code=status.HTTP_303_SEE_OTHER)
    return HTMLResponse((TEMPLATE_DIR / "devices.html").read_text(encoding="utf-8"))
