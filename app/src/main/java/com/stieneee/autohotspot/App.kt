package com.stieneee.autohotspot

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.stieneee.autohotspot.privilege.PrivilegedSession
import com.stieneee.autohotspot.trigger.SetupScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Auto-Hotspot", NotificationManager.IMPORTANCE_HIGH)
        )
        SetupScheduler.schedulePeriodic(this)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                PrivilegedSession.create(this@App).recoverIfInterrupted()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("App", "Crash recovery failed", e)
            }
        }
    }
    companion object { const val CHANNEL_ID = "auto_hotspot" }
}
