"""Device pairing and device management."""

from typing import Any

from fastapi import APIRouter, Depends, HTTPException, Request, status
from fastapi.responses import HTMLResponse
from pydantic import BaseModel, Field

import devices
import ratelimit
from auth import Principal, require_principal
from bus import bus

router = APIRouter(tags=["pairing"])


class PairStart(BaseModel):
    kind: str = Field(..., pattern="^(tv|extension)$")
    name: str = Field("", max_length=60)


class PairPoll(BaseModel):
    pair_id: str = Field(..., max_length=64)
    poll_secret: str = Field(..., max_length=128)


class PairApprove(BaseModel):
    code: str = Field(..., max_length=16)
    user: str | None = Field(None, max_length=32)


@router.post("/pair/start")
def pair_start(payload: PairStart, request: Request) -> dict[str, Any]:
    ratelimit.check("pair_start", request, limit=10, window_s=600)
    try:
        return devices.start_pairing(payload.kind, payload.name)
    except OverflowError:
        raise HTTPException(status.HTTP_503_SERVICE_UNAVAILABLE, "Pairing temporarily unavailable")


@router.post("/pair/poll")
def pair_poll(payload: PairPoll, request: Request) -> dict[str, Any]:
    ratelimit.check("pair_poll", request, limit=240, window_s=600)
    return devices.poll_pairing(payload.pair_id, payload.poll_secret)


@router.get("/pair/lookup")
def pair_lookup(code: str, request: Request, principal: Principal = Depends(require_principal)) -> dict[str, Any]:
    """Let the approver see what they are approving (kind + name) before approving."""
    ratelimit.check("pair_approve", request, limit=30, window_s=600)
    pair = devices.pending_for_code(code)
    if pair is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Code not found or expired")
    return {"kind": pair.kind, "name": pair.name}


@router.post("/pair/approve")
def pair_approve(payload: PairApprove, request: Request, principal: Principal = Depends(require_principal)) -> dict[str, Any]:
    ratelimit.check("pair_approve", request, limit=30, window_s=600)
    if principal.kind == "device" and principal.device and principal.device.kind != "extension":
        raise HTTPException(status.HTTP_403_FORBIDDEN, "Only the dashboard or a paired extension can approve")
    user = principal.bind(payload.user)
    pair = devices.approve_pairing(payload.code, user)
    if pair is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Code not found or expired")
    bus.publish("devices", {"event": "paired", "user": user, "kind": pair.kind, "name": pair.name})
    return {"status": "approved", "user": user, "kind": pair.kind, "name": pair.name}


@router.get("/devices")
def list_devices(principal: Principal = Depends(require_principal)) -> dict[str, Any]:
    rows = devices.list_devices()
    if principal.user:  # a device only sees its own user's devices
        rows = [r for r in rows if r["user"] == principal.user]
    current = principal.device.id if principal.device else None
    return {"devices": [{**r, "current": r["id"] == current} for r in rows]}


@router.get("/devices/me")
def whoami(principal: Principal = Depends(require_principal)) -> dict[str, Any]:
    d = principal.device
    return {
        "kind": principal.kind,
        "user": principal.user,
        "device": {"id": d.id, "kind": d.kind, "name": d.name} if d else None,
    }


@router.delete("/devices/{device_id}")
def revoke(device_id: str, principal: Principal = Depends(require_principal)) -> dict[str, Any]:
    if principal.user:
        mine = {r["id"] for r in devices.list_devices() if r["user"] == principal.user}
        if device_id not in mine:
            raise HTTPException(status.HTTP_404_NOT_FOUND, "Device not found")
    if not devices.revoke_device(device_id):
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Device not found")
    return {"status": "revoked"}


class PasswordLogin(BaseModel):
    kind: str = Field(..., pattern="^(tv|extension)$")
    name: str = Field("", max_length=60)
    user: str = Field(..., max_length=32)
    password: str = Field(..., max_length=256)


@router.post("/pair/password")
def pair_password(payload: PasswordLogin, request: Request) -> dict[str, Any]:
    """Simple sign-in: pick Parker/Emily + the shared app password -> long-lived device token."""
    ratelimit.check("pair_password", request, limit=10, window_s=900)
    if not devices.check_app_password(payload.password):
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "Wrong password")
    try:
        device, token = devices.issue_token(payload.user, payload.kind, payload.name or payload.kind)
    except ValueError:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "Unknown user")
    bus.publish("devices", {"event": "paired", "user": device.user, "kind": device.kind, "name": device.name})
    return {"status": "approved", "token": token, "user": device.user}


class PasswordApprove(BaseModel):
    code: str = Field(..., max_length=16)
    user: str = Field(..., max_length=32)
    password: str = Field(..., max_length=256)


@router.post("/pair/approve-password")
def pair_approve_password(payload: PasswordApprove, request: Request) -> dict[str, Any]:
    """Phone flow: scan the TV's QR, pick your name, enter the app password."""
    ratelimit.check("pair_password", request, limit=10, window_s=900)
    if not devices.check_app_password(payload.password):
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "Wrong password")
    try:
        pair = devices.approve_pairing(payload.code, payload.user)
    except ValueError:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "Unknown user")
    if pair is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Code expired — get a new one on the TV")
    bus.publish("devices", {"event": "paired", "user": payload.user, "kind": pair.kind, "name": pair.name})
    return {"status": "approved", "user": payload.user, "name": pair.name}


@router.get("/pair", response_class=HTMLResponse)
def pair_page() -> HTMLResponse:
    return HTMLResponse(PAIR_PAGE, headers={
        "Content-Security-Policy": "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'",
        "Cache-Control": "no-store",
    })


PAIR_PAGE = """<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Netflix Connect</title>
<style>
:root{color-scheme:dark}*{box-sizing:border-box;margin:0}
body{font-family:system-ui,-apple-system,sans-serif;background:#0b0b0f;color:#f2f2f4;min-height:100vh;display:grid;place-items:center;padding:24px 16px}
main{width:100%;max-width:380px;display:grid;gap:18px;text-align:center}
h1{font-size:24px}.sub{color:#8b8b95;font-size:15px}
.who{display:grid;grid-template-columns:1fr 1fr;gap:12px}
.who button{padding:22px 0;font-size:18px;font-weight:600;border-radius:14px;border:2px solid #2a2a33;background:#15151b;color:inherit}
.who button.on{border-color:#e50914;background:#2a0a0d}
input{width:100%;padding:14px;font-size:17px;border-radius:12px;border:1px solid #2a2a33;background:#15151b;color:inherit}
#go{padding:16px;font-size:17px;font-weight:700;border:0;border-radius:12px;background:#e50914;color:#fff}
#go:disabled{opacity:.4}#msg{min-height:1.4em;color:#8b8b95}.ok{color:#2dd573!important;font-size:18px}
</style></head><body><main>
<h1>Connect your TV</h1><p class="sub">Code <b id="code"></b></p>
<div class="who"><button data-u="Parker">Parker</button><button data-u="Emily">Emily</button></div>
<input id="pw" type="password" placeholder="Password" autocomplete="current-password">
<button id="go" disabled>Connect TV</button><p id="msg"></p>
</main><script>
const code=(new URLSearchParams(location.search).get('code')||'').toUpperCase();
document.getElementById('code').textContent=code||'(missing)';
let user=null;const go=document.getElementById('go'),pw=document.getElementById('pw'),msg=document.getElementById('msg');
const sync=()=>go.disabled=!(user&&pw.value&&code);
document.querySelectorAll('.who button').forEach(b=>b.onclick=()=>{user=b.dataset.u;document.querySelectorAll('.who button').forEach(x=>x.classList.toggle('on',x===b));sync();pw.focus()});
pw.oninput=sync;pw.onkeydown=e=>{if(e.key==='Enter'&&!go.disabled)go.click()};
go.onclick=async()=>{go.disabled=true;msg.className='';msg.textContent='Connecting…';
 try{const r=await fetch('/pair/approve-password',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({code,user,password:pw.value})});
  const j=await r.json().catch(()=>({}));
  if(r.ok){msg.className='ok';msg.textContent='✓ TV connected as '+user+'. You can close this.';pw.value='';return}
  msg.textContent=r.status===429?'Too many tries. Wait 15 minutes.':(j.detail||'Failed');}
 catch(e){msg.textContent='Network error'}sync()};
</script></body></html>"""
