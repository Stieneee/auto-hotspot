package com.stieneee.autohotspot.trigger

import com.stieneee.autohotspot.privilege.SetupOutcome
import org.junit.Assert.assertEquals
import org.junit.Test

class PairingResultTextTest {
    private val open = "Paired ✓. Open the app to finish setting up."

    @Test fun ready() = assertEquals("Auto-Hotspot ready ✓", pairingResultText(SetupOutcome.Ready))

    @Test fun everythingElseSendsTheOwnerToTheApp() {
        listOf(
            SetupOutcome.NeedsPairing, SetupOutcome.WaitingForKnownWifi, SetupOutcome.Refused,
            SetupOutcome.Failed("x"), null,
        ).forEach { assertEquals(open, pairingResultText(it)) }
    }
}
