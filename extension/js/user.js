/**
 * Netflix Connect - User Identity
 * User comes from server pairing; content scripts never see the device token.
 */

const ncUser = {
  current: null,
  loaded: false,

  get partner() {
    return ncPartnerOf(this.current);
  },

  async load() {
    try {
      const res = await new Promise((resolve) => {
        chrome.runtime.sendMessage({ type: 'nc.auth.getUser' }, resolve);
      });
      this.current = res?.user || 'unknown';
    } catch (e) {
      this.current = 'unknown';
      console.error('[Netflix Connect] Failed to load user:', e);
    }
    this.loaded = true;
    return this.current;
  },

  setupChangeListener() {
    chrome.runtime.onMessage.addListener((msg) => {
      if (msg?.type === 'nc.auth.changed' && msg.user) {
        this.current = msg.user;
        console.log('[Netflix Connect] User changed to:', this.current);
        if (typeof ncStream !== 'undefined' && !ncStream.stopped) ncStream.restart();
        // Tab was open before sign-in: boot realtime now instead of staying dead.
        else if (typeof ncBootRealtime === 'function') ncBootRealtime();
      }
      if (msg?.type === 'nc.auth.revoked') {
        this.current = 'unknown';
        if (typeof ncStream !== 'undefined') ncStream.stop();
      }
    });
  },
};

function ncPartnerOf(user) {
  if (!user) return null;
  const [a, b] = NC_CONFIG.USERS;
  return user === a ? b : user === b ? a : null;
}