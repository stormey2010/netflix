"""Pydantic models for the Netflix Connect API."""

from pydantic import BaseModel as _PydanticBase, ConfigDict, Field
from typing import Any


class BaseModel(_PydanticBase):
    """All API models: cap every string so a client can't send megabyte payloads."""

    model_config = ConfigDict(str_max_length=4096)


class TelemetryPayload(BaseModel):
    """Playback state report from the extension (every ~2s)."""

    user: str | None = Field(None, description="User identifier")
    time: str = Field(..., description="Client timestamp (ISO 8601)")
    id: str = Field(..., description="Client/session identifier")
    url: str = Field(..., description="Video or page URL")
    rate: float = Field(..., description="Playback rate (1.0 = normal)")
    paused: bool = Field(..., description="Whether playback is paused")
    position_s: float = Field(..., description="Playback position in seconds")
    duration_s: float | None = Field(None, description="Media duration in seconds")
    ready_state: int = Field(..., description="Media readyState value")
    network: str = Field(..., description="Network state label")
    frames: int = Field(..., description="Total frames rendered")
    dropped: int = Field(..., description="Dropped frame count")
    action: str | None = Field(None, description="Optional action marker")
    segment: str | None = Field(None, description="intro, recap, or null when in main content")
    service: str | None = Field(None, description="Provider key")
    service_name: str | None = Field(None, description="Human-readable provider name")
    media_id: str | None = Field(None, description="Provider-specific media identity")
    title: str | None = Field(None, description="Current title when available")
    context: dict[str, Any] | None = Field(None, description="Playback context")


class CommandPayload(BaseModel):
    """Playback command pushed to clients (dashboard controls, shares)."""

    command: str = Field(..., description="play, pause, seek, share, or align")
    seconds: float | None = Field(None, description="Seek target in seconds")
    target_user: str | None = Field(None, description="Target user, or None for all")
    url: str | None = Field(None, description="URL for share command or play-to-nav")
    title: str | None = Field(None, description="Title for share command")
    source_user: str | None = Field(None, description="User who initiated the command")
    soft: bool | None = Field(None, description="Prefer soft rate-nudge sync when possible")
    watch_id: str | None = Field(None, description="Video ID when playing (for cross-page pull)")
    service: str | None = Field(None, description="Provider key for isolated delivery")
    media_id: str | None = Field(None, description="Provider-specific media identity")


class SyncPayload(BaseModel):
    """Playback sync event relayed from one user to their partner."""

    command: str = Field(
        ...,
        description="sync_play, sync_pause, sync_seek, sync_speed, sync_skip, sync_segment, sync_segment_clear, sync_tab_away, sync_tab_back",
    )
    seconds: float = Field(..., description="Playback position in seconds")
    source_user: str | None = Field(None, description="Set by the server from the device token")
    playback_rate: float | None = Field(None, description="Rate for sync_speed")
    skip_type: str | None = Field(None, description="intro, recap, or credits")
    segment: str | None = Field(None, description="intro or recap for sync_segment")
    soft: bool | None = Field(None, description="Prefer soft rate-nudge when seeking")
    paused: bool | None = Field(None, description="Sender playback state at capture time")
    rate: float | None = Field(None, description="Sender playback rate at capture time")
    event_id: str | None = Field(None, description="Client-generated deduplication id")
    stream_id: str | None = Field(None, description="Client stream generation id")
    seq: int | None = Field(None, description="Monotonic sequence within the stream")
    client_sent_ms: float | None = Field(None, description="Client wall clock when sent")
    resume: bool | None = Field(None, description="Resume after a temporary away state")
    service: str | None = Field(None, description="Provider key for isolated delivery")
    media_id: str | None = Field(None, description="Provider-specific media identity")


class AlignPayload(BaseModel):
    service: str | None = Field(None, description="Provider to align")


class WatchTarget(BaseModel):
    """What the invite opens: enough for a TV to deep-link the same video."""

    service: str = Field(..., max_length=32, description="netflix, hulu, peacock, disney, max, prime, youtube")
    watch_id: str | None = Field(None, max_length=128, description="Provider video/episode id")
    url: str | None = Field(None, max_length=2048, description="Web URL of the video")
    title: str | None = Field(None, max_length=300)
    position_s: float | None = Field(None, ge=0)
    paused: bool | None = None


class InvitePayload(BaseModel):
    from_user: str | None = Field(None, description="Sender (set by the server from the device token)")
    to_user: str | None = Field(None, description="Recipient (defaults to the partner)")
    watch: WatchTarget | None = Field(None, description="Video to open; defaults to the sender's current video")


class InviteResponse(BaseModel):
    status: str
    invite: dict[str, Any] | None = None
    connection: dict[str, Any] | None = None
    message: str | None = None


class NavUpdatePayload(BaseModel):
    user: str | None = Field(None, description="Set by the server from the device token")
    url: str = Field(..., description="Current page URL")
    page_type: str = Field(..., description="watch, browse, search, or other")
    watch_id: str | None = Field(None, description="Video ID if on a watch page")
    position_s: float | None = Field(None, description="Playback position in seconds")
    paused: bool | None = Field(None, description="Playback state to preserve across navigation")
    followed: bool | None = Field(
        None,
        description="True when this update is after being pulled to the partner's page",
    )
    service: str | None = Field(None, description="Provider key")
    service_name: str | None = Field(None, description="Human-readable provider name")
    media_id: str | None = Field(None, description="Provider-specific media identity")
    title: str | None = Field(None, description="Current title when available")


class WatchlistAddPayload(BaseModel):
    netflix_id: str
    title: str
    added_by: str | None = None
    image_url: str | None = None
    content_type: str = "unknown"
    notes: str | None = None


class WatchlistRemovePayload(BaseModel):
    netflix_id: str
    title: str | None = None
    removed_by: str | None = None


class UpdateStatsPayload(BaseModel):
    watch_time_s: float
    netflix_id: str | None = None
    title: str | None = None
    is_episode: bool = False


class SessionPayload(BaseModel):
    session_id: str
    netflix_id: str | None = None
    title: str | None = None
    user: str | None = None
    duration_s: float | None = None
