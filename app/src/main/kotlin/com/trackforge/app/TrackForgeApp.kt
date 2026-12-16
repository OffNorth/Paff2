package com.trackforge.app

import android.app.Application

class TrackForgeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReport.install(this)
    }
}
