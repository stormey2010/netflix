"""Tiny in-memory sliding-window rate limiter (single-process server).

Keyed by client IP as reported by Cloudflare (`CF-Connecting-IP`) when the
request came through the tunnel, falling back to the socket peer.
"""

import time
from collections import defaultdict, deque

from fastapi import HTTPException, status
from starlette.requests import HTTPConnection

_hits: dict[str, deque] = defaultdict(deque)


def client_ip(request: HTTPConnection) -> str:
    return request.headers.get("cf-connecting-ip") or (request.client.host if request.client else "unknown")


def check(bucket: str, request: HTTPConnection, limit: int, window_s: float) -> None:
    key = f"{bucket}:{client_ip(request)}"
    now = time.monotonic()
    q = _hits[key]
    while q and now - q[0] > window_s:
        q.popleft()
    if len(q) >= limit:
        raise HTTPException(status_code=status.HTTP_429_TOO_MANY_REQUESTS, detail="Too many requests")
    q.append(now)
    if len(_hits) > 10_000:  # bound memory under a flood of distinct IPs
        for k in list(_hits)[:5_000]:
            _hits.pop(k, None)
