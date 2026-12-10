/**
 * Netflix Connect — device auth (extension pages + service worker only).
 * Never import this from content scripts.
 */

const NC_AUTH_STORAGE = {
  TOKEN: 'nc_device_token',
  USER: 'nc_user',
  DEVICE_NAME: 'nc_device_name',
};

function ncSetupUrl() {
  return chrome.runtime.getURL('setup.html');
}

async function ncAuthRead() {
  const data = await chrome.storage.local.get([
    NC_AUTH_STORAGE.TOKEN,
    NC_AUTH_STORAGE.USER,
    NC_AUTH_STORAGE.DEVICE_NAME,
  ]);
  return {
    token: data[NC_AUTH_STORAGE.TOKEN] || null,
    user: data[NC_AUTH_STORAGE.USER] || null,
    deviceName: data[NC_AUTH_STORAGE.DEVICE_NAME] || null,
  };
}

async function ncAuthWrite({ token, user, deviceName }) {
  const patch = {};
  if (token !== undefined) patch[NC_AUTH_STORAGE.TOKEN] = token;
  if (user !== undefined) patch[NC_AUTH_STORAGE.USER] = user;
  if (deviceName !== undefined) patch[NC_AUTH_STORAGE.DEVICE_NAME] = deviceName;
  await chrome.storage.local.set(patch);
  if (user !== undefined) {
    chrome.runtime.sendMessage({ type: 'nc.auth.changed', user }).catch(() => {});
  }
}

async function ncAuthClear() {
  await chrome.storage.local.remove([
    NC_AUTH_STORAGE.TOKEN,
    NC_AUTH_STORAGE.USER,
  ]);
  chrome.runtime.sendMessage({ type: 'nc.auth.revoked' }).catch(() => {});
}

function ncPartnerOf(user) {
  if (!user) return null;
  const [a, b] = NC_CONFIG.USERS;
  return user === a ? b : user === b ? a : null;
}

async function ncAuthRequireSetup() {
  await ncAuthClear();
  const url = ncSetupUrl();
  const tabs = await chrome.tabs.query({ url });
  if (!tabs.length) chrome.tabs.create({ url });
}

async function ncAuthFetch(url, options = {}) {
  const { token } = await ncAuthRead();
  if (!token) {
    await ncAuthRequireSetup();
    throw new Error('Not paired');
  }
  const headers = {
    ...(options.headers || {}),
    Authorization: `Bearer ${token}`,
  };
  if (options.body && !headers['Content-Type']) {
    headers['Content-Type'] = 'application/json';
  }
  const res = await fetch(url, { ...options, headers });
  if (res.status === 401) {
    await ncAuthRequireSetup();
    throw new Error('Unauthorized');
  }
  return res;
}

async function ncAuthGetJson(url) {
  const res = await ncAuthFetch(url);
  if (!res.ok) throw new Error(`GET ${url} -> ${res.status}`);
  return res.json();
}

async function ncAuthPostJson(url, data) {
  const res = await ncAuthFetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(data ?? {}),
  });
  if (!res.ok) throw new Error(`POST ${url} -> ${res.status}`);
  return res.json();
}

async function ncAuthDeleteJson(url) {
  const res = await ncAuthFetch(url, { method: 'DELETE' });
  if (!res.ok) throw new Error(`DELETE ${url} -> ${res.status}`);
  return res.json();
}