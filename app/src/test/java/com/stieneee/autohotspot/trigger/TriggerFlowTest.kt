package com.stieneee.autohotspot.trigger

import com.stieneee.autohotspot.core.*
import com.stieneee.autohotspot.privilege.Hotspot
import com.stieneee.autohotspot.privilege.HotspotResult
import com.stieneee.autohotspot.privilege.HotspotSessions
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

    @Test fun hotspotAlreadyOnKeepsPriorOwnership() = runTest {
        hotspot.status = HotspotState.ON
        val out = TriggerFlow.onEvent(AutoHotspotState(emptySet(), true), bt(true), 5, cfg, sessions)
        assertEquals(listOf("status"), hotspot.calls); assertTrue(out.state.ownedByApp)
    }
}
