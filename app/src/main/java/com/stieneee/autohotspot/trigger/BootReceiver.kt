package com.stieneee.autohotspot.trigger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.stieneee.autohotspot.core.ActivityEventType
import com.stieneee.autohotspot.core.AutoHotspotState
import com.stieneee.autohotspot.core.PrivilegeState
import com.stieneee.autohotspot.core.ReadinessPolicy
import com.stieneee.autohotspot.data.ActivityLog
import com.stieneee.autohotspot.data.DataStorePrivilegeStateStore
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.SystemDebugSwitches
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock

/**
 * After a reboot the per-boot set-up is gone. This receiver queues the background set-up for when a
 * known (unmetered) Wi-Fi is available and notes a real boot in the activity log. No notification.
 * A real boot also clears the trigger state and the off-timer's retry record: alarms do not survive
 * a reboot, and the hotspot is off after one. Then the charger watch runs one check.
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
                    val settings = DataStoreSettingsRepository(app)
                    recordBootIfReal(
                        current = { store.current() },
                        bootCount = { SystemDebugSwitches(app).bootCount() },
                        save = { transform -> store.update(transform) },
                        // Under the trigger lock, so it cannot interleave with a trigger's own write.
                        saveTrigger = { transform ->
                            TriggerLock.mutex.withLock { settings.update { it.copy(state = transform(it.state)) } }
                        },
                        log = { ActivityLog.log(app, ActivityEventType.SYSTEM, it) },
                    )
                }
            } catch (e: Exception) {
                Log.w("BootReceiver", "Could not record the boot", e)
            } finally {
                // After the trigger state is cleared, so the check sees (and re-applies) the charger.
                ChargerWatch.arm(app)
                pending.finish()
            }
        }.start()
    }
}

/**
 * Logs and remembers a real boot, clearing the trigger state ([triggerStateAfterBoot]) and the
 * off-timer's retry record; a re-delivered boot broadcast does none of it. The boot count is saved
 * last, so a boot whose trigger state could not be cleared counts as real when re-delivered.
 */
internal suspend fun recordBootIfReal(
    current: suspend () -> PrivilegeState,
    bootCount: () -> Int,
    save: suspend ((PrivilegeState) -> PrivilegeState) -> Unit,
    saveTrigger: suspend ((AutoHotspotState) -> AutoHotspotState) -> Unit,
    log: (String) -> Unit,
) {
    val count = bootCount()
    if (!ReadinessPolicy.isRealBoot(current(), count)) return
    log("Device restarted — setting up again on known Wi-Fi")
    saveTrigger(::triggerStateAfterBoot)
    save { OffTimerLog.reset(it).copy(lastSeenBootCount = count) }
}

/** No trigger survives a reboot, and the hotspot, off after one, is not the app's to switch off. */
internal fun triggerStateAfterBoot(state: AutoHotspotState): AutoHotspotState =
    state.copy(activeTriggers = emptySet(), ownedByApp = false)
