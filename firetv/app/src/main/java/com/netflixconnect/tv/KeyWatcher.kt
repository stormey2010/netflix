package com.netflixconnect.tv

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Sees the remote's play/pause buttons the instant they're pressed (Netflix
 * takes 0.5-1 s to report the change through its MediaSession). Only swallows
 * play/pause while waiting for the host or when our pause screen handles it, never reads screen content.
 */
class KeyWatcher : AccessibilityService() {
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PAUSE -> return SessionMonitor.onRemoteKey(event.keyCode)
                KeyEvent.KEYCODE_BACK -> return SessionMonitor.onBackKey()
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                KeyEvent.KEYCODE_MEDIA_REWIND,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT -> SessionMonitor.onSeekKey()
            }
        }
        return false
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            SessionMonitor.onForegroundApp(event.packageName?.toString())
        }
    }
    override fun onInterrupt() {}
}
