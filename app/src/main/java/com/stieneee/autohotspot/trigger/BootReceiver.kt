package com.stieneee.autohotspot.trigger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.stieneee.autohotspot.core.ActivityEventType
import com.stieneee.autohotspot.core.ReadinessPolicy
import com.stieneee.autohotspot.data.ActivityLog
import com.stieneee.autohotspot.data.DataStorePrivilegeStateStore
import com.stieneee.autohotspot.privilege.SystemDebugSwitches
import kotlinx.coroutines.runBlocking

/**
 * After a reboot the per-boot set-up is gone. This receiver notes a real boot in the activity log
 * and queues the background set-up for when a known (unmetered) Wi-Fi is available. No notification.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                runBlocking {
                    val store = DataStorePrivilegeStateStore(app)
                    val bootCount = SystemDebugSwitches(app).bootCount()
                    if (ReadinessPolicy.isRealBoot(store.current(), bootCount)) {
                        ActivityLog.log(app, ActivityEventType.SYSTEM,
                            "Device restarted — setting up again on known Wi-Fi")
                        store.update { it.copy(lastSeenBootCount = bootCount) }
                    }
                }
                SetupScheduler.runWhenOnWifi(app)
            } finally { pending.finish() }
        }.start()
    }
}
