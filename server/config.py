"""Central configuration for Netflix Connect.

Secrets come from environment variables (Docker `.env`, never committed) with
`secrets.yml` as a local-development fallback. In production (`NC_ENV=production`)
the server refuses to start with missing or weak secrets instead of silently
falling back to defaults.
"""

import os
import sys
from dataclasses import dataclass
from pathlib import Path

import yaml

SERVER_DIR = Path(__file__).parent


def _load_secrets() -> dict:
    path = SERVER_DIR / "secrets.yml"
    if path.exists():
        with open(path, "r", encoding="utf-8") as f:
            return yaml.safe_load(f) or {}
    return {}


_secrets = _load_secrets()


def _get(env: str, key: str | None = None, default: str = "") -> str:
    value = os.environ.get(env)
    if value is None and key:
        value = _secrets.get(key)
    return str(value) if value is not None else default


def _csv(env: str) -> tuple[str, ...]:
    return tuple(v.strip() for v in os.environ.get(env, "").split(",") if v.strip())


@dataclass(frozen=True)
class Settings:
    env: str
    # Signs dashboard session cookies and SSE tickets. Independent of any device
    # credential so leaking a device token never leaks dashboard access.
    session_secret: str
    dashboard_password: str
    app_password_hash: str
    # Legacy shared API key. Only honoured while NC_ALLOW_LEGACY_API_KEY=true,
    # to keep an un-migrated extension working during rollout. Off by default.
    legacy_api_key: str
    allow_legacy_api_key: bool
    # Exact chrome-extension IDs allowed as browser origins (CORS).
    extension_ids: tuple[str, ...]
    public_origin: str
    users: tuple[str, str] = ("Parker", "Emily")
    host: str = "0.0.0.0"
    port: int = 8767
    db_path: Path = SERVER_DIR / "netflix_connect.db"
    dashboard_session_hours: int = 8
    pair_code_ttl_s: int = 600
    # Optional legacy in-process tunnel manager (Home Assistant switch). The
    # Docker deployment runs cloudflared as an always-on sidecar instead.
    tunnel_token: str = ""
    tunnel_config_path: str = ""
    tunnel_id: str = ""
    tunnel_control_token: str = ""
    tunnel_max_hours: int = 3
    home_assistant_url: str = ""
    home_assistant_token: str = ""
    home_assistant_entity_id: str = "switch.netflix_connect_netflix_connect_cloudflare_tunnel"
    cloudflared_path: str = r"C:\cloudflared\cloudflared.exe"
    tunnel_name: str = "netflixapi"

    @property
    def production(self) -> bool:
        return self.env == "production"


settings = Settings(
    env=os.environ.get("NC_ENV", "development"),
    session_secret=_get("NC_SESSION_SECRET", "session_secret"),
    dashboard_password=_get("NC_DASHBOARD_PASSWORD", "dashboard_password"),
    app_password_hash=os.environ.get("NC_APP_PASSWORD_HASH", ""),
    legacy_api_key=_get("NC_API_KEY", "api_key"),
    allow_legacy_api_key=os.environ.get("NC_ALLOW_LEGACY_API_KEY", "false").lower() == "true",
    extension_ids=_csv("NC_EXTENSION_IDS"),
    public_origin=os.environ.get("NC_PUBLIC_ORIGIN", "https://netflix-api.faredrop.xyz").rstrip("/"),
    db_path=Path(os.environ.get("NC_DB_PATH", str(SERVER_DIR / "netflix_connect.db"))),
    tunnel_token=_get("NC_TUNNEL_TOKEN", "tunnel_token"),
    tunnel_config_path=os.environ.get("NC_TUNNEL_CONFIG_PATH", ""),
    tunnel_id=os.environ.get("NC_TUNNEL_ID", ""),
    tunnel_control_token=_get("NC_TUNNEL_CONTROL_TOKEN", "tunnel_control_token"),
    tunnel_max_hours=int(os.environ.get("NC_TUNNEL_MAX_HOURS", "3")),
    home_assistant_url=os.environ.get("NC_HOME_ASSISTANT_URL", ""),
    home_assistant_token=os.environ.get("NC_HOME_ASSISTANT_TOKEN", ""),
    home_assistant_entity_id=os.environ.get(
        "NC_HOME_ASSISTANT_ENTITY_ID",
        "switch.netflix_connect_netflix_connect_cloudflare_tunnel",
    ),
)


def _validate(s: Settings) -> list[str]:
    problems = []
    if len(s.session_secret) < 32:
        problems.append("NC_SESSION_SECRET must be at least 32 characters (use: openssl rand -hex 32)")
    if len(s.dashboard_password) < 12 and not s.app_password_hash:
        problems.append("NC_DASHBOARD_PASSWORD must be at least 12 characters")
    if s.allow_legacy_api_key and len(s.legacy_api_key) < 24:
        problems.append("NC_ALLOW_LEGACY_API_KEY=true requires NC_API_KEY of at least 24 characters")
    return problems


_problems = _validate(settings)
if _problems:
    message = "[CONFIG] " + "; ".join(_problems)
    if settings.production:
        sys.exit(message)
    print(message + " (development mode: continuing)", file=sys.stderr)

ALLOWED_USERS: set[str] = set(settings.users)


def partner_of(user: str) -> str:
    """Return the other user in the two-person pair."""
    a, b = settings.users
    return b if user == a else a


def validate_user(user: str) -> None:
    if user not in ALLOWED_USERS:
        raise ValueError(f"user must be one of {sorted(ALLOWED_USERS)}")
