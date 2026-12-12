package com.stieneee.autohotspot.privilege

import com.stieneee.autohotspot.core.HotspotState
import com.stieneee.autohotspot.core.SoftApConfig
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class HotspotProtocolTest {

    private class Script(vararg replies: String?) {
        private val queue = replies.toMutableList()
        val requests = mutableListOf<String>()
        val timeouts = mutableListOf<Long>()
        val pauses = mutableListOf<Long>()
        val protocol = HotspotProtocol(
            exchange = { req, t ->
                requests += req; timeouts += t
                check(queue.isNotEmpty()) { "unexpected request $req" }
                queue.removeAt(0)
            },
            pause = { pauses += it },
        )
    }

    private val noSsid = SoftApConfig("", "", "2.4")
    private val withSsid = SoftApConfig("Car", "secret", "5")

    private fun err(reason: String) = HotspotResult.Error(reason)

    @Test fun startOkIsOk() = runTest {
        val s = Script("OK")
        assertEquals(HotspotResult.Ok, s.protocol.on(noSsid))
        assertEquals(listOf("START_SAVED"), s.requests)
        assertEquals(listOf(10_000L), s.timeouts)
    }

    @Test fun noReplyButStatusTurnsOnIsOk() = runTest {
        val s = Script(null, "OFF", "OFF", "ON")
        assertEquals(HotspotResult.Ok, s.protocol.on(noSsid))
        assertEquals(listOf("START_SAVED", "STATUS", "STATUS", "STATUS"), s.requests)
        assertEquals(listOf(10_000L, 2_000L, 2_000L, 2_000L), s.timeouts)
        assertEquals(listOf(1_000L, 1_000L), s.pauses)
    }

    @Test fun noReplyAndNeverOnFailsWithNoReply() = runTest {
        val s = Script(null, "OFF", "OFF", "OFF")
        assertEquals(err("helper did not answer"), s.protocol.on(noSsid))
        assertEquals(3, s.requests.count { it == "STATUS" })
    }

    @Test fun startTimeoutReplyButStatusOnIsOk() = runTest {
        val s = Script("ERR_UNSUPPORTED start timeout", "OFF", "ON")
        assertEquals(HotspotResult.Ok, s.protocol.on(noSsid))
        assertEquals(listOf("START_SAVED", "STATUS", "STATUS"), s.requests)
    }

    @Test fun startTimeoutReplyAndNeverOnFailsWithStartTimeout() = runTest {
        val s = Script("ERR_UNSUPPORTED start timeout", "OFF", "OFF", null)
        assertEquals(err("hotspot start timed out"), s.protocol.on(withSsid))
        assertEquals(listOf("START_SAVED", "STATUS", "STATUS", "STATUS"), s.requests)
    }

    @Test fun unsupportedWithoutSsidRetriesOnceThenSucceeds() = runTest {
        val s = Script("ERR_UNSUPPORTED no system context", "OK")
        assertEquals(HotspotResult.Ok, s.protocol.on(noSsid))
        assertEquals(listOf("START_SAVED", "START_SAVED"), s.requests)
        assertEquals(listOf(1_000L), s.pauses)
    }

    @Test fun unsupportedTwiceFailsWithUnsupported() = runTest {
        val s = Script("ERR_UNSUPPORTED no system context", "ERR_UNSUPPORTED no system context")
        assertEquals(err("helper could not reach tethering"), s.protocol.on(noSsid))
        assertEquals(2, s.requests.size)
    }

    @Test fun unsupportedWithSsidUsesTheCustomFallback() = runTest {
        val s = Script("ERR_UNSUPPORTED no tethering service", "OK")
        assertEquals(HotspotResult.Ok, s.protocol.on(withSsid))
        assertEquals(listOf("START_SAVED", "START\tCar\twpa2\tsecret\t5"), s.requests)
        assertEquals(emptyList<Long>(), s.pauses)
    }

    @Test fun otherErrorIsHelperError() = runTest {
        val s = Script("ERR boom")
        assertEquals(err("helper reported an error"), s.protocol.on(noSsid))
    }

    @Test fun stopOkIsOk() = runTest {
        val s = Script("OK")
        assertEquals(HotspotResult.Ok, s.protocol.off())
        assertEquals(listOf("STOP_SAVED"), s.requests)
        assertEquals(listOf(6_000L), s.timeouts)
    }

    @Test fun stopNoReplyButStatusOffIsOk() = runTest {
        val s = Script(null, "ON", "OFF")
        assertEquals(HotspotResult.Ok, s.protocol.off())
        assertEquals(listOf("STOP_SAVED", "STATUS", "STATUS"), s.requests)
        assertEquals(listOf(1_000L), s.pauses)
    }

    @Test fun stopNoReplyAndStillOnFails() = runTest {
        val s = Script(null, "ON", "ON", "ON")
        assertEquals(err("helper did not answer"), s.protocol.off())
    }

    @Test fun stopUnsupportedFallsBackToStop() = runTest {
        val s = Script("ERR_UNSUPPORTED no system context", "OK")
        assertEquals(HotspotResult.Ok, s.protocol.off())
        assertEquals(listOf("STOP_SAVED", "STOP"), s.requests)
    }

    @Test fun statusMapsOnOffAndUnknown() = runTest {
        val s = Script("ON", "OFF", "weird", null, null)
        assertEquals(HotspotState.ON, s.protocol.status())
        assertEquals(HotspotState.OFF, s.protocol.status())
        assertEquals(HotspotState.UNKNOWN, s.protocol.status())
        assertEquals(HotspotState.UNKNOWN, s.protocol.status())
        assertEquals(listOf(5_000L, 5_000L, 5_000L, 5_000L, 3_000L), s.timeouts)
    }

    @Test fun pollVerifiedStartCountsAsOk_evenThoughItCannotProveItWasOurs() = runTest {
        val s = Script(null, "ON")
        assertEquals(HotspotResult.Ok, s.protocol.on(noSsid))
    }

    @Test fun statusRetriesOnceOnNoReply() = runTest {
        val s = Script(null, "ON")
        assertEquals(HotspotState.ON, s.protocol.status())
        assertEquals(listOf(5_000L, 3_000L), s.timeouts)
    }

    @Test fun statusDoesNotRetryOnGarbage() = runTest {
        val s = Script("ERR x")
        assertEquals(HotspotState.UNKNOWN, s.protocol.status())
        assertEquals(1, s.requests.size)
    }

    @Test fun statusNoReplyTwiceIsUnknown() = runTest {
        val s = Script(null, null)
        assertEquals(HotspotState.UNKNOWN, s.protocol.status())
        assertEquals(2, s.requests.size)
    }
}
