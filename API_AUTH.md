# Netflix Connect API v2 — auth & device protocol
Base: https://netflix-api.faredrop.xyz  (users are exactly "Parker" and "Emily")

## Pairing (no credentials yet)
POST /pair/start {"kind":"tv"|"extension","name":"<=60 chars"} -> {pair_id, code:"ABCD-EFGH", poll_secret, expires_in:600}
  Show `code` to the user. Keep pair_id/poll_secret private (memory/secure storage only).
POST /pair/poll {"pair_id","poll_secret"} every 3 s -> {"status":"pending"} | {"status":"approved","token":"nct_...","user":"Emily"} (token returned ONCE) | 404 expired
Approval is done by a human: on the dashboard (/dashboard/devices) or by an already-paired EXTENSION:
  GET /pair/lookup?code=ABCD-EFGH -> {kind,name}   POST /pair/approve {"code"} -> {status,user,kind,name}
  (an extension can only approve for its own user; user field is bound server-side)

## Authenticated calls
Header: Authorization: Bearer nct_...   (never put the token in URLs, logs, or page/content-script-visible storage)
401 => token revoked: wipe token, return to pairing.
GET /devices/me -> {kind,user,device:{id,kind,name}}
GET /devices (own user's devices), DELETE /devices/{id}
Any user field in bodies (from_user, source_user, user, added_by) is optional and forced to the device's user; a mismatch = 403.

## Realtime
WebSocket wss://.../events/ws . First message within 5 s:
  {"type":"auth","token":"nct_...","channels":"command,invite,presence,nav"}
Server then sends {"channel":"init","invite":...,"connection":...,"presence":...}, then events {"channel":"command"|"invite"|"presence"|"nav"|"devices", ...}.
Client may send {"type":"ping","client_sent_ms"} -> pong, and {"type":"sync","command":"play|pause|seek","seconds":float,"paused":bool,"service":"netflix","media_id":"...","event_id":"uuid"} which is relayed to the partner as a channel:"command" event with source_user.
Socket closes 1008 on bad/revoked token -> do not reconnect-loop; re-pair.
SSE fallback: POST /events/ticket (Bearer) -> {ticket} single-use 60 s; then GET /events/stream?ticket=...&channels=...

## Invites
POST /invite/send {"to_user"?, "watch":{"service":"netflix","watch_id":"81234567","url"?,"title"?,"position_s"?,"paused"?}}
  partner receives channel:"invite" event type invite_received with invite {from,to,watch,created_at}
POST /invite/accept {} , POST /invite/reject {}, GET /invite/status, POST /disconnect
Other existing endpoints (/sync, /command, /nav/update, /telemetry, /watchlist/*, /session/*) unchanged except Bearer auth.
