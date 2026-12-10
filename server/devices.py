"""Per-device credentials and code pairing.

Every client (Chrome extension install, Fire TV, ...) gets its own random
bearer token bound to one user. Only a SHA-256 hash of the token is stored,
so a database leak does not leak usable credentials. Tokens can be revoked
individually from the dashboard.

Pairing (same flow for TV and extension):
1. New device calls POST /pair/start (unauthenticated, rate limited) and gets
   a short human code + a high-entropy poll secret.
2. It shows the code on screen.
3. A person approves the code from an already-trusted place (dashboard, or a
   paired extension), choosing which user the device belongs to.
4. The new device polls with its poll secret and receives its token once.
The code alone is never enough to obtain a token: the poll secret never leaves
the new device, and codes expire after 10 minutes.
"""

import hashlib
import hmac
import secrets
import time
import uuid
from dataclasses import dataclass
from typing import Any

from config import settings, validate_user
from database import get_db

KINDS = {"extension", "tv"}
# No 0/O/1/I/L to keep codes readable on a TV.
_CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
TOKEN_PREFIX = "nct_"


def _hash(value: str) -> str:
    return hashlib.sha256(value.encode()).hexdigest()


def init_devices_table() -> None:
    with get_db() as conn:
        conn.execute("""
            CREATE TABLE IF NOT EXISTS devices (
                id TEXT PRIMARY KEY,
                user TEXT NOT NULL,
                kind TEXT NOT NULL,
                name TEXT NOT NULL,
                token_hash TEXT NOT NULL UNIQUE,
                created_at REAL NOT NULL,
                last_seen_at REAL,
                revoked_at REAL
            )
        """)


@dataclass(frozen=True)
class Device:
    id: str
    user: str
    kind: str
    name: str


def _row_to_device(row) -> Device:
    return Device(id=row["id"], user=row["user"], kind=row["kind"], name=row["name"])


def issue_token(user: str, kind: str, name: str) -> tuple[Device, str]:
    validate_user(user)
    if kind not in KINDS:
        raise ValueError("invalid device kind")
    token = TOKEN_PREFIX + secrets.token_urlsafe(32)
    device = Device(id=str(uuid.uuid4()), user=user, kind=kind, name=name[:60])
    with get_db() as conn:
        conn.execute(
            "INSERT INTO devices (id, user, kind, name, token_hash, created_at) VALUES (?,?,?,?,?,?)",
            (device.id, device.user, device.kind, device.name, _hash(token), time.time()),
        )
    return device, token


_last_seen_write: dict[str, float] = {}


def verify_token(token: str | None) -> Device | None:
    if not token or not token.startswith(TOKEN_PREFIX) or len(token) > 200:
        return None
    with get_db() as conn:
        row = conn.execute(
            "SELECT * FROM devices WHERE token_hash = ? AND revoked_at IS NULL", (_hash(token),)
        ).fetchone()
        if row is None:
            return None
        now = time.time()
        if now - _last_seen_write.get(row["id"], 0) > 60:  # avoid a write per request
            _last_seen_write[row["id"]] = now
            conn.execute("UPDATE devices SET last_seen_at = ? WHERE id = ?", (now, row["id"]))
    return _row_to_device(row)


def list_devices() -> list[dict[str, Any]]:
    with get_db() as conn:
        rows = conn.execute(
            "SELECT id, user, kind, name, created_at, last_seen_at, revoked_at FROM devices ORDER BY created_at DESC"
        ).fetchall()
    return [dict(r) for r in rows]


def revoke_device(device_id: str) -> bool:
    with get_db() as conn:
        cur = conn.execute(
            "UPDATE devices SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL", (time.time(), device_id)
        )
    return cur.rowcount > 0


# ---------------------------------------------------------------------------
# Pairing (in memory: pending pairings are short-lived and die with restarts)
# ---------------------------------------------------------------------------

@dataclass
class PendingPair:
    pair_id: str
    code: str
    poll_secret_hash: str
    kind: str
    name: str
    expires_at: float
    approved_user: str | None = None
    token: str | None = None
    delivered: bool = False
    approve_attempts: int = 0


_pending: dict[str, PendingPair] = {}
MAX_PENDING = 50


def _purge() -> None:
    now = time.time()
    for pid in [p for p, v in _pending.items() if v.expires_at < now or v.delivered]:
        _pending.pop(pid, None)


def _new_code() -> str:
    raw = "".join(secrets.choice(_CODE_ALPHABET) for _ in range(8))
    return f"{raw[:4]}-{raw[4:]}"


def start_pairing(kind: str, name: str) -> dict[str, Any]:
    _purge()
    if kind not in KINDS:
        raise ValueError("invalid device kind")
    if len(_pending) >= MAX_PENDING:
        raise OverflowError("too many pending pairings")
    poll_secret = secrets.token_urlsafe(32)
    pair = PendingPair(
        pair_id=str(uuid.uuid4()),
        code=_new_code(),
        poll_secret_hash=_hash(poll_secret),
        kind=kind,
        name=(name or kind).strip()[:60] or kind,
        expires_at=time.time() + settings.pair_code_ttl_s,
    )
    _pending[pair.pair_id] = pair
    return {
        "pair_id": pair.pair_id,
        "code": pair.code,
        "poll_secret": poll_secret,
        "expires_in": settings.pair_code_ttl_s,
    }


def _normalize_code(code: str) -> str:
    c = "".join(ch for ch in code.upper() if ch.isalnum())
    return f"{c[:4]}-{c[4:]}" if len(c) == 8 else ""


def pending_for_code(code: str) -> PendingPair | None:
    _purge()
    norm = _normalize_code(code)
    if not norm:
        return None
    for pair in _pending.values():
        if hmac.compare_digest(pair.code, norm) and pair.approved_user is None:
            return pair
    return None


def approve_pairing(code: str, user: str) -> PendingPair | None:
    validate_user(user)
    pair = pending_for_code(code)
    if pair is None:
        return None
    device, token = issue_token(user, pair.kind, pair.name)
    pair.approved_user = user
    pair.token = token
    print(f"[PAIR] approved {pair.kind} '{pair.name}' for {user} (device {device.id[:8]})")
    return pair


def poll_pairing(pair_id: str, poll_secret: str) -> dict[str, Any]:
    _purge()
    pair = _pending.get(pair_id)
    if pair is None or not hmac.compare_digest(pair.poll_secret_hash, _hash(poll_secret or "")):
        return {"status": "expired"}
    if pair.token is None:
        return {"status": "pending", "expires_in": int(pair.expires_at - time.time())}
    token, pair.token, pair.delivered = pair.token, None, True  # hand out exactly once
    return {"status": "approved", "token": token, "user": pair.approved_user}


def check_app_password(candidate: str) -> bool:
    """Constant-time check against NC_APP_PASSWORD_HASH (scrypt$salt$hash)."""
    import hashlib
    import hmac
    from config import settings

    try:
        algo, salt, digest = settings.app_password_hash.split("$")
    except ValueError:
        return False
    if algo != "scrypt" or not candidate:
        return False
    got = hashlib.scrypt(candidate.encode()[:256], salt=bytes.fromhex(salt), n=2**14, r=8, p=1)
    return hmac.compare_digest(got.hex(), digest)
