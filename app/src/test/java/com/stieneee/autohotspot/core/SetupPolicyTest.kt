// SetupPolicyTest.kt
package com.stieneee.autohotspot.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SetupPolicyTest {
    private val base = SetupInputs(
        primed = false, hasPermission = true, wirelessDebuggingOn = false,
        onWifi = true, fingerprint = "home", knownNetworks = setOf("home"),
        refusal = null, ownerPresent = false, nowMs = 0,
    )

    @Test fun unattendedOnKnownNetworkAttempts() =
        assertEquals(SetupDecision.Attempt(true, true), SetupPolicy.decide(base))

    @Test fun unattendedOnUnknownNetworkWaits() =
        assertEquals(SetupDecision.WaitForKnownWifi, SetupPolicy.decide(base.copy(fingerprint = "cafe")))

    @Test fun ownerPresentAttemptsOnUnknownNetwork() =
        assertEquals(SetupDecision.Attempt(true, true), SetupPolicy.decide(base.copy(fingerprint = "cafe", ownerPresent = true)))

    @Test fun noFingerprintNeverAttemptsUnattended() =
        assertEquals(SetupDecision.WaitForKnownWifi, SetupPolicy.decide(base.copy(fingerprint = null)))

    @Test fun notOnWifiWaits() =
        assertEquals(SetupDecision.WaitForKnownWifi, SetupPolicy.decide(base.copy(onWifi = false)))

    @Test fun noPermissionAndWirelessOffNeedsPairing() =
        assertEquals(SetupDecision.NeedsPairing, SetupPolicy.decide(base.copy(hasPermission = false)))

    @Test fun wirelessAlreadyOnAttemptsWithoutSwitchingAndLeavesItOn() =
        assertEquals(SetupDecision.Attempt(false, false), SetupPolicy.decide(base.copy(wirelessDebuggingOn = true, hasPermission = false)))

    @Test fun lateDialogApprovalFinishesAndSwitchesWirelessOff() =
        assertEquals(SetupDecision.Attempt(false, true),
            SetupPolicy.decide(base.copy(wirelessDebuggingOn = true, refusal = Refusal("home", 2, 0))))

    @Test fun backoffGrowsNextCheckThenTwoHoursThenADay() {
        assertEquals(0L, SetupPolicy.backoffMs(1))
        assertEquals(2L * 60 * 60 * 1000, SetupPolicy.backoffMs(2))
        assertEquals(24L * 60 * 60 * 1000, SetupPolicy.backoffMs(3))
        assertEquals(24L * 60 * 60 * 1000, SetupPolicy.backoffMs(9))
    }

    @Test fun backingOffUntilGapElapsesThenAttempts() {
        val r = Refusal("home", 2, lastAtMs = 1_000)
        val gap = SetupPolicy.backoffMs(2)
        assertEquals(SetupDecision.BackingOff, SetupPolicy.decide(base.copy(refusal = r, nowMs = 1_000 + gap - 1)))
        assertEquals(SetupDecision.Attempt(true, true), SetupPolicy.decide(base.copy(refusal = r, nowMs = 1_000 + gap)))
    }

    @Test fun refusalOnAnotherNetworkDoesNotBlockThisOne() =
        assertEquals(SetupDecision.Attempt(true, true), SetupPolicy.decide(base.copy(refusal = Refusal("cafe", 3, 0))))

    @Test fun afterRefusalCountsPerFingerprint() {
        assertEquals(Refusal("home", 1, 5), SetupPolicy.afterRefusal(null, "home", 5))
        assertEquals(Refusal("home", 3, 9), SetupPolicy.afterRefusal(Refusal("home", 2, 5), "home", 9))
        assertEquals(Refusal("home", 1, 9), SetupPolicy.afterRefusal(Refusal("cafe", 4, 5), "home", 9))
    }

    @Test fun failureBacksOffUnattended() {
        val failing = base.copy(setupFailures = 2, lastSetupFailureAtMs = 1_000, nowMs = 1_000)
        assertEquals(SetupDecision.BackingOff, SetupPolicy.decide(failing))
    }

    @Test fun ownerPresentIgnoresFailureBackoff() {
        val failing = base.copy(setupFailures = 3, lastSetupFailureAtMs = 1_000, nowMs = 1_000, ownerPresent = true)
        assertEquals(SetupDecision.Attempt(true, true), SetupPolicy.decide(failing))
    }

    @Test fun failureBackoffGrowsLikeRefusalBackoff() {
        for (count in 1..4) {
            val gap = SetupPolicy.backoffMs(count)
            val f = base.copy(setupFailures = count, lastSetupFailureAtMs = 1_000)
            if (gap > 0) {
                assertEquals("count $count", SetupDecision.BackingOff, SetupPolicy.decide(f.copy(nowMs = 1_000 + gap - 1)))
            }
            assertEquals("count $count", SetupDecision.Attempt(true, true), SetupPolicy.decide(f.copy(nowMs = 1_000 + gap)))
        }
        // next check, then 2 hours, then a day
        assertEquals(SetupDecision.Attempt(true, true),
            SetupPolicy.decide(base.copy(setupFailures = 1, lastSetupFailureAtMs = 1_000, nowMs = 1_000)))
    }

    @Test fun noFailuresMeansNoFailureBackoff() =
        assertEquals(SetupDecision.Attempt(true, true), SetupPolicy.decide(base.copy(setupFailures = 0, lastSetupFailureAtMs = null)))

    @Test fun primedShortCircuitsEverything() =
        assertEquals(SetupDecision.AlreadyPrimed, SetupPolicy.decide(base.copy(primed = true, hasPermission = false, onWifi = false)))
}
