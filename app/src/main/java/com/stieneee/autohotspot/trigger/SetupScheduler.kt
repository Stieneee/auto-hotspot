package com.stieneee.autohotspot.trigger

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object SetupScheduler {
    private const val PERIODIC = "setup_periodic"
    private const val BOOT = "setup_boot"
    private const val SOON = "setup_soon"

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
}
