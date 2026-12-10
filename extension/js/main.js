/**
 * Netflix Connect - Entry Point
 * Boots a light realtime listener for invites/session state.
 * Heavy Netflix page hooks stay off until ncSession.activate().
 */

(() => {
  // Skip sandboxed/child frames to avoid CSP/sandbox errors.
  if (window.top !== window) return;

  console.log('[Netflix Connect] Idle boot (page hooks off until connected)');

  ncTicker.start();
  ncNotifications.init();  // invite toasts only until connected
  ncMessages.init();
  ncUser.setupChangeListener();

  ncUser.load().then(() => ncBootRealtime());
})();

/** Start realtime + passive reporting once we know who we are. Safe to call twice. */
function ncBootRealtime() {
  if (ncBootRealtime.done) return;
  if (!ncUser.current || ncUser.current === 'unknown') return;
  ncBootRealtime.done = true;
  {
    ncStream.start(); // needed for invite + connection events
    // Report the current supported site for dashboard visibility without
    // enabling partner navigation or playback control.
    ncNavigation.startPassive();
    // Telemetry is observation-only, so keep the dashboard informed even
    // before a watch-together session is paired. Sync and player controls
    // remain gated by ncSession.
    ncTelemetry.start();
    console.log('[Netflix Connect] Ready as', ncUser.current, '(inactive on page)');
  }
}
