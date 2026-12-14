package com.stieneee.autohotspot

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.stieneee.autohotspot.privilege.PrivilegedSession
import com.stieneee.autohotspot.privilege.SetupCoordinator
import com.stieneee.autohotspot.trigger.ChargerWatch
import com.stieneee.autohotspot.trigger.OffTimer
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
        // The wireless-charger trigger is a watcher job, not a receiver: start it with one check now.
        ChargerWatch.arm(this)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                // Same order as the background check: USB recovery, then any owed Wireless switch-off.
                PrivilegedSession.create(this@App).recoverIfInterrupted()
                SetupCoordinator.create(this@App).settleWirelessDebt()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("App", "Crash recovery failed", e)
            }
            try {
                // A lost off-timer (upgrade, force-stop) would leave an owned hotspot on for good.
                OffTimer.restoreIfMissing(this@App)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("App", "Off-timer check failed", e)
            }
        }
    }
    companion object { const val CHANNEL_ID = "auto_hotspot" }
}
