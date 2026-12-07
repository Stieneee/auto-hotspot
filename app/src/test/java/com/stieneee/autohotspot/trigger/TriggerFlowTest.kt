package com.stieneee.autohotspot.trigger

import com.stieneee.autohotspot.core.*
import com.stieneee.autohotspot.privilege.Hotspot
import com.stieneee.autohotspot.privilege.HotspotProtocol
import com.stieneee.autohotspot.privilege.HotspotResult
import com.stieneee.autohotspot.privilege.HotspotSessions
import com.stieneee.autohotspot.privilege.PrivilegedSession
import com.stieneee.autohotspot.privilege.SessionResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerFlowTest {

    private class FakeHotspot(
        var status: HotspotState = HotspotState.OFF,
        var onResult: HotspotResult = HotspotResult.Ok,
        var offResult: HotspotResult = HotspotResult.Ok,
    ) : Hotspot {
        val calls = mutableListOf<String>()
        override suspend fun on(cfg: SoftApConfig): HotspotResult { calls += "on"; return onResult }
        override suspend fun off(): HotspotResult { calls += "off"; return offResult }
        override suspend fun status(): HotspotState { calls += "status"; return status }
    }

    private class FakeSessions(
        private val hotspot: FakeHotspot? = null,
        private val failure: SessionResult<Nothing>? = null,
    ) : HotspotSessions {
        constructor(failure: SessionResult<Nothing>) : this(null, failure)
        var count = 0
        override suspend fun <T> run(block: suspend (Hotspot) -> T): SessionResult<T> {
            count++
            failure?.let { return it }
            return SessionResult.Done(block(hotspot!!))
        }
    }

    private val hotspot = FakeHotspot()
    private val sessions = FakeSessions(hotspot)
    private val cfg = SoftApConfig("ssid", "pw", "auto")
    private fun bt(active: Boolean) = TriggerEvent(TriggerSource.BLUETOOTH, active)

    @Test fun connectTurnsOnInOneSessionAndOwns() = runTest {
        val out = TriggerFlow.onEvent(AutoHotspotState(), bt(true), 5, cfg, sessions)
        assertEquals(1, sessions.count); assertEquals(listOf("status", "on"), hotspot.calls)
        assertTrue(out.state.ownedByApp); assertEquals(setOf(TriggerSource.BLUETOOTH), out.state.activeTriggers)
    }

    @Test fun hotspotAlreadyOnIsNotTakenOver() = runTest {
        hotspot.status = HotspotState.ON
        val out = TriggerFlow.onEvent(AutoHotspotState(), bt(true), 5, cfg, sessions)
        assertEquals(listOf("status"), hotspot.calls); assertFalse(out.state.ownedByApp)
    }

    @Test fun notPrimedStillRecordsTheTriggerAndDoesNotOwn() = runTest {
        val out = TriggerFlow.onEvent(AutoHotspotState(), bt(true), 5, cfg, FakeSessions(SessionResult.NotPrimed))
        assertEquals(setOf(TriggerSource.BLUETOOTH), out.state.activeTriggers)
        assertFalse(out.state.ownedByApp); assertEquals(SessionResult.NotPrimed, out.session)
    }

    @Test fun onErrorDoesNotOwn() = runTest {
        hotspot.onResult = HotspotResult.Error("nope")
        assertFalse(TriggerFlow.onEvent(AutoHotspotState(), bt(true), 5, cfg, sessions).state.ownedByApp)
    }

    @Test fun disconnectOpensNoSessionAndStartsTimer() = runTest {
        val out = TriggerFlow.onEvent(AutoHotspotState(setOf(TriggerSource.BLUETOOTH), true), bt(false), 5, cfg, sessions)
        assertEquals(0, sessions.count); assertTrue(HotspotAction.StartOffTimer(5) in out.actions)
    }

    @Test fun offTimerSuccessClearsOwnership() = runTest {
        val (s, retry) = TriggerFlow.onOffTimer(AutoHotspotState(emptySet(), true), sessions)
        assertFalse(s.ownedByApp); assertFalse(retry); assertEquals(listOf("off"), hotspot.calls)
    }

    @Test fun offTimerFailureKeepsOwnershipAndRetries() = runTest {
        val (s, retry) = TriggerFlow.onOffTimer(AutoHotspotState(emptySet(), true), FakeSessions(SessionResult.NotPrimed))
        assertTrue(s.ownedByApp); assertTrue(retry)
    }

    @Test fun offTimerWithActiveTriggerDoesNothing() = runTest {
        val (s, retry) = TriggerFlow.onOffTimer(AutoHotspotState(setOf(TriggerSource.CHARGER), true), sessions)
        assertEquals(0, sessions.count); assertTrue(s.ownedByApp); assertFalse(retry)
    }

    @Test fun secondTriggerOpensNoSessionAndKeepsOwnership() = runTest {
        val out = TriggerFlow.onEvent(
            AutoHotspotState(setOf(TriggerSource.BLUETOOTH), true),
            TriggerEvent(TriggerSource.CHARGER, true), 5, cfg, sessions)
        assertEquals(0, sessions.count); assertEquals(null, out.session)
        assertTrue(out.state.ownedByApp)
        assertEquals(setOf(TriggerSource.BLUETOOTH, TriggerSource.CHARGER), out.state.activeTriggers)
        assertTrue(HotspotAction.CancelOffTimer in out.actions)
    }

    @Test fun reconnectWithFailedSessionKeepsOwnership() = runTest {
        val out = TriggerFlow.onEvent(AutoHotspotState(emptySet(), true), bt(true), 5, cfg,
            FakeSessions(SessionResult.NotPrimed))
        assertTrue(out.state.ownedByApp)
        assertEquals(setOf(TriggerSource.BLUETOOTH), out.state.activeTriggers)
    }

    @Test fun reconnectWithOnErrorKeepsOwnership() = runTest {
        hotspot.onResult = HotspotResult.Error("nope")
        val out = TriggerFlow.onEvent(AutoHotspotState(emptySet(), true), bt(true), 5, cfg, sessions)
        assertTrue(out.state.ownedByApp)
    }

    @Test fun busyFailureUsesFixedWording() {
        assertEquals("Hotspot on failed — Auto-Hotspot was busy (8.0 s)",
            onFailedLine(SessionResult.Failed(PrivilegedSession.BUSY), "8.0 s"))
        assertEquals("Hotspot off failed — Auto-Hotspot was busy (8.0 s), retry scheduled",
            offFailedLine(SessionResult.Failed(PrivilegedSession.BUSY), "8.0 s"))
    }

    @Test fun blockedFailureNamesTheCause() {
        assertEquals("Hotspot on failed — blocked by battery optimisation (2.1 s)",
            onFailedLine(SessionResult.Failed(PrivilegedSession.BLOCKED), "2.1 s"))
        assertEquals("Hotspot off failed — blocked by battery optimisation (2.1 s), retry scheduled",
            offFailedLine(SessionResult.Failed(PrivilegedSession.BLOCKED), "2.1 s"))
    }

    @Test fun failureLinesNeverCarryTheLibraryMessage() {
        val raw = SessionResult.Failed("java.net.ConnectException: failed to connect to /10.0.0.2 (port 5555)")
        assertEquals("Hotspot on failed — unexpected error (1.0 s)", onFailedLine(raw, "1.0 s"))
        assertEquals("Hotspot on failed — could not reach adb (1.0 s)",
            onFailedLine(SessionResult.Failed(PrivilegedSession.ADB_UNREACHABLE), "1.0 s"))
        assertEquals("Hotspot on failed — timed out (1.0 s)",
            onFailedLine(SessionResult.Failed(PrivilegedSession.TIMED_OUT), "1.0 s"))
        assertEquals("Hotspot on failed — needs pairing (1.0 s)", onFailedLine(SessionResult.NeedsPairing, "1.0 s"))
    }

    @Test fun offFailureWithoutASessionFailureKeepsThePlainLine() =
        assertEquals("Hotspot off failed (1.0 s), retry scheduled", offFailedLine(null, "1.0 s"))

    @Test fun hotspotAlreadyOnKeepsPriorOwnership() = runTest {
        hotspot.status = HotspotState.ON
        val out = TriggerFlow.onEvent(AutoHotspotState(emptySet(), true), bt(true), 5, cfg, sessions)
        assertEquals(listOf("status"), hotspot.calls); assertTrue(out.state.ownedByApp)
    }

    private val reasons = listOf(
        HotspotProtocol.REASON_NO_REPLY, HotspotProtocol.REASON_START_TIMEOUT,
        HotspotProtocol.REASON_UNSUPPORTED, HotspotProtocol.REASON_HELPER_ERROR,
    )

    @Test fun onFailureNamesEachReason() {
        for (reason in reasons) {
            assertEquals("Hotspot on failed — $reason (2.0 s)",
                onFailedLine(SessionResult.Done(HotspotResult.Error(reason)), "2.0 s"))
        }
        assertEquals("Hotspot on failed — helper did not answer (2.0 s)",
            onFailedLine(SessionResult.Done(HotspotResult.Error("helper did not answer")), "2.0 s"))
    }

    @Test fun offFailureNamesEachReason() {
        for (reason in reasons) {
            assertEquals("Hotspot off failed — $reason (2.0 s), retry scheduled",
                offFailedLine(SessionResult.Done(HotspotResult.Error(reason)), "2.0 s"))
        }
    }

    @Test fun legacyUnavailableLogsAsHelperError() {
        assertEquals("Hotspot on failed — helper reported an error (1.0 s)",
            onFailedLine(SessionResult.Done(HotspotResult.Unavailable), "1.0 s"))
        assertEquals("Hotspot off failed — helper reported an error (1.0 s), retry scheduled",
            offFailedLine(SessionResult.Done(HotspotResult.Unavailable), "1.0 s"))
    }

    @Test fun unknownErrorTextIsNeverLogged() {
        val on = onFailedLine(SessionResult.Done(HotspotResult.Error("raw text 10.0.0.2")), "1.0 s")
        val off = offFailedLine(SessionResult.Done(HotspotResult.Error("raw text 10.0.0.2")), "1.0 s")
        assertEquals("Hotspot on failed — helper reported an error (1.0 s)", on)
        assertTrue(!off.contains("raw text") && !off.contains("10.0.0.2"))
        assertTrue(off.contains("helper reported an error"))
    }
}
