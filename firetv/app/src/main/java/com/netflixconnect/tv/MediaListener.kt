package com.netflixconnect.tv

import android.service.notification.NotificationListenerService
import android.util.Log

class MediaListener : NotificationListenerService() {
    override fun onListenerConnected() {
        AppLog.i(TAG, "notification listener connected")
        SessionMonitor.start(this)
    }

    override fun onListenerDisconnected() {
        SessionMonitor.stop()
    }
}