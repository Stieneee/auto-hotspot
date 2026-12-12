package com.stieneee.autohotspot.ui

import com.stieneee.autohotspot.privilege.SetupOutcome
import org.junit.Test
import org.junit.Assert.assertEquals

class StatusCopyTest {
    private val setting = StatusCopy("Setting up…", showTryNow = false, showPairing = false)

    @Test fun nullAndBusy() = assertEquals(setting, statusCopy(null, busy = true))

    @Test fun nullAndNotBusyIsTheSameRow() = assertEquals(setting, statusCopy(null, busy = false))

    @Test fun ready() = assertEquals(
        StatusCopy("✓ Ready — hotspot control active", showTryNow = false, showPairing = false),
        statusCopy(SetupOutcome.Ready, busy = false),
    )

    @Test fun busyDoesNotChangeANonNullOutcome() = assertEquals(
        statusCopy(SetupOutcome.Ready, busy = false),
        statusCopy(SetupOutcome.Ready, busy = true),
    )

    private val waiting = StatusCopy("Waiting for known Wi-Fi — will fix itself", showTryNow = true, showPairing = false)

    @Test fun waitingForKnownWifi() = assertEquals(waiting, statusCopy(SetupOutcome.WaitingForKnownWifi, busy = false))

    @Test fun refused() = assertEquals(
        StatusCopy("Waiting — allow Wireless debugging on this network when asked", showTryNow = true, showPairing = false),
        statusCopy(SetupOutcome.Refused, busy = false),
    )

    @Test fun needsPairing() = assertEquals(
        StatusCopy("Pair this device to continue", showTryNow = false, showPairing = true),
        statusCopy(SetupOutcome.NeedsPairing, busy = false),
    )

    @Test fun failed() = assertEquals(
        StatusCopy("Could not set up", showTryNow = true, showPairing = false),
        statusCopy(SetupOutcome.Failed("boom"), busy = false),
    )

    private val warning =
        "Android is restricting Auto-Hotspot in the background. Switches may fail until this is allowed."

    @Test fun backgroundWarningAndButtonShownUnderReadyWhenNotAllowed() {
        val copy = statusCopy(SetupOutcome.Ready, busy = false, backgroundAllowed = false)
        assertEquals("✓ Ready — hotspot control active", copy.title)
        assertEquals(warning, copy.backgroundWarning)
        assertEquals(true, copy.showAllowBackground)
        assertEquals("Allow background use", StatusCopy.ALLOW_BACKGROUND)
    }

    @Test fun backgroundWarningAndButtonShownUnderAFailedOutcomeWhenNotAllowed() {
        val copy = statusCopy(SetupOutcome.Failed("boom"), busy = false, backgroundAllowed = false)
        assertEquals("Could not set up", copy.title)
        assertEquals(true, copy.showTryNow)
        assertEquals(warning, copy.backgroundWarning)
        assertEquals(true, copy.showAllowBackground)
    }

    @Test fun backgroundWarningAndButtonHiddenWhenAllowed() {
        for (outcome in listOf(SetupOutcome.Ready, SetupOutcome.Failed("boom"), null)) {
            val copy = statusCopy(outcome, busy = false, backgroundAllowed = true)
            assertEquals(null, copy.backgroundWarning)
            assertEquals(false, copy.showAllowBackground)
        }
    }

    @Test fun pairingSectionHiddenWhenReadyEvenIfPairingWasInProgress() =
        assertEquals(false, showPairingSection(SetupOutcome.Ready, true))

    @Test fun pairingSectionShownWhenPairingNeeded() =
        assertEquals(true, showPairingSection(SetupOutcome.NeedsPairing, false))

    @Test fun pairingSectionShownWhileEnteringCode() =
        assertEquals(true, showPairingSection(SetupOutcome.WaitingForKnownWifi, true))

    @Test fun pairingSectionHiddenOtherwise() {
        assertEquals(false, showPairingSection(SetupOutcome.WaitingForKnownWifi, false))
        assertEquals(false, showPairingSection(null, false))
    }
}
