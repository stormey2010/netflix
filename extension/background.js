// Netflix Connect — background service worker (auth, API proxy, realtime).

importScripts('js/config.js', 'js/auth.js', 'js/updater.js');

let lastActiveTabId = null;
const streamSubscribers = new Set();

const ncBgRealtime = {
  ws: null,
  sseAbort: null,
  stopped: true,
  retryMs: NC_CONFIG.INITIAL_RETRY_MS,
  reconnectTimer: null,
  fallbackTimer: null,
  pingTimer: null,
  authFatal: false,
  streamId: null,
  seq: 0,

  async start() {
    const { token } = await ncAuthRead();
    if (!token) {
      this.stop();
      return;
    }
    this.stop({ keepAuthFatal: this.authFatal });
    this.stopped = false;
    this.retryMs = NC_CONFIG.INITIAL_RETRY_MS;
    this.streamId = crypto.randomUUID?.() || `${Date.now()}-${Math.random()}`;
    this.seq = 0;
    this._connectWebSocket();
  },

  stop(opts = {}) {
    this.stopped = true;
    if (!opts.keepAuthFatal) this.authFatal = false;
    clearTimeout(this.reconnectTimer);
    clearTimeout(this.fallbackTimer);
    clearInterval(this.pingTimer);
    this._stopSSE();
    if (this.ws) {
      const ws = this.ws;
      this.ws = null;
      ws.close();
    }
  },

  wrapSync(payload) {
    this.seq += 1;
    return {
      ...payload,
      event_id: `${this.streamId}:${this.seq}`,
      stream_id: this.streamId,
      seq: this.seq,
      client_sent_ms: Date.now(),
    };
  },

  sendSync(payload) {
    if (this.ws?.readyState !== WebSocket.OPEN) return false;
    const envelope = payload.event_id ? payload : this.wrapSync(payload);
    this.ws.send(JSON.stringify({ type: 'sync', ...envelope }));
    return true;
  },

  broadcast(data) {
    if (!data) return;
    for (const port of streamSubscribers) {
      try { port.postMessage({ type: 'nc.stream.event', data }); } catch {}
    }
  },

  async _connectWebSocket() {
    if (this.stopped || this.authFatal) return;
    clearTimeout(this.reconnectTimer);
    if (this.ws) this.ws.close();

    const { token } = await ncAuthRead();
    if (!token) return;

    const url = new URL(NC_CONFIG.ENDPOINTS.EVENTS_WS);
    url.protocol = 'wss:';
    const ws = new WebSocket(url.toString());
    this.ws = ws;

    this.fallbackTimer = setTimeout(() => {
      if (this.stopped || this.ws?.readyState === WebSocket.OPEN) return;
      this._startSSE();
    }, NC_CONFIG.WS_FALLBACK_DELAY_MS);

    ws.onopen = async () => {
      if (this.ws !== ws || this.stopped) return;
      clearTimeout(this.fallbackTimer);
      this._stopSSE();
      this.retryMs = NC_CONFIG.INITIAL_RETRY_MS;
      const { token: t } = await ncAuthRead();
      if (!t) {
        ws.close();
        return;
      }
      ws.send(JSON.stringify({
        type: 'auth',
        token: t,
        channels: NC_CONFIG.REALTIME_CHANNELS,
      }));
      this._ping();
      clearInterval(this.pingTimer);
      this.pingTimer = setInterval(() => this._ping(), NC_CONFIG.WS_PING_INTERVAL_MS);
    };

    ws.onmessage = (event) => {
      if (this.ws !== ws) return;
      try {
        const data = JSON.parse(event.data || '{}');
        if (data.type === 'pong') {
          this.broadcast({ type: 'pong', ...data });
          return;
        }
        if (data.channel) this.broadcast(data);
      } catch {}
    };

    ws.onerror = () => ws.close();

    ws.onclose = (ev) => {
      if (this.ws !== ws) return;
      this.ws = null;
      clearInterval(this.pingTimer);
      clearTimeout(this.fallbackTimer);
      if (this.stopped) return;

      if (ev.code === 1008) {
        this.authFatal = true;
        this.stop({ keepAuthFatal: true });
        ncAuthRequireSetup().catch(() => {});
        this.broadcast({ type: 'nc.auth.revoked' });
        chrome.tabs.query({}, (tabs) => {
          for (const tab of tabs) {
            if (tab.id) chrome.tabs.sendMessage(tab.id, { type: 'nc.auth.revoked' }).catch(() => {});
          }
        });
        return;
      }

      this._startSSE();
      const delay = Math.min(this.retryMs, NC_CONFIG.MAX_RETRY_MS);
      this.retryMs = Math.min(this.retryMs * 2, NC_CONFIG.MAX_RETRY_MS);
      this.reconnectTimer = setTimeout(() => this._connectWebSocket(), delay);
    };
  },

  async _startSSE() {
    if (this.stopped || this.authFatal || this.sseAbort || this.ws?.readyState === WebSocket.OPEN) return;
    try {
      const { ticket } = await ncAuthPostJson(NC_CONFIG.ENDPOINTS.EVENTS_TICKET, {});
      const streamUrl = new URL(NC_CONFIG.ENDPOINTS.EVENTS_STREAM);
      streamUrl.searchParams.set('ticket', ticket);
      streamUrl.searchParams.set('channels', NC_CONFIG.REALTIME_CHANNELS);
      const controller = new AbortController();
      this.sseAbort = controller;
      const res = await fetch(streamUrl.toString(), { signal: controller.signal });
      if (!res.ok || !res.body) throw new Error(`SSE ${res.status}`);
      const reader = res.body.getReader();
      const decoder = new TextDecoder();
      let buffer = '';
      while (!this.stopped && !controller.signal.aborted) {
        const { done, value } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });
        const parts = buffer.split('\n\n');
        buffer = parts.pop() || '';
        for (const chunk of parts) {
          const line = chunk.split('\n').find((l) => l.startsWith('data:'));
          if (!line) continue;
          try {
            const data = JSON.parse(line.slice(5).trim());
            if (data.channel) this.broadcast(data);
          } catch {}
        }
      }
    } catch {
      // reconnect handled by WS loop
    } finally {
      this.sseAbort = null;
    }
  },

  _stopSSE() {
    if (this.sseAbort) {
      this.sseAbort.abort();
      this.sseAbort = null;
    }
  },

  _ping() {
    if (this.ws?.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify({ type: 'ping', client_sent_ms: Date.now() }));
    }
  },
};

function notifyActiveTab(tabId, active) {
  if (!Number.isInteger(tabId) || tabId < 0) return;
  chrome.tabs.sendMessage(tabId, { type: 'nc.activeTab', active }).catch(() => {});
}

async function syncActiveTab(tabId) {
  if (lastActiveTabId !== null && lastActiveTabId !== tabId) {
    notifyActiveTab(lastActiveTabId, false);
  }
  lastActiveTabId = Number.isInteger(tabId) ? tabId : null;
  if (lastActiveTabId !== null) notifyActiveTab(lastActiveTabId, true);
}

async function readActiveTabId() {
  const [tab] = await chrome.tabs.query({ active: true, lastFocusedWindow: true });
  return Number.isInteger(tab?.id) ? tab.id : null;
}

chrome.tabs.onActivated.addListener(({ tabId }) => {
  syncActiveTab(tabId).catch(() => {});
});

chrome.windows.onFocusChanged.addListener((windowId) => {
  if (windowId === chrome.windows.WINDOW_ID_NONE) {
    syncActiveTab(null).catch(() => {});
    return;
  }
  readActiveTabId().then(syncActiveTab).catch(() => {});
});

chrome.tabs.onRemoved.addListener((tabId) => {
  if (lastActiveTabId === tabId) lastActiveTabId = null;
});

chrome.storage.onChanged.addListener((changes, area) => {
  if (area !== 'local') return;
  if (changes[NC_AUTH_STORAGE.TOKEN]) {
    const token = changes[NC_AUTH_STORAGE.TOKEN].newValue;
    if (token) {
      ncBgRealtime.authFatal = false;
      ncBgRealtime.start().catch(() => {});
    } else {
      ncBgRealtime.stop();
    }
  }
  if (changes[NC_AUTH_STORAGE.USER]?.newValue) {
    const user = changes[NC_AUTH_STORAGE.USER].newValue;
    chrome.tabs.query({}, (tabs) => {
      for (const tab of tabs) {
        if (tab.id) chrome.tabs.sendMessage(tab.id, { type: 'nc.auth.changed', user }).catch(() => {});
      }
    });
  }
});

chrome.runtime.onConnect.addListener((port) => {
  if (port.name !== 'nc.stream') return;
  streamSubscribers.add(port);
  port.onDisconnect.addListener(() => streamSubscribers.delete(port));
  ncAuthRead().then(async ({ token }) => {
    if (!token) return;
    ncBgRealtime.start().catch(() => {});
    // The server only sends `init` when the socket first opens. A tab that
    // connects later must still learn about an existing session, so send it
    // a fresh snapshot now.
    try {
      const res = await ncAuthFetch(NC_CONFIG.ENDPOINTS.INVITE_STATUS, { method: 'GET' });
      if (!res.ok) return;
      const st = await res.json();
      port.postMessage({
        type: 'nc.stream.event',
        data: { channel: 'init', invite: st.invite || null, connection: st.connection || null, server_sent_ms: Date.now() },
      });
    } catch {}
  });
});

chrome.runtime.onMessage.addListener((message, sender, sendResponse) => {
  const type = message?.type;

  if (type === 'nc.getActiveTab') {
    readActiveTabId()
      .then((tabId) => {
        lastActiveTabId = tabId;
        sendResponse({
          ok: true,
          active: Number.isInteger(sender.tab?.id) && sender.tab.id === tabId,
        });
      })
      .catch(() => sendResponse({ ok: false, active: false }));
    return true;
  }

  if (type === 'nc.auth.getUser') {
    ncAuthRead()
      .then(({ user }) => sendResponse({ ok: true, user: user || null }))
      .catch(() => sendResponse({ ok: false, user: null }));
    return true;
  }

  if (type === 'nc.api.request') {
    const { url, method = 'GET', body } = message;
    let target;
    try { target = new URL(url, NC_API_BASE); } catch { target = null; }
    // Never attach the bearer token to anything but our own API origin.
    if (!target || target.origin !== new URL(NC_API_BASE).origin || !['GET', 'POST', 'DELETE'].includes(method)) {
      sendResponse({ ok: false, status: 0, json: null, error: 'blocked' });
      return false;
    }
    (async () => {
      try {
        const res = await ncAuthFetch(target.href, {
          method,
          body: body !== undefined ? JSON.stringify(body) : undefined,
          headers: body !== undefined ? { 'Content-Type': 'application/json' } : {},
        });
        const text = await res.text();
        let json = null;
        try { json = text ? JSON.parse(text) : null; } catch {}
        sendResponse({
          ok: res.ok,
          status: res.status,
          json,
          error: res.ok ? null : (json?.detail || text || `HTTP ${res.status}`),
        });
      } catch (e) {
        sendResponse({ ok: false, status: 0, json: null, error: e.message || String(e) });
      }
    })();
    return true;
  }

  if (type === 'nc.stream.start') {
    ncBgRealtime.start().catch(() => {});
    sendResponse({ ok: true });
    return true;
  }

  if (type === 'nc.stream.sendSync') {
    const viaWs = ncBgRealtime.sendSync(message.payload || {});
    sendResponse({ ok: viaWs });
    return true;
  }

  if (type === 'nc.stream.wrapSync') {
    sendResponse({ ok: true, payload: ncBgRealtime.wrapSync(message.payload || {}) });
    return true;
  }

  return false;
});

chrome.runtime.onInstalled.addListener((details) => {
  (async () => {
    const { token } = await ncAuthRead();
    if (details.reason === 'install' && !token) {
      chrome.tabs.create({ url: ncSetupUrl() });
    }
    chrome.storage.sync.remove(['user']);
    chrome.storage.sync.set({ autoInstallUpdates: false });
    if (token) ncBgRealtime.start().catch(() => {});
  })();
  ncEnsureUpdateAlarm();
});

chrome.runtime.onStartup.addListener(() => {
  ncEnsureUpdateAlarm();
  ncAuthRead().then(async ({ token }) => {
    if (!token) return;
    ncBgRealtime.start().catch(() => {});
    // The server only sends `init` when the socket first opens. A tab that
    // connects later must still learn about an existing session, so send it
    // a fresh snapshot now.
    try {
      const res = await ncAuthFetch(NC_CONFIG.ENDPOINTS.INVITE_STATUS, { method: 'GET' });
      if (!res.ok) return;
      const st = await res.json();
      port.postMessage({
        type: 'nc.stream.event',
        data: { channel: 'init', invite: st.invite || null, connection: st.connection || null, server_sent_ms: Date.now() },
      });
    } catch {}
  });
});

chrome.alarms.onAlarm.addListener((alarm) => {
  if (alarm.name !== NC_UPDATE_ALARM) return;
  ncMaybeAutoUpdate().catch(() => {});
});

ncEnsureUpdateAlarm();
ncAuthRead().then(({ token }) => {
  if (token) ncBgRealtime.start().catch(() => {});
});