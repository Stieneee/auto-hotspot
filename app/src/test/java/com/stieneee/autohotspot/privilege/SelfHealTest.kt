package com.stieneee.autohotspot.privilege

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The activity log showed the off-timer failing on its first attempt ~40% of the time (always
 * exactly 3s after firing — the daemon socket timeout) because only the turn-ON path re-armed and
 * retried. These tests pin the shared retry contract both paths now use.
 */
class SelfHealTest {

    @Test fun returnsFirstResultWithoutRearmingWhenAttemptSucceeds() = runTest {
        var attempts = 0
        var rearms = 0

        val result = attemptWithSelfHeal(
            attempt = { attempts++; HotspotResult.Ok },
            rearm = { rearms++; true },
        )

        assertEquals(HotspotResult.Ok, result)
        assertEquals(1, attempts)
        assertEquals("must not re-arm when the daemon answered", 0, rearms)
    }

    @Test fun rearmsAndRetriesOnceWhenDaemonUnavailable() = runTest {
        var attempts = 0
        var rearms = 0

        val result = attemptWithSelfHeal(
            attempt = { attempts++; if (attempts == 1) HotspotResult.Unavailable else HotspotResult.Ok },
            rearm = { rearms++; true },
        )

        assertEquals(HotspotResult.Ok, result)
        assertEquals(2, attempts)
        assertEquals(1, rearms)
    }

    @Test fun doesNotRetryWhenRearmFails() = runTest {
        var attempts = 0

        val result = attemptWithSelfHeal(
            attempt = { attempts++; HotspotResult.Unavailable },
            rearm = { false },
        )

        assertEquals(HotspotResult.Unavailable, result)
        assertEquals("re-arm failed, so a retry would just burn another socket timeout", 1, attempts)
    }

    @Test fun doesNotRearmOnDaemonError() = runTest {
        var rearms = 0

        val result = attemptWithSelfHeal(
            attempt = { HotspotResult.Error("boom") },
            rearm = { rearms++; true },
        )

        assertEquals(HotspotResult.Error("boom"), result)
        assertEquals("Error means the daemon answered; re-arming cannot help", 0, rearms)
    }

    @Test fun retriesAtMostOnceWhenStillUnavailableAfterRearm() = runTest {
        var attempts = 0

        val result = attemptWithSelfHeal(
            attempt = { attempts++; HotspotResult.Unavailable },
            rearm = { true },
        )

        assertEquals(HotspotResult.Unavailable, result)
        assertEquals(2, attempts)
    }

    @Test fun reportsRearmedOnlyWhenRearmSucceededAndRetryRan() = runTest {
        var rearmed = false
        attemptWithSelfHeal(
            attempt = { HotspotResult.Unavailable },
            rearm = { true },
            onRearmed = { rearmed = true },
        )
        assertTrue(rearmed)

        var rearmedAfterFailure = false
        attemptWithSelfHeal(
            attempt = { HotspotResult.Unavailable },
            rearm = { false },
            onRearmed = { rearmedAfterFailure = true },
        )
        assertFalse(rearmedAfterFailure)
    }
}
