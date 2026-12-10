"""Invite and connection routes - pairing the two users into a session.

An invite can carry a `watch` target (service + provider video id + position)
so the recipient's TV can deep-link straight into the same episode. If the
sender doesn't specify one, the sender's current watch page is used.
"""

from typing import Any

from fastapi import APIRouter, Depends

from auth import Principal, require_principal
from bus import bus
from schemas import InvitePayload, InviteResponse
from state import partner_of, state, utcnow, validate_user

router = APIRouter(tags=["invites"], dependencies=[Depends(require_principal)])


def _publish(event: str, data: dict, target: str | None = None) -> None:
    bus.publish("invite", {"event": event, **data}, target_user=target)


def _current_watch(user: str) -> dict[str, Any] | None:
    nav = state.nav.get(user) or {}
    if nav.get("page_type") != "watch" or not nav.get("service"):
        return None
    playback = state.playback.get(user) or {}
    return {
        "service": nav.get("service"),
        "watch_id": nav.get("watch_id") or nav.get("media_id"),
        "url": nav.get("url"),
        "title": nav.get("title") or playback.get("title"),
        "position_s": playback.get("position_s"),
        "paused": nav.get("paused"),
    }


@router.post("/invite/send", response_model=InviteResponse)
def send_invite(payload: InvitePayload, principal: Principal = Depends(require_principal)) -> InviteResponse:
    try:
        sender = principal.bind(payload.from_user)
        recipient = payload.to_user or partner_of(sender)
        validate_user(recipient)
    except ValueError as e:
        return InviteResponse(status="error", message=str(e))
    if sender == recipient:
        return InviteResponse(status="error", message="Cannot invite yourself")

    watch = payload.watch.model_dump() if payload.watch else _current_watch(sender)
    state.invite = {
        "from": sender,
        "to": recipient,
        "watch": watch,
        "created_at": utcnow().isoformat(),
    }
    _publish("invite_received", {"from": sender, "to": recipient, "watch": watch})
    print(f"[INVITE] {sender} invited {recipient}" + (f" to {watch['service']}:{watch.get('watch_id')}" if watch else ""))
    return InviteResponse(status="pending", invite=state.invite)


@router.post("/invite/accept", response_model=InviteResponse)
def accept_invite(payload: InvitePayload, principal: Principal = Depends(require_principal)) -> InviteResponse:
    if not state.invite:
        return InviteResponse(status="error", message="No pending invite")
    acceptor = principal.bind(payload.from_user)
    if state.invite["to"] != acceptor:
        return InviteResponse(status="error", message="Invite mismatch")

    sender = state.invite["from"]
    watch = state.invite.get("watch")
    connection = state.set_connection([acceptor, sender])
    connection["watch"] = watch
    device = principal.device.kind if principal.device else principal.kind
    _publish("connected", {"users": connection["users"], "watch": watch, "accepted_on": device})
    print(f"[CONNECT] {acceptor} accepted {sender}'s invite on {device}")
    return InviteResponse(status="connected", connection=connection)


@router.post("/invite/reject", response_model=InviteResponse)
def reject_invite(payload: InvitePayload, principal: Principal = Depends(require_principal)) -> InviteResponse:
    if not state.invite:
        return InviteResponse(status="error", message="No pending invite")
    rejector = principal.bind(payload.from_user)
    if state.invite["to"] != rejector:
        return InviteResponse(status="error", message="Invite mismatch")

    from_user = state.invite["from"]
    state.invite = None
    _publish("rejected", {"from": from_user, "rejected_by": rejector})
    print(f"[INVITE] {rejector} rejected invite")
    return InviteResponse(status="rejected")


@router.get("/invite/status", response_model=InviteResponse)
def invite_status() -> InviteResponse:
    return InviteResponse(
        status="connected" if state.connection else ("pending" if state.invite else "none"),
        invite=state.invite,
        connection=state.connection,
    )


@router.post("/disconnect", response_model=InviteResponse)
def disconnect() -> InviteResponse:
    if state.connection:
        _publish("disconnected", {"users": state.connection.get("users", [])})
        print("[DISCONNECT] Session ended")
    state.clear_connection()
    return InviteResponse(status="disconnected")
