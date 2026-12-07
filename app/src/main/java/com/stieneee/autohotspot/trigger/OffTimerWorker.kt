package com.stieneee.autohotspot.trigger

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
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

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK)
        }
    }
}
