package com.stieneee.autohotspot.ui

import com.stieneee.autohotspot.privilege.SetupOutcome

/**
 * What the status card shows for a given set-up result. [backgroundWarning] and
 * [showAllowBackground] are the battery-optimisation warning and its button.
 */
data class StatusCopy(
    val title: String,
    val showTryNow: Boolean,
    val showPairing: Boolean,
    val backgroundWarning: String? = null,
    val showAllowBackground: Boolean = false,
) {
    companion object {
        const val BACKGROUND_WARNING =
            "Android is restricting Auto-Hotspot in the background. Switches may fail until this is allowed."
        const val ALLOW_BACKGROUND = "Allow background use"
    }
}

/**
 * [busy] only matters while there is no outcome yet; a non-null [outcome] is shown as-is. A null
 * outcome that is not busy cannot occur in the app and is shown like the busy row. Without the
 * battery-optimisation exemption ([backgroundAllowed] false) the card also shows a warning and a
 * button, whatever the set-up outcome: a Ready set-up can still have its switches blocked.
 */
fun statusCopy(outcome: SetupOutcome?, busy: Boolean, backgroundAllowed: Boolean = true): StatusCopy {
    val copy = outcomeCopy(outcome)
    return if (backgroundAllowed) copy
    else copy.copy(backgroundWarning = StatusCopy.BACKGROUND_WARNING, showAllowBackground = true)
}

private fun outcomeCopy(outcome: SetupOutcome?): StatusCopy = when (outcome) {
    null -> StatusCopy("Setting up…", showTryNow = false, showPairing = false)
    SetupOutcome.Ready ->
        StatusCopy("✓ Ready — hotspot control active", showTryNow = false, showPairing = false)
    SetupOutcome.WaitingForKnownWifi ->
        StatusCopy("Waiting for known Wi-Fi — will fix itself", showTryNow = true, showPairing = false)
    // A refusal needs the owner's answer to Android's dialog; it will not fix itself.
    SetupOutcome.Refused ->
        StatusCopy("Waiting — allow Wireless debugging on this network when asked", showTryNow = true, showPairing = false)
    SetupOutcome.NeedsPairing ->
        StatusCopy("Pair this device to continue", showTryNow = false, showPairing = true)
    is SetupOutcome.Failed ->
        StatusCopy("Could not set up", showTryNow = true, showPairing = false)
}

/** Pairing UI is hidden once set-up is Ready, whatever the pairing flag says. */
fun showPairingSection(outcome: SetupOutcome?, pairingInProgress: Boolean): Boolean =
    outcome !is SetupOutcome.Ready &&
        (statusCopy(outcome, busy = false).showPairing || pairingInProgress)
