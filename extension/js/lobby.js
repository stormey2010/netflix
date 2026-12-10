/**
 * Netflix Connect - Lobby + pause screens (Chrome is the host).
 *
 * Lobby: when a title opens during a session, both sides load it paused.
 * The TV shows "Waiting for <host>"; this tab shows a Netflix-style screen to
 * pick where to start (TV's spot or this browser's spot) and start for both.
 *
 * Pause screen: whoever pauses sees "You paused · Resume"; the other side
 * sees "<name> paused · Resume".
 *
 * Messages (WebSocket sync, relayed to partner as channel "command"):
 *   lobby_open  host->TV  {seconds, media_id, title, duration}
 *   lobby_ready TV->host  {seconds, media_id, paused}
 *   lobby_start host->TV  {seconds, choice: "tv"|"host", media_id}
 *   lobby_cancel host->TV
 */

const ncLobby = {
  open: false,
  mediaId: null,
  tv: null,
  choice: 'host',
  openedAt: 0,
  _root: null,
  _els: {},
  _mode: null, // 'lobby' | 'paused' | null
  _refresh: null,

  isOpen() {
    return this.open;
  },

  /** Netflix is a single-page app: watch for the title changing under us. */
  watch() {
    if (this._watchTimer) return;
    this._watchTimer = setInterval(() => {
      if (!ncSync.sessionEnabled) return;
      const id = ncGetMediaId();
      if (!id) {
        // Back on the home/browse page: drop any lobby or pause screen.
        if (this.mediaId) this.reset();
        this.hidePaused();
        return;
      }
      if (id !== this.mediaId && ncGetVideo()?.readyState >= 1) this.maybeOpen();
    }, 1000);
  },

  stopWatching() {
    clearInterval(this._watchTimer);
    this._watchTimer = null;
    this.reset();
    this._hide();
  },

  // ---------------------------------------------------------------- lobby

  /** Called when a video appears or the session activates. */
  maybeOpen() {
    if (!ncSync.sessionEnabled || ncProviderKey() !== 'netflix') return;
    const id = ncGetMediaId();
    const v = ncGetVideo();
    if (!id || !v) return;
    if (this.mediaId === id) return; // already handled this title
    // Already watching together on this title (e.g. page reload)? Don't interrupt.
    const t = ncFollower.lastTick;
    if (ncFollower.active() && t && t.media_id === id && t.paused === false) {
      this.mediaId = id;
      return;
    }
    this.mediaId = id;
    this.tv = (this._earlyReady && this._earlyReady.media_id === id) ? this._earlyReady : null;
    this.choice = 'host';
    this.open = true;
    this.openedAt = Date.now();
    ncPlayer.silentPause();
    this._holdPaused(v);
    this._send('lobby_open', v.currentTime, {
      title: ncProviderTitle() || undefined,
      duration: ncGetDuration(v) || undefined,
    });
    this._render('lobby');
    clearInterval(this._refresh);
    this._refresh = setInterval(() => this._updateLobby(), 500);
  },

  /** Netflix sometimes auto-resumes right after load; keep it paused while the lobby is up. */
  _holdPaused(v) {
    const until = Date.now() + 8000;
    const keep = () => {
      if (!this.open || Date.now() > until) return;
      if (!v.paused) ncPlayer.silentPause();
      setTimeout(keep, 250);
    };
    setTimeout(keep, 250);
  },

  handle(data) {
    if (data.source_user && data.source_user === ncUser.current) return;
    if (data.command === 'lobby_cancel') {
      // TV closed its waiting screen or went home.
      this._earlyReady = null;
      if (this.open) this._close();
      this.hidePaused();
      return;
    }
    if (data.command === 'lobby_ready') {
      const ready = {
        seconds: Number(data.seconds),
        media_id: data.media_id || null,
        at: Date.now(),
      };
      if (!this.open) {
        this._earlyReady = ready;
        return;
      }
      this.tv = ready;
      this._updateLobby();
    }
  },

  start() {
    if (!this.open) return;
    const v = ncGetVideo();
    if (!v) return;
    const useTv = this.choice === 'tv' && this.tv && Number.isFinite(this.tv.seconds);
    const target = useTv ? this.tv.seconds : v.currentTime;
    this._send('lobby_start', target, { choice: useTv ? 'tv' : 'host' });
    ncFollower.noteLocalAction();
    ncFollower.lastSeekAt = Date.now();
    if (useTv && Math.abs(v.currentTime - target) > 0.5) ncPlayer._hardSeek(target);
    ncPlayer._markAll(1200);
    ncPlayer._forcePlay();
    this._close();
  },

  cancel() {
    if (!this.open) return;
    this._send('lobby_cancel', ncGetVideo()?.currentTime || 0);
    this._close();
  },

  _close() {
    this.open = false;
    clearInterval(this._refresh);
    this._refresh = null;
    this._hide();
  },

  /** Leaving a title resets so the next one gets a lobby. */
  reset() {
    // Left the title (back to browse): the TV pauses and shows "Parker went back to browse".
    if (this.mediaId) this._send('host_left', ncGetVideo()?.currentTime || 0);
    if (this.open) this._close();
    this.mediaId = null;
  },

  _send(command, seconds, extra = {}) {
    const payload = {
      command,
      seconds: Math.round((Number(seconds) || 0) * 1000) / 1000,
      service: 'netflix',
      media_id: this.mediaId || ncGetMediaId() || undefined,
      event_id: crypto.randomUUID?.(),
      client_sent_ms: Date.now(),
      ...extra,
    };
    ncStream.sendSync(payload).then((ok) => {
      if (!ok) ncPost(NC_CONFIG.ENDPOINTS.SYNC, payload).catch(() => {});
    });
  },

  // ---------------------------------------------------------------- pause screen

  showPaused(byUser /* null = me */) {
    if (this.open || !ncSync.sessionEnabled) return;
    const v = ncGetVideo();
    if (!v) return;
    this._pausedBy = byUser || null;
    this._scrubbing = false;
    this._render('paused');
  },

  /** Partner is fast-forwarding/rewinding on the TV: we wait, then jump to their spot. */
  showScrubbing(byUser) {
    if (this.open || !ncSync.sessionEnabled || !ncGetVideo()) return;
    this._pausedBy = byUser || 'Partner';
    this._scrubbing = true;
    this._render('paused');
  },

  hidePaused() {
    if (this._mode === 'paused') this._hide();
  },

  resume() {
    this._hide();
    ncSync.clearHoldPause();
    // A real user action: the normal 'play' listener relays it to the TV.
    ncPlayer._forcePlay();
  },

  // ---------------------------------------------------------------- rendering

  _ensureRoot() {
    if (this._root) {
      this._mount();
      return;
    }
    const host = document.createElement('div');
    host.id = 'nc-overlay-host';
    host.style.cssText = 'position:fixed;inset:0;z-index:2147483646;pointer-events:none;';
    const shadow = host.attachShadow({ mode: 'open' });
    shadow.innerHTML = `<style>${NC_LOBBY_CSS}</style><div class="scrim" part="scrim"></div><div class="stage"></div>`;
    this._root = host;
    this._shadow = shadow;
    this._stage = shadow.querySelector('.stage');
    this._scrim = shadow.querySelector('.scrim');
    // Keep keys inside our UI from reaching the Netflix player.
    host.addEventListener('keydown', (e) => e.stopPropagation());
    document.addEventListener('fullscreenchange', () => this._mount());
    window.addEventListener('keydown', (e) => this._onKey(e), true);
    this._mount();
  },

  _mount() {
    const parent = document.fullscreenElement || document.body || document.documentElement;
    if (this._root && this._root.parentNode !== parent) parent.appendChild(this._root);
  },

  _onKey(e) {
    if (!this._mode) return;
    const k = e.key;
    if (this._mode === 'lobby') {
      if (k === 'ArrowLeft' || k === 'ArrowRight') {
        this._pick(k === 'ArrowLeft' ? 'tv' : 'host');
      } else if (k === 'Enter' || k === ' ') {
        this.start();
      } else if (k === 'Escape') {
        this.cancel();
      } else {
        return;
      }
    } else if (this._mode === 'paused') {
      if (k === ' ' || k === 'Enter' || k === 'k') this.resume();
      else if (k === 'Escape') this._hide();
      else return;
    }
    e.preventDefault();
    e.stopPropagation();
  },

  _render(mode) {
    this._ensureRoot();
    this._mode = mode;
    // The pause screen must not block Netflix's controls (seek bar, ±10 s):
    // only its own panel takes clicks. The lobby is modal.
    this._root.style.pointerEvents = mode === 'lobby' ? 'auto' : 'none';
    const partner = ncUser.partner || 'Partner';
    const title = ncProviderTitle() || '';
    const v = ncGetVideo();

    if (mode === 'lobby') {
      this._stage.innerHTML = `
        <div class="panel enter">
          <div class="kicker"><span class="logo">N</span>WATCH TOGETHER</div>
          <h1>Ready to start?</h1>
          <div class="sub" data-el="title"></div>
          <div class="pills">
            <div class="pill" data-el="tvpill"><i class="dot wait"></i><span data-el="tvtext"></span></div>
            <div class="pill hidden" data-el="matchpill"><span data-el="matchtext"></span></div>
            <div class="pill muted hidden" data-el="durpill"><span data-el="durtext"></span></div>
          </div>
          <div class="label">Start both from</div>
          <div class="choices">
            <button class="card" data-choice="tv">
              <div class="card-top">${NC_ICON_TV}<span data-el="tvname"></span></div>
              <div class="time" data-el="tvtime">--:--</div>
              <div class="hint" data-el="tvhint">Waiting for the TV…</div>
            </button>
            <button class="card" data-choice="host">
              <div class="card-top">${NC_ICON_LAPTOP}<span>This browser</span></div>
              <div class="time" data-el="hosttime">--:--</div>
              <div class="hint">Where you are</div>
            </button>
          </div>
          <div class="actions">
            <button class="btn play" data-el="start">${NC_ICON_PLAY}<span>Start for both</span></button>
            <button class="btn ghost" data-el="cancel">Not now</button>
          </div>
          <div class="foot" data-el="foot"></div>
        </div>`;
      this._els = {};
      this._stage.querySelectorAll('[data-el]').forEach((el) => { this._els[el.dataset.el] = el; });
      this._els.title.textContent = title;
      this._els.tvname.textContent = `${partner}'s TV`;
      this._els.foot.textContent = `${partner} can pause anytime from the TV.`;
      this._stage.querySelectorAll('.card').forEach((c) => {
        c.addEventListener('click', () => { this._userPicked = true; this._pick(c.dataset.choice); });
      });
      this._els.start.addEventListener('click', () => this.start());
      this._els.cancel.addEventListener('click', () => this.cancel());
      this._userPicked = false;
      this._pick(this.choice);
      this._updateLobby();
      this._els.start.focus({ preventScroll: true });
    } else {
      const mine = !this._pausedBy;
      this._stage.innerHTML = `
        <div class="panel enter">
          <div class="kicker"><span class="logo">N</span>${this._scrubbing ? 'SKIPPING' : 'PAUSED'}</div>
          <h1 data-el="who"></h1>
          <div class="sub" data-el="meta"></div>
          <div class="actions">
            <button class="btn play" data-el="resume">${NC_ICON_PLAY}<span>${mine ? 'Play' : 'Resume'}</span></button>
          </div>
          <div class="foot" data-el="foot"></div>
        </div>`;
      this._els = {};
      this._stage.querySelectorAll('[data-el]').forEach((el) => { this._els[el.dataset.el] = el; });
      this._els.who.textContent = this._scrubbing ? `${this._pausedBy} is skipping around`
        : (mine ? 'You paused' : `${this._pausedBy} paused`);
      const pos = v ? ncFmtTime(v.currentTime) : '';
      this._els.meta.textContent = [title, pos].filter(Boolean).join('  ·  ');
      this._els.foot.textContent = this._scrubbing ? "You'll jump to their spot when they're done."
        : (mine ? `Paused for ${partner} too.` : 'Resume plays it for both of you.');
      this._els.resume.addEventListener('click', () => this.resume());
      this._els.resume.focus({ preventScroll: true });
    }
    this._scrim.classList.add('on');
  },

  _pick(choice) {
    if (choice === 'tv' && !(this.tv && Number.isFinite(this.tv.seconds))) return;
    this.choice = choice;
    this._stage.querySelectorAll('.card').forEach((c) => c.classList.toggle('sel', c.dataset.choice === choice));
  },

  _updateLobby() {
    if (this._mode !== 'lobby' || !this._els.tvtext) return;
    const partner = ncUser.partner || 'Partner';
    const v = ncGetVideo();
    if (v) this._els.hosttime.textContent = ncFmtTime(v.currentTime);
    const dur = v ? ncGetDuration(v) : null;
    if (dur) {
      this._els.durpill.classList.remove('hidden');
      this._els.durtext.textContent = `${ncFmtTime(dur)} episode`;
    }

    const tvCard = this._stage.querySelector('.card[data-choice="tv"]');
    const dot = this._els.tvpill.querySelector('.dot');
    if (this.tv && Number.isFinite(this.tv.seconds)) {
      dot.className = 'dot ok';
      this._els.tvtext.textContent = `${partner}'s TV is ready`;
      this._els.tvtime.textContent = ncFmtTime(this.tv.seconds);
      this._els.tvhint.textContent = `Where ${partner} left off`;
      tvCard.disabled = false;
      const same = !this.tv.media_id || this.tv.media_id === this.mediaId;
      this._els.matchpill.classList.remove('hidden');
      this._els.matchpill.className = `pill ${same ? 'good' : 'warn'}`;
      this._els.matchtext.textContent = same ? '✓  Same episode' : '⚠  TV is on a different title';
      this._els.start.querySelector('span').textContent = 'Start for both';
    } else {
      const waited = Date.now() - this.openedAt;
      dot.className = 'dot wait';
      this._els.tvtext.textContent = waited > 20000
        ? `${partner}'s TV isn't ready yet`
        : `Getting ${partner}'s TV ready…`;
      tvCard.disabled = true;
      this._els.tvhint.textContent = 'Waiting for the TV…';
      this._els.start.querySelector('span').textContent = waited > 20000 ? 'Start anyway' : 'Start for both';
    }
  },

  _hide() {
    this._mode = null;
    if (!this._root) return;
    this._root.style.pointerEvents = 'none';
    this._scrim.classList.remove('on');
    const panel = this._stage.querySelector('.panel');
    if (panel) {
      panel.classList.add('leave');
      setTimeout(() => { if (!this._mode) this._stage.innerHTML = ''; }, 220);
    }
  },
};

function ncFmtTime(sec) {
  if (!Number.isFinite(sec) || sec < 0) return '--:--';
  const t = Math.floor(sec);
  const h = Math.floor(t / 3600);
  const m = Math.floor((t % 3600) / 60);
  const s = t % 60;
  return h > 0 ? `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}` : `${m}:${String(s).padStart(2, '0')}`;
}

const NC_ICON_PLAY = '<svg viewBox="0 0 24 24" width="24" height="24" aria-hidden="true"><path fill="currentColor" d="M5 2.7a1 1 0 0 1 1.48-.88l16.93 9.3a1 1 0 0 1 0 1.76l-16.93 9.3A1 1 0 0 1 5 21.31z"/></svg>';
const NC_ICON_TV = '<svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true"><path fill="none" stroke="currentColor" stroke-width="2" d="M3 5h18v12H3zM8 21h8"/></svg>';
const NC_ICON_LAPTOP = '<svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true"><path fill="none" stroke="currentColor" stroke-width="2" d="M4 6h16v10H4zM2 19h20"/></svg>';

const NC_LOBBY_CSS = `
  :host { all: initial; }
  * { box-sizing: border-box; }
  .scrim {
    position: fixed; inset: 0; opacity: 0; transition: opacity .28s ease;
    background:
      linear-gradient(90deg, rgba(0,0,0,.94) 0%, rgba(0,0,0,.82) 34%, rgba(0,0,0,.35) 68%, rgba(0,0,0,.15) 100%),
      linear-gradient(0deg, rgba(0,0,0,.6) 0%, rgba(0,0,0,0) 40%);
    pointer-events: none;
  }
  .scrim.on { opacity: 1; }
  .stage { position: fixed; inset: 0; pointer-events: none; }
  .panel {
    pointer-events: auto;
    position: absolute; left: clamp(24px, 6vw, 96px); top: 50%; transform: translateY(-50%);
    width: min(600px, calc(100vw - 48px));
    color: #fff;
    font-family: 'Netflix Sans', 'Helvetica Neue', Helvetica, Arial, sans-serif;
    -webkit-font-smoothing: antialiased;
  }
  .panel.enter { animation: in .38s cubic-bezier(.2,.8,.2,1) both; }
  .panel.leave { animation: out .2s ease both; }
  @keyframes in { from { opacity: 0; transform: translate(-16px, -50%); } to { opacity: 1; transform: translate(0, -50%); } }
  @keyframes out { to { opacity: 0; transform: translate(-8px, -50%); } }
  .kicker { display: flex; align-items: center; gap: 10px; font-size: 13px; font-weight: 700; letter-spacing: .2em; color: rgba(255,255,255,.72); }
  .logo { display: inline-grid; place-items: center; width: 22px; height: 22px; border-radius: 3px; background: #e50914; color: #fff; font-weight: 800; letter-spacing: 0; font-size: 14px; }
  h1 { margin: 14px 0 6px; font-size: clamp(34px, 4.2vw, 56px); font-weight: 700; line-height: 1.05; letter-spacing: -.01em; text-shadow: 0 2px 12px rgba(0,0,0,.4); }
  .sub { font-size: 19px; color: rgba(255,255,255,.72); min-height: 1.2em; }
  .pills { display: flex; flex-wrap: wrap; gap: 8px; margin: 22px 0 26px; }
  .pill { display: inline-flex; align-items: center; gap: 8px; padding: 7px 14px; border-radius: 999px; background: rgba(255,255,255,.1); font-size: 14px; font-weight: 500; backdrop-filter: blur(6px); }
  .pill.good { background: rgba(70, 211, 105, .16); color: #7ee29b; }
  .pill.warn { background: rgba(245, 185, 66, .18); color: #f5c76b; }
  .pill.muted { color: rgba(255,255,255,.7); }
  .hidden { display: none; }
  .dot { width: 8px; height: 8px; border-radius: 50%; display: inline-block; }
  .dot.ok { background: #46d369; box-shadow: 0 0 0 4px rgba(70,211,105,.18); }
  .dot.wait { background: #f5b942; animation: pulse 1.2s ease-in-out infinite; }
  @keyframes pulse { 50% { opacity: .35; } }
  .label { font-size: 13px; letter-spacing: .14em; text-transform: uppercase; color: rgba(255,255,255,.55); margin-bottom: 10px; font-weight: 700; }
  .choices { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; margin-bottom: 26px; }
  .card {
    all: unset; cursor: pointer; padding: 16px 18px 14px; border-radius: 6px;
    background: rgba(255,255,255,.08); border: 2px solid rgba(255,255,255,0);
    transition: background .15s, border-color .15s, transform .15s; color: #fff;
    font-family: inherit;
  }
  .card:hover:not(:disabled) { background: rgba(255,255,255,.14); }
  .card.sel { border-color: #fff; background: rgba(255,255,255,.16); }
  .card:focus-visible { outline: 2px solid #fff; outline-offset: 2px; }
  .card:disabled { opacity: .45; cursor: default; }
  .card-top { display: flex; align-items: center; gap: 8px; font-size: 14px; color: rgba(255,255,255,.8); font-weight: 500; }
  .time { font-size: 34px; font-weight: 700; margin: 8px 0 2px; font-variant-numeric: tabular-nums; letter-spacing: -.01em; }
  .hint { font-size: 13px; color: rgba(255,255,255,.55); }
  .actions { display: flex; gap: 12px; align-items: center; }
  .btn {
    all: unset; cursor: pointer; display: inline-flex; align-items: center; gap: 12px;
    padding: 12px 30px 12px 24px; border-radius: 4px; font-size: 19px; font-weight: 700;
    font-family: inherit; transition: background .15s, transform .1s;
  }
  .btn:active { transform: scale(.98); }
  .btn.play { background: #fff; color: #000; }
  .btn.play:hover, .btn.play:focus-visible { background: rgba(255,255,255,.78); }
  .btn.ghost { background: rgba(109,109,110,.7); color: #fff; padding: 12px 24px; }
  .btn.ghost:hover, .btn.ghost:focus-visible { background: rgba(109,109,110,.45); }
  .btn:focus-visible { outline: 2px solid #fff; outline-offset: 3px; }
  .foot { margin-top: 22px; font-size: 14px; color: rgba(255,255,255,.5); }
`;
