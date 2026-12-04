package com.vidgrab.app

import android.app.Application

/** Runs before any screen: installs the crash writer so a phone that closes on launch leaves a reason behind. */
class WaghaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        try { CrashLog.install(this) } catch (_: Throwable) {}
    }
}
