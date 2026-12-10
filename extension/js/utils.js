/**
 * Netflix Connect - Utilities
 * Video inspection, networking, and timing helpers shared by all modules.
 */

// === Video helpers ===

function ncGetVideo() {
  try { return ncProviderAdapter().findVideo?.() || null; } catch { return null; }
}

function ncIsPlaying(video) {
  return !video.paused && !video.ended && video.playbackRate > 0 && video.readyState >= 2;
}

function ncNetworkStateLabel(state) {
  switch (state) {
    case 0: return 'NETWORK_EMPTY';
    case 1: return 'NETWORK_IDLE';
    case 2: return 'NETWORK_LOADING';
    case 3: return 'NETWORK_NO_SOURCE';
    default: return 'UNKNOWN';
  }
}

function ncReadQuality(video) {
  let frames = null;
  let dropped = null;
  try {
    if (typeof video.getVideoPlaybackQuality === 'function') {
      const q = video.getVideoPlaybackQuality();
      if (q) {
        frames = Number.isFinite(q.totalVideoFrames) ? q.totalVideoFrames : null;
        dropped = Number.isFinite(q.droppedVideoFrames) ? q.droppedVideoFrames : null;
      }
    } else {
      frames = Number.isFinite(video.webkitDecodedFrameCount) ? video.webkitDecodedFrameCount : null;
      dropped = Number.isFinite(video.webkitDroppedFrameCount) ? video.webkitDroppedFrameCount : null;
    }
  } catch {}
  return { frames, dropped };
}

function ncDescribeVideo(video) {
  const { frames, dropped } = ncReadQuality(video);
  const pageUrl = window.location?.href || null;
  const cleanPageUrl = pageUrl ? pageUrl.split('?')[0] : null;

  return {
    currentTimeS: Number.isFinite(video.currentTime) ? video.currentTime : null,
    durationS: ncGetDuration(video),
    playbackRate: Number.isFinite(video.playbackRate) ? video.playbackRate : null,
    volume: Number.isFinite(video.volume) ? video.volume : null,
    muted: !!video.muted,
    ended: !!video.ended,
    seeking: !!video.seeking,
    readyState: video.readyState,
    networkState: video.networkState,
    frames,
    dropped,
    sourceId: ncGetMediaId(),
    sourceUrl: cleanPageUrl,
    provider: ncProviderKey(),
    providerName: ncProviderName(),
    title: ncProviderTitle(),
    context: ncGetPlaybackContext(video),
  };
}

// === Page helpers ===

function ncGetPageType() {
  try { return ncProviderAdapter().pageType?.() || 'other'; } catch { return 'other'; }
}

function ncGetWatchId() {
  return ncGetMediaId();
}

function ncGetMediaId() {
  try { return ncProviderAdapter().mediaId?.() || null; } catch { return null; }
}

function ncGetDuration(video) {
  try {
    const value = ncProviderAdapter().duration?.(video) ?? video?.duration;
    return Number.isFinite(value) ? value : null;
  } catch { return Number.isFinite(video?.duration) ? video.duration : null; }
}

// === Timing helpers ===

function ncThrottle(fn, ms) {
  let lastCall = 0;
  return function (...args) {
    const now = Date.now();
    if (now - lastCall >= ms) {
      lastCall = now;
      fn.apply(this, args);
    }
  };
}

function ncDeferredCall(fn) {
  if (typeof requestIdleCallback === 'function') {
    requestIdleCallback(() => fn(), { timeout: 500 });
  } else {
    setTimeout(fn, 0);
  }
}

// === Networking (proxied via background — no token in content scripts) ===

function ncApiRequest(url, method, body) {
  return new Promise((resolve, reject) => {
    chrome.runtime.sendMessage(
      { type: 'nc.api.request', url, method, body },
      (response) => {
        if (chrome.runtime.lastError) {
          reject(new Error(chrome.runtime.lastError.message));
          return;
        }
        if (!response?.ok) {
          reject(new Error(response?.error || `HTTP ${response?.status || 0}`));
          return;
        }
        resolve(response.json);
      },
    );
  });
}

async function ncPost(endpoint, data) {
  return ncApiRequest(endpoint, 'POST', data);
}

async function ncGet(endpoint) {
  return ncApiRequest(endpoint, 'GET');
}

// === Unified ticker ===
// Two shared intervals (fast: URL/modal polling, slow: telemetry) instead of
// each module owning its own setInterval.

const ncTicker = {
  fastCallbacks: [],
  slowCallbacks: [],
  fastIntervalId: null,
  slowIntervalId: null,
  started: false,

  onFastTick(fn) { this.fastCallbacks.push(fn); },
  onSlowTick(fn) { this.slowCallbacks.push(fn); },

  off(fn) {
    this.fastCallbacks = this.fastCallbacks.filter((f) => f !== fn);
    this.slowCallbacks = this.slowCallbacks.filter((f) => f !== fn);
  },

  start() {
    if (this.started) return;
    this.started = true;
    const run = (fns) => fns.forEach((fn) => {
      try { fn(); } catch (e) { console.error('[Netflix Connect] tick error:', e); }
    });
    this.fastIntervalId = setInterval(() => run(this.fastCallbacks), NC_CONFIG.FAST_TICK_MS);
    this.slowIntervalId = setInterval(() => run(this.slowCallbacks), NC_CONFIG.TELEMETRY_INTERVAL_MS);
  },

  stop() {
    clearInterval(this.fastIntervalId);
    clearInterval(this.slowIntervalId);
    this.fastIntervalId = null;
    this.slowIntervalId = null;
    this.started = false;
  },
};
