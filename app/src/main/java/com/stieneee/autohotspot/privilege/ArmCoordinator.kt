package com.stieneee.autohotspot.privilege

import android.content.Context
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
    suspend fun ensureArmed(): ArmState {
        if (launcher.isDaemonRunning()) return ArmState.Armed

        val result = launcher.armAuto()
        return result.fold(
            onSuccess = {
                if (awaitDaemon()) {
                    ArmState.Armed
                } else {
                    ArmState.Failed("daemon did not come up after launch")
                }
            },
            onFailure = { e ->
                ArmClassifier.classify(e.message ?: "unknown")
            },
        )
    }

    /**
     * Poll [DaemonLauncher.isDaemonRunning] with a short bounded backoff. The backgrounded
     * `app_process &` may not have bound its abstract socket by the time [DaemonLauncher.armAuto]
     * returns, so a single immediate check can spuriously report "not up". Bounded to ~2s total.
     */
    private suspend fun awaitDaemon(): Boolean {
        if (launcher.isDaemonRunning()) return true
        val delaysMs = longArrayOf(200, 300, 300, 400, 400, 400)  // ~2s cumulative
        for (waitMs in delaysMs) {
            delay(waitMs)
            if (launcher.isDaemonRunning()) return true
        }
        return false
    }
}
