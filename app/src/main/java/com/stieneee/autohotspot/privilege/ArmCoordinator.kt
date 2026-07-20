package com.stieneee.autohotspot.privilege

import android.content.Context
import com.stieneee.autohotspot.core.ActivityEventType
import com.stieneee.autohotspot.data.ActivityLog
import kotlinx.coroutines.delay

/**
 * Single entrypoint the rest of the app uses to guarantee the shell-UID daemon is running
 * ("armed"). It hides the mDNS-autoconnect + dex-staging + launch dance behind one suspend call
 * and reports back an [ArmState] the UI can act on — including the two states that need user
 * interaction ([ArmState.NeedsPairing], [ArmState.NeedsWirelessDebugging]).
 */
class ArmCoordinator(context: Context) {

    private val appContext = context.applicationContext
    private val launcher = DaemonLauncher(appContext)

    /**
     * Ensure the daemon is running, launching it if necessary.
     *
     * - Already running -> [ArmState.Armed].
     * - [DaemonLauncher.armAuto] succeeds and the daemon is now reachable -> [ArmState.Armed].
     * - armAuto failed: the failure message is mapped to an [ArmState] by [ArmClassifier]
     *   (never-paired -> [ArmState.NeedsPairing], adbd unreachable ->
     *   [ArmState.NeedsWirelessDebugging], anything else -> [ArmState.Failed]).
     */
    suspend fun ensureArmed(
        connectTimeoutMs: Long = 20_000,
        pollBudgetMs: Long = 2_000,
    ): ArmState {
        if (launcher.isDaemonRunning()) return ArmState.Armed.also { logOutcome(it) }

        val result = launcher.armAuto(connectTimeoutMs)
        return result.fold(
            onSuccess = {
                if (awaitDaemon(pollBudgetMs)) {
                    ArmState.Armed
                } else {
                    ArmState.Failed("daemon did not come up after launch")
                }
            },
            onFailure = { e ->
                ArmClassifier.classify(e.message ?: "unknown")
            },
        ).also { logOutcome(it) }
    }

    /** Record the outcome of an [ensureArmed] attempt (once per call) in the activity log. */
    private fun logOutcome(state: ArmState) {
        val msg = when (state) {
            is ArmState.Armed -> "Ready — daemon armed"
            is ArmState.NeedsWirelessDebugging -> "Needs Wireless debugging"
            is ArmState.NeedsPairing -> "Needs pairing"
            is ArmState.Failed -> "Arm failed: ${state.msg}"
        }
        ActivityLog.log(appContext, ActivityEventType.ARM, msg)
    }

    /**
     * Poll [DaemonLauncher.isDaemonRunning] with a short bounded backoff. The backgrounded
     * `app_process &` may not have bound its abstract socket by the time [DaemonLauncher.armAuto]
     * returns, so a single immediate check can spuriously report "not up". Bounded to [budgetMs]
     * total so short-budget callers (e.g. a trigger self-arming inside a broadcast window) don't
     * overrun their execution window.
     */
    private suspend fun awaitDaemon(budgetMs: Long): Boolean {
        if (launcher.isDaemonRunning()) return true
        val delaysMs = longArrayOf(200, 300, 300, 400, 400, 400)
        var elapsed = 0L
        for (waitMs in delaysMs) {
            if (elapsed >= budgetMs) break
            val step = minOf(waitMs, budgetMs - elapsed)
            delay(step)
            elapsed += step
            if (launcher.isDaemonRunning()) return true
        }
        return false
    }
}
