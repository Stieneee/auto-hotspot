package com.stieneee.autohotspot.trigger

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.stieneee.autohotspot.core.ReadinessPolicy
import com.stieneee.autohotspot.data.DataStorePrivilegeStateStore
import com.stieneee.autohotspot.privilege.PrivilegedSession
import com.stieneee.autohotspot.privilege.SetupCoordinator
import com.stieneee.autohotspot.privilege.SetupOutcome
import kotlinx.coroutines.CancellationException

object SetupWork {
    /** One background check: crash recovery, then set-up, then key keep-fresh if due. */
    suspend fun run(
        recover: suspend () -> Boolean,
        ensureReady: suspend () -> SetupOutcome,
        keyNeedsRefresh: suspend () -> Boolean,
        refreshKey: suspend () -> Unit,
    ) {
        recover()
        if (ensureReady() is SetupOutcome.Ready && keyNeedsRefresh()) refreshKey()
    }
}

class SetupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        try {
            val ctx = applicationContext
            val session = PrivilegedSession.create(ctx)
            val coordinator = SetupCoordinator.create(ctx)
            val store = DataStorePrivilegeStateStore(ctx)
            SetupWork.run(
                recover = { session.recoverIfInterrupted() },
                ensureReady = { coordinator.ensureReady(ownerPresent = false) },
                keyNeedsRefresh = { ReadinessPolicy.keyNeedsRefresh(store.current(), System.currentTimeMillis()) },
                // The connect itself refreshes the key, so an empty session is enough.
                refreshKey = { session.run { } },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("SetupWorker", "Background set-up check failed", e)
        }
        return Result.success()
    }
}
