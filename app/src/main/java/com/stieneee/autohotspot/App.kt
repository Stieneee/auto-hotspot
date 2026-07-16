package com.stieneee.autohotspot

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Auto-Hotspot", NotificationManager.IMPORTANCE_HIGH)
        )
    }
    companion object { const val CHANNEL_ID = "auto_hotspot" }
}
