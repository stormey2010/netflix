/**
 * Netflix Connect - Popup
 * Session management, device pairing, shared watchlist, and stats.
 */

let currentUser = null;
let otherUser = null;
let pollTimer = null;
let activeTab = 'connect';
let refreshErrorCount = 0;
let refreshInFlight = false;
let pendingTvLookup = null;
const MAX_REFRESH_ERRORS = 3;

const $ = (id) => document.getElementById(id);

async function apiGet(url) {
  return ncAuthGetJson(url);
}

async function apiPost(url, data) {
  return ncAuthPostJson(url, data);
}

async function apiDelete(url) {
  return ncAuthDeleteJson(url);
}

function setStatus(text, kind = 'ok') {
  const el = $('status');
  el.textContent = text;
  el.className = `status-toast ${kind}`;
  setTimeout(() => {
    el.textContent = '';
    el.className = 'status-toast';
  }, 3000);
}

function setHero(stateClass, main, detail = '') {
  $('hero').className = 'hero' + (stateClass ? ' ' + stateClass : '');
  $('connStatus').textContent = main;
  $('stateDetail').textContent = detail;
}

function setRetryButton(visible, loading = false) {
  const btn = $('serverRetry');
  if (!btn) return;
  btn.hidden = !visible;
  btn.disabled = loading;
  btn.classList.toggle('loading', loading);
}

function openSetup() {
  chrome.tabs.create({ url: ncSetupUrl() });
}

function renderInviteState(data) {
  const invite = data?.invite;
  const connection = data?.connection;

  let status = 'none';
  if (connection) status = 'connected';
  else if (invite) status = invite.to === currentUser ? 'incoming' : 'waiting';

  const inviteBtn = $('invite');
  const incomingRow = $('incomingRow');
  const disconnectBtn = $('disconnect');

  inviteBtn.style.display = 'flex';
  incomingRow.style.display = 'none';
  disconnectBtn.style.display = 'none';
  inviteBtn.disabled = false;

  switch (status) {
    case 'waiting':
      setHero('waiting', `Waiting for ${otherUser}`, 'Invite sent - hang tight');
      inviteBtn.disabled = true;
      break;
    case 'incoming':
      setHero('incoming', `${otherUser} invited you`, 'Accept to start watching together');
      inviteBtn.style.display = 'none';
      incomingRow.style.display = 'flex';
      break;
    case 'connected':
      setHero('connected', `Connected with ${otherUser}`, 'Playback is synced');
      inviteBtn.style.display = 'none';
      disconnectBtn.style.display = 'flex';
      break;
    default:
      setHero('', 'Not connected', `Invite ${otherUser} to sync playback`);
      break;
  }
}

async function refreshState({ manual = false } = {}) {
  if (activeTab !== 'connect' || refreshInFlight) return;
  refreshInFlight = true;
  if (manual) setRetryButton(true, true);
  try {
    const data = await apiGet(NC_CONFIG.ENDPOINTS.INVITE_STATUS);
    renderInviteState(data);
    refreshErrorCount = 0;
    setRetryButton(false);
  } catch (e) {
    if (e.message === 'Unauthorized' || e.message === 'Not paired') {
      openSetup();
      window.close();
      return;
    }
    setHero('server-error', 'Server unreachable', 'Check that the server is running');
    setRetryButton(true);
    refreshErrorCount += 1;
    if (refreshErrorCount >= MAX_REFRESH_ERRORS && pollTimer) {
      clearInterval(pollTimer);
      pollTimer = null;
    }
  } finally {
    refreshInFlight = false;
    if (manual && !$('serverRetry').hidden) setRetryButton(true);
  }
}

async function retryServer() {
  if (refreshInFlight) return;
  setHero('server-error', 'Trying again…', 'Checking the server');
  await refreshState({ manual: true });
  if ($('serverRetry').hidden && !pollTimer) {
    pollTimer = setInterval(refreshState, 4000);
  }
}

async function fetchWatchFromActiveTab() {
  try {
    const [tab] = await chrome.tabs.query({ active: true, lastFocusedWindow: true });
    if (!tab?.id) return null;
    const state = await chrome.tabs.sendMessage(tab.id, { type: 'np.getWatchForInvite' });
    return state?.watch || null;
  } catch {
    return null;
  }
}

async function sendInvite() {
  const btn = $('invite');
  try {
    btn.disabled = true;
    const watch = await fetchWatchFromActiveTab();
    const body = watch ? { watch } : {};
    await apiPost(NC_CONFIG.ENDPOINTS.INVITE_SEND, body);
    await refreshState();
    setStatus('Invite sent', 'ok');
  } catch (e) {
    setStatus(e.message || 'Failed to send invite', 'error');
    btn.disabled = false;
  }
}

async function acceptInvite() {
  try {
    const data = await apiPost(NC_CONFIG.ENDPOINTS.INVITE_ACCEPT, {});
    if (data.status !== 'connected') throw new Error(data.message || 'Failed to accept');
    await refreshState();
    setStatus('Connected!', 'ok');
  } catch (e) {
    setStatus(e.message || 'Failed to accept', 'error');
  }
}

async function declineInvite() {
  try {
    await apiPost(NC_CONFIG.ENDPOINTS.INVITE_REJECT, {});
    await refreshState();
  } catch (e) {
    setStatus(e.message || 'Failed to decline', 'error');
  }
}

async function endSession() {
  try {
    await apiPost(NC_CONFIG.ENDPOINTS.DISCONNECT, {});
    await refreshState();
    setStatus('Session ended', 'ok');
  } catch (e) {
    setStatus(e.message || 'Failed to disconnect', 'error');
  }
}

async function checkCurrentStreamingTab() {
  try {
    const [tab] = await chrome.tabs.query({ active: true, lastFocusedWindow: true });
    if (!tab?.id) throw new Error('No active tab');
    const state = await chrome.tabs.sendMessage(tab.id, { type: 'np.getState' });
    const supported = !!state?.provider;
    const hint = $('netflixHint');
    hint.classList.add('visible');
    hint.classList.toggle('current-tab', supported);
    hint.textContent = supported
      ? `Current tab: ${state.providerName}${state.hasVideo ? ' · player detected' : ' · no player detected'}`
      : 'Current tab: unsupported · open a supported streaming service.';
  } catch {
    $('netflixHint').classList.add('visible');
    $('netflixHint').textContent = 'Open a supported streaming service in the current tab.';
  }
}

function normalizePairCode(raw) {
  return String(raw || '').toUpperCase().replace(/[^A-Z0-9]/g, '');
}

function formatPairCode(raw) {
  const clean = normalizePairCode(raw);
  if (clean.length <= 4) return clean;
  return `${clean.slice(0, 4)}-${clean.slice(4, 8)}`;
}

async function lookupTvCode() {
  const input = $('tvCodeInput');
  const code = formatPairCode(input.value);
  input.value = code;
  pendingTvLookup = null;
  $('tvApproveRow').style.display = 'none';
  $('tvLookupResult').textContent = '';
  if (code.replace(/-/g, '').length < 8) return;
  try {
    const data = await apiGet(`${NC_CONFIG.ENDPOINTS.PAIR_LOOKUP}?code=${encodeURIComponent(code)}`);
    pendingTvLookup = code;
    const kindLabel = data.kind === 'tv' ? 'Fire TV' : data.kind;
    $('tvLookupResult').textContent =
      `${kindLabel} “${data.name}” wants to join as ${currentUser}`;
    $('tvApproveRow').style.display = 'flex';
  } catch {
    $('tvLookupResult').textContent = 'Code not found or expired';
  }
}

async function approveTvCode() {
  if (!pendingTvLookup) return;
  try {
    await apiPost(NC_CONFIG.ENDPOINTS.PAIR_APPROVE, { code: pendingTvLookup });
    setStatus('TV approved', 'ok');
    pendingTvLookup = null;
    $('tvApproveRow').style.display = 'none';
    $('tvCodeInput').value = '';
    $('tvLookupResult').textContent = '';
    loadDevices();
  } catch (e) {
    setStatus(e.message || 'Approve failed', 'error');
  }
}

async function loadDevices() {
  const container = $('devicesContainer');
  if (!container) return;
  try {
    const data = await apiGet(NC_CONFIG.ENDPOINTS.DEVICES);
    const devices = data.devices || [];
    if (!devices.length) {
      container.innerHTML = '<div class="devices-empty">No other devices</div>';
      return;
    }
    container.innerHTML = '';
    devices.forEach((device) => {
      const row = document.createElement('div');
      row.className = 'device-row';
      const label = document.createElement('div');
      label.className = 'device-label';
      const kind = device.kind === 'tv' ? 'Fire TV' : device.kind;
      label.textContent = `${kind} · ${device.name}${device.current ? ' (this device)' : ''}`;
      row.append(label);
      if (!device.current) {
        const revoke = document.createElement('button');
        revoke.className = 'device-revoke';
        revoke.type = 'button';
        revoke.textContent = 'Revoke';
        revoke.addEventListener('click', () => revokeDevice(device.id, device.name));
        row.append(revoke);
      }
      container.appendChild(row);
    });
  } catch {
    container.innerHTML = '<div class="devices-empty">Could not load devices</div>';
  }
}

async function revokeDevice(id, name) {
  try {
    await apiDelete(`${NC_CONFIG.ENDPOINTS.DEVICES}/${encodeURIComponent(id)}`);
    setStatus(`Revoked ${name}`, 'ok');
    loadDevices();
  } catch (e) {
    setStatus(e.message || 'Revoke failed', 'error');
  }
}

function setupTabs() {
  document.querySelectorAll('.tab-btn').forEach((btn) => {
    btn.addEventListener('click', () => {
      document.querySelectorAll('.tab-btn').forEach((b) => b.classList.remove('active'));
      document.querySelectorAll('.tab-content').forEach((c) => c.classList.remove('active'));
      btn.classList.add('active');
      $(`tab-${btn.dataset.tab}`).classList.add('active');
      activeTab = btn.dataset.tab;
      if (activeTab === 'watchlist') loadWatchlist();
      else if (activeTab === 'stats') loadStats();
      else {
        refreshState();
        loadDevices();
      }
    });
  });
}

function watchlistEmptyState(text, sub) {
  return `<div class="empty-state">
    <div class="empty-state-text">${text}</div>
    ${sub ? `<div class="empty-state-sub">${sub}</div>` : ''}
  </div>`;
}

async function loadWatchlist() {
  const container = $('watchlistContainer');
  try {
    const data = await apiGet(NC_CONFIG.ENDPOINTS.WATCHLIST);
    const items = data.watchlist || [];

    if (!items.length) {
      container.innerHTML = watchlistEmptyState(
        'Your shared watchlist is empty',
        'Add shows from Netflix detail pages'
      );
      return;
    }

    container.innerHTML = '';
    items.forEach((item) => {
      const row = document.createElement('div');
      row.className = 'list-item';

      const img = document.createElement('img');
      img.className = 'list-item-thumb';
      if (item.image_url) img.src = item.image_url;
      img.alt = '';
      img.onerror = () => { img.style.visibility = 'hidden'; };

      const info = document.createElement('div');
      info.className = 'list-item-info';
      const title = document.createElement('div');
      title.className = 'list-item-title';
      title.textContent = item.title;
      const meta = document.createElement('div');
      meta.className = 'list-item-meta';
      meta.textContent = `Added by ${item.added_by}`;
      info.append(title, meta);

      const removeBtn = document.createElement('button');
      removeBtn.className = 'list-item-remove';
      removeBtn.title = 'Remove';
      removeBtn.innerHTML = '<svg viewBox="0 0 24 24"><path d="M19 6.41L17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z"/></svg>';
      removeBtn.addEventListener('click', (e) => {
        e.stopPropagation();
        removeFromWatchlist(item.netflix_id, item.title);
      });

      row.append(img, info, removeBtn);
      row.addEventListener('click', () => {
        chrome.tabs.create({ url: `https://www.netflix.com/title/${item.netflix_id}` });
      });
      container.appendChild(row);
    });
  } catch (e) {
    container.innerHTML = watchlistEmptyState('Could not load watchlist', 'Is the server running?');
  }
}

async function removeFromWatchlist(netflixId, title) {
  try {
    await apiPost(NC_CONFIG.ENDPOINTS.WATCHLIST_REMOVE, {
      netflix_id: netflixId,
      title,
    });
    setStatus(`Removed "${title}"`, 'ok');
    loadWatchlist();
  } catch {
    setStatus('Failed to remove', 'error');
  }
}

async function loadStats() {
  const set = (id, val) => { $(id).textContent = val; };
  try {
    const data = await apiGet(`${NC_CONFIG.ENDPOINTS.STATS}?days=30`);
    const totals = data.totals || {};
    const allTime = data.all_time || {};
    set('statHours', totals.watch_time_hours || 0);
    set('statSessions', totals.sessions || 0);
    set('statTitles', totals.titles || 0);
    set('statEpisodes', totals.episodes || 0);
    set('statAllTime', `${allTime.watch_time_hours || 0}h`);
  } catch {
    ['statHours', 'statSessions', 'statTitles', 'statEpisodes'].forEach((id) => set(id, '0'));
    set('statAllTime', '0h');
  }
}

async function init() {
  const { token, user } = await ncAuthRead();
  currentUser = user || null;

  if (!token || !currentUser) {
    openSetup();
    window.close();
    return;
  }

  otherUser = ncPartnerOf(currentUser);

  $('avatar').textContent = currentUser[0];
  $('userName').textContent = currentUser;
  $('hintText').textContent = otherUser ? `Watching with ${otherUser}` : 'Watch together';

  setupTabs();
  $('settingsBtn').addEventListener('click', openSetup);
  $('settingsBtn').title = 'Device settings';
  $('serverRetry').addEventListener('click', retryServer);
  $('invite').addEventListener('click', sendInvite);
  $('accept').addEventListener('click', acceptInvite);
  $('decline').addEventListener('click', declineInvite);
  $('disconnect').addEventListener('click', endSession);
  if (otherUser) $('inviteLabel').textContent = `Invite ${otherUser}`;

  $('tvCodeInput')?.addEventListener('input', () => lookupTvCode());
  $('tvApproveBtn')?.addEventListener('click', () => approveTvCode());

  checkCurrentStreamingTab();
  await refreshState();
  loadDevices();
  pollTimer = setInterval(refreshState, 4000);
}

init();