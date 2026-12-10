"""Authentication.

Principals:
- Device: a paired extension or TV, authenticated by its own bearer token
  (`Authorization: Bearer nct_...`). Its user is fixed by the server; clients
  can no longer claim to be someone else.
- Dashboard: a signed, expiring, HttpOnly cookie issued after the dashboard
  password. Acts as an administrator (may act for either user).
- Legacy: the old shared API key, only while NC_ALLOW_LEGACY_API_KEY=true.

Secrets never travel in URLs. The SSE fallback (EventSource cannot send
headers) uses a single-use 60-second ticket from POST /events/ticket.
"""

import hashlib
import hmac
import secrets
import time
from dataclasses import dataclass

from fastapi import HTTPException, status
from starlette.requests import HTTPConnection

from config import settings
from devices import Device, verify_token

SESSION_COOKIE = "nc_dashboard_session"


@dataclass(frozen=True)
class Principal:
    kind: str  # "device" | "dashboard" | "legacy"
    user: str | None  # bound user for devices; None = may act for anyone
    device: Device | None = None

    def bind(self, claimed: str | None) -> str:
        """Return the user this request acts as. Devices cannot impersonate."""
        if self.user:
            if claimed and claimed != self.user:
                raise HTTPException(status.HTTP_403_FORBIDDEN, "Device is not paired to that user")
            return self.user
        if not claimed:
            raise HTTPException(status.HTTP_400_BAD_REQUEST, "user is required")
        return claimed


# ---------------------------------------------------------------------------
# Dashboard sessions (HMAC over an expiry + random nonce, keyed by a dedicated secret)
# ---------------------------------------------------------------------------

def _sign(message: str) -> str:
    return hmac.new(settings.session_secret.encode(), message.encode(), hashlib.sha256).hexdigest()


def create_dashboard_token() -> tuple[str, int]:
    max_age = settings.dashboard_session_hours * 3600
    body = f"dashboard.{int(time.time()) + max_age}.{secrets.token_hex(8)}"
    return f"{body}.{_sign(body)}", max_age


def verify_dashboard_token(token: str | None) -> bool:
    if not token or token.count(".") != 3:
        return False
    body, signature = token.rsplit(".", 1)
    if not hmac.compare_digest(signature, _sign(body)):
        return False
    try:
        return int(body.split(".")[1]) > time.time()
    except ValueError:
        return False


def has_dashboard_session(request: HTTPConnection) -> bool:
    return verify_dashboard_token(request.cookies.get(SESSION_COOKIE))


# ---------------------------------------------------------------------------
# SSE tickets: single use, 60 s, bound to the principal
# ---------------------------------------------------------------------------

_tickets: dict[str, tuple[float, Principal]] = {}


def issue_ticket(principal: Principal) -> str:
    now = time.time()
    for k in [k for k, (exp, _) in _tickets.items() if exp < now]:
        _tickets.pop(k, None)
    ticket = secrets.token_urlsafe(24)
    _tickets[ticket] = (now + 60, principal)
    return ticket


def redeem_ticket(ticket: str | None) -> Principal | None:
    if not ticket:
        return None
    entry = _tickets.pop(ticket, None)
    if entry is None or entry[0] < time.time():
        return None
    return entry[1]


# ---------------------------------------------------------------------------
# Resolution
# ---------------------------------------------------------------------------

def _bearer(request: HTTPConnection) -> str | None:
    header = request.headers.get("authorization", "")
    if header.lower().startswith("bearer "):
        return header[7:].strip()
    return None


def principal_from_token(token: str | None) -> Principal | None:
    device = verify_token(token)
    if device:
        return Principal(kind="device", user=device.user, device=device)
    if (
        settings.allow_legacy_api_key
        and token
        and settings.legacy_api_key
        and hmac.compare_digest(token, settings.legacy_api_key)
    ):
        return Principal(kind="legacy", user=None)
    return None


def resolve_principal(request: HTTPConnection) -> Principal | None:
    principal = principal_from_token(_bearer(request))
    if principal:
        return principal
    if settings.allow_legacy_api_key:
        legacy = request.headers.get("x-api-key")
        principal = principal_from_token(legacy)
        if principal:
            return principal
    if has_dashboard_session(request):
        return Principal(kind="dashboard", user=None)
    return None


async def require_principal(request: HTTPConnection) -> Principal:
    principal = resolve_principal(request)
    if principal is None:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Unauthorized")
    request.state.principal = principal
    return principal


# Backwards-compatible name used by routers' dependency lists.
require_api_key = require_principal


async def require_dashboard(request: HTTPConnection) -> Principal:
    if not has_dashboard_session(request):
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Dashboard login required")
    return Principal(kind="dashboard", user=None)
