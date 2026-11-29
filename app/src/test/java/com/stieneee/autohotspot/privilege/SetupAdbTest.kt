package com.stieneee.autohotspot.privilege

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupAdbTest {
    @Test fun exactLoopbackPropertyIsApplied() {
        assertTrue(listenerPropertyApplied("tcp:localhost:5555\n"))
    }

    @Test fun anythingElseIsNotApplied() {
        for (out in listOf("", "\n", "tcp:5555", "tcp:localhost:5555,tcp:5555")) {
            assertFalse(out, listenerPropertyApplied(out))
        }
    }

    @Test fun probesEverythingButLoopbackAndAnyLocal() {
        val all = listOf("127.0.0.1", "::1", "192.168.0.26", "10.1.1.72", "fe80::1", "0.0.0.0")
            .map { InetAddress.getByName(it) }
        assertEquals(all.subList(2, 5), addressesToProbe(all))
    }

    @Test fun emptyProbeListCountsAsExposed() {
        assertTrue(listenerExposed(emptyList()))
    }

    @Test fun allRefusedIsSafe() {
        assertFalse(listenerExposed(listOf(ProbeResult.SAFE, ProbeResult.SAFE)))
    }

    @Test fun oneUnverifiableOrExposedAmongSafeCountsAsExposed() {
        assertTrue(listenerExposed(listOf(ProbeResult.SAFE, ProbeResult.UNVERIFIABLE)))
        assertTrue(listenerExposed(listOf(ProbeResult.SAFE, ProbeResult.EXPOSED)))
    }

    @Test fun onlyAnOutrightRefusalIsSafe() {
        assertEquals(ProbeResult.EXPOSED, classifyProbe(null))
        assertEquals(ProbeResult.SAFE, classifyProbe(java.net.ConnectException("refused")))
        assertEquals(ProbeResult.UNVERIFIABLE, classifyProbe(java.net.SocketTimeoutException()))
        assertEquals(ProbeResult.UNVERIFIABLE, classifyProbe(java.io.IOException()))
        assertEquals(ProbeResult.UNVERIFIABLE, classifyProbe(IllegalStateException()))
    }
}
