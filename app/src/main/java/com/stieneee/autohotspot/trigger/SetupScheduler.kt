package com.stieneee.autohotspot.trigger

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.stieneee.autohotspot.privilege.RecoveryGuard
import java.util.concurrent.TimeUnit

object SetupScheduler {
    private const val PERIODIC = "setup_periodic"
    private const val BOOT = "setup_boot"
    private const val SOON = "setup_soon"
    private const val PAIRING = "setup_pairing"
    /** Recovery deadlines; separate names so one switch's disarm never cancels the other's. */
    const val SESSION_RECOVERY = "session_recovery"
    const val WIRELESS_RECOVERY = "wireless_recovery"

    fun schedulePeriodic(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SetupWorker>(30, TimeUnit.MINUTES).build(),
        )
    }

    fun runWhenOnWifi(context: Context) {
        val request = OneTimeWorkRequestBuilder<SetupWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(BOOT, ExistingWorkPolicy.REPLACE, request)
    }

    fun runSoon(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            SOON, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<SetupWorker>().build(),
        )
    }

    /** Finish set-up in the background after a successful pairing, with the owner present. */
    fun runAfterPairing(context: Context) {
        val request = OneTimeWorkRequestBuilder<SetupWorker>()
            .setInputData(workDataOf(SetupWorker.KEY_AFTER_PAIRING to true))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(PAIRING, ExistingWorkPolicy.REPLACE, request)
    }

    /** The production [RecoveryGuard]: unique one-time recovery work, [name] per switch. */
    fun recoveryGuard(context: Context, name: String): RecoveryGuard =
        WorkRecoveryGuard(context.applicationContext, name)
}

/**
 * [arm] queues a recovery-only [SetupWorker] run two minutes out, with no
 * constraints, so a process that dies with debugging on is started again to switch it off;
 * [disarm] cancels it. No wakelock: broadcast windows and workers already hold one. Failures are
 * logged and swallowed; a guard must never fail a session.
 */
private class WorkRecoveryGuard(private val context: Context, private val name: String) : RecoveryGuard {
    override fun arm() {
        try {
            val request = OneTimeWorkRequestBuilder<SetupWorker>()
                .setInitialDelay(2, TimeUnit.MINUTES)
                .setInputData(workDataOf(SetupWorker.KEY_RECOVERY_ONLY to true))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request)
        } catch (e: Exception) {
            Log.w("RecoveryGuard", "Could not arm $name", e)
        }
    }

    override fun disarm() {
        try {
            WorkManager.getInstance(context).cancelUniqueWork(name)
        } catch (e: Exception) {
            Log.w("RecoveryGuard", "Could not disarm $name", e)
        }
    }
}
