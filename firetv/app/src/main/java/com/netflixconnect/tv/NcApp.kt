package com.netflixconnect.tv

import android.app.Application

class NcApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        AppLog.init(this)
    }
}