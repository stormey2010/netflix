/**
 * Netflix Connect - Message Handler
 * Handles messages from popup and background script
 */

const ncMessages = {
  init() {
    chrome.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
      this.handleMessage(msg, sendResponse);
      return true; // Keep channel open for async response
    });
  },
  
  async handleMessage(msg, sendResponse) {
    try {
      const video = ncGetVideo();

      switch (msg?.type) {
        case 'np.getState':
          if (!video) {
            sendResponse({ ok: true, hasVideo: false, paused: true, provider: ncProviderKey(), providerName: ncProviderName() });
          } else {
            sendResponse({ 
              ok: true, 
              hasVideo: true, 
              provider: ncProviderKey(),
              providerName: ncProviderName(),
              paused: !!video.paused, 
              player: ncDescribeVideo(video) 
            });
          }
          break;

        case 'np.getWatchForInvite': {
          const service = ncProviderKey();
          const watchId = ncGetWatchId() || ncGetMediaId();
          const pageUrl = window.location?.href?.split('?')[0] || null;
          const title = ncProviderTitle();
          const positionS = video && Number.isFinite(video.currentTime)
            ? Math.round(video.currentTime * 1000) / 1000
            : null;
          const watch = watchId ? {
            service,
            watch_id: String(watchId),
            url: pageUrl,
            title: title || undefined,
            position_s: positionS,
            paused: video ? !!video.paused : undefined,
          } : null;
          sendResponse({
            ok: true,
            provider: service,
            providerName: ncProviderName(),
            hasVideo: !!video,
            watch,
          });
          break;
        }

        case 'np.localPlay':
          if (video) video.play().catch(() => {});
          sendResponse({ ok: true });
          break;

        case 'np.localPause':
          if (video) video.pause();
          sendResponse({ ok: true });
          break;

        default:
          sendResponse({ ok: false, error: 'Unknown message.' });
      }
    } catch (e) {
      sendResponse({ ok: false, error: e.message || String(e) });
    }
  }
};
