package com.stieneee.autohotspot.trigger

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.PrivilegedSession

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
}
