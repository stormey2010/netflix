/** Content-script realtime client — transport runs in the service worker. */
const ncStream = {
  handlers: {},
  stopped: true,
  port: null,
  serverOffsetMs: 0,
  rttMs: null,
  streamId: null,
  seq: 0,

  on(channel, fn) {
    (this.handlers[channel] ||= []).push(fn);
  },

  start() {
    this.stop();
    this.stopped = false;
    this.streamId = crypto.randomUUID?.() || `${Date.now()}-${Math.random()}`;
    this.seq = 0;

    if (!this.port) {
      this.port = chrome.runtime.connect({ name: 'nc.stream' });
      this.port.onMessage.addListener((msg) => {
        if (msg?.type === 'nc.stream.event') this._handleEvent(msg.data);
      });
      this.port.onDisconnect.addListener(() => {
        this.port = null;
        if (!this.stopped) setTimeout(() => this.start(), NC_CONFIG.INITIAL_RETRY_MS);
      });
    }

    chrome.runtime.sendMessage({ type: 'nc.stream.start' });
  },

  _handleEvent(data) {
    if (!data) return;
    if (data.type === 'nc.auth.revoked') {
      this.stop();
      return;
    }
    if (data.type === 'pong') {
      this._handlePong(data);
      return;
    }
    this.dispatch(data);
  },

  stop() {
    this.stopped = true;
    if (this.port) {
      try { this.port.disconnect(); } catch {}
      this.port = null;
    }
  },

  restart() {
    this.start();
  },

  wrapSync(payload) {
    return new Promise((resolve) => {
      chrome.runtime.sendMessage(
        { type: 'nc.stream.wrapSync', payload },
        (res) => resolve(res?.payload || payload),
      );
    });
  },

  sendSync(payload) {
    return new Promise((resolve) => {
      chrome.runtime.sendMessage({ type: 'nc.stream.sendSync', payload }, (res) => {
        if (chrome.runtime.lastError) resolve(false);
        else resolve(!!res?.ok);
      });
    });
  },

  _ping() {
    // Pings are sent from the service worker.
  },

  _handlePong(data) {
    const receivedAt = Date.now();
    const sentAt = Number(data.client_sent_ms);
    const serverReceived = Number(data.server_received_ms);
    const serverSent = Number(data.server_sent_ms);
    if (![sentAt, serverReceived, serverSent].every(Number.isFinite)) return;
    const rtt = Math.max(0, receivedAt - sentAt - (serverSent - serverReceived));
    const offset = ((serverReceived - sentAt) + (serverSent - receivedAt)) / 2;
    const firstSample = this.rttMs === null;
    this.rttMs = firstSample ? rtt : this.rttMs * 0.75 + rtt * 0.25;
    this.serverOffsetMs = firstSample ? offset : this.serverOffsetMs * 0.75 + offset * 0.25;
  },

  estimatedEventAgeMs(data) {
    const received = Number(data.server_received_ms);
    if (Number.isFinite(received) && this.rttMs !== null) {
      return Math.max(0, Date.now() + this.serverOffsetMs - received);
    }
    const sent = Number(data.client_sent_ms);
    if (Number.isFinite(sent)) return Math.max(0, Date.now() - sent);
    if (Number.isFinite(received)) {
      return Math.max(0, Date.now() + this.serverOffsetMs - received);
    }
    return 0;
  },

  dispatch(data) {
    if (!data?.channel || data.channel === 'heartbeat') return;
    if (this.rttMs === null && Number.isFinite(Number(data.server_sent_ms))) {
      this.serverOffsetMs = Number(data.server_sent_ms) - Date.now();
    }
    if (data.target_user && ncUser.current && data.target_user !== ncUser.current) return;
    for (const fn of this.handlers[data.channel] || []) {
      try { fn(data); }
      catch (e) { console.error(`[Netflix Connect] ${data.channel} handler error:`, e); }
    }
  },
};