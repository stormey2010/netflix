package com.netflixconnect.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** After an update replaces the app, restart the background connection. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED && Prefs.isPaired()) ConnectService.start(ctx)
    }
}
