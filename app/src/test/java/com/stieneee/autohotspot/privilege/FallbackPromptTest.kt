package com.stieneee.autohotspot.privilege

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The activity log showed 22 "Needs Wireless debugging" arm failures, and every failed turn-on was
 * one of them — yet the user was always shown the same "Tap to enable hotspot" prompt pointing at
 * tethering settings. That fixes the trip but not the cause, which is why failures stayed clustered
 * for ~19 hours at a time. The prompt must match the reason arming actually failed.
 */
class FallbackPromptTest {

    @Test fun unreachableAdbdAsksUserToTurnWirelessDebuggingBackOn() {
        assertEquals(
            FallbackPrompt.WIRELESS_DEBUGGING,
            FallbackPrompt.forArmState(ArmState.NeedsWirelessDebugging),
        )
    }

    @Test fun revokedPairingAsksUserToPairAgain() {
        assertEquals(FallbackPrompt.PAIRING, FallbackPrompt.forArmState(ArmState.NeedsPairing))
    }

    @Test fun armedDaemonThatStillCouldNotToggleFallsBackToEnablingTheHotspot() {
        // Daemon is up and answered, so the actuation itself failed: the only useful nudge is the
        // manual hotspot toggle.
        assertEquals(FallbackPrompt.ENABLE_HOTSPOT, FallbackPrompt.forArmState(ArmState.Armed))
    }

    @Test fun unknownArmFailureFallsBackToEnablingTheHotspot() {
        assertEquals(
            FallbackPrompt.ENABLE_HOTSPOT,
            FallbackPrompt.forArmState(ArmState.Failed("missing dex asset")),
        )
    }

    @Test fun noArmAttemptFallsBackToEnablingTheHotspot() {
        // The ON path only tries to re-arm when the daemon was unreachable; when it never ran there
        // is no arm diagnosis to report.
        assertEquals(FallbackPrompt.ENABLE_HOTSPOT, FallbackPrompt.forArmState(null))
    }

    @Test fun everyPromptCarriesUserFacingTitleAndText() {
        // A prompt with a blank title would post a silent, meaningless notification.
        for (p in FallbackPrompt.entries) {
            assertEquals("title must be set for $p", true, p.title.isNotBlank())
            assertEquals("text must be set for $p", true, p.text.isNotBlank())
        }
    }
}
