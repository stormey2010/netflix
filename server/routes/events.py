"""Unified WebSocket transport and SSE compatibility stream.

Channels:
- command:   playback commands and sync events
- nav:       navigation sync (follow partner to a video)
- invite:    invite/connection lifecycle events
- telemetry: live playback snapshots (used by the dashboard)

Clients pick channels via ?channels=command,nav,invite and identify
themselves with ?user=Parker so targeted events are filtered server-side.
"""

import asyncio
import time

from fastapi import APIRouter, Depends, HTTPException, Request, WebSocket, WebSocketDisconnect
from fastapi.responses import StreamingResponse

import ratelimit
from auth import Principal, issue_ticket, principal_from_token, redeem_ticket, require_principal, resolve_principal
from bus import bus, sse_generator
from devices import verify_token
from state import partner_of, state, validate_user
from routes.sync import apply_sync_to_playback

router = APIRouter(tags=["events"])

AUTH_TIMEOUT_S = 5
REVALIDATE_S = 60

SSE_HEADERS = {
    "Cache-Control": "no-cache",
    "Connection": "keep-alive",
    "X-Accel-Buffering": "no",
}


@router.post("/events/ticket")
def event_ticket(principal: Principal = Depends(require_principal)) -> dict:
    """Single-use, 60 s ticket for the SSE fallback (EventSource can't send headers)."""
    return {"ticket": issue_ticket(principal), "expires_in": 60}


@router.get("/events/stream")
async def event_stream(request: Request, ticket: str = "", user: str = "", channels: str = ""):
    principal = redeem_ticket(ticket) if ticket else resolve_principal(request)
    if principal is None:
        raise HTTPException(status_code=401, detail="Unauthorized")
    if principal.user:
        user = principal.user  # devices are bound; ignore any claimed user
    elif user:
        try:
            validate_user(user)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail="invalid user") from exc
    channel_set = {c.strip() for c in channels.split(",") if c.strip()} or None
    sub = bus.subscribe(channels=channel_set, user=user or None)
    if user:
        presence = state.mark_presence_online(user)
        bus.publish("presence", {"user": user, **presence})

    def presence_closed() -> None:
        if user and state.mark_presence_offline(user):
            bus.publish("presence", {"user": user, "online": False})

    initial = {
        "channel": "init",
        "invite": state.invite,
        "connection": state.connection,
        "presence": state.presence,
    }
    return StreamingResponse(
        sse_generator(request, sub, initial=initial, on_close=presence_closed),
        media_type="text/event-stream",
        headers=SSE_HEADERS,
    )


@router.websocket("/events/ws")
async def event_socket(websocket: WebSocket, channels: str = ""):
    """Duplex low-latency transport; SSE/HTTP remain the fallback.

    The first client message must be {"type": "auth", "token": "nct_...",
    "channels": "command,nav,invite"} within 5 seconds. Credentials never
    appear in the URL.
    """
    try:
        ratelimit.check("ws_connect", websocket, limit=60, window_s=60)
    except HTTPException:
        await websocket.close(code=1013, reason="rate limited")
        return
    await websocket.accept()
    try:
        hello = await asyncio.wait_for(websocket.receive_json(), timeout=AUTH_TIMEOUT_S)
    except Exception:
        await websocket.close(code=1008, reason="auth required")
        return
    token = hello.get("token") if isinstance(hello, dict) and hello.get("type") == "auth" else None
    principal = principal_from_token(token if isinstance(token, str) else None)
    user = principal.user if principal else None
    if principal and principal.kind == "legacy":
        claimed = hello.get("user")
        user = claimed if isinstance(claimed, str) and claimed in {*state_users()} else None
    if principal is None or not user:
        await websocket.close(code=1008, reason="unauthorized")
        return
    channels = hello.get("channels") if isinstance(hello.get("channels"), str) else channels
    channel_set = {c.strip() for c in channels.split(",") if c.strip()} or None
    sub = bus.subscribe(channels=channel_set, user=user or None)
    presence = state.mark_presence_online(user)
    bus.publish("presence", {"user": user, **presence})

    async def send_events() -> None:
        await websocket.send_json({
            "channel": "init",
            "invite": state.invite,
            "connection": state.connection,
            "presence": state.presence,
            "server_sent_ms": time.time() * 1000,
        })
        while True:
            event = dict(await sub.queue.get())
            event["server_sent_ms"] = time.time() * 1000
            await websocket.send_json(event)

    async def revalidate() -> None:
        """Close the socket shortly after the device is revoked."""
        while True:
            await asyncio.sleep(REVALIDATE_S)
            if principal.kind == "device" and verify_token(token) is None:
                await websocket.close(code=1008, reason="revoked")
                return

    async def receive_events() -> None:
        while True:
            message = await websocket.receive_json()
            message_type = message.get("type")
            if message_type == "ping":
                received_ms = time.time() * 1000
                await websocket.send_json({
                    "type": "pong",
                    "client_sent_ms": message.get("client_sent_ms"),
                    "server_received_ms": received_ms,
                    "server_sent_ms": time.time() * 1000,
                })
                continue
            if message_type != "sync" or not user:
                continue

            command = message.get("command")
            seconds = message.get("seconds")
            if not isinstance(command, str) or not isinstance(seconds, (int, float)):
                continue

            event = {
                key: value
                for key, value in message.items()
                if key in {
                    "command", "seconds", "playback_rate", "skip_type",
                    "segment", "soft", "paused", "rate", "event_id",
                    "stream_id", "seq", "client_sent_ms", "resume",
                    "service", "media_id", "title", "duration", "choice",
                }
                and value is not None
            }
            event.update({
                "source_user": user,
                "source_kind": principal.device.kind if principal.device else principal.kind,
                "server_received_ms": time.time() * 1000,
                "transport": "websocket",
            })
            apply_sync_to_playback(
                user,
                command,
                float(seconds),
                paused=event.get("paused"),
                rate=event.get("rate"),
                service=event.get("service"),
                media_id=event.get("media_id"),
            )
            if not state.is_connected:
                continue  # not watching together: nothing goes to the partner
            if command != "tick":  # position heartbeats are too chatty to log
                print(f"[SYNC/WS] {user} -> {partner_of(user)}: {command} @ {float(seconds):.1f}s")
            bus.publish("command", event, target_user=partner_of(user))

    sender = asyncio.create_task(send_events())
    receiver = asyncio.create_task(receive_events())
    watchdog = asyncio.create_task(revalidate())
    try:
        done, pending = await asyncio.wait(
            {sender, receiver, watchdog}, return_when=asyncio.FIRST_COMPLETED
        )
        for task in pending:
            task.cancel()
        await asyncio.gather(*pending, return_exceptions=True)
        await asyncio.gather(*done, return_exceptions=True)
    except (WebSocketDisconnect, RuntimeError, asyncio.CancelledError):
        pass
    finally:
        sender.cancel()
        receiver.cancel()
        watchdog.cancel()
        await asyncio.gather(sender, receiver, watchdog, return_exceptions=True)
        bus.unsubscribe(sub)
        if state.mark_presence_offline(user):
            bus.publish("presence", {"user": user, "online": False})


def state_users() -> set[str]:
    from config import ALLOWED_USERS
    return ALLOWED_USERS
