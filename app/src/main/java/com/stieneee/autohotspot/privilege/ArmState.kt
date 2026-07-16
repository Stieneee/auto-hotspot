package com.stieneee.autohotspot.privilege

/**
 * Outcome of an [ArmCoordinator.ensureArmed] attempt. Kept as a top-level type (rather than nested
 * in [ArmCoordinator]) so both the coordinator and the UI layer can reference it, and so
 * [ArmClassifier] can be unit-tested on the JVM without any Android dependency.
 */
sealed interface ArmState {
    /** Daemon is up (already running, or just launched successfully). */
    data object Armed : ArmState

    /** Could not reach adbd — most likely wireless debugging is off / not advertised. */
    data object NeedsWirelessDebugging : ArmState

    /** Device has never been paired (or its auth key was revoked); the user must re-pair. */
    data object NeedsPairing : ArmState

    /** Anything else; [msg] carries the underlying failure for logging/display. */
    data class Failed(val msg: String) : ArmState
}

/**
 * Pure, JVM-testable mapping from an arm-failure message to an [ArmState].
 *
 * IMPORTANT: this object must have ZERO Android imports so it can be exercised by plain unit tests.
 * It keys off the sentinel prefixes that [AdbManager.autoConnect] stamps onto its failures:
 * - a message containing `PAIRING_REQUIRED` -> [ArmState.NeedsPairing]
 * - a message containing `ADBD_UNREACHABLE` -> [ArmState.NeedsWirelessDebugging]
 * - anything else (a genuine app bug, e.g. a missing dex asset) -> [ArmState.Failed]
 */
object ArmClassifier {
    fun classify(failureMessage: String): ArmState = when {
        failureMessage.contains("PAIRING_REQUIRED") -> ArmState.NeedsPairing
        failureMessage.contains("ADBD_UNREACHABLE") -> ArmState.NeedsWirelessDebugging
        else -> ArmState.Failed(failureMessage)
    }
}
