package com.stieneee.autohotspot.privilege

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The nudge shown after a failed trigger must match why the privileged session failed. */
class FallbackPromptTest {

    @Test fun mapsEachFailureToItsPrompt() {
        assertNull(FallbackPrompt.forResult(SessionResult.Done(Unit)))
        assertEquals(FallbackPrompt.RESTARTED, FallbackPrompt.forResult(SessionResult.NotPrimed))
        assertEquals(FallbackPrompt.PAIRING, FallbackPrompt.forResult(SessionResult.NeedsPairing))
        assertEquals(FallbackPrompt.ENABLE_HOTSPOT, FallbackPrompt.forResult(SessionResult.Failed("x")))
    }

    @Test fun wirelessLeftOnPromptHasItsExactWording() {
        assertEquals("Turn Wireless debugging off", FallbackPrompt.WIRELESS_LEFT_ON.title)
        assertEquals(
            "Auto-Hotspot could not switch it off itself. Tap to open Developer options.",
            FallbackPrompt.WIRELESS_LEFT_ON.text,
        )
    }

    @Test fun everyPromptCarriesUserFacingTitleAndText() {
        // A prompt with a blank title would post a silent, meaningless notification.
        for (p in FallbackPrompt.entries) {
            assertTrue("title must be set for $p", p.title.isNotBlank())
            assertTrue("text must be set for $p", p.text.isNotBlank())
        }
    }
}
