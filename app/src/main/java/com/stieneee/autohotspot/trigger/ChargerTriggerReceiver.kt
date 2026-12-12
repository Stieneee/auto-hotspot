package com.stieneee.autohotspot.trigger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.os.BatteryManager
import com.stieneee.autohotspot.core.*
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.PrivilegedSession
import kotlinx.coroutines.runBlocking

class ChargerTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val connected = when (intent.action) {
            Intent.ACTION_POWER_CONNECTED -> true
            Intent.ACTION_POWER_DISCONNECTED -> false
            else -> return
        }
        val repo = DataStoreSettingsRepository(context.applicationContext)
        val pending = goAsync()
        Thread {
            try {
                runBlocking {
                    val settings = repo.current()
                    if (!settings.chargerTriggerEnabled) return@runBlocking
                    // On connect, confirm it is wireless. On disconnect we cannot read the plug
                    // type (already 0), so treat any disconnect as clearing the charger trigger.
                    val fire = if (connected) {
                        val bm = context.registerReceiver(null,
                            android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                        val plugged = bm?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
                        isWirelessCharge(plugged)
                    } else true
                    if (fire) {
                        TriggerDispatcher(context.applicationContext, repo,
                            PrivilegedSession.create(context.applicationContext))
                            .onEvent(TriggerEvent(TriggerSource.CHARGER, connected))
                    }
                }
            } catch (e: Exception) {
                // A storage or WorkManager error must not crash the process (plain thread).
                Log.w("ChargerTrigger", "Trigger handling failed", e)
            } finally { pending.finish() }
        }.start()
    }
}
