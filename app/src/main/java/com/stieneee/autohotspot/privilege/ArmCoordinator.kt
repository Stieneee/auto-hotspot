package com.stieneee.autohotspot.privilege

import android.content.Context

/**
 * Single entrypoint the rest of the app uses to guarantee the shell-UID daemon is running
 * ("armed"). It hides the mDNS-autoconnect + dex-staging + launch dance behind one suspend call
 * and reports back a [ArmState] the UI can act on — including the two states that need user
 * interaction ([NeedsPairing], [NeedsWirelessDebugging]).
 */
class ArmCoordinator(context: Context) {

    private val appContext = context.applicationContext
    private val launcher = DaemonLauncher(appContext)

    /** Outcome of an [ensureArmed] attempt. */
    sealed interface ArmState {
        /** Daemon is up (already running, or just launched successfully). */
        object Armed : ArmState

        /** Could not reach adbd — most likely wireless debugging is off / not advertised. */
        object NeedsWirelessDebugging : ArmState

        /** Device has never been paired; the user must complete a pairing-code exchange. */
        object NeedsPairing : ArmState

        /** Anything else; [msg] carries the underlying failure for logging/display. */
        data class Failed(val msg: String) : ArmState
    }

    /**
     * Ensure the daemon is running, launching it if necessary.
     *
     * - Already running -> [ArmState.Armed].
     * - [DaemonLauncher.armAuto] succeeds and the daemon is now reachable -> [ArmState.Armed].
     * - armAuto failed because the device was never paired -> [ArmState.NeedsPairing].
     * - armAuto failed to reach adbd (timeout/IOException) -> [ArmState.NeedsWirelessDebugging].
     * - any other failure -> [ArmState.Failed].
     */
    suspend fun ensureArmed(): ArmState {
        if (launcher.isDaemonRunning()) return ArmState.Armed

        val result = launcher.armAuto()
        result.fold(
            onSuccess = {
                return if (launcher.isDaemonRunning()) {
                    ArmState.Armed
                } else {
                    ArmState.Failed("daemon did not come up after launch")
                }
            },
            onFailure = { e ->
                val msg = e.message ?: e.toString()
                return when {
                    // Distinct wrapped message from AdbManager.autoConnect: never paired.
                    msg.contains(AdbManager.PAIRING_REQUIRED) -> ArmState.NeedsPairing
                    // Could not find/reach adbd: mDNS returned nothing, timed out, or connect
                    // IO error -> wireless debugging is most likely off / not advertised.
                    msg.contains("autoConnect returned false") ||
                        e is java.io.IOException ||
                        e is java.util.concurrent.TimeoutException ||
                        e is InterruptedException -> ArmState.NeedsWirelessDebugging
                    else -> ArmState.Failed(msg)
                }
            },
        )
    }
}
