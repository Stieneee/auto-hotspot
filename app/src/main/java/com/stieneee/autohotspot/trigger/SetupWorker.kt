package com.stieneee.autohotspot.trigger

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.stieneee.autohotspot.core.ReadinessPolicy
import com.stieneee.autohotspot.data.DataStorePrivilegeStateStore
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.LibadbLocalAdb
import com.stieneee.autohotspot.privilege.PairingNotification
import com.stieneee.autohotspot.privilege.PrivilegedSession
import com.stieneee.autohotspot.privilege.RecoveryGuard
import com.stieneee.autohotspot.privilege.SetupCoordinator
import com.stieneee.autohotspot.privilege.SetupOutcome
import kotlinx.coroutines.CancellationException

object SetupWork {
    /**
     * One background check: USB crash recovery, then any owed Wireless debugging switch-off (not
     * on the post-pairing run), then set-up, then, once Ready, a pending off-timer retry is run
     * now ([offTimerDue], unless [loopbackBlocked]) and the key is kept fresh if due.
     */
    suspend fun run(
        recover: suspend () -> Boolean,
        settleWireless: suspend () -> Boolean,
        ensureReady: suspend () -> SetupOutcome,
        keyNeedsRefresh: suspend () -> Boolean,
        refreshKey: suspend () -> Unit,
        afterPairing: Boolean = false,
        offTimerDue: suspend () -> Boolean = { false },
        loopbackBlocked: suspend () -> Boolean = { false },
        runOffTimerNow: suspend () -> Unit = {},
    ) {
        recover()
        // After pairing the debt is fresh and this run's own set-up switches Wireless debugging
        // off through it; settling first would switch it off (or fail, with no permission yet)
        // before set-up has had its chance.
        if (!afterPairing) settleWireless()
        if (ensureReady() !is SetupOutcome.Ready) return
        // A switch-off waiting for its retry need not wait any longer if the app can act now.
        runOffTimerNowIfDue(offTimerDue, loopbackBlocked, runOffTimerNow)
        if (keyNeedsRefresh()) refreshKey()
    }

    /** The recovery-guard run: only the two switch-offs, never a switch-on. */
    suspend fun recoverOnly(recover: suspend () -> Boolean, settleWireless: suspend (ignoreGrace: Boolean) -> Boolean) {
        recover()
        // This run is the guard's one shot; a clock step must not make it skip the debt.
        settleWireless(true)
    }
}

/** Final pairing-notification text; null means set-up did not finish. */
internal fun pairingResultText(outcome: SetupOutcome?): String =
    if (outcome is SetupOutcome.Ready) "Auto-Hotspot ready ✓"
    else "Paired ✓. Open the app to finish setting up."

class SetupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val afterPairing = inputData.getBoolean(KEY_AFTER_PAIRING, false)
        val recoveryOnly = inputData.getBoolean(KEY_RECOVERY_ONLY, false)
        var outcome: SetupOutcome? = null
        try {
            val ctx = applicationContext
            if (recoveryOnly) {
                // This run IS the guard's work: no guard of its own, or disarming would cancel it.
                SetupWork.recoverOnly(
                    recover = { PrivilegedSession.create(ctx, RecoveryGuard.None).recoverIfInterrupted() },
                    settleWireless = { ignoreGrace ->
                        SetupCoordinator.create(ctx, RecoveryGuard.None).settleWirelessDebt(ignoreGrace)
                    },
                )
                return Result.success()
            }
            val session = PrivilegedSession.create(ctx)
            val coordinator = SetupCoordinator.create(ctx)
            val store = DataStorePrivilegeStateStore(ctx)
            SetupWork.run(
                recover = { session.recoverIfInterrupted() },
                settleWireless = { coordinator.settleWirelessDebt() },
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
                afterPairing = afterPairing,
                offTimerDue = {
                    offTimerShouldRunNow(DataStoreSettingsRepository(ctx).current().state, store.current())
                },
                loopbackBlocked = { LibadbLocalAdb(ctx).loopbackBlocked() },
                runOffTimerNow = { OffTimer.schedule(ctx, delayMinutes = 0) },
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
        // The safety net for a lost off-timer, whatever set-up did (the recovery run returned above).
        restoreOffTimer()
        return Result.success()
    }

    private suspend fun restoreOffTimer() {
        try {
            OffTimer.restoreIfMissing(applicationContext)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("SetupWorker", "Off-timer check failed", e)
        }
    }

    companion object {
        const val KEY_AFTER_PAIRING = "afterPairing"
        const val KEY_RECOVERY_ONLY = "recoveryOnly"
    }
}
