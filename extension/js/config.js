/**
 * Netflix Connect - Configuration
 * Shared constants used by the content scripts, popup, and setup page.
 */

const NC_API_BASE = 'https://netflix-api.faredrop.xyz';

const NC_CONFIG = {
  API_BASE: NC_API_BASE,
  USERS: ['Parker', 'Emily'],
  DASHBOARD_DEVICES_URL: `${NC_API_BASE}/dashboard/devices`,

  ENDPOINTS: {
    PAIR_START: `${NC_API_BASE}/pair/start`,
    PAIR_POLL: `${NC_API_BASE}/pair/poll`,
    PAIR_LOOKUP: `${NC_API_BASE}/pair/lookup`,
    PAIR_APPROVE: `${NC_API_BASE}/pair/approve`,
    DEVICES: `${NC_API_BASE}/devices`,
    DEVICES_ME: `${NC_API_BASE}/devices/me`,
    EVENTS_TICKET: `${NC_API_BASE}/events/ticket`,
    TELEMETRY: `${NC_API_BASE}/telemetry`,
    EVENTS_STREAM: `${NC_API_BASE}/events/stream`,
    EVENTS_WS: `${NC_API_BASE}/events/ws`,
    COMMAND: `${NC_API_BASE}/command`,
    SYNC: `${NC_API_BASE}/sync`,
    SYNC_DRIFT: `${NC_API_BASE}/sync/drift`,
    SYNC_ALIGN: `${NC_API_BASE}/sync/align`,
    NAV_UPDATE: `${NC_API_BASE}/nav/update`,
    INVITE_SEND: `${NC_API_BASE}/invite/send`,
    INVITE_ACCEPT: `${NC_API_BASE}/invite/accept`,
    INVITE_REJECT: `${NC_API_BASE}/invite/reject`,
    INVITE_STATUS: `${NC_API_BASE}/invite/status`,
    DISCONNECT: `${NC_API_BASE}/disconnect`,
    WATCHLIST: `${NC_API_BASE}/watchlist`,
    WATCHLIST_ADD: `${NC_API_BASE}/watchlist/add`,
    WATCHLIST_REMOVE: `${NC_API_BASE}/watchlist/remove`,
    WATCHLIST_CHECK: `${NC_API_BASE}/watchlist/check`,
    STATS: `${NC_API_BASE}/stats`,
  },

  REALTIME_CHANNELS: 'command,invite,presence,nav',

  // Timing
  TELEMETRY_INTERVAL_MS: 2000,
  FAST_TICK_MS: 300,
  SLOW_DEBOUNCE_MS: 400,
  FAST_DEBOUNCE_MS: 100,
  THROTTLE_MS: 300,
  NAV_DELAY_MS: 500,
  DRIFT_CHECK_INTERVAL_MS: 120000,
  CATCHUP_CHECK_INTERVAL_MS: 2000,
  DRIFT_THRESHOLD_S: 5,
  SEEK_APPLY_THRESHOLD_S: 0.12,
  REMOTE_SUPPRESS_MS: 800,
  REMOTE_SEEK_SUPPRESS_MS: 1500,

  // Chrome follows the TV's clock (TV can't change speed; Chrome can).
  FOLLOW_DEADBAND_S: 0.12,    // closer than this = in sync, play at 1x
  FOLLOW_HARD_S: 2.5,         // further than this = jump instead of nudging
  FOLLOW_GAIN: 0.12,          // rate change per second of drift
  FOLLOW_MAX_NUDGE: 0.10,     // never faster/slower than ±10%
  FOLLOW_SEEK_LEAD_S: 0.35,   // Netflix seek latency compensation
  FOLLOW_SEEK_COOLDOWN_MS: 4000,
  FOLLOW_LOCAL_GRACE_MS: 2500, // ignore TV state right after a local action
  SOFT_SYNC_MAX_S: 10,
  SOFT_SYNC_MIN_S: 0.25,
  SOFT_SYNC_DONE_S: 0.1,
  SOFT_SYNC_TICK_MS: 250,
  SOFT_SYNC_CATCHUP_RATE: 1.25,
  SOFT_SYNC_TIMEOUT_MS: 60000,

  SEGMENT_POLL_MS: 400,

  INITIAL_RETRY_MS: 500,
  MAX_RETRY_MS: 5000,
  WS_FALLBACK_DELAY_MS: 1200,
  WS_PING_INTERVAL_MS: 10000,
  COMMAND_STALE_MS: 5000,
  EXACT_SYNC_THRESHOLD_S: 0.12,
  PAIR_POLL_MS: 3000,
};

function ncForceHttps(url) {
  return url.replace(/^http:\/\//i, 'https://');
}