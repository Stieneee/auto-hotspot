package com.stieneee.autohotspot.trigger

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.stieneee.autohotspot.core.AppSettings
import com.stieneee.autohotspot.core.TriggerEvent
import com.stieneee.autohotspot.core.TriggerSource
import com.stieneee.autohotspot.core.isWirelessCharge
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.PrivilegedSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** What the watcher saw when it looked. */
enum class Power { NOT_CHARGING, CABLE, WIRELESS }

/** [BatteryManager.EXTRA_PLUGGED] as [Power]: 0 is not charging, the wireless bit is wireless, anything else a cable. */
fun powerFromPlugged(plugged: Int): Power = when {
    plugged == 0 -> Power.NOT_CHARGING
    isWirelessCharge(plugged) -> Power.WIRELESS
    else -> Power.CABLE
}

/** What to do next, decided purely. */
data class ChargerStep(val event: TriggerEvent?, val next: NextCheck)

sealed interface NextCheck {
    /** Constrained job, no delay. */
    data object WhenCharging : NextCheck
    /** Constrained job, delayed. */
    data class WhileCharging(val minutes: Int) : NextCheck
    /** Unconstrained job, delayed. */
    data class Poll(val minutes: Int) : NextCheck
    /** Trigger switched off in settings. */
    data object None : NextCheck
}

/**
 * The wireless-charger trigger without a foreground service: Android no longer delivers
 * power-connected broadcasts to manifest receivers, so a job constrained on charging wakes the
 * app, and it polls only while it is on a wireless charger (to see it leave).
 */
object ChargerWatchPolicy {
    const val CABLE_RECHECK_MINUTES = 10
    const val WIRELESS_POLL_MINUTES = 3

    fun step(enabled: Boolean, chargerActive: Boolean, power: Power): ChargerStep {
        val off = TriggerEvent(TriggerSource.CHARGER, active = false)
        if (!enabled) return ChargerStep(if (chargerActive) off else null, NextCheck.None)
        return when (power) {
            Power.NOT_CHARGING -> ChargerStep(if (chargerActive) off else null, NextCheck.WhenCharging)
            Power.CABLE -> ChargerStep(if (chargerActive) off else null, NextCheck.WhileCharging(CABLE_RECHECK_MINUTES))
            Power.WIRELESS -> ChargerStep(
                if (chargerActive) null else TriggerEvent(TriggerSource.CHARGER, active = true),
                NextCheck.Poll(WIRELESS_POLL_MINUTES),
            )
        }
    }
}

/** Schedules [ChargerWatchWorker] as the unique work [WORK]. Never throws. */
object ChargerWatch {
    private const val TAG = "ChargerWatch"
    private const val WORK = "charger_watch"

    /** Runs one check now (no constraints, no delay), replacing whatever was scheduled. */
    fun arm(context: Context) = schedule(context, NextCheck.Poll(0))

    /**
     * Schedules the next check, replacing the pending one. Called by the running watcher, this
     * REPLACEs (or cancels) its own unique work and so cancels it: it must be the last thing it does.
     */
    fun schedule(context: Context, next: NextCheck) {
        try {
            val wm = WorkManager.getInstance(context.applicationContext)
            val request = when (next) {
                NextCheck.None -> {
                    wm.cancelUniqueWork(WORK)
                    return
                }
                NextCheck.WhenCharging -> OneTimeWorkRequestBuilder<ChargerWatchWorker>()
                    .setConstraints(Constraints.Builder().setRequiresCharging(true).build())
                    .build()
                is NextCheck.WhileCharging -> OneTimeWorkRequestBuilder<ChargerWatchWorker>()
                    .setConstraints(Constraints.Builder().setRequiresCharging(true).build())
                    .setInitialDelay(next.minutes.toLong(), TimeUnit.MINUTES)
                    .build()
                is NextCheck.Poll -> OneTimeWorkRequestBuilder<ChargerWatchWorker>()
                    .setInitialDelay(next.minutes.toLong(), TimeUnit.MINUTES)
                    .build()
            }
            wm.enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request)
        } catch (e: Exception) {
            Log.w(TAG, "Could not schedule the charger watch ($next)", e)
        }
    }
}

/**
 * One charger check, as pure control flow. [decideAndDispatch] reads the stored settings, runs
 * the given decide and dispatches its event, all in one hold of the trigger lock, and returns the
 * step. The power source is read inside that hold too. The decided next check takes effect only
 * once the dispatch returned normally; any failure, before or after deciding, looks again in
 * [ChargerWatchPolicy.WIRELESS_POLL_MINUTES], so a charger-off that did not land is retried soon.
 * A stopped worker schedules nothing: whatever stopped it (a REPLACE from elsewhere, or the system,
 * which runs the same work again) owns the schedule now.
 */
internal suspend fun runChargerCheck(
    decideAndDispatch: suspend (decide: suspend (AppSettings) -> ChargerStep) -> ChargerStep,
    readPower: () -> Power,
    isStopped: () -> Boolean,
    schedule: (NextCheck) -> Unit,
    warn: (Exception) -> Unit = {},
) {
    val next = try {
        decideAndDispatch { s ->
            ChargerWatchPolicy.step(
                enabled = s.chargerTriggerEnabled,
                chargerActive = TriggerSource.CHARGER in s.state.activeTriggers,
                power = readPower(),
            )
        }.next
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        warn(e)
        NextCheck.Poll(ChargerWatchPolicy.WIRELESS_POLL_MINUTES)
    }
    if (isStopped()) return
    // Last: this REPLACEs (or cancels) the running worker's own unique work, which cancels it.
    schedule(next)
}

/** One look at the power source: dispatch a charger event if it changed, then schedule the next look. */
class ChargerWatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        runChargerCheck(
            decideAndDispatch = { decide ->
                // Non-cancellable: a REPLACE from elsewhere (the settings switch, boot, app start)
                // stops this worker, but a trigger's decide -> act -> persist must finish, or the
                // stored state would not match what the session did.
                withContext(NonCancellable) {
                    TriggerDispatcher(app, DataStoreSettingsRepository(app), PrivilegedSession.create(app))
                        .onDecidedEvent(decide)
                }
            },
            readPower = { readPower(app) },
            isStopped = { isStopped },
            schedule = { ChargerWatch.schedule(app, it) },
            warn = { Log.w("ChargerWatch", "Charger check failed", it) },
        )
        return Result.success()
    }

    private fun readPower(context: Context): Power {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return powerFromPlugged(battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0)
    }
}
