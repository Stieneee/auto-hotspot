package com.stieneee.autohotspot.privilege

import com.stieneee.autohotspot.core.HotspotState
import com.stieneee.autohotspot.core.PrivilegeState
import com.stieneee.autohotspot.core.SoftApConfig
import com.stieneee.autohotspot.data.PrivilegeStateStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOW = 1_000L

private class FakeSwitches : DebugSwitches {
    var permission = true
    var boot = 1
    val usbWrites = mutableListOf<Boolean>()
    var onUsbWrite: (Boolean) -> Unit = {}
    var onWriteResult = true
    var offWriteResult = true
    override fun hasPermission() = permission
    override fun setUsbDebugging(on: Boolean): Boolean {
        onUsbWrite(on)
        usbWrites += on
        return if (on) onWriteResult else offWriteResult
    }
    override fun setWirelessDebugging(on: Boolean) = true
    override fun wirelessDebuggingOn() = false
    override fun bootCount() = boot
}

private class FakeAdb : LocalAdb {
    var open = false
    var opensAfterEnable = true
    var launch: LaunchResult = LaunchResult.Ok
    var disconnects = 0
    val calls = mutableListOf<String>()
    var stopHelperThrows = false
    val awaitOpenCalls = mutableListOf<Long>()
    val awaitClosedCalls = mutableListOf<Pair<Boolean, Long>>()
    override suspend fun portOpen() = open
    override suspend fun awaitPort(open: Boolean, budgetMs: Long): Boolean {
        if (open) {
            awaitOpenCalls += budgetMs
            if (opensAfterEnable) this.open = true
        } else {
            awaitClosedCalls += false to budgetMs
            this.open = false
        }
        return this.open == open
    }
    override suspend fun connectAndLaunchHelper() = launch
    override suspend fun disconnect() { disconnects++; calls += "disconnect" }
    override suspend fun stopHelper() {
        calls += "stopHelper"
        if (stopHelperThrows) error("stop failed")
    }
}

private class FakeStore(var state: PrivilegeState) : PrivilegeStateStore {
    val history = mutableListOf<PrivilegeState>()
    override suspend fun current() = state
    override suspend fun update(transform: (PrivilegeState) -> PrivilegeState) {
        state = transform(state)
        history += state
    }
}

private class FakeHotspot : Hotspot {
    override suspend fun on(cfg: SoftApConfig) = HotspotResult.Ok
    override suspend fun off() = HotspotResult.Ok
    override suspend fun status() = HotspotState.OFF
}

@OptIn(ExperimentalCoroutinesApi::class)
class PrivilegedSessionTest {
    private val primed = PrivilegeState(primedBootCount = 1)
    private val switches = FakeSwitches()
    private val adb = FakeAdb()
    private val store = FakeStore(primed)

    private fun session() = PrivilegedSession(switches, adb, store, FakeHotspot()) { NOW }

    @Test fun foundOffTurnsOnThenOffAndReturnsValue() = runTest {
        val r = session().run { 42 }
        assertEquals(SessionResult.Done(42), r)
        assertEquals(listOf(true, false), switches.usbWrites)
        assertFalse(store.state.sessionInProgress)
        assertEquals(NOW, store.state.lastSessionAtMs)
    }

    @Test fun inProgressRecordIsWrittenBeforeUsbDebuggingGoesOn() = runTest {
        var checked = false
        switches.onUsbWrite = { on -> if (on) { assertTrue(store.state.sessionInProgress); checked = true } }
        session().run { }
        assertTrue(checked)
    }

    @Test fun foundOnUsesItAndNeverWritesUsbDebugging() = runTest {
        adb.open = true
        assertEquals(SessionResult.Done(1), session().run { 1 })
        assertTrue(switches.usbWrites.isEmpty())
        assertTrue(store.history.none { it.sessionInProgress })
    }

    @Test fun blockThrowingStillSwitchesOff() = runTest {
        val r = session().run<Int> { error("boom") }
        assertTrue(r is SessionResult.Failed)
        assertEquals(listOf(true, false), switches.usbWrites)
        assertFalse(store.state.sessionInProgress)
    }

    @Test fun cancellationStillSwitchesOff() = runTest {
        val job = launch { session().run { awaitCancellation() } }
        runCurrent()
        job.cancelAndJoin()
        assertEquals(listOf(true, false), switches.usbWrites)
        assertFalse(store.state.sessionInProgress)
    }

    @Test fun waitsForPortToCloseBeforeReleasingTheLock() = runTest {
        session().run { }
        assertEquals(listOf(false to PrivilegedSession.PORT_DOWN_BUDGET_MS), adb.awaitClosedCalls)
        // a second session right after must own the switch again, not treat adbd as the owner's
        session().run { }
        assertEquals(listOf(true, false, true, false), switches.usbWrites)
    }

    @Test fun notPrimedAfterRebootWritesNothing() = runTest {
        switches.boot = 2
        assertEquals(SessionResult.NotPrimed, session().run { 1 })
        assertTrue(switches.usbWrites.isEmpty())
        assertTrue(store.history.isEmpty())
    }

    @Test fun portNeverOpeningUnprimesAndSwitchesOff() = runTest {
        adb.opensAfterEnable = false
        assertEquals(SessionResult.NotPrimed, session().run { 1 })
        assertNull(store.state.primedBootCount)
        assertEquals(listOf(true, false), switches.usbWrites)
        assertFalse(store.state.sessionInProgress)
    }

    @Test fun unauthorisedKeyNeedsPairingStaysPrimedAndSwitchesOff() = runTest {
        adb.launch = LaunchResult.Unauthorised
        assertEquals(SessionResult.NeedsPairing, session().run { 1 })
        assertEquals(1, store.state.primedBootCount)
        assertEquals(listOf(true, false), switches.usbWrites)
    }

    @Test fun missingPermissionNeedsPairingWithoutWrites() = runTest {
        switches.permission = false
        assertEquals(SessionResult.NeedsPairing, session().run { 1 })
        assertTrue(switches.usbWrites.isEmpty())
    }

    @Test fun recoverSwitchesOffOnlyWhenRecordIsStale() = runTest {
        assertFalse(session().recoverIfInterrupted())
        assertTrue(switches.usbWrites.isEmpty())
        store.state = primed.copy(sessionInProgress = true)
        assertTrue(session().recoverIfInterrupted())
        assertEquals(listOf(false), switches.usbWrites)
        assertFalse(store.state.sessionInProgress)
    }

    @Test fun staleRecordWithPortOpenIsTreatedAsOwnedAndSwitchedOff() = runTest {
        store.state = primed.copy(sessionInProgress = true)
        adb.open = true
        assertEquals(SessionResult.Done(1), session().run { 1 })
        assertEquals(false, switches.usbWrites.last())
        assertFalse(store.state.sessionInProgress)
    }

    @Test fun failedSwitchOnFailsWithoutUnpriming() = runTest {
        switches.onWriteResult = false
        assertTrue(session().run { 1 } is SessionResult.Failed)
        assertEquals(1, store.state.primedBootCount)
        assertTrue(adb.awaitOpenCalls.isEmpty())
    }

    @Test fun failedSwitchOffKeepsTheRecordForRecovery() = runTest {
        switches.offWriteResult = false
        session().run { 1 }
        assertTrue(store.state.sessionInProgress)
        switches.offWriteResult = true
        assertTrue(session().recoverIfInterrupted())
        assertFalse(store.state.sessionInProgress)
    }

    private fun stops() = adb.calls.count { it == "stopHelper" }

    @Test fun stopsHelperBeforeDisconnectingOnSuccess() = runTest {
        session().run { 1 }
        assertEquals(listOf("stopHelper", "disconnect"), adb.calls)
    }

    @Test fun stopsHelperWhenBlockThrowsAndWhenCancelled() = runTest {
        session().run<Int> { error("boom") }
        assertEquals(1, stops())
        val job = launch { session().run { awaitCancellation() } }
        runCurrent()
        job.cancelAndJoin()
        assertEquals(2, stops())
    }

    @Test fun stopsHelperEvenWhenDebuggingWasAlreadyOn() = runTest {
        adb.open = true
        session().run { 1 }
        assertEquals(1, stops())
        assertTrue(switches.usbWrites.isEmpty())
    }

    @Test fun doesNotStopHelperWhenNothingWasLaunched() = runTest {
        adb.launch = LaunchResult.Unauthorised
        session().run { 1 }
        assertEquals(0, stops())
        switches.boot = 2
        session().run { 1 }
        assertEquals(0, stops())
        switches.boot = 1
        adb.opensAfterEnable = false
        session().run { 1 }
        assertEquals(0, stops())
    }

    @Test fun stopHelperFailureDoesNotSkipSwitchOff() = runTest {
        adb.stopHelperThrows = true
        session().run { 1 }
        assertEquals(listOf(true, false), switches.usbWrites)
        assertFalse(store.state.sessionInProgress)
    }
}
