package com.stieneee.autohotspot.trigger

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.stieneee.autohotspot.core.ReadinessPolicy
import com.stieneee.autohotspot.data.DataStorePrivilegeStateStore
import com.stieneee.autohotspot.privilege.PairingNotification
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

/** Final pairing-notification text; null means set-up did not finish. */
internal fun pairingResultText(outcome: SetupOutcome?): String =
    if (outcome is SetupOutcome.Ready) "Auto-Hotspot ready ✓"
    else "Paired ✓. Open the app to finish setting up."

class SetupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val afterPairing = inputData.getBoolean(KEY_AFTER_PAIRING, false)
        var outcome: SetupOutcome? = null
        try {
            val ctx = applicationContext
            val session = PrivilegedSession.create(ctx)
            val coordinator = SetupCoordinator.create(ctx)
            val store = DataStorePrivilegeStateStore(ctx)
            SetupWork.run(
                recover = { session.recoverIfInterrupted() },
                ensureReady = {
                    val result = if (afterPairing) {
                        coordinator.ensureReady(ownerPresent = true, afterPairing = true)
                    } else {
                        coordinator.ensureReady(ownerPresent = false)
                    }
                    outcome = result
                    result
                },
                keyNeedsRefresh = { ReadinessPolicy.keyNeedsRefresh(store.current(), System.currentTimeMillis()) },
                // The connect itself refreshes the key, so an empty session is enough.
                refreshKey = { session.run { } },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("SetupWorker", "Background set-up check failed", e)
        } finally {
            // Never leave the pairing notification in the ongoing "setting up…" state.
            if (afterPairing) {
                PairingNotification.update(applicationContext, pairingResultText(outcome), ongoing = false)
            }
        }
        return Result.success()
    }

    companion object {
        const val KEY_AFTER_PAIRING = "afterPairing"
    }
}
