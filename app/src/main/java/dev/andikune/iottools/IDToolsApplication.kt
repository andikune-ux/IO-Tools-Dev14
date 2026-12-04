package dev.andikune.iottools

import android.app.Application

class IDToolsApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLogManager.install(this)
    }
}
