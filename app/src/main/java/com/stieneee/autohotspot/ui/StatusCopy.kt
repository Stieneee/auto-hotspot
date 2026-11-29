package com.stieneee.autohotspot.ui

import com.stieneee.autohotspot.privilege.SetupOutcome

/** What the status card shows for a given set-up result. */
data class StatusCopy(val title: String, val showTryNow: Boolean, val showPairing: Boolean)

/**
 * [busy] only matters while there is no outcome yet; a non-null [outcome] is shown as-is. A null
 * outcome that is not busy cannot occur in the app and is shown like the busy row.
 */
fun statusCopy(outcome: SetupOutcome?, busy: Boolean): StatusCopy = when (outcome) {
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
