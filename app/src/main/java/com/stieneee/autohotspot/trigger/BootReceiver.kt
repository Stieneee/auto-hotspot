package com.stieneee.autohotspot.trigger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.stieneee.autohotspot.core.ActivityEventType
import com.stieneee.autohotspot.core.PrivilegeState
import com.stieneee.autohotspot.core.ReadinessPolicy
import com.stieneee.autohotspot.data.ActivityLog
import com.stieneee.autohotspot.data.DataStorePrivilegeStateStore
import com.stieneee.autohotspot.privilege.SystemDebugSwitches
import kotlinx.coroutines.runBlocking

/**
 * After a reboot the per-boot set-up is gone. This receiver queues the background set-up for when a
 * known (unmetered) Wi-Fi is available and notes a real boot in the activity log. No notification.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext
        // Enqueue first: it needs no stored state, so nothing below can prevent it.
        try {
            SetupScheduler.runWhenOnWifi(app)
        } catch (e: Exception) {
            Log.w("BootReceiver", "Could not queue set-up after boot", e)
        }
        val pending = goAsync()
        Thread {
            try {
                runBlocking {
                    val store = DataStorePrivilegeStateStore(app)
                    recordBootIfReal(
                        current = { store.current() },
                        bootCount = { SystemDebugSwitches(app).bootCount() },
                        save = { count -> store.update { it.copy(lastSeenBootCount = count) } },
                        log = { ActivityLog.log(app, ActivityEventType.SYSTEM, it) },
                    )
                }
            } catch (e: Exception) {
                Log.w("BootReceiver", "Could not record the boot", e)
            } finally { pending.finish() }
        }.start()
    }
}

/** Logs and remembers a real boot; a re-delivered boot broadcast does neither. */
internal suspend fun recordBootIfReal(
    current: suspend () -> PrivilegeState,
    bootCount: () -> Int,
    save: suspend (Int) -> Unit,
    log: (String) -> Unit,
) {
    val count = bootCount()
    if (!ReadinessPolicy.isRealBoot(current(), count)) return
    log("Device restarted — setting up again on known Wi-Fi")
    save(count)
}
