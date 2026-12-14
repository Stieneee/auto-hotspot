package com.stieneee.autohotspot.trigger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.PrivilegedSession
import kotlinx.coroutines.runBlocking

/** The off-timer's alarm (or an immediate run, see [OffTimer.schedule]). */
class OffTimerAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                runBlocking {
                    TriggerDispatcher(app, DataStoreSettingsRepository(app), PrivilegedSession.create(app))
                        .onOffTimerFired()
                }
            } catch (e: Exception) {
                // A storage or scheduling error must not crash the process (plain thread).
                Log.w("OffTimer", "Off-timer handling failed", e)
            } finally { pending.finish() }
        }.start()
    }
}
