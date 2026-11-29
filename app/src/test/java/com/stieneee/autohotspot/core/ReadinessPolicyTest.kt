// ReadinessPolicyTest.kt
package com.stieneee.autohotspot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadinessPolicyTest {
    @Test fun primedOnlyWhenBootCountMatches() {
        assertTrue(ReadinessPolicy.isPrimed(PrivilegeState(primedBootCount = 7), 7))
        assertFalse(ReadinessPolicy.isPrimed(PrivilegeState(primedBootCount = 7), 8))
        assertFalse(ReadinessPolicy.isPrimed(PrivilegeState(), 7))
    }

    @Test fun realBootOnlyWhenBootCountChanged() {
        assertTrue(ReadinessPolicy.isRealBoot(PrivilegeState(lastSeenBootCount = null), 3))
        assertTrue(ReadinessPolicy.isRealBoot(PrivilegeState(lastSeenBootCount = 2), 3))
        assertFalse(ReadinessPolicy.isRealBoot(PrivilegeState(lastSeenBootCount = 3), 3)) // re-delivered broadcast
    }

    @Test fun keyRefreshAfterThreeDays() {
        val day = 24L * 60 * 60 * 1000
        assertFalse(ReadinessPolicy.keyNeedsRefresh(PrivilegeState(lastSessionAtMs = null), 10 * day))
        assertFalse(ReadinessPolicy.keyNeedsRefresh(PrivilegeState(lastSessionAtMs = 0), 3 * day - 1))
        assertTrue(ReadinessPolicy.keyNeedsRefresh(PrivilegeState(lastSessionAtMs = 0), 3 * day))
    }

    @Test fun fingerprintIsStableOrderIndependentAndNullWithoutGateway() {
        val a = ReadinessPolicy.fingerprint("192.168.0.1", 24, listOf("1.1.1.1", "8.8.8.8"))
        assertEquals(a, ReadinessPolicy.fingerprint("192.168.0.1", 24, listOf("8.8.8.8", "1.1.1.1")))
        assertNotEquals(a, ReadinessPolicy.fingerprint("192.168.1.1", 24, listOf("1.1.1.1", "8.8.8.8")))
        assertNull(ReadinessPolicy.fingerprint(null, 24, listOf("1.1.1.1")))
        assertEquals(64, a!!.length) // SHA-256 hex; never the raw addresses
    }
}
