/**
 * Netflix Connect - Active tab authority
 *
 * Content scripts can observe visibility, but the background worker can ask
 * Chrome which tab is actually active. Keep both signals in one small helper
 * so navigation, telemetry, and inbound playback commands agree.
 */

const ncTabActivity = {
  active: false,
  known: false,
  settleTimer: null,

  isActive() {
    return this.known && this.active;
  },

  setActive(active) {
    // A delayed background reply can arrive after this document was hidden.
    // Visibility is therefore a hard veto even when Chrome's earlier query
    // said this tab was active.
    const next = !!active && document.visibilityState === 'visible';
    const changed = !this.known || this.active !== next;
    this.active = next;
    this.known = true;
    if (!next && this.settleTimer) {
      clearTimeout(this.settleTimer);
      this.settleTimer = null;
    }
    if (changed && next) {
      clearTimeout(this.settleTimer);
      // Let Chrome finish the tab transition before publishing. This prevents
      // the dashboard briefly rendering both the old and new provider states.
      this.settleTimer = setTimeout(() => {
        this.settleTimer = null;
        if (this.isActive() && typeof ncNavigation !== 'undefined') {
          ncNavigation.report({ force: true });
        }
      }, 180);
    }
  },

  refresh() {
    chrome.runtime.sendMessage({ type: 'nc.getActiveTab' }, (response) => {
      if (chrome.runtime.lastError) return;
      if (response?.ok) this.setActive(response.active);
    });
  },

  init() {
    document.addEventListener('visibilitychange', () => {
      if (document.visibilityState !== 'visible') this.setActive(false);
      else this.refresh();
    });

    chrome.runtime.onMessage.addListener((message) => {
      if (message?.type === 'nc.activeTab') this.setActive(message.active);
    });

    this.refresh();
  },
};

ncTabActivity.init();
