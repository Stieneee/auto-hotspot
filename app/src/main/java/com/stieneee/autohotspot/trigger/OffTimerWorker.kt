package com.stieneee.autohotspot.trigger

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.stieneee.autohotspot.data.DataStorePrivilegeStateStore
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.LibadbLocalAdb
import com.stieneee.autohotspot.privilege.PrivilegedSession
import java.util.concurrent.TimeUnit

class OffTimerWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        TriggerDispatcher(
            applicationContext,
            DataStoreSettingsRepository(applicationContext),
            PrivilegedSession.create(applicationContext),
        ).onOffTimerFired()
        return Result.success()
    }

    companion object {
        private const val WORK = "off_timer"

        /** Runs the off-timer after [delayMinutes] (0: now), replacing any pending one. */
        fun schedule(context: Context, delayMinutes: Int) {
            val work = OneTimeWorkRequestBuilder<OffTimerWorker>()
                .setInitialDelay(delayMinutes.toLong(), TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, work)
        }

        /**
         * After a Ready set-up (background check or the app's own refresh): runs a pending retry
         * of a failed switch-off now, if the app can act. See [runOffTimerNowIfDue].
         */
        suspend fun runPendingNow(context: Context) {
            val app = context.applicationContext
            runOffTimerNowIfDue(
                due = {
                    offTimerShouldRunNow(
                        DataStoreSettingsRepository(app).current().state,
                        DataStorePrivilegeStateStore(app).current(),
                    )
                },
                loopbackBlocked = { LibadbLocalAdb(app).loopbackBlocked() },
                runNow = { schedule(app, delayMinutes = 0) },
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK)
        }
    }
}
