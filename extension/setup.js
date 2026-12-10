/**
 * Netflix Connect - Setup
 * Device pairing + macOS updater controls.
 */

const AVATAR_GRADIENTS = [
  'linear-gradient(135deg, #e50914, #8f0610)',
  'linear-gradient(135deg, #6d5df6, #3d2f9e)',
];

const $ = (id) => document.getElementById(id);

let pairPollTimer = null;
let pairContext = null;

function showPairError(msg) {
  const el = $('pairError');
  if (!msg) {
    el.classList.remove('visible');
    el.textContent = '';
    return;
  }
  el.textContent = msg;
  el.classList.add('visible');
}

function stopPairPoll() {
  if (pairPollTimer) {
    clearInterval(pairPollTimer);
    pairPollTimer = null;
  }
  pairContext = null;
}

async function startPairing() {
  stopPairPoll();
  showPairError('');
  const name = ($('deviceName').value || '').trim() || 'Chrome extension';
  const btn = $('pairBtn');
  btn.disabled = true;

  try {
    const res = await fetch(NC_CONFIG.ENDPOINTS.PAIR_START, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ kind: 'extension', name }),
    });
    if (!res.ok) throw new Error(`Could not start pairing (${res.status})`);
    const data = await res.json();
    pairContext = {
      pair_id: data.pair_id,
      poll_secret: data.poll_secret,
      code: data.code,
    };
    await ncAuthWrite({ deviceName: name });

    $('pairForm').style.display = 'none';
    $('pairWaiting').classList.add('visible');
    $('pairCode').textContent = data.code;
    $('dashboardLink').href = NC_CONFIG.DASHBOARD_DEVICES_URL;
    $('pairStatus').textContent = 'Waiting for approval…';

    pairPollTimer = setInterval(() => pollPairing(), NC_CONFIG.PAIR_POLL_MS);
    pollPairing();
  } catch (e) {
    showPairError(e.message || 'Pairing failed');
    btn.disabled = false;
  }
}

async function pollPairing() {
  if (!pairContext) return;
  try {
    const res = await fetch(NC_CONFIG.ENDPOINTS.PAIR_POLL, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        pair_id: pairContext.pair_id,
        poll_secret: pairContext.poll_secret,
      }),
    });
    if (res.status === 404) {
      stopPairPoll();
      showPairError('Code expired — try again');
      $('pairWaiting').classList.remove('visible');
      $('pairForm').style.display = '';
      $('pairBtn').disabled = false;
      return;
    }
    if (!res.ok) return;
    const data = await res.json();
    if (data.status === 'pending') return;
    if (data.status === 'approved' && data.token && data.user) {
      stopPairPoll();
      await ncAuthWrite({ token: data.token, user: data.user });
      chrome.runtime.sendMessage({ type: 'nc.stream.start' });
      showSuccess(data.user);
    }
  } catch {
    $('pairStatus').textContent = 'Still waiting… (network hiccup)';
  }
}

function showSuccess(user) {
  const idx = NC_CONFIG.USERS.indexOf(user);
  const partner = ncPartnerOf(user);
  const avatar = $('successAvatar');
  avatar.textContent = user[0];
  avatar.style.background = AVATAR_GRADIENTS[Math.max(0, idx)];
  $('successSub').textContent = partner
    ? `Signed in as ${user} · watch with ${partner}`
    : `Signed in as ${user}`;
  $('stage').classList.add('done');
  $('success').classList.add('visible');
}

function setUpdateUI({ label, detail, disabled }) {
  const btn = $('updateBtn');
  const meta = $('updateMeta');
  if (btn) {
    btn.textContent = label;
    btn.disabled = !!disabled;
  }
  if (detail && meta) meta.innerHTML = detail;
}

function openInstallerRepo() {
  chrome.tabs.create({ url: NC_INSTALLER_URL });
}

async function refreshUpdater() {
  const manifest = chrome.runtime.getManifest();
  const localVersion = manifest.version || '?';
  if ($('localVersion')) $('localVersion').textContent = localVersion;

  setUpdateUI({ label: 'Checking…', disabled: true });

  const status = await ncUpdaterStatus();
  if (!status.success || status.helperInstalled === false) {
    const diagnosis = typeof ncDiagnoseHelperError === 'function'
      ? ncDiagnoseHelperError(status)
      : (status.error || 'Helper not installed');
    const id = status.extensionId || chrome.runtime.id || '?';
    setUpdateUI({
      label: 'Open installer',
      disabled: false,
      detail: `Version <b>${localVersion}</b> · ID <code>${id}</code><br>${diagnosis}`,
    });
    $('updateBtn').onclick = () => openInstallerRepo();
    return;
  }

  if (!ncHelperIsCurrent(status)) {
    setUpdateUI({
      label: 'Fix helper first',
      disabled: false,
      detail:
        `Version <b>${localVersion}</b><br>` +
        'Need helper protocol <b>4+</b>. Re-run <b>Install Netflix Connect.command</b>, Cmd+Q Chrome, ' +
        'Load unpacked from <code>~/Library/Application Support/NetflixConnect/extension</code> only.',
    });
    $('updateBtn').onclick = () => openInstallerRepo();
    return;
  }

  const check = await ncCheckUpdate();
  if (!check.success) {
    setUpdateUI({
      label: 'Retry check',
      disabled: false,
      detail: `Version <b>${localVersion}</b> · ${check.error || 'Unknown error'}`,
    });
    $('updateBtn').onclick = () => refreshUpdater();
    return;
  }

  const commitShort = (check.remoteCommit || check.installedCommit || '').slice(0, 7);
  if (check.changed) {
    setUpdateUI({
      label: 'Update',
      disabled: false,
      detail: `Version <b>${localVersion}</b> · Update available${commitShort ? ` (${commitShort})` : ''}`,
    });
    $('updateBtn').onclick = () => runUpdate();
  } else {
    setUpdateUI({
      label: 'Check again',
      disabled: false,
      detail: `Version <b>${localVersion}</b> · Up to date${commitShort ? ` · ${commitShort}` : ''}`,
    });
    $('updateBtn').onclick = () => refreshUpdater();
  }
}

async function runUpdate() {
  setUpdateUI({ label: 'Updating…', disabled: true, detail: 'Refreshing helper, then extension…' });

  const result = await ncRunSafeUpdate();
  if (!result.success) {
    if (result.needsInstaller) {
      setUpdateUI({
        label: 'Open installer',
        disabled: false,
        detail: result.error || 'Re-run the installer for helper protocol 4+',
      });
      $('updateBtn').onclick = () => openInstallerRepo();
      return;
    }
    setUpdateUI({
      label: 'Update',
      disabled: false,
      detail: `${result.error || 'Update failed'}${result.phase ? ` (${result.phase})` : ''}`,
    });
    $('updateBtn').onclick = () => runUpdate();
    return;
  }

  if (!result.changed) {
    await refreshUpdater();
    return;
  }

  const verify = await ncUpdaterStatus();
  if (!ncReloadSafe(verify)) {
    setUpdateUI({
      label: 'Open extensions',
      disabled: false,
      detail:
        'Files may be on disk but verification failed — do <b>not</b> force-reload. ' +
        'Load unpacked from <code>~/Library/Application Support/NetflixConnect/extension</code>',
    });
    $('updateBtn').onclick = () => chrome.tabs.create({ url: 'chrome://extensions' });
    return;
  }

  setUpdateUI({
    label: 'Reloading…',
    disabled: true,
    detail: `Disk OK at <b>${verify.diskManifestVersion}</b> — reloading…`,
  });

  try {
    chrome.runtime.reload();
  } catch {
    setUpdateUI({
      label: 'Open extensions',
      disabled: false,
      detail: `Updated to <b>${verify.diskManifestVersion}</b>. Click Reload on chrome://extensions.`,
    });
    $('updateBtn').onclick = () => chrome.tabs.create({ url: 'chrome://extensions' });
  }
}

async function setupUpdaterUI() {
  const stored = await chrome.storage.sync.get({ autoInstallUpdates: false });
  const toggle = $('autoUpdateToggle');
  if (toggle) {
    toggle.checked = !!stored.autoInstallUpdates;
    toggle.addEventListener('change', () => {
      chrome.storage.sync.set({ autoInstallUpdates: toggle.checked });
    });
  }
  await refreshUpdater();
}

$('closeBtn').addEventListener('click', () => window.close());
$('pairBtn').addEventListener('click', () => startPairing());

// ---- Simple sign-in: pick a name + app password (one time) ----
let chosenUser = null;
const pwSync = () => { $('pwBtn').disabled = !(chosenUser && $('appPassword').value); };
document.querySelectorAll('.who-btn').forEach((b) => b.addEventListener('click', () => {
  chosenUser = b.dataset.user;
  document.querySelectorAll('.who-btn').forEach((x) => x.classList.toggle('on', x === b));
  $('appPassword').focus();
  pwSync();
}));
$('appPassword').addEventListener('input', pwSync);
$('appPassword').addEventListener('keydown', (e) => { if (e.key === 'Enter' && !$('pwBtn').disabled) $('pwBtn').click(); });
$('useCode').addEventListener('click', (e) => {
  e.preventDefault();
  $('pwForm').style.display = 'none';
  $('pairForm').style.display = '';
});
$('pwBtn').addEventListener('click', async () => {
  const errEl = $('pwError');
  errEl.classList.remove('visible');
  $('pwBtn').disabled = true;
  $('pwBtn').textContent = 'Signing in…';
  try {
    const res = await fetch(`${NC_API_BASE}/pair/password`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ kind: 'extension', name: `${chosenUser}'s browser`, user: chosenUser, password: $('appPassword').value }),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(res.status === 401 ? 'Wrong password' : res.status === 429 ? 'Too many tries — wait 15 minutes' : (data.detail || 'Sign-in failed'));
    $('appPassword').value = '';
    await ncAuthWrite({ token: data.token, user: data.user });
    chrome.runtime.sendMessage({ type: 'nc.stream.start' });
    showSuccess(data.user);
  } catch (e) {
    errEl.textContent = e.message || 'Sign-in failed';
    errEl.classList.add('visible');
  } finally {
    $('pwBtn').textContent = 'Sign in';
    pwSync();
  }
});

(async function init() {
  const { token, user, deviceName } = await ncAuthRead();
  if (deviceName && $('deviceName')) $('deviceName').value = deviceName;
  if (token && user) {
    showSuccess(user);
  }
  await setupUpdaterUI();
})();